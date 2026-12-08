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
| 3 | Gmail permission denied | NOT RUN | | | The Google permissions screen has no checkbox to untick (a single permission). Decision pending from AP: treat it as covered by case 2 and the automated `MISSING_SCOPES` test, or rewrite the case |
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
| Remaining DEV checklist cases | PO / AF | In progress | 2026-12-07 | AT: 6 OK (2, 5, 6, 7, 8, 9), 3 PARTIAL (1, 4, 10), 2 NOT RUN (3, 11). The decision on case 3 is missing; case 11 is deferred to TEST (PO decision, 2026-12-08) |
| Retest of observation c and follow-up of cases 9 and 10 | AT | Delivered | 2026-12-08 | See "AT retest and follow-up" in section 2 |
| Functional acceptance | AF | Pending | | Accepted / Accepted with remarks / Rejected |
| Commit, PR and merge of `feat/d16` | PO | Pending | | Only the PO runs Git |
| Validation in TEST | PO | Not started | | Only after DEV is approved (rule 4) |
