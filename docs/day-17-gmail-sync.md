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
