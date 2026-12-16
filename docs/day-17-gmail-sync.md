# Day 17 — Gmail metadata synchronization

**Status:** Phase 1 merged into `dev` (PR #28). Phase 2 implemented by AD after the PO
approved D1–D7 and E1, committed as `abd6fe0` on `feat/day17-phase2`, and **tested in DEV by
AT on 2026-12-14, 2026-12-15 and 2026-12-16: all cases OK** (section 9.6). V18 is applied in
DEV only (2026-12-14 17:03:43 UTC, PO authorization); TEST and PROD wait for their own
authorization. Functional approval belongs to AF and the PO.

Scope (roadmap, Day 17): paginated metadata sync, no duplicates, retention policy;
`email_records` populated without importing the whole mailbox. No bodies, no attachments,
no new scopes (`gmail.metadata` only).

## 1. Phases

| Phase | Content | Status |
|---|---|---|
| 1 | Connect audit event; reduced `REVOKED` response; proposals for identity, uniqueness, disconnection, retention and V18 | Delivered, see sections 2–5 |
| 2 | `email_records` persistence, paginated sync, V18 script, token refresh, minimal sync UI, tests; case 8 (`REAUTH_REQUIRED`) moved here by AF | Implemented (`abd6fe0`), automated tests green; V18 applied in DEV only; AT cases in DEV all OK (section 9.6) |
| 3 | Disconnect confirmation (reloads the status when it opens: a second tab can show a revoked connection as connected, DEV 2026-12-11 13:13:46), OAuth history regression test, panel location proposal, sync audit proposal, PROD observations, docs and checklist | Not started |

## 2. Priority tasks of 8 December (done)

### 2.1 Audit event on connect

Every successful Google connection writes one `audit_events` row in the **same transaction**
as the `connected_accounts` save, so there is never an event without a connection or a
connection without an event. A rejected callback (conflict, missing scopes, invalid state)
writes nothing.

| Column | Value |
|---|---|
| `event_type` | `GMAIL_CONNECT` |
| `entity_type` | `GMAIL` |
| `entity_id` | `connected_accounts.id` |
| `action` | `CONNECT` |
| `details.connection` | `NEW`, `RECONNECTED` (same identity after `REVOKED`), `IDENTITY_CHANGED` (other identity after `REVOKED`), `REAUTHORIZED` (after `REAUTH_REQUIRED`), `RENEWED` (consent again while `CONNECTED`) |
| `details.previousStatus` | `NONE`, `CONNECTED`, `REAUTH_REQUIRED` or `REVOKED` |
| `details.grantedScopes` | Scopes granted by Google |
| `details.refreshTokenStored` | `true` / `false` |

Never in the event: email, Google `sub`, tokens, ciphertext, OAuth code or `state`.

Note: `GMAIL_DISCONNECT` keeps `entity_id = null` (Day 16, unchanged). `GMAIL_CONNECT` sets
the connection id because it is known after the save; AP/AF can ask to align both.

### 2.2 Reduced status response

`GET /api/gmail/connection/status` keeps one shape; fields a state does not need are `null`.

| Field | `CONNECTED` | `REAUTH_REQUIRED` | `REVOKED` |
|---|---|---|---|
| `id`, `provider`, `status`, `connectedAt` | yes | yes | yes |
| `accountEmail` | yes | yes (identity to authorize again) | `null` |
| `providerAccountId` | yes | `null` | `null` |
| `grantedScopes` | yes | `null` | `null` |
| `tokenExpiresAt` | yes | `null` | `null` |

`REAUTH_REQUIRED` was reduced too (only the email is needed there); the frontend never read
`providerAccountId`, `grantedScopes` or `tokenExpiresAt`.

Frontend: `gmailConnectionStatusSchema` is now a discriminated union on `status`, so a
`REVOKED` response that still carries identity data, or a `REAUTH_REQUIRED` one without the
email, fails validation. It also uses the shared `uuidSchema` (ADR-0007).

Panel by state:

| State | Shown | Action |
|---|---|---|
| `CONNECTED` | Estado «Conectada», Cuenta (email) | «Desconectar» |
| `REAUTH_REQUIRED` | Estado «Reautorización necesaria», Cuenta (email) | «Reautorizar Google» |
| `REVOKED` | Estado «Revocada», no account row | «Conectar Google» (was «Reautorizar Google»: any identity can be linked after `REVOKED`, and no email is shown) |
| No row | «No hay ninguna cuenta de Google conectada.» | «Conectar Google» |

### 2.3 Diagnostic log for missing scopes (requested by AF, 2026-12-11)

Context: `missing_scopes` rejections in PROD and DEV, intermittent, cause not confirmed
(Day 16, observation 2; current count and pattern in "Pattern after the DEV checks" below).
No change to the scopes requested, the OAuth flow or the panel message.

The single `missing_scopes` reason is split by the check that failed:

| Reason | Check in `GmailOAuthService.completeAuthorization` | Google called |
|---|---|---|
| `missing_requested_scopes` | The saved authorization request lacks a baseline scope | No (the code is not exchanged) |
| `missing_granted_scopes` | Google's token response lacks a baseline scope | Token exchange only; no user info, no connection |

Both write one WARN line with the scope names:

```
Gmail OAuth callback rejected: reason=missing_granted_scopes requestedScopes=openid,email,gmail.metadata grantedScopes=email,userinfo.email,openid missingScopes=gmail.metadata userId=<Fluxis user id>
Gmail OAuth callback rejected: reason=missing_requested_scopes requestedScopes=openid,email grantedScopes=not_exchanged missingScopes=gmail.metadata userId=<Fluxis user id>
```

- `requestedScopes`: the saved request. `grantedScopes`: Google's token response as
  returned (before the `userinfo.email` → `email` alias is applied); `not_exchanged` when
  the code was not exchanged; `none` when Google returned no scope. `missingScopes`: the
  result of the validation, the baseline scopes that were absent.
- Scope names only, through an allowlist of known Google scope names; any other value is
  logged as `other`. No email, Google `sub`, token, code, `state` or secret. `userId` is
  the internal Fluxis user id, as in the other rejection lines.

**AT check in DEV (after the PO rebuilds `env-dev`):** when a Google consent ends in the
generic error «No se pudo completar la autorización de Google.», the `env-dev` log has one
WARN line `Gmail OAuth callback rejected: reason=missing_granted_scopes` (or
`missing_requested_scopes`) with `requestedScopes`, `grantedScopes` and `missingScopes`,
and nothing else from that callback at WARN level. Expected for the known pattern:
`grantedScopes` without `gmail.metadata` and `missingScopes=gmail.metadata`. Images built
before the fix in section 2.4 also write the full callback URL at DEBUG: with them, filter by
`reason=` when collecting evidence.

#### Evidence: first capture in DEV (2026-12-12)

`env-dev` rebuilt by the PO at 11:39 CET with the diagnostic log (previous image kept as
`env-dev-pre-diag`). WARN line from the `env-dev` log (Fluxis user id shortened here):

```
2026-12-12T10:45:41Z WARN Gmail OAuth callback rejected: reason=missing_granted_scopes requestedScopes=openid,email,gmail.metadata grantedScopes=openid,userinfo.email missingScopes=gmail.metadata userId=a34c546c…
```

Context (read-only queries on `postgres-dev`, masked; CET):

| CET | Event | Evidence |
|---|---|---|
| 11:45:10–11 | Disconnect of the DEV connection `cc11…68ee` (`tfl***@gmail.com`) | `GMAIL_DISCONNECT`, `REMOTE_REVOCATION_CONFIRMED`; row `REVOKED` |
| 11:45:16 – 11:45:40 | Google account chosen on the consent screen | **Not determined.** The PO does not remember which account was chosen, and the rejection happens before Fluxis reads the identity, so neither the log nor the database records it. It must not be read as the disconnected account or as an account new to Fluxis |
| 11:45:16 | New authorization request | Saved request: `openid,email,gmail.metadata` |
| 11:45:40 | Google redirects back | `scope` on the callback URL: `email userinfo.email openid` (DEBUG log, only this parameter read) |
| 11:45:41 | Rejection | The WARN line above; the only callback WARN line since the rebuild. No audit event; the connection stays `REVOKED` |

Result:

- The rejection comes from the **granted** check (`missing_granted_scopes`), not from the
  saved request: Fluxis asked for `gmail.metadata` and Google's token response did not
  include it. This is the sixth case and the first one logged with the scope names.
- The token response granted `openid,userinfo.email`; the callback URL listed
  `email userinfo.email openid`. Both lack `gmail.metadata`, so the two Google sources
  agree.
- The line has only scope names and the Fluxis user id: no email, `sub`, token, code or
  `state`.
- The Google account used is not determined (see the table above).
- Cause still not confirmed.

#### Pattern after the DEV checks (2026-12-13)

- On 2026-12-13 a second Google account, revoked before, connected **on the first attempt
  twice in a row** (19:22:45 and 19:27:23 CET, the second on the rebuilt `env-dev`). So the
  earlier description "the first consent fails and the next one works" no longer holds.
- Current description: **intermittent**. Six `missing_scopes` rejections (two in PROD, four
  in DEV) and at least two connections that worked on the first attempt after a revocation.
  Cause not known.
- Still proven: when it fails, it is Google that does not grant `gmail.metadata`. Fluxis
  requested it every time (saved request), and the scope Google returned lacked it (callback
  URL in the three 2026-12-11 DEV cases, token response in the 2026-12-12 case).

### 2.4 DEV callback logging (requested by AF, 2026-12-12)

**Problem.** `application-dev.yml` set `org.springframework.security: DEBUG`. At DEBUG,
Spring Security's `FilterChainProxy` writes every request URL with its query string
(`Securing GET /api/gmail/oauth/callback?code=…&state=…` and `Secured GET …`), so the
single-use authorization code and the `state` reached the DEV log. Only DEV: TEST sets
Spring Security to WARN and PROD has no DEBUG level (AT: 0 such lines in their containers).

**Fix.** The DEBUG level is removed from `application-dev.yml`; Spring Security stays at its
default (INFO) in every profile. The whole level is removed rather than only
`FilterChainProxy`: other Spring Security loggers also write the full URL at DEBUG (for
example the request cache, "Saved request …", for a callback without a session), so muting a
single logger would not be reliable.

**Other loggers checked** (code and configuration, all profiles):

| Source | Result |
|---|---|
| Spring Security | Was the only source (DEV DEBUG). Fixed |
| Tomcat access log | Not enabled (`server.tomcat.accesslog` not set) |
| Request logging filters (`CommonsRequestLoggingFilter`, `spring.mvc.log-request-details`) | None |
| `RestClient` calls to Google (token exchange, user info, revocation) | No interceptor or logger; `org.springframework.web` at default INFO, which does not log requests or bodies |
| Hibernate SQL and bind values | Not enabled |
| Application loggers | `GmailOAuthController`: reason codes, allowlisted values and the Fluxis user id only. `LoggingAuthenticationEntryPoint`: booleans only. `GlobalExceptionHandler`: not involved in the callback |
| Live DEV log, 2026-12-12 | Lines with a `code=`/`state=` value or a token pattern (`ya29.`, `1//0`, `access_token`, `refresh_token`), counted by logger without printing values: 2, both `FilterChainProxy` (one `Securing`, one `Secured`) |

**Existing log lines (proposal; the operation is the PO's).** The only callback with `code`
and `state` in a DEV log is in the current `env-dev` container (its log lives with the
container). The code is single-use and already exchanged, and the `state` was consumed in
the database, so neither can be replayed. Proposal: when the PO rebuilds `env-dev` with this
fix, the backend container is recreated and that log is discarded with it; no other step is
needed. Checked: no copy of a `code` or `state` value in `docs/`, `docs/local-evidence/` or
AD's working files.

**Regression test.** `DevProfileCallbackLoggingIT` starts the application with the `dev`
profile (PostgreSQL in Testcontainers, DEV seeder replaced by a mock) and checks that:

- Spring Security and `FilterChainProxy` are not at DEBUG;
- a callback without a session, an authenticated callback and a Google error callback,
  sent with a synthetic `code` and `state` in the query string, leave neither value in the
  log.

With the old DEV configuration all four tests fail (15 `FilterChainProxy` lines with the
synthetic values); with the fix they pass.

**`userId` in the rejection lines (justification).** Every rejection line, including the
diagnostic one, logs `userId`: the internal Fluxis user UUID. It is kept because:

- it is the only way to match a rejection with that user's `oauth_authorization_requests`
  and `audit_events` rows, which is how every case in this document was diagnosed;
- it is a pseudonymous internal key: it is not the email, the Google `sub` or any Google
  value, and nothing outside the Fluxis database links it to a person;
- the same id is already stored with every audit event of that user.

If AF/AP decide to replace it, it changes in all rejection lines at once (they share
`userIdForLog()` in `GmailOAuthController`, and `LoggingAuthenticationEntryPoint` logs no
user id).

**AT check in DEV (after the PO rebuilds `env-dev`):** one Google connection attempt; the
`env-dev` log has no line containing `code=` or `state=` with a value, and the callback leaves
at most one `Gmail OAuth callback rejected` WARN line (none if it connects).

**Result (AT, 2026-12-13): OK.** `env-dev` recreated by the PO with image `5eca4f563768`,
started at 19:25:01 CET. One connection at 19:27:23 CET went through the new container; its
log has 0 lines with `DEBUG`, `code=`, `state=`, `FilterChainProxy` or `oauth/callback`. The
old log, with the callbacks of 2026-12-12 11:45 and 2026-12-13 19:22, was discarded when the
container was recreated. Vitest 40/40 (earlier timeouts were due to low RAM on the machine).

## 3. Gmail API constraints with `gmail.metadata`

- `users.messages.list` works, with `maxResults` (≤ 500), `pageToken` and `labelIds`. The
  `q` search parameter is **rejected** with this scope: no `newer_than:` filters.
- `users.messages.get` with `format=metadata` and `metadataHeaders` returns `id`,
  `threadId`, `labelIds`, `internalDate`, `historyId` and the requested headers. No body.
- `users.history.list` (`startHistoryId`) works with this scope. Google keeps history for a
  limited time (documented as at least about a week, sometimes less); an expired
  `startHistoryId` returns `404` and requires a new full (limited) sync.
- `users.getProfile` returns the current mailbox `historyId`.
- `messages.list` returns newest first in practice, but Google does not guarantee a strict
  order. A date cut-off must be applied in code on `internalDate`, not used as the only
  stop condition.
- Quota: per-user rate limit in quota units (list and get cost a few units each). `429`
  and `5xx` are transient.

## 4. Proposals for PO decision (sections 2.1–2.3 of the brief)

### D1 — Identity and uniqueness (2.1)

Gmail message ids are unique only inside one mailbox. Proposed key:

```
UNIQUE (connected_account_id, provider_account_id, gmail_message_id)
```

- `connected_account_id` ties the record to one Fluxis user's connection (and to the user
  through `connected_accounts.user_id`).
- `provider_account_id` (Google `sub`) separates identities that reuse the same connection
  row after `REVOKED` (allowed since Day 16).
- `gmail_message_id` alone is never the key.

Inserts use `INSERT … ON CONFLICT DO NOTHING` on that key, so a repeated or concurrent sync
cannot create duplicates; the database constraint is the final guard, not the code.

Every read of `email_records` filters by the current user **and** by
`provider_account_id = connected_accounts.provider_account_id`, so records of a previous
identity are never shown even if they still exist.

### D2 — Disconnection and identity change (2.2)

| Option | Disconnect | Same account again | Other account |
|---|---|---|---|
| A. Delete | Delete the connection's records | Starts empty, new limited sync | Starts empty |
| B. Keep under the old identity | Keep, hidden | Shown again | Hidden, kept until retention expires |
| C. Separate by `provider_account_id` only | Keep | Shown again | Hidden; isolation depends on every query filtering correctly |

**AD recommends A**, with the composite key of D1 kept as defense in depth:

- Disconnecting is the user withdrawing consent; keeping Gmail-derived data after that is
  hard to justify (`gmail-integration.md`: minimize metadata, deletion per user).
- An identity change is only possible after `REVOKED`, so with A the old identity has no
  records left when the new one is linked: isolation does not depend on query filters.
- Reconnecting the same account costs one limited sync.
- `REAUTH_REQUIRED` is not a disconnection: records are kept and stay visible (read-only);
  sync is refused until the user authorizes again.

Deletion happens after local credential cleanup in the disconnect flow. If it fails, the
disconnect still succeeds and the records stay hidden by the `REVOKED` status; the next
connection deletes leftovers of a different `provider_account_id` before syncing.

**Irreversible:** A deletes data. Not implemented until the PO approves it.

### D3 — Retention (2.3)

Proposal:

| Item | Proposal |
|---|---|
| Window | 90 days by message date (`internal_date`) |
| Import | Only messages inside the window; older ones are skipped in code |
| Expiry | Records with `internal_date` older than the window are deleted |
| When | At the start of every sync, and in a daily purge job (D6) |
| Disconnect | All records of the connection deleted (D2-A) |
| Identity change | Nothing to keep (D2-A); sync state reset |
| Reconnect, same account | Starts empty; new limited sync of the window |
| `REAUTH_REQUIRED` | Records kept; the daily purge still applies the window |
| Fluxis user deleted | `ON DELETE CASCADE` through `connected_accounts` |

The window (D3) and the purge job (D6) are separate decisions; 30 days is a reasonable
smaller alternative for a portfolio project.

### D4 — Which metadata is stored

| Option | Columns |
|---|---|
| Minimal | message id, thread id, `internal_date`, Gmail label ids |
| Minimal + headers (recommended) | the above + `from_address`, `from_name`, `subject` |

Day 18 shows emails in folders by label and Day 22–23 classify them; without sender and
subject the list is not usable. Neither option stores `snippet`, bodies, attachments,
`To`/`Cc` or other headers. Sender and subject are personal data: they never go to logs,
audit details or evidence.

### D5 — Sync limits

- Default cap: **200 messages per run** (configurable, hard max 500), plus the D3 window.
- First sync: newest messages until the cap or the window is reached. Older messages are
  never imported; the UI says so («Se han importado los N mensajes más recientes»).
- Next syncs: incremental through `history.list` from the stored `historyId`
  (`messageAdded`; `messageDeleted` deletes the local record). If Google answers `404`
  (history expired), a new limited full sync runs.
- Synchronous request: `POST /api/gmail/sync` runs the sync and returns the result; with the
  cap it stays within seconds. An asynchronous job with polling is the alternative if the
  PO prefers higher caps.

### D6 — Scheduled purge

The brief forbids scheduled sync and scheduled token refresh, not a local purge. Proposal: a
daily job that deletes expired `email_records` without calling Google. Alternative: purge
only at the start of each sync (then data of a user who never syncs again stays). Needs a
PO decision.

### D7 — Sync state storage

Proposal: a new table `gmail_sync_states` (one row per connection) instead of new columns
on `connected_accounts`:

- `connected_accounts` (Day 16) keeps its CHECK constraints and its approved behavior.
- Sync state has its own lifecycle: reset on identity change, delete on disconnect.
- The row stores `provider_account_id`; if it differs from the connection's current one the
  state is ignored and recreated, so a previous identity's `historyId` is never reused.

## 5. V18 (final script)

The draft that was here is replaced by the final script, written after the PO decisions of
2026-12-14:

- Script: `backend/src/main/resources/db/migration/V18__create_email_records_and_gmail_sync_states.sql`.
- Pre-checks, post-checks, rollback and the dependency review requested by AF:
  [docs/migrations/V18-email-records-and-gmail-sync-states.md](migrations/V18-email-records-and-gmail-sync-states.md).

Changes from the draft: named constraints (as in V17), and `last_mode` and `last_deleted`
in `gmail_sync_states`. The draft's rollback "restore the pre-V18 backup after syncs" is
**withdrawn**: the PO decided that V18 is rolled back only by dropping the two new tables
and deleting the V18 row of `flyway_schema_history`, and that the full backup is never
restored in PROD.

## 6. Token refresh (implemented in Phase 2)

- Refresh only inside a sync, when the access token is expired (with a short margin) or
  Gmail answers `401`. No scheduled refresh.
- `invalid_grant` → `requireReauthorizationForCurrentUser()` (Day 16) → `REAUTH_REQUIRED`;
  the sync fails with `REAUTH_REQUIRED`.
- `429`, `5xx` and network errors are transient: the state does not change; the sync is
  recorded as `FAILED` with a stable code.
- If Google returns no new refresh token, the stored one is kept; an absent value never
  overwrites a valid one.
- Concurrency: the refresh reads and writes the connection row under a row lock
  (`SELECT … FOR UPDATE`), so two refreshes cannot overwrite each other.

## 7. Sync audit (approved as E1, implemented in Phase 2)

One `GMAIL_SYNC` / `SYNC` event per run, `entity_id` = connection id, details: `mode`
(`FULL` / `INCREMENTAL`), `result` (`SUCCEEDED` / `FAILED`), `processed`, `inserted`,
`duplicates`, `errors`, `limitReached`, `errorCode`. No subjects, senders, message ids or
content. Approved by the PO as E1 (2026-12-14); implemented with two more counts, `expired`
and `skipped`, and `historyReset` (section 9.2).

## 8. Decisions

**Confirmed by the PO on 2026-12-14**, as recommended below, with the functional acceptance of
AF (2026-12-13). Details the PO added: D2-A accepted expressly, including the irreversible
deletion of a connection's synced metadata when it is disconnected (nothing is deleted in
`REAUTH_REQUIRED`); D3 and D5 configurable in DEV and TEST to test expiry and paging by
hand; D4 sender and subject never in logs, audit or evidence.

