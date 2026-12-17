# Gmail Integration — Days 15 and 16

Status: **Day 15 complete. Day 16 (OAuth flow, status and disconnect) closed on
2026-12-14.** Validation record: [day-16-gmail-oauth.md](day-16-gmail-oauth.md). **Day 17
(metadata sync, retention, purge; disconnect confirmation and the «Correo» page) in
progress:** see [day-17-gmail-sync.md](day-17-gmail-sync.md), which is the current
reference for sync, retention and disconnect behavior until this document is updated at the
Day 17 closure.

This document sets the decisions on permissions, costs, retention and risks before a
real Gmail account is connected. The Google Cloud project, the consent screen and the
OAuth client are external operations that the account owner must create and approve.
Real credentials must never be pasted into the repository, the documentation, issues or
the chat.

User-interface messages are quoted exactly as the (Spanish) UI shows them.

## Security decisions

- OAuth 2.0 Authorization Code with PKCE in the backend. The flow is implemented since
  Day 16 with a single-use `state`, `code_verifier`, an authenticated session and
  validation of the `redirect_uri`.
- Tokens never reach the browser and are never stored in `localStorage`.
- The stable Google identity is the `sub` claim of the ID token, stored as
  `provider_account_id`. The email is stored only as information and is never used to
  identify the account.
- Tokens are encrypted before they are persisted, with AES-256-GCM, a random 96-bit IV,
  a 128-bit authentication tag and associated data that binds the ciphertext to the user
  and to the Google `sub`. The key is supplied through `APP_TOKEN_ENCRYPTION_KEY` and is
  never stored in PostgreSQL or in the repository.
- The `connected_accounts` table stores only ciphertext, the key version, expiry metadata
  and the granted scopes. The status API must not return tokens.
- The backend fails closed if it tries to encrypt or decrypt without a valid key.

## Project creation and consent (owner action)

The Google console changes often; names may vary slightly.

1. Sign in to Google Cloud Console with the owner account and create a project, for
   example `fluxis-ai-dev`. Use separate projects for DEV, TEST and PROD.
2. In **APIs & Services > Library**, enable the **Gmail API**.
3. Configure **Google Auth Platform / OAuth consent screen**:
   - User type: **External**.
   - Publishing status: **Testing** during development.
   - Application name: `Fluxis AI`.
   - Support email and developer contact email.
   - Authorized domain and privacy policy/terms links when they exist.
   - Add as **test users** only synthetic accounts or accounts controlled by the owner.
4. In **Data access / Scopes**, add only the scopes of the current phase:
   - `openid`
   - `email`
   - `https://www.googleapis.com/auth/gmail.metadata`
5. In **Clients**, create an OAuth client of type **Web application**:
   - Development redirect URI with the backend started locally (`mvnw spring-boot:run`):
     `http://localhost:8080/api/gmail/oauth/callback`.
   - DEV redirect URI with Docker Compose (`compose.dev.yaml` publishes the backend on
     `127.0.0.1:8083`): `http://localhost:8083/api/gmail/oauth/callback`.
   - Add a separate, exact URI for TEST and PROD when those environments exist. Do not
     use wildcards.
6. Download or copy the credentials straight into the local secret manager. Do not
   create `client_secret*.json` inside the repository.
7. Generate a 32-byte encryption key and set it as an environment variable:

   ```bash
   openssl rand -base64 32
   ```

   In PowerShell it can be generated without persisting it to a file or showing it on
   screen: it goes straight to the clipboard. This version works in Windows PowerShell 5.1,
   which does not have `RandomNumberGenerator.Fill`:

   ```powershell
   $key = New-Object byte[] 32
   $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
   $rng.GetBytes($key)
   $rng.Dispose()
   [Convert]::ToBase64String($key) | Set-Clipboard
   Remove-Variable key, rng
   ```

   After pasting it into the env file, clear the clipboard with `Set-Clipboard -Value ' '`.
   Never use the all-zero value `AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=`, which is
   what a failed generation leaves behind.

   Use different keys in DEV, TEST and PROD. Do not reuse the encryption key as a
   password, client secret or key for another service.

Variables expected by the backend (real values are not versioned):

