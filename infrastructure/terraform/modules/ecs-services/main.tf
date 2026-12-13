terraform {
  required_version = ">= 1.10.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

locals {
  deployable_services = var.deploy_ecs ? {
    for name, service in var.services : name => service if service.enabled && service.image_ready
  } : {}

  service_environments = {
    for name, service in var.services : name => merge(
      service.environment,
      name == "identity" ? merge({
        SERVER_PORT                    = tostring(service.port)
        SPRING_DATASOURCE_URL          = var.identity_datasource_url
        SPRING_DATASOURCE_USERNAME     = var.identity_datasource_username
        MANAGEMENT_HEALTH_MAIL_ENABLED = tostring(var.identity_mail_health_enabled)
        AD_ENABLED                     = tostring(var.ad_enabled)
        AD_LDAP_URL                    = var.ad_ldap_url
        AD_BASE_DN                     = var.ad_base_dn
        AD_BIND_DN                     = var.ad_bind_dn
        CORS_ALLOWED_ORIGINS           = join(",", var.cors_allowed_origins)
        }, var.identity_oidc_issuer == null ? {} : {
        IDENTITY_OIDC_ENABLED     = "true"
        IDENTITY_OIDC_ISSUER      = var.identity_oidc_issuer
        IDENTITY_OIDC_JWK_SET_URI = var.identity_oidc_public_key == null ? format("%s/protocol/openid-connect/certs", trimsuffix(var.identity_oidc_issuer, "/")) : ""
        IDENTITY_OIDC_PUBLIC_KEY  = var.identity_oidc_public_key == null ? "" : var.identity_oidc_public_key
        }, var.login_notification_webhook == null ? {} : {
        N8N_WEBHOOK_ENABLED   = "true"
        N8N_LOGIN_WEBHOOK_URL = var.login_notification_webhook.url
        }) : name == "organization" ? merge({
        SERVER_PORT                = tostring(service.port)
        SPRING_DATASOURCE_URL      = var.organization_datasource_url
        SPRING_DATASOURCE_USERNAME = var.organization_datasource_username
        CORS_ALLOWED_ORIGINS       = join(",", var.cors_allowed_origins)
        }, var.organization_oidc == null ? {} : {
        ORGANIZATION_OIDC_ENABLED      = "true"
        ORGANIZATION_OIDC_ISSUER       = var.organization_oidc.issuer
        ORGANIZATION_OIDC_PUBLIC_KEY   = var.organization_oidc.public_key
        ORGANIZATION_IDENTITY_BASE_URL = var.organization_oidc.identity_base_url
      }) : {}
    )
  }

  service_secrets = {
    for name, service in var.services : name => merge(
      service.secrets,
      name == "identity" ? merge({
        SPRING_DATASOURCE_PASSWORD = "${var.identity_db_secret_arn}:password::"
        JWT_SECRET                 = var.jwt_secret_arn
        }, var.ad_enabled ? {
        AD_BIND_PASSWORD = var.ad_bind_password_secret_arn
        } : {}, var.login_notification_webhook == null ? {} : {
        N8N_LOGIN_WEBHOOK_KEY = var.login_notification_webhook.secret_arn
        }) : name == "organization" ? {
        SPRING_DATASOURCE_PASSWORD = "${var.organization_db_secret_arn}:password::"
        JWT_SECRET                 = var.jwt_secret_arn
      } : {}
    )
  }
}

resource "aws_ecr_repository" "service" {
  for_each = var.services

  name                 = "${var.project_name}-${var.environment}-${each.key}-service"
  image_tag_mutability = "MUTABLE_WITH_EXCLUSION"
  force_delete         = var.force_delete_ecr

  image_tag_mutability_exclusion_filter {
    filter      = "${var.environment}-*"
    filter_type = "WILDCARD"
  }

  image_scanning_configuration {
    scan_on_push = true
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-${each.key}-service"
    Environment = var.environment
  }
}

resource "aws_ecr_lifecycle_policy" "service" {
  for_each = aws_ecr_repository.service

  repository = each.value.name

  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Retain the 15 most recent versioned and environment-tagged images."
        selection = {
          tagStatus     = "tagged"
          tagPrefixList = ["v", "qa", "prod", "latest"]
          countType     = "imageCountMoreThan"
          countNumber   = 15
        }
        action = {
          type = "expire"
        }
      },
      {
        rulePriority = 2
        description  = "Expire untagged images older than 3 days."
        selection = {
          tagStatus   = "untagged"
          countType   = "sinceImagePushed"
          countUnit   = "days"
          countNumber = 3
        }
        action = {
          type = "expire"
        }
      }
    ]
  })
}

resource "aws_ecs_cluster" "main" {
  count = var.deploy_ecs || var.prepare_cluster ? 1 : 0

  depends_on = [data.aws_ecr_image.service]
  name       = "${var.project_name}-${var.environment}-cluster"

  tags = {
    Name        = "${var.project_name}-${var.environment}-cluster"
    Environment = var.environment
  }
}

