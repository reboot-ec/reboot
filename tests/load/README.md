# REBOOT k6 load tests

Each virtual user registers a synthetic account, logs in, checks its profile with the issued JWT, lists organizations, creates an organization, and reads it back. REBOOT allows one organization per creator, so each iteration uses a fresh account and organization name. Think time varies between steps and between iterations.

## Run against deployed QA

Install Grafana k6 and run from the repository root in PowerShell. Read the gateway URL from the deployed QA Terraform state.

```powershell
$qaGateway = terraform -chdir=infrastructure/terraform/environments/qa output -raw api_gateway_invoke_url
if ($LASTEXITCODE -ne 0 -or -not $qaGateway) { throw 'Could not read the QA gateway URL.' }
Remove-Item Env:IDENTITY_BASE_URL, Env:ORGANIZATION_BASE_URL -ErrorAction SilentlyContinue
$env:API_GATEWAY_URL = $qaGateway
k6 run tests/load/smoke.js
if ($LASTEXITCODE -ne 0) { throw 'QA smoke test failed.' }
k6 run tests/load/load.js
```

Run stress in a QA window reserved for load testing.

```powershell
k6 run tests/load/stress.js
```

The suite writes persistent synthetic users, sessions, and organizations. Use a test environment where those records can be retained or removed through its normal data lifecycle.

## Run in GitHub Actions

After QA is deployed, set `QA_API_GATEWAY_URL` or both `QA_IDENTITY_BASE_URL` and `QA_ORGANIZATION_BASE_URL` as variables or secrets in the GitHub `qa` environment. Dispatch the **CI** workflow with **Run k6 smoke and load against already-deployed QA** enabled. Keep the deployment input off when testing an existing rollout. CI runs smoke followed by load and publishes available JSON summaries in the `k6-qa-summary` artifact.

| Variable | Behavior |
| --- | --- |
| `IDENTITY_BASE_URL` | Direct Identity base URL. Defaults to `API_GATEWAY_URL` when set, otherwise `http://127.0.0.1:8081`. |
| `ORGANIZATION_BASE_URL` | Direct Organization base URL. Defaults to `API_GATEWAY_URL` when set, otherwise `http://127.0.0.1:8082`. |
| `API_GATEWAY_URL` | Shared base URL, typically the Terraform QA output above. Each explicit service URL overrides it for that service. |

Use base URLs before `/api/v1`. For local Compose with no URL overrides, use the same `k6 run` commands after starting the services as described in the [E2E guide](../e2e/README.md).

| Script | VU profile | HTTP failures | Login p95 | Read p95 | Write p95 |
| --- | --- | --- | --- | --- | --- |
| `smoke.js` | 1 VU for 30s | < 1% | < 1,000 ms | < 500 ms | < 1,200 ms |
| `load.js` | 1m ramp to 10, 3m steady, 1m ramp down | < 1% | < 1,200 ms | < 750 ms | < 1,500 ms |
| `stress.js` | Ramp to 30, spike to 60, then recover at 10 and ramp down | < 5% | < 2,500 ms | < 1,500 ms | < 3,000 ms |

Read and write thresholds apply to each operation individually. The complete journey must succeed in more than 99% of smoke and load iterations and more than 95% of stress iterations, including response contract checks. A threshold breach produces a nonzero exit code. These are starting test targets for QA. Compare per-operation p95 and failure rate across profiles to see how performance changes with concurrency.
