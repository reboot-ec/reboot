# REBOOT Frontend

## Browser E2E tests (REBOOT-59)

Use Docker Compose V2, Node.js 24 and npm 11. From the repository root, prepare
the local `.env` from `.env.example` if missing. Complete the service settings
and include the exact origin `http://localhost:3000` in the local
`CORS_ALLOWED_ORIGINS`. Keep port 3000 free for Playwright's Vite server.
Use a disposable local dataset. Each test creates unique records that remain
in PostgreSQL. The test runner never resets databases or volumes.

In PowerShell, check the existing stack first. Skip both startup commands
if the four services, their PostgreSQL databases and Kafka are ready.

```powershell
$stack = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml',
  '-f', 'tests/e2e/compose.yml', '-f', 'infrastructure/docker/compose.device.yml',
  '-f', 'infrastructure/docker/compose.publication.yml')
docker compose @stack ps
docker compose @stack up -d kafka-topics
docker compose @stack up -d --build --wait identity-service organization-service device-service publication-service
```

Once the APIs on localhost ports 8081–8084 are ready, run the following.

```powershell
Set-Location frontend
npm ci
npx playwright install chromium
npm run test:e2e
npm run report:e2e
```

Use `npm run test:e2e -- --grep Kafka` to isolate the asynchronous scenario.
The suite uses local authentication and real APIs in Chromium, including a
390 × 844 viewport. It checks the observable cancellation after archiving
within 30 seconds. It does not inspect Kafka messages or drive native clients.

HTML is in `frontend/playwright-report/index.html` and JUnit XML in
`frontend/test-results/junit.xml`. Failures retain screenshots and traces
under `test-results/`. Open a trace with `npx playwright show-trace <path-to-trace.zip>`.
Keep artifacts private because network traces can contain session tokens.

The frontend uses npm workspaces. Run commands from `frontend/`. The `package-lock.json` file records dependencies for the application and shared packages.

| Path | Responsibility |
| --- | --- |
| `web/` | The `@reboot/web` application uses React 18, TypeScript, Vite, and React Router. It provides authentication and manages organizations and memberships. |
| `packages/api-client/` | `@reboot/api-client` handles HTTP requests, Bearer authentication, the `X-Request-Id` header, and session renewal. It exports `authService` and `organizationService`. |
| `packages/shared-types/` | `@reboot/shared-types` defines TypeScript contracts for users, sessions, organizations, memberships, and API responses. |
| `desktop/` | The `@reboot/desktop` Electron wrapper runs the shared web application. |
| `mobile/` | The `@reboot/mobile` Capacitor wrapper runs the shared web build on Android. |

The active workspaces are `web`, `desktop`, `mobile`, and `packages/*`.

## Atomic Design

Under `web/src/components/`, `atoms/` contains basic controls, `molecules/` combines controls into reusable units, `organisms/` assembles forms and sections, and `templates/` defines screen layouts. `web/src/pages/` connects those pieces to routes and data. See the [web application guide](web/README.md) for the full structure and examples.

## Install, run, and build

Use npm with a Node.js version supported by the installed version of Vite. The project was verified with Node.js 24.14.0 and npm 11.9.0.

```powershell
npm install
if (-not (Test-Path web/.env)) { Copy-Item web/.env.example web/.env }
npm run dev
```

Copy the template during initial setup. The command preserves an existing `web/.env`. To generate a production build, run this command separately.

```powershell
npm run build
```

The build checks TypeScript across the application and shared packages and writes the output to `web/dist/`. You can also run `npm run typecheck` and `npm run lint` from the same directory.

## Keycloak for Android and Electron

In each environment, create a public OpenID Connect client named `reboot-native` in the `reboot` realm. Enable Standard Flow and require PKCE S256. Include the same `reboot-api` audience and profile/email claims required by the web client. Add these exact URLs to both **Valid Redirect URIs** and **Valid post logout redirect URIs**:

- Android: `com.reboot.mobile://oauth/callback`
- Electron: `http://localhost:3000/oauth/callback`

Allow `http://localhost` and `http://localhost:3000` in the Keycloak client's **Web Origins** and in the environment's API CORS allowlist. Add `http://localhost:5173` to both allowlists when running Electron against Vite. The bundled Electron app needs local port 3000 available. The apps open registration, login, and logout in the system browser and validate the returned OAuth state before accepting the callback.

