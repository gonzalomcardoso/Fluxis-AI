# Day 16 — Gmail OAuth: validation record

Branch: `feat/d16` · Prepared by: AD · Manual testing in DEV: AT with the PO · Accepted by: AF · Closed by: PO

This document gathers the evidence needed to accept and close Day 16. The technical detail,
the decisions and the full manual checklist are in
[gmail-integration.md](gmail-integration.md).

> **No secrets.** This record must not contain tokens, ciphertext, OAuth codes, `state`
> values, cookies, the Client Secret, encryption keys or the contents of `.env.dev`. Test
> account emails are masked (for example `cu***-a@example.com`) and Google `sub` values are
> shortened (for example `1234…7890`).

## Delivered scope

- OAuth flow in the backend with a single-use `state` and PKCE.
- Connection status (`CONNECTED`, `REAUTH_REQUIRED`, `REVOKED`) without exposing tokens.
- Disconnect with revocation at Google, local cleanup, a visible result in the UI and an
  audit event.
- Day 16 decisions:
  1. A different Google account is only accepted after `REVOKED` (same row); in every other
     status the answer is `409`.
  2. Revocation has no automatic retries: it is audited and the UI asks for manual
     revocation when Google does not confirm it.
  3. `requireReauthorizationForCurrentUser()` is reserved for Day 17.

## 1. Automated evidence (AD)

Run on 2026-12-05 on the working copy of `feat/d16`
(`C:\Users\pudre\Documents\GitHub\Fluxis-AI`) and repeated on 2026-12-07, after the manual
DEV tests, with the same results (exit code 0 in every command).

