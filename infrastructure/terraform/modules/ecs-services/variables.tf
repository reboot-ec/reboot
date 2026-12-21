variable "project_name" {
  description = "Project name used in resource names and tags."
  type        = string
  default     = "reboot"
}

variable "environment" {
  description = "Deployment environment name."
  type        = string
}

variable "aws_region" {
  description = "AWS region used by the ECS awslogs driver."
  type        = string
  default     = "us-east-1"
}

variable "vpc_id" {
  description = "ID of the VPC hosting the ECS tasks."
  type        = string
}

variable "vpc_cidr" {
  description = "VPC CIDR retained for compatibility with existing callers."
  type        = string
}

variable "private_subnet_ids" {
  description = "Private subnet IDs for ECS tasks."
  type        = list(string)

  validation {
    condition     = length(var.private_subnet_ids) > 0
    error_message = "At least one private subnet ID is required for ECS tasks."
  }
}

variable "alb_security_group_id" {
  description = "Security group ID of the ALB allowed to reach the ECS tasks."
  type        = string
}

variable "target_group_arns" {
  description = "ALB target group ARNs keyed by microservice name."
  type        = map(string)
}

variable "database_security_group_ids" {
  description = "Database security group IDs keyed by microservice name."
  type        = map(string)
}

variable "public_task_subnets" {
  description = "Services that need direct outbound HTTPS. Ingress remains limited to the ALB."
  type        = map(list(string))
  default     = {}
}

variable "service_network" {
  description = "Network-facing configuration keyed by microservice name, independent of container runtime settings."
  type = map(object({
    port = number
  }))

  validation {
    condition     = alltrue([for service in values(var.service_network) : service.port > 0])
    error_message = "Each service network entry must use a positive application port."
  }
}

variable "services" {
  description = "Independent ECS, ECR and container configuration keyed by microservice name."
  type = map(object({
    enabled           = bool
    image_ready       = bool
    start_stopped     = bool
    routes_enabled    = bool
    container_name    = string
    port              = number
    cpu               = number
    memory            = number
    desired_count     = number
    image_tag         = string
    path_prefix       = string
    priority          = number
    health_check_path = string
    environment       = map(string)
    secrets           = map(string)
  }))

  validation {
    condition = (
      length(distinct([for service in values(var.services) : service.priority])) == length(var.services) &&
      alltrue([for name, service in var.services :
        can(regex("^[a-z0-9][a-z0-9-]*$", name)) &&
        service.port > 0 &&
        service.cpu > 0 &&
        service.memory > 0 &&
        service.desired_count >= 0 &&
        floor(service.desired_count) == service.desired_count &&
        can(regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$", service.image_tag)) &&
        startswith(service.path_prefix, "/api/v1/") &&
        !endswith(service.path_prefix, "/") &&
        service.priority > 0 &&
        startswith(service.health_check_path, "/")
      ])
    )
    error_message = "Services need valid names, ports, task sizes, image tags, unique priorities, versioned paths, and absolute health-check paths."
  }
}

variable "task_execution_role_arn" {
  description = "Existing task execution role ARN, such as the AWS Academy LabRole."
  type        = string
}

variable "task_role_arn" {
  description = "Existing ECS task role ARN, such as the AWS Academy LabRole."
  type        = string
  default     = null
}

variable "identity_datasource_url" {
  description = "JDBC URL for the Identity database."
  type        = string
}

variable "identity_datasource_username" {
  description = "Username for the Identity database."
  type        = string
}

variable "organization_datasource_url" {
  description = "JDBC URL for the Organization database."
  type        = string
}

variable "organization_datasource_username" {
  description = "Username for the Organization database."
  type        = string
}

variable "identity_db_secret_arn" {
  description = "Secrets Manager ARN for Identity database credentials; its JSON must contain a password key."
  type        = string
}

variable "organization_db_secret_arn" {
  description = "Secrets Manager ARN for Organization database credentials; its JSON must contain a password key."
  type        = string
}

variable "jwt_secret_arn" {
  description = "Secrets Manager ARN containing the JWT secret value."
  type        = string
}

variable "identity_oidc_issuer" {
  description = "Public HTTPS Keycloak issuer passed to the Identity task when configured."
  type        = string
  default     = null
}

variable "identity_oidc_public_key" {
  description = "Base64 RSA public key or X.509 certificate used when Identity cannot reach the public JWKS endpoint."
  type        = string
  default     = null
}

variable "invitation_workload" {
  description = "Optional Organization service account and internal Identity destination."
  type = object({
    issuer            = string
    subject           = string
    client_secret_arn = string
    internal_origin   = string
  })
  default = null

  validation {
    condition = var.invitation_workload == null || try(
      startswith(var.invitation_workload.issuer, "https://") &&
      trimspace(var.invitation_workload.subject) != "" &&
      can(regex("^arn:aws:secretsmanager:[^:]+:[0-9]{12}:secret:[^:]+$", var.invitation_workload.client_secret_arn)) &&
      startswith(var.invitation_workload.internal_origin, "http://internal-"), false
    )
    error_message = "Invitations require an HTTPS issuer, pinned subject, Secrets Manager ARN and internal ALB."
  }
}

variable "organization_oidc" {
  description = "Keycloak settings and private Identity origin for Organization."
  type = object({
    issuer            = string
    public_key        = string
    identity_base_url = string
  })
  default = null

  validation {
    condition     = var.organization_oidc == null || try(startswith(var.organization_oidc.issuer, "https://") && trimspace(var.organization_oidc.public_key) != "", false)
    error_message = "Organization OIDC requires Keycloak and a pinned public signing certificate."
  }
}

variable "cors_allowed_origins" {
  description = "Allowed CORS origins, serialized as a comma-separated environment variable."
  type        = list(string)

  validation {
    condition     = length(var.cors_allowed_origins) > 0
    error_message = "At least one CORS origin must be configured."
  }
}

variable "force_delete_ecr" {
  description = "Allow repository deletion even when it contains images."
  type        = bool
  default     = false
}

variable "deploy_ecs" {
  description = "Create the ECS cluster and deploy services enabled in the service map."
  type        = bool
  default     = false
}

variable "log_retention_days" {
  description = "CloudWatch log retention in days for each ECS service."
  type        = number
}

variable "identity_mail_health_enabled" {
  description = "Include SMTP connectivity in the Identity Actuator health check."
  type        = bool
  default     = true
}

variable "login_notification_webhook" {
  description = "Private n8n login webhook and Secrets Manager key for Identity."
  type = object({
    url               = string
    secret_arn        = string
    security_group_id = string
  })
  default = null
}

variable "private_aws_endpoints" {
  description = "Enable private AWS endpoints for tasks and supply the S3 gateway route tables."
  type = object({
    s3_route_table_ids = list(string)
  })
  default = null
}
