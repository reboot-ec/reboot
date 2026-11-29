# REBOOT end-to-end tests

Run from the repository root with Python 3.9+ and both services running.

```powershell
python tests/e2e/run.py
```

The runner uses Python's standard library and returns a nonzero exit code on failure. It checks health and readiness, registration and login, JWT-backed profile access, 401 and 403 responses, and organization creation, retrieval, partial updates, and 422 validation. It verifies that rejected updates leave the organization unchanged.

## Start the local Compose stack

Start Docker Desktop or another Docker Engine with Compose V2. If you have no local `.env`, copy `.env.example` to `.env`. Fill in the database settings and set `JWT_SECRET` to a private local value of at least 32 bytes. Both services use that same value.

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml -f tests/e2e/compose.yml up -d --build
python tests/e2e/run.py
```

The overlay builds both services and publishes their HTTP ports on loopback. It disables Identity's SMTP and LDAP health indicators because this stack omits those dependencies. The initial health checks wait for startup. The readiness endpoints are checked with a token from the test login, as both services require authentication on those routes.

| Runner variable | Default | Purpose |
| --- | --- | --- |
| `IDENTITY_BASE_URL` | `http://127.0.0.1:8081` | Identity base URL, before `/api/v1` |
| `ORGANIZATION_BASE_URL` | `http://127.0.0.1:8082` | Organization base URL, before `/api/v1` |
| `E2E_READY_TIMEOUT_SECONDS` | `120` | Health polling window per service, in seconds |

To use an existing test deployment, set the base URL variables and run the same Python command. The suite creates synthetic users and an organization with UUID-based identifiers. Those records persist, so run against a local or dedicated test environment.

Stop the local stack when needed. This preserves the PostgreSQL volumes.

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml -f tests/e2e/compose.yml down
```
