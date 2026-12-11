# API Gateway Module

This module preserves the existing API Gateway HTTP API and its private
integration path:

```text
Web / Desktop / Mobile
        | HTTPS
        v
API Gateway HTTP API ($default stage)
        | HTTP_PROXY through VPC Link
        v
Internal ALB listener :80
        | path-based rules
        v
Independent ECS services in private subnets
```

There is one API, one VPC Link, and one ALB per environment. The integration
remains `HTTP_PROXY`, uses the ALB listener ARN, and preserves the incoming
path. It does not integrate directly with ECS.

## Routes

The `service_routes` map is keyed by microservice name and contains an
explicit versioned path prefix. For each entry the module creates:

- `ANY <path_prefix>`
- `ANY <path_prefix>/{proxy+}`

The existing Identity and Organization keys retain these route keys:

| Service | API Gateway routes |
| --- | --- |
| Identity | `ANY /api/v1/identity` and `ANY /api/v1/identity/{proxy+}` |
| Organization | `ANY /api/v1/organizations` and `ANY /api/v1/organizations/{proxy+}` |

Optional Keycloak routes remain separately controlled by `enable_keycloak`.
New service prefixes must be unique and must also exist in the ALB service map.
The environment filters this map by `routes_enabled`; Device and Publication
routes remain absent until their ECS tasks are healthy and the operator
explicitly enables routing. This does not change the existing API, integration,
stage, CORS or authorization behavior.

## Stage, authentication, and CORS

The module uses the `$default` stage with automatic deployment and seven-day
CloudWatch access-log retention. The environment directory creates a separate
API resource for QA and Production; stage names do not distinguish those
environments.

The existing routes do not configure an API Gateway authorizer. This
refactor preserves that behavior; service authentication and authorization
remain the responsibility of the applications. CORS is not authorization.
Device and Publication routes must stay disabled until those applications
enforce and pass tests for authentication and resource-level authorization.

The HTTP API allows configured origins and the existing methods and headers:
`GET`, `POST`, `PUT`, `PATCH`, `DELETE`, `OPTIONS`,
`Authorization`, `Content-Type`, `X-Request-Id`, and `Idempotency-Key`. It
exposes `X-Request-Id`. The opaque `"null"` origin is filtered out because
API Gateway does not accept it in this configuration; packaged clients using
`file://` must be tested separately.

## Outputs

- `api_endpoint`: public HTTPS invoke URL, re-exported by each environment as
  `api_base_url` for existing clients and CI.
- `api_id` and `vpc_link_id`: API and VPC Link identifiers.

## State compatibility

The route resources have `moved` blocks from their previous fixed labels to
the keyed route resources. The API, integration, VPC Link, and `$default`
stage resource addresses remain unchanged. Review the QA and Production plans
before applying to confirm no replacement of those shared resources.

See [ALB](../alb/README.md) and [ECS Services](../ecs-services/README.md) for
service route, target group, and task configuration.
