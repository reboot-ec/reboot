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

## Run in GitHub Actions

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
