# REBOOT

REBOOT coordinates electronic device recovery. The current applications cover accounts, organizations, devices and publications. Repair, donation and recycling workflows remain planned.

## Repository map

| Path | Responsibility |
| --- | --- |
| [backend](backend) | Independent Spring Boot services for [Identity](backend/identity-service/README.md), [Organization](backend/organization-service/README.md), [Device](backend/device-service/README.md) and [Publication](backend/publication-service/README.md). Each owns its PostgreSQL database and Flyway migrations. |
| [shared](shared) | Maven libraries for security, HTTP and event metadata. |
| [frontend](frontend/README.md) | npm Workspaces for React Web, Electron, Capacitor Android, shared types and the API client. |
| [infrastructure](infrastructure) | [Compose](infrastructure/docker), [Terraform](infrastructure/terraform/README.md) and [n8n](infrastructure/n8n/README.md). |
| [scripts/ci](scripts/ci/README.md) | [Service catalog](scripts/ci/services.json), registration, dependency selection and release tooling for [GitHub Actions](.github/workflows). |
| [tests](tests) | Cross-service [E2E](tests/e2e/README.md) and [k6](tests/load/README.md) profiles. |

Follow the Sprint 4 conventions in `AGENTS.md`. The operational commands in these guides are for developers and authorized CI.

## Local development

Use Java 17, Spring Boot 3.2.5 and the Maven 3.9.6 wrapper from the repository root for backend work. Follow the [Maven reactor guide](scripts/ci/README.md#maven-y-alta-de-servicios) for individual services and shared libraries. Run npm from `frontend/` using the [client setup](frontend/README.md#install-run-and-build).

1. Start a Docker Engine with Compose V2. From the repository root in PowerShell, use `Copy-Item .env.example .env` only if the local file is missing. Complete private database settings, local JWT settings and the approved client origins.
2. The base [Compose file](infrastructure/docker/compose.yml) defines Identity and Organization databases, Kafka and topic initialization. For all four APIs and databases follow the [full Compose startup](frontend/README.md#browser-e2e-tests-reboot-59), including the E2E, Device and Publication overlays. Initialize topics before consumers.
3. Check the same stack with `docker compose @stack ps` in that PowerShell session. Follow the [E2E guide](tests/e2e/README.md) for readiness, test data and Kafka checks. Use `docker compose @stack down` to stop the stack while retaining named volumes.

## Repository security

- Keep `frontend/package-lock.json`, Maven and Gradle wrappers, every `.terraform.lock.hcl`, sanitized examples, monitoring configuration and dashboard definitions in Git.
- Use local `.env` files or the approved secret store. Never commit live credentials, token exports, private keys, signing settings, keystores or populated Terraform variable files. Review examples before staging.
- Treat saved Terraform plans and state (including backups, JSON exports and encrypted review bundles) as sensitive. Use the configured state backend and restricted temporary storage for plans. Discard local review copies after use. Never paste plan or state contents into logs or tickets.
- Keep builds, caches, test reports, browser sessions, screenshots, traces and monitoring data out of Git. Review staged paths with `git diff --cached --name-status`. Ignore rules do not affect tracked files. Use `git rm --cached -- 'path'` to retain a local copy while staging removal. Earlier commits remain accessible.
- For suspected exposure, restrict access, privately notify the owner with paths and commit IDs, and assess affected environments and copies. Revoke or rotate confirmed exposed credentials immediately, update consumers and verify recovery. If disclosure cannot be ruled out, treat affected credentials as compromised. Coordinate any history cleanup separately with owner approval.
