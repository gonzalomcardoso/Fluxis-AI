# Local Environments

Each local environment has its own Compose file, variable file, project, network, database credential, and persistent database volume.

Validation is strictly sequential: **DEV -> TEST -> PROD**. Do not advance to the next environment until the user has run and approved the checks for the current environment. See [Environment Validation Workflow](environment-validation.md), the [Golden Rules](master-prompt.md), [Installation from Scratch](installation-from-scratch.md) and [Production Incidents and Recovery](production-incidents-and-recovery.md).

| Environment | Compose file | Local env file | Backend URLs | PostgreSQL volume |
|---|---|---|---|---|
| DEV | `compose.dev.yaml` | `.env.dev` | `8083` | `fluxis-ai_postgres_dev_data` |
| TEST | `compose.test.yaml` | `.env.test` | `8084` | `fluxis-ai_postgres_test_data` |
| PROD | `compose.prod.yaml` | `.env.prod` | `8085` | `fluxis-ai_postgres_prod_data` |

The Compose files are self-contained and use separate Docker networks. They retain the existing named database volumes so recreating a container does not remove its data. Do not use `docker compose down -v` or `docker volume rm` when switching configurations.

## One-Time Local Setup

Run these commands from the configuration checkout root, or replace `.` with the absolute path to that root:

```powershell
Copy-Item .env.dev.example .env.dev
Copy-Item .env.test.example .env.test
Copy-Item .env.prod.example .env.prod
```

Edit each new env file locally and replace the placeholder values. Never commit the `.env.dev`, `.env.test`, or `.env.prod` files. They are ignored by Git; the `.env.*.example` templates are safe to commit.

For databases that already contain data, each `POSTGRES_*_PASSWORD` value must match the password currently stored for that database role. Changing an env file does not rotate a PostgreSQL role password. If rotating a role, use an interactive `psql` `\password <role>` command before recreating its backend. Use separate values for DEV, TEST, and PROD when rotating credentials.

The PowerShell profile can point to the configuration root so Compose works from any current directory:

```powershell
$composeRoot = $prodRoot
$devEnvFile = Join-Path $composeRoot ".env.dev"
$testEnvFile = Join-Path $composeRoot ".env.test"
$prodEnvFile = Join-Path $composeRoot ".env.prod"
$devComposeFile = Join-Path $composeRoot "compose.dev.yaml"
$testComposeFile = Join-Path $composeRoot "compose.test.yaml"
$prodComposeFile = Join-Path $composeRoot "compose.prod.yaml"
```

Build the dev and test backend images from the checkouts containing the code you want to run. The profile's `$devRoot` and `$testRoot` variables point to those checkouts:

```powershell
Push-Location (Join-Path $devRoot "backend")
docker build --file Dockerfile --tag fluxis-ai-backend:env-dev .
Pop-Location

Push-Location (Join-Path $testRoot "backend")
docker build --file Dockerfile --tag fluxis-ai-backend:env-test .
Pop-Location
```

The PROD Compose file builds its backend from the centralized configuration checkout.

## Validate and Start an Environment

`config --quiet` validates interpolation and the Compose model without starting or changing containers:

```powershell
docker compose --env-file $devEnvFile --file $devComposeFile config --quiet
docker compose --env-file $testEnvFile --file $testComposeFile config --quiet
docker compose --env-file $prodEnvFile --file $prodComposeFile config --quiet
```

Start only the environment you want:

```powershell
docker compose --env-file $devEnvFile --file $devComposeFile up -d
docker compose --env-file $testEnvFile --file $testComposeFile up -d
docker compose --env-file $prodEnvFile --file $prodComposeFile up -d --build
```

The dev and test Compose files run the image tags built above and do not build those images themselves.

Check health:

```powershell
Invoke-RestMethod http://localhost:8083/actuator/health
Invoke-RestMethod http://localhost:8084/actuator/health
Invoke-RestMethod http://localhost:8085/actuator/health
```

