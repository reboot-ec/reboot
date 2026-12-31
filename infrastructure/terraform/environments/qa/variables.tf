variable "project_name" {
  description = "REBOOT project name."
  type        = string
  default     = "reboot"
}

variable "monitoring_enabled" {
  type    = bool
  default = false
}

variable "disposable_environment" {
  type    = bool
  default = true
}

variable "monitoring_instance_profile_name" {
  type    = string
  default = null
}

variable "monitoring_grafana_admin_password" {
  type      = string
  sensitive = true
  default   = null
}

variable "monitoring_scrape_targets" {
  type = map(string)
  default = {
    identity     = "identity.reboot.internal:8081"
    organization = "organization.reboot.internal:8082"
    device       = "device.reboot.internal:8083"
    publication  = "publication.reboot.internal:8084"
    repair       = "repair.reboot.internal:8085"
    donation     = "donation.reboot.internal:8086"
    recycling    = "recycling.reboot.internal:8087"
  }
}

locals { monitoring_scrape_targets = var.monitoring_scrape_targets }

variable "environment" {
  description = "Deployment environment."
  type        = string
}

variable "aws_region" {
  description = "AWS deployment region."
  type        = string
  default     = "us-east-1"
}

variable "vpc_cidr" {
  description = "REBOOT VPC CIDR."
  type        = string
}

variable "private_subnet_cidrs" {
  description = "Private subnet CIDR blocks."
  type        = list(string)
}

variable "availability_zones" {
  description = "AWS availability zones."
  type        = list(string)
}

variable "db_instance_class" {
  description = "RDS instance class."
  type        = string
}

variable "db_allocated_storage" {
  description = "Initial RDS storage in GB."
  type        = number
}

variable "db_max_allocated_storage" {
  description = "Maximum RDS storage in GB."
  type        = number
}

variable "backup_retention_period" {
  description = "Backup retention in days."
  type        = number
}

variable "multi_az" {
  description = "Enable Multi-AZ deployment."
  type        = bool
}

variable "identity_db_password" {
  description = "Identity database administrator password."
  type        = string
  sensitive   = true
}

variable "organization_db_password" {
  description = "Organization database administrator password."
  type        = string
  sensitive   = true
}

variable "public_subnet_cidrs" {
  description = "Public subnet CIDR blocks."
  type        = list(string)
}

variable "cors_allowed_origins" {
  description = "Origins allowed by both Spring services."
  type        = list(string)

  validation {
    condition     = length(var.cors_allowed_origins) > 0
    error_message = "At least one CORS origin must be configured."
  }
}

variable "task_execution_role_arn" {
  description = "Existing ECS execution role ARN, such as the AWS Academy LabRole."
  type        = string
}

variable "identity_image_tag" {
  description = "Identity image tag to deploy in QA."
  type        = string
  default     = "qa"
}

variable "organization_image_tag" {
  description = "Organization image tag to deploy in QA."
  type        = string
  default     = "qa"
}

variable "jwt_secret" {
  description = "JWT signing secret stored in AWS Secrets Manager."
  type        = string
  sensitive   = true

  validation {
    condition     = length(var.jwt_secret) >= 32
    error_message = "Provide a random JWT secret of at least 32 characters."
  }
}

variable "n8n_admin_cidr" {
  description = "Restricted IPv4 CIDR allowed to access n8n using SSH."
  type        = string
  default     = null

  validation {
    condition     = !var.enable_n8n || var.bastion_instance_profile_name != null || try(cidrnetmask(var.n8n_admin_cidr) != "0.0.0.0", false)
    error_message = "Provide a restricted IPv4 CIDR for SSH when n8n runs without the bastion."
  }
}

variable "n8n_key_name" {
  description = "Name of an existing EC2 key pair for SSH."
  type        = string
  default     = null

  validation {
    condition     = !var.enable_n8n || var.bastion_instance_profile_name != null || try(trimspace(var.n8n_key_name) != "", false)
    error_message = "Provide an EC2 key pair for SSH when n8n runs without the bastion."
  }
}

variable "n8n_allow_direct_editor" {
  description = "Direct editor access is disabled in QA."
  type        = bool
  default     = false

  validation {
    condition     = !var.n8n_allow_direct_editor
    error_message = "Use the SSM bastion for n8n administration."
  }
}

variable "n8n_instance_profile_name" {
  description = "Optional existing EC2 instance profile for n8n Session Manager access."
  type        = string
  default     = null

  validation {
    condition     = var.n8n_instance_profile_name == null || can(regex("^[A-Za-z0-9_+=,.@-]{1,128}$", trimspace(var.n8n_instance_profile_name)))
    error_message = "Use an existing EC2 profile name or null."
  }
}

variable "enable_n8n_login_notifications" {
  description = "Enable login notifications after configuring the workflow and SMTP."
  type        = bool
  default     = false

  validation {
    condition     = !var.enable_n8n_login_notifications || var.enable_n8n
    error_message = "Enable n8n before enabling login notifications."
  }
}

variable "n8n_webhook_key_secret_arn" {
  description = "Secrets Manager ARN containing the plain-text X-Reboot-Webhook-Key."
  type        = string
  default     = null

  validation {
    condition = !var.enable_n8n_login_notifications || can(regex(
      "^arn:aws:secretsmanager:${var.aws_region}:[0-9]{12}:secret:.+$",
      var.n8n_webhook_key_secret_arn
    ))
    error_message = "Provide a Secrets Manager ARN in the same region when enabling login notifications."
  }
}

