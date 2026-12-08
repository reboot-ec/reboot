# REBOOT Web

`@reboot/web` provides Keycloak sign-in and profile management for Identity. The existing local sign-in, registration, and organization routes remain available in builds without OIDC configuration. It uses the contracts from [@reboot/shared-types](../packages/shared-types) and services from [@reboot/api-client](../packages/api-client).

`src/context/api.ts` configures the HTTP client from Vite's environment variables. `AuthContext` restores the tab session using `/me`, and `useOrganizations` connects organization operations to the active session. Future [desktop](../desktop) and [mobile](../mobile) clients can use the same packages and reuse compatible React components and CSS tokens. See the [frontend architecture](../README.md).

## Atomic Design

| Path within `src/` | Responsibility and examples |
| --- | --- |
| `components/atoms/` | Basic controls such as `Button`, `Input`, `Badge`, and `Spinner`. |
| `components/molecules/` | Reusable combinations such as `FormField`, `SelectField`, `SearchBar`, `Pagination`, and `ErrorBanner`. |
| `components/organisms/` | Complete sections such as `Navbar`, `AuthCard`, `OrganizationCard`, organization forms, and `MemberTable`. |
| `components/templates/` | Screen layouts and route access through `AuthLayout`, `DashboardLayout`, and `ProtectedRoute`. |
| `pages/` | Screens that assemble the interface and connect workflows to the API. |
| `styles/` | Global styles and CSS tokens for color, spacing, and borders. |

| Route | Page |
| --- | --- |
| `/login` | `LoginPage` |
| `/register` | `RegisterPage` |
| `/organizations` | `OrganizationsPage` |
| `/organizations/new` | `CreateOrganizationPage` |
| `/organizations/mine` | `MyOrganizationsPage` |
| `/organizations/:id` | `OrganizationDetailPage` |

Registration saves the selected profile intent for that user in the browser. Citizens start in the directory. Representatives start in My Organizations and are redirected to the registration form if they have no active memberships. My Organizations reads the authenticated `GET /api/v1/organizations/mine` endpoint.

## Environments

Copy [`.env.example`](.env.example) to `.env` in `frontend/web/`.

| Variable | Configuration |
| --- | --- |
| `VITE_API_BASE_URL` | In QA, use Terraform output `api_base_url`. The client appends the `/api/v1/...` paths. |
| `VITE_IDENTITY_API_URL` | For local testing, use `http://localhost:8081` or the URL of your running Identity service. |
| `VITE_ORGANIZATION_API_URL` | For local testing, use `http://localhost:8082` or the URL of your running Organization service. |
| `VITE_IDENTITY_OIDC_ISSUER` | HTTPS issuer of the Keycloak realm, for example the environment's `keycloak_issuer` output. |
| `VITE_IDENTITY_OIDC_CLIENT_ID` | Public Keycloak client ID for the web application. |
| `VITE_IDENTITY_OIDC_REDIRECT_URI` | Optional same-origin callback. Defaults to `/auth/callback` in Vite and the site root in S3 build mode. |

When `VITE_API_BASE_URL` is blank, each request uses its service's local URL. To test locally, start [Identity](../../backend/identity-service/README.md) and [Organization](../../backend/organization-service/README.md). Restart Vite in development or rebuild for production to apply configuration changes. Use `VITE_*` variables only for public values.

## Identity with Keycloak

After Keycloak sign-in, REBOOT checks the account's organizations. A user with an active organization opens its dashboard. An account without a membership or a saved preference chooses between the individual dashboard and organization registration. The preference is stored on the device. Organization membership and roles come from Organization Service and apply across devices. The user's name in the dashboard navigation opens the editable profile.

Set the issuer and client ID together to enable the Identity experience for web builds. Add the exact callback URL, the web origin and the post-logout URL ending in `/?signed-out=1` to the public Keycloak client. Use Standard Flow and require PKCE S256. The access token needs audience `reboot-api`. Enable user registration and email verification in the realm and configure SMTP. The **Create account** action opens Keycloak registration. Identity creates the REBOOT profile on the first authenticated request with a verified email when the email and username are available.

The web application signs in through Keycloak, loads the profile from `GET /api/v1/identity/me`, saves full-name updates through `PATCH /api/v1/identity/me`, renews expiring access tokens with the Keycloak session and signs out at Keycloak. The browser session uses per-tab storage. An OIDC-enabled web build exposes the Identity experience while Organization still uses its existing local JWT contract.

For a QA or production web deployment, set the OIDC variables on the corresponding GitHub Environment. Use an HTTPS web URL for hosted OIDC. The current HTTP S3 website can still serve the legacy build, and the local exception allows testing OIDC at `http://localhost:5173`. Before enabling OIDC in a hosted environment, register its HTTPS origin and callback in Keycloak and allow its origin through API Gateway.

If CloudFront is unavailable and the static objects already allow public reads, open `https://<bucket>.s3.<region>.amazonaws.com/index.html` through the S3 HTTPS object endpoint. Use the `s3` build with hash routing and leave `VITE_IDENTITY_OIDC_REDIRECT_URI` blank, or set it to that exact URL. On the web client in Keycloak, add the exact `/index.html` URL under **Valid Redirect URIs** and the same URL with `?signed-out=1` under **Valid post logout redirect URIs**. Add the origin without the path to Keycloak **Web Origins** and Terraform `cors_allowed_origins`. Upload `index.html` with content type `text/html` and keep its assets in `assets/`. Use the explicit `/index.html` URL to open the app.

## Commands

Run these commands from `frontend/`.

```powershell
npm install
if (-not (Test-Path web/.env)) { Copy-Item web/.env.example web/.env }
npm run dev
```

The template is copied during initial setup. Open the URL printed by Vite, typically `http://localhost:5173`. Run the following command to check TypeScript and build the application.

```powershell
npm run build
```

The build output is written to `frontend/web/dist/`. When hosting that directory, configure a fallback to `index.html` so users can open client routes such as `/login` directly.
