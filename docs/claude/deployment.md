# Deployment

> Part of the MiniPolya CLAUDE.md doc set. **Read this before deploying, or changing the reverse proxy, HTTPS, secrets, backups or the Docker Compose test server.**
> The hard rules stay in `CLAUDE.md`. A quoted cross-reference (`see "X"`) may point at a
> section in another file in this folder — the map is [README.md](README.md).

## The deployments (`deploy/`)

Two servers — **staging** (AWS EC2) and **production** (OVH) — each Docker Compose with three
containers, running images CI built (`ghcr.io/dilnuraliqulov/minipolya-backend` and
`…/minipolya-web`). **[environments.md](environments.md) is the walkthrough**: the flow from
PR to prod, both servers' setup, releases, rollbacks, the GitHub setup and the frontend
contract. `deploy/DEPLOYMENT-AWS.md` keeps the AWS-, SSH-, admin-, bot-, Yandex-, backup- and
troubleshooting detail. Both are the **only** copies; the frontend repository points here.

| File | What it is |
|---|---|
| `deploy/docker-compose.yml` | the shared base: three services from prebuilt images, volumes, health checks, log limits |
| `deploy/docker-compose.staging.yml` / `.prod.yml` | per-server profiles, bot mode, ATMOS environment, memory limits |
| `deploy/docker-compose.build.yml` | fallback only: build both images on the server from source |
| `deploy/Caddyfile` | routing (incl. `/webhooks/telegram`), automatic HTTPS, caching, headers, CSP |
| `deploy/.env.staging.example` / `.env.prod.example` | every variable, secrets marked, the `openssl` command for each |
| `deploy/auto-update.sh` + `deploy/systemd/` | every 2 minutes: pull, back up, deploy, check, roll back |
| `deploy/backup.sh` | the `pg_dump`, 14 days, nightly from cron and before every backend update |
| `deploy/set-telegram-webhook.sh` | prod, once: `setWebhook` with the secret |
| `deploy/atmos-smoke.sh` | one real ATMOS transaction end to end, run by hand on the server |
| `Dockerfile` (repo root) | Maven on JDK 21 → layered JRE 21 image, non-root, container memory flags |
| `.github/workflows/` | `ci.yml`, `publish.yml`, `release.yml` |

What is worth knowing without reading all of it:

- **`SPRING_PROFILES_ACTIVE`** comes from the override file: staging `staging,atmos` (the
  real ATMOS sandbox; plain `staging` — the fake provider — only if `.env` says so), prod
  `prod,atmos`, fixed. See "Profiles". Behaviour per environment is in
  `application-{staging,prod}.yaml`, never in compose. Fill in the `ATMOS_*` values in `.env`
  (the first four are required to start; `ATMOS_ENVIRONMENT` empty = sandbox on staging, and
  exactly `production` on prod, which compose and the profile both insist on). ATMOS only answers calls from an IP it has allowed, which is this server's —
  never a laptop. Never add `dev`.
- **Only Caddy publishes ports**, 80 and 443. Neither the backend nor PostgreSQL has a
  `ports:` entry, so from outside the server they do not exist. Do not add one: Docker
  writes its own iptables rules and `ufw` would not stop it. That isolation is also
  what makes `X-Forwarded-For` trustworthy — nothing else can set it.
- **One origin** for the Mini App, the admin panel and the API, so `CORS_ALLOWED_ORIGINS`
  stays empty and the frontend is built with `VITE_API_URL` empty.
- **The web image comes from the other repository**, prebuilt; its runtime settings
  (`SITE_HOST`, `BOT_USERNAME`, `MINIAPP_SHORT_NAME`, …) are environment variables, not
  build arguments — see the contract in [environments.md](environments.md).
- **The Caddyfile is mounted, not baked in**, so a header or route change needs no new
  image — but it needs a **restart** of Caddy, not `caddy reload`: git replaces the file,
  and a single-file bind mount keeps the running container on the old copy. auto-update
  restarts Caddy when a new backend image brings a changed Caddyfile; by hand, see
  [environments.md](environments.md), "Changing deploy files". Its CSP must stay on one
  line: an HTTP header cannot contain a newline, and Caddy silently drops a header it
  cannot send. **That CSP is the only one that runs on the servers** (the web image's own
  Caddyfile, which sets none, is mounted over); the frontend's `vite.config.ts` sends the
  same policy for `npm run preview` only, and the two are kept in sync by hand.
- **`/actuator/health`** is the container health check and the only actuator endpoint
  exposed (`show-details: never`).
