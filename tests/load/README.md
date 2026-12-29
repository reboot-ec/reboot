# REBOOT k6 load tests

The local JWT scenario registers a synthetic account, checks its profile, creates an organization, and reads it back. With `OIDC_ISSUER` set, each virtual user reads Keycloak discovery and the public organization directory. The QA Keycloak scenario uses read-only requests.

## Run against deployed QA

Install Grafana k6 and run from the repository root in PowerShell. Read the gateway URL from the deployed QA Terraform state.

```powershell
$qaBaseUrl = terraform -chdir=infrastructure/terraform/environments/qa output -raw api_base_url
if ($LASTEXITCODE -ne 0 -or -not $qaBaseUrl) { throw 'Could not read the QA gateway URL.' }
Remove-Item Env:IDENTITY_BASE_URL, Env:ORGANIZATION_BASE_URL -ErrorAction SilentlyContinue
$env:API_GATEWAY_URL = $qaBaseUrl
$env:OIDC_ISSUER = terraform -chdir=infrastructure/terraform/environments/qa output -raw keycloak_issuer
k6 run tests/load/smoke.js
if ($LASTEXITCODE -ne 0) { throw 'QA smoke test failed.' }
k6 run tests/load/load.js
```

Run stress in a QA window reserved for load testing.

```powershell
k6 run tests/load/stress.js
```

The local JWT scenario writes persistent synthetic users, sessions, and organizations. Use a dedicated test database for that scenario.

## Device Service local profiles

`device-load.js` runs the same authenticated journey for five bounded local profiles: login with a dedicated test account, create a personal device, list it with pagination and a condition filter, then update its details. The script accepts only loopback URLs or Docker Desktop's `host.docker.internal` alias for reaching local host-published ports; it cannot send load to QA, production, or AWS. It checks response envelopes and serial-number privacy as well as HTTP status. k6 reports request throughput, p95 durations, HTTP failures, and successful checks; thresholds make a failed profile exit nonzero.

Set credentials in the environment rather than in the script. Use an isolated local test account and Device database because each iteration creates a persistent device and outbox event.

```powershell
$env:DEVICE_BASE_URL = 'http://127.0.0.1:8083'
$env:IDENTITY_BASE_URL = 'http://127.0.0.1:8081'
$env:DEVICE_LOAD_USERNAME = 'your-local-test-username'
$secure = Read-Host 'Local test account password' -AsSecureString
$env:DEVICE_LOAD_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
k6 run -e DEVICE_LOAD_PROFILE=smoke tests/load/device-load.js
k6 run -e DEVICE_LOAD_PROFILE=baseline tests/load/device-load.js
k6 run -e DEVICE_LOAD_PROFILE=load tests/load/device-load.js
k6 run -e DEVICE_LOAD_PROFILE=stress tests/load/device-load.js
k6 run -e DEVICE_LOAD_PROFILE=spike tests/load/device-load.js
```

If k6 is not installed on Windows, run the official k6 image against host-published local ports. `host.docker.internal` is an allowed local-only URL for this case:

```powershell
$env:DEVICE_BASE_URL = 'http://host.docker.internal:8083'
$env:IDENTITY_BASE_URL = 'http://host.docker.internal:8081'
docker run --rm -v "${PWD}:/repo" -w /repo `
  -e DEVICE_LOAD_USERNAME -e DEVICE_LOAD_PASSWORD -e DEVICE_BASE_URL -e IDENTITY_BASE_URL `
  grafana/k6:2.4.0 run -e DEVICE_LOAD_PROFILE=smoke tests/load/device-load.js
```

`device-stress.js` is a convenience entry point for the stress profile:

```powershell
k6 run tests/load/device-stress.js
```

## Publication Service local profiles

`publication-load.js` runs a bounded authenticated flow against local
Identity, Device, and Publication services: login, create a synthetic device,
create a draft linked to that device, publish it, and query it by its unique
category. Every profile also races five creates against one shared device;
the assertions require exactly one accepted draft and four explicit 409
conflicts from the partial unique index. Use a dedicated test identity
account and isolated local databases; each iteration persists a device,
publication, and outbox event. The script rejects non-loopback service URLs
(including QA and production).

```powershell
$env:IDENTITY_BASE_URL = 'http://127.0.0.1:8081'
$env:DEVICE_BASE_URL = 'http://127.0.0.1:8083'
$env:PUBLICATION_BASE_URL = 'http://127.0.0.1:8084'
$env:PUBLICATION_LOAD_USERNAME = 'your-local-test-username'
$secure = Read-Host 'Local test account password' -AsSecureString
$env:PUBLICATION_LOAD_PASSWORD = [System.Net.NetworkCredential]::new('', $secure).Password
k6 run -e PUBLICATION_LOAD_PROFILE=smoke tests/load/publication-load.js
k6 run -e PUBLICATION_LOAD_PROFILE=baseline tests/load/publication-load.js
k6 run -e PUBLICATION_LOAD_PROFILE=load tests/load/publication-load.js
k6 run -e PUBLICATION_LOAD_PROFILE=stress tests/load/publication-load.js
k6 run -e PUBLICATION_LOAD_PROFILE=spike tests/load/publication-load.js
```

