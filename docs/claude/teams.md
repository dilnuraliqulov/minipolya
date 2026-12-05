# Teams

> Part of the MiniPolya CLAUDE.md doc set. **Read this before touching teams, members or invite links.**
> The hard rules stay in `CLAUDE.md`. A quoted cross-reference (`see "X"`) may point at a
> section in another file in this folder — the map is [README.md](README.md).

## Teams

A team has one leader (who also holds a `team_members` row, role `leader`) and members;
`TeamService`. There is no team size limit, and a user may belong to several teams.

### The level (changeset 054)

`teams.level` is how seriously a team plays: **`havaskor`** (friends), **`orta`** (regular)
or **`professional`** (tournament). `entity/TeamLevel`, a `CHECK` on the column, lowercase on
the wire like every other enum here; the clients translate the three words for display.

- **Required when a team is created** (`CreateTeamRequest.level`); anything that is not one
  of the three is 400 `Unknown team level: …` from `TeamLevel.fromValue`, before anything is
  written.
- **Changed afterwards only by the leader**: `PATCH /api/teams/{id}` `{ "level": "orta" }` →
  `TeamDetailResponse`, "Team updated"; anyone else 403 "Only the team leader can perform
  this action". It writes **one** `TEAM_LEVEL_CHANGED` entry (PLAYER actor, entity type
  `team`, label the team's name, `level` old → new) — and **none** when the chosen level is
  the one the team already has.
- **The column is nullable.** Every team created before the changeset has no level, which
  the apps read as "not set" and the leader is nudged to fix. Nothing else about such a team
  changes, and it may still create, join and play.
- **It never bars a game.** A team of any level may challenge or accept any other; the app
  only asks the joining captain to confirm a mismatch.
- It is returned wherever a team is shown: `level` on `TeamResponse` and
  `TeamDetailResponse`, `teamLevel` on `GameTeamResponse` and on each chat message,
  `waitingTeamLevel` on `GameChallengeResponse`. See the board's `level` filter in
  [team-games.md](team-games.md).

### What the team page reads

`GET /api/teams/{id}` carries two figures beyond the team itself, so the Mini App's team page
never counts anything of its own:

- `gamesPlayed` — confirmed team games of this team whose hour has started
  (`GameRepository.countPlayedTeamGames`). Nothing sets `games.status = 'completed'` yet, so
  "played" is "confirmed and in the past" — the only honest count the data supports.
- `upcomingGame` — the soonest team game ahead of it, waiting or confirmed
  (`TeamUpcomingGameResponse`: `gameId`, `startsAt`, `status`, `stadiumName`,
  `opponentName`). `opponentName` is **absent while an opponent is still awaited**; the card
  says so rather than inventing one.

### Members and invites

The leader adds a member by user id
(`POST /api/teams/{id}/members`, already a member → 400), or shares an **invite link**
(R32, changeset 043 `teams.invite_code`, unique, null until first asked for):
`https://t.me/<bot>/<app>?startapp=team_<code>`. The code is 128 random bits, base64url,
22 characters — fits Telegram's start parameter (`[A-Za-z0-9_-]`, 64 at most) and cannot be
guessed. It carries no team or user id. **It never expires**, so there is no `INVITE_EXPIRED`.
There is **no team size limit** (no `TEAM_FULL`) and **a user may be in several teams**.

| Endpoint | Who | Answer |
|---|---|---|
| `GET /api/teams/{id}/invite` | leader; a member when `membersCanInvite` | `{ code }` — created on first request |
| `POST /api/teams/{id}/invite/regenerate` (also `POST /api/teams/{id}/invite`) | leader only | `{ code }`, "Invite link renewed" — a new code; the old link stops working **at once** (look-up is by the current code). Audited `TEAM_INVITE_REGENERATED` |
| `PATCH /api/teams/{id}` `{ "membersCanInvite": true }` | leader | members may see and share the link (changeset 061, default off); audited `TEAM_INVITE_SHARING_CHANGED`. Only the leader ever renews |
| `GET /api/teams/invite/{code}` | anyone signed in | `{ team: TeamResponse, isMember, isLeader, leaderFirstName }` — public team info only (name, level, member count), never a phone |
| `POST /api/teams/invite/{code}/join` (also `POST /api/teams/join` `{ code }`) | anyone signed in, **no phone needed** | `TeamDetailResponse`, "Joined team" — added as a `member`. Audited `TEAM_JOINED_BY_INVITE`; the leader is told (`team_member_joined` notification, in the app and by the bot: "<first name> jamoangizga qoʻshildi", in the leader's language) |

**Coded errors**: 404 `INVITE_INVALID` "Invite not found" (unknown or renewed code; logged
`[invite] unknown or renewed code tried by user=…`, never the code); 409 `ALREADY_MEMBER`
"User is already a member of this team"; 429 `TOO_MANY_ATTEMPTS` (`data.minutesRemaining`).
Non-leader on the leader-only endpoints → 403 "Only the team leader can perform this
action"; unknown team → 404 "Team not found". The code never appears in a team response or
an audit entry. The add-member endpoint keeps its 400 for "already a member".

**Rate limit** (`service/InviteRateLimiter`, in memory): at most **10 look-ups and joins a
minute per user and per address** (the address is the real client's: the deployed `staging`
profile trusts Caddy's `X-Forwarded-For`), and per Telegram user for the bot's
`/start team_<code>`. A refusal is logged with who and where, never the code. Many players
behind one carrier NAT share an address; raise `MAX_PER_MINUTE` if that ever bites.

**In the bot**: `/start team_<code>` answers with the team's name and a `web_app` button
"⚽ Jamoaga qoʻshilish" that opens the Mini App on the same join screen
(`MINIAPP_URL?startapp=team_<code>`); an unknown or renewed code gets "Bu havola endi
ishlamaydi. Jamoa sardoridan yangisini soʻrang." and the open button. See `telegram-bot.md`.

**Leaving.** `DELETE /api/teams/{id}/members/{userId}` is the leader removing a member **or
a member leaving of their own accord** — the same row disappears either way, so it is the
same call. Anyone removing anybody else → 403. The **leader** is never removed this way,
whoever asks: 400 "The leader cannot be removed; delete the team instead".

Audited team actions: `TEAM_LEVEL_CHANGED` (above), `TEAM_INVITE_REGENERATED`,
`TEAM_INVITE_SHARING_CHANGED` and `TEAM_JOINED_BY_INVITE`; creating, adding by id and leaving
are not audited yet.


Manual test list: [team-invite-test.md](team-invite-test.md).