variable "enable_n8n" {
  description = "Deploy the optional n8n EC2 instance in QA."
  type        = bool
  default     = false
}

variable "ecs_desired_count" {
  description = "Base task count per service. Set to zero for initial provisioning before pushing images."
  type        = number
  default     = 1

  validation {
    condition     = var.ecs_desired_count >= 0 && floor(var.ecs_desired_count) == var.ecs_desired_count
    error_message = "The task count must be a non-negative integer."
  }
}

variable "ecs_log_retention_days" {
  description = "CloudWatch retention period for ECS service logs in QA."
  type        = number
  default     = 7

  validation {
    condition     = contains([1, 3, 5, 7, 14, 30, 60, 90, 120, 150, 180, 365], var.ecs_log_retention_days)
    error_message = "Use a CloudWatch Logs retention period supported by AWS."
  }
}

variable "service_overrides" {
  description = "Per-service overrides and additional service definitions. New keys are matched to additional database configuration."
  type = map(object({
    enabled           = optional(bool)
    image_ready       = optional(bool)
    start_stopped     = optional(bool)
    routes_enabled    = optional(bool)
    container_name    = optional(string)
    port              = optional(number)
    cpu               = optional(number)
    memory            = optional(number)
    desired_count     = optional(number)
    image_tag         = optional(string)
    path_prefix       = optional(string)
    priority          = optional(number)
    health_check_path = optional(string)
    environment       = optional(map(string), {})
    secrets           = optional(map(string), {})
  }))
  default = {}

  validation {
    condition = alltrue([for name, service in var.service_overrides :
      (
        (contains(["identity", "organization"], name) || try(service.port != null, false)) &&
        (!contains(["identity", "organization"], name) || try(service.enabled != false, true)) &&
        try(service.priority == null || service.priority != 60, true)
      ) &&
      (
        contains(["identity", "organization"], name) ||
        !try(service.routes_enabled == true, false) ||
        (
          try(service.enabled != false, true) &&
          try(service.image_ready == true, false) &&
          try(service.start_stopped == false, false) &&
          try(service.desired_count > 0, false)
        )
      ) &&
      (
        contains(["identity", "organization"], name) ||
        (
          try(
            service.port > 0 &&
            service.cpu > 0 &&
            service.memory > 0 &&
            service.desired_count >= 0 &&
            floor(service.desired_count) == service.desired_count &&
            can(regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$", service.image_tag)) &&
            startswith(service.path_prefix, "/api/v1/") &&
            !endswith(service.path_prefix, "/") &&
            service.priority > 0 &&
            startswith(service.health_check_path, "/"),
            false
          )
        )
      )
    ])
    error_message = "Keep Identity and Organization enabled, reserve listener priority 60 for Keycloak, and require a ready, running service with positive desired count before enabling its API route."
  }
}

variable "additional_database_configs" {
  description = "Independent PostgreSQL configuration for services beyond Identity and Organization."
  type = map(object({
    database_name           = string
    master_username         = string
    application_username    = string
    instance_class          = optional(string)
    allocated_storage       = optional(number)
    max_allocated_storage   = optional(number)
    backup_retention_period = optional(number)
    multi_az                = optional(bool)
  }))
  default = {}

  validation {
    condition = alltrue([for name, database in var.additional_database_configs :
      can(regex("^[a-z0-9][a-z0-9-]*$", name)) &&
      !contains(["identity", "organization", "keycloak"], name) &&
      can(regex("^[a-z][a-z0-9_]{0,62}$", database.database_name)) &&
      can(regex("^[A-Za-z][A-Za-z0-9_]{0,15}$", database.master_username)) &&
      can(regex("^[A-Za-z][A-Za-z0-9_]{0,15}$", database.application_username)) &&
      database.master_username != database.application_username
    ])
    error_message = "Each additional database must match a service key and use valid, distinct administrator and application usernames."
  }
}

variable "additional_database_passwords" {
  description = "Sensitive database passwords keyed to additional_database_configs."
  type        = map(string)
  sensitive   = true
  default     = {}

  validation {
    condition = (
      length(nonsensitive(keys(var.additional_database_passwords))) == length(var.additional_database_configs) &&
      alltrue([for name in nonsensitive(keys(var.additional_database_passwords)) :
        contains(keys(var.additional_database_configs), name)
      ])
    )
    error_message = "Provide exactly one additional database password for each additional database configuration."
  }
}

variable "additional_database_application_passwords" {
  description = "Sensitive application database passwords keyed to additional_database_configs."
  type        = map(string)
  sensitive   = true
  default     = {}

  validation {
    condition = (
      length(nonsensitive(keys(var.additional_database_application_passwords))) == length(var.additional_database_configs) &&
      alltrue([for name in nonsensitive(keys(var.additional_database_application_passwords)) :
        contains(keys(var.additional_database_configs), name)
      ]) &&
      alltrue([for password in nonsensitive(values(var.additional_database_application_passwords)) :
        length(password) >= 32 && length(password) <= 128
      ])
    )
    error_message = "Provide one 32-128 character application password for each additional database configuration."
  }
}
