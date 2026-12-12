# REBOOT end-to-end tests

Run from the repository root with Python 3.9+ and Identity, Organization, and Device running.

```powershell
python tests/e2e/run.py
```

The runner uses Python's standard library and returns a nonzero exit code on failure. It checks health and readiness, registration and login, JWT-backed profile access, 401 and 403 responses, and organization creation, retrieval, partial updates, and 422 validation. The Device journey registers personal and organization-owned devices, exercises detail updates, condition changes, history, pagination, archival, serial-number privacy, and owner/member access controls. Rejected organization updates are also checked for persistence. The local run verifies the registered-device event in Kafka by default; set `DEVICE_KAFKA_VERIFY=false` only when intentionally running without the local broker.

## Start the local Compose stack

Start Docker Desktop or another Docker Engine with Compose V2. If you have no local `.env`, copy `.env.example` to `.env`. Fill in the database settings and set `JWT_SECRET` to a private local value of at least 32 bytes. Identity and Organization use that value.

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml -f tests/e2e/compose.yml up -d --build
$deviceCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.device.yml')
docker compose @deviceCompose up -d --wait device-db
```

The E2E overlay builds Identity and Organization and starts the local Kafka broker/topic from the base Compose file. It disables Identity's SMTP and LDAP health indicators because this stack omits those dependencies. Device uses the isolated PostgreSQL service from `compose.device.yml`.

Run Device on the host in a second PowerShell window. Its access client permits HTTP only to loopback addresses, so the upstream URLs must be `127.0.0.1`/`localhost`, not Compose service names. Supply the same local DB password and JWT secret used by Compose without putting them in the command history:

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:5434/device_db?sslmode=disable'
$env:SPRING_DATASOURCE_USERNAME = 'device_user'
$secure = Read-Host 'Device database application password' -AsSecureString
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
$secure = Read-Host 'Same JWT_SECRET used by Identity and Organization' -AsSecureString
$env:JWT_SECRET = [System.Net.NetworkCredential]::new('', $secure).Password
$env:DEVICE_IDENTITY_BASE_URL = 'http://127.0.0.1:8081'
$env:DEVICE_ORGANIZATION_BASE_URL = 'http://127.0.0.1:8082'
$env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
.\mvnw.cmd -pl backend\device-service spring-boot:run
```

In another PowerShell window, run the suite. Kafka verification uses the local `reboot-kafka` container and the topic created by the Compose stack:

```powershell
$env:DEVICE_KAFKA_VERIFY = 'true'
python tests/e2e/run.py
```

Readiness is checked with a token from the test login, as Identity and Organization require authentication on those routes.

| Runner variable | Default | Purpose |
| --- | --- | --- |
| `IDENTITY_BASE_URL` | `http://127.0.0.1:8081` | Identity base URL, before `/api/v1` |
| `ORGANIZATION_BASE_URL` | `http://127.0.0.1:8082` | Organization base URL, before `/api/v1` |
| `DEVICE_BASE_URL` | `http://127.0.0.1:8083` | Device base URL, before `/api/v1` |
| `E2E_READY_TIMEOUT_SECONDS` | `120` | Health polling window per service, in seconds |
| `DEVICE_KAFKA_VERIFY` | enabled | Set to `false` only to skip consuming the Device registration event from local Kafka |
| `DEVICE_KAFKA_CONTAINER` | `reboot-kafka` | Local Docker container name used by the optional Kafka check |

The default suite creates synthetic users and an organization with UUID-based identifiers. Those records persist, so use a local or dedicated test environment that enables local authentication.

For a QA deployment with Keycloak, set `IDENTITY_BASE_URL` and `ORGANIZATION_BASE_URL` to the API Gateway origin, set `OIDC_ISSUER` to the realm HTTPS URL, and run `python tests/e2e/run.py --behind-alb --oidc`. This required CI check validates discovery, the public directory, and rejection of missing or invalid tokens. For a manual test, also supply a fresh `QA_OIDC_ACCESS_TOKEN` for a verified QA test account to check the protected profile and organization list. The workflow runs without a stored access token. The local Compose suite still validates registration, login, organization creation and update.

The deployed web smoke test uses the HTTPS S3 object URL when Keycloak is enabled. Its CORS probes include the web origin, Android's `http://localhost`, and Electron's `http://localhost:3000`.

Stop the local stack when needed. This preserves the PostgreSQL volumes.

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml -f tests/e2e/compose.yml down
```