| Id | Question | AD recommendation (approved) |
|---|---|---|
| D1 | Unique key `(connected_account_id, provider_account_id, gmail_message_id)` | Approve |
| D2 | Records on disconnect / identity change | A: delete on disconnect |
| D3 | Retention window | 90 days by `internal_date` (or 30) |
| D4 | Stored metadata | Minimal + `From` and `Subject` |
| D5 | Limits and execution | 200 messages per run, synchronous request |
| D6 | Scheduled local purge | Approve a daily purge |
| D7 | Sync state storage | New table `gmail_sync_states` |
| E1 | Sync audit event (section 7) | Approve |

## 9. Phase 2 (implemented 2026-12-14)

Branch `feat/day17-phase2`, commit `abd6fe0`. No environment operation and no git by AD.
**V18 is applied in DEV only** (2026-12-14 17:03:43 UTC, run by the PO); building a backend
image from this branch applies it on startup in any other environment (see the warning in
the V18 document).

### 9.1 API

| Method and path | Result |
|---|---|
| `POST /api/gmail/sync` (session + CSRF) | Runs one sync and returns the counts (`200`, `status` `SUCCEEDED` or `FAILED` with a stable `errorCode`). `409` with `code` `NOT_CONNECTED`, `REAUTH_REQUIRED` or `SYNC_IN_PROGRESS` before any Google call |
| `GET /api/gmail/sync/status` (session) | Last run of the current connection and identity, stored count, cap and window. `204` without a connection or when `REVOKED` |