resource "aws_cloudwatch_log_group" "service" {
  for_each = var.services

  name              = "/ecs/${var.project_name}-${var.environment}-${each.key}-service"
  retention_in_days = var.log_retention_days

  tags = {
    Environment = var.environment
  }
}

resource "aws_security_group" "tasks" {
  for_each = var.service_network

  name        = each.key == "identity" ? "${var.project_name}-${var.environment}-ecs-tasks-sg" : "${var.project_name}-${var.environment}-${each.key}-tasks-sg"
  description = "Security group for the ${each.key} ECS service."
  vpc_id      = var.vpc_id
  egress      = []

  tags = {
    Name        = each.key == "identity" ? "${var.project_name}-${var.environment}-ecs-tasks-sg" : "${var.project_name}-${var.environment}-${each.key}-tasks-sg"
    Environment = var.environment
  }
}

resource "aws_vpc_security_group_ingress_rule" "service_from_alb" {
  for_each = var.service_network

  security_group_id            = aws_security_group.tasks[each.key].id
  referenced_security_group_id = var.alb_security_group_id
  from_port                    = each.value.port
  to_port                      = each.value.port
  ip_protocol                  = "tcp"
  description                  = "Allow ${each.key} traffic from the ALB only."
}

resource "aws_security_group" "organization_identity" {
  count = var.organization_oidc == null ? 0 : 1

  name        = "${var.project_name}-${var.environment}-organization-identity-sg"
  description = "Allow Organization to resolve Identity profiles through the internal ALB."
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_organization" {
  count = var.organization_oidc == null ? 0 : 1

  security_group_id            = var.alb_security_group_id
  referenced_security_group_id = aws_security_group.organization_identity[0].id
  from_port                    = 80
  to_port                      = 80
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "organization_to_alb" {
  count = var.organization_oidc == null ? 0 : 1

  security_group_id            = aws_security_group.organization_identity[0].id
  referenced_security_group_id = var.alb_security_group_id
  from_port                    = 80
  to_port                      = 80
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "service_to_database" {
  for_each = var.service_network

  security_group_id            = aws_security_group.tasks[each.key].id
  referenced_security_group_id = var.database_security_group_ids[each.key]
  from_port                    = 5432
  to_port                      = 5432
  ip_protocol                  = "tcp"
  description                  = "Allow ${each.key} to reach its database only."
}

resource "aws_vpc_security_group_egress_rule" "to_ldap" {
  for_each = var.ad_enabled ? { identity = var.service_network["identity"] } : {}

  security_group_id = aws_security_group.tasks[each.key].id
  cidr_ipv4         = var.vpc_cidr
  from_port         = 389
  to_port           = 389
  ip_protocol       = "tcp"
  description       = "Allow Identity LDAP connections within the VPC."
}

resource "aws_vpc_security_group_egress_rule" "to_ldaps" {
  for_each = var.ad_enabled ? { identity = var.service_network["identity"] } : {}

  security_group_id = aws_security_group.tasks[each.key].id
  cidr_ipv4         = var.vpc_cidr
  from_port         = 636
  to_port           = 636
  ip_protocol       = "tcp"
  description       = "Allow Identity LDAPS connections within the VPC."
}

resource "aws_vpc_security_group_egress_rule" "to_aws_services" {
  for_each = var.private_aws_endpoints == null ? var.service_network : {}

  security_group_id = aws_security_group.tasks[each.key].id
  cidr_ipv4         = "0.0.0.0/0"
  from_port         = 443
  to_port           = 443
  ip_protocol       = "tcp"
  description       = "Allow HTTPS to required AWS services when private endpoints are disabled."
}

resource "aws_vpc_security_group_egress_rule" "to_login_webhook" {
  count = var.login_notification_webhook == null ? 0 : 1

  security_group_id            = aws_security_group.tasks["identity"].id
  referenced_security_group_id = var.login_notification_webhook.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5678
  to_port                      = 5678
}

resource "aws_vpc_security_group_egress_rule" "alb_to_tasks" {
  for_each = var.service_network

  security_group_id            = var.alb_security_group_id
  referenced_security_group_id = aws_security_group.tasks[each.key].id
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
  description                  = "Allow the ALB to reach ${each.key} only."
}

resource "aws_ecs_task_definition" "service" {
  for_each = local.deployable_services

  lifecycle {
    create_before_destroy = true
  }

  family                   = "${var.project_name}-${var.environment}-${each.key}-service"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = tostring(each.value.cpu)
  memory                   = tostring(each.value.memory)
  execution_role_arn       = var.task_execution_role_arn
  task_role_arn            = var.task_role_arn

  container_definitions = jsonencode([
    {
      name      = each.value.container_name
      image     = "${aws_ecr_repository.service[each.key].repository_url}@${local.service_digests[each.key]}"
      essential = true
      portMappings = [
        {
          containerPort = each.value.port
          hostPort      = each.value.port
          protocol      = "tcp"
        }
      ]
      environment = [
        for name, value in local.service_environments[each.key] : {
          name  = name
          value = value
        }
      ]
      secrets = [
        for name, value in local.service_secrets[each.key] : {
          name      = name
          valueFrom = value
        }
      ]
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          "awslogs-group"         = aws_cloudwatch_log_group.service[each.key].name
          "awslogs-region"        = var.aws_region
          "awslogs-stream-prefix" = "ecs"
        }
      }
    }
  ])

  tags = {
    Name        = "${var.project_name}-${var.environment}-${each.key}-service"
    Environment = var.environment
  }
}

