# Repair Service

REBOOT-71 implements SDD v1.2. Repair records milestones. Device controls equipment and ownership, Identity supplies the verified account, and Organization supplies the assigned shop and membership. Repair has no Publication dependency.

## Local configuration

The Java 17 module inherits Spring Boot 3.2.5. Spring JDBC maps immutable records and uses explicit PostgreSQL row locks. Flyway owns the five tables in `repair_db`. The OAuth2 resource server uses the shared decoder. Spring Kafka produces Outbox events. Springdoc describes HTTP contracts and the Micrometer Prometheus registry exports Actuator measurements.

Use an ignored environment file based on [the root example](../../.env.example). Combine [base Compose](../../infrastructure/docker/compose.yml), the existing Identity and Organization services, [Device](../../infrastructure/docker/compose.device.yml) and [Repair](../../infrastructure/docker/compose.repair.yml) on the shared services network. Initialize the existing Kafka topics job. Repair listens on loopback port 8085 and its PostgreSQL host port defaults to 5436. The `repair_data` volume persists across restarts. The PostgreSQL initialization file creates the restricted application role only on a new volume. Rotate an existing role separately.

| Configuration | Required value or default |
|---|---|
| `REPAIR_DB_NAME`, `REPAIR_DB_USER`, `REPAIR_DB_PASSWORD`, `REPAIR_DB_ADMIN_PASSWORD` | Compose defaults to repair_db and repair_user. Supply separate passwords. Only the database receives the administrative password. |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Direct runtime settings, supplied by Compose locally. Use verify-full and `REPAIR_DB_SSL_ROOT_CERT` outside development. |
| `REPAIR_IDENTITY_BASE_URL`, `REPAIR_ORGANIZATION_BASE_URL`, `REPAIR_DEVICE_BASE_URL` | Trusted HTTPS origins. Loopback HTTP is for development. Compose enables `REPAIR_ALLOW_LOCAL_DOCKER_HTTP` for the three fixed local service origins. |
| `JWT_SECRET` | Local HS256 only, shared with Identity and at least 32 UTF-8 bytes. |
| `REPAIR_OIDC_ENABLED`, `REPAIR_OIDC_ISSUER`, `REPAIR_OIDC_AUDIENCE`, `REPAIR_OIDC_PUBLIC_KEY` | Enable together for RS256 Keycloak user tokens. Match Identity, Organization and Device configuration. OIDC errors cannot switch to local authentication. |
| `REPAIR_CURSOR_SECRET` | Independent random signing secret of at least 32 characters shared across Repair replicas. Rotation invalidates outstanding cursors. |
| `RESERVATION_TOKEN_URL`, `RESERVATION_CLIENT_ID`, `RESERVATION_CLIENT_SECRET`, `RESERVATION_SUBJECT` | HTTPS client credentials endpoint, confidential Repair client and stable workload subject. Needed even with local user JWTs. |
| Device configuration | Set `RESERVATION_ISSUER`, `RESERVATION_JWKS_URI`, `RESERVATION_AUDIENCE=reboot-device`, matching `RESERVATION_CLIENT_ID` and `RESERVATION_SUBJECT`. Never pass the client secret to Device. |
| `KAFKA_BOOTSTRAP_SERVERS` | Defaults to localhost:9092, Compose uses kafka:29092. |
| `CORS_ALLOWED_ORIGINS`, `SERVER_PORT` | Explicit approved browser origins and port 8085. |

Use `REPAIR_CONNECT_MS`, `REPAIR_READ_MS`, `REPAIR_RETRY_MS` and `REPAIR_BUDGET_MS` for the initial 500 ms connection, 1500 ms request, 100 ms transient GET retry delay and 5000 ms dependency budget. GET has one transient retry. A Device 401 permits one credential renewal. No redirect carries credentials.

## HTTP

Read `/v3/api-docs` or `/swagger-ui/index.html`. All operations below are relative to `/api/v1/repairs` and require a user Bearer. Supply an opaque `X-Request-Id` of 1–128 letters, digits, dots, hyphens or underscores for correlation. Responses echo a valid identifier or generate one. Keep identifiers free of personal data.

| Method and path | Input and result |
|---|---|
| POST base | UUID `Idempotency-Key` and JSON `deviceId`, `providerOrganizationId`, `problem`. An individual owner selects one active REPAIR_SHOP. New requests return 201 and Location. Same normalized input and key return 200 and the same Location. |
| GET base | `side=REQUESTER` or `side=PROVIDER`, optional `status`. Summaries exclude work and problem details. |
| GET /{id} | Current authorized detail including the immutable quote when present. |
| GET /{id}/history | Ordered milestones including version, prior and next status, actor side and UTC occurrence time. |
| POST /{id}/quote | Provider submits version, work, amount as a positive decimal string with two fractional digits and at most ten integral digits, and currency USD. REQUESTED becomes QUOTED. |
| POST /{id}/accept or /reject | Requester sends version and matching quoteId. QUOTED becomes ACCEPTED or terminal REJECTED. Acceptance rechecks the shop. |
| POST /{id}/start or /complete | Provider sends version. ACCEPTED becomes IN_PROGRESS, then COMPLETED. |
| POST /{id}/confirm | Requester sends version. COMPLETED becomes terminal CLOSED. |
| POST /{id}/cancel | Requester sends version before work starts. REQUESTED, QUOTED or ACCEPTED becomes terminal CANCELLED. |

