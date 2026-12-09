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
security group. The existing execution role must already be authorized to
retrieve the corresponding application credential secrets; no IAM policy is
created here.

## Service input

`services` is keyed by a lowercase service identifier. Each entry contains:

| Attribute | Purpose |
| --- | --- |
| `enabled` | Include this service in the ECS deployment when `deploy_ecs` is true. |
| `image_ready` | Explicit confirmation that the selected tag exists in ECR; false prevents Terraform from querying the image or creating ECS tasks/services. |
| `start_stopped` | Create the ECS service with zero tasks while retaining `desired_count` as its configured target. |
| `routes_enabled` | Controls the API Gateway routes; keep false until the application is healthy. |
| `container_name` | ECS container name registered with the ALB target group. |
| `port` | Container and target-group port. |
| `cpu`, `memory` | Fargate task size. |
| `desired_count` | Explicit active task-count target; `start_stopped` overrides the initial ECS count to zero. |
| `image_tag` | Existing image tag in this service's ECR repository. Terraform pins the task image to its ECR digest. |
| `path_prefix`, `priority` | ALB and API Gateway route configuration. |
| `health_check_path` | HTTP target-group health endpoint. |
| `environment` | Non-secret container environment variables. |
| `secrets` | Container secret names mapped to Secrets Manager value references. Do not put secret values here. |

`deploy_ecs = false` preserves the Foundation stage: ECR, networking, data,
and shared infrastructure can be prepared without creating the cluster or
service tasks. When enabled, only entries with both `enabled = true` and
`image_ready = true` have their ECR image queried and task definition/service
created. The image tag must already exist before setting `image_ready = true`.
With `start_stopped = true`, the ECS service starts at zero while the configured
`desired_count` remains visible in `service_target_desired_counts`.
The environment also supplies `log_retention_days` for each per-service
CloudWatch log group.

The internal ALB listener rule and target group are prepared with the service
configuration. The ALB accepts traffic only from the VPC Link security group,
and no API Gateway route is created while `routes_enabled = false`. Enable the
API Gateway route only after tasks are healthy.

## Outputs

- `ecs_cluster_name`: shared ECS cluster name.
- `configured_ecs_cluster_name`: stable cluster name even before ECS activation.
- `ecr_repository_urls`: ECR repository URLs keyed by service identifier.
- `service_names` and `task_definition_families`: configured names independent
  of whether their ECS resources have been activated.
- `log_group_names`: CloudWatch log group names keyed by service.
- `task_definition_arns`: created task definition ARNs keyed by service.
- `service_target_desired_counts`: configured active task-count targets.
- `ecs_service_names`: deployed ECS service names keyed by service identifier.
- `service_security_group_ids`: task security group IDs keyed by service.
- `identity_ecr_repository_url`, `organization_ecr_repository_url`, and
  `ecs_tasks_security_group_id` remain as compatibility outputs for existing
  automation. The legacy task security group output now refers to Identity;
  new callers should use the keyed output.

## Adding a service

The checked-in QA and Production tfvars examples include the `device` and
`publication` entries and their independent database configuration. Supply
both administrator passwords and application passwords through the approved
secret source using `TF_VAR_additional_database_passwords` and
`TF_VAR_additional_database_application_passwords`; never place values in
tfvars. Application credentials are injected from each service's dedicated
Secrets Manager secret. New generic services do not receive the shared JWT
secret by default.

The environment supplies default RDS class, storage, backup retention, and
Multi-AZ settings; per-database values can override them. Task security groups
are per service and allow database egress only to their corresponding DB
security group.

The Terraform modules and outputs are ready for keyed services, but the
current GitHub Actions image-build and promotion workflow only builds Identity
and Organization. This change does not add Dockerfiles or extend those
pipelines. Publish a real service image first, then set `image_ready = true`;
keep routes disabled and tasks stopped until the service is verified.

## State migration

The module contains `moved` blocks from the previous fixed resource labels to
the `"identity"` and `"organization"` map keys. Review both environment plans
before applying. Expected changes include replacing the shared task security
group's broad access pattern with a dedicated Organization group, and removing
the former VPC-wide ALB egress rules in favor of service security-group rules.
The RDS instances, ECR repositories, ALB target groups, task families, and
ECS service names retain their existing physical names.
