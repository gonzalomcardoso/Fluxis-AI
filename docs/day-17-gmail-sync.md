# Day 17 — Gmail metadata synchronization

**Status:** Phase 1 merged into `dev` (PR #28). Phase 2 implemented by AD after the PO
approved D1–D7 and E1, committed as `abd6fe0` on `feat/day17-phase2`, **tested in DEV by
AT on 2026-12-14, 2026-12-15 and 2026-12-16: all cases OK** (section 9.6), and merged into
`dev` by PR #29 (`0f21ae4`). V18 is applied in DEV only (2026-12-14 17:03:43 UTC, PO
authorization); TEST and PROD wait for their own authorization. Phase 3: AD analysis
delivered on 2026-12-16 (section 10), reviewed by AT and AF; PO decisions recorded in
section 8.1 (P11–P22); implementation authorized in DEV only (P10) and **implemented by
AD on 2026-12-16 on `feat/day17-phase3`, uncommitted**, automated tests green; manual cases
run by AT in DEV on 2026-12-16: **F1–F8 OK** (F8 repeated after decision 11 C; decision
11 = A + C, PO, AF validated: limitation documented, frontend fix C implemented, automated
tests green; section 10.10). P22 (specific message for `missing_granted_scopes`, added to
phase 3 by the PO): implemented, automated tests green, **M1 and M2 OK** (AT, DEV,
2026-12-16, section 10.10). **Phase 3 accepted by AF and the PO on 2026-12-16 and closed
in DEV** (section 10.13); single commit by the PO pending; no PR or merge authorized yet.
Functional approval belongs to AF and the PO.

Scope (roadmap, Day 17): paginated metadata sync, no duplicates, retention policy;
`email_records` populated without importing the whole mailbox. No bodies, no attachments,
no new scopes (`gmail.metadata` only).

## 1. Phases

