# Day 17 — Gmail metadata synchronization

**Status:** Phase 1 delivered by AD for review (2026-12-10). Phase 2 waits for the PO
decisions in section 4. Functional approval belongs to AF and the PO.

Scope (roadmap, Day 17): paginated metadata sync, no duplicates, retention policy;
`email_records` populated without importing the whole mailbox. No bodies, no attachments,
no new scopes (`gmail.metadata` only).

## 1. Phases

| Phase | Content | Status |
|---|---|---|
| 1 | Connect audit event; reduced `REVOKED` response; proposals for identity, uniqueness, disconnection, retention and V18 | Delivered, see sections 2–5 |
| 2 | `email_records` persistence, paginated sync, V18 script, token refresh, minimal sync UI, tests | Waiting for the PO decisions D1–D7 |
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

## 5. V18 draft (not a migration file yet)

The script below is a **draft for review**. It is not in `db/migration`: Flyway would apply
it to every environment and to the test database. AD writes the final
`V18__create_email_records_and_gmail_sync_states.sql` after D1–D7; the PO reviews and runs
it.

```sql
-- Draft V18, options D1, D2-A, D4 (minimal + headers) and D7.
CREATE TABLE email_records (
    id UUID PRIMARY KEY,
    connected_account_id UUID NOT NULL
        REFERENCES connected_accounts (id) ON DELETE CASCADE,
    provider_account_id VARCHAR(255) NOT NULL,
    gmail_message_id VARCHAR(64) NOT NULL,
    gmail_thread_id VARCHAR(64) NOT NULL,
    internal_date TIMESTAMPTZ NOT NULL,
    from_address VARCHAR(320),
    from_name VARCHAR(255),
    subject VARCHAR(998),
    gmail_label_ids TEXT[] NOT NULL DEFAULT '{}',
    synced_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ux_email_records_account_identity_message
        UNIQUE (connected_account_id, provider_account_id, gmail_message_id)
);

-- List per connection and identity, newest first; also serves the retention purge.
CREATE INDEX ix_email_records_account_identity_date
    ON email_records (connected_account_id, provider_account_id, internal_date DESC);
-- Retention purge across all connections.
CREATE INDEX ix_email_records_internal_date ON email_records (internal_date);

CREATE TABLE gmail_sync_states (
    connected_account_id UUID PRIMARY KEY
        REFERENCES connected_accounts (id) ON DELETE CASCADE,
    provider_account_id VARCHAR(255) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'IDLE'
        CHECK (status IN ('IDLE', 'RUNNING', 'SUCCEEDED', 'FAILED')),
    history_id VARCHAR(32),
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    last_success_at TIMESTAMPTZ,
    last_processed INTEGER NOT NULL DEFAULT 0 CHECK (last_processed >= 0),
    last_inserted INTEGER NOT NULL DEFAULT 0 CHECK (last_inserted >= 0),
    last_duplicates INTEGER NOT NULL DEFAULT 0 CHECK (last_duplicates >= 0),
    last_errors INTEGER NOT NULL DEFAULT 0 CHECK (last_errors >= 0),
    last_limit_reached BOOLEAN NOT NULL DEFAULT FALSE,
    last_error_code VARCHAR(40),
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT ck_gmail_sync_states_running_started
        CHECK (status <> 'RUNNING' OR started_at IS NOT NULL)
);
```

Design notes:

- **Concurrency.** A sync starts with a conditional update
  (`status <> 'RUNNING' OR started_at < now() - interval '10 minutes'`). If no row is
  updated, the endpoint answers `409` («Ya hay una sincronización en curso») without calling
  Google. The 10-minute lease frees a run left `RUNNING` by a crash.
- **Not syncable.** `REVOKED` or `REAUTH_REQUIRED`: the endpoint answers `409` before any
  Google call.
- **`last_error_code`** holds a stable code (`GMAIL_RATE_LIMITED`, `GMAIL_UNAVAILABLE`,
  `REAUTH_REQUIRED`, …), never a Google message.
- **Header lengths.** `subject VARCHAR(998)` is the RFC 5322 line limit; longer values are
  truncated in code.

Effect on existing data: two new empty tables; no change to existing tables or rows.

Pre-checks (PO): Flyway at 17 and successful; backup taken (same procedure as V15–V17);
`connected_accounts` row count recorded.

Post-checks (PO): Flyway at 18; both tables exist with the constraint
`ux_email_records_account_identity_message`; 0 rows in both; `connected_accounts` count
unchanged; backend healthy.

Rollback: the tables are new and empty right after the migration. Before any sync:
`DROP TABLE gmail_sync_states; DROP TABLE email_records;` and delete the V18 row from
`flyway_schema_history`, with the previous backend image. After syncs: restore the
pre-V18 backup (the synced metadata can be fetched again from Gmail).

## 6. Token refresh (Phase 2 design)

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

## 7. Sync audit (section 8 of the brief, proposal)

One `GMAIL_SYNC` / `SYNC` event per run, `entity_id` = connection id, details: `mode`
(`FULL` / `INCREMENTAL`), `result` (`SUCCEEDED` / `FAILED`), `processed`, `inserted`,
`duplicates`, `errors`, `limitReached`, `errorCode`. No subjects, senders, message ids or
content. Needs AF/PO approval before implementation.

## 8. Decisions requested

| Id | Question | AD recommendation |
|---|---|---|
| D1 | Unique key `(connected_account_id, provider_account_id, gmail_message_id)` | Approve |
| D2 | Records on disconnect / identity change | A: delete on disconnect |
| D3 | Retention window | 90 days by `internal_date` (or 30) |
| D4 | Stored metadata | Minimal + `From` and `Subject` |
| D5 | Limits and execution | 200 messages per run, synchronous request |
| D6 | Scheduled local purge | Approve a daily purge |
| D7 | Sync state storage | New table `gmail_sync_states` |
| E1 | Sync audit event (section 7) | Approve |