- **`deploy/atmos-smoke.sh`** proves the ATMOS sandbox from the server: token → bind a card
  → a 500 so'm payment → `pay/get` → reverse → unbind, one line per step with ATMOS's own
  result code. The card, the SMS code and the card token never leave the backend container
  and are never printed; the money goes to our own store and comes back. It refuses to run
  against `ATMOS_ENVIRONMENT=production` unless told to in so many words. ATMOS answers only
  calls from an IP it has allowed, so there is no way to do this from a laptop.
  `./atmos-smoke.sh --bisect` binds the card once and then takes the payment again per
  difference between this script's request and the app's (the store `pay/create` names, a
  UUID `account`, `ofd_items`), reversing each: the first failing variant names why
  `pay/apply` answers `STPIMS-ERR-041` in the app. See "A confirmation ATMOS could not
  answer" in [payments.md](payments.md).

## Deployment checklist

Go through this before the first **production** deploy and again whenever the
infrastructure changes. The app is built to run as **one instance behind a reverse
proxy**. For the two Compose servers follow [environments.md](environments.md), which
covers most of this; the sections below explain the why.

## Reverse proxy and client IPs

The admin sign-in limits (per-IP attempts, audit IPs) use `request.getRemoteAddr()`.
Behind a proxy that is the proxy's address unless Spring is told to read the
forwarded headers — and then every admin shares one 20-attempt budget.

- Set `server.forward-headers-strategy: native` (env `SERVER_FORWARD_HEADERS_STRATEGY=native`).
  Tomcat's `RemoteIpValve` then takes the client IP from `X-Forwarded-For` and the
  scheme from `X-Forwarded-Proto`.
- It only trusts those headers from **internal proxies** (by default loopback and the
  private ranges: 10/8, 172.16/12, 192.168/16, 127/8, ::1, …). If Nginx reaches the app from any other
  address, list it in `server.tomcat.remoteip.internal-proxies`, or the headers are
  ignored.
- Bind the app so nothing but Nginx can reach it (`server.address: 127.0.0.1`, or a
  private network / firewall). Anyone who can talk to the app directly can forge
  `X-Forwarded-For`.
- Nginx, as the edge, **replaces** the header instead of appending what the client
  sent:

  ```nginx
  location / {
      proxy_pass         http://127.0.0.1:8080;
      proxy_set_header   Host              $host;
      proxy_set_header   X-Forwarded-For   $remote_addr;
      proxy_set_header   X-Forwarded-Proto $scheme;
  }
  ```

  (Behind another proxy or a CDN, use `$proxy_add_x_forwarded_for` and add that
  hop to `internal-proxies` / Nginx `set_real_ip_from` instead.)

## HTTPS only

- Nginx terminates TLS (TLS 1.2+); the app itself speaks plain HTTP on localhost.
- Port 80 only redirects: `return 301 https://$host$request_uri;`.
- Send HSTS: `add_header Strict-Transport-Security "max-age=31536000; includeSubDomains" always;`.
- Telegram requires HTTPS anyway, for the Mini App URL and for the bot webhook.
- JWTs and admin passwords travel in every request, so there is no "internal HTTP"
  exception, admin panel included.

## Secrets and configuration

- Real environment variables in production, no `.env` file (if one is used, it is
  `chmod 600` and owned by the service user). Real env vars beat `.env` anyway.
- `JWT_SECRET`: random, at least 32 bytes (`openssl rand -base64 48`), different
  from every other environment. Rotating it signs everyone out.
- `BOT_TOKEN`, `DB_PASSWORD`, `TELEGRAM_WEBHOOK_SECRET`: never in Git, Postman, logs or
  tickets. Under `prod` the app refuses to start without a valid webhook secret
  (32–256 of `A-Z a-z 0-9 _ -`, e.g. `openssl rand -hex 32`) and an https `MINIAPP_URL`.
  `TELEGRAM_BOT_MODE` stays `webhook` (polling refuses to start outside `dev` and `staging`).
- `SPRING_PROFILES_ACTIVE=prod,atmos`. `FakePaymentProvider` refuses to start under
  `prod`, and the `atmos` profile wires `AtmosPaymentProvider`, which refuses to start
  without `ATMOS_BASE_URL`, `ATMOS_CONSUMER_KEY`, `ATMOS_CONSUMER_SECRET` and
  `ATMOS_STORE_ID` (`ATMOS_PLATFORM_RECIPIENT_ID` is needed before a team-game fee can be
  paid out, not to start). **`prod` also requires `ATMOS_ENVIRONMENT=production`** and
  refuses to start on the sandbox — which answers on the same host, so nothing else can
  tell them apart. Set `CARD_TOKEN_KEY` (`openssl rand -base64 32`)
  and keep it: losing it makes every saved card unusable. Each stadium owner's signed
  contract and ATMOS recipient id are entered by an admin
  (`PUT /api/admin/users/{id}/legal-details`) — a stadium cannot be approved before
  that. Settle the "Open ATMOS
  questions" (see "Payments") against the real API first.