Dev frontend: run `npm run dev` from `frontend/`; it proxies to port `8083`.
Test frontend: run `npm run dev:test` from `frontend/`; it proxies to port `8084`.
PROD frontend: run `npm run dev:prod` from `frontend/` of `C:\Users\pudre\Documents\GitHub\prod\Fluxis-AI`; it proxies to port `8085`. Only from an approved commit: see [PROD frontend source](#prod-frontend-source).

Automated backend integration tests use Testcontainers and an ephemeral PostgreSQL instance; they do not connect to these manual Compose databases. Run `.\mvnw.cmd verify` from `backend/`.

After starting an environment, wait for its backend health check to pass before testing the frontend.

If a backend fails with `password authentication failed`, stop there. Verify, without printing secrets, whether the env file matches the credential already stored in the PostgreSQL volume. Do not delete the database volume and do not change passwords or credentials without explicit owner approval. Follow [Production Incidents and Recovery](production-incidents-and-recovery.md).

## Environment Data and Security

DEV runs the `dev` profile and its synthetic development accounts. TEST runs the `test,test-data` profiles against an isolated test database, with the manual-test seeder controlled by `TEST_SEED_PASSWORD`. PROD disables public registration and synthetic seeders. The PROD database is separate and should contain only data created through the application. PostgreSQL ports for DEV and TEST bind to loopback; PROD PostgreSQL has no published host port.

The local PROD simulation uses HTTP and defaults `SESSION_COOKIE_SECURE=false`. Real deployments must use HTTPS and set `SESSION_COOKIE_SECURE=true`. The application has no role model; its single bootstrapped account is not an enforced role-based admin.

To bootstrap the initial PROD account, reset its password, or verify a password against the existing hash, use the interactive commands below from the configuration checkout root. They use `.env.prod` and do not expose the password in command history. Use `--project-name fluxis-env-prod` so the one-off command joins the PROD Compose network and can resolve `postgres_prod`. `--build` includes the current backend source, including the one-off command:

```powershell
docker compose --project-name fluxis-env-prod --env-file $prodEnvFile --file $prodComposeFile run --build --rm -it --no-deps --entrypoint java backend_prod -jar /app/app.jar --spring.profiles.active=prod,prod-bootstrap --spring.main.web-application-type=none
docker compose --project-name fluxis-env-prod --env-file $prodEnvFile --file $prodComposeFile run --build --rm -it --no-deps --entrypoint java backend_prod -jar /app/app.jar --spring.profiles.active=prod,prod-password-reset --spring.main.web-application-type=none
docker compose --project-name fluxis-env-prod --env-file $prodEnvFile --file $prodComposeFile run --build --rm -it --no-deps --entrypoint java backend_prod -jar /app/app.jar --spring.profiles.active=prod,prod-password-check --spring.main.web-application-type=none
```

Bootstrap is only for an empty users table. Reset and check require exactly one account; password check is read-only. Do not run bootstrap again after the account exists.

## PROD operating constraints

### PROD frontend source

Approved by AF on 2026-12-11. Folder aligned with Day 16 decision 7 (confirmed by the PO on
2026-12-13).

**Rule.** PROD serves only a frontend that matches a commit approved for PROD. This
applies to every frontend change, not only to Gmail.

Why: `npm run dev:prod` serves the files of the folder it runs in, as they are on disk.
Uncommitted or unapproved changes in that folder reach PROD at once, and a frontend that
does not match the PROD backend can break the API contract (for example, a Zod schema that
rejects the backend's response).

**Folder.** PROD runs only from `C:\Users\pudre\Documents\GitHub\prod\Fluxis-AI`, on
branch `prod`: backend, `.env.prod` and frontend (Day 16, decision 7). The main checkout
(`Fluxis-AI`) is for DEV and TEST only and never serves PROD, so DEV and TEST work there
cannot reach PROD.

Before starting the PROD frontend, in `prod\Fluxis-AI`:

```powershell
git switch prod
git pull
git status --short          # must print nothing
git rev-parse --short HEAD  # must be the approved PROD commit
```

Run `npm ci` in `frontend/` when `package-lock.json` changed since the last start. Then
start it from `frontend/` with `npm run dev:prod` (port `5175`, proxies to `8085`).

While the PROD frontend runs, `prod\Fluxis-AI` must not change branch or files: the dev
server reloads them live.

Record the commit served in the PROD evidence. This rule does not authorize any deployment
or change in PROD: those still need the PO's explicit approval.

### Canonical project and volume names

- Compose project: `fluxis-env-prod`.
- PostgreSQL service: `postgres_prod`.
- Backend service: `backend_prod`.
- Backend container: `env-prod`.
- PostgreSQL volume: `fluxis-ai_postgres_prod_data`.

Older operational notes or commands may mention the previous project name
`fluxis-ai`. Always pass `--project-name fluxis-env-prod` so Docker Compose
addresses the intended project, containers and network. Do not assume that a
different project name points to the same environment.

The volume has an explicit name and must survive container recreation. Never
run `docker compose down -v` or `docker volume rm` to solve an authentication,
backend, image or migration problem.

### Canonical PROD command prefix

From the repository root:

```powershell
$composeRoot = 'C:\Users\pudre\Documents\GitHub\Fluxis-AI'
Set-Location $composeRoot
$prodEnvFile = Join-Path $composeRoot '.env.prod'
$prodComposeFile = Join-Path $composeRoot 'compose.prod.yaml'
```

Read-only status:

```powershell
docker compose --project-name fluxis-env-prod --env-file $prodEnvFile --file $prodComposeFile ps
Invoke-RestMethod http://localhost:8085/actuator/health
```

Rebuild and recreate only the backend after explicit owner approval:

```powershell
docker compose --project-name fluxis-env-prod --env-file $prodEnvFile --file $prodComposeFile build --no-cache backend_prod
docker compose --project-name fluxis-env-prod --env-file $prodEnvFile --file $prodComposeFile up -d --no-deps --force-recreate backend_prod
```

`--no-deps` prevents PostgreSQL from being recreated. This is a service
restart/recreation and requires explicit approval in PROD.

### Port and URL coherence

- `compose.prod.yaml` defaults the backend host port to `8085`.
- The frontend development proxy defaults to `http://localhost:8085` in
  `frontend/vite.config.ts`.
- If `PROD_SERVER_PORT` or `APP_PROD_FRONTEND_URL` is changed, review the
  frontend proxy/API URL and CORS origin as a protected configuration change.
- Do not change ports, URLs or session-cookie settings without owner approval.

### PostgreSQL credentials and persisted data

Changing `.env.prod` does not rotate the password of an existing PostgreSQL
role. The role credential and data persist inside the named volume. If
authentication fails with SQLSTATE `28P01`, use the non-destructive diagnostic
and recovery procedure in
[production-incidents-and-recovery.md](production-incidents-and-recovery.md).

### Migration validation versus migration execution

- Validating Flyway history/checksums is read-only.
- Applying pending migrations changes the schema and requires explicit owner
  approval.
- Restarting a service that would automatically apply a pending migration also
  requires explicit approval.
- A log message such as `Schema "public" is up to date. No migration necessary.`
  means no new migration was applied; it does not prove that a migration was
  executed during that start.

### Installation from scratch

The complete DEV, TEST and PROD installation sequence, prerequisites,
comparison matrix, command classification and final validation checklist are in
[installation-from-scratch.md](installation-from-scratch.md).