| Suite | Command | Result |
|---|---|---|
| Backend, unit tests | `.\mvnw.cmd verify` | 135/135, 0 failures, 0 errors, 0 skipped |
| Backend, integration (`*IT`, Testcontainers + `postgres:18`) | `.\mvnw.cmd verify` | 49/49, 0 failures, 0 errors, 0 skipped · BUILD SUCCESS |
| Frontend, tests | `npx vitest run` (from `C:\`) | 24/24 in 9 files (26/26 on 2026-12-08, after the fix of the stale callback message) |
| Frontend, types | `npx tsc --noEmit -p .` | No errors |
| Frontend, lint | `npm run lint` | No errors or warnings |
| Frontend, production build | `npm run build` | Successful (chunk size warning > 500 kB, already existing) |

Day 16 specific tests included in those figures:

- Account change after `REVOKED` on the same row, with encryption bound to the new `sub`
  (`GmailOAuthServiceIT`, `ConnectedAccountServiceTest`).
- `409` with another account while `CONNECTED` and `REAUTH_REQUIRED`; the entity rejects the
  change unless it is in `REVOKED`.
- Classification of the five disconnect results and their audit events
  (`GmailConnectionServiceTest`).
- Panel: revocation-confirmed message, manual revocation warning with a link to Google for
  `REMOTE_REVOCATION_UNCONFIRMED` and `CREDENTIAL_READ_ERROR`, empty browser storage and
  rejection of unknown results (`GmailConnectionPanel.test.tsx`).

Environment note: on Windows, Vitest must be launched from a path with an uppercase drive
letter (`C:\...`); from `c:\...` the whole suite fails without any error in the code.

### Secrets review (AD, 2026-12-05)

| Scope | Result |
|---|---|
| `docs/`, `backend/src`, `frontend/src`, `.env*.example` | No Client Secret (`GOCSPX-`), real Client ID, Google tokens (`ya29.`, `1//`), JWT, real ciphertext or personal emails. |
| Test fixtures | Synthetic values only. The key in `GmailOAuthServiceIT` is a test key (it decodes to `0123456789abcdef…`) and is not used in any environment. |
| Logs of the automated runs (Maven, Vitest, lint, build) | No secrets: 0 matches for Google credential patterns, JWTs or personal emails. The synthetic test tokens do not appear either. |
| Real `.env` and `.env.*` | Ignored by Git (`.gitignore`); AD did not read them. |

## 2. Manual testing in DEV (PO → AF)

### Critical test approved

The PO approved, with HTTP and visual evidence, reconnecting with a different account after
`REVOKED`:

- `GET /api/gmail/connection/status` → `CONNECTED`, a `providerAccountId` different from the
  previous one and the same row reused.
- Scopes `openid`, `email` and `gmail.metadata` present, and `tokenExpiresAt` set.
- Frontend with `?gmail=connected` and the connection message.
- Later disconnect → `REVOKED`.

Earlier incident on record: a first attempt returned `?gmail=conflict` because DEV was
running a backend version without the account-change fix. The later approved test confirms
that DEV runs the corrected version.

### Evidence per case

Cases are defined in [gmail-integration.md](gmail-integration.md), section "Manual test
checklist in DEV". Statuses: OK, FAILED, PARTIAL or NOT RUN. User-interface messages are
quoted exactly as the (Spanish) UI shows them.

| # | Case | Status | Date | Evidence (no secrets) | Notes |
|---|---|---|---|---|---|
| 1 | Connect | PARTIAL | 2026-12-07 | Reauthorization from `REVOKED` with a real click by the PO: message "La cuenta de Google se ha conectado.", `?gmail=connected`, status `CONNECTED`, scopes `openid`, `email` and `gmail.metadata`, no token fields in the response. Q1/Q3 (AD, 2026-12-07): see "Database evidence" below | Connecting from scratch (no previous row) cannot be repeated without deleting the `connected_accounts` row |
| 2 | Cancel the consent | OK | 2026-12-07 | Real cancellation on the Google screen; the connection did not change (status verified through the API) | Q1 at the time of the test can no longer be read (the row changed later in the session). Indirect DB evidence: cancelled flows left their requests unconsumed in Q3 (a cancel redirects before any database write) and there is still a single `connected_accounts` row |
| 3 | Gmail permission denied | NOT RUN | 2026-12-09 | Closed by AP: covered by case 2 (DEV, OK) and the automated `callbackRejectsMissingGmailMetadataWithoutFetchingUserInfoOrConnecting` test (`MISSING_SCOPES`). The Google screen has a single permission and no checkbox to untick, so the case is not executable manually |
| 4 | Disconnect | PARTIAL | 2026-12-07 | Status `REVOKED` verified; Fluxis disappears from myaccount.google.com/connections; the "Reautorizar Google" button appears. Q2 (AD): `GMAIL_DISCONNECT` / `DISCONNECT` / `REMOTE_REVOCATION_CONFIRMED` at 18:08 CET | Direct Q1/Q2 in `REVOKED` (AD, 2026-12-08 02:34 CET, after the disconnect at 02:31:33 CET). Q1: single row, same `id` `cc11…68ee` and `sub` `1058…2676`, `REVOKED`, `has_access_token = false`, `has_refresh_token = false`, `access_prefix` empty, `token_expires_at` empty, `revoked_at` 02:31:33, `connected_at` unchanged (2026-12-07 19:05:46); `granted_scopes` kept for traceability. Q2: `GMAIL_DISCONNECT` / `DISCONNECT` / `REMOTE_REVOCATION_CONFIRMED` at 02:31:33. Nothing missing from the database; the verdict is for AF/PO |
| 5 | Reconnect the same account | OK | 2026-12-07 | From `REVOKED`, with a real click by the PO: same `id`, `revoked` cleared, full scopes, new `connectedAt`. Repeated a second time with the same result. Q1 (AD): single row, `id` `cc11…68ee`, `CONNECTED`, `revoked_at` empty, `access_prefix = v1:`, both tokens present. Q3: `consumed_at` set for every completed flow | See the note on automated clicks |
| 6 | Change account after disconnecting | OK | | HTTP and visual evidence approved by the PO (see above) | Same row, new `providerAccountId`, scopes and `tokenExpiresAt` present |
| 7 | Silent change blocked | OK | 2026-12-07 | With account A `CONNECTED`, flow with account B and a real click by the PO: `?gmail=conflict` and "La cuenta de Google no coincide con la identidad conectada.". The connection did not change (same `id`, `connectedAt`, `providerAccountId` and scopes) | Q1 at the time of the test can no longer be read. Indirect DB evidence: the conflicting flows consumed their `state` (Q3) without any connect or disconnect afterwards, and there is still a single row |
| 8 | Access already revoked at Google | OK | 2026-12-07 | With account A `CONNECTED`: access removed at myaccount.google.com/connections, then "Desconectar" in Fluxis. Message "Gmail desconectado. El acceso ya estaba revocado en Google.", status `REVOKED`, same `id`. Q2 (AD): `GMAIL_DISCONNECT` / `DISCONNECT` / `TOKEN_ALREADY_REVOKED` at 18:56 CET, which matches the UI message | |
| 9 | Reuse the callback | OK | 2026-12-07 | A real, already consumed callback (captured in DevTools after a reauthorization with a real click) loaded again: `?gmail=error` with "No se pudo completar la autorización de Google.". The connection did not change (`CONNECTED`, same `id`, `connectedAt` and scopes) | `code` and `state` are not recorded. Q1/Q3 (AD): no request was created after 19:04:59 CET, the only row was last written at 19:05:46 CET (`connected_at` = `updated_at`) and there is a single row. This proves "no change" if the replay happened after 19:05:46 CET; AT/PO to confirm the replay time |
| 10 | Nothing sensitive in the browser | PARTIAL | 2026-12-07 | With the account connected: no tokens or credentials in browser storage (`localStorage` only holds a TanStack Query devtools UI flag; `sessionStorage` was read as empty earlier and later blocked by the testing tool) and no cookie visible from JavaScript; the status response has no token fields | The PO's DevTools capture (Application and Network tabs) is missing |
| 11 | Per-user isolation | NOT RUN | | | Needs a second Fluxis user. **Deferred to TEST (PO decision, 2026-12-08)**, where several test users exist: with user X connected, user Y must see "No hay ninguna cuenta de Google conectada." and status `204`, and must not be able to see or change X's connection |

### Database evidence (AD, 2026-12-07, about 19:40 CET)

Queries Q1, Q2 and Q3 (section B of [gmail-integration.md](gmail-integration.md)) run by
AD at the PO's request, read-only (`SELECT`) on `postgres-dev`, with the values masked in
SQL. AT has no database access. Times are CET.

Q1. There is a single row in `connected_accounts`:

| Field | Value |
|---|---|
| `id` | `cc11…68ee` |
| `status` | `CONNECTED` |
| `provider_account_id` | `1058…2676` |
| `account_email` | masked (test account) |
| `granted_scopes` | `email`, `gmail.metadata`, `openid` |
| `has_access_token` / `has_refresh_token` | true / true |
| `access_prefix` | `v1:` |
| `connected_at` = `updated_at` | 2026-12-07 19:05:46 |
| `revoked_at` | empty |

Q1 only shows the current state. The states in between (for example `REVOKED` after case 4)
are not kept, so they cannot be read afterwards.

Q2. Disconnect events (`GMAIL_DISCONNECT` / `DISCONNECT`) on 2026-12-07:

| Time | Result | Case |
|---|---|---|
| 18:08:26 | `REMOTE_REVOCATION_CONFIRMED` | 4 |
| 18:56:31 | `TOKEN_ALREADY_REVOKED` | 8 |

Earlier events (2026-11-28 and 2026-12-05) are all `REMOTE_REVOCATION_CONFIRMED`. No
`DISCONNECT_FAILED`.

Q3. There were 11 requests on 2026-12-07:

- 6 consumed: 18:04, 18:18, 18:52, 18:54, 18:58 and 19:05.
- 5 never consumed: 16:52 (2), 18:00, 18:01 and 18:06. These are cancelled or abandoned flows.

Across all dates there are 24 requests, of which 16 were consumed.

How to read Q3, according to the code:

- A cancel (`?error=` from Google) redirects before any database write, so its request stays
  unconsumed.
- `state` is consumed in its own transaction before the token exchange. Callbacks rejected
  later, because of a conflict or missing scopes, therefore also show as consumed.

### AT retest and follow-up (2026-12-08, CET)

Retest of the panel fix for observation c (see section 3) plus the follow-up of cases 9 and
10. Browser: Chrome, Fluxis session of the PO; the PO did every Google click by hand. The
verdicts in the table above are not changed; this block adds evidence.

| Step | Status | Time | Evidence (no secrets) |
|---|---|---|---|
| 1a. `/dashboard?gmail=error` | OK | 02:30:58 | "No se pudo completar la autorización de Google." is shown and the URL becomes `/dashboard` with no `gmail` parameter |
| 1b. Reload (F5) | OK | 02:31:08 | Navigation type `reload`; the error message is no longer shown and the panel shows "Desconectar" |
| 1c. "Desconectar" with the error visible | OK | 02:31:33 (AD, database time) | Only "Gmail desconectado. Google ha confirmado la revocación del acceso." is shown, with no earlier error message. Status `REVOKED`, same `id` (`cc11…68ee`), "Reautorizar Google" link shown |
| 1d. `/dashboard?gmail=conflict&x=1` | OK | 02:31:17 | "La cuenta de Google no coincide con la identidad conectada." is shown and the URL becomes `/dashboard?x=1` (no `gmail`, `x` kept). Run with the account still `CONNECTED`, before step 1c |
| 1e. Reauthorization by the PO | OK | 02:37:19 | "La cuenta de Google se ha conectado." is shown and `?gmail=connected` is not in the URL. Status `CONNECTED`, same `id`, same account (ends in 2676), new `connectedAt` 02:36:17 CET, scopes `gmail.metadata`, `openid` and `email` |
| Case 9, replay time | OK | 2026-12-07, about 19:09–19:11 | The already consumed callback was reloaded after the PO pasted it, which is after the last write of the row (19:05:46 CET). Together with the AD database evidence, this proves that the replay changed nothing. The exact second was not recorded |
| Case 10, browser storage | OK | 02:44 | Evidence from the PO's DevTools (Application tab, `http://localhost:5173`): `sessionStorage` has no entries; the only cookie is `JSESSIONID` (`HttpOnly`, `SameSite=Lax`, session lifetime, no `Secure` flag in DEV over `http`); no tokens. `localStorage` was read by AT with a script (02:37): only the TanStack Query devtools flag `TanstackQueryDevtools.open`. The `GET /api/gmail/connection/status` response has `id`, `provider`, `providerAccountId`, `accountEmail`, `grantedScopes`, `tokenExpiresAt`, `status` and `connectedAt`, and no token fields |
| Step 5, test-only account | OK | 02:32 | The PO confirmed that the connected account (A) is a test account and that account B is personal and is not connected to Fluxis |

Notes:

- Proposed status for case 10: OK. The table row above still says PARTIAL; the PO or AD
  decides whether to update it.
- Account B is personal, so the line "Test account B" in section 3 should read "Personal
  account B (not connected to Fluxis)". Its permission was removed at Google by AT at the
  PO's request on 2026-12-08, shortly after 03:00 CET (exact time not recorded): Fluxis AI no
  longer appears in the connected apps of account B, and the other apps were not touched.
  Account A stayed connected.
- DEV `Secure` flag: the session cookie has no `Secure` flag over `http`. This is expected in
  DEV; it must be set when the app is served over HTTPS (TEST/production).
- The `JSESSIONID` value appeared in a screenshot shared in the chat. The PO logs out of
  Fluxis at the end of the testing to invalidate that session.

## 3. Open observations (do not block Day 16)

- Connecting an account does not create an audit event; only disconnecting does. Proposal
  pending a decision from AP/PO.
- Callback rejections (`conflict`, `error`) leave no trace in logs or audit, which made the
  conflict harder to diagnose in DEV. Proposal pending a decision.
- `requireReauthorizationForCurrentUser()` is not called yet; it will be used on Day 17.
- Findings from the manual test (AT, 2026-12-07):
  - Automated clicks on Google's permissions screen returned the callback without
    `gmail.metadata` (only `email` and `openid`) and Fluxis rejected it with the generic
    error, leaving the connection unchanged. With a real click by the PO the same flow
    returned the scope and connected. The exact cause is not confirmed; automation must not
    be used to grant this permission.
  - The `fluxis-ai-backend:env-dev` image dates from 2026-12-05 00:05 (CET) and the
    container was started the same day. The recent backend work is not confirmed in Git, so
    it cannot be guaranteed that the image contains all the current code. Decision for the
    PO: rebuild DEV before closing.
    **AD check (2026-12-07): the image does contain the current code.**
    - No file under `backend/src/main` was modified after the image was built.
    - All 31 classes of the `gmail` package in `/app/app.jar` have the same members as the
      working copy. Byte-level differences come only from different compilers (javac in
      Docker, the IDE compiler locally).
    - The jar contains `replaceRevokedIdentity` and its call, the five disconnect results,
      and the `revoke()` that clears both tokens and `tokenExpiresAt`.

    No rebuild is needed for Day 16; the PO decides.
  - The earlier error message stays visible next to the disconnect message, and the URL
    keeps `?gmail=error`. Cause: the panel derives the callback message from the URL and
    never clears the parameter. **Fixed on Day 16 (PO decision, 2026-12-08):**
    - The panel reads `gmail` once and removes it from the URL (`replace`), keeping any
      other parameters.
    - A disconnect hides the earlier callback message.
    - Covered by two new tests in `GmailConnectionPanel.test.tsx`.
    - Needs a manual recheck in DEV (Vite serves the working copy, so no rebuild is needed).
  - The status response in `REVOKED` still returns `providerAccountId` and `accountEmail`.
    `tokenExpiresAt` is returned with the value `null` (`revoke()` clears it). Proposal
    pending a PO decision.
  - The Fluxis session expired after about 27 hours (`401`) and a new login was required.
  - Personal account B (not connected to Fluxis) had the metadata permission granted at
    Google from the earlier case 7. It was removed on 2026-12-08 (see the AT follow-up in
    section 2).

PO decision (2026-12-08): the audit event on connect, the trace of callback rejections and
the trimming of the `REVOKED` status response are moved to the start of Day 17.

## 4. Acceptance and closure

| Step | Owner | Status | Date | Remarks |
|---|---|---|---|---|
| Automated evidence | AD | Delivered | 2026-12-05 | Repeated on 2026-12-07 with the same results |
| Database evidence Q1/Q2/Q3 | AD | Delivered | 2026-12-07 | See "Database evidence" in section 2 |
| Critical reconnect test in DEV | PO | Approved | | |
| Remaining DEV checklist cases | PO / AF | Closed in TEST | 2026-12-09 | AT: 6 OK (2, 5, 6, 7, 8, 9), 3 PARTIAL (1, 4, 10), 2 NOT RUN (3, 11). TEST closed 1, 4, 10 and 11; case 3 is covered by case 2 and the automated `MISSING_SCOPES` test (AP decision) |
| Retest of observation c and follow-up of cases 9 and 10 | AT | Delivered | 2026-12-08 | See "AT retest and follow-up" in section 2 |
| Functional acceptance | AF | Accepted with remarks | 2026-12-13 | See "Functional acceptance (AF, 2026-12-13)" below |
| Commit, PR and merge of `feat/d16` | PO | Done | 2026-12-08 | PR #17 merged into `dev` (merge commit `7b582c9`); the `feat/d16` branch was deleted |
| DEV approval (rule 4) | PO | Approved | 2026-12-09 | Testing continues in TEST |
| Validation in TEST | PO | Completed — PASS with remarks | 2026-12-09 | AP recommendation. AF accepted with remarks on 2026-12-13. See section 5 |
| Deployment to PROD | PO / AD | Done | 2026-12-09 | Approved by the PO without waiting for AF. Gmail enabled the same day; API documentation disabled and callback rejection logs added on 2026-12-10. See section 6 |
| PROD smoke test | PO / AD | Done | 2026-12-10 | Connect, disconnect and reconnect checked through the audit log (Q2) and Q1. See section 6 |
| Day 16 closure | PO | Closed | 2026-12-14 | Closed by the PO after the AF acceptance. Open items in "Follow-up" (section 6) stay open and do not block the closure |

### Functional acceptance (AF, 2026-12-13)

**Accepted with remarks.** Grounds:

- DEV: cases 2, 5, 6, 7, 8 and 9 OK; cases 1, 4 and 10 closed in TEST; case 3 covered by
  case 2 and an automated test (AP decision).
- TEST: PASS with remarks; case 11 (isolation between users) OK with remarks.
- PROD: smoke test 9/9 OK (2026-12-10).
- The items moved to Day 17 (audit event on connect, trace of callback rejections and the
  reduced `REVOKED` status response) are implemented and verified.

AF note: this acceptance does not authorize any change, deployment or environment
promotion.

## 5. TEST gate

### PO decisions (2026-12-09)

1. DEV is approved; the remaining tests, including case 11, continue in TEST.
2. Migrations V15, V16 and V17 are approved for TEST. Before them, TEST is at V14. The
   three migrations only create the new Gmail tables and their constraints, with no
   backfill. A backup of the TEST database is taken before the start.
3. TEST is built and started from the main checkout
   `C:\Users\pudre\Documents\GitHub\Fluxis-AI` on `dev` (`7b582c9`), following
   [environments.md](environments.md). Its `compose.test.yaml` already passes the Gmail
   variables, and its `.env.test` and `.env.dev` are the files in use. The old
   `prod\Fluxis-AI` and `test\Fluxis-AI` checkouts are no longer used, so the profile
   variables `$composeRoot`, `$testRoot`, `$testEnvFile` and `$devEnvFile` must be updated
   by the PO (done on 2026-12-09; the PROD paths still point to `prod\Fluxis-AI`).
   - **Rule.** Build TEST only from a clean working tree on the approved commit, so that
     DEV work in progress never reaches TEST.
4. TEST uses the same Google test accounts as DEV. TEST keeps its own redirect URI
   (`http://localhost:8084/api/gmail/oauth/callback`) and its own encryption key, which is
   different from the DEV key.
5. TEST uses its own Web OAuth client (`Fluxis AI Test`, created on 2026-12-09) inside the
   same Google Cloud project as DEV. Its only redirect URI is
   `http://localhost:8084/api/gmail/oauth/callback`. It has its own Client ID and Client
   Secret, and it shares the consent screen, scopes and test users with DEV.
   - **Known limitation.** Google groups the granted permissions by project: myaccount shows
     one "Fluxis AI" entry for both environments. Removing it there (case 8), and possibly a
     revocation from the app (case 4), can invalidate the tokens of the same Google account
     in the other environment.
   - **Mitigation.** Do not keep the same Google account connected in DEV and TEST at the
     same time. If a revocation or token result looks wrong, check first whether that
     account was used in the other environment.
   - **PROD.** It will need its own project, as [gmail-integration.md](gmail-integration.md)
     requires.

### Evidence

| Check | Result | Date | Notes |
|---|---|---|---|
| Google: TEST Web client `Fluxis AI Test` with only the 8084 URI; the 8084 URI removed from the DEV client | Done | 2026-12-09 | The DEV client keeps only the 8080 and 8083 URIs (confirmed by the PO) |
| Database backup before V15 | Done | 2026-12-09 | `pg_dump -Fc`, 61 KB, 32 tables with data, `flyway_schema_history` included. Stored outside the repository; contains TEST data, not to be shared |
| TEST checkout on `7b582c9` | Done | 2026-12-09 | `dev`, no local changes under `backend/` (only the two uncommitted Day 16 docs) |
| Gmail variables in `.env.test` (set, values not shown) | Done | 2026-12-09 | All five set. Key: 44 characters, not all zeros, different from DEV. Client ID different from DEV. Redirect URI on 8084. One key entry only. `POSTGRES_TEST_PASSWORD` unchanged |
| `env-test` image built | Done | 2026-12-09 | Built from `backend/` on `7b582c9`. The previous V14 image is kept as `fluxis-ai-backend:env-test-v14-backup` for rollback. `compose config --quiet` exit 0 |
| Health on `8084` | Done | 2026-12-09 | Only `env-test` recreated (`--no-deps`). Healthy after 30 s, actuator `UP`. Known warning: the TEST volume was created under the old Compose project name `fluxis-ai`; the volume and its data are the expected ones |
| Flyway V15–V17 applied, new tables empty | Done | 2026-12-09 | 14 → 17 in 0.14 s, no errors. `connected_accounts` = 0, `oauth_authorization_requests` = 0 |
| Automated tests from `$testRoot` (AD) | Done | 2026-12-09 | Backend `mvnw verify`: 135/135 unit and 49/49 integration tests, BUILD SUCCESS. The constraint-violation log lines come from tests that check those constraints on purpose. Frontend: Vitest 26/26, `tsc`, lint and build green |
| Manual smoke test on `5174`: cases 1, 4, 5 and 7 | Done | 2026-12-09 | OK at 13:42–13:52 CET; supplementary cases 6 and 10 also OK. No functional defects. Evidence: AT report |
| Case 11, per-user isolation | Done | 2026-12-09 | OK with remark: X connected to A; Y (Demo user) saw "No hay ninguna cuenta de Google conectada." and only "Conectar Google". The 204 was inferred from the panel state (direct HTTP capture not taken); X remained `CONNECTED` with the same `connectedAt`. No cross-user write was attempted |
| Only synthetic test data affected | Done | 2026-12-09 | After the manual run, `connected_accounts` held one `REVOKED` row (user `integration@fluxis.local`, row `ba0e9d4f`) with a real Google email and `sub`, and no tokens. With PO approval (option A, all rows) it was anonymised at 14:28:12 CET with a guarded `UPDATE` (exactly 1 row): `account_email = redacted-d16@example.test`, `provider_account_id = redacted-<id>`. `id`, status, scopes, `connected_at` and `revoked_at` were kept. Check: 0 real emails and 0 real `sub` values left; Gmail audit events hold no email. The pre-V15 backup holds no Gmail data. The panel of that user now shows the redacted email as «Revocada» |

### AP review (2026-12-09)

**Result: PASS with remarks.** Required manual cases 1, 4, 5, 7 and 11 are OK; supplementary cases 6 and 10 are OK; case 3 is closed as covered. Functional acceptance remains with AF; the PO closes.

Remarks:

1. **Personal account B.** The PO knowingly used a personal Gmail account as B, not a test-only account. `gmail.metadata` was granted, but Fluxis did not call the Gmail API; only OpenID user info (email and `sub`) was fetched. The access was revoked and the remaining local row was anonymised. A test-only B must be created before Day 17. The functional results are unaffected.
2. **Case 11 evidence.** The 204 for Y was not captured directly. The panel's no-connection text is only rendered on a successful empty response, so the result is accepted with that inference; X was unchanged.
3. **Cookies on `localhost`.** DEV and TEST share the browser cookie slot because cookies are not port-scoped; a login in one can drop the session in the other. Do not use both in the same browser profile. This is an environment limitation, not a backend session leak.
4. **Y logout.** X's logout was verified with a 401. Y's logout is reported by the PO; the server-side session expiry was not independently verified.

The anonymised row belongs to `integration@fluxis.local` (U1, the user called X in the AT report). Its `connected_at` 13:52:10 matches the B connection in case 6, so it is the B row; the masked email prefix alone could not distinguish A from B. U2 and U3 have no rows, consistent with only X having connected a Google account.


## 6. PROD deployment

### PO decisions (2026-12-09)

1. TEST → PROD is approved without waiting for the AF acceptance (rule 4). AF acceptance
   remains pending and the PO owns that risk.
2. Migrations V15, V16 and V17 are approved for PROD (rule 5), after a verified backup.
3. Gmail is **not configured** in PROD yet: no Google client and no encryption key. The panel
   is visible, but "Conectar Google" fails until PROD has its own Google Cloud project and key.
   Hiding the panel while Gmail is not configured is a Day 17 candidate.
   **Superseded the same day by decision 6.**
4. PROD is started with the PROD configuration files in `prod\Fluxis-AI` (branch `prod`,
   `d4ad821`, PR #18 from `dev`). Its content is identical to `e6f6b78`, the code validated
   in TEST. **Superseded the same day by decision 5.**
5. PROD runs from the main checkout `C:\Users\pudre\Documents\GitHub\Fluxis-AI`, like DEV
   and TEST. The profile now sets `$prodRoot = $root`; `prod\Fluxis-AI` is kept untouched as
   a fallback.
   - **Rule.** Build PROD only when the main checkout is on the approved commit with a clean
     `backend/`. Otherwise unvalidated `dev` work would reach PROD. Recreating without a
     build (`--no-build`) reuses the approved image.
   **Superseded on 2026-12-10 by decision 7.**
6. Gmail is **enabled** in PROD with its own Web OAuth client (`Fluxis AI PROD`, Testing
   mode), its own encryption key and the redirect URI
   `http://localhost:8085/api/gmail/oauth/callback`. Only accounts controlled by the owner
   are used; their email and `sub` stay in the PROD database. Keep a copy of the PROD key
   outside the repository: if it is lost, the stored tokens cannot be decrypted and the
   accounts must reconnect.
   - **Correction (2026-12-10).** The PROD client is **not** in its own project. The three
     clients (`Fluxis AI DEV`, `Fluxis AI Test`, `Fluxis AI PROD`) share one Google Cloud
     project: same project number in the three Client IDs, confirmed by the PO in the
     console. Separate per environment: client, secret, redirect URI and encryption key, so
     codes and tokens never cross environments. Shared: test users, consent screen, scopes,
     publishing status and the single "Fluxis AI" grant in each Google account.
   - **Rule.** The same Google account may be connected in several environments at the same
     time (verified on 2026-12-09). Never remove "Fluxis AI" from the Google account
     permissions page for an account in use in another environment, above all PROD: it
     removes the grant for the whole project. Whether "Desconectar" in one environment
     revokes the grant of the others is not verified yet; it can be checked once Fluxis
     reads Gmail.
   - **Pending decision (AP/PO).** Accept the shared project as a temporary limitation while
     PROD is local, or create an own PROD project before real users. AD recommends the own
     project. **Deferred by the PO until it is needed (2026-12-13); it does not block the
     Day 16 closure.**
7. PROD runs only from `C:\Users\pudre\Documents\GitHub\prod\Fluxis-AI` (branch `prod`):
   backend, `.env.prod` and frontend (`npm run dev:prod` from its `frontend/`). The main
   checkout is for DEV and TEST only. The profile sets `$prodRoot` back to that folder.
   **Confirmed by the PO on 2026-12-13.** The "PROD frontend source" section of
   `environments.md` will be aligned with this decision on the `feat/day17-phase1` branch,
   in a separate task.
   - **Rule.** Before a PROD build: `prod` branch, clean tree, `git pull`. Run `npm ci` in
     `frontend/` whenever `package-lock.json` changed.
   - `Fluxis-AI\.env.prod` in the main checkout is no longer used and still holds the PROD
     key and secret; the PO should delete it or blank those values.
8. The account B-TEST used in TEST is a test-only account approved by the PO; its data may
   stay in the TEST database.

### Evidence

| Check | Result | Notes |
|---|---|---|
| Before | Done | PROD at V14, 1 user, `env-prod` healthy on `127.0.0.1:8085` |
| `.env.prod` | Done | `APP_TOKEN_ENCRYPTION_KEY_VERSION=1` added (a blank value would break startup). The Google variables and the key are intentionally absent |
| Backup before V15 | Done | `pg_dump -Fc`, 47 KB, `flyway_schema_history` included. Stored outside the repository; contains PROD data |
| Image | Done | Built from `prod\Fluxis-AI\backend` on `d4ad821`. The previous image is kept as `fluxis-ai-backend:env-prod-pre-d16` |
| First start | **Failed** | `password authentication failed for user "fluxis_prod"` before Flyway ran (database unchanged at V14). Cause: `POSTGRES_PROD_PASSWORD` in `prod\Fluxis-AI\.env.prod` held the TEST value. The old container had been started 12 days earlier with the correct value, so the error only showed on recreate. Verified without printing values; the PO corrected the file. No database password was changed |
| Second start | Done | Only `env-prod` recreated. Flyway 14 → 17 in 0.21 s, no errors; healthy after 35 s; actuator `UP` |
| After | Done | V14–V17 successful; `connected_accounts` = 0, `oauth_authorization_requests` = 0; still 1 user; `/api/gmail/connection/status` without a session returns 401 |
| Main checkout `.env.prod` | Done | It held the DEV Client ID, Client Secret and key, and a redirect URI on 8080. The PO replaced them: all variables set, key of 32 bytes different from DEV and TEST, Client ID different from DEV and TEST, redirect URI on 8085, no duplicates. `compose config` exit 0 |
| Switch to the main checkout | Done | Only `env-prod` recreated with `--no-build` (same image). Flyway "up to date" at 17; healthy after 30 s; actuator `UP`; still 1 user and 0 connected accounts. The five Gmail variables are present in the container |
| First Gmail connection | Done | 2026-12-09 19:26 CET, account `gon***@gmail.com` (`sub` `1107…`), after a first attempt at 19:23 that failed without a logged reason (the rejection log did not exist yet) |
| API documentation off and rejection logs (2026-12-10) | Done | Rebuilt from `a14424c` (`origin/prod`, PR #21; same content as TEST). Previous image kept as `env-prod-pre-logs`. Profile `prod`; the jar's `application-prod.yml` has the `springdoc` block; `/v3/api-docs`, `/swagger-ui/index.html` and `/swagger-ui.html` return 404; health 200; no SpringDoc warning at startup. A callback without a session logs one `status=401 reason=unauthenticated` line with booleans only. Gmail row unchanged by the rebuild |
| Switch to `prod\Fluxis-AI` (2026-12-10 19:14 CET) | Done | Its `.env.prod` held the DEV client, secret and key and a redirect URI on 8080; the PO copied the PROD values. All 11 variables checked equal to the running container without printing them. Only `env-prod` recreated with `--no-build` (image `4ad906ea89fb` = `a14424c`); Compose working directory and env file are now the PROD folder. Gmail row unchanged; DEV and TEST documentation still 200; frontend 5175 served from `prod\Fluxis-AI\frontend` after a clean `npm ci` |
| Gmail smoke test on `5175` (2026-12-10) | Done | See "PROD smoke test" below |

### PROD smoke test (2026-12-10, CET)

Read-only evidence from `postgres-prod` (Q1/Q2, emails masked) and from the `env-prod` log.

| Time | Event | Evidence |
|---|---|---|
| 19:20:10 | Disconnect of `gon***@gmail.com` | Q2: `GMAIL_DISCONNECT / DISCONNECT / TOKEN_ALREADY_REVOKED`. Google had already revoked the grant before the click (see observation 1) |
| 19:20:47 | Reconnect attempt | Log: `reason=missing_scopes`. The Gmail permission was not granted on the Google screen |
| 19:24 and 19:53 | Two flows started and never completed | Authorization requests not consumed; no callback reached the backend |
| 19:59:35 | Reconnect attempt | Log: `reason=missing_scopes` |
| 20:00:00 | Successful connection | Request consumed; no rejection line |
| 20:01:47 | Callback without session and without parameters | Log: `status=401 reason=unauthenticated hasSessionCookie=false hasCode=false hasState=false hasError=false` |
| **20:03:36** | Disconnect | Q2: `GMAIL_DISCONNECT / DISCONNECT / REMOTE_REVOCATION_CONFIRMED`. Google confirmed the revocation |
| 20:04:32 | Second disconnect on the already revoked account | Q2: `GMAIL_DISCONNECT / DISCONNECT / CREDENTIALS_ABSENT` |
| 20:04:51 | Successful connection with another account | Request consumed; no rejection line. Q1: same row `d9efd430…`, `CONNECTED`, `pud***@hotmail.com` (`sub` `1055…`), access and refresh tokens present, expiry set, `revoked_at` empty, scopes `gmail.metadata`, `email`, `openid` |

Result: connect, disconnect (with confirmed remote revocation) and the change of account after
`REVOKED` work in PROD. Every rejected callback left exactly one line, with no code, state,
token or email.

### New observations (2026-12-10)

1. **Grant lost before 19:20.** The PROD connection of `gon***@gmail.com` (connected on
   2026-12-09 19:26) was already revoked at Google when it was disconnected. The cause is not
   known: most likely an action with the same Google account in another environment or on the
   Google account permissions page, since the project is shared (decision 6).
2. **Intermittent `missing_scopes`.** Six rejections: two in PROD (2026-12-10 19:20 and
   19:59 CET) and four in DEV (2026-12-11 13:11, 13:14 and 16:40 CET; 2026-12-12 11:45 CET).
   The pattern is intermittent: on 2026-12-13 the second test account, revoked before,
   connected on the first attempt twice in a row (19:22:45 and 19:27:23 CET), so "the first
   consent fails and the next one works" does not hold. The Google screen shows no
   difference between a rejected and an accepted attempt. Cause not known. Still proven:
   when it fails, it is Google that does not grant `gmail.metadata`; Fluxis always requests
   it.
   - DEV evidence (2026-12-11): the saved authorization request asked for `openid`, `email`
     and `gmail.metadata` in all cases, but the `scope` that Google returned on the callback
     had no `gmail.metadata` on the three rejected attempts (`email userinfo.email openid`)
     and had it on the three accepted ones. So the rejection comes from the check on the
     permissions **granted by Google**, not from the saved request: Google did not grant
     the Gmail permission on that first attempt. Read from the DEV DEBUG log, keeping only
     the `scope` parameter (`code` and `state` not copied).
   - PROD has no DEBUG log, so there both checks still log the same `missing_scopes`.
     Proposed to AP: split the reason into `missing_requested_scopes` and
     `missing_granted_scopes`, and log the granted scope names in the second one.
   - **Diagnostic log (Day 17).** Implemented on Day 17 at AF's request: the reason is now
     split and the WARN line carries the requested, granted and missing scope names. The
     2026-12-12 11:45:41 CET case in DEV is the first one logged with scope names:
     `reason=missing_granted_scopes`, Google granted `openid,userinfo.email`, missing
     `gmail.metadata`. The Google account used in that case is not determined: the
     rejection happens before Fluxis reads the identity. Evidence:
     [Day 17, section 2.3](day-17-gmail-sync.md#23-diagnostic-log-for-missing-scopes-requested-by-af-2026-12-11).
   - Day 17 candidate: a specific UI message for this case, after AF reviews the text.
3. **Disconnect on an already revoked account.** At 20:04:32 a second disconnect was recorded
   on the `REVOKED` account (`CREDENTIALS_ABSENT`). The same happened in DEV on 2026-12-11
   at 13:13:46, and there the cause is confirmed (AT and PO): the PO clicked «Desconectar»
   in a second tab that still showed the account as connected, after AT had disconnected
   from another tab at 13:12:50. The frontend sets `refetchOnWindowFocus: false`
   (`frontend/src/app/App.tsx`), so a tab keeps its old state until it reloads. The PROD
   case most likely has the same cause (not confirmed). The backend handles it correctly
   (`CREDENTIALS_ABSENT`, no error, no change). Day 17 phase 3 (7.4): the disconnect
   confirmation should reload the status when it opens.
4. **Account without Gmail in PROD.** The account now connected is a Google account with a
   non-Gmail address. The connection works, but it probably has no Gmail mailbox, so reading
   Gmail will fail once that is implemented. The PO decides whether it stays connected.
5. **DEV logs OAuth codes.** `org.springframework.security: DEBUG` in `application-dev.yml`
   writes the full callback URL, with `code` and `state`, to the DEV log. TEST and PROD are
   not affected. Proposed to AP: lower that logger in DEV.
   - **Fixed on Day 17 and verified by AT on 2026-12-13.** The DEBUG level was removed from
     `application-dev.yml`, and `DevProfileCallbackLoggingIT` fails if a callback `code` or
     `state` reaches the DEV log again. `env-dev` recreated with image `5eca4f563768`,
     started at 19:25:01 CET; one callback at 19:27:23 CET; 0 lines with `code=`, `state=`
     or `FilterChainProxy`. The old log was discarded when the container was recreated. See
     [Day 17, section 2.4](day-17-gmail-sync.md#24-dev-callback-logging-requested-by-af-2026-12-12).
6. **Hibernate logs failing rows.** On a constraint violation Hibernate writes the whole row
   at WARN; in PROD that could include an email. Proposed to AP: raise
   `org.hibernate.orm.jdbc.error` above WARN.
7. **Browser blocked during the check.** During the check the shared Chrome stopped loading any
   page (also external sites), which blocked AT's check. PROD answered normally from the
   server side the whole time (health 200, frontend 200, login 401 for wrong credentials).

### Follow-up

- Docker warns that the PROD and TEST volumes were created under the old Compose project
  name `fluxis-ai`. The volumes are the right ones; never remove or recreate them to clear
  the warning.
- Open items at closure (AF, 2026-12-13):
  - `missing_scopes` (observation 2): **open**, cause not known.
    Follow-up on Day 17: the diagnostic log (Day 17, section 2.3) showed that, when it
    fails, Google does not grant `gmail.metadata`; in the Day 17 phase 3 F8 preparation
    (2026-12-16) the cause was the Gmail checkbox left unticked on Google's consent screen.
    The PO decided option B (Day 17, P22): the rejection is unchanged, and the callback
    redirects to `/correo?gmail=missing_scopes`, where the panel shows «Google no concedió
    el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a Gmail.».
    Implemented in DEV on `feat/day17-phase3`, uncommitted; manual cases M1 and M2 OK in
    DEV on 2026-12-16 (Day 17, section 10.10). Whether every earlier case had the same cause is not known.
  - Own Google project for PROD (decision 6): **open**, deferred by the PO.
  - PROD folder (decision 7): **resolved** on 2026-12-13.
- Still pending a PO decision: keeping the current PROD account (observation 4). Day 17
  candidates: observations 3 and 6 (observation 5 fixed on Day 17).
- `docs/security.md` ("API documentation only in DEV/TEST") and
  `docs/environment-validation.md` (404 check of the documentation in the PROD gate):
  updated on 2026-12-13.
