#!/usr/bin/env bash
#
# MiniPolya auto-update: pull, back up, restart, check, roll back. Same script on staging and
# prod; the server's deploy/.env decides which (COMPOSE_FILE, IMAGE_TAG).
#
# Run every 2 minutes by deploy/systemd/minipolya-update.timer. By hand:
#
#     ~/minipolya/minipolyaBackend/deploy/auto-update.sh
#
# What one run does:
#
#   1. `docker compose pull` the backend and web images (never postgres — a database upgrade
#      is a deliberate, manual step). Nothing new → exit quietly, no log line.
#   2. If the BACKEND image changed:
#        a. the deploy files (this folder) are moved to the commit the new image was built
#           from (its org.opencontainers.image.revision label): `git checkout --detach <sha>`
#           in this repository's checkout. Staging thus follows main and prod the released
#           tag, with compose files and scripts that always match the running image;
#        b. deploy/backup.sh — it must succeed, or nothing is deployed (and the deploy files
#           go back). Either failing is retried after 15 minutes, not every run.
#   3. `docker compose up -d`. If the checkout changed deploy/Caddyfile, Caddy is restarted
#      too: compose does not recreate it for a changed file, and the single-file bind mount
#      would keep showing it the old copy (git replaces the file rather than rewriting it).
#   4. Checks, up to 3 minutes: /actuator/health is UP and GET /api/version reports the new
#      commit (backend), and the site answers 200 through Caddy (web).
#   5. Fails → ERROR in the log, the previous images (by local image id, kept in the state
#      file) and the previous deploy files are put back and started, and the failed image id
#      is remembered so the next run does not deploy it again. A fixed image (a new tag push)
#      is deployed as usual.
#
# Files, beside the checkout (~/minipolya/ by default):
#   state/auto-update.lock     flock: runs never overlap
#   state/current.env          what is running now (image ids, revisions, deploy commit)
#   state/previous.env         what ran before the last change — the rollback target
#   state/bad.env              image ids that failed their checks and must not be redeployed
#   state/retry.env            an image whose deploy could not start (checkout or backup
#                              failed): retried after 15 minutes, not every run
#   logs/auto-update.log       one block per change: old sha → new sha, timings; rotated at
#                              5 MB, 5 files kept
#
# Exit status: 0 nothing to do or deployed; 1 failed (systemd marks the run failed, so
# `systemctl --failed` shows it); 2 already running.

set -Eeuo pipefail

DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(git -C "$DEPLOY_DIR" rev-parse --show-toplevel 2>/dev/null || true)"
BASE_DIR="${MINIPOLYA_BASE_DIR:-$(cd "$DEPLOY_DIR/../.." && pwd)}"
STATE_DIR="${MINIPOLYA_STATE_DIR:-$BASE_DIR/state}"
LOG_DIR="${MINIPOLYA_LOG_DIR:-$BASE_DIR/logs}"
LOG_FILE="$LOG_DIR/auto-update.log"
ENV_FILE="$DEPLOY_DIR/.env"

HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-180}"   # seconds the new backend gets to be UP
WEB_TIMEOUT="${WEB_TIMEOUT:-60}"          # seconds the new web container gets to answer
RETRY_PAUSE="${RETRY_PAUSE:-900}"        # seconds before a pre-deploy failure is retried
LOG_MAX_BYTES=$((5 * 1024 * 1024))
LOG_KEEP=5

SERVICES=(backend caddy)

# Git never asks for a password or a host key from a timer: it fails instead.
export GIT_TERMINAL_PROMPT=0
export GIT_SSH_COMMAND="${GIT_SSH_COMMAND:-ssh -o BatchMode=yes}"

# ---------------------------------------------------------------------------------------
# Logging. Quiet unless something changes; then every line goes to the log file and to
# stderr (the systemd journal).
# ---------------------------------------------------------------------------------------
rotate_log() {
	[[ -f "$LOG_FILE" ]] || return 0
	local size
	size="$(stat -c %s "$LOG_FILE" 2>/dev/null || echo 0)"
	((size < LOG_MAX_BYTES)) && return 0
	local i
	for ((i = LOG_KEEP - 1; i >= 1; i--)); do
		[[ -f "$LOG_FILE.$i" ]] && mv -f "$LOG_FILE.$i" "$LOG_FILE.$((i + 1))"
	done
	mv -f "$LOG_FILE" "$LOG_FILE.1"
	rm -f "$LOG_FILE.$((LOG_KEEP + 1))"
}

log() {
	local line
	line="$(date -Is) [$(env_name)] $*"
	echo "$line" >>"$LOG_FILE"
	echo "$line" >&2
}