resource "aws_ecs_service" "service" {
  for_each = local.deployable_services

  name                              = "${var.project_name}-${var.environment}-${each.key}-service"
  cluster                           = aws_ecs_cluster.main[0].id
  task_definition                   = aws_ecs_task_definition.service[each.key].arn
  launch_type                       = "FARGATE"
  desired_count                     = each.value.start_stopped ? 0 : each.value.desired_count
  platform_version                  = "1.4.0"
  health_check_grace_period_seconds = 90

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  depends_on = [
    aws_vpc_endpoint.interface,
    aws_vpc_endpoint.s3,
    aws_vpc_security_group_ingress_rule.endpoints_from_services,
    aws_vpc_security_group_egress_rule.services_to_endpoints,
    aws_vpc_security_group_egress_rule.services_to_s3,
    aws_vpc_security_group_egress_rule.alb_to_tasks,
    aws_vpc_security_group_ingress_rule.service_from_alb,
    aws_vpc_security_group_egress_rule.service_to_database,
    aws_vpc_security_group_egress_rule.to_login_webhook,
    aws_vpc_security_group_ingress_rule.alb_from_organization,
    aws_vpc_security_group_egress_rule.organization_to_alb,
  ]

  network_configuration {
    subnets = var.private_subnet_ids
    security_groups = concat(
      [aws_security_group.tasks[each.key].id],
      each.key == "organization" ? aws_security_group.organization_identity[*].id : []
    )
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = var.target_group_arns[each.key]
    container_name   = each.value.container_name
    container_port   = each.value.port
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-${each.key}-service"
    Environment = var.environment
  }
}

moved {
  from = aws_ecr_repository.identity
  to   = aws_ecr_repository.service["identity"]
}

moved {
  from = aws_ecr_repository.organization
  to   = aws_ecr_repository.service["organization"]
}

moved {
  from = aws_ecr_lifecycle_policy.identity
  to   = aws_ecr_lifecycle_policy.service["identity"]
}

moved {
  from = aws_ecr_lifecycle_policy.organization
  to   = aws_ecr_lifecycle_policy.service["organization"]
}

moved {
  from = aws_cloudwatch_log_group.identity
  to   = aws_cloudwatch_log_group.service["identity"]
}

moved {
  from = aws_cloudwatch_log_group.organization
  to   = aws_cloudwatch_log_group.service["organization"]
}

moved {
  from = aws_security_group.tasks
  to   = aws_security_group.tasks["identity"]
}

moved {
  from = aws_vpc_security_group_ingress_rule.identity_from_alb
  to   = aws_vpc_security_group_ingress_rule.service_from_alb["identity"]
}

moved {
  from = aws_vpc_security_group_ingress_rule.organization_from_alb
  to   = aws_vpc_security_group_ingress_rule.service_from_alb["organization"]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_postgresql
  to   = aws_vpc_security_group_egress_rule.service_to_database["identity"]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_ldap
  to   = aws_vpc_security_group_egress_rule.to_ldap[0]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_ldap[0]
  to   = aws_vpc_security_group_egress_rule.to_ldap["identity"]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_ldaps
  to   = aws_vpc_security_group_egress_rule.to_ldaps[0]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_ldaps[0]
  to   = aws_vpc_security_group_egress_rule.to_ldaps["identity"]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_aws_services
  to   = aws_vpc_security_group_egress_rule.to_aws_services[0]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_aws_services[0]
  to   = aws_vpc_security_group_egress_rule.to_aws_services["identity"]
}

moved {
  from = aws_vpc_security_group_egress_rule.alb_to_tasks["8081"]
  to   = aws_vpc_security_group_egress_rule.alb_to_tasks["identity"]
}

moved {
  from = aws_vpc_security_group_egress_rule.alb_to_tasks["8082"]
  to   = aws_vpc_security_group_egress_rule.alb_to_tasks["organization"]
}

moved {
  from = aws_ecs_task_definition.identity
  to   = aws_ecs_task_definition.identity[0]
}

moved {
  from = aws_ecs_task_definition.identity[0]
  to   = aws_ecs_task_definition.service["identity"]
}

moved {
  from = aws_ecs_task_definition.organization
  to   = aws_ecs_task_definition.organization[0]
}

moved {
  from = aws_ecs_task_definition.organization[0]
  to   = aws_ecs_task_definition.service["organization"]
}

moved {
  from = aws_ecs_service.identity
  to   = aws_ecs_service.identity[0]
}

moved {
  from = aws_ecs_service.identity[0]
  to   = aws_ecs_service.service["identity"]
}

moved {
  from = aws_ecs_service.organization
  to   = aws_ecs_service.organization[0]
}

moved {
  from = aws_ecs_service.organization[0]
  to   = aws_ecs_service.service["organization"]
}
