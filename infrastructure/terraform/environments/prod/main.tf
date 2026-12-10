locals {
  secret_recovery_window_in_days = var.disposable_environment ? 0 : 7
}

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

resource "aws_security_group" "vpc_link" {
  name   = "${var.project_name}-${var.environment}-vpc-link-sg"
  vpc_id = module.networking.vpc_id
}

module "api_gateway" {
  source                     = "../../modules/api-gateway"
  project_name               = var.project_name
  environment                = var.environment
  private_subnet_ids         = module.networking.private_subnet_ids
  vpc_link_security_group_id = aws_security_group.vpc_link.id
  alb_security_group_id      = module.alb.alb_security_group_id
  alb_listener_arn           = module.alb.http_listener_arn
  enable_keycloak            = var.enable_keycloak
  allow_origins              = local.web_cors_origins
}

module "alb" {
  source = "../../modules/alb"

  project_name               = var.project_name
  environment                = var.environment
  vpc_id                     = module.networking.vpc_id
  vpc_cidr                   = module.networking.vpc_cidr
  private_subnet_ids         = module.networking.private_subnet_ids
  vpc_link_security_group_id = aws_security_group.vpc_link.id
}

module "identity_database" {
  source = "../../modules/database"

  identifier      = "${var.project_name}-identity-${var.environment}"
  database_name   = "identity_db"
  master_username = "identity_admin"
  master_password = var.identity_db_password

  instance_class                 = var.db_instance_class
  allocated_storage              = var.db_allocated_storage
  max_allocated_storage          = var.db_max_allocated_storage
  backup_retention_period        = var.backup_retention_period
  multi_az                       = var.multi_az
  deletion_protection            = !var.disposable_environment
  skip_final_snapshot            = var.disposable_environment
  secret_recovery_window_in_days = local.secret_recovery_window_in_days

  environment = var.environment

  vpc_id     = module.networking.vpc_id
  subnet_ids = module.networking.private_subnet_ids

  allowed_security_group_ids = concat(
    [module.ecs_services.ecs_tasks_security_group_id],
    var.bastion_instance_profile_name == null ? [] : [module.bastion.security_group_id]
  )
}

# ORGANIZATION DATABASE

module "organization_database" {
  source = "../../modules/database"

  identifier      = "${var.project_name}-organization-${var.environment}"
  database_name   = "organization_db"
  master_username = "organization_admin"
  master_password = var.organization_db_password

  instance_class                 = var.db_instance_class
  allocated_storage              = var.db_allocated_storage
  max_allocated_storage          = var.db_max_allocated_storage
  backup_retention_period        = var.backup_retention_period
  multi_az                       = var.multi_az
  deletion_protection            = !var.disposable_environment
  skip_final_snapshot            = var.disposable_environment
  secret_recovery_window_in_days = local.secret_recovery_window_in_days

  environment = var.environment

  vpc_id     = module.networking.vpc_id
  subnet_ids = module.networking.private_subnet_ids

  allowed_security_group_ids = concat(
    [module.ecs_services.ecs_tasks_security_group_id],
    var.bastion_instance_profile_name == null ? [] : [module.bastion.security_group_id]
  )
}

resource "aws_secretsmanager_secret" "jwt" {
  name                    = "${var.project_name}-${var.environment}-jwt-secret"
  recovery_window_in_days = local.secret_recovery_window_in_days

  tags = {
    Name        = "${var.project_name}-${var.environment}-jwt-secret"
    Environment = var.environment
  }
}

resource "aws_secretsmanager_secret_version" "jwt" {
  secret_id     = aws_secretsmanager_secret.jwt.id
  secret_string = var.jwt_secret
}

module "ecs_services" {
  source = "../../modules/ecs-services"

  project_name                  = var.project_name
  environment                   = var.environment
  aws_region                    = var.aws_region
  vpc_id                        = module.networking.vpc_id
  vpc_cidr                      = module.networking.vpc_cidr
  private_subnet_ids            = module.networking.private_subnet_ids
  alb_security_group_id         = module.alb.alb_security_group_id
  identity_target_group_arn     = module.alb.identity_target_group_arn
  organization_target_group_arn = module.alb.organization_target_group_arn

  task_execution_role_arn = var.task_execution_role_arn
  force_delete_ecr        = var.disposable_environment
  desired_count           = var.ecs_desired_count
  deploy_ecs              = var.deploy_ecs
  private_aws_endpoints = {
    s3_route_table_ids = [module.networking.private_route_table_id]
  }

  identity_image_tag       = var.identity_image_tag
  organization_image_tag   = var.organization_image_tag
  identity_oidc_issuer     = local.keycloak_issuer
  identity_oidc_public_key = var.identity_oidc_public_key
  organization_oidc = var.enable_organization_oidc ? {
    issuer            = local.keycloak_issuer
    public_key        = var.identity_oidc_public_key
    identity_base_url = "http://${module.alb.alb_dns_name}"
  } : null

  identity_datasource_url      = "jdbc:postgresql://${module.identity_database.endpoint}:${module.identity_database.port}/identity_db"
  identity_datasource_username = "identity_admin"
  identity_db_secret_arn       = module.identity_database.secret_arn

  organization_datasource_url      = "jdbc:postgresql://${module.organization_database.endpoint}:${module.organization_database.port}/organization_db"
  organization_datasource_username = "organization_admin"
  organization_db_secret_arn       = module.organization_database.secret_arn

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
  instance_profile_name     = var.n8n_instance_profile_name
  allocate_elastic_ip       = true
  allow_direct_editor       = var.n8n_allow_direct_editor
  bastion_security_group_id = var.bastion_instance_profile_name == null ? null : module.bastion.security_group_id
  use_bastion               = var.bastion_instance_profile_name != null
  webhook_access = {
    security_group_id = module.ecs_services.ecs_tasks_security_group_id
  }
}