Responses carry counts, modes, dates and codes only: never message ids, senders, subjects or
tokens.

### 9.2 Behavior per decision

| Decision | Implementation |
|---|---|
| D1 | `INSERT … ON CONFLICT … DO NOTHING` on `ux_email_records_account_identity_message`. Every read and count filters by connection **and** current `provider_account_id`. Before reading Gmail, a run checks which message ids are already stored and does not read them again |
| D2-A | Disconnect: after the local credential cleanup, the records and the sync state of the connection are deleted (`GMAIL_DISCONNECT` details: `emailRecordsDeleted` count, or `emailRecordsDeletion: FAILED`, which does not undo the disconnect). Any new connection after `REVOKED` deletes leftovers in the same transaction, so it always starts empty. A run deletes leftovers of another identity before importing. `REAUTH_REQUIRED` keeps the records (visible, no sync) |
| D3 | 90 days by `internal_date`. Older messages are never stored; expired records are deleted at the start of every run and by the daily purge. DEV/TEST: `GMAIL_SYNC_RETENTION_DAYS` |
| D4 | Message id, thread id, `internal_date`, label ids, `From` split into `from_address` / `from_name`, `Subject` (cut to the column length in characters). Gmail's snippet is never read into the model |
| D5 | At most 200 message ids per run (DEV/TEST: `GMAIL_SYNC_MAX_MESSAGES_PER_RUN`; hard max 500, the backend does not start above it). Page size 100 (DEV/TEST: `GMAIL_SYNC_PAGE_SIZE`). PROD's Compose passes neither, so PROD stays at 200 and 100. Synchronous request |
| D6 | `GmailRetentionPurgeJob`, daily at 03:30 UTC (`app.gmail.retention-purge.cron`). Local `DELETE` only; no Google call, no token refresh. Logs the deleted count only |
| D7 | `gmail_sync_states`: a run starts with one conditional upsert; a second run gets `409 SYNC_IN_PROGRESS` without calling Google. A run left `RUNNING` (crash) is taken over after a 10-minute lease. The `history_id` of another identity is dropped in the same statement |
| E1 | One `GMAIL_SYNC / SYNC` event per run, `entity_id` = connection id. Details: `result`, `mode`, `processed`, `inserted`, `duplicates`, `deleted`, `expired`, `skipped`, `errors`, `limitReached`, `historyReset` and `errorCode` when failed |

