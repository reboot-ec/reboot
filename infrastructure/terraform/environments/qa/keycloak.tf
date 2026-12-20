variable "oidc_audience" {
  type    = string
  default = null

  validation {
    condition     = !var.enable_organization_oidc || try(var.deploy_keycloak && trimspace(var.oidc_audience) != "" && trimspace(var.identity_oidc_public_key) != "", false)
    error_message = "Enable Keycloak and supply the signed token audience and realm public key."
  }
}

variable "identity_oidc_public_key" {
  description = "Base64 RSA public key or X.509 certificate from the Keycloak realm for private Identity tasks."
  type        = string
  default     = null
}

variable "enable_organization_oidc" {
  description = "Enable Keycloak authentication for Organization after its OIDC-capable image is published."
  type        = bool
  default     = false
}

locals {
  keycloak_issuer = var.deploy_keycloak ? "${module.api_gateway.api_endpoint}/realms/reboot" : null
}

variable "deploy_keycloak" {
  description = "Start Keycloak only after its immutable image has been published."
  type        = bool
  default     = false

  validation {
    condition     = !var.deploy_keycloak || (var.enable_keycloak && var.prepare_cluster)
    error_message = "Prepare the cluster and enable Keycloak before starting it."
  }
}

variable "enable_keycloak" {
  description = "Deploy a dedicated Keycloak instance for the reboot realm."
  type        = bool
  default     = false

  validation {
    condition     = !var.enable_keycloak || var.bastion_instance_profile_name != null
    error_message = "Keycloak requires an SSM bastion profile."
  }
}

variable "keycloak_bootstrap_secret_arn" {
  description = "Existing Secrets Manager ARN with a plain-text Keycloak bootstrap admin password."
  type        = string
  default     = null
}

variable "keycloak_database_password" {
  type      = string
  sensitive = true
  default   = null

  validation {
    condition     = var.keycloak_database_password == null || try(length(var.keycloak_database_password) >= 16, false)
    error_message = "An existing Keycloak database password must have at least 16 characters."
  }
}

variable "keycloak_image_tag" {
  description = "Environment-specific release tag available in the Keycloak ECR repository."
  type        = string
  default     = "qa"
}

module "keycloak" {
  count  = var.enable_keycloak ? 1 : 0
  source = "../../modules/keycloak"

  database_password = var.keycloak_database_password
  config = {
    name                        = "${var.project_name}-${var.environment}-keycloak"
    environment                 = var.environment
    region                      = var.aws_region
    vpc_id                      = module.networking.vpc_id
    subnet_ids                  = module.networking.private_subnet_ids
    deploy_ecs                  = var.deploy_keycloak
    cluster                     = module.ecs_services.ecs_cluster_name
    execution_role_arn          = var.task_execution_role_arn
    image_tag                   = var.keycloak_image_tag
    alb_arn                     = module.alb.alb_arn
    alb_listener_arn            = module.alb.http_listener_arn
    alb_security_group_id       = module.alb.alb_security_group_id
    bastion_security_group_id   = module.bastion.security_group_id
    endpoints_security_group_id = module.ecs_services.endpoint_security_group_id
    s3_prefix_list_id           = module.ecs_services.s3_prefix_list_id
    public_url                  = module.api_gateway.api_endpoint
    bootstrap_secret_arn        = var.keycloak_bootstrap_secret_arn
    disposable                  = true
    repository_name             = module.ecs_services.keycloak_ecr_repository_name
    repository_url              = module.ecs_services.keycloak_ecr_repository_url
  }
}

output "keycloak_ecr_repository_url" {
  value = module.ecs_services.keycloak_ecr_repository_url
}

output "keycloak_issuer" {
  value = local.keycloak_issuer
}

output "keycloak_service_name" {
  value = one(module.keycloak[*].service_name)
}

output "keycloak_bootstrap_secret_arn" {
  description = "Secrets Manager ARN for the initial Keycloak administrator password."
  value       = one(module.keycloak[*].bootstrap_secret_arn)
}
