#!/usr/bin/env bash
#
# Registers the production bot's webhook with Telegram — once per server (and again only if
# SITE_HOST or TELEGRAM_WEBHOOK_SECRET changes). Run on the PROD server, in deploy/:
#
#     ./set-telegram-webhook.sh          set it, then show what Telegram has
#     ./set-telegram-webhook.sh info     only show what Telegram has
#
# Why a script and not the backend: in webhook mode the backend only *reads* getWebhookInfo
# at startup (and logs the host); it never changes the webhook itself. Setting it needs the
# secret Telegram cannot give back, so it is a deliberate one-time step.
#
# The token and the secret are read from .env and handed to curl on stdin (-K -), so they
# never appear in the process list, the shell history or this script's output.
# Never run this on staging: staging's TEST bot polls, and polling deletes the webhook anyway.

set -euo pipefail

DEPLOY_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ENV_FILE="$DEPLOY_DIR/.env"

env_get() {
	sed -n "s/^$1=//p" "$ENV_FILE" | tail -n 1 | tr -d '\r'
}

[[ -f "$ENV_FILE" ]] || { echo "ERROR: no $ENV_FILE" >&2; exit 1; }

TOKEN="$(env_get BOT_TOKEN)"
SECRET="$(env_get TELEGRAM_WEBHOOK_SECRET)"
HOST="$(env_get SITE_HOST)"

[[ -n "$TOKEN" ]] || { echo "ERROR: BOT_TOKEN is empty in .env" >&2; exit 1; }
[[ -n "$HOST" ]] || { echo "ERROR: SITE_HOST is empty in .env" >&2; exit 1; }

api() {
	# $1 = method; further arguments are curl config lines (data fields).
	local method="$1"
	shift
	{
		printf 'url = "https://api.telegram.org/bot%s/%s"\n' "$TOKEN" "$method"
		printf 'silent\nshow-error\nmax-time = 20\n'
		local line
		for line in "$@"; do
			printf '%s\n' "$line"
		done
	} | curl -K -
	echo
}

if [[ "${1:-set}" != "info" ]]; then
	if [[ ! "$SECRET" =~ ^[A-Za-z0-9_-]{32,256}$ ]]; then
		echo "ERROR: TELEGRAM_WEBHOOK_SECRET must be 32-256 of A-Z a-z 0-9 _ - (openssl rand -hex 32)" >&2
		exit 1
	fi
	echo "setWebhook → https://$HOST/webhooks/telegram"
	api setWebhook \
		"data-urlencode = \"url=https://$HOST/webhooks/telegram\"" \
		"data-urlencode = \"secret_token=$SECRET\"" \
		'data-urlencode = "allowed_updates=[\"message\",\"callback_query\"]"' \
		'data = "drop_pending_updates=false"'
fi

echo "getWebhookInfo:"
# The answer holds the URL, the pending count and the last error — never the secret.
api getWebhookInfo