Modes:

- **FULL** (first run, or history expired at Google): reads the mailbox `historyId` first,
  then pages through `messages.list`, newest first, until the cap, the end of the mailbox or
  a page whose messages are all older than the window. If the cap stops it with more
  messages left, `limitReached = true` and older messages are never imported.
- **INCREMENTAL**: `history.list` from the stored `historyId`; messages deleted in Gmail are
  deleted locally; new ones are imported up to the cap. If the cap is reached, the
  `historyId` is not advanced, so the next run continues (already stored ones are not read
  again). A `404` from Google (history expired) falls back to FULL with
  `historyReset = true`.

Known limit: label changes on messages already stored are not tracked yet (only
added/deleted messages). Labels are Day 18.

### 9.3 Token refresh and case 8 (`REAUTH_REQUIRED`)

- Refresh only inside a sync: when the stored token expires within 60 s, or on the first
  `401` from Gmail in a run (then the call is retried once). No scheduled refresh.
- The connection row is locked (`SELECT … FOR UPDATE`) during the refresh. If another run
  already stored a newer valid token, it is reused without calling Google.
- `invalid_grant`, or no stored refresh token → the connection moves to `REAUTH_REQUIRED`
  (credentials cleared, identity and records kept) and the run ends `FAILED` with
  `REAUTH_REQUIRED`. The panel then shows «Reautorización necesaria» and
  «Reautorizar Google»; the sync button is hidden.
