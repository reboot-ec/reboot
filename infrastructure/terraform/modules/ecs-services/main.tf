terraform {
  required_version = ">= 1.10.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

resource "aws_ecr_repository" "identity" {
  name                 = "${var.project_name}-${var.environment}-identity-service"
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
    Name        = "${var.project_name}-${var.environment}-identity-service"
    Environment = var.environment
  }
}

resource "aws_ecr_lifecycle_policy" "identity" {
  repository = aws_ecr_repository.identity.name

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

resource "aws_ecr_repository" "organization" {
  name                 = "${var.project_name}-${var.environment}-organization-service"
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
    Name        = "${var.project_name}-${var.environment}-organization-service"
    Environment = var.environment
  }
}

resource "aws_ecr_lifecycle_policy" "organization" {
  repository = aws_ecr_repository.organization.name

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
  count = var.deploy_ecs ? 1 : 0

  depends_on = [data.aws_ecr_image.identity, data.aws_ecr_image.organization]
  name       = "${var.project_name}-${var.environment}-cluster"

  tags = {
    Name        = "${var.project_name}-${var.environment}-cluster"
    Environment = var.environment
  }
}

resource "aws_cloudwatch_log_group" "identity" {
  name              = "/ecs/${var.project_name}-${var.environment}-identity-service"
  retention_in_days = 7

  tags = {
    Environment = var.environment
  }
}

resource "aws_cloudwatch_log_group" "organization" {
  name              = "/ecs/${var.project_name}-${var.environment}-organization-service"
  retention_in_days = 7

  tags = {
    Environment = var.environment
  }
}

resource "aws_security_group" "tasks" {
  name        = "${var.project_name}-${var.environment}-ecs-tasks-sg"
  description = "Security group for REBOOT ECS Fargate tasks."
  vpc_id      = var.vpc_id

  tags = {
    Name        = "${var.project_name}-${var.environment}-ecs-tasks-sg"
    Environment = var.environment
  }
}

resource "aws_vpc_security_group_ingress_rule" "identity_from_alb" {
  security_group_id            = aws_security_group.tasks.id
  referenced_security_group_id = var.alb_security_group_id
  from_port                    = 8081
  to_port                      = 8081
  ip_protocol                  = "tcp"
  description                  = "Allow Identity traffic from the ALB only."
}