- The Payme/Click hosted checkout and its unsigned webhooks are **removed** (they could
  confirm a booking nobody paid for). `/webhooks/telegram` is the only public path under
  `/webhooks`; anything else there needs a JWT and does not exist.
- `ATMOS_PLATFORM_RECIPIENT_ID` is **required** under `prod`: the app refuses to start
  without it, because every team game would be refused.

## Build and run

- Run the packaged jar (`./mvnw clean package`, then `java -jar target/*.jar`),
  not `spring-boot:run`. The repackaged jar leaves out `spring-boot-devtools`,
  whose automatic restarts and dev defaults must not run in production.
- Run as an unprivileged service user under systemd (or a container) with
  `Restart=on-failure`.
- **Exactly one instance.** The `@Scheduled` jobs (booking expiry, game timeouts,
  reminders, series, promotions, completion) run on every instance, and
  `LoginRateLimiter` keeps its counts in memory. A second instance needs ShedLock
  (or similar) and a shared rate limiter first. (The bot's pending deep links,
  `StartPayloads`, are in memory too; its update dedupe is in the database and safe.)

## Database

- The app connects as a dedicated role that owns the `minipolya` database — not
  the `postgres` superuser. `btree_gist` and `pgcrypto` are trusted extensions, so
  the owner can create them during the Liquibase run.
- Liquibase applies pending changesets on startup; take a backup before deploying
  a release that contains new ones.
- Back up `UPLOADS_DIR` (stadium photos) together with the database: photo rows point
  at files there. Put it on persistent storage, not inside the release directory.
- Automated daily backups (`pg_dump` or PITR) and a restore you have actually tried.
- PostgreSQL listens only on localhost / the private network, with TLS if it is on
  another host.

## Application settings worth checking

- CORS is off by default (`CORS_ALLOWED_ORIGINS` empty): no CORS header is sent, so
  browsers only allow same-origin calls. Either serve the admin panel and the Mini App
  from the API's origin (via Nginx), or set `CORS_ALLOWED_ORIGINS` to exactly those
  origins, comma-separated (e.g. `https://admin.minipolya.uz,https://app.minipolya.uz`)
  — never `*`. It then covers `/api/**` (methods GET, POST, PUT, PATCH, DELETE,
  OPTIONS; headers Authorization, Content-Type; no credentials; preflights cached
  3600 s). Preflights pass without a JWT; other origins get 403; `/webhooks/telegram` never
  has CORS.
- Logging at `INFO`, `spring.jpa.show-sql: false` (already). Check that no log line
  carries tokens, card numbers or passwords before raising any level to DEBUG.
- `server.error.include-stacktrace` stays at its default (`never`);
  `GlobalExceptionHandler` already answers 500 with a generic message.
- Rate-limit `/api/auth/**` in Nginx too (`limit_req`) — a cheap outer layer in
  front of the in-app limits.

## After the first deploy

On the Compose production server, follow environments.md's "First-time setup: production"
steps 8–12 and its **Go-live checklist**: first admin, backups (off-server copy and a restore
test), the ATMOS go-live check, the business setup — and `card_payments_enabled` stays
`false` until fiscal receipts are verified with ATMOS.

- Create the first admin with the SQL in "Admin accounts" and sign in. Passwords
  are changed only with the reset SQL there, never through the panel.
- Point the Telegram bot webhook at `https://<domain>/webhooks/telegram` **with the
  secret** (without it every update is refused with 403), and the Mini App URL at the
  HTTPS origin:

  ```bash
  curl -s "https://api.telegram.org/bot$BOT_TOKEN/setWebhook" \
    -d "url=https://<domain>/webhooks/telegram" \
    -d "secret_token=$TELEGRAM_WEBHOOK_SECRET" \
    -d 'allowed_updates=["message","callback_query"]'
  ```

  On the Compose prod server `deploy/set-telegram-webhook.sh` does exactly this, reading
  the token and secret from `.env` without putting them on a command line; check with
  `./set-telegram-webhook.sh info` (`getWebhookInfo`). The description, commands and menu button set
  themselves on startup.
- Smoke-test: sign in via Telegram, list stadiums, admin sign-in, and check that
  the audit log shows the real client IP and not Nginx's.