- `429`, `5xx` and network errors at the token endpoint: the connection does not change; the
  run ends with `TOKEN_REFRESH_UNAVAILABLE`.
- A refresh response without a new refresh token keeps the stored one.

### 9.4 Errors and logs

| `errorCode` | Cause | Connection |
|---|---|---|
| `REAUTH_REQUIRED` | Google rejected the refresh token | → `REAUTH_REQUIRED` |
| `GMAIL_RATE_LIMITED` | `429`, or `403` with a rate-limit reason | Unchanged |
| `GMAIL_UNAVAILABLE` | `5xx` or network | Unchanged |
| `GMAIL_NOT_AVAILABLE_FOR_ACCOUNT` | `400 failedPrecondition` (for example a Google account without Gmail, Day 16 observation 4) | Unchanged |
| `GMAIL_FORBIDDEN`, `GMAIL_UNAUTHORIZED`, `GMAIL_REQUEST_FAILED` | Other Gmail answers | Unchanged |
| `TOKEN_REFRESH_UNAVAILABLE`, `TOKEN_REFRESH_FAILED` | Token endpoint failure other than `invalid_grant` | Unchanged |
| `INTERNAL_ERROR` | Unexpected backend error (the request also answers `500`) | Unchanged |

A failed run keeps the records stored before the failure and does not advance the
`historyId`. One message that cannot be read is counted in `errors` and the run continues;
a message deleted before it is read is counted in `skipped`.

Each run writes one INFO line, counts and codes only:

```
Gmail sync finished: result=SUCCEEDED mode=FULL processed=… inserted=… duplicates=… deleted=… expired=… skipped=… errors=… limitReached=… errorCode=none userId=<Fluxis user UUID>
```

`userId` is the same internal id as in the callback rejection lines (section 2.4).

### 9.5 Automated evidence (AD, 2026-12-14)