resource "aws_security_group" "organization_identity" {
  count       = var.organization_oidc == null ? 0 : 1
  name        = "${var.project_name}-${var.environment}-organization-identity-sg"
  description = "Allow Organization to resolve Identity profiles through the internal ALB."
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "alb_from_organization" {
  count                        = var.organization_oidc == null ? 0 : 1
  security_group_id            = var.alb_security_group_id
  referenced_security_group_id = aws_security_group.organization_identity[0].id
  from_port                    = 80
  to_port                      = 80
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_egress_rule" "organization_to_alb" {
  count                        = var.organization_oidc == null ? 0 : 1
  security_group_id            = aws_security_group.organization_identity[0].id
  referenced_security_group_id = var.alb_security_group_id
  from_port                    = 80
  to_port                      = 80
  ip_protocol                  = "tcp"
}

resource "aws_vpc_security_group_ingress_rule" "organization_from_alb" {
  security_group_id            = aws_security_group.tasks.id
  referenced_security_group_id = var.alb_security_group_id
  from_port                    = 8082
  to_port                      = 8082
  ip_protocol                  = "tcp"
  description                  = "Allow Organization traffic from the ALB only."
}

resource "aws_vpc_security_group_egress_rule" "to_postgresql" {
  security_group_id = aws_security_group.tasks.id
  cidr_ipv4         = var.vpc_cidr
  from_port         = 5432
  to_port           = 5432
  ip_protocol       = "tcp"
  description       = "Allow PostgreSQL connections within the VPC."
}

resource "aws_vpc_security_group_egress_rule" "to_ldap" {
  count             = var.ad_enabled ? 1 : 0
  security_group_id = aws_security_group.tasks.id
  cidr_ipv4         = var.vpc_cidr
  from_port         = 389
  to_port           = 389
  ip_protocol       = "tcp"
  description       = "Allow LDAP connections within the VPC."
}

resource "aws_vpc_security_group_egress_rule" "to_ldaps" {
  count             = var.ad_enabled ? 1 : 0
  security_group_id = aws_security_group.tasks.id
  cidr_ipv4         = var.vpc_cidr
  from_port         = 636
  to_port           = 636
  ip_protocol       = "tcp"
  description       = "Allow LDAPS connections within the VPC."
}

resource "aws_vpc_security_group_egress_rule" "to_aws_services" {
  count             = var.private_aws_endpoints == null ? 1 : 0
  security_group_id = aws_security_group.tasks.id
  cidr_ipv4         = "0.0.0.0/0"
  from_port         = 443
  to_port           = 443
  ip_protocol       = "tcp"
  description       = "Allow HTTPS to ECR, Secrets Manager, CloudWatch, and related AWS endpoints."
}

resource "aws_vpc_security_group_egress_rule" "to_login_webhook" {
  count = var.login_notification_webhook == null ? 0 : 1

  security_group_id            = aws_security_group.tasks.id
  referenced_security_group_id = var.login_notification_webhook.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5678
  to_port                      = 5678
}

resource "aws_ecs_task_definition" "identity" {
  count                    = var.deploy_ecs ? 1 : 0
  family                   = "${var.project_name}-${var.environment}-identity-service"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = "512"
  memory                   = "1024"
  execution_role_arn       = var.task_execution_role_arn
  task_role_arn            = var.task_role_arn

  container_definitions = jsonencode([
    {
      name      = "identity-service"
      image     = "${aws_ecr_repository.identity.repository_url}@${data.aws_ecr_image.identity[0].image_digest}"
      essential = true
      portMappings = [
        {
          containerPort = 8081
          hostPort      = 8081
          protocol      = "tcp"
        }
      ]
      environment = concat([
        { name = "SERVER_PORT", value = "8081" },
        { name = "SPRING_DATASOURCE_URL", value = var.identity_datasource_url },
        { name = "SPRING_DATASOURCE_USERNAME", value = var.identity_datasource_username },
        { name = "MANAGEMENT_HEALTH_MAIL_ENABLED", value = tostring(var.identity_mail_health_enabled) },
        { name = "AD_ENABLED", value = tostring(var.ad_enabled) },
        { name = "AD_LDAP_URL", value = var.ad_ldap_url },
        { name = "AD_BASE_DN", value = var.ad_base_dn },
        { name = "AD_BIND_DN", value = var.ad_bind_dn },
        { name = "CORS_ALLOWED_ORIGINS", value = join(",", var.cors_allowed_origins) }
        ], var.identity_oidc_issuer == null ? [] : [
        { name = "IDENTITY_OIDC_ENABLED", value = "true" },
        { name = "IDENTITY_OIDC_ISSUER", value = var.identity_oidc_issuer },
        {
          name  = "IDENTITY_OIDC_JWK_SET_URI"
          value = var.identity_oidc_public_key == null ? format("%s/protocol/openid-connect/certs", trimsuffix(var.identity_oidc_issuer, "/")) : ""
        },
        {
          name  = "IDENTITY_OIDC_PUBLIC_KEY"
          value = var.identity_oidc_public_key == null ? "" : var.identity_oidc_public_key
        }
        ], var.login_notification_webhook == null ? [] : [
        { name = "N8N_WEBHOOK_ENABLED", value = "true" },
        { name = "N8N_LOGIN_WEBHOOK_URL", value = var.login_notification_webhook.url }
      ])
      secrets = concat([
        {
          name      = "SPRING_DATASOURCE_PASSWORD"
          valueFrom = "${var.identity_db_secret_arn}:password::"
        },
        {
          name      = "JWT_SECRET"
          valueFrom = var.jwt_secret_arn
        }
        ], var.ad_enabled ? [
        {
          name      = "AD_BIND_PASSWORD"
          valueFrom = var.ad_bind_password_secret_arn
        }
        ] : [], var.login_notification_webhook == null ? [] : [
        {
          name      = "N8N_LOGIN_WEBHOOK_KEY"
          valueFrom = var.login_notification_webhook.secret_arn
        }
      ])
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          "awslogs-group"         = aws_cloudwatch_log_group.identity.name
          "awslogs-region"        = var.aws_region
          "awslogs-stream-prefix" = "ecs"
        }
      }
    }
  ])

  tags = {
    Name        = "${var.project_name}-${var.environment}-identity-service"
    Environment = var.environment
  }
}