| Profile | Peak VUs / duration | HTTP failures | Login p95 | Publication read p95 | Write p95 |
| --- | --- | --- | --- | --- | --- |
| `smoke` | 1 + 5 race VUs / 30s | < 1% | < 1,200 ms | < 500 ms | < 1,200 ms |
| `baseline` | 1 + 5 race VUs / 1m | < 1% | < 1,200 ms | < 500 ms | < 1,200 ms |
| `load` | 5 + 5 race VUs / 3m total | < 1% | < 1,200 ms | < 500 ms | < 1,200 ms |
| `stress` | 30 + 5 race VUs / 45s steady | < 5% | < 2,500 ms | < 1,500 ms | < 3,000 ms |
| `spike` | 30 + 5 race VUs / 30s peak (2m total) | < 5% | < 2,500 ms | < 1,500 ms | < 3,000 ms |

Read and write thresholds apply to each operation. The full flow must succeed
in more than 99% of smoke, baseline, and load iterations and more than 95% of
stress and spike iterations. Every profile also requires exactly one accepted
publication and four uniqueness conflicts in its concurrent-device race. k6
reports p95 duration, throughput, failed HTTP requests, and checks; a breached
threshold returns a nonzero exit code.

| Profile | Peak VUs / duration | HTTP failures | Login p95 | Device read p95 | Device write p95 |
| --- | --- | --- | --- | --- | --- |
| `smoke` | 1 / 30s | < 1% | < 1,200 ms | < 500 ms | < 1,200 ms |
| `baseline` | 1 / 1m | < 1% | < 1,200 ms | < 750 ms | < 1,500 ms |
| `load` | 5 / 2m steady (3m total) | < 1% | < 1,200 ms | < 750 ms | < 1,500 ms |
| `stress` | 30 / 45s steady | < 5% | < 2,500 ms | < 1,500 ms | < 3,000 ms |
| `spike` | 30 / 30s peak | < 5% | < 2,500 ms | < 1,500 ms | < 3,000 ms |

Load and stress thresholds follow the approved Device targets; the local profiles cap concurrency at 30 VUs to avoid unbounded pressure on a developer machine. Smoke has a shorter read/write target to catch basic regressions.

## Run in GitHub Actions

## Recycling Service local profiles

`recycling-load.js` measures creation with `Idempotency-Key`, lookup by ID,
and history retrieval against `http://127.0.0.1:8087`. Supply an isolated
device and active recycling-center organization fixture:

```powershell
$env:RECYCLING_DEVICE_ID = 'device-id'
$env:RECYCLING_PROVIDER_ORGANIZATION_ID = 'recycling-center-id'
k6 run -e RECYCLING_LOAD_PROFILE=smoke tests/load/recycling-load.js
```

All profiles require `recycling_latency` p95 below 2,000 ms, an unexpected
HTTP/error rate below 1%, and checks above 99%. A breached threshold returns a
nonzero k6 exit code.

Dispatch **CI** from the `qa` branch with `target_env=qa`, `deploy_to_aws=true`, `publish_qa_web=true`, and `run_qa_load_tests=true`. CI runs smoke, load and stress, reports the outcome of each profile and uploads available JSON summaries to `k6-qa-summary`. Performance is advisory for promotion. The functional QA checks must pass before the workflow records the image manifest for production. To measure an already deployed build without redeploying it, use the local commands above.

| Variable | Behavior |
| --- | --- |
| `IDENTITY_BASE_URL` | Direct Identity base URL. Defaults to `API_GATEWAY_URL` when set, otherwise `http://127.0.0.1:8081`. |
| `ORGANIZATION_BASE_URL` | Direct Organization base URL. Defaults to `API_GATEWAY_URL` when set, otherwise `http://127.0.0.1:8082`. |
| `API_GATEWAY_URL` | Shared base URL, typically the Terraform QA output above. Each explicit service URL overrides it for that service. |
| `OIDC_ISSUER` | Keycloak realm URL. Enables the read-only QA scenario and applies the read p95 target to discovery and directory queries. |

Use base URLs before `/api/v1`. For local Compose with no URL overrides, use the same `k6 run` commands after starting the services as described in the [E2E guide](../e2e/README.md).

| Script | VU profile | HTTP failures | Login p95 | Read p95 | Write p95 |
| --- | --- | --- | --- | --- | --- |
| `smoke.js` | 1 VU for 30s | < 1% | < 1,000 ms | < 500 ms | < 1,200 ms |
| `load.js` | 1m ramp to 10, 3m steady, 1m ramp down | < 1% | < 1,200 ms | < 750 ms | < 1,500 ms |
| `stress.js` | Ramp to 30, spike to 60, then recover at 10 and ramp down | < 5% | < 2,500 ms | < 1,500 ms | < 3,000 ms |

Read and write thresholds apply to each operation individually. The complete journey must succeed in more than 99% of smoke and load iterations and more than 95% of stress iterations, including response contract checks. A threshold breach produces a nonzero k6 exit code and remains visible in the CI summary.
