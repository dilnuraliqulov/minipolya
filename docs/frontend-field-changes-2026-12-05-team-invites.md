# Frontend field changes — 2026-12-05: team invite links

Details: `docs/claude/teams.md`, "Members and invites".

- `POST /api/teams/invite/{code}/join` — the join (no body, no phone needed); the old
  `POST /api/teams/join { code }` still works.
- `POST /api/teams/{id}/invite/regenerate` — renew (leader only); `POST /api/teams/{id}/invite`
  still works. The old link stops working at once.
- `GET /api/teams/invite/{code}` adds `isLeader` and `leaderFirstName`.
- `TeamDetailResponse.membersCanInvite` (boolean, always present); `PATCH /api/teams/{id}`
  `{ "membersCanInvite": true|false }` (leader). `level` on that PATCH is now optional; an
  empty body is still 400.
- `GET /api/teams/{id}/invite` answers members too when `membersCanInvite`.
- Coded errors: 404 `INVITE_INVALID`, 409 `ALREADY_MEMBER`, 429 `TOO_MANY_ATTEMPTS`
  (10 look-ups and joins a minute per user and per address).
- Notification type `team_member_joined`, `referenceType: "team"`, `referenceId` = team id.
- Audit actions `TEAM_INVITE_REGENERATED`, `TEAM_INVITE_SHARING_CHANGED`,
  `TEAM_JOINED_BY_INVITE` (fields `oldLinkRevoked`, `membersCanInvite`, `memberJoined`).
