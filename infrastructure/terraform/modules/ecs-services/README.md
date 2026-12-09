# ECS Services

This module keeps one ECS cluster per environment and manages independent
ECR repositories, log groups, task definitions, ECS services, and task security
groups from the `services` map. Identity and Organization remain the initial
entries and keep their existing repository names, task family names, container
names, ports, and service names.

The shared execution role is passed in from the environment. The module does
not create IAM roles or policies. ECS tasks run in private subnets without
public IPs. Each task security group accepts its application port only from
the ALB and can reach only its own PostgreSQL security group. Optional AWS
interface endpoints are shared; task egress to them is scoped to the endpoint
security group.

## Service input

`services` is keyed by a lowercase service identifier. Each entry contains:

| Attribute | Purpose |
| --- | --- |
| `enabled` | Include this service in the ECS deployment when `deploy_ecs` is true. |
| `container_name` | ECS container name registered with the ALB target group. |
| `port` | Container and target-group port. |
| `cpu`, `memory` | Fargate task size. |
| `desired_count` | Independent desired task count for this service. |
| `image_tag` | Existing image tag in this service's ECR repository. Terraform pins the task image to its ECR digest. |
| `path_prefix`, `priority` | ALB and API Gateway route configuration. |
| `health_check_path` | HTTP target-group health endpoint. |
| `environment` | Non-secret container environment variables. |
| `secrets` | Container secret names mapped to Secrets Manager value references. Do not put secret values here. |

`deploy_ecs = false` preserves the Foundation stage: ECR, networking, data,
and shared infrastructure can be prepared without creating the cluster or
service tasks. When enabled, only entries with `enabled = true` have task
definitions and ECS services created.

## Outputs

- `ecs_cluster_name`: shared ECS cluster name.
- `ecr_repository_urls`: ECR repository URLs keyed by service identifier.
- `ecs_service_names`: deployed ECS service names keyed by service identifier.
- `service_security_group_ids`: task security group IDs keyed by service.
- `identity_ecr_repository_url`, `organization_ecr_repository_url`, and
  `ecs_tasks_security_group_id` remain as compatibility outputs for existing
  automation. The legacy task security group output now refers to Identity;
  new callers should use the keyed output.

## Adding a service

Add a `service_overrides` entry and a matching
`additional_database_configs` entry in each environment's untracked
`terraform.tfvars`. Supply the corresponding password using the
`TF_VAR_additional_database_passwords` secret variable. Do not commit the
password or place it in a `.tfvars` file.

For example, the following is a shape reference only. It is intentionally not
enabled in the checked-in QA or Production configuration and does not create
Device or Publication:

```hcl
service_overrides = {
  example = {
    enabled           = true
    container_name    = "example-service"
    port              = 8083
    cpu               = 512
    memory            = 1024
    desired_count     = 1
    image_tag         = "qa"
    path_prefix       = "/api/v1/example"
    priority          = 30
    health_check_path = "/actuator/health"
    environment       = {}
    secrets           = {}
  }
}

additional_database_configs = {
  example = {
    database_name   = "example_db"
    master_username = "example_admin"
  }
}
```

The environment supplies default RDS class, storage, backup retention, and
Multi-AZ settings; per-database values can override them. The generic task
configuration receives the JDBC URL, database username/password reference,
and shared JWT secret. Add service-specific environment variables and secret
ARNs in that service's maps. The image must already exist in its ECR
repository before setting `deploy_ecs = true`.

The Terraform modules and outputs are ready for keyed services, but the
current GitHub Actions image-build and promotion workflow only builds Identity
and Organization. A future service release must add its Docker build and QA
promotion evidence to the workflow before deploying that image; this change
does not add or deploy another application.

## State migration

The module contains `moved` blocks from the previous fixed resource labels to
the `"identity"` and `"organization"` map keys. Review both environment plans
before applying. Expected changes include replacing the shared task security
group's broad access pattern with a dedicated Organization group, and removing
the former VPC-wide ALB egress rules in favor of service security-group rules.
The RDS instances, ECR repositories, ALB target groups, task families, and
ECS service names retain their existing physical names.