| Phase | Content | Status |
|---|---|---|
| 1 | Connect audit event; reduced `REVOKED` response; proposals for identity, uniqueness, disconnection, retention and V18 | Delivered, see sections 2–5 |
| 2 | `email_records` persistence, paginated sync, V18 script, token refresh, minimal sync UI, tests; case 8 (`REAUTH_REQUIRED`) moved here by AF | Implemented (`abd6fe0`), automated tests green; V18 applied in DEV only; AT cases in DEV all OK (section 9.6); merged into `dev` (PR #29, `0f21ae4`) |
| 3 | Disconnect confirmation (reloads the status when it opens: a second tab can show a revoked connection as connected, DEV 2026-12-11 13:13:46), OAuth history regression test, panel location proposal, PROD observations, docs and checklist. The sync audit is already done as E1 (phase 2) | Analysis delivered (section 10); decisions 1–7 and 9 taken (8.1, P11–P18), 8 and 10 open; implemented in DEV on `feat/day17-phase3` (P10, uncommitted), automated tests green; AT in DEV: F1–F8 OK (F8 repeated after decision 11 C; decision 11 = A + C, section 10.10); P22 implemented, M1 and M2 OK; accepted by AF and the PO, closed in DEV (10.13); commit pending (PO) |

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

### 8.1 Decisions after phase 2 (recorded by AT, 2026-12-16)

Decisions taken by the PO and AF in the working chat on 2026-12-15 and 2026-12-16, recorded
by AT at the PO's request. Open decisions are listed separately at the end: nothing here
approves an AD or AT recommendation that is still open.

| # | Date | Decision | Decided by |
|---|---|---|---|
| P1 | 12-15 | Verify D6 by hand in DEV overnight instead of relying only on the automated test: host kept awake, no forced purge, no schedule change. Result in 9.6 (OK, 12-16 03:30 UTC) | PO |
| P2 | 12-15 | Commit phase 2 on `feat/day17-phase2` before the D6 result, as a backup (`abd6fe0`), with no PR to `dev` until D6 passed and the AT results were documented (`d038a7d`, `6026343`). Merged into `dev` by PR #29 (`0f21ae4`) on 12-16 | PO |
| P3 | 12-16 | Test limits removed from `.env.dev` (cap 5, page 2). `env-dev` recreated at 11:17 UTC with cap 200, page 100, retention 90 (checked by AT in the container) | PO |
| P4 | 12-15 | Phase 2 is tested in TEST from the `dev` branch; development goes on in parallel on a new `feat` branch from `dev` | PO |
| P5 | 12-16 | Day 17 phase 3 is done before Day 18, on `feat/day17-phase3` from `dev` | PO |
| P6 | 12-16 | Phase 3 brief to AD approved by AF with three adjustments by AT: (1) the disconnect confirmation dialog does not exist yet, so AD proposes it (warns of the irreversible deletion, reloads the status when it opens, confirms only in `CONNECTED`); (2) disconnecting from `REAUTH_REQUIRED` stays open for AF and the PO; (3) the test plan names the Google test account and its effect on TEST, and the PO reauthorizes after each real disconnect. AT never runs a real disconnect without the PO's authorization at that moment | AF, PO |
| P7 | 12-16 | Day 18 brief approved by AF for analysis only, to be sent after Day 17 closes: read, filter and show emails by label; `gmail.metadata` only (AF checked that `users.labels.list`, `users.labels.get` and `users.history.list` accept it); `gmail.modify` excluded until Day 19. V19, API, label catalog, SPAM/TRASH import and the AT evidence policy are proposals for AF and the PO; implementation not authorized | AF, PO |
| P8 | 12-15 | The DEV test account stays revoked in TEST after case 8 and S7. Before testing in TEST it is reconnected there, or replaced by a TEST-only account that the PO will create | PO |
| P9 | 12-15 | User-configurable sync settings go to the backlog (below) | PO, AF |
| P10 | 12-16 | Phase 3 implementation authorized for AD in DEV only, on `feat/day17-phase3` from `dev` (`0f21ae4`): AD may change code, tests and documentation (AF stays limited to `docs/`). No TEST or PROD, no migrations, no `.env*`, no real OAuth or Google revocation, no environment Docker operations and no git writes without the PO | PO (AF reviewed) |
| P11 | 12-16 | Decision 1 = B: disconnecting from `REAUTH_REQUIRED` is allowed, with no prior reauthorization; local data is deleted (D2-A) and audited; the dialog and the result say that Fluxis cannot revoke at Google in that state and how to remove the grant by hand | PO (AF reviewed) |
| P12 | 12-16 | Decision 2: dialog texts as in 10.3 plus a `REAUTH_REQUIRED` variant; buttons «Cancelar» and «Desconectar y borrar»; the number of stored messages is **not** shown | PO (AF reviewed) |
| P13 | 12-16 | Decision 3 = (a): status checked on opening and again just before confirming; no `DELETE` if the check fails or the status or identity (`accountEmail`, `connectedAt`) changed. No backend contract change and no `409` in phase 3 | PO |
| P14 | 12-16 | Decision 4: local component `GmailDisconnectDialog.tsx` in `features/gmail` | PO |
| P15 | 12-16 | Decision 5: own page «Correo» with a navigation entry; the OAuth callback app redirect moves there (backend and `GmailOAuthControllerTest`); the redirect URI registered at Google does not change | PO (AF reviewed) |
| P16 | 12-16 | Decision 6: "browser history" means SPA history (automated regression tests); removing entries from Chrome's general history is not required | PO (AF reviewed) |
| P17 | 12-16 | Decision 7: the race between a running sync and a disconnect is documented with a proposed fix for a later phase; not fixed in phase 3 | PO |
| P18 | 12-16 | Decision 9: Day 16 observation 6 (Hibernate / full database error logging) stays out of phase 3 | PO |
| P19 | 12-16 | AD must not read local Claude Code session logs or histories to rebuild requirements | PO |
| P20 | 12-16 | During the AT manual cases (before F7) the PO questioned showing «Reautorizar Google» and «Desconectar» together in `REAUTH_REQUIRED`, briefly chose «Desconectar» only, and then **withdrew that choice**: the panel stays as implemented (both buttons, as P11), with no change for AD. F7 goes on | PO |
| P21 | 12-16 | Decision 11 (F8: Chrome «Atrás» to Google's consent page shows an OAuth error) = **A + C**: A, documented limitation, the backend keeps rejecting a used `state`; B (backend exception for a used `state`) not implemented; C, frontend fix of the callback message lifetime (hidden when the connection state changes, on sync and on opening the disconnect dialog). Detail in 10.5 and 10.7. F8 repeated by AT after C: F8.1–F8.4 OK (2026-12-16) | PO (AF validated) |
| P22 | 12-16 | Observation 5 of 10.10 (Day 16 observation 2, `missing_granted_scopes`) = **option B** of the AT report: the backend keeps rejecting incomplete scopes (no connection, no credentials) and redirects to `/correo?gmail=missing_scopes`; the frontend shows «Google no concedió el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a Gmail» and cleans the URL as the other OAuth results. **Included in phase 3** (PO, 2026-12-16: same files as phase 3, still uncommitted on `feat/day17-phase3`; one commit for both); decision 11 (A + C) unchanged. Implementation authorized to AD in DEV, with no commit; AF and AT review and a manual check by AT (after the PO rebuilds the DEV backend) pending | PO |
| P23 | 12-16 | Decision 10 (account for TEST) = **new Google accounts only for TEST**, created by the PO; `tfl***1` is not reconnected in TEST and stays the DEV mailbox. Context: phase 3 committed and merged into `dev` by PR (PO); the PO brought TEST up from `dev` with the migration (V18). **Two** new accounts (PO, 2026-12-16): one receiver (the TEST mailbox connected to Fluxis) and one send-only account, so TEST shares no account with DEV. Receiver created by the PO: `tfl***3` (TEST mailbox); registered by the PO as a test user (a first connection before registration got Google's `403: access_denied`, nothing stored) and connected in TEST by the PO. AT check in TEST (`localhost:5174`, 2026-12-16 23:36 UTC): «Conectada», `tfl***3`, 2 messages kept; «Sincronizar ahora» → `POST /api/gmail/sync` 200, «0 mensajes nuevos». TEST Q-B (PO): `GMAIL_DISCONNECT` `REMOTE_REVOCATION_CONFIRMED`, 0 records deleted (19:31:28, previous `tfl***1` connection, by the PO); `GMAIL_CONNECT` `IDENTITY_CHANGED` from `REVOKED` with `gmail.metadata` (19:37:28); `GMAIL_SYNC` `FULL` `SUCCEEDED`, 2 inserted (19:37:32); `GMAIL_SYNC` `INCREMENTAL` `SUCCEEDED`, 0 inserted (23:36:08, AT). DEV unaffected by the TEST disconnect of 19:31: AT sync in DEV at 23:46 UTC → «Conectada», `tfl***1`, `POST /api/gmail/sync` 200, «0 mensajes nuevos», 14 kept. Send-only account created by the PO (2026-12-17; masked name to be recorded); not registered as a test user and never connected to Fluxis. For the first TEST sync check the PO chose `tfl***2` (the existing send-only account, never connected to Fluxis) as sender of three synthetic mails («Fluxis TEST 1–3») to `tfl***3`, sent by AT at the PO's request (23:55–23:56 UTC). AT sync in TEST at 23:56 UTC: `POST /api/gmail/sync` 200, «3 mensajes nuevos», 5 kept, «Conectada»; TEST Q-B (PO): `GMAIL_SYNC` `INCREMENTAL` `SUCCEEDED`, 3 processed, 3 inserted, 0 duplicates (23:56:41). TEST Gmail sync check OK | PO |
| P24 | 12-17 | Fluxis session lost in TEST (AT observation, AD diagnosis): DEV, TEST and PROD on `localhost` share one session cookie (`JSESSIONID`, ports are not part of a cookie), so logging in to one environment ends the session of the others in the same browser. Interim measure = **option 3 of the AD diagnosis: one Chrome per environment** (DEV in one Chrome, TEST in another; never log in to two environments in the same Chrome). The fix (option 1, a distinct session cookie name in DEV and TEST, recommended by AD and AT) is **deferred to Day 18** (PO, 2026-12-17); the interim measure applies until then | PO |
| P25 | 12-17 | **Day 17 closure (recorded by AF): approved by the PO, PROD validation pending.** Accepted: phase 1; phase 2 and phase 3 in DEV; reported automated and manual tests; documentation reviewed by AT; decision 11 (A + C); P22 (`missing_granted_scopes`). Pending: functional validation in PROD; the sync/disconnect race (documented, not fixed); decisions 8 and 10 (AT note: decision 10 was resolved by the PO in P23); final documentation closure, if needed. PROD validation does not block the Day 18 design. AF notes that this closure does not mean the repository docs are updated or the Day 17 PR is merged (AT note: on 2026-12-17 `dev` and `origin/dev` already contain the phase 3 commit `806e1e0`); commit, PR or merge of Day 17 changes are not authorized automatically | AF (PO approval) |
| P26 | 12-17 | **Day 18 authorized for preparation and analysis only** (AF): Gmail labels, a many-to-many relation with `email_records` and visual folders to filter mail. Conditions: D18-04 (referential integrity and per-user isolation through keys and constraints); D18-05 (check which Gmail API operations `gmail.metadata` allows, no automatic scope widening); label reconciliation (changes, interruptions, idempotency); 90-day retention and purge rules; folders are query and filter elements only, with no Gmail mutations. Operating conditions: one Chrome only for DEV, another only for TEST, no mixed sessions (P24); the definitive cookie fix stays pending as a separate task. Next step: AD delivers the final Day 18 technical proposal, AF reviews it and the PO approves the implementation scope explicitly. Day 18 implementation **not authorized yet** | AF |
| P27 | 12-17 | **Branch fix after a PR merged into the wrong base.** PR #31 (docs P23–P26) was merged into `main` instead of `dev`; its branch was cut from `dev`, so it also brought the unvalidated Day 17 code into `main`. AT checked that everything merged into `main` was already in `dev` (pre-#31 `main` matches an earlier `dev` commit; the only new change, the P23–P26 docs, was cherry-picked). PO decision: revert on `main`, put the docs on `dev` and leave `main` identical to `prod`. Done by AT with the PO's explicit **one-time exception to the golden rule** (git push, PR and merge), CI green on every PR: #33 reverts #31 on `main`; #34 brings the docs to `dev`; #35 merges `prod` into `main` taking `prod`'s content as is (a plain `prod → main` merge would have kept `main` unchanged because of the revert). #32 (`prod → main`) was marked merged by GitHub once #35 included it. Result (2026-12-17 01:24 UTC): `main` identical to `prod`; `dev` has the docs. Later `prod → main` promotions merge normally: the #33 revert does **not** need to be reverted. Remote branches of #33–#35 kept for the PO to delete | PO |

**Origin of the phase 3 item "OAuth history regression test"** (until now only in the chat):
the PO's original Day 17 brief, point 7.3 «Parámetros OAuth e historial»: «No reimplementar.
Comprobar el historial del navegador y añadir una prueba de regresión si falta.»

#### Backlog: user-configurable sync settings (deferred)

Requested by the PO on 2026-12-15 and entered in AF's backlog. **Done only after all
already-planned work is finished**: not part of Day 17, Day 18 or any planned phase.

- Settings: `GMAIL_SYNC_MAX_MESSAGES_PER_RUN` and `GMAIL_SYNC_RETENTION_DAYS`;
  `GMAIL_SYNC_PAGE_SIZE` is still open (AT proposes keeping it internal).
- PO decisions: each user chooses the settings of their own connected account (no
  admin-wide setting); the defaults are the environment values; the settings are deleted on
  disconnect (as D2-A) and go back to the defaults on reconnect.
- AT proposals pending AF: cap between 1 and the environment value, validated in the
  backend; retention can only be shortened (1 to 90 days; longer needs a D3 review), with a
  warning before saving, because shortening deletes messages and lengthening does not bring
  them back; the daily purge applies each account's retention; settings kept in
  `REAUTH_REQUIRED` and on reauthorization; storage needs a new migration; each change is
  audited with the old and new value.

#### Open decisions

- Phase 3 decisions 8 (account without Gmail in PROD) and 10 (account for TEST), section
  10.5: PO, not needed for the DEV implementation. Decisions 1–7 and 9 are P11–P18.
- AT evidence policy for Day 18 (synthetic subjects only, or masked screenshots): PO.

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

## 10. Phase 3 (analysis and implementation, 2026-12-16)

Branch `feat/day17-phase3`, created by the PO from `dev` (`0f21ae4`). Sections 10.1–10.3 are
the analysis as delivered; the PO decided on it the same day (section 8.1, P10–P19; summary
in 10.5) and AD implemented it in DEV only (10.7–10.12). Nothing is committed.

### 10.1 Scope and rules set by the brief (PO, validated by AF, 2026-12-16)

These are decisions of the brief, not AD proposals:

- Scope limited to: disconnect confirmation (1.1), disconnecting from `REAUTH_REQUIRED` as an
  open decision (1.1 bis), OAuth history regression test (1.2), panel location proposal
  (1.3), E1 status (1.4), PROD observations (1.5), documentation and checklist (1.6), Day 16
  candidates (1.7). No Day 16 observation is added unless it is expressly approved.
- Until 1.1 bis is decided, the confirmation dialog is offered in `CONNECTED` only.
  (Decided on 2026-12-16: option B, P11.)
- Reloading the status when the dialog opens is in scope. Changing the global
  `refetchOnWindowFocus: false` or other React Query behavior is out of scope unless the PO
  approves it.
- E1 is marked DONE: no new work, code or tests for it.
- The specific UI message for missing scopes (Day 16 observation 2) is out of phase 3 unless
  AF and the PO approve it.
- Phase 3 should need no migration; if a proposal needs one, it is a PO decision. User sync
  settings stay in AF's backlog (section 8.1) and do not justify changes to
  `GmailSyncProperties`, migrations or the purge.
- PROD observations are analyzed from the documents only: no PROD query or access.
- AT never runs a real disconnect without the PO's authorization at that moment. OAuth
  operations, account preparation and irreversible actions belong to the PO.
- The test plan names the Google test account, says whether it is connected in TEST and the
  effect on TEST of a real disconnect (shared Google project), and the PO reauthorizes the
  account after each real disconnect.
- **Masking rule (PO, 2026-12-16, standing):** every data value in the documentation
  appears masked: account names and emails (`tfl***1`, `tfl***@gmail.com`), shortened ids
  (`cc11...`), never full UUIDs, tokens, codes, `state`, subjects or senders. Fictitious
  seed fixtures used as instructions (`@fluxis.local`, `@example.com`) are not personal
  data.
- AD: no code, docs, `.env*`, Docker, migrations or environment operations during the
  analysis; read-only git. Implementation only after the AF and AT review and the PO's
  express authorization, on `feat/day17-phase3`, without commit. The PO commits only after
  AT has run and approved every manual case.

### 10.2 Findings (AD, from code and documents)

- **No dialog exists.** «Desconectar» calls the disconnect directly
  (`GmailConnectionPanel.tsx`); it is only shown in `CONNECTED`. No dialog component exists
  in the frontend.
- **The backend accepts `DELETE /api/gmail/connection` in any status.** Without credentials
  (`REVOKED`, `REAUTH_REQUIRED`) it returns `CREDENTIALS_ABSENT`, sets `REVOKED`, deletes the
  records and writes a `GMAIL_DISCONNECT`: this is the second disconnect seen in DEV
  (2026-12-11 13:13:46) and PROD (2026-12-10 20:04:32). It also means option B of 1.1 bis
  needs a frontend change only.
- **Pitfall for the dialog.** Refetching the shared `['gmail','connection']` query puts it in
  error state on failure, and the panel then replaces itself with the general error, which
  unmounts the dialog. The dialog must call `getGmailConnection()` directly and update the
  cache only on success, and must be mounted outside the `CONNECTED` branch of the panel.
- **Race between check and confirm.** Another tab can disconnect while the dialog is open;
  the `DELETE` is still sent. It cannot be fully closed in the frontend (10.5, decision 3).
- **Sync running during a disconnect** (phase 2 code). A run keeps inserting after the
  disconnect deleted the records; those rows stay hidden under a `REVOKED` connection until
  a reconnect or the 90-day purge, against D2-A. Window: under a second in DEV, seconds with
  200 messages. Backend change, out of scope (decision 7).
- **Unexpected database errors are logged in full** (`GlobalExceptionHandler`, ERROR). A
  PostgreSQL "Failing row contains" message on `email_records` could carry sender and
  subject. Possible, not tested; no column is expected to trigger it. Related to Day 16
  observation 6 (decision 9).
- **OAuth history regression (1.2).** Origin in section 8.1. Documented behavior: `302` to
  `/dashboard?gmail=…` without `code`/`state` (covered by `GmailOAuthControllerTest`); the
  panel removes `gmail` with `replace` and keeps other parameters, and a disconnect hides the
  earlier callback message (Day 16, section 3; covered by `GmailConnectionPanel.test.tsx`).
  Gap: no test fails if `replace` becomes `push`. "Browser history" is ambiguous
  (decision 6).
- **Panel location.** The panel is at the bottom of `/dashboard`; the OAuth callback
  redirects to `/dashboard` (`GmailOAuthController`); if the dashboard metrics fail, the
  Gmail panel is not shown.
- **Phase 2 and PROD.** By the local refs (no fetch), `origin/prod` is still at the Day 16
  closure (`bc309e0`): no Day 17 work is in PROD, and none is tested in TEST.

### 10.3 Proposals (AD analysis)

Kept as delivered. The decisions are in 10.5 and the implemented behavior in 10.7, which
replaces these proposals where they differ (for example the `REAUTH_REQUIRED` text).

- **1.1 Dialog** `GmailDisconnectDialog.tsx` in `features/gmail` (no shared component, no
  `window.confirm`): `role="alertdialog"`, focus on «Cancelar», `Escape` cancels. On opening
  it checks the status; the confirm button exists only when that check succeeded with
  `CONNECTED`, and the handler checks again before sending. Proposed texts (Spanish, for AF):

  | Situation | Text | Buttons |
  |---|---|---|
  | Loading | «Comprobando el estado de la conexión…» | «Cancelar» |
  | Check failed | «No se pudo comprobar el estado de la conexión. No se ha desconectado nada.» | «Reintentar», «Cancelar» |
  | `CONNECTED` | «¿Desconectar Gmail?» «Se desconectará la cuenta {email}.» «Se borrarán de Fluxis AI las credenciales de Google y los correos sincronizados (remitente, asunto y fecha). Este borrado es irreversible.» «Se pedirá a Google que revoque el acceso de Fluxis AI. El resultado se mostrará al terminar; si Google no lo confirma, te indicaremos cómo revocarlo a mano.» «Si vuelves a conectar, la sincronización empezará desde cero.» | «Cancelar», «Desconectar y borrar» |
  | `REVOKED` | «Esta cuenta ya estaba desconectada, quizá desde otra pestaña. No se ha enviado ninguna desconexión.» | «Cerrar» |
  | `REAUTH_REQUIRED` (until 1.1 bis) | «La conexión necesita reautorización y no se puede desconectar desde aquí. No se ha enviado ninguna desconexión. Los correos guardados se conservan.» | «Cerrar» |
  | No connection | «No hay ninguna cuenta de Google conectada. No se ha enviado ninguna desconexión.» | «Cerrar» |

- **1.1 bis.** AD recommends option B (allow disconnecting from `REAUTH_REQUIRED`): with A a
  user who cannot or will not grant access again cannot delete their data or connect another
  account (a different identity is rejected with `409`). With B Fluxis cannot revoke at
  Google (no tokens), so the dialog and the result should point to the Google permissions
  page.
- **1.2.** New test in `GmailConnectionPanel.test.tsx`: `MemoryRouter` with
  `['/anterior', '/dashboard?gmail=error']`, index 1; after the cleanup, `navigate(-1)` must
  reach `/anterior`.
- **1.3.** AD recommends an own page (for example «Correo») with a navigation entry:
  connection and sync on top, room reserved below for Day 18. It moves the callback redirect
  from `/dashboard` (backend and its test); no migration; the Google redirect URI does not
  change. Alternatives: keep it on the dashboard, or account settings.
- **1.6.** Documents to update before closing Day 17: `data-model.md` (Gmail tables V15–V18,
  `GMAIL_*` audit events), `security.md` (stored metadata, retention, D2-A, isolation,
  refresh, `GMAIL_SYNC`), `environment-validation.md` (`GMAIL_SYNC_*` only in DEV/TEST,
  shared Google project, session and log lost on recreate, queries without `-c`, V18 per
  environment), `gmail-integration.md` (status, retention, refresh, Day 17 section) and this
  document (phase 3 and closure table). Recommended: Day 16 "Follow-up", `README.md` index,
  `architecture.md`.

### 10.4 Test plan of the analysis (replaced)

The plan proposed in the analysis is replaced by the plan the PO set in the implementation
brief (F1–F8, section 10.10).

### 10.5 Decisions (PO, 2026-12-16)

| # | Decision | Result | Record |
|---|---|---|---|
| 1 | Disconnect from `REAUTH_REQUIRED` (1.1 bis) | B: allowed without authorizing again | P11 |
| 2 | Dialog text | 10.3 texts plus a `REAUTH_REQUIRED` variant; «Cancelar» and «Desconectar y borrar»; no message count | P12 |
| 3 | Race between check and confirm | (a): check on opening and again before confirming; no `DELETE` if the check fails or the status or identity (`accountEmail`, `connectedAt`) changed; no backend contract change, no `409` | P13 |
| 4 | Dialog component | Local `GmailDisconnectDialog.tsx` in `features/gmail` | P14 |
| 5 | Panel location | Own page «Correo» with a navigation entry; the callback app redirect moves there | P15 |
| 6 | "Browser history" | SPA history only (automated tests); Chrome's general history not required | P16 |
| 7 | Sync running during a disconnect | Documented with a fix proposed for a later phase (10.9); not fixed in phase 3 | P17 |
| 8 | Account without Gmail in PROD | **Open** (PO) | — |
| 9 | Day 16 observation 6 | Out of phase 3 | P18 |
| 10 | Account for TEST | **Open** (PO, before the TEST gate) | — |
| 11 | F8: Chrome «Atrás» to Google's consent page shows an OAuth error (10.10, results) | **A + C** (PO, validated by AF, 2026-12-16): A, documented limitation, the backend keeps rejecting a used `state`; B not implemented (no backend exception for a used `state`, rejection contract unchanged); C, frontend fix of the callback message lifetime (10.7). Backend not changed | PO (AF validated) |

### 10.6 Status

| Item | Implemented | Automated tests | Manual (AT, DEV) |
|---|---|---|---|
| 1.1 Confirmation dialog, focus, `Escape`, status check on opening | Yes | Green | F1–F3 OK |
| Decision 3: second check before the `DELETE` (status and identity) | Yes | Green | F5, F5b OK |
| 1.1 bis Disconnect from `REAUTH_REQUIRED` (backend unchanged, new IT) | Yes | Green | F7 OK |
| Decision 2 texts | Yes | Green | F2, F7 OK |
| 1.3 Page «Correo», navigation entry, callback redirect `/correo` | Yes | Green | F6 OK |
| 1.2 SPA history regression | Tests only (behavior unchanged) | Green | F8 OK (repeated after decision 11 C): F8.1 SPA history; F8.2 replayed callback rejected, limitation A |
| Decision 11 C: callback message lifetime | Yes (frontend only) | Green | F8.3, F8.4 OK |
| P22: specific message for `missing_granted_scopes` (`gmail=missing_scopes`) | Yes (backend redirect and frontend message) | Green | M1, M2 OK (from `REAUTH_REQUIRED`) |
| Existing disconnect guarantees (five results, manual revocation warning, local error) | Unchanged | Green | F4 OK |
| 1.4 E1 | Done in phase 2 | — | Done |
| Race between a running sync and a disconnect (10.9) | **Not fixed** (P17) | — | — |
| Decisions 8 and 10 | Open | — | — |
| Day 17 closure documents (10.11) | Partly | — | — |

### 10.7 Implementation

**Disconnect dialog** (`GmailDisconnectDialog.tsx`, new):

- `role="alertdialog"`, `aria-modal`, title and description linked. On opening the focus goes
  to «Cancelar»; `Escape` cancels (ignored while the disconnect is running); `Tab` stays
  inside the dialog; on close the focus goes back to «Desconectar» if it is still shown.
- On opening it reads `GET /api/gmail/connection/status` once (also under React StrictMode).
  The read is direct, not a refetch of the shared query, so a failed read never puts the
  panel in error state. A successful read is stored in the shared query, so a stale tab
  shows the current state.
- «Desconectar y borrar» exists only after a successful read with `CONNECTED` or
  `REAUTH_REQUIRED`. On confirm it reads the status again and sends the `DELETE` only if the
  status, `accountEmail` and `connectedAt` are the same as on opening. Otherwise, or if the
  read fails, nothing is sent and the dialog says why.
- Texts:

  | Situation | Text | Buttons |
  |---|---|---|
  | Loading | «Comprobando el estado de la conexión…» | «Cancelar» |
  | Read failed (on opening or before confirming) | «No se pudo comprobar el estado de la conexión. No se ha desconectado nada.» | «Reintentar», «Cancelar» |
  | `CONNECTED` | «¿Desconectar Gmail?» «Se desconectará la cuenta {email}.» «Se borrarán de Fluxis AI las credenciales de Google y los correos sincronizados (remitente, asunto y fecha). Este borrado es irreversible.» «Se pedirá a Google que revoque el acceso de Fluxis AI. El resultado se mostrará al terminar; si Google no lo confirma, te indicaremos cómo revocarlo a mano.» «Si vuelves a conectar, la sincronización empezará desde cero.» | «Cancelar», «Desconectar y borrar» |
  | `REAUTH_REQUIRED` | «¿Desconectar Gmail?» «Se desconectará la cuenta {email}.» «Se borrarán de Fluxis AI los correos sincronizados (remitente, asunto y fecha) y los datos de la conexión. Este borrado es irreversible.» «Esta conexión necesita reautorización: Fluxis AI ya no tiene credenciales válidas y no puede pedir a Google que revoque el acceso.» «Si «Fluxis AI» sigue apareciendo en tu cuenta de Google, quita el permiso a mano en tu cuenta de Google (Seguridad > Aplicaciones de terceros).» (link to the Google permissions page) «Si vuelves a conectar, la sincronización empezará desde cero.» | «Cancelar», «Desconectar y borrar» |
  | `REVOKED` | «Esta cuenta ya estaba desconectada, quizá desde otra pestaña. No se ha enviado ninguna desconexión.» | «Cerrar» |
  | No connection | «No hay ninguna cuenta de Google conectada. No se ha enviado ninguna desconexión.» | «Cerrar» |
  | Status or identity changed before confirming | «La conexión ha cambiado desde que abriste este aviso, quizá desde otra pestaña. No se ha enviado ninguna desconexión. Revisa el estado antes de volver a intentarlo.» | «Cerrar» |

  The number of stored messages is not shown (decision 2).

**Panel** (`GmailConnectionPanel.tsx`):

- «Desconectar» opens the dialog; it is shown in `CONNECTED` and, next to «Reautorizar
  Google», in `REAUTH_REQUIRED`. The dialog is mounted outside the button branch, so it
  stays open when its read finds the connection already `REVOKED`.
- Result after a disconnect from `REAUTH_REQUIRED` (`CREDENTIALS_ABSENT`): «Gmail
  desconectado. Se han borrado de Fluxis AI los correos sincronizados y los datos de la
  conexión.» and «Fluxis AI no ha podido pedir a Google que revoque el acceso, porque la
  conexión necesitaba reautorización. Si «Fluxis AI» sigue apareciendo en tu cuenta de
  Google, quita el permiso a mano en tu cuenta de Google (Seguridad > Aplicaciones de
  terceros).» The five Day 16 result messages are unchanged for `CONNECTED`.

**Backend:** no production change for 1.1 bis. `disconnectCurrentUser()` already covers
`REAUTH_REQUIRED`: no credentials, so no Google call, result `CREDENTIALS_ABSENT`, status
`REVOKED`, records and sync state deleted (D2-A), `GMAIL_DISCONNECT` with
`emailRecordsDeleted`. New test:
`GmailSyncServiceIT.disconnectFromReauthRequiredDeletesTheRecordsWithoutCallingGoogle`.

**Page «Correo»** (`GmailPage.tsx`, route `/correo`): title «Correo» and the Gmail panel.
Navigation entry «Correo» next to «Agenda» (desktop and mobile). The panel is no longer on
the dashboard, so Gmail stays reachable when the dashboard metrics fail. The callback now
redirects to `/correo?gmail=connected|conflict|error` (`GmailOAuthController.GMAIL_PAGE_PATH`;
`missing_scopes` added by P22, below);
the redirect URI registered at Google (`/api/gmail/oauth/callback`) does not change. Day 18
adds its content below the panel; nothing of Day 18 is implemented.

**SPA history (1.2):** behavior unchanged (the panel removes `gmail` with `replace`); new
regression tests only.

**Decision 11 (F8), A + C:**

- **A, known limitation (accepted).** Chrome's general history keeps Google's consent page
  before `/correo`. Going back to it, Google can send the OAuth callback again; the backend
  rejects the already used `state` (`invalid_or_consumed_state`), changes nothing and
  redirects to `/correo?gmail=error`, so the panel shows «No se pudo completar la
  autorización de Google.». Fluxis cannot remove another origin's history entry. This
  security behavior is kept on purpose.
- **B, not implemented.** No backend exception for a used `state`; the rejection and its
  contract are unchanged.
- **C, callback message lifetime (frontend).** The callback message («La cuenta de Google se
  ha conectado.», the conflict message or the error above) belongs to the connection state
  it arrived with. `GmailConnectionPanel` records that state (status and `connectedAt`) once
  the connection is loaded and hides the message as soon as it changes (for example
  `CONNECTED` → `REAUTH_REQUIRED`, `REVOKED` → `CONNECTED`, or a new `connectedAt`). It is
  also hidden on the next user action: «Sincronizar ahora» (`GmailSyncSection` calls the new
  optional `onSyncStart`) and «Desconectar» (opening the dialog, even if it is cancelled).
  A refetch with the same state keeps it. Later messages keep their own alerts (sync
  results and errors, disconnect results, the local disconnect error). The URL cleanup
  (`replace`), the SPA history and the handling of invalid callbacks are unchanged.

**P22, specific message when Google does not grant the Gmail scope** (Day 16 observation 2,
observation 5 of 10.10):

- **Backend** (`GmailOAuthController`): the rejection is unchanged. `GmailOAuthService`
  still throws `missing_granted_scopes` before reading the user info, so no connection is
  created or updated and no credentials are stored; the state is consumed; the WARN line
  (`reason=missing_granted_scopes requestedScopes=… grantedScopes=… missingScopes=…`) is
  unchanged. Only the redirect changes: `/correo?gmail=missing_scopes` for that reason.
  Every other rejection keeps `gmail=error`, including `missing_requested_scopes` (the saved
  request lacked a scope: not a user choice), `invalid_or_consumed_state` (limitation A of
  decision 11), the user's cancel at Google (`google_error`), token exchange failures and
  unexpected errors. No scope added or changed; the scope check is the same.
- **Frontend** (`GmailConnectionPanel`): `gmail=missing_scopes` shows, as an error,
  «Google no concedió el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a
  Gmail.». The URL is cleaned with `replace`, keeping the other parameters, as the other
  OAuth results. The message follows decision 11 C (hidden when the connection state
  changes, on «Sincronizar ahora» and on opening «Desconectar»). The status stays as it was
  (`REVOKED` with «Conectar Google», or `REAUTH_REQUIRED` with «Reautorizar Google»). An
  unknown `gmail` value still shows nothing.
- **Deployment:** the backend and the frontend are deployed together. A frontend older than
  P22 knows only `connected`, `conflict` and `error`, so with a newer backend a missing
  Gmail scope would show no message at all.

**Unchanged:** API contract (no `409`), migrations (still V18), `.env*`, Compose files,
global React Query behavior (`refetchOnWindowFocus: false` stays). P22 adds one value to
the callback redirect (`gmail=missing_scopes`), not to the JSON API.

### 10.8 Automated evidence (AD, 2026-12-16)

| Suite | Result |
|---|---|
| Frontend Vitest | 82/82 (before phase 3: 49). New `GmailDisconnectDialog.test.tsx` (18); `GmailConnectionPanel.test.tsx` 40 (was 26); `App.test.tsx` 2 (was 1) |
| Frontend ESLint, `tsc`, build | OK (the 500 kB chunk warning was already there) |
| Backend `.\mvnw.cmd verify` | 193 unit tests and 81 integration tests, 0 failures (before phase 3: 193 and 80; the new one is the `REAUTH_REQUIRED` disconnect IT). `GmailOAuthControllerTest` updated to `/correo` |
| Regression check | With `replace` changed to `push` in the panel, the two history tests fail (2 failed, 38 passed); file restored afterwards |
| Decision 11 C (2026-12-16) | Vitest 91/91 (was 82): `GmailConnectionPanel.test.tsx` 48 (+8), `GmailSyncSection.test.tsx` +1. ESLint, `tsc` and build OK. Regression check: with the fix removed (state comparison, clear on sync, clear on opening the dialog) 5 of the new tests fail (5 failed, 43 passed); file restored afterwards. Backend not changed |
| P22 (2026-12-16) | Vitest 99/99 (was 91): `GmailConnectionPanel.test.tsx` 56 (+8). ESLint, `tsc` and build OK (same chunk warning). Backend `.\mvnw.cmd verify`: `BUILD SUCCESS`, 194 unit tests and 82 integration tests, 0 failures (+1 each). Regression checks, files restored afterwards: frontend, with the `missing_scopes` message disabled, 6 tests fail (6 failed, 50 passed: the 5 new P22 tests that expect the message and the new reload case); backend, with the redirect put back to `error`, the two `missing_granted_scopes` tests fail on the `Location`. In that backend run 8 more tests of the class fail in cascade: when a MockMvc expectation fails, Spring prints the request (with the synthetic `code` and `state`) into the captured output, and the "no `code`/`state` in the log" checks of the later tests see it. This is a known side effect of the existing test class, not of P22; with the code as delivered all 21 pass |

New or changed tests:

- `GmailDisconnectDialog.test.tsx`: accessible alert dialog and initial focus; no
  confirmation while loading; one read per opening under StrictMode; `CONNECTED` and
  `REAUTH_REQUIRED` texts (no count; no «Los correos guardados se conservan»); `REVOKED` and
  no connection; read error and «Reintentar»; no `DELETE` when the status (four
  transitions), the email or `connectedAt` changed, or when the second read fails;
  «Cancelar» and `Escape`; `Escape` ignored and buttons disabled while disconnecting; focus
  kept inside.
- `GmailConnectionPanel.test.tsx`: the existing disconnect tests now go through the dialog
  (same assertions); the `REAUTH_REQUIRED` test now expects «Desconectar» next to
  «Reautorizar Google» (decision 1 = B; it expected no button before). New: the button
  only opens the dialog; cancel gives the focus back; one read per opening; stale tab
  stores `REVOKED` and sends nothing; a failed read keeps the panel; status change before
  confirming; `REAUTH_REQUIRED` disconnect message; `CREDENTIALS_ABSENT` from `CONNECTED`
  keeps the Day 16 text; local error closes the dialog. SPA history: `REPLACE` navigation,
  «Atrás» goes to the previous page and «Adelante» shows no OAuth message, a reload after
  the cleanup shows none of the three messages, other parameters kept.
- `GmailConnectionPanel.test.tsx`, decision 11 C: the callback error stays while the state
  does not change (refetch with the same data); it is hidden when the status changes
  (`CONNECTED` → `REAUTH_REQUIRED`), when `connectedAt` changes, and the conflict message
  when `REVOKED` → `CONNECTED`; a callback that arrives while the connection is loading is
  still shown; it is hidden when a sync starts and when the disconnect dialog opens (also
  after «Cancelar»); a later local disconnect error is still shown.
- `GmailSyncSection.test.tsx`: `onSyncStart` is called once when the user starts a sync,
  before the request ends.
- `GmailConnectionPanel.test.tsx`, P22: `gmail=missing_scopes` from `REVOKED` and from
  `REAUTH_REQUIRED` shows the specific error (and not the generic one), keeps the status and
  its action («Conectar Google» / «Reautorizar Google»), and cleans the URL with `REPLACE`
  keeping other parameters; the message is hidden when the state changes
  (`REVOKED` → `CONNECTED`), on a sync and on opening the disconnect dialog (also after
  «Cancelar»); `gmail=error` keeps the generic text; an unknown value shows nothing; a
  reload after the cleanup does not show it again (added to the existing `connected`,
  `conflict`, `error` cases, which are unchanged).
- `GmailOAuthControllerTest`, P22: the two `missing_granted_scopes` tests now expect
  `/correo?gmail=missing_scopes` (they expected `gmail=error` before P22), with the same WARN
  line; new: every other `GmailCallbackRejectionReason` still redirects to `gmail=error`. The
  `connected`, `conflict`, `error`, Google error and unexpected error tests are unchanged.
- `GmailOAuthServiceIT`, P22: new
  `incompleteReauthorizationLeavesReauthRequiredAccountWithoutCredentials` (a
  `REAUTH_REQUIRED` connection stays `REAUTH_REQUIRED`, no credentials, no `GMAIL_CONNECT`,
  state consumed, no user info call). The existing `incompleteGrantedScopesConsumeStateAndCreateNoConnection`
  (no row created) and `incompleteReconnectLeavesRevokedAccountUntouched` (`REVOKED` row
  unchanged) cover the other two starting points.
- `App.test.tsx`: the «Correo» entry opens `/correo` with the Gmail panel.
- `GmailOAuthControllerTest`: every expected `Location` is now `/correo?gmail=…`
  (`connected`, `conflict`, `error`, arbitrary `redirect` parameter ignored).
- `GmailSyncServiceIT`: disconnect from `REAUTH_REQUIRED` (above).

No existing test was removed or weakened.

### 10.9 Known risk: a sync running during a disconnect (pending, P17)

- **Risk.** `GmailSyncService` reads the access token at the start of a run and keeps
  importing until it ends. If the user disconnects while a run is importing, the disconnect
  deletes the records and the sync state, but the run can still insert the messages it
  reads afterwards. Google's revocation makes the next Gmail call fail (`401`, then the
  refresh finds `REVOKED` and the run ends), so only the messages already in flight are
  affected. Window: under a second in DEV, a few seconds with 200 messages.
- **Consequences.** Those rows stay under a `REVOKED` connection, hidden (every read and
  status filters `REVOKED` out), against D2-A (delete on disconnect). They are deleted by
  the next connection (which starts empty) or by the 90-day purge, not before.
- **Proposed fix (later phase, needs PO approval).** Make the disconnect and a running sync
  exclusive: the disconnect takes the connection row lock (`findForUpdate`) and the import
  checks, in the same transaction as each insert, that the connection is still
  `CONNECTED` with the same `provider_account_id`; otherwise the run stops and deletes what
  it inserted. Alternative: after a run ends, delete its records if the connection is
  `REVOKED`. Both are backend changes with their own tests; no migration.

### 10.10 Manual cases for AT in DEV (run 2026-12-16: F1–F8 OK, F8 repeated after decision 11 C)

**Before the cases (PO).** From the main checkout on `feat/day17-phase3`, in PowerShell:

```powershell
docker tag fluxis-ai-backend:env-dev fluxis-ai-backend:env-dev-pre-phase3
docker build -t fluxis-ai-backend:env-dev backend
docker compose --project-name fluxis-env-dev --env-file .env.dev --file compose.dev.yaml up -d --no-deps backend_env_dev
```

Then check:

- Health: `Invoke-RestMethod http://localhost:8083/actuator/health` → `UP` (the backend can
  take about two minutes to start on this machine).
- Schema still at V18 and no new migration: the `env-dev` log has no "Successfully applied"
  line (`docker logs env-dev 2>&1 | Select-String "Successfully applied|up to date"`), and
  the read-only query
  `SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;`
  returns `18 | t`.
- Redirect: the new image redirects the callback to `/correo` (checked in F6).
- Frontend: Vite (`npm run dev` in `frontend/`) serves the working copy; restart it only if
  it is not running. Recreating `env-dev` ends the Fluxis session: log in again.
- Rollback: `fluxis-ai-backend:env-dev-pre-phase3` (no migration to undo).

**Preparation result (PO, 2026-12-16): OK.** Previous image tagged `env-dev-pre-phase3`;
new image built from `feat/day17-phase3` (config `983411109f8c`); `env-dev` recreated with
`--no-deps` (backend only). Health `UP` (liveness, readiness); Flyway at startup
(15:57:37 UTC): «Schema "public" is up to date. No migration necessary.», no «Successfully
applied»; `flyway_schema_history` last row `18 | t` (read-only query). Vite serving the
working copy on `127.0.0.1:5173`. Compose warned that the volume `fluxis-ai_postgres_dev_data`
was created under the project name `fluxis-ai`: informational only, the database container
and its volume were not touched.

**Account:** `tfl***1`, connected in DEV. It is also connected in TEST, where it is already
invalid (case 8 and S7 of phase 2). F4 and F7 revoke it at Google, which also affects TEST
(shared Google project). The PO reauthorizes it in DEV after each real disconnect (F6, and
after F7 if more checks follow). AT never runs a real disconnect without the PO's OK at that
moment. Evidence: times, statuses, codes, counts and the network list (method, path, status);
the email masked, no screenshots for F2.

**Order** (one reconnect in the middle, one at the end if needed): F1 → F2 → F3 → F5b (with
F4) → F5 → F6 → F8 → F7.

| Case | Steps | Expected |
|---|---|---|
| F1 Cancel and `Escape` | AT on «Correo» (`CONNECTED`), DevTools Network open: «Desconectar» → «Cancelar»; again → `Escape` | No change; one `GET /api/gmail/connection/status` per opening; no `DELETE`; focus back on «Desconectar» |
| F2 Texts | AT opens the dialog in `CONNECTED` and copies its text with the email masked | The `CONNECTED` texts of 10.7, «Cancelar» focused, «Desconectar y borrar»; no message count |
| F3 Read error | With the PO's OK, AT replaces `fetch` in the tab so that only `/api/gmail/connection/status` fails, opens the dialog, then restores `fetch` and clicks «Reintentar» (snippet below) | Error text, no «Desconectar y borrar», no `DELETE`, panel unchanged; after «Reintentar» the `CONNECTED` content. The frontend uses `fetch` for this call (`lib/api-client.ts`) |
| F5b + F4 Dialog open in B, real disconnect from A | Tabs A and B on «Correo». AT opens the dialog in B and leaves it open. **PO runs Q-A, then gives the OK.** AT in A: dialog → «Desconectar y borrar» (F4). Then AT clicks «Desconectar y borrar» in B (F5b) | A (F4): «Gmail desconectado. Google ha confirmado la revocación del acceso.», «Revocada»; Q-B: one `GMAIL_DISCONNECT`, `REMOTE_REVOCATION_CONFIRMED`, `emailRecordsDeleted` = the Q-A count before; Q-A after: no row for the connection. B (F5b): «La conexión ha cambiado…», no `DELETE` from B (Network); Q-B: only the `GMAIL_DISCONNECT` of A |
| F5 Stale tab | Without reloading B (still «Conectada» behind the closed dialog, or a third tab opened before F4), AT clicks «Desconectar» | «Esta cuenta ya estaba desconectada…», «Cerrar» only; no `DELETE`; the tab shows «Revocada»; Q-B: no new `GMAIL_DISCONNECT` (no `CREDENTIALS_ABSENT`) |
| F6 Reconnect from «Correo» | **PO**: «Conectar Google» and the Google consent with `tfl***1`. AT syncs | Back on `/correo?gmail=connected`, cleaned to `/correo`; «La cuenta de Google se ha conectado.»; first sync `FULL` from empty |
| F8 History | Right after F6, AT uses the browser «Atrás» | Does not return to `?gmail=connected`; no OAuth message again |
| F7 Disconnect from `REAUTH_REQUIRED` | **PO** removes «Fluxis AI» at Google for `tfl***1` (also affects TEST, already revoked there). AT syncs → «Reautorización necesaria». **PO runs Q-A, then gives the OK.** AT: «Desconectar» → `REAUTH_REQUIRED` text → «Desconectar y borrar» | The `REAUTH_REQUIRED` dialog text and result message of 10.7; Q-B: `GMAIL_DISCONNECT` `CREDENTIALS_ABSENT` with `emailRecordsDeleted` = the Q-A count before; Q-A after: no row. The PO reconnects afterwards if more checks follow |

Note on F5: after F5b, tab B already shows «Revocada» (the dialog stored the new status).
For F5 use a tab that was opened before F4 and has not read the status since (for example a
third tab C, or B if the dialog was not opened there).

F3 snippet for the DevTools console (only that tab; nothing is stored):

```js
window.__realFetch = window.fetch
window.fetch = (input, init) => String(input instanceof Request ? input.url : input).includes('/api/gmail/connection/status')
  ? Promise.reject(new TypeError('F3 simulated failure'))
  : window.__realFetch(input, init)
// After the check:
window.fetch = window.__realFetch
```

Queries for the PO (read-only, as in 9.6: saved as an ASCII file whose first line is
`SET default_transaction_read_only = on;`, run without `-c`):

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
```

#### Results (AT, DEV, 2026-12-16)

Chrome on `localhost:5173/correo`, backend rebuilt from `feat/day17-phase3`; tabs A, B and a
third tab C opened before F4. Evidence: UTC times, statuses, codes, counts and the Network
list; email masked; no screenshots; no `code` or `state` recorded. Queries Q-A and Q-B run by
the PO, read-only. Connection id shortened to `cc11...`.

| Case | Time (UTC) | Result | Evidence |
|---|---|---|---|
| F1 Cancel and `Escape` | 16:26:54–16:27:11 | OK | `alertdialog` with `aria-modal="true"`; focus on «Cancelar»; after «Cancelar» and after `Escape` the focus is back on «Desconectar». One `GET /api/gmail/connection/status` `200` per opening (2 in all); no `DELETE`; still «Conectada» |
| F2 `CONNECTED` texts | 16:27:19 | OK | The five texts of 10.7 word for word («Se desconectará la cuenta tfl***@gmail.com.»); «Cancelar» and «Desconectar y borrar»; no message count; `aria-labelledby` and `aria-describedby` present; no `DELETE` |
| F3 Read error | 16:33:15–16:33:33 | OK | With the PO's OK, F3 snippet applied: «No se pudo comprobar el estado de la conexión. No se ha desconectado nada.» with «Reintentar» and «Cancelar», no «Desconectar y borrar»; no request reached the network, no `DELETE`; panel still «Conectada». After restoring `fetch`, «Reintentar»: one `GET` `200` and the `CONNECTED` content |
| F4 Real disconnect from A | 16:35:47 | OK | Q-A before: `cc11...` 5 records. Network: `GET` 200, `GET` 200, `DELETE /api/gmail/connection` 200, `GET` 200, `GET /api/gmail/sync/status` 204. «Gmail desconectado. Google ha confirmado la revocación del acceso.», «Revocada». Q-B: one `GMAIL_DISCONNECT` (16:35:50.61), `REMOTE_REVOCATION_CONFIRMED`, `emailRecordsDeleted` 5. Q-A after: 0 rows |
| F5b Dialog open in B, confirmed after A | Opened 16:33:42; confirmed 16:35:59 | OK | «La conexión ha cambiado desde que abriste este aviso…», «Cerrar» only. Network of B: one `GET` 200, no `DELETE`. Q-B: no other `GMAIL_DISCONNECT` |
| F5 Stale tab C | 16:36:11 | OK | C still showed «Conectada». «Esta cuenta ya estaba desconectada, quizá desde otra pestaña. No se ha enviado ninguna desconexión.», «Cerrar» only; one `GET` 200, no `DELETE`; C shows «Revocada». Q-B: no `CREDENTIALS_ABSENT` |
| F6 Reconnect from «Correo» | 16:42:27–16:43:01 | OK | PO reconnected. URL cleaned to `/correo` (no `?gmail=connected`), «La cuenta de Google se ha conectado.»; 0 messages, «Nunca». Sync: `POST /api/gmail/sync` 200, «14 mensajes nuevos». Q-B: `GMAIL_CONNECT` `RECONNECTED` from `REVOKED` (16:42:27); `GMAIL_SYNC` `FULL` `SUCCEEDED`, `inserted` 14, `limitReached` false (16:43:01) |
| F8 «Atrás» | 16:43:20 | **Partial** | SPA part OK: «Atrás» does not return to `/correo?gmail=connected`. But the entry before `/correo` in Chrome's history is Google's consent page; going back to it, Google sent the callback again without any click: `GET /api/gmail/oauth/callback` → `302` → `/correo?gmail=error`; the panel cleaned the URL and showed «No se pudo completar la autorización de Google.». Q-B: no `GMAIL_CONNECT`; the connection stayed «Conectada» with 14 messages. See observations 1 and 2 |
| F7 Disconnect from `REAUTH_REQUIRED` | 16:49:40–17:05:33 | OK | PO removed the grant at Google. Sync (`POST` 200) → «Reautorización necesaria» with «Reautorizar Google» and «Desconectar» (P20: kept as implemented). Q-B: `GMAIL_SYNC` `FAILED` `REAUTH_REQUIRED` (16:49:42). Dialog: the `REAUTH_REQUIRED` text of 10.7, without «Los correos guardados se conservan», link to the Google permissions page in a new tab, focus on «Cancelar». Q-A before: 14. With the PO's OK: `DELETE` 200, both result texts of 10.7, «Revocada». Q-B: `GMAIL_DISCONNECT` (17:05:33.52), `CREDENTIALS_ABSENT`, `emailRecordsDeleted` 14. Q-A after: 0 rows |

**Status: F1–F8 OK** (F8 partial in this first run; repeated after decision 11 C, results
below).

**Final DEV state (after the F8 repeat):** connection `CONNECTED` since 17:37:50 UTC, with
14 messages (last sync at 17:44 UTC). Google granted `gmail.metadata` to `tfl***1` on the
reconnect. TEST still has no valid account (decision 10, open).

**Observations:**

1. **F8: Chrome «Atrás» to Google's consent page shows an OAuth error the user did not
   cause.** The backend rejected the replayed callback (the `state` was already consumed),
   so nothing changed: no event, the connection stayed `CONNECTED`. This is correct for
   security. In the F8 repeat the `env-dev` log holds the WARN line
   `Gmail OAuth callback rejected: reason=invalid_or_consumed_state` at 17:40:15 and at
   17:43:57 (F8.2). **The automatic replay does not always happen:** in the repeat, Google
   stayed on its consent page until the PO clicked «Continuar». P16 does not require control
   over Chrome's general history. Decided: A + C (decision 11).
2. **The F8 error message stayed in the panel** through a sync and the move to
   `REAUTH_REQUIRED`, and disappeared only with the F7 disconnect. Cause: the panel keeps the
   callback result read from the URL until a disconnect clears it
   (`GmailConnectionPanel.tsx`). Minor; it depends on observation 1. **Resolved by
   decision 11 C** (10.7): the callback message is now hidden when the connection state
   changes, on «Sincronizar ahora» and on opening «Desconectar»; F8.3 and F8.4 OK in the F8
   repeat.
3. P20 (8.1): the PO questioned the two buttons in `REAUTH_REQUIRED` during F7 and then
   withdrew it; no change.
4. The test account was written unmasked three times in this section; now `tfl***1`.
5. **F8 preparation: reconnect rejected for missing scopes (17:32:09 UTC).** The callback was
   rejected with `reason=missing_granted_scopes`: Fluxis requested `gmail.metadata` and Google
   granted only `openid`, `userinfo.email`, because the Gmail checkbox was not ticked on
   Google's consent screen. The backend connected nothing (correct), and the panel showed the
   generic «No se pudo completar la autorización de Google.». This is Day 16 observation 2,
   left out of phase 3 (10.1). Options given to AF and the PO: A (keep as is), B (specific
   message, in the backlog) or C (help text before connecting). Diagnosis row added to
   `gmail-integration.md` (row 7 of the connection errors table). **Decided: B** (PO, P22,
   added to phase 3): implemented in DEV (10.7), automated tests green (10.8); M1 and M2
   OK (below).

**AD analysis of observation 1 (proposal, not approved):**

- Fluxis cannot remove or skip the Google entry in Chrome's history: it belongs to another
  origin, and the browser keeps it whether the app navigates to Google with `push` or
  `replace`. A frontend-only fix is not possible.
- **Option A, accept (no code).** Document it as a known limitation in
  `gmail-integration.md`: going back to Google's consent page after connecting shows the
  generic error; nothing changes and the user can ignore it.
- **Option B, backend fix.** When the callback brings a `state` that **this user** already
  consumed and the connection is `CONNECTED`, redirect to `/correo` without `gmail=error`
  (no message), still logging the rejection at INFO or WARN with its own reason (for example
  `already_consumed_state`) and still writing nothing else. Unknown, expired or other-user
  `state` values keep `gmail=error`. The code is not exchanged again. Needs a lookup that
  separates "consumed by this user" from "missing or expired" (`OAuthAuthorizationRequestStore`),
  controller and test changes; no migration and no API contract change.
- **Option C, observation 2 only.** Clear the callback message when the connection status
  changes or on the next user action (sync, opening the dialog). Frontend only; can go with A
  or B.
- AD recommends **B + C** if AF and the PO want the user to see no error, otherwise **A + C**.
  Either way F8 is repeated after the change or the decision.

**Decided (PO, validated by AF, 2026-12-16): A + C**, B not implemented (10.5, decision 11;
implementation in 10.7). C is implemented in the frontend only; the frontend change needs no
backend rebuild (Vite serves the working copy).

**F8 repeat (AT, DEV, 2026-12-16): OK.** Plan: after the PO reconnects `tfl***1` from
«Correo», «Atrás» once (F8.1); if Google sends the callback again, the error of limitation A
with no state change (F8.2); the error disappears on «Sincronizar ahora» (F8.3) and on
opening «Desconectar», also after «Cancelar» (F8.4). Evidence rules as above; times UTC.

| Subcase | Time (UTC) | Result | Evidence |
|---|---|---|---|
| Preparation | 17:32–17:37:50 | — | Tab A reloaded with the current frontend, DEV not rebuilt. First reconnect attempt rejected (observation 5). PO reconnect OK at 17:37:50; Q-B: `GMAIL_CONNECT` `RECONNECTED` from `REVOKED`, with `gmail.metadata` |
| F8.1 SPA history | 17:38 | OK | From «Conectada», on `/correo` without parameters, «Atrás» does not bring back `?gmail=connected`: it goes to Google's consent page |
| F8.2 Callback replay | 17:40:15 and 17:43:57 | OK | Google did not send the callback by itself; the PO clicked «Continuar». `env-dev` log: `Gmail OAuth callback rejected: reason=invalid_or_consumed_state` (two lines). Back on `/correo` with the URL cleaned, «No se pudo completar la autorización de Google.», status still «Conectada». After 30 s with no action the message was still shown. Q-B: no `GMAIL_CONNECT` after 17:37:50. The 17:40:15 message disappeared because the PO clicked «Atrás» and «Adelante», as expected |
| F8.3 Hidden on sync | 17:44:35 | OK | With the error shown, «Sincronizar ahora»: the error disappears at once. `POST /api/gmail/sync` 200; «Sincronización completada: 14 mensajes nuevos.»; 14 stored |
| F8.4 Hidden on opening the dialog | 17:45:33–17:45:52 | OK | Scenario repeated, error shown and «Conectada». Opening «Desconectar» hides the error; «Cancelar» gives the focus back to «Desconectar». One `GET` status 200, no `DELETE`; still «Conectada» with 14 |

Note: the rejection for F8.4 (about 17:45:33) is not in the log AT holds, because the log was
copied before it. On screen it looked the same as F8.2.

The optional step (remove the grant at Google and sync, to see the error hidden on the move
to «Reautorización necesaria») was not run; that transition is covered by the automated
tests (10.8).

#### P22 manual cases M1 and M2 (AT and PO, DEV; run 2026-12-16: M1 and M2 OK)

**Backend rebuild (PO).** P22 changes the backend redirect, so `env-dev` must be rebuilt
from the working copy of `feat/day17-phase3`. From the main checkout, in PowerShell:

```powershell
docker tag fluxis-ai-backend:env-dev fluxis-ai-backend:env-dev-pre-p22
docker build -t fluxis-ai-backend:env-dev backend
docker compose --project-name fluxis-env-dev --env-file .env.dev --file compose.dev.yaml up -d --no-deps backend_env_dev
```

Then check, as in the phase 3 preparation above:

- Health: `Invoke-RestMethod http://localhost:8083/actuator/health` → `UP` (it can take
  about two minutes).
- No migration: `docker logs env-dev 2>&1 | Select-String "Successfully applied|up to date"`
  shows «Schema "public" is up to date» and no «Successfully applied»; the read-only query
  `SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;`
  (ASCII file, first line `SET default_transaction_read_only = on;`, run without `-c`)
  returns `18 | t`.
- Frontend: Vite serves the working copy; reload the «Correo» tab. Recreating `env-dev`
  ends the Fluxis session: log in again.
- Rollback: `fluxis-ai-backend:env-dev-pre-p22` (no migration to undo).

**Rebuild result (PO, 2026-12-16): OK.** Previous image tagged `env-dev-pre-p22`; new image
built from the working copy of `feat/day17-phase3` (config `1dc34a8be9cc`); `env-dev`
recreated with `--no-deps` (backend only). Health `UP` (liveness, readiness) after a first
attempt that hit the backend while it was still starting. Flyway at startup (18:23:22
UTC): «Schema "public" is up to date. No migration necessary.», no «Successfully applied»;
`flyway_schema_history` last row `18 | t` (read-only query). The Compose warning about the
volume `fluxis-ai_postgres_dev_data` is the known informational one; the database
container was not touched.

**Starting state.** DEV is `CONNECTED` (`tfl***1`, 14 messages), and «Conectar Google» /
«Reautorizar Google» only appear in `REVOKED` or `REAUTH_REQUIRED`. Two ways to get there:

| Option | How | DEV effect | TEST effect |
|---|---|---|---|
| 1. PO removes the grant at Google (recommended) | PO removes «Fluxis AI» for `tfl***1` at Google; AT clicks «Sincronizar ahora» → «Reautorización necesaria» | `REAUTH_REQUIRED`; the 14 messages are kept; no real disconnect and no `DELETE` by AT | The grant removal revokes `tfl***1` in every environment (shared Google project). TEST already has no valid account (decision 10), so nothing new breaks there |
| 2. Real disconnect authorized by the PO | AT: «Desconectar» → «Desconectar y borrar», with the PO's OK at that moment | `REVOKED`; the 14 messages are deleted (D2-A, irreversible) | Same as option 1: Fluxis revokes `tfl***1` at Google |

AD recommends **option 1**: it needs no real disconnect, deletes no data, and tests M1
from `REAUTH_REQUIRED` («Reautorizar Google»). The `REVOKED` path («Conectar Google») runs
the same backend code and is covered by `GmailOAuthServiceIT` and the panel tests (10.8).
Option 2 only if AF or AT want the `REVOKED` path by hand.

| Case | Steps | Expected |
|---|---|---|
| Preparation | PO rebuilds `env-dev` (above). Starting state by option 1 (or 2). PO runs Q-A and Q-B | Panel «Reautorización necesaria» (or «Revocada»). Q-A: 14 (or 0 with option 2) |
| M1 Without the Gmail checkbox | **PO**: «Reautorizar Google» (or «Conectar Google»), same account `tfl***1`, and on Google's consent screen leaves the Gmail checkbox **unticked**; continues | Back on `/correo`, URL cleaned (no `gmail=` in the address bar); error «Google no concedió el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a Gmail.»; not the generic «No se pudo completar la autorización de Google.»; status unchanged («Reautorización necesaria» or «Revocada»). Q-B: no new `GMAIL_CONNECT`; Q-A unchanged. `env-dev` log: one WARN line `Gmail OAuth callback rejected: reason=missing_granted_scopes` with `missingScopes=gmail.metadata`, nothing else from that callback. Then «Desconectar» → «Cancelar» (only in `REAUTH_REQUIRED`): the message disappears, no `DELETE` |
| M2 With the Gmail checkbox | **PO**: «Reautorizar Google» (or «Conectar Google») again, ticking the Gmail checkbox | Back on `/correo`, «La cuenta de Google se ha conectado.», «Conectada». Q-B: `GMAIL_CONNECT` `REAUTHORIZED` from `REAUTH_REQUIRED` (or `RECONNECTED` from `REVOKED`) with `gmail.metadata`. AT: «Sincronizar ahora» works (`INCREMENTAL` with the 14 kept messages, or `FULL` from empty with option 2) |

Evidence rules as in F1–F8: UTC times, statuses, codes, counts and the Network list; the
account masked (`tfl***1`); no `userId`, `code`, `state`, tokens, subjects, senders or
message ids; no screenshots with personal data. End state after M2: `tfl***1` connected in
DEV; TEST unchanged (no valid account).

**Results (AT, DEV, 2026-12-16): M1 and M2 OK.** Backend rebuilt as above. Starting state by
option 1: the PO removed the grant of «Fluxis AI» at Google for `tfl***1`; AT synced at
18:32:09 (`POST /api/gmail/sync` 200) and the panel moved to «Reautorización necesaria».
Q-B: `GMAIL_SYNC` `FAILED` `REAUTH_REQUIRED` (18:32:11). Q-A: `cc11...` 14 records. Queries
run by the PO, read-only. Times UTC.

| Case | Time (UTC) | Result | Evidence |
|---|---|---|---|
| M1 Without the Gmail checkbox | 18:35:01–18:35:24 | OK | PO: «Reautorizar Google», Gmail checkbox left unticked. Back on `/correo` with the URL cleaned (no `gmail=`); «Google no concedió el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a Gmail.», **not** the generic message; status still «Reautorización necesaria» with 14. Opening «Desconectar» hides the message (decision 11 C); after «Cancelar», one `GET` status 200 and **no `DELETE`**. Q-A: 14, unchanged. Q-B: no `GMAIL_CONNECT` after 17:37:50. Log: one line `Gmail OAuth callback rejected: reason=missing_granted_scopes requestedScopes=openid,email,gmail.metadata grantedScopes=userinfo.email,openid missingScopes=gmail.metadata` (18:35:02.561) |
| M2 With the Gmail checkbox | 18:37:29–18:37:46 | OK | PO: «Reautorizar Google», Gmail checkbox ticked. Back on `/correo` with the URL cleaned: «La cuenta de Google se ha conectado.», «Conectada», 14 messages kept. Q-B: `GMAIL_CONNECT` `REAUTHORIZED` from `REAUTH_REQUIRED` (18:37:30), with `gmail.metadata` and `refreshTokenStored` true. Sync: `POST /api/gmail/sync` 200, «Sincronización completada: 0 mensajes nuevos.», 14 stored; Q-B `GMAIL_SYNC` `INCREMENTAL` `SUCCEEDED`, `inserted` 0 (18:37:46). The connection message disappeared on the sync (decision 11 C) |

Observations:

1. About 0.7 s between the page load (18:35:01.888) and the log line (18:35:02.561): Docker
   VM clock drift, as in D6. Not a defect.
2. The `REVOKED` path («Conectar Google») was not run by hand. It runs the same backend code
   and is covered by `GmailOAuthServiceIT` and the panel tests (10.8), as planned above.
3. After the return from Google, the browser extension does not keep the Network requests of
   the callback. The evidence of the redirect is the cleaned final URL, the message shown and
   the log line.

**Final DEV state (after M2):** `tfl***1` `CONNECTED` since 18:37:30 UTC, 14 messages, last
sync 18:37:46 UTC. TEST still has no valid account (decision 10, open).

Next: AF review and PO acceptance; then the PO makes the single phase 3 commit on
`feat/day17-phase3`. (Done: accepted on 2026-12-16, section 10.13.)

### 10.11 Documentation

Updated in this phase:

- This document (status, phase table, section 10).
- `gmail-integration.md`: status line, callback redirect to `/correo`, disconnect
  confirmation and disconnect from `REAUTH_REQUIRED`, panel location; two diagnosis rows
  (browser «Atrás» to Google's consent page, limitation A of decision 11; Gmail permission
  not granted, row 7 updated with the P22 message); callback values with `missing_scopes`
  and the note to deploy backend and frontend together (P22).
- `day-16-gmail-oauth.md`: "Follow-up", Day 17 follow-up of observation 2 (P22).
- `README.md` (docs index): Day 17 document and V18 notes.

Left for the Day 17 closure (from the 1.6 list): `data-model.md` (Gmail tables V15–V18,
`GMAIL_*` audit events), `security.md` (stored metadata, retention, D2-A, refresh,
`GMAIL_SYNC`, disconnect confirmation), `environment-validation.md` (`GMAIL_SYNC_*` only in
DEV/TEST, shared Google project, session and log lost on recreate, queries without `-c`,
V18 per environment), the full Day 17 section of `gmail-integration.md`, `architecture.md`
(`gmail` package), the "Follow-up" of `day-16-gmail-oauth.md` (observations 3 and 6), and
the Day 17 closure table here.

### 10.12 Files

- Frontend: `features/gmail/GmailDisconnectDialog.tsx` (new), `features/gmail/GmailPage.tsx`
  (new), `features/gmail/GmailConnectionPanel.tsx`, `features/gmail/gmail.queries.ts`
  (`useStoreGmailConnection`), `app/App.tsx` (route `correo`), `app/Layout.tsx`
  («Correo» entry), `features/dashboard/DashboardPage.tsx` (panel removed),
  `features/gmail/GmailSyncSection.tsx` (`onSyncStart`, decision 11 C);
  `GmailConnectionPanel.tsx` also has the P22 message. Tests:
  `GmailDisconnectDialog.test.tsx` (new), `GmailConnectionPanel.test.tsx`,
  `GmailSyncSection.test.tsx`, `App.test.tsx`.
- Backend: `GmailOAuthController.java` (redirect path; `missing_scopes` redirect, P22).
  Tests: `GmailOAuthControllerTest.java`, `GmailSyncServiceIT.java`,
  `GmailOAuthServiceIT.java` (P22).
- Docs: `day-17-gmail-sync.md`, `gmail-integration.md`, `README.md`,
  `day-16-gmail-oauth.md` (P22 follow-up).

### 10.13 Acceptance (PO, 2026-12-16)

Decision recorded from the working chat by AD.

**Phase 3 accepted by the PO in DEV.** Basis:

| Item | Result |
|---|---|
| Implementation P11–P22 | Accepted |
| Manual cases F1–F8 (F8 repeated after decision 11 C) | Approved by AT |
| Manual cases M1 and M2 (P22) | Approved by AT |
| Automated tests, frontend and backend (10.8) | Approved, as reported by AD |
| Documentation | Approved by AT |
| Decision 11 (A + C) | Implemented and validated |
| P22 (`missing_scopes`) | Implemented and validated |

Status:

| Item | Status |
|---|---|
| AF functional acceptance | Accepted, on the evidence reported |
| PO acceptance | **Accepted** |
| Phase 3 in DEV | **Closed** |
| Commit | Pending: one single commit by the PO on `feat/day17-phase3`, after checking `git status` and that the three new frontend files are included (`GmailDisconnectDialog.tsx`, `GmailDisconnectDialog.test.tsx`, `GmailPage.tsx`) |
| PR | Pending |
| Merge | Not authorized |

Expressly left out of this closure:

- P17: race between a running sync and a disconnect (10.9), documented, not fixed.
- Decisions 8 and 10: reserved to the PO.
- Tests and deployment in TEST and PROD.
- Day 17 closure documentation (10.11).