Only active verified individual owners use personal scope. Omit organizationId for them. Organizational providers must supply the assigned `organizationId` query parameter with active membership. OWNER and ADMIN can perform provider changes. MEMBER can read. Each collection accepts `limit` from 1 to 20, default 10, and the previous `nextCursor` as `cursor` in the same scope and filters. Trimmed work and problem descriptions must contain 1–1000 characters. Omit serials and personal information.

Success uses `data`. Errors use `error.code`, `message`, `details` and `requestId`. Malformed input returns 400, authentication 401, forbidden scope 403, missing records 404, conflicts 409, invalid values or ineligible shop 422, unavailable verification 503 and unexpected rollback 500. Reload after VERSION_CONFLICT or ambiguous mutation results. Retry CREATION_PENDING with the identical key and input.

## Reservations and recovery

A PENDING intent commits before acquisition. Only PUT sends the current user in X-Requester-Authorization alongside the workload Bearer. Recovery verifies the original binding via GET. An interrupted attempt requires fresh requester authorization to repeat PUT after a 404. A completed repair stays protected until confirmation. No active case expires.

The worker abandons unfinished intents after `REPAIR_PENDING_SECONDS` (300). It sends DELETE for the exact abandoned or terminal binding, including after an earlier GET 404. Only verified RELEASED or CANCELLED confirms cleanup. `REPAIR_RELEASE_POLL_MS` defaults to 5000. Retry delay doubles from 1 to 300 seconds. After `REPAIR_RELEASE_ATTEMPTS` (10), or definitive rejection, pending work with null next_attempt_at requires review.

For authorized recovery, confirm the original binding, repair outcome and Device state through restricted evidence. Investigate inconsistent ownership or protection immediately. Restore the authorized dependency or credential. For a confirmed abandoned or terminal binding only, reset the matching pending cleanup row's attempts to zero and next_attempt_at to the current time under operator change control. Let the worker confirm closure. Never change ownership, override lifecycle state, manually mark a release complete or reuse a different reservation identity.

## Kafka and observability

One local transaction writes each change, history row and immutable Outbox payload. Topic and eventType are `repair.status-changed.v1`. The key is the repair UUID. The envelope contains eventId, eventType, occurredAt UTC and data with repairId, version, fromStatus and toStatus. There is no inbound consumer. Delivery is at least once. Subscribers must deduplicate by eventId and handle version gaps.

The publisher polls every `REPAIR_OUTBOX_POLL_MS` (500) and requires broker acknowledgment. Pending earlier versions block subsequent versions including after `REPAIR_OUTBOX_ATTEMPTS` (10) failures. Restore broker access, verify the unpublished exhausted head, then have an authorized operator clear exhausted_at, reset attempts and schedule next_attempt_at immediately for that event only. Preserve the event ID, payload and version. Verify sequential drain. `REPAIR_JOBS=false` stops both workers for isolated testing.

Health and readiness are at `/actuator/health` and `/actuator/health/readiness`. They do not establish workload connectivity. Restrict `/actuator/prometheus` to a private scraper with scope `repair:metrics`. Observe HTTP route templates, `repair.transitions`, `repair.dependency.*`, `repair.reservations`, `repair.reservation.*`, `repair.ownership.operations`, `repair.release.*` and `repair.outbox.*`. Correlate sanitized logs by requestId. Investigate mismatches and exhausted work immediately, pending work older than five minutes, conflicts above 20% over ten minutes outside races, and dependency or HTTP errors above 5% or 1% respectively over five minutes with 100 calls. Review HTTP p95 above two seconds. External collection and alerting require separate setup.

## Validation and deployment gates

CI selects unit tests, `RepairControllerSecurityTest` and Failsafe suites `RepairPersistenceIT`, `RepairRestartIT` and `RepairServiceIT`. Supply a disposable PostgreSQL database via `REPAIR_TEST_JDBC_URL`, `REPAIR_TEST_DB_USER`, `REPAIR_TEST_DB_PASSWORD` and a local broker via `REPAIR_TEST_KAFKA`. Flyway creates the schema. CI provisions one partition of `repair.status-changed.v1`. Keep the database and topic isolated from other runs. The persistence tests control dependency failures, the restart suite reloads Spring against the same database and the broker test reads actual records.

The local CI stack starts Repair on loopback port 8085. The [Repair overlay](../../tests/e2e/repair.yml) and [issuer](../../tests/e2e/workload_issuer.py) use temporary signing and TLS keys, a runner truststore and separate invitation and reservation clients. Enable `E2E_REPAIR=true` and `E2E_INVITATION_WORKLOAD=true` only with these fixtures. The [journeys](../../tests/e2e/repair_journey.py) need local registration and Kafka CLI access. The [k6 suite](../../tests/load/repair-load.js) targets loopback only. Select `REPAIR_LOAD_PROFILE` from smoke, baseline, load, stress or spike. Use isolated data and never run this suite against AWS.

Before deployment provision confidential client tokens with RS256, matching sub and azp, audience reboot-device, scope device:reserve:repair, issued-at and expiry at most 300 seconds apart. Verify private end-to-end TLS and issuer/JWKS reachability. Keep internal Device reservation paths isolated from API Gateway. Supply secrets from Secrets Manager. Complete QA and PROD service/database registration, verify images and validate routing before activation. No AWS deployment is implied by the local catalog.
