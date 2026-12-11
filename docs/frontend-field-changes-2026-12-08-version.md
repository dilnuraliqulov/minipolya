# Frontend changes — 2026-12-08: `/api/version`, prebuilt images, runtime settings

For `minipolyaFrontend`. The full contract is in this repo's `docs/claude/environments.md`,
"What this repo expects from the web image".

## New endpoint: `GET /api/version`

Public (no JWT), the usual envelope, three strings:

```json
{ "success": true,
  "data": { "commit": "<full 40-char sha or 'unknown'>",
            "built": "2026-12-08T10:15:30Z",
            "env": "staging" },
  "message": null }
```

`env` is `staging`, `prod`, `dev` or `local`. Show it (e.g. in the profile / about screen or
the admin panel footer) next to the frontend's own build commit. Nothing else is returned and
nothing is secret.

## The web image: prebuilt, configured at runtime

- Published as `ghcr.io/dilnuraliqulov/minipolya-web` (linux/amd64), tags `sha-<7>`,
  `staging`, `vX.Y.Z`, `prod` — the same scheme as the backend.
- The servers no longer build it, so **no environment-specific value may be a build-time
  `VITE_*`** any more. The container gets them as environment variables and must expose them
  to the apps at start-up (e.g. a generated `/runtime-config.js`):

  | Old build argument | New runtime variable |
  |---|---|
  | `VITE_TELEGRAM_BOT_USERNAME` | `BOT_USERNAME` |
  | `VITE_TELEGRAM_APP_NAME` | `MINIAPP_SHORT_NAME` |
  | `VITE_TELEGRAM_SUPPORT_USERNAME` | `SUPPORT_USERNAME` |
  | `VITE_YANDEX_MAPS_API_KEY` | `YANDEX_MAPS_API_KEY` |
  | — | `APP_ENV` (`staging` / `prod`), `SITE_HOST` |

- `VITE_API_URL` stays empty: the API is always `/api` on the same origin.
- The Caddyfile stays in the backend repo (`deploy/Caddyfile`) and is mounted over the
  image's own at `/etc/caddy/Caddyfile`. New route there: `/webhooks/telegram` → backend.
