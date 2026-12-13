# Environments, images, CI/CD and releases

> Part of the MiniPolya CLAUDE.md doc set. **Read this before changing the Dockerfile, the
> compose files, the workflows in `.github/workflows/`, the auto-update script, or before
> setting up a server or cutting a release.** The hard rules stay in `CLAUDE.md`; the map is
> [README.md](README.md). Settings and profiles: [environment.md](environment.md). Proxy,
> HTTPS and secrets checklist: [deployment.md](deployment.md). The AWS console, SSH from
> Windows, the first admin, @BotFather, Yandex, backups and troubleshooting:
> `deploy/DEPLOYMENT-AWS.md` (its build-on-the-server steps are replaced by this file).

## The flow

```
 pull request ──► CI (build + tests + docker build)      required check: "CI result"
      │
   merge to main ──► CI ──► Publish: build the image ONCE
                                ghcr.io/dilnuraliqulov/minipolya-backend:sha-<7>
                                                                     :staging
                                      │
                      staging server: auto-update (every 2 min) pulls :staging,
                      backs up, deploys, checks /api/version, rolls back on failure
                                      │
   GitHub release vX.Y.Z ──► Release (waits for YOUR approval, environment "production")
                              retags the SAME sha-<7> image as :vX.Y.Z and :prod — no rebuild
                                      │
                      prod server: auto-update pulls :prod, same steps
```

| | Staging | Production |
|---|---|---|
| Server | AWS EC2 t3.small, x86, 2 GB | OVH VPS, x86, 4–8 GB |
| Host | `52-63-72-179.sslip.io` | its own domain (later) |
| Profiles | `staging,atmos` (ATMOS **sandbox**) | `prod,atmos` (ATMOS **production**) |
| Bot | a **test** bot, polling | the real bot, **webhook** + `TELEGRAM_WEBHOOK_SECRET` |
| Image tag | `staging` (every main build) | `prod` (every approved release) |
| Compose | `docker-compose.yml` + `docker-compose.staging.yml` | `docker-compose.yml` + `docker-compose.prod.yml` |
| `.env` from | `deploy/.env.staging.example` | `deploy/.env.prod.example` |

Nothing is built on a server any more. `deploy/docker-compose.build.yml` (build both images
from source, the old way) is a manual fallback for when GitHub is unavailable — see its header.

## Images and tags

Both linux/amd64 only.

| Image | Built by | Contains |
|---|---|---|
| `ghcr.io/dilnuraliqulov/minipolya-backend` | this repo (`publish.yml`) | the Spring Boot app on a JRE 21, non-root |
| `ghcr.io/dilnuraliqulov/minipolya-web` | `minipolyaFrontend` | the built Mini App + admin panel + Caddy |

| Tag | Set by | Moves? |
|---|---|---|
| `sha-<7-char sha>` | every main build that passed CI | never |
| `staging` | the newest main build (only ever forward) | every merge |
| `vX.Y.Z` | an approved release: a retag of that commit's `sha-` image | never |
| `prod` | an approved release, or a hand-run rollback (`release.yml`) | every release |

### The backend image (`Dockerfile`)