error() {
	log "ERROR: $*"
}

# ---------------------------------------------------------------------------------------
# Helpers.
# ---------------------------------------------------------------------------------------

# One value from .env, without sourcing it (it holds secrets and is not a shell script).
env_get() {
	sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1 | tr -d '\r'
}

env_name() {
	case "$(env_get COMPOSE_FILE)" in
		*staging*) echo staging ;;
		*prod*) echo prod ;;
		*) echo unknown ;;
	esac
}

# The image reference compose resolves for a service, e.g. ghcr.io/…/minipolya-backend:staging.
# By image name: `config --images <service>` also lists the service's dependencies, unordered.
image_ref() {
	local name
	case "$1" in
		backend) name=minipolya-backend ;;
		caddy) name=minipolya-web ;;
		*) return 1 ;;
	esac
	docker compose config --images | grep -E "/$name(:|@)" | head -n 1
}

# The local image id a reference points at now (after the pull), or empty.
image_id_of_ref() {
	docker image inspect --format '{{.Id}}' "$1" 2>/dev/null || true
}

# The image id the service's running container was created from, or empty.
running_image_id() {
	local cid
	cid="$(docker compose ps -q "$1" 2>/dev/null | head -n 1)"
	[[ -n "$cid" ]] || return 0
	docker inspect --format '{{.Image}}' "$cid" 2>/dev/null || true
}

# The git commit an image was built from (its OCI revision label), or empty.
revision_of() {
	[[ -n "$1" ]] || return 0
	docker image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$1" 2>/dev/null || true
}

short() {
	local value="${1:-}"
	if [[ -z "$value" ]]; then echo "none"; else echo "${value:0:12}"; fi
}

state_get() {
	local file="$STATE_DIR/$1" key="$2"
	[[ -f "$file" ]] || return 0
	sed -n "s/^$key=//p" "$file" | tail -n 1
}

deploy_commit() {
	[[ -n "$REPO_DIR" ]] || return 0
	git -C "$REPO_DIR" rev-parse HEAD 2>/dev/null || true
}

write_state() {
	local file="$STATE_DIR/$1"
	shift
	printf '%s\n' "$@" >"$file.tmp"
	mv -f "$file.tmp" "$file"
}

# Moves the deploy files to a commit. Untracked files (.env) are untouched; local edits to
# tracked files make git refuse, which is the right answer on a server.
checkout_deploy_files() {
	local rev="$1"
	[[ -n "$REPO_DIR" && -n "$rev" ]] || return 0
	[[ "$(deploy_commit)" == "$rev"* ]] && return 0
	if ! git -C "$REPO_DIR" cat-file -e "$rev^{commit}" 2>/dev/null; then
		git -C "$REPO_DIR" fetch --quiet --tags origin || return 1
	fi
	git -C "$REPO_DIR" -c advice.detachedHead=false checkout --quiet --detach "$rev"
}

# Restarts Caddy when deploy/Caddyfile differs between two deploy commits. `up -d` does not
# recreate Caddy for a changed file, and a `caddy reload` is not enough: git replaces the
# file, and the single-file bind mount keeps the container on the old copy until a restart.
# Returns 1 if a needed restart failed; 0 if it worked or was not needed.
restart_caddy_if_changed() {
	local from="$1" to="$2"
	[[ -n "$from" && -n "$to" && "$from" != "$to" ]] || return 0
	git -C "$DEPLOY_DIR" diff --quiet "$from" "$to" -- Caddyfile 2>/dev/null && return 0
	log "Caddyfile changed $(short "$from") → $(short "$to") — restarting caddy"
	caddy_restarted=true
	docker compose restart caddy >>"$LOG_FILE" 2>&1 || { error "docker compose restart caddy failed"; return 1; }
}

# Points a service's tag back at the image its container runs (if the two differ).
pin_running() {
	local svc="$1"
	if [[ -n "${have[$svc]:-}" && "${want[$svc]:-}" != "${have[$svc]}" ]]; then
		docker tag "${have[$svc]}" "${ref[$svc]}"
	fi
}

# A failure before anything was deployed (checkout, backup) is retried, but not every two
# minutes: each retry would take another backup.
pause_retries() {
	write_state retry.env "image=$1" "after=$(($(date +%s) + RETRY_PAUSE))"
}

backend_says() {
	# $1 = path inside the backend container
	docker compose exec -T backend curl -fsS --max-time 5 "http://127.0.0.1:8080$1" 2>/dev/null
}