| Suite | Result |
|---|---|
| Backend `.\mvnw.cmd verify` | `BUILD SUCCESS`: 193 unit tests and 80 integration tests, 0 failures (before phase 2: 163 and 59) |
| `GmailSyncServiceIT` (PostgreSQL 18 + V18, fake mailbox) | 21 tests: cap, no duplicates, unique constraint, incremental add/delete, history `404` fallback, window, expiry at start and daily purge, other identity, refresh before expiry, refresh on `401`, refresh reused, `invalid_grant` → `REAUTH_REQUIRED` with records kept, transient failure keeps `historyId`, unreadable message, lease and takeover, `REVOKED` refused, disconnect deletes, reconnect after `REVOKED` starts empty, audit and logs without message data, cascade from `connected_accounts` |
| `RestClientGmailApiClientTest` | 17 tests: requests, strict encoding of page tokens, snippet not mapped, history parsing, error classification without the response body, network failure |
| `GmailSyncControllerTest`, `GmailHeaderValuesTest`, `GmailSyncPropertiesTest` | API, CSRF, `409` codes; header parsing and truncation; limits (max 500) |
| Frontend | Vitest 49/49 (9 new: sync section and panel), ESLint, `tsc` and build OK |

### 9.6 AT cases in DEV (all OK; results at the end of this section)

Sequence agreed by the PO on 2026-12-14 for a manual run with low limits.

**Preconditions (PO):**

- V18 applied in DEV (post-checks of the V18 document OK) and `env-dev` rebuilt.
- In `.env.dev`: `GMAIL_SYNC_MAX_MESSAGES_PER_RUN=5` and `GMAIL_SYNC_PAGE_SIZE=2`.
  `compose.dev.yaml` passes both (defaults 200 and 100); the backend refuses to start with a
  cap above 500.
- The DEV test mailbox holds about 10 messages, sent by the PO from the send-only account.
- One DEV test account connected in Fluxis; frontend on `5173`.

**Evidence rules:** counts, statuses, codes and masked ids only. **Never** a subject, a
sender, a message id or a token, also not in screenshots.

**Responsibilities:**

| Activity | Owner |
|---|---|
| Preparing and sending the test messages in Google | PO |
| Permanently deleting messages in Google (S4: the message AT indicates) | PO |
| Google clicks: «Conectar Google» / «Reautorizar Google» and the Google consent screen (8b, S8) | PO |
| Confirming the moment of «Desconectar» (S7) | PO |
| Changing and restoring `.env.dev` | PO |
| Docker operations in DEV | PO |
| Functional cases in Fluxis: syncing, checking the panel and the results; «Desconectar» in S7 after the PO confirms | AT |
| Checking the Fluxis log | AT |
| Preparing queries Q-A to Q-D | AD (below) |
| Running queries on the real database | PO. AD does not connect to or query real databases |

**Order, in two days:**

| Day | Cases | Why |
|---|---|---|
| 1 | S1 + S2 → S3 → S4 → S5 → 8 → 8b | Cases 8 and 8b need the stored messages, which S7 deletes |
| 2, more than 24 h after the test messages were sent | S6 → S7 → S8 → S9 | With a cap of 5, the stored messages are the most recent ones. On day 1 they are all less than a day old, so a 1-day window would expire nothing (`expired` 0) |

| Step | Case | Steps | Expected |
|---|---|---|---|
| 1 | S1 + S2. First sync and cap | AT: «Sincronizar ahora» | Exactly 5 messages imported («Mensajes guardados» 5); message «Sincronización completada: 5 mensajes nuevos. Se han importado los 5 mensajes más recientes; los anteriores no se importan.»; never more than 5. Q-B: `GMAIL_SYNC` `SUCCEEDED`, `mode` `FULL`, `processed` 5, `inserted` 5, `limitReached` true. Q-A: 5 rows. Paging (see note 1) |
| 2 | S3. No duplicates | AT: sync again with no new mail | 0 new messages; `mode` `INCREMENTAL`; Q-A count unchanged (5); Q-C: 0 duplicate keys |
| 3 | S4. Incremental | AT tells the PO which message to delete: one of the 5 stored ones, which existed before the new one is sent (see note 3). PO: sends one new message, and **permanently deletes** that message (delete, then empty the trash: moving it to the trash only changes a label and Gmail reports no deletion). AT: sync | 1 new message; Q-B `inserted` 1 and `deleted` 1; «Mensajes guardados» unchanged (5) |
| 4 | S5. Concurrency | AT: two tabs, «Sincronizar ahora» in both at once | One succeeds, the other shows «Ya hay una sincronización en curso.»; one new `GMAIL_SYNC` event in Q-B |
| 5 | 8. `REAUTH_REQUIRED` (moved from phase 1) | PO: removes «Fluxis AI» at myaccount.google.com/connections **only for the DEV test account** (never an account used in TEST or PROD: the Google project is shared, Day 16 decision 6). AT: «Sincronizar ahora» | Message «Google ya no permite el acceso a esta cuenta. Reautoriza Google para volver a sincronizar.»; panel «Reautorización necesaria» with «Reautorizar Google» and no sync button; «Mensajes guardados» unchanged. Q-B: `GMAIL_SYNC` `FAILED`, `errorCode` `REAUTH_REQUIRED`. Q-D: last run `FAILED` / `REAUTH_REQUIRED` |
| 6 | 8b. Reauthorize | PO: «Reautorizar Google» and the Google consent with the same account. AT: sync and check | Q-B: `GMAIL_CONNECT` with `connection` `REAUTHORIZED`; stored messages kept; sync `INCREMENTAL` (or `FULL` with `historyReset` true if Google expired the history) |
| 7 | S6. Retention (day 2) | **Before changing the window:** Q-A must show stored messages older than one day (`oldest` more than 24 h ago); if not, stop and wait. PO: `GMAIL_SYNC_RETENTION_DAYS=1` in `.env.dev`, recreates `env-dev`. AT: sync. PO: restores 90 and recreates `env-dev` afterwards | One day, because the test mailboxes hold messages of this week. Q-B: `expired` > 0 (the stored messages older than one day). Q-A: no row older than one day |
| 8 | S7. Disconnect deletes (D2-A, irreversible) | AT: «Desconectar», only after the PO confirms at that moment | Q-A: 0 rows for the connection; Q-D: no sync state; Q-B: `GMAIL_DISCONNECT` details with `emailRecordsDeleted` = the previous count |
| 9 | S8. Reconnect starts empty | PO: «Conectar Google» and the Google consent with the same account. AT: sync and check | Starts at 0; the first sync is `FULL` |
| 10 | S9. Log | AT, after the cases | `env-dev` log: `Gmail sync finished:` lines with counts and codes only; 0 lines with a subject, sender, message id, `code=`, `state=` or token |