For local packaging against QA, set `VITE_API_BASE_URL` and `VITE_IDENTITY_OIDC_ISSUER` from the QA Terraform outputs and set `VITE_IDENTITY_OIDC_CLIENT_ID=reboot-native` before running the build commands. The client artifact workflow derives the issuer from its configured QA or production API Gateway origin and bundles the native client ID.

## Desktop

Run `npm run dev` from `frontend/`, then run `npm run start:desktop` in a second terminal. Electron opens `http://localhost:5173` by default. To override it, set `APP_URL` in the environment or in `desktop/.env` using [desktop/.env.example](desktop/.env.example).

Run `npm run build:desktop` to rebuild the web app and package it. On Windows, the NSIS installer is written to `desktop/release/`. The packaged app reads an optional `.env` from its resources directory and opens the bundled web app when `APP_URL` is unset.

## Android

Install Node.js 22 or newer and set up Android Studio with Android SDK Platform 36 and a JDK compatible with Capacitor 8. From `frontend/`, use [mobile/.env.example](mobile/.env.example) as the template for `web/.env.android.local`. For QA, set `VITE_API_BASE_URL` to the Terraform `api_base_url` output. The Android build runs Vite in `android` mode and embeds the public URLs.

```powershell
npm run sync:mobile
npm run open:android
```

The sync command rebuilds `web/dist` and copies it into the native Android project. Run `npm run run:android --workspace=@reboot/mobile` to sync and launch on a device or emulator. Run `npm run build:mobile` to sync and assemble a debug APK at `mobile/android/app/build/outputs/apk/debug/app-debug.apk`.

The Android WebView uses `http://localhost`. Include that origin in CORS. Android allows cleartext traffic for the QA ALB and the local emulator endpoints at `10.0.2.2`.

## Publications

Open `/publications` to browse without signing in. Use `/publications/mine` for personal drafts and published items. Active owners and admins can start an organization draft from its device inventory. Bookmark its management URL because the service excludes organization publications from `/mine`. A device may be linked once and must be active to publish.

For local development, combine the base Compose file with `tests/e2e/compose.yml`, `compose.device.yml` and `compose.publication.yml`. Use the same JWT configuration across services and include the client origin in `CORS_ALLOWED_ORIGINS`. For Android emulator access use `http://10.0.2.2:8084` in `web/.env.android.local` or forward port 8084 with adb when using localhost.

From `frontend`, run `node --test packages/api-client/test/*.test.mjs web/test/*.test.mjs` with Node 24 and Chromium. The browser scenarios use simulated REST responses.

## Environment variables

GitHub Actions builds client artifacts for QA with the repository variable `QA_API_BASE_URL` and for production with `PROD_API_BASE_URL`. Add them under **Settings → Secrets and variables → Actions → Variables**. Set each to the Terraform `api_base_url` output for its environment. From **Actions → CI → Run workflow**, choose the branch and `target_env`, then enable `build_client_artifacts`. Download the APK and desktop installers from the run's **Artifacts** section.

Set the shell variable before starting Vite or building a client to override its env file. Web and desktop package in Vite production mode. Android packages in Vite android mode. An Electron package opened from its bundled files sends origin `null`. Add it to the QA CORS list if you test that build. Web pages served over HTTPS require an HTTPS API to avoid browser mixed-content blocking. For the HTTP QA ALB, use the Vite server at `http://localhost:5173`. See the [QA deployment guide](../infrastructure/terraform/environments/qa/README.md).

Set these variables in `web/.env` using [web/.env.example](web/.env.example) as a template.

| Variable | Purpose |
| --- | --- |
| `VITE_API_BASE_URL` | Shared API base URL. In QA use Terraform `api_base_url`. This setting takes precedence for all services. |
| `VITE_IDENTITY_API_URL` | Local Identity service URL. Defaults to `http://localhost:8081`. |
| `VITE_ORGANIZATION_API_URL` | Local Organization service URL. Defaults to `http://localhost:8082`. |
| `VITE_DEVICE_API_URL` | Local Device service URL. Defaults to `http://localhost:8083`. |
| `VITE_PUBLICATION_API_URL` | Local Publication service URL. Defaults to `http://localhost:8084`. |

Leave `VITE_API_BASE_URL` blank to use local services. Vite exposes `VITE_*` variables to the browser, so use them only for public configuration. Git ignores `.env` files and their local variants and allows the `.env.example` template to be tracked.