| Variable | Use |
|---|---|
| `GOOGLE_CLIENT_ID` | Public identifier of the OAuth client |
| `GOOGLE_CLIENT_SECRET` | Client secret; backend only |
| `GOOGLE_REDIRECT_URI` | Exact URI registered at Google |
| `GOOGLE_OAUTH_SCOPES` | List of scopes of the active phase |
| `APP_TOKEN_ENCRYPTION_KEY` | Base64 32-byte key for AES-256-GCM |
| `APP_TOKEN_ENCRYPTION_KEY_VERSION` | Logical version for rotation; start at `1` |

`.env.example` contains only empty placeholders or local, non-secret values. The real
`.env*` files are ignored by Git and require the owner's explicit consent to be changed.

## Google OAuth setup in DEV (Testing mode)

This section completes the previous steps for the DEV environment. All actions in Google
Cloud and in `.env.dev` are run by the PO (golden rules); this document only describes
them.

### OAuth application in Testing mode

- In DEV the OAuth application stays in the **Testing** publishing status. It is not moved
  to **In production** for testing.
- In Testing mode **only the accounts registered as test users can authorize**. Any other
  account gets `Error 403: access_denied`.
- Google limits the number of test users (currently 100 per project) and refresh tokens
  issued in Testing may expire after 7 days. Having to authorize again during development
  is normal.
- Google shows the warning "Google hasn't verified this app". In DEV and with our own test
  accounts it is fine to continue through "Advanced → Go to Fluxis AI". Third parties must
  never be asked to accept that warning.

### Registering the test accounts

Every Google account used in the tests, for example accounts A and B of cases 6 and 7 of
the Day 16 checklist, must be registered in:

**Google Cloud Console → Google Auth Platform → Audience → Test users**

Procedure:

1. Sign in to Google Cloud Console with the project owner account.
2. Check in the top selector that the active project is the DEV one (for example
   `fluxis-ai-dev`) and not TEST or PROD.
3. Open **Google Auth Platform → Audience**.
4. In **Test users**, click **+ Add users**.
5. Type the test account address, for example `cuenta-prueba-a@example.com`, and repeat
   with `cuenta-prueba-b@example.com` if needed. These are fictitious examples: use the
   project's real test accounts, never personal email addresses.
6. Click **Save** and check that the accounts appear in the list. The change may take a
   few minutes to apply.

To remove an account, delete it from the same list. Authorizations already granted are
revoked separately, from the Google account or with "Desconectar" in Fluxis AI.

### Matching the registered account and the authorizing account

- The account chosen in Google's account picker during authorization must be **exactly**
  one of those registered in *Test users*.
- If the browser has several Google sessions open, it is easy to pick another account
  (for example, a personal one). Use a browser profile or a private window with only the
  test accounts.
- After connecting, the email shown in the Gmail panel (page «Correo», `/correo`) must match the
  registered account. Fluxis AI identifies the account by its `sub`, not by the email: if
  another account is chosen while one is connected, the result is `409` («La cuenta de
  Google no coincide con la identidad conectada»), as decided on Day 16.

### Diagnosing connection errors (`403: access_denied` and others)

Check in this order:

