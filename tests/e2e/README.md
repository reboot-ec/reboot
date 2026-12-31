# REBOOT end-to-end tests

Run from the repository root with Python 3.9+ and Identity, Organization, Device, and Publication running locally.

```powershell
python tests/e2e/run.py
```

The runner uses Python's standard library and returns a nonzero exit code on failure. It checks health and readiness, registration and login, JWT-backed profile access, 401 and 403 responses, and organization creation, retrieval, partial updates, and 422 validation. The Device journey registers personal and organization-owned devices, exercises detail updates, condition changes, history, pagination, archival, serial-number privacy, and owner/member access controls. The Publication journey creates a synthetic organization, registers an organization-owned device, checks that a second user cannot read its private draft, publishes it, confirms public visibility and its Kafka event, archives the device, then waits up to `PUBLICATION_EVENT_TIMEOUT_SECONDS` for Publication to mark it `CANCELLED` and verifies the cancellation event and removal from public results. Rejected organization updates are also checked for persistence. The local run verifies Device and Publication events in Kafka by default; set `DEVICE_KAFKA_VERIFY=false` or `PUBLICATION_KAFKA_VERIFY=false` only when intentionally running without the local broker.

## Start the local Compose stack

Start Docker Desktop or another Docker Engine with Compose V2. If you have no local `.env`, copy `.env.example` to `.env`. Fill in the database settings and set `JWT_SECRET` to a private local value of at least 32 bytes. Identity and Organization use that value.

```powershell
$localCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'tests/e2e/compose.yml', '-f', 'infrastructure/docker/compose.device.yml', '-f', 'infrastructure/docker/compose.publication.yml')
docker compose @localCompose up -d --build identity-service organization-service kafka
$deviceCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.device.yml')
docker compose @deviceCompose up -d --wait device-db
docker compose @localCompose up -d --wait publication-db
docker compose @localCompose up -d kafka-topics
```

The E2E overlays build Identity and Organization and start the local Kafka broker/topics from Compose. They disable Identity's SMTP health indicator because this stack omits SMTP. Device and Publication use their isolated PostgreSQL databases. Set the `PUBLICATION_DB_*` variables in `.env` before starting `publication-db`; its initialization role is created only for an empty volume.

Run Device and Publication on the host in separate PowerShell windows. Their access clients permit HTTP only to loopback addresses, so the upstream URLs must be `127.0.0.1`/`localhost`, not Compose service names. Supply the local database passwords and the same JWT secret used by Compose without putting them in the command history:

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
.\mvnw.cmd -pl backend\device-service -am -DskipTests package
java -jar backend\device-service\target\device-service-1.0.0-SNAPSHOT.jar
```

For Publication, use its application role and the shared Identity JWT secret:

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://127.0.0.1:5435/publication_db?sslmode=disable'
$env:SPRING_DATASOURCE_USERNAME = 'publication_user'
$secure = Read-Host 'Publication database application password' -AsSecureString
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
$secure = Read-Host 'Same JWT_SECRET used by Identity and Organization' -AsSecureString
$env:JWT_SECRET = [System.Net.NetworkCredential]::new('', $secure).Password
$env:PUBLICATION_IDENTITY_BASE_URL = 'http://127.0.0.1:8081'
$env:PUBLICATION_ORGANIZATION_BASE_URL = 'http://127.0.0.1:8082'
$env:PUBLICATION_DEVICE_BASE_URL = 'http://127.0.0.1:8083'
$env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
.\mvnw.cmd -pl backend\publication-service -am -DskipTests package
java -jar backend\publication-service\target\publication-service-1.0.0-SNAPSHOT.jar
```

In another PowerShell window, run the suite. Kafka verification uses the local `reboot-kafka` container and the topic created by the Compose stack:

```powershell
$env:DEVICE_KAFKA_VERIFY = 'true'
$env:PUBLICATION_KAFKA_VERIFY = 'true'
python tests/e2e/run.py
```

Readiness is checked with a token from the test login, as Identity and Organization require authentication on those routes.

To run only the Publication journey, use `python tests/e2e/publication_journey.py`. Set `PUBLICATION_KAFKA_VERIFY=false` only if deliberately running without local Kafka; the HTTP publication journey still runs. Synthetic users, organizations, devices, and publications are retained by their services, so use isolated local databases.

| Runner variable | Default | Purpose |
| --- | --- | --- |
| `IDENTITY_BASE_URL` | `http://127.0.0.1:8081` | Identity base URL, before `/api/v1` |
| `ORGANIZATION_BASE_URL` | `http://127.0.0.1:8082` | Organization base URL, before `/api/v1` |
| `DEVICE_BASE_URL` | `http://127.0.0.1:8083` | Device base URL, before `/api/v1` |
| `E2E_READY_TIMEOUT_SECONDS` | `120` | Health polling window per service, in seconds |
| `DEVICE_KAFKA_VERIFY` | enabled | Set to `false` only to skip consuming the Device registration event from local Kafka |
| `DEVICE_KAFKA_CONTAINER` | `reboot-kafka` | Local Docker container name used by the Device Kafka check |
| `PUBLICATION_BASE_URL` | `http://127.0.0.1:8084` | Publication base URL; the write journey is restricted to local loopback |
| `PUBLICATION_KAFKA_VERIFY` | enabled | Set to `false` only to skip consuming the Publication event from local Kafka |
| `PUBLICATION_KAFKA_CONTAINER` | `reboot-kafka` | Local Docker container name used by the Publication Kafka check |
| `PUBLICATION_EVENT_TIMEOUT_SECONDS` | `30` | Bounded wait for an archived Device event to cancel its active Publication |

The default suite creates synthetic users and an organization with UUID-based identifiers. Those records persist, so use a local or dedicated test environment that enables local authentication.

For a QA deployment with Keycloak, set `IDENTITY_BASE_URL` and `ORGANIZATION_BASE_URL` to the API Gateway origin, set `OIDC_ISSUER` to the realm HTTPS URL, and run `python tests/e2e/run.py --behind-alb --oidc`. This required CI check validates discovery, the public directory, and rejection of missing or invalid tokens. For a manual test, also supply a fresh `QA_OIDC_ACCESS_TOKEN` for a verified QA test account to check the protected profile and organization list. The workflow runs without a stored access token. The local Compose suite still validates registration, login, organization creation and update.

The deployed web smoke test uses the HTTPS S3 object URL when Keycloak is enabled. Its CORS probes include the web origin, Android's `http://localhost`, and Electron's `http://localhost:3000`.

Stop the local stack when needed. This preserves the PostgreSQL volumes.

```powershell
docker compose --env-file .env -f infrastructure/docker/compose.yml -f tests/e2e/compose.yml down
```