wait_for_backend() {
	local want_rev="$1" deadline=$((SECONDS + HEALTH_TIMEOUT)) health version commit
	while ((SECONDS < deadline)); do
		health="$(backend_says /actuator/health || true)"
		if [[ "$health" == *'"UP"'* ]]; then
			version="$(backend_says /api/version || true)"
			commit="$(sed -n 's/.*"commit":"\([^"]*\)".*/\1/p' <<<"$version")"
			if [[ -z "$want_rev" ]]; then
				log "backend is UP; the image has no revision label, so /api/version (commit=$(short "$commit")) was not compared"
				return 0
			fi
			if [[ "$commit" == "$want_rev" ]]; then
				return 0
			fi
			# UP but another commit: the old container may still be answering. Keep waiting.
		fi
		sleep 5
	done
	error "backend not healthy with commit $(short "$want_rev") after ${HEALTH_TIMEOUT}s (last health: ${health:-no answer}; last version: ${version:-no answer})"
	return 1
}

wait_for_web() {
	local host deadline=$((SECONDS + WEB_TIMEOUT)) code=""
	host="$(env_get SITE_HOST)"
	while ((SECONDS < deadline)); do
		code="$(curl -sk -o /dev/null -w '%{http_code}' --max-time 5 \
			--resolve "$host:443:127.0.0.1" "https://$host/" 2>/dev/null || true)"
		[[ "$code" == "200" ]] && return 0
		sleep 3
	done
	error "web not answering 200 on https://$host/ after ${WEB_TIMEOUT}s (last: ${code:-no answer})"
	return 1
}

# ---------------------------------------------------------------------------------------
# The run.
# ---------------------------------------------------------------------------------------
main() {
	mkdir -p "$STATE_DIR" "$LOG_DIR"
	chmod 700 "$STATE_DIR"

	exec 9>"$STATE_DIR/auto-update.lock"
	if ! flock -n 9; then
		echo "$(date -Is) another auto-update is running; skipping" >&2
		return 2
	fi

	cd "$DEPLOY_DIR"
	if [[ ! -f "$ENV_FILE" ]]; then
		echo "$(date -Is) ERROR: no $ENV_FILE" >&2
		return 1
	fi
	# COMPOSE_FILE from .env picks this server's files; say it explicitly so the script does
	# not depend on compose reading it.
	COMPOSE_FILE="$(env_get COMPOSE_FILE)"
	export COMPOSE_FILE
	if [[ -z "$COMPOSE_FILE" ]]; then
		echo "$(date -Is) ERROR: COMPOSE_FILE is not set in $ENV_FILE" >&2
		return 1
	fi
	rotate_log

	local started=$SECONDS
	local -A ref want have
	local svc changed=()

	if ! docker compose pull --quiet "${SERVICES[@]}" 2>"$STATE_DIR/pull.err"; then
		error "docker compose pull failed: $(tr '\n' ' ' <"$STATE_DIR/pull.err")"
		return 1
	fi

	for svc in "${SERVICES[@]}"; do
		ref[$svc]="$(image_ref "$svc")"
		want[$svc]="$(image_id_of_ref "${ref[$svc]}")"
		have[$svc]="$(running_image_id "$svc")"
		[[ -n "${want[$svc]}" && "${want[$svc]}" != "${have[$svc]}" ]] || continue
		if [[ "${want[$svc]}" == "$(state_get bad.env "$svc")" ]] ||
			{ [[ "${want[$svc]}" == "$(state_get retry.env image)" ]] &&
				(($(date +%s) < $(state_get retry.env after))); }; then
			# Failed its checks once (wait for a new image), or could not even start
			# deploying (wait out the pause). The pull just pointed the tag at it again:
			# point it back at what runs, so neither a later `up -d` of the other service
			# nor a person's `docker compose up -d` starts it by accident.
			pin_running "$svc"
			continue
		fi
		changed+=("$svc")
	done

	if ((${#changed[@]} == 0)); then
		return 0
	fi

	local old_rev new_rev prev_commit
	old_rev="$(revision_of "${have[backend]}")"
	new_rev="$(revision_of "${want[backend]}")"
	prev_commit="$(deploy_commit)"

	local backend_changed=false web_changed=false
	[[ " ${changed[*]} " == *" backend "* ]] && backend_changed=true
	[[ " ${changed[*]} " == *" caddy "* ]] && web_changed=true

	local target_rev="$old_rev"
	$backend_changed && target_rev="$new_rev"
	log "update: ${changed[*]} — backend $(short "$old_rev") → $(short "$target_rev"); tags ${ref[backend]##*:} / ${ref[caddy]##*:}"

	write_state previous.env \
		"backend_image=${have[backend]}" "caddy_image=${have[caddy]}" \
		"backend_revision=$old_rev" "deploy_commit=$prev_commit" "saved_at=$(date -Is)"

	if $backend_changed; then
		# The deploy files first (cheap, and undone below if the backup fails), so a commit
		# that cannot be checked out never costs a backup.
		if ! checkout_deploy_files "$new_rev"; then
			error "could not check out the deploy files at $(short "$new_rev") — nothing deployed; retrying in $((RETRY_PAUSE / 60)) min"
			pause_retries "${want[backend]}"
			pin_running backend
			return 1
		fi
		if [[ -n "$prev_commit" && "$(deploy_commit)" != "$prev_commit" ]]; then
			log "deploy files $(short "$prev_commit") → $(short "$(deploy_commit)")"
		fi

		local t=$SECONDS
		if ! "$DEPLOY_DIR/backup.sh" >>"$LOG_FILE" 2>&1; then
			error "backup.sh failed — nothing deployed (see the lines above); retrying in $((RETRY_PAUSE / 60)) min"
			checkout_deploy_files "$prev_commit" || error "could not restore the deploy files at $(short "$prev_commit")"
			pause_retries "${want[backend]}"
			pin_running backend
			return 1
		fi
		log "backup taken in $((SECONDS - t))s"
	fi

	# Only the changed services may move: anything else stays on the image it runs.
	for svc in "${SERVICES[@]}"; do
		[[ " ${changed[*]} " == *" $svc "* ]] || pin_running "$svc"
	done

	local t=$SECONDS ok=true caddy_restarted=false
	if ! docker compose up -d --pull never >>"$LOG_FILE" 2>&1; then
		error "docker compose up failed"
		ok=false
	fi
	if $ok && ! restart_caddy_if_changed "$prev_commit" "$(deploy_commit)"; then
		ok=false
	fi

	if $ok && $backend_changed && ! wait_for_backend "$new_rev"; then
		ok=false
	fi
	if $ok && { $web_changed || $caddy_restarted; } && ! wait_for_web; then
		ok=false
	fi

	if $ok; then
		write_state current.env \
			"backend_image=$(running_image_id backend)" "caddy_image=$(running_image_id caddy)" \
			"backend_revision=$(revision_of "$(running_image_id backend)")" \
			"deploy_commit=$(deploy_commit)" "deployed_at=$(date -Is)"
		# Images no tag points at any more, older than a week. The ones just replaced stay
		# for a week, for a quick manual rollback.
		docker image prune -f --filter "until=168h" >/dev/null 2>&1 || true
		log "deployed ${changed[*]} in $((SECONDS - t))s (whole run $((SECONDS - started))s); running commit $(short "$(revision_of "$(running_image_id backend)")")"
		return 0
	fi

	# ------------------------------- roll back -------------------------------------------
	error "deploy of ${changed[*]} failed — rolling back ${changed[*]} to the previous image"
	{
		echo "---- last 80 backend log lines ----"
		docker compose logs --no-color --tail 80 backend 2>&1 || true
		echo "-----------------------------------"
	} >>"$LOG_FILE"

	local bad_lines=()
	for svc in "${changed[@]}"; do
		bad_lines+=("$svc=${want[$svc]}")
	done
	write_state bad.env "${bad_lines[@]}" "failed_at=$(date -Is)"

	local failed_commit
	failed_commit="$(deploy_commit)"
	if [[ -n "$prev_commit" ]] && ! checkout_deploy_files "$prev_commit"; then
		error "could not restore the deploy files at $(short "$prev_commit")"
	fi
	for svc in "${changed[@]}"; do
		if [[ -n "${have[$svc]}" ]]; then
			docker tag "${have[$svc]}" "${ref[$svc]}"
		else
			error "no previous image for $svc to roll back to"
		fi
	done
	if docker compose up -d --pull never >>"$LOG_FILE" 2>&1 &&
		restart_caddy_if_changed "$failed_commit" "$(deploy_commit)" &&
		{ ! $backend_changed || wait_for_backend "$old_rev"; }; then
		error "rolled back: ${changed[*]} on the previous image again (backend $(short "$old_rev")). Fix forward with a new build, or pin IMAGE_TAG. If the failed release ran new Liquibase changesets and the old version will not start on them, restore the backup taken just before (see environments.md)."
	else
		error "ROLLBACK FAILED — the server needs a person. docker compose ps; docker compose logs backend"
	fi
	return 1
}

main "$@"; exit $?