| # | Check | How to recognize it | Fix |
|---|---|---|---|
| 1 | **The account is not registered as a test user** (most common cause) | Google shows "Access blocked: Fluxis AI has not completed the Google verification process" with `Error 403: access_denied`, and the browser does not return to Fluxis AI | Add the account in **Audience → Test users** and retry after a few minutes |
| 2 | An account other than the registered one was chosen | Same message as in point 1; the email Google shows is not the registered one | Retry with the right account, from a profile or a private window |
| 3 | The accounts were registered in another project | The account appears in *Test users*, but in a project other than DEV | Check that the `GOOGLE_CLIENT_ID` in `.env.dev` belongs to the project where the accounts are registered (without copying the value into evidence) |
| 4 | The user clicked "Cancel" or denied consent | Google returns to Fluxis AI and the panel shows «No se pudo completar la autorización de Google.» | Expected behavior (case 2 of the checklist); not a configuration error |
| 5 | Google Workspace account with third-party apps restricted | The message mentions the organization's administrator | Use a test account that is not a Workspace account, or ask the administrator for permission |
| 6 | After connecting, the user clicks the browser «Atrás» | The browser goes back to Google's consent page. If Google sends the callback again, by itself or because the user clicks «Continuar», the panel shows «No se pudo completar la autorización de Google.» and the connection stays «Conectada» | Expected behavior (Day 17, decision 11 = A). The backend rejects the already used `state` (`reason=invalid_or_consumed_state`) and changes nothing. The message disappears on «Sincronizar ahora», on opening «Desconectar» or when the connection state changes |
| 7 | Google did not grant the Gmail permission (the Gmail checkbox was not ticked on Google's consent screen) | Google returns to `/correo` and the panel shows «Google no concedió el permiso de Gmail. Vuelve a conectar y marca la casilla de acceso a Gmail.» (Day 17, P22; before P22 it was the generic «No se pudo completar la autorización de Google.»); nothing is connected and the status does not change; the log has `reason=missing_granted_scopes` with `missingScopes=gmail.metadata` | Connect again and tick the Gmail checkbox on Google's consent screen (Day 16, observation 2) |

`Error 400: redirect_uri_mismatch` is a different error: it means the redirect URI does
not match the registered one (see the next subsection).

### DEV redirect URI

- The DEV redirect URI with Docker Compose is exactly:
  `http://localhost:8083/api/gmail/oauth/callback`
- It must be registered as is in the OAuth client (**Google Auth Platform → Clients**)
  and be the value of `GOOGLE_REDIRECT_URI` in `.env.dev`: same scheme, host, port and
  path, with no trailing slash and no wildcards.
- `http://localhost:8080/api/gmail/oauth/callback` only applies when the backend is started
  locally outside Docker; it does not replace the DEV one.

### Credentials and evidence

> **Never publish** the Client Secret, the encryption key (`APP_TOKEN_ENCRYPTION_KEY`),
> access or refresh tokens, database ciphertext or the contents of `.env.dev` in the
> documentation, Git, issues, chats or test evidence.

- In screenshots and URLs delivered as evidence, cover the `code` and `state` parameters
  of the callback URL and any credential value.
- In evidence, mask the test account addresses (for example `cu***-a@example.com`).
- If a credential is exposed by mistake, stop testing and tell the PO without repeating
  the value (golden rule 7). The PO decides whether to rotate the secret and revoke the
  tokens.

## Minimum scopes and incremental consent

| Phase | Scope | Purpose | When it is requested |
|---|---|---|---|
| Base | `openid` | OAuth identity | First connection |
| Base | `email` | Show the connected email | First connection |
| Base | `https://www.googleapis.com/auth/gmail.metadata` | List IDs, labels, headers and dates without bodies or attachments | First connection, Day 17 |
| Actions | `https://www.googleapis.com/auth/gmail.modify` | Add/remove labels and archive messages | Only after an explicit opt-in to actions, Day 19 |
| Drafts | `https://www.googleapis.com/auth/gmail.compose` | Create drafts for manual review | Only if needed on Day 26 |

Rules:

- `https://mail.google.com/`, `gmail.readonly` and `gmail.send` are not requested in the
  initial phase.
- Google does not offer a scope that only allows changing labels/archiving without
  widening read capabilities. `gmail.modify` is the documented minimum to modify
  messages, but it is a broad scope. That is why it is requested in an incremental
  authorization and only when the user enables the organization actions.
- Even if a scope allows more operations, the backend will apply an allowlist: only
  add/remove labels and remove `INBOX` to archive. It will never call send, permanent
  delete or account deletion operations.
- The scopes actually granted are stored in `granted_scopes`; if Google grants less than
  requested, the application must show the status and not assume permissions.
- Since Day 16 the authorization requests `access_type=offline` and `prompt=consent`: the
  refresh token is stored encrypted in the backend and only decrypted in memory. Its use
  to refresh access arrives on Day 17.

### Suggested consent text

> Fluxis AI needs metadata-only access to Gmail to identify messages, labels and dates.
> It does not read or modify the body of emails in this phase. Organization actions will
> be requested separately and will always require your approval.

## Persisted model

The migration `V15__create_connected_accounts.sql` creates `connected_accounts`:

- one Google connection per user (`UNIQUE (user_id, provider)`);
- `provider_account_id` with the Google `sub`;
- `access_token_encrypted` and `refresh_token_encrypted` as `TEXT` with ciphertext;
- `granted_scopes TEXT[]`, expiry, status and key version;
- `status = CONNECTED | REAUTH_REQUIRED | REVOKED` (`REAUTH_REQUIRED` was added in
  `V16__allow_reauth_required_status.sql` and requires empty tokens and a null
  `revoked_at`);
- on disconnect the ciphertext is cleared and `revoked_at` is recorded; the row is kept for
  traceability as long as the user is not deleted;
- `ON DELETE CASCADE` when the Fluxis AI account is deleted.

`V17__create_oauth_authorization_requests.sql` creates `oauth_authorization_requests`: it
stores only the SHA-256 hash of the `state`, the encrypted `code_verifier`, the requested
scopes, the expiry and `consumed_at` (single use).

The access token and the refresh token are decrypted only in memory inside the backend,
for the specific Gmail call. `OAuthTokens` must not be serialized from a controller.

## Retention and lifecycle

- Tokens are kept while the connection is active and they are needed to synchronize or
  run approved actions.
- On disconnect: revoke access at Google (Day 16), clear both ciphertexts, set
  `status = REVOKED` and `revoked_at`. If the remote revocation is not confirmed, **there
  are no automatic retries** (Day 16 decision, option b): it is recorded in the audit log,
  the local tokens are deleted anyway and the UI asks the user to revoke access manually
  at Google.
- When the Fluxis AI account is deleted, the FK with `ON DELETE CASCADE` deletes the
  connection.
- Tokens are not included in logs, HTTP responses, traces, metrics or error messages.
  Refresh tokens are not written in the frontend.
- Retention of messages and email metadata will be defined on Day 17. The initial policy
  must minimize metadata, allow deletion per user and not keep bodies that are not needed
  for an approved suggestion.
- PostgreSQL backups must be encrypted and protected with the same criticality as the
  database; the token encryption key must not be included in the same backup.

### Key rotation

`encryption_key_version` allows a future rotation: decrypt with the previous version,
encrypt again with the new one and update the row. A rotation must be an approved
procedure, tested with synthetic data and with a maintenance window. If key exposure is
suspected: stop the Gmail flow, revoke tokens at Google, rotate the key, force
reconnection and document the incident without reproducing secrets.

## Costs

- The Gmail API and OAuth have no documented direct charge per call. They are subject to
  Google quotas and limits; the backend must handle `429` with backoff and not assume
  unlimited capacity.
- A Google Cloud project without paid resources should not generate a bill. Do not enable
  billing or other Google services without an explicit decision.
- The **Testing** status of the consent screen is limited to test users and refresh tokens
  may expire after 7 days. It is acceptable for development, but it forces reconnection
  and is not suitable as a production configuration.
- Publishing for external users may require Google verification and a security review
  because of the use of sensitive scopes. Budget time, not only money.
- Infrastructure, PostgreSQL, backup and AI provider costs are separate. The AI budget
  (`AI_MONTHLY_BUDGET_EUR`) does not cover Gmail.
- Checking current quotas, prices and limits is a review task before PROD; the figures in
  this section must not be treated as a contractual guarantee.

## Risks and mitigations

| Risk | Impact | Mitigation |
|---|---|---|
| Database theft | Third-party use of Gmail | AES-256-GCM, key outside the database, rotation, least privilege, revocation |
| Encryption key in logs or the repository | Mass decryption | Secret manager, `.gitignore`, log review, never print values |
| Scope too broad | Unnecessary exposure of email | Initial `gmail.metadata`, incremental authorization, action allowlist |
| Token in the browser | Theft through XSS/extension | Tokens backend only; `HttpOnly` cookies; no localStorage |
| CSRF on the OAuth callback | Linking someone else's account | Single-use `state`, PKCE, authenticated session and strict validation (Day 16) |
| Identity mix-up | Access to the wrong account | Use `sub`, compare with the existing connection and reject silent replacements (`409`); another account is only accepted after an explicit disconnect (`REVOKED`) |
| Missing or expired refresh token | Synchronization stopped | Visible status, guided reconnection, do not delete the previous refresh token when refreshing |
| Gmail quota or outage | Partial failures | Backoff, limits, idempotency, retries and observable errors |
| Prompt injection in emails | Actions not authorized by AI | Email as untrusted data, human approval and allowlisted execution |
| Accidental deletion | Loss of user data | No deletion scopes; archive = remove `INBOX`; explicit confirmation |
| Backup with sensitive data | Exposure through a copy | Encrypted backups, restricted access and defined retention |
| Consent in Testing | Short-lived tokens and user limit | Expected reauthentication; verification plan before production |

## Day 15 verification

Automated:

```powershell
cd backend
.\mvnw.cmd test
.\mvnw.cmd verify
```

Covers:

- Flyway migration `V15` and the `connected_accounts` constraints;
- AES-GCM round trip and closed failure without a key;
- random IV and authentication of associated data;
- that the service persists ciphertext and not plaintext tokens;
- decryption only for internal operations;
- token deletion on disconnect;
- base scope list without `gmail.send`, `gmail.readonly` or full access.

Manual, in Google Cloud (run by the PO). The first four items are demonstrated by the
reconnect test in DEV approved on Day 16; the PO confirms the last two when closing
`feat/d16`:

- [x] DEV project created and Gmail API enabled.
- [x] Consent screen in Testing with the three base scopes.
- [x] OAuth Web client with the exact redirect URI.
- [x] Test account added.
- [ ] Variables configured outside Git and a key different from other environments.
- [ ] No secret appears in `git status`, logs or documentation.

The OAuth flow, the connection status and the disconnect with revocation are described in
the next section.

## Day 16: implementation status

This section replaces the Day 16 planning note that appears above.

### Implemented

- OAuth endpoints: `GET /api/gmail/oauth/start` (redirects to Google with a single-use
  `state` and PKCE) and `GET /api/gmail/oauth/callback` (redirects to the «Correo» page,
  `/correo?gmail=connected|conflict|error|missing_scopes`; it was `/dashboard` until Day 17
  phase 3). The redirect URI registered at Google is the backend callback and did not
  change. `missing_scopes` (Day 17, P22) is used only when Google did not grant a required
  scope (`reason=missing_granted_scopes`); every other rejection keeps `error`. **Deploy the
  backend and the frontend together:** a frontend older than P22 knows only `connected`,
  `conflict` and `error`, and shows no message for `missing_scopes`.
- Scope check: the connection is rejected if Google does not grant `openid`, `email` and
  `gmail.metadata`. The alias `https://www.googleapis.com/auth/userinfo.email` is
  normalized to `email`.
- Status: `GET /api/gmail/connection/status` returns `CONNECTED`, `REAUTH_REQUIRED` or
  `REVOKED` (or `204` if there is no connection). It never returns tokens.
- Disconnect: `DELETE /api/gmail/connection` revokes at Google, deletes the local tokens
  and returns one of these results:

  | Result | Meaning | Manual revocation warning in the UI |
  |---|---|---|
  | `REMOTE_REVOCATION_CONFIRMED` | Google confirmed the revocation | No |
  | `TOKEN_ALREADY_REVOKED` | Access was already revoked at Google | No |
  | `CREDENTIALS_ABSENT` | There were no active credentials to revoke | No |
  | `REMOTE_REVOCATION_UNCONFIRMED` | Google did not answer or returned an error | **Yes** |
  | `CREDENTIAL_READ_ERROR` | The tokens could not be decrypted to revoke them | **Yes** |

- Day 17 phase 3: «Desconectar» opens a confirmation dialog. It checks the status when it
  opens and again just before sending the `DELETE`, which is sent only if the status and
  the identity (`accountEmail`, `connectedAt`) did not change. A `REAUTH_REQUIRED`
  connection can also be disconnected: there are no credentials, so Google is not called
  (`CREDENTIALS_ABSENT`), the local data is deleted and the UI explains how to remove the
  grant by hand. Details: [day-17-gmail-sync.md, section 10](day-17-gmail-sync.md).
- Every disconnect creates an event in `audit_events` (`event_type = GMAIL_DISCONNECT`,
  `entity_type = GMAIL`, `details.result = <result>`). If the local cleanup fails,
  `action = DISCONNECT_FAILED` is recorded and the endpoint returns an error.

### Day 16 decisions (made by the PO, coordinated by AP)

1. **Changing the Google account.** A connection in `REVOKED` status can be linked to
   another Google account: the same row is reused, `provider_account_id` (`sub`) and the
   email are updated, and the tokens are encrypted with the associated data of the new
   `sub`. In `CONNECTED` and `REAUTH_REQUIRED` a different `sub` is still rejected with
   `409` (the UI shows «La cuenta de Google no coincide con la identidad conectada»). The
   previous refresh token is never reused for another identity.
2. **Revocation without automatic retries (option b).** If the remote revocation is not
   confirmed, the backend does not retry: it audits it, deletes the local tokens and the
   UI shows the result with the instruction to revoke access at
   <https://myaccount.google.com/permissions>. The browser stores no tokens or secrets
   (neither in `localStorage` nor in `sessionStorage`).
3. **`REAUTH_REQUIRED` prepared for Day 17.** `requireReauthorizationForCurrentUser()`
   exists and is tested, but it is not called yet. Day 17 will use it when Google rejects
   the refresh token (`invalid_grant`): the identity is kept, the credentials are cleared
   and the UI offers "Reautorizar Google".

No new migration is needed for these decisions: V15, V16 and V17 already cover the model.

### Automated verification

Run by AD with `.\mvnw.cmd verify` (unit tests + `*IT` with Testcontainers and
PostgreSQL), `npx vitest run`, `npx tsc --noEmit`, `npm run lint` and `npm run build`. The
final results are in [day-16-gmail-oauth.md](day-16-gmail-oauth.md); no run uses real
tokens or emails.

Environment note: on Windows, Vitest must be launched from a path with an uppercase drive
letter (`C:\...`). If the terminal is in `c:\...`, every test fails with "Vitest failed to
find the current suite" without any error in the code.

### Manual test checklist in DEV (run by the PO)

Every step in this list is run by the PO: they touch secrets, `.env.dev`, Docker and the
DEV database, which are protected by the golden rules. AD only prepares the list. **Do not
paste any token, ciphertext, client secret or encryption key into evidence, chats or
issues.**

#### A. Google Cloud setup

- [ ] Project `fluxis-ai-dev` created and **Gmail API** enabled.
- [ ] Consent screen: type **External**, status **Testing**, name `Fluxis AI`.
- [ ] Scopes added, and only these: `openid`, `email`,
      `https://www.googleapis.com/auth/gmail.metadata`.
- [ ] Two **test-only** Gmail accounts added as *test users* (A and B), with no personal
      or real email (see "Google OAuth setup in DEV (Testing mode)").
- [ ] OAuth client of type **Web application** with the exact DEV redirect URI in Docker:
      `http://localhost:8083/api/gmail/oauth/callback`.

#### B. DEV configuration (protected change: PO decision)

- [ ] In `.env.dev` (never in Git) these are defined, with a value: `GOOGLE_CLIENT_ID`,
      `GOOGLE_CLIENT_SECRET`, `GOOGLE_REDIRECT_URI` (the URI from point A),
      `APP_TOKEN_ENCRYPTION_KEY` (32 bytes in base64, exclusive to DEV) and
      `APP_TOKEN_ENCRYPTION_KEY_VERSION=1`. `compose.dev.yaml` passes these variables
      without a default value: if any is empty, the backend does not start or the OAuth
      flow fails.
- [ ] Check which migrations DEV already has before starting the new version (on start,
      the backend applies V15, V16 and V17 if they are missing; **this requires the PO's
      approval under rule 5**):

      ```sql
      SELECT version, description, success
      FROM flyway_schema_history
      ORDER BY installed_rank DESC
      LIMIT 5;
      ```

- [ ] Rebuild and start `env-dev` following `docs/environments.md`, and check
      `Invoke-RestMethod http://localhost:8083/actuator/health` → `UP`.
- [ ] Start the frontend with `npm run dev` in `frontend/` (port 5173, proxy to 8083) and
      sign in to Fluxis AI.

Support queries (in `psql` on `postgres-dev`; they show no tokens or ciphertext):

```sql
-- Q1: the user's Gmail connection
SELECT ca.id, ca.status, ca.provider_account_id, ca.account_email, ca.granted_scopes,
       ca.access_token_encrypted IS NOT NULL  AS has_access_token,
       ca.refresh_token_encrypted IS NOT NULL AS has_refresh_token,
       left(ca.access_token_encrypted, 3)     AS access_prefix,
       ca.token_expires_at, ca.connected_at, ca.revoked_at
FROM connected_accounts ca
JOIN users u ON u.id = ca.user_id
WHERE u.email = '<Fluxis user email>';

-- Q2: latest Gmail audit events
SELECT created_at, event_type, action, details->>'result' AS result
FROM audit_events
WHERE entity_type = 'GMAIL'
ORDER BY created_at DESC
LIMIT 10;

-- Q3: consumed OAuth requests (single-use state)
SELECT created_at, expires_at, consumed_at
FROM oauth_authorization_requests
ORDER BY created_at DESC
LIMIT 5;
```

The status response can be viewed in the same browser by opening
`http://localhost:5173/api/gmail/connection/status`.

#### C. Test cases

| # | Case | Steps | Expected result |
|---|---|---|---|
| 1 | Connect | Dashboard → "Conectar Google" → choose account A → accept | UI: «La cuenta de Google se ha conectado.», status «Conectada» and email A. Status: `CONNECTED`, scopes with `openid`, `email` and `gmail.metadata`, no token fields. Q1: `has_access_token = true`, `access_prefix = v1:`, `revoked_at` empty. Q3: `consumed_at` set. |
| 2 | Cancel the consent | "Conectar Google" → cancel at Google | UI: «No se pudo completar la autorización de Google.». Q1 unchanged. |
| 3 | Gmail permission denied | Not executable: the Google screen has a single permission and no checkbox to untick. Closed by AP (2026-12-09) as covered by case 2 and the automated missing-scope test. | No manual UI check; the backend rejects a callback without `gmail.metadata` (`callbackRejectsMissingGmailMetadataWithoutFetchingUserInfoOrConnecting`). |
| 4 | Disconnect | With account A connected → "Desconectar" | UI: «Gmail desconectado. Google ha confirmado la revocación del acceso.» and status «Revocada». Q1: `REVOKED`, `has_access_token = false`, `has_refresh_token = false`, `revoked_at` set. Q2: `GMAIL_DISCONNECT` / `DISCONNECT` / `REMOTE_REVOCATION_CONFIRMED`. Fluxis AI no longer appears at myaccount.google.com/permissions. |
| 5 | Reconnect the same account | "Reautorizar Google" → account A | Status «Conectada». Q1: same `id` as in case 1 and `revoked_at` empty. |
| 6 | Change account after disconnecting | Disconnect → "Reautorizar Google" → account **B** | Status «Conectada» with email B. Q1: same `id`, `provider_account_id` and email of B. |
| 7 | Silent change blocked | With B connected, open `http://localhost:5173/api/gmail/oauth/start` and choose account **A** | UI: «La cuenta de Google no coincide con la identidad conectada.». Q1 still has B and `CONNECTED`. |
| 8 | Access already revoked at Google | With B connected, remove Fluxis AI at myaccount.google.com/permissions → "Desconectar" in Fluxis | UI: «Gmail desconectado. El acceso ya estaba revocado en Google.» (or, if Google answers differently, the manual revocation warning; record which). Q2 with the corresponding result. |
| 9 | Reuse the callback | Load again in the browser a callback URL that was already used (history) | UI: «No se pudo completar la autorización de Google.». Q1 unchanged. |
| 10 | Nothing sensitive in the browser | DevTools → Application and Network during cases 1 and 4 | No tokens in `localStorage`, `sessionStorage` or in the `/api/gmail/...` responses. |
| 11 | Per-user isolation | Sign in with another Fluxis user | Panel: «No hay ninguna cuenta de Google conectada.» and the status returns `204`. |

The results `REMOTE_REVOCATION_UNCONFIRMED` and `CREDENTIAL_READ_ERROR` need a simulated
network or encryption failure; they are covered by the automated tests and are not forced
in DEV.

#### D. Evidence for AF

For each case: date, result (OK / FAILED), a UI screenshot and the Q1/Q2/Q3 output without
sensitive data. The template to record them is in
[day-16-gmail-oauth.md](day-16-gmail-oauth.md). If a case fails, it is repeated in DEV after
the fix (rule 4) and it does not move to TEST until the PO approves it.