Notes:

1. **Paging is not visible** in the panel or in the log: Fluxis logs one line per run, not
   one per page. With page size 2 and cap 5, the run reads pages of 2, 2 and 1. In DEV the
   evidence is indirect (`processed` 5 with `GMAIL_SYNC_PAGE_SIZE=2` configured); the page
   size itself is covered by the automated tests (`GmailSyncServiceIT`, page size 2,
   cap 5). If AT needs it visible in DEV, it takes a backend change: a decision for the PO.
2. **D6 (daily purge):** no manual case; it is covered by the automated tests. If DEV stays
   on overnight, AT checks the log for one line
   `Gmail retention purge finished: deleted=… retentionDays=…` after 03:30 UTC (04:30 CET).
   Do not force a purge or change the schedule for this check. The host must stay awake at
   that time: a missed run is not caught up. (Checked on 2026-12-16, see the results.)
3. **Choosing the message for S4:** Fluxis does not list messages, and the evidence never
   carries a subject, a sender or a message id. AT identifies the message by its position
   in the Gmail inbox (for example "the most recent message that existed before S1"); the
   PO deletes it in Gmail without copying its details into the evidence.

**Read-only queries for the PO** (prepared by AD; AD does not run them). Run them in a
read-only transaction, for example saved as `q-sync.sql`:

```powershell
Get-Content q-sync.sql -Encoding UTF8 | docker exec -i postgres-dev sh -c 'psql -X -v ON_ERROR_STOP=1 -U $POSTGRES_USER -d $POSTGRES_DB -f -'
```

The command has no double quotes and no `-c` on purpose: Windows PowerShell 5.1 drops the
inner double quotes when it passes arguments to `docker`, so a form such as
`-c "SET default_transaction_read_only = on;"` reaches `psql` as `SET` alone and fails with
`syntax error at end of input` (seen on 2026-12-14; nothing runs). The read-only setting is
therefore the first line of the file. Keep the file ASCII only: PowerShell 5.1 can mangle
other characters in the pipe.

```sql
SET default_transaction_read_only = on;

-- Q-A: stored records per connection (counts and dates only)
SELECT left(connected_account_id::text, 4) || '...' AS connection, count(*) AS records,
       min(internal_date) AS oldest, max(internal_date) AS newest
FROM email_records GROUP BY connected_account_id;

-- Q-B: last Gmail events (details hold counts, codes and scopes only)
SELECT created_at, event_type, action, details FROM audit_events
WHERE event_type IN ('GMAIL_SYNC', 'GMAIL_DISCONNECT', 'GMAIL_CONNECT')
ORDER BY created_at DESC LIMIT 10;

-- Q-C: duplicate keys (expected 0)
SELECT count(*) AS duplicate_keys FROM (
  SELECT 1 FROM email_records
  GROUP BY connected_account_id, provider_account_id, gmail_message_id HAVING count(*) > 1) d;

-- Q-D: sync state (the history id is not printed)
SELECT left(connected_account_id::text, 4) || '...' AS connection, status, last_mode,
       last_processed, last_inserted, last_duplicates, last_deleted, last_errors,
       last_limit_reached, last_error_code, finished_at
FROM gmail_sync_states;
```

#### Results (AT, DEV, 2026-12-14 to 2026-12-16)

Run on `feat/day17-phase2` with V18 applied (`18 | t`) and the test limits active in the
container: cap 5, page 2, retention 90 days (1 day during S6 only). One DEV test account
connected; 10 test messages sent by AT from the send-only account with the PO's
authorization (last at 17:29 UTC on day 1), plus one sent by the PO in S4 and two by AT
before S7. Evidence is masked: times, counts, statuses and codes only. Queries Q-A to Q-D
run by the PO, read-only. All times UTC.

Day 1 (2026-12-14):

| Case | Time | Result | Evidence |
|---|---|---|---|
| S1 + S2. First sync and cap | 17:35:05 | OK | Panel: 5 new messages and the cap message. `FULL`, `processed` 5, `inserted` 5, `limitReached` true. Q-A: 5 rows |
| Paging (page size 2) | 17:35:05 | OK, indirect | `processed` 5 with `GMAIL_SYNC_PAGE_SIZE=2` (note 1, observation 1) |
| S3. No duplicates | 17:35:24 | OK | 0 new; `INCREMENTAL`, all counts 0. Q-A 5; Q-C 0 |
| S4. Incremental | 17:40:25 | OK | 1 new; `inserted` 1, `deleted` 1 (stored message permanently deleted in Gmail); stored 5 |
| S5. Concurrency | 17:40:42 | OK | Two simultaneous `POST /api/gmail/sync` from the page (session and CSRF): `200 SUCCEEDED` and `409 SYNC_IN_PROGRESS`; one log line and one `GMAIL_SYNC` event. Two tabs by hand cannot overlap (a run takes under half a second); the panel text for `409` is covered by Vitest (`GmailSyncSection.test.tsx`) |
| 8. `REAUTH_REQUIRED` | 17:49:37 | OK | After the PO removed the Google grant: reauthorization message; panel «Reautorización necesaria», only «Reautorizar Google», no sync button; stored 5. Run `FAILED` / `REAUTH_REQUIRED`; connection `REAUTH_REQUIRED` with identity and scopes cleared in the response |
| 8b. Reauthorize | 17:51:19 and 17:51:42 | OK | `GMAIL_CONNECT` `REAUTHORIZED` (`previousStatus` `REAUTH_REQUIRED`, `refreshTokenStored` true); sync `INCREMENTAL` `SUCCEEDED`; stored 5 kept. Q-D `SUCCEEDED` / `INCREMENTAL`. A first attempt from another tab never reached the DEV backend (no callback, status unchanged); the second, from the DEV tab, worked. Not a defect: accepted callbacks are not logged, only rejections |
| Log, partial S9 | Day 1 | OK | 6 `Gmail sync finished` lines, counts and codes only; 0 lines with `code=`, `state=`, `FilterChainProxy`, subjects, accounts or tokens |
| E1. Audit | Day 1 | OK | 6 `GMAIL_SYNC` events with mode, result, counts and `errorCode` only; no subject, sender or message id |

