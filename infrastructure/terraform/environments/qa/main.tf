module "networking" {
  source = "../../modules/networking"

  project_name         = var.project_name
  environment          = var.environment
  vpc_cidr             = var.vpc_cidr
  public_subnet_cidrs  = var.public_subnet_cidrs
  private_subnet_cidrs = var.private_subnet_cidrs
  availability_zones   = var.availability_zones
}

moved {
  from = module.api_gateway.aws_security_group.internal_alb
  to   = module.alb.aws_security_group.internal_alb
}

moved {
  from = module.api_gateway.aws_lb.internal
  to   = module.alb.aws_lb.internal
}

moved {
  from = module.api_gateway.aws_lb_target_group.identity_tg
  to   = module.alb.aws_lb_target_group.identity
}

moved {
  from = module.api_gateway.aws_lb_target_group.organization_tg
  to   = module.alb.aws_lb_target_group.organization
}

moved {
  from = module.api_gateway.aws_lb_listener.http
  to   = module.alb.aws_lb_listener.http
}

moved {
  from = module.api_gateway.aws_lb_listener_rule.identity
  to   = module.alb.aws_lb_listener_rule.identity
}

moved {
  from = module.api_gateway.aws_lb_listener_rule.organizations
  to   = module.alb.aws_lb_listener_rule.organizations
}

moved {
  from = module.identity_database
  to   = module.databases["identity"]
}

moved {
  from = module.organization_database
  to   = module.databases["organization"]
}

resource "aws_security_group" "vpc_link" {
  name   = "${var.project_name}-${var.environment}-vpc-link-sg"
  vpc_id = module.networking.vpc_id
}

variable "enable_api_access_logs" {
  description = "Keep enabled unless a documented QA lab restriction prevents stage logging."
  type        = bool
  default     = true
  nullable    = false
}

module "api_gateway" {
  source                     = "../../modules/api-gateway"
  enable_access_logs         = var.enable_api_access_logs
  project_name               = var.project_name
  environment                = var.environment
  private_subnet_ids         = module.networking.private_subnet_ids
  vpc_link_security_group_id = aws_security_group.vpc_link.id
  alb_security_group_id      = module.alb.alb_security_group_id
  alb_listener_arn           = module.alb.http_listener_arn
  enable_keycloak            = var.deploy_keycloak
  allow_origins              = local.web_cors_origins
  service_routes = {
    for name, service in local.service_definitions : name => service.path_prefix
    if service.routes_enabled
  }
}

module "alb" {
  source = "../../modules/alb"

  enable_invitation_http = try(var.invitation_workload.allow_private_http, false)

  project_name               = var.project_name
  environment                = var.environment
  vpc_id                     = module.networking.vpc_id
  private_subnet_ids         = module.networking.private_subnet_ids
  vpc_link_security_group_id = aws_security_group.vpc_link.id
  services = {
    for name, service in local.service_definitions : name => {
      port              = service.port
      path_prefix       = service.path_prefix
      priority          = service.priority
      health_check_path = service.health_check_path
    }
  }
}

module "databases" {
  for_each = local.database_configs
  source   = "../../modules/database"

  identifier      = "${var.project_name}-${each.key}-${var.environment}"
  database_name   = each.value.database_name
  master_username = each.value.master_username
  master_password = local.database_passwords[each.key]

  instance_class          = each.value.instance_class
  allocated_storage       = each.value.allocated_storage
  max_allocated_storage   = each.value.max_allocated_storage
  backup_retention_period = each.value.backup_retention_period
  multi_az                = each.value.multi_az
  deletion_protection     = false
  skip_final_snapshot     = var.disposable_environment
  allow_destroy           = var.disposable_environment

  environment = var.environment

  vpc_id     = module.networking.vpc_id
  subnet_ids = module.networking.private_subnet_ids

  allowed_security_group_ids = concat(
    [module.ecs_services.service_security_group_ids[each.key]],
    var.bastion_instance_profile_name == null ? [] : [module.bastion.security_group_id]
  )
}

resource "aws_secretsmanager_secret" "jwt" {
  name                    = "${var.project_name}-${var.environment}-jwt-secret"
  recovery_window_in_days = 0

  tags = {
    Name        = "${var.project_name}-${var.environment}-jwt-secret"
    Environment = var.environment
  }
}

resource "aws_secretsmanager_secret_version" "jwt" {
  secret_id     = aws_secretsmanager_secret.jwt.id
  secret_string = var.jwt_secret
}

resource "aws_secretsmanager_secret" "database_application" {
  for_each = var.additional_database_configs

  name                    = "${var.project_name}-${each.key}-${var.environment}-application-credentials"
  recovery_window_in_days = 0

  tags = {
    Name        = "${var.project_name}-${each.key}-${var.environment}-application-credentials"
    Environment = var.environment
  }
}

resource "aws_secretsmanager_secret_version" "database_application" {
  for_each = var.additional_database_configs

  secret_id = aws_secretsmanager_secret.database_application[each.key].id
  secret_string = jsonencode({
    username = each.value.application_username
    password = var.additional_database_application_passwords[each.key]
  })
}