- **Build stage**: dependencies in their own layer, and that layer holds **everything**
  `package` needs: `dependency:go-offline` plus a throw-away one-class stub built with the
  real pom, because `go-offline` never resolves the compiler's `annotationProcessorPaths`
  (lombok, `lombok-mapstruct-binding`, `mapstruct-processor`). The real `package` then runs
  **offline** (`-o`); if it ever fails as offline, fix the dependency step, never drop `-o`.
  The layer is filled from, nearest first: the `m2seed` stage (empty locally; in CI the
  runner's restored `~/.m2/repository`, passed as `build-contexts: m2seed=…`), the BuildKit
  cache mount for `~/.m2`, then Maven Central. It is copied into `/opt/m2` as a real layer,
  because GitHub's layer cache cannot keep cache mounts. `MAVEN_ARGS` makes Maven retry
  429 / 5xx with backoff (both resolver 1 `aether.connector.http.*` and resolver 2
  `aether.transport.http.*` keys, so a Maven bump keeps it). `src/main` only; tests are
  **not** compiled (CI ran them already); the jar is extracted with
  `-Djarmode=tools extract --layers --launcher`.
- **Run stage**: `eclipse-temurin:21-jre-noble`, user 10001, four layers — `dependencies`,
  `spring-boot-loader`, `snapshot-dependencies`, `application` — so a code-only release is a
  layer of a few hundred KB. Started as `JarLauncher`.
- **Memory**: `MaxRAMPercentage=70`, `InitialRAMPercentage=30` of the **container limit**
  (staging 900 MB, prod `BACKEND_MEM_LIMIT`, default 2 GB). No GC flag: the JVM picks Serial
  under ~1.8 GB (staging) and G1 above it with 2+ CPUs (prod). `JAVA_OPTS_EXTRA` appends flags.
- **Identity**: build args `GIT_SHA` (full sha) and `BUILD_TIME` (ISO-8601 UTC) become env vars
  (→ `GET /api/version`) and OCI labels (`org.opencontainers.image.revision` is what
  auto-update compares and what it checks the deploy files out at).
- **`.dockerignore` is an allow-list**: only `pom.xml` and `src/main/` enter the context, and
  the build fails if a `.env*` file is in it anyway.

### `GET /api/version`

Public, no secrets, in the usual envelope:

```json
{ "success": true, "data": { "commit": "4d55e25e…(40 chars)", "built": "2026-12-08T10:15:30Z", "env": "staging" }, "message": null }
```

`commit`/`built` are `unknown` in a local run. `env` is derived from the active profiles
(`prod`, `staging`, `dev`, `local`); an `APP_ENV` variable would win, but the compose files no
longer give the backend one (only the web container gets `APP_ENV`). Logged once at startup:
`[version] commit=… built=… env=…`. Code: `config/BuildInfo`, `controller/VersionController`.

## Where a setting lives

| Kind | Where | Examples |
|---|---|---|
| How the app **behaves** in an environment | `src/main/resources/application-{staging,prod}.yaml` (in the image) | bot mode, forwarded headers, error detail, Hikari pool, log levels |
| Which environment a container **is** | the compose override | `SPRING_PROFILES_ACTIVE`, the image tag, memory limits, volumes |
| **Secrets** and **per-server values** | the server's `deploy/.env`, passed through by compose | DB password, tokens, keys, `SITE_HOST`, `ATMOS_ENVIRONMENT` |
| Behaviour that differs by profile but must not be configurable | a guard in code | fake provider, polling, sandbox ATMOS, missing `CARD_TOKEN_KEY` under prod |

No setting is defined in both a compose file and an `application-*.yaml`. Moved out of the
compose files on 2026-12-09:

| Was in | Setting | Now |
|---|---|---|
| `docker-compose.staging.yml` | `TELEGRAM_BOT_MODE: polling` | `application-staging.yaml` `app.bot.mode: ${TELEGRAM_BOT_MODE:polling}` |
| `docker-compose.prod.yml` | `TELEGRAM_BOT_MODE: webhook` | `application-prod.yaml` `app.bot.mode: webhook` |
| `docker-compose.prod.yml` | `SERVER_ERROR_INCLUDE_MESSAGE`, `…_BINDING_ERRORS`, `…_STACKTRACE`, `…_EXCEPTION` | `application-{prod,staging}.yaml` `server.error.*` |
| `docker-compose.staging.yml` / `.prod.yml` | `APP_ENV` on the backend | derived from the profile (`BuildInfo`); still set on the web container, which needs it |
| `docker-compose.staging.yml` / `.prod.yml` | `ATMOS_ENVIRONMENT: sandbox` / `production` (fixed) | `.env` (it says which side the keys in `.env` belong to); prod's compose refuses to start without it, the prod profile without `production` |

Kept in compose on purpose: `UPLOADS_DIR=/app/uploads` (it must match the volume mounted
beside it), `MINIAPP_URL=https://${SITE_HOST}` and `DB_URL` (per-server values), and
`ATMOS_HOLD_MAX_MINUTES`' default `10080`, repeated from `application.yaml` because compose
cannot leave a variable out and an empty string does not bind to a number. The same is why
staging's bot mode cannot be switched from `.env`: an empty `TELEGRAM_BOT_MODE` would be
"set". Both PostgreSQL commands state `max_connections=100`, the number the pool is sized
against.

## GitHub Actions

All actions pinned to a major version; `permissions` are explicit and minimal per job.

- **`ci.yml`** — on every pull request and on pushes to `main` (pushes touching only
  `docs/**` / `*.md` are ignored). Jobs: `changes` (PRs only: did anything but docs change?),
  `test` (`./mvnw verify` on Temurin 21 against a `postgres:17` service,
  `REQUIRE_TEST_DB=true` so the `@DatabaseTest` tests fail rather than skip; the same 429 /
  5xx retries in `MAVEN_ARGS`; `~/.m2/repository` and `~/.m2/wrapper` kept by
  `actions/cache` keyed on the pom and wrapper hash **with `restore-keys`**, so a pom change
  starts from the previous repository — setup-java's `cache: maven` had no fallback),
  `image` (the Dockerfile builds with that same cache, restored read-only, as its `m2seed`;
  not pushed; runs beside `test`), and **`CI result`** — the
  one check to require: green when the others passed or were skipped on purpose. A new push
  to a PR cancels its older run. Target: under ~8 minutes with warm caches.
- **`publish.yml`** — `workflow_run` after CI **succeeded** on a **push** to `main` in this
  repository (never PRs, never forks). Builds once with the GitHub Actions layer cache
  (`scope=backend`) and the test job's Maven cache as `m2seed`, pushes `sha-<7>`, then moves `staging` to it — unless `staging` already
  holds a newer commit (CI runs can finish out of order). The only job with
  `packages: write` besides the release. Environment: `staging`.
- **`release.yml`** — on a **published** (not pre-) release `vX.Y.Z`: waits for approval on
  the `production` environment, finds `sha-<7 of the tag's commit>`, checks its revision
  label is that commit, and retags it `vX.Y.Z` + `prod` with `docker buildx imagetools
  create` (no rebuild). It fails with a clear message when the commit was never published
  from main. **Run by hand** (Actions → Release → Run workflow, `version: vX.Y.Z`) it moves
  `prod` back to an existing release — the rollback.

## The servers

Same layout on both, under the `ubuntu` user:

```
~/minipolya/
├── minipolyaBackend/            a git checkout of this repo (read-only deploy key)
│   └── deploy/
│       ├── .env                 THE configuration: secrets, COMPOSE_FILE, IMAGE_TAG (chmod 600)
│       ├── docker-compose*.yml  Caddyfile  backup.sh  auto-update.sh  set-telegram-webhook.sh
│       └── systemd/             minipolya-update.service + .timer
├── backups/                     backup.sh's dumps, 14 days
├── state/                       auto-update: lock, current/previous image ids, bad images
└── logs/auto-update.log         every change: old sha → new sha, timings (rotated at 5 MB × 5)
```

`COMPOSE_FILE` in `.env` names the compose files, so a plain `docker compose ps`,
`docker compose logs -f backend` or `docker compose up -d` in `deploy/` uses the right set.
(The separator is `:` on Linux; on Windows it would be `;`.)

### Auto-update (`deploy/auto-update.sh`, every 2 minutes)

1. `docker compose pull` backend + web (never postgres — upgrade the database by hand).
   Nothing new → exit quietly.
2. **Backend changed** → the deploy files are checked out at the commit the new image was
   built from (`git checkout --detach <revision label>`), then `backup.sh` must succeed.
   If either fails, nothing is deployed, the files go back, and that image is retried after
   15 minutes (not every run — each try would take another backup).
3. `docker compose up -d` — only the changed services move; the others are pinned to the
   image they run.
4. Checks (3 minutes for the backend, 1 for the web): `/actuator/health` is `UP` and
   `/api/version` reports the new commit (asked inside the container); the site answers 200
   on `https://$SITE_HOST/` through Caddy.
5. Failed → `ERROR` in the log with the last 80 backend log lines, the previous images (local
   image ids from `state/previous.env`) and deploy files are put back and started, and the
   failed image id goes into `state/bad.env` so it is not retried. The next **new** image
   deploys as usual. To retry the same one: `rm ~/minipolya/state/bad.env`.

**Why deploy files follow the image's commit.** Compose files, the Caddyfile and the scripts
must match the image they run. Staging's image is the newest main build, so staging's files
are main's at that commit; prod's image is the release's, so prod's files are exactly the
release tag's — with no bundle to download and the same script on both servers. A rollback
(prod → `v1.4.1`) puts back v1.4.1's files as well. Needs: a read-only git checkout (deploy
key), and no local edits to tracked files (git refuses to switch, and the update stops with
an ERROR — local configuration belongs in `.env`, which is untracked).

### Changing deploy files (Caddyfile, compose files)

Deploy files reach a server **only with a new backend image**: auto-update checks them out
at that image's commit, then `docker compose up -d`, which recreates a container only when
its image or its compose definition changed — **never for a changed Caddyfile**. So
auto-update restarts Caddy itself when the Caddyfile differs between the old and new commit
(one `Caddyfile changed … — restarting caddy` line in the log). Restart, not
`caddy reload`: git replaces the file, and the single-file bind mount keeps the running
container on the old copy until it restarts.

A deploy-file change that must go out **without** waiting for a backend image (or one a
docs-only push never builds), by hand on staging — the checkout is detached, so `git pull`
does not work:

```bash
cd ~/minipolya/minipolyaBackend && git fetch origin && git checkout --detach origin/main && cd deploy && docker compose up -d && docker compose restart caddy
```

On prod, check out the release tag (`git checkout --detach v<X.Y.Z>`) instead of
`origin/main`. Auto-update moves the checkout again with the next backend image.

## First-time setup: staging (moving the AWS server from building to pulling)

The server already runs from `~/minipolya/minipolyaBackend/deploy` with project name
`minipolya`; the volumes (`minipolya_postgres_data`, `…_uploads_data`, `…_caddy_data`) carry
over untouched because the project name does not change.

Before you start: this branch is merged, CI + Publish have pushed
`minipolya-backend:staging`, and the frontend repo has pushed `minipolya-web:staging`
(check both under github.com/dilnuraliqulov → Packages).

```bash
ssh minipolya                                     # DEPLOYMENT-AWS.md §3.3
cd ~/minipolya/minipolyaBackend/deploy

# 1. A backup of what runs now.
./backup.sh

# 2. The new deploy files (main). The frontend checkout is no longer needed afterwards.
git -C .. fetch origin && git -C .. checkout --detach origin/main

# 3. .env: keep every secret; add the new lines, rename the old VITE_* ones.
cp .env .env.before-images && chmod 600 .env.before-images
nano .env
#   add      COMPOSE_FILE=docker-compose.yml:docker-compose.staging.yml
#   add      IMAGE_TAG=staging
#   rename   VITE_YANDEX_MAPS_API_KEY  → YANDEX_MAPS_API_KEY
#            VITE_TELEGRAM_APP_NAME    → MINIAPP_SHORT_NAME
#   delete   VITE_TELEGRAM_BOT_USERNAME (BOT_USERNAME serves both)
#            VITE_TELEGRAM_SUPPORT_USERNAME (SUPPORT_USERNAME serves both)
#   SPRING_PROFILES_ACTIVE: empty now means staging,atmos (the default of this file).
#   Compare with .env.staging.example for anything missing:
diff <(sed -n 's/^\([A-Z_]*\)=.*/\1/p' .env.staging.example | sort) \
     <(sed -n 's/^\([A-Z_]*\)=.*/\1/p' .env | sort)

# 4. If the packages are private: log in to ghcr.io once (a classic PAT with only
#    read:packages; Docker keeps it in ~/.docker/config.json).
docker login ghcr.io -u dilnuraliqulov

# 5. Pull and switch. The containers are recreated from the pulled images; the data stays.
docker compose config -q && docker compose pull && docker compose up -d
docker compose ps
docker compose exec backend curl -s localhost:8080/api/version; echo
curl -s https://52-63-72-179.sslip.io/api/version; echo

# 6. The timer.
sudo cp systemd/minipolya-update.service systemd/minipolya-update.timer /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now minipolya-update.timer
systemctl list-timers minipolya-update.timer

# 7. Clean up the old local builds and build cache (a few GB on a 20 GB disk).
docker image rm minipolya-backend minipolya-caddy 2>/dev/null; docker builder prune -af
```

The nightly backup cron entry (DEPLOYMENT-AWS.md §12) stays as it is. Once this works, the
`~/minipolya/minipolyaFrontend` checkout is only needed for the build fallback.

## First-time setup: production (a fresh OVH Ubuntu 24.04 VPS)

Order matters: the domain must point at the server before Caddy asks for a certificate, and
ATMOS must have allowed the server's IP before the backend can start under `prod,atmos`.

**0. Before touching the server**: buy/point the domain (an A record → the VPS IPv4);
create the production bot in @BotFather and its Mini App (`/newapp`, URL
`https://<domain>`); ask ATMOS to allow the VPS IP and get the production credentials;
a Yandex Maps key restricted to `https://<domain>`.

**0a. GitHub `production` and the first release, `v1.0.0`** — so there is a `prod` image to
pull in step 6. Once per repository, **backend first, then frontend**:

1. Do "What has to be set up by hand on GitHub" below, steps 1–6, in this repository: the
   `production` environment with you as required reviewer and deployment refs `v*` + `main`.
2. Staging runs the commit you mean to ship and passes the "Release checklist" below.
3. Release it: `gh release create v1.0.0 --target <sha staging runs> --generate-notes`
   (or GitHub → Releases → *Draft a new release*).
4. Actions → **Release** → *Review deployments* → approve `production`. When it is green,
   `ghcr.io/dilnuraliqulov/minipolya-backend:v1.0.0` and `:prod` exist.
5. The same in `minipolyaFrontend`: its environments and packages, then `v1.0.0` → approve →
   `minipolya-web:v1.0.0` and `:prod`.
6. Check both tags exist before going on (step 6 pulls `prod`):
   `docker manifest inspect ghcr.io/dilnuraliqulov/minipolya-backend:prod >/dev/null && echo OK`
   (after the ghcr login of step 3a, if the packages are private).

**1. SSH key only.** In the OVH panel install your public key; then:

```bash
ssh ubuntu@<ip>
sudo tee /etc/ssh/sshd_config.d/99-minipolya.conf >/dev/null <<'EOF'
PasswordAuthentication no
KbdInteractiveAuthentication no
PermitRootLogin no
EOF
sudo sshd -t && sudo systemctl reload ssh
# In a SECOND terminal, check you can still log in before closing the first.
```

**2. Updates, firewall, fail2ban.**

```bash
sudo apt-get update && sudo apt-get -y full-upgrade
sudo apt-get install -y ufw fail2ban unattended-upgrades git curl
sudo ufw default deny incoming && sudo ufw default allow outgoing
sudo ufw allow 22/tcp && sudo ufw allow 80/tcp && sudo ufw allow 443/tcp
sudo ufw --force enable && sudo ufw status verbose
sudo systemctl enable --now fail2ban          # the sshd jail is on by default on Ubuntu
sudo dpkg-reconfigure -plow unattended-upgrades   # answer Yes
```

ufw does **not** filter ports Docker publishes — which is why only Caddy publishes any (80,
443) and postgres/backend never do.

**3. Docker** — the official repository, as in DEPLOYMENT-AWS.md §4.3, then
`sudo usermod -aG docker ubuntu` and log in again.

**3a. ghcr.io login — only if the packages are private** (GitHub step 5 below; a public
package needs no login, skip this). Create a **classic** PAT with **only** `read:packages`
(fine-grained tokens do not cover ghcr.io), then on the server:

```bash
docker login ghcr.io -u dilnuraliqulov --password-stdin   # paste the PAT, then Enter, Ctrl-D
docker pull ghcr.io/dilnuraliqulov/minipolya-backend:prod  # proves the login works
```

`--password-stdin` keeps the token off the command line and out of shell history. Docker
keeps it in `~/.docker/config.json` (mode 600); auto-update pulls with it from then on. When
the PAT expires, pulls fail and `auto-update.log` says so — log in again with a new one.

**4. The deploy files** — a read-only deploy key and a sparse checkout (only `deploy/`):

```bash
ssh-keygen -t ed25519 -N '' -f ~/.ssh/minipolya_deploy -C "minipolya-prod deploy key"
cat ~/.ssh/minipolya_deploy.pub     # → GitHub repo → Settings → Deploy keys → Add (read-only)
cat >> ~/.ssh/config <<'EOF'
Host github.com
  IdentityFile ~/.ssh/minipolya_deploy
  IdentitiesOnly yes
EOF
ssh-keyscan github.com >> ~/.ssh/known_hosts
mkdir -p ~/minipolya && cd ~/minipolya
git clone --filter=blob:none --sparse git@github.com:dilnuraliqulov/minipolya.git minipolyaBackend
cd minipolyaBackend && git sparse-checkout set deploy
git checkout --detach v<first release>      # auto-update moves it from now on
```

**5. `.env`.**

```bash
cd ~/minipolya/minipolyaBackend/deploy
cp .env.prod.example .env && chmod 600 .env
openssl rand -base64 24   # POSTGRES_PASSWORD
openssl rand -base64 48   # JWT_SECRET
openssl rand -base64 32   # CARD_TOKEN_KEY  — keep an offline copy
openssl rand -hex 32      # TELEGRAM_WEBHOOK_SECRET
nano .env                 # COMPOSE_FILE and IMAGE_TAG=prod are already right
docker compose config -q && echo OK
```

**6. First start**, by hand (auto-update needs a running database to back up):

```bash
docker compose pull && docker compose up -d
docker compose logs -f backend        # wait for "Started MinipolyaBackendApplication"
curl -s https://<domain>/api/version; echo
```

If the backend refuses to start it says which setting is missing or wrong
([environment.md](environment.md), "Required settings").

**7. The Telegram webhook** — once (the backend only reads `getWebhookInfo`, it never sets it):

```bash
./set-telegram-webhook.sh       # setWebhook with secret_token, then getWebhookInfo
```

`getWebhookInfo` should show `"url":"https://<domain>/webhooks/telegram"` and no
`last_error_message`. Send `/start` to the bot.

**8. The first admin.** There is no API for it (and must never be one) — SQL only, inside
the postgres container. The container already has `POSTGRES_USER` and `POSTGRES_DB` from
`.env` in its environment, so nothing is typed from `.env` and the host needs no access to it:

```bash
cd ~/minipolya/minipolyaBackend/deploy
docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
```

At the psql prompt (the password is typed only here, never at the shell):

```sql
\set HISTFILE /dev/null
INSERT INTO users (username, name, password_hash, is_admin)
VALUES ('<username>', '<Full Name>', crypt('<a long unique password>', gen_salt('bf', 12)), true);
SELECT username, is_admin, password_hash IS NOT NULL AS has_password FROM users WHERE is_admin;
\q
```

Then `history -c && history -w`, and sign in to the admin panel. Password rules, resets and
why `\prompt` is not used: DEPLOYMENT-AWS.md §8, [users-and-auth.md](users-and-auth.md).

**9. The timer** (auto-update; it also takes a backup before every update):

```bash
sudo cp systemd/minipolya-update.service systemd/minipolya-update.timer /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now minipolya-update.timer
```

**10. Backups.** `backup.sh` keeps 14 days of `pg_dump`s **on this server only**. Install the
nightly cron line (DEPLOYMENT-AWS.md §12, "Install the nightly job"), run it once by hand,
then:

- [ ] **TODO — off-server copy (not automated yet).** A backup only on the server it backs
      up is not a backup. Until a scheduled copy exists (e.g. `rclone` to object storage, or
      a nightly `scp` pull from another machine), copy `~/minipolya/backups/*.sql.gz` **and**
      the uploads volume (stadium photos) off the server at least weekly, by hand
      (DEPLOYMENT-AWS.md §12, "Copy a backup to your PC"). Note the date of the last copy.
- [ ] **TODO — restore test (do it once before go-live, then after every schema-heavy
      release).** Restore the newest dump into a throwaway database and compare counts
      (DEPLOYMENT-AWS.md §12, "Practise it once"); with this server's names:

      ```bash
      BACKUP=$(ls -t ~/minipolya/backups/minipolya-*.sql.gz | head -1) && echo "$BACKUP"
      docker compose exec postgres sh -c 'createdb -U "$POSTGRES_USER" restore_test'
      gunzip -c "$BACKUP" | docker compose exec -T postgres sh -c \
        'psql -U "$POSTGRES_USER" -d restore_test -q -v ON_ERROR_STOP=1'
      docker compose exec postgres sh -c 'psql -U "$POSTGRES_USER" -d restore_test -c "SELECT count(*) FROM users"'
      docker compose exec postgres sh -c 'dropdb -U "$POSTGRES_USER" restore_test'
      ```

**11. ATMOS go-live check.** Card payments stay **off** through all of this
(`card_payments_enabled = false`, the default of changeset 066 — see step 12).

1. The startup log names production and fiscal receipts:
   `docker compose logs backend | grep 'AtmosPaymentProvider is active'` must show
   `environment=production` **and** `receipts=true`. `receipts=false` means
   `ATMOS_OFD_CODE_RENTAL` / `ATMOS_OFD_CODE_SERVICE` are not both set — fix `.env` first.
2. `./atmos-smoke.sh` — on production it refuses unless told, because it really charges:
   `ATMOS_SMOKE_ALLOW_PRODUCTION=yes ./atmos-smoke.sh` (one 500 so'm payment, reversed; the
   money goes to our own store). Every step must print OK.
3. **One small real payment and its refund through the app**: on a stadium of a test owner
   with signed legal details (step 12), turn card payments on for a few minutes
   (`PUT /api/admin/settings/card-payments {"enabled":true}`), book with a real card, check
   the booking is confirmed and **the fiscal receipt arrived** (the payment's `ofdUrl` in the
   admin panel opens a receipt), cancel inside the free window, check the refund row and
   the money back on the card — then turn card payments **off** again.
4. Confirm with ATMOS in writing that the receipts are correct (IKPU codes, the split
   between pitch rental and service fee). Until then card payments stay off.

**12. Business setup** (admin panel, before any stadium goes live):

- **Fees**: Sozlamalar (`PUT /api/admin/settings`) — `bookingServiceFee` (S),
  `teamGamePlatformFee` (F), `defaultMinBookingAmount`, `cardFeeBps` (what ATMOS takes, for
  the owners' figures). Changes apply to new bookings only ([pricing.md](pricing.md)).
- **Owners' legal details** (`PUT /api/admin/users/{id}/legal-details`): legal type, a valid
  tax id (STIR 9 digits; PINFL 14 for the self-employed), contract `signed` and the ATMOS
  recipient id. Until all four are in place the owner is not payout-ready
  (`payoutReady` / `ownerPayoutReady: false`): approval is refused and every new card
  payment on their stadiums answers 409 `OWNER_NOT_READY`.
- **Approvals**: approve each stadium (three photos, a payout-ready owner).
- **Card payments**: `card_payments_enabled` stays **false** until step 11.4 is done. Then
  turn it on: `PUT /api/admin/settings/card-payments {"enabled":true}` (audited).
  `GET /api/config` shows the Mini App the same flag.

## How to release

Both repositories get the **same version**, **backend first** (a new frontend may need the
new API; the new backend still serves the old frontend).

1. Go through the checklist below on staging.
2. Note the commit staging runs: `curl -s https://52-63-72-179.sslip.io/api/version`.
3. Backend: GitHub → Releases → *Draft a new release* → tag `vX.Y.Z` **on that commit**
   (`gh release create vX.Y.Z --target <sha> --generate-notes`) → *Publish*.
4. Actions → Release → *Review deployments* → approve `production`. `vX.Y.Z` and `prod` now
   point at the staging-tested image; the prod server deploys it within ~2 minutes.
5. Watch it: `ssh prod 'tail -f ~/minipolya/logs/auto-update.log'` until `deployed backend`,
   then `curl -s https://<domain>/api/version`.
6. Frontend: the same version, the same way, in `minipolyaFrontend`.

Semantic versions: a new changeset or an API change a client must follow → minor; fixes →
patch.

## How to roll back

- **Prod to an earlier release**: Actions → Release → *Run workflow* → `version: vX.Y.Z` →
  approve. `prod` moves back; auto-update deploys it (and its deploy files) in ~2 minutes,
  taking a backup first. Release the fix as a new version later; that moves `prod` forward.
- **On the server, without GitHub**: `IMAGE_TAG=vX.Y.Z` in `.env` (or `WEB_IMAGE_TAG=vX.Y.Z`
  for the frontend alone). Auto-update pulls and deploys the pinned tag and stays on it; set
  `prod` again afterwards. A tag that failed its checks on this server before is listed in
  `~/minipolya/state/bad.env` — delete that file to let it deploy.
- **Staging**: merge a revert to main, or pin `IMAGE_TAG=sha-<7>` for a while.
- **The database does not roll back.** Changesets are additive in practice, so the older
  version usually starts on the newer schema. If it does not (Hibernate `validate` fails on a
  dropped/renamed column), restore the backup auto-update took just before the update
  (`~/minipolya/backups/minipolya-<time>.sql.gz`, DEPLOYMENT-AWS.md §12 "Restore").

## What is running?

```bash
curl -s https://<host>/api/version                     # commit, build time, env
cd ~/minipolya/minipolyaBackend/deploy
docker compose images                                  # tag and image id per container
docker compose ps                                      # state and health
cat ~/minipolya/state/current.env                      # what auto-update deployed last
tail -n 50 ~/minipolya/logs/auto-update.log            # every change and every ERROR
journalctl -u minipolya-update.service -n 50           # the timer's runs
systemctl list-timers minipolya-update.timer
git -C ~/minipolya/minipolyaBackend log -1 --oneline   # the deploy files' commit
```

## Go-live checklist (production, once)

- [ ] GitHub `production` set up and `v1.0.0` released and approved — backend, then
      frontend (step 0a).
- [ ] ghcr login on the server if the packages are private (step 3a).
- [ ] First admin created with SQL and signed in (step 8).
- [ ] Nightly backup installed; **an off-server copy made** and **a restore tested**
      (step 10 — both still manual TODOs).
- [ ] ATMOS go-live check passed: `environment=production receipts=true` in the log,
      `atmos-smoke.sh` OK, one small real payment + refund through the app (step 11).
- [ ] Fees set, owners' legal details complete (`payoutReady: true`), stadiums approved
      (step 12).
- [ ] **`card_payments_enabled` stays `false` until fiscal receipts are verified with
      ATMOS** (step 11.4). Only then turn it on; with it off, players can browse but every
      card payment and card binding answers 409 `CARD_PAYMENTS_DISABLED`, and owners'
      walk-in bookings keep working.

## Release checklist

On **staging**, with the commit you are about to tag:

- [ ] `/api/version` shows that commit, `env: staging`.
- [ ] Sign in through the bot (`/start`, open the Mini App) — the bot answers.
- [ ] Book a slot and **pay with an ATMOS sandbox card** (OTP flow); the booking is confirmed.
- [ ] Cancel it inside the free window: the **refund** arrives (`refunded`), and the admin
      panel shows the payment and the refund row.
- [ ] A **team game**: create (hold), join with a second account, confirm or cancel it.
- [ ] The admin panel: sign in, Sozlamalar shows `ATMOS (sandbox)`.
- [ ] Card payments are **on** on staging (`GET /api/config` → `cardPaymentsEnabled: true`;
      changeset 066 starts them off on every database, staging included). On **prod**, leave
      the switch as it is — a release never turns it on.
- [ ] **New changesets** in this release? Run their check queries on staging
      (e.g. `deploy/check-*.sql`) and read the startup log for Liquibase errors; think through
      what the previous version does on the new schema (the rollback).
- [ ] ATMOS keys are right for the environment: prod's `.env` has the **production** keys
      (the prod profile refuses `ATMOS_ENVIRONMENT` other than `production` — but not
      sandbox *keys* under that label).
- [ ] New settings in `.env.prod.example`? Add them to prod's `.env` **before** approving.
- [ ] A **backup** of prod is recent (`ls -lt ~/minipolya/backups | head`; auto-update takes
      one anyway, and refuses to deploy if it fails).
- [ ] The frontend release with the same version is ready to follow.

## What has to be set up by hand on GitHub

In order; once per repository unless noted.

1. **Actions permissions** (Settings → Actions → General): *Workflow permissions* = **Read
   repository contents** (the workflows ask for more per job where needed).
2. **Environments** (Settings → Environments):
   - `staging` — no reviewers. *Deployment branches*: `main` only.
   - `production` — **Required reviewers: you** (leave *Prevent self-review* off: you are the
     only reviewer). *Deployment branches and tags*: selected — tags `v*` (releases) and
     branch `main` (the hand-run rollback).
3. **Variables / secrets**: none required. The image names are in the workflows, and
   `GITHUB_TOKEN` pushes to ghcr.io. (The servers' secrets live only in their `.env`.)
4. **Branch protection** for `main` (Settings → Branches → Add rule, or a ruleset): require a
   pull request; require status check **`CI result`** (it appears in the list after CI has
   run once); block force pushes and deletion.
5. **Packages** (after the first Publish run, github.com/dilnuraliqulov?tab=packages →
   `minipolya-backend` → Package settings):
   - It is linked to this repo through the image's `org.opencontainers.image.source` label;
     check *Manage Actions access* lists this repo with **Write** (Release retags it).
   - **Visibility**: private (recommended while the repository is private). The servers then
     need `docker login ghcr.io` with a classic PAT that has only `read:packages` (fine-grained
     tokens do not cover ghcr.io). Public works too — the image holds no secrets — and then
     no login is needed.
   - The same for `minipolya-web` in the frontend repo.
6. **Deploy keys** (Settings → Deploy keys): one read-only key per server (staging, prod).
7. The frontend repository: the same environments, protection and package steps.

## What this repo expects from the web image (`minipolyaFrontend`)

The contract between the two repositories. This repo owns the compose files and the
Caddyfile; the frontend repo owns the image.

**Name and tags**: `ghcr.io/dilnuraliqulov/minipolya-web`, linux/amd64, with exactly the tags
above — `sha-<7>` on every main build after its CI, `staging` = newest main build (forward
only), and on an approved GitHub release `vX.Y.Z` (the **same** version as the backend's)
+ `prod`, retagged from the `sha-` image without a rebuild, gated by a `production`
environment. Label `org.opencontainers.image.revision` = the full commit sha.

**What it is**: the official Caddy 2 image with the production build of both apps in
`/srv` — `index.html` (Mini App), `admin.html` (admin panel), `/assets/*` (content-hashed),
`favicon.svg`. Caddy's state stays in `/data` and `/config` (volumes). Listens on 80 and 443.

**The Caddyfile is this repo's**: compose mounts `deploy/Caddyfile` at
`/etc/caddy/Caddyfile`, over whatever the image has. The image must start Caddy with that
path (`caddy run --config /etc/caddy/Caddyfile --adapter caddyfile`) and must not depend on
its own Caddyfile's routes. The routes it gets: `/api/*` and `/webhooks/telegram` → backend;
`/assets/*` cached a year, 404 when missing; `/admin`, `/admin/*` (not files) → `admin.html`;
everything else → the file if it exists, else `index.html`, with `no-cache`. The CSP is in
the Caddyfile: scripts only from `'self'`, telegram.org and the Yandex hosts.

**Runtime settings, from the environment — no build-time values**. One image serves staging
and prod, so nothing environment-specific may be compiled in (no `VITE_*` for these; the API
is always the same origin, `/api`). Compose sets these on the container; all are **public**:

| Variable | Example | Meaning |
|---|---|---|
| `SITE_HOST` | `52-63-72-179.sslip.io` | the public hostname (also read by the Caddyfile) |
| `APP_ENV` | `staging` / `prod` | which environment, e.g. for a "staging" badge (set by the compose override) |
| `BOT_USERNAME` | `minipolya_test_bot` | without `@`; `https://t.me/<bot>/<app>` links |
| `MINIAPP_SHORT_NAME` | `app` | the Mini App's short name from @BotFather |
| `SUPPORT_USERNAME` | `minipolya_support` | without `@`; may be empty |
| `YANDEX_MAPS_API_KEY` | | may be empty → OpenStreetMap fallback |
| `ACME_EMAIL` | | read by the Caddyfile only; the apps ignore it |

At container start, before `caddy run`, the image writes them (JSON-escaped, nothing else)
into a same-origin script the apps load before their bundle — e.g. `/srv/runtime-config.js`
setting `window.__MINIPOLYA_CONFIG__`, included by both HTML files with
`<script src="/runtime-config.js"></script>`. It must **not** live under `/assets/` (cached
for a year); at the root it is served by the catch-all route with `no-cache`, and `'self'`
in the CSP already allows it. Empty values mean "feature off", never a crash. Nothing secret
may ever be added to this list, and `VITE_DEV_LOGIN_KEY` never reaches a production build.

**Health**: `GET https://$SITE_HOST/` answers 200 (auto-update's check after a web update).
**Version**: the apps may show `GET /api/version` (`commit`, `built`, `env`) next to their own
build's commit.

**Order on release**: the backend's `vX.Y.Z` first, then the frontend's.