resource "aws_ecs_task_definition" "organization" {
  count                    = var.deploy_ecs ? 1 : 0
  family                   = "${var.project_name}-${var.environment}-organization-service"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = "512"
  memory                   = "1024"
  execution_role_arn       = var.task_execution_role_arn
  task_role_arn            = var.task_role_arn

  container_definitions = jsonencode([
    {
      name      = "organization-service"
      image     = "${aws_ecr_repository.organization.repository_url}@${data.aws_ecr_image.organization[0].image_digest}"
      essential = true
      portMappings = [
        {
          containerPort = 8082
          hostPort      = 8082
          protocol      = "tcp"
        }
      ]
      environment = concat([
        { name = "SERVER_PORT", value = "8082" },
        { name = "SPRING_DATASOURCE_URL", value = var.organization_datasource_url },
        { name = "SPRING_DATASOURCE_USERNAME", value = var.organization_datasource_username },
        { name = "CORS_ALLOWED_ORIGINS", value = join(",", var.cors_allowed_origins) }
        ], var.organization_oidc == null ? [] : [
        { name = "ORGANIZATION_OIDC_ENABLED", value = "true" },
        { name = "ORGANIZATION_OIDC_ISSUER", value = var.organization_oidc.issuer },
        { name = "ORGANIZATION_OIDC_PUBLIC_KEY", value = var.organization_oidc.public_key },
        { name = "ORGANIZATION_IDENTITY_BASE_URL", value = var.organization_oidc.identity_base_url }
      ])
      secrets = [
        {
          name      = "SPRING_DATASOURCE_PASSWORD"
          valueFrom = "${var.organization_db_secret_arn}:password::"
        },
        {
          name      = "JWT_SECRET"
          valueFrom = var.jwt_secret_arn
        }
      ]
      logConfiguration = {
        logDriver = "awslogs"
        options = {
          "awslogs-group"         = aws_cloudwatch_log_group.organization.name
          "awslogs-region"        = var.aws_region
          "awslogs-stream-prefix" = "ecs"
        }
      }
    }
  ])

  tags = {
    Name        = "${var.project_name}-${var.environment}-organization-service"
    Environment = var.environment
  }
}

resource "aws_ecs_service" "identity" {
  count                             = var.deploy_ecs ? 1 : 0
  name                              = "${var.project_name}-${var.environment}-identity-service"
  cluster                           = aws_ecs_cluster.main[0].id
  task_definition                   = aws_ecs_task_definition.identity[0].arn
  launch_type                       = "FARGATE"
  desired_count                     = var.desired_count
  platform_version                  = "1.4.0"
  health_check_grace_period_seconds = 90

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  depends_on = [
    aws_vpc_endpoint.interface,
    aws_vpc_endpoint.s3,
    aws_vpc_security_group_ingress_rule.endpoints_from_tasks,
    aws_vpc_security_group_egress_rule.tasks_to_endpoints,
    aws_vpc_security_group_egress_rule.tasks_to_s3,
    aws_vpc_security_group_egress_rule.alb_to_tasks,
    aws_vpc_security_group_ingress_rule.identity_from_alb,
    aws_vpc_security_group_ingress_rule.organization_from_alb,
    aws_vpc_security_group_egress_rule.to_postgresql,
    aws_vpc_security_group_egress_rule.to_login_webhook,
  ]

  network_configuration {
    subnets          = var.private_subnet_ids
    security_groups  = [aws_security_group.tasks.id]
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = var.identity_target_group_arn
    container_name   = "identity-service"
    container_port   = 8081
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-identity-service"
    Environment = var.environment
  }
}

resource "aws_ecs_service" "organization" {
  count                             = var.deploy_ecs ? 1 : 0
  name                              = "${var.project_name}-${var.environment}-organization-service"
  cluster                           = aws_ecs_cluster.main[0].id
  task_definition                   = aws_ecs_task_definition.organization[0].arn
  launch_type                       = "FARGATE"
  desired_count                     = var.desired_count
  platform_version                  = "1.4.0"
  health_check_grace_period_seconds = 90

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  depends_on = [
    aws_vpc_endpoint.interface,
    aws_vpc_endpoint.s3,
    aws_vpc_security_group_ingress_rule.endpoints_from_tasks,
    aws_vpc_security_group_egress_rule.tasks_to_endpoints,
    aws_vpc_security_group_egress_rule.tasks_to_s3,
    aws_vpc_security_group_egress_rule.alb_to_tasks,
    aws_vpc_security_group_ingress_rule.identity_from_alb,
    aws_vpc_security_group_ingress_rule.organization_from_alb,
    aws_vpc_security_group_egress_rule.to_postgresql,
    aws_vpc_security_group_ingress_rule.alb_from_organization,
    aws_vpc_security_group_egress_rule.organization_to_alb,
  ]

  network_configuration {
    subnets          = var.private_subnet_ids
    security_groups  = concat([aws_security_group.tasks.id], aws_security_group.organization_identity[*].id)
    assign_public_ip = false
  }

  load_balancer {
    target_group_arn = var.organization_target_group_arn
    container_name   = "organization-service"
    container_port   = 8082
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-organization-service"
    Environment = var.environment
  }
}

moved {
  from = aws_vpc_security_group_egress_rule.to_ldap
  to   = aws_vpc_security_group_egress_rule.to_ldap[0]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_ldaps
  to   = aws_vpc_security_group_egress_rule.to_ldaps[0]
}

moved {
  from = aws_vpc_security_group_egress_rule.to_aws_services
  to   = aws_vpc_security_group_egress_rule.to_aws_services[0]
}