variable "invitation_workload" {
  description = "Opt in to private HTTP verification with the pinned Keycloak subject and a dedicated secret ARN."
  type = object({
    allow_private_http = bool
    subject            = string
    client_secret_arn  = string
  })
  default = null

  validation {
    condition     = var.invitation_workload == null || try(var.invitation_workload.allow_private_http == true, false)
    error_message = "The current ALB requires explicit private HTTP consent. Otherwise omit invitation_workload."
  }
}

module "ecs_services" {
  source = "../../modules/ecs-services"

  project_name          = var.project_name
  environment           = var.environment
  aws_region            = var.aws_region
  vpc_id                = module.networking.vpc_id
  vpc_cidr              = module.networking.vpc_cidr
  private_subnet_ids    = module.networking.private_subnet_ids
  alb_security_group_id = module.alb.alb_security_group_id
  target_group_arns     = module.alb.target_group_arns
  database_security_group_ids = {
    for name, database in module.databases : name => database.security_group_id
  }
  service_network = {
    for name, service in local.service_definitions : name => { port = service.port }
  }
  services = local.service_runtime_configs

  public_task_subnets = {
    for name in ["device", "publication"] : name => module.networking.public_subnet_ids
  }

  task_execution_role_arn = var.task_execution_role_arn
  force_delete_ecr        = true
  deploy_ecs              = var.deploy_ecs
  prepare_cluster         = var.prepare_cluster
  image_digests           = var.image_digests
  log_retention_days      = var.ecs_log_retention_days
  private_aws_endpoints = {
    s3_route_table_ids = [module.networking.private_route_table_id]
  }

  identity_oidc_issuer     = var.identity_oidc_public_key == null ? null : local.keycloak_issuer
  identity_oidc_public_key = var.identity_oidc_public_key
  organization_oidc = var.enable_organization_oidc ? {
    issuer            = local.keycloak_issuer
    public_key        = var.identity_oidc_public_key
    identity_base_url = var.invitation_workload == null ? "http://${module.alb.alb_dns_name}" : module.api_gateway.api_endpoint
  } : null
  invitation_workload = var.invitation_workload != null ? {
    issuer            = local.keycloak_issuer
    subject           = var.invitation_workload.subject
    client_secret_arn = var.invitation_workload.client_secret_arn
    internal_origin   = "http://${module.alb.alb_dns_name}"
  } : null

  identity_datasource_url      = "jdbc:postgresql://${module.databases["identity"].endpoint}:${module.databases["identity"].port}/identity_db"
  identity_datasource_username = local.database_configs["identity"].master_username
  identity_db_secret_arn       = module.databases["identity"].secret_arn

  organization_datasource_url      = "jdbc:postgresql://${module.databases["organization"].endpoint}:${module.databases["organization"].port}/organization_db"
  organization_datasource_username = local.database_configs["organization"].master_username
  organization_db_secret_arn       = module.databases["organization"].secret_arn

  jwt_secret_arn               = aws_secretsmanager_secret_version.jwt.secret_arn
  identity_mail_health_enabled = false
  login_notification_webhook = var.enable_n8n && var.enable_n8n_login_notifications ? {
    url               = module.n8n[0].login_webhook_url
    secret_arn        = var.n8n_webhook_key_secret_arn
    security_group_id = module.n8n[0].security_group_id
  } : null
  cors_allowed_origins = local.web_cors_origins
}

moved {
  from = module.n8n
  to   = module.n8n[0]
}

module "n8n" {
  count  = var.enable_n8n ? 1 : 0
  source = "../../modules/n8n"

  vpc_id                    = module.networking.vpc_id
  public_subnet_id          = module.networking.public_subnet_ids[0]
  allowed_ssh_cidr          = var.n8n_admin_cidr
  key_name                  = var.n8n_key_name
  instance_profile_name     = var.n8n_instance_profile_name == null ? null : trimspace(var.n8n_instance_profile_name)
  allocate_elastic_ip       = true
  allow_direct_editor       = var.n8n_allow_direct_editor
  bastion_security_group_id = var.bastion_instance_profile_name == null ? null : module.bastion.security_group_id
  use_bastion               = true
  webhook_access = {
    security_group_id = module.ecs_services.service_security_group_ids["identity"]
  }
}

module "monitoring" {
  count  = var.monitoring_enabled ? 1 : 0
  source = "../../modules/monitoring"

  name                       = "${var.project_name}-${var.environment}-monitoring"
  vpc_id                     = module.networking.vpc_id
  subnet_id                  = module.networking.private_subnet_ids[0]
  instance_profile_name      = var.monitoring_instance_profile_name
  bastion_security_group_id  = var.bastion_instance_profile_name == null ? null : module.bastion.security_group_id
  service_security_group_ids = module.ecs_services.service_security_group_ids
  scrape_targets             = local.monitoring_scrape_targets
  grafana_admin_password     = var.monitoring_grafana_admin_password
}