End of day 1, Q-A to Q-D: 1 connection with 5 records; Q-B matched the cases one by one;
Q-C 0; Q-D `SUCCEEDED` / `INCREMENTAL`.

Day 2 (2026-12-15) and night of 2026-12-16:

| Case | Time | Result | Evidence |
|---|---|---|---|
| S6. Retention (1 day) | 12-15 19:17:14 | OK | `expired` 5; stored 0 (panel, log and Q-B). After restoring 90 days, the expired messages do not come back (`INCREMENTAL` run) |
| S7 preparation | 12-15 19:23:10 | OK | 2 new messages; `inserted` 2 |
| S7. Disconnect deletes (D2-A) | 12-15 19:25:02 | OK | Started after the PO's confirmation. «Google ha confirmado la revocación del acceso»; `REVOKED` with the reduced response; sync status `204`. Q-A 0, Q-D 0 rows; Q-B `GMAIL_DISCONNECT` with `emailRecordsDeleted` 2 |
| S8. Reconnect starts empty | 12-15 19:28:00 | OK | Before the sync: connected, 0 stored, no previous run. Then `FULL`, `processed` 5, `inserted` 5, `limitReached` true |
| S9. Log | Container started 12-15 19:20:41 | OK | 54 lines: 2 `Gmail sync finished` lines, counts and codes only; 0 lines with `code=`, `state=`, `FilterChainProxy`, subjects, accounts, mail addresses, tokens or `Bearer`. The day 1 log was reviewed in full; of the S6 container only the sync line (`expired=5`) was kept (observation 2) |
| D6. Daily purge | 12-16 03:29:59.244 (container clock) | OK | Ran by itself on the scheduler thread: `Gmail retention purge finished: deleted=0 retentionDays=90`. One run only; same container since 12-15 19:20:41, no restarts; 0 lines with sensitive data, 0 `ERROR` and 0 `WARN` since 03:29. `deleted=0` is expected with 90 days; actual deletion is proven by S6 and `GmailSyncServiceIT`. It ran about 0.8 s before 03:30:00 because of the Docker VM clock drift: not a defect. On 2026-12-15 at 03:30 UTC (night of 14 to 15 December) the PC was suspended, so no purge ran (Spring does not catch up missed runs); the check was repeated the next night |

**Status: all cases OK**: S1–S9, 8, 8b, paging (indirect), E1 and D6.

**Observations:**

1. **Paging has indirect evidence only.** Fluxis logs one line per run, so pages of 2 are
   not visible in DEV; the evidence is `processed` 5 with page size 2, and
   `GmailSyncServiceIT` covers the page size. Making it visible would need a backend change
   (PO decision).
2. **Recreating `env-dev` ends the Fluxis session and drops the previous container's log.**
   The session lives in the backend, so the user must log in again after every recreation
   (for example S6, and restoring 90 days). `docker logs` only shows the current container:
   copy the masked lines needed as evidence before a recreation.
3. **For AF: «últimos 1 días».** With a 1-day window the panel reads «de los últimos 1
   días». Wording only; it can only happen with DEV/TEST test values (PROD is fixed at 90).
4. **Removing the app's grant in Google revokes the account in every environment.** The
   Google project is shared (Day 16 decision 6). Case 8 and S7 revoked the DEV test account
   at Google; the same account is connected in TEST, where its connection is now invalid;
   TEST may still show it as connected until its next call to Google (not checked). Before
   phase 2 is tested in TEST, reconnect it
   there or use the new TEST-only account the PO will create. No test account is connected
   in PROD.

### 9.7 Files

- Migration: `V18__create_email_records_and_gmail_sync_states.sql`; document
  `docs/migrations/V18-email-records-and-gmail-sync-states.md`.
- Backend (`com.fluxisai.gmail`): `GmailApiClient`, `RestClientGmailApiClient`,
  `GmailApiException`, `GmailApiErrorCode`, `GmailMessagePage`, `GmailHistoryPage`,
  `GmailMessageMetadata`, `GmailSyncService`, `GmailSyncController`, `GmailSyncResult`,
  `GmailSyncStatusResponse`, `GmailSyncMode`, `GmailSyncUnavailableException`,
  `GmailSyncUnavailableReason`, `GmailSyncProperties`, `GmailAccessTokenService`,
  `EmailRecordStore`, `NewEmailRecord`, `GmailSyncStateStore`, `GmailSyncDataCleaner`,
  `GmailHeaderValues`, `GmailRetentionPurgeJob`, `GmailSchedulingConfiguration`. Changed:
  `ConnectedAccount` (`refreshTokens`), `ConnectedAccountRepository` (`findForUpdate`),
  `ConnectedAccountService` (empty start after `REVOKED`), `GmailConnectionService`
  (D2-A on disconnect), `GoogleOAuthClientConfiguration` (Gmail client bean).
- Configuration: `application.yml`, `application-dev.yml`, `application-test.yml`;
  `compose.dev.yaml` and `compose.test.yaml` pass `GMAIL_SYNC_RETENTION_DAYS`,
  `GMAIL_SYNC_PAGE_SIZE` and `GMAIL_SYNC_MAX_MESSAGES_PER_RUN` (defaults 90, 100 and 200);
  `compose.prod.yaml` passes none of them, so PROD keeps 90 days, pages of 100 and 200
  messages per run. No `.env*` file changed.
- Frontend: `GmailSyncSection.tsx` (new), `GmailConnectionPanel.tsx`, `gmail.api.ts`,
  `gmail.queries.ts`, `gmail.types.ts`, tests.
