terraform {
  required_providers {
    random = {
      source  = "hashicorp/random"
      version = "~> 3.7"
    }
  }
}

variable "config" {
  type = object({
    name                        = string
    environment                 = string
    region                      = string
    vpc_id                      = string
    subnet_ids                  = list(string)
    deploy_ecs                  = bool
    cluster                     = string
    execution_role_arn          = string
    image_tag                   = string
    alb_arn                     = string
    alb_listener_arn            = string
    alb_security_group_id       = string
    bastion_security_group_id   = string
    endpoints_security_group_id = string
    s3_prefix_list_id           = string
    public_url                  = string
    bootstrap_secret_arn        = string
    disposable                  = bool
    repository_name             = string
    repository_url              = string
  })
}

variable "database_password" {
  type      = string
  sensitive = true
}

resource "random_password" "database" {
  count   = var.database_password == null ? 1 : 0
  length  = 32
  special = false
}

resource "random_password" "bootstrap" {
  count   = var.config.bootstrap_secret_arn == null ? 1 : 0
  length  = 32
  special = false
}

resource "aws_secretsmanager_secret" "bootstrap" {
  count                   = var.config.bootstrap_secret_arn == null ? 1 : 0
  name                    = "${var.config.name}-bootstrap-admin"
  recovery_window_in_days = var.config.disposable ? 0 : 7
}

resource "aws_secretsmanager_secret_version" "bootstrap" {
  count         = length(aws_secretsmanager_secret.bootstrap)
  secret_id     = aws_secretsmanager_secret.bootstrap[0].id
  secret_string = random_password.bootstrap[0].result
}

locals {
  bootstrap_secret_arn = var.config.bootstrap_secret_arn == null ? aws_secretsmanager_secret_version.bootstrap[0].secret_arn : var.config.bootstrap_secret_arn
}

data "aws_ecr_image" "keycloak" {
  count           = var.config.deploy_ecs ? 1 : 0
  repository_name = var.config.repository_name
  image_tag       = var.config.image_tag
}

resource "aws_security_group" "keycloak" {
  name   = "${var.config.name}-sg"
  vpc_id = var.config.vpc_id
}

module "database" {
  source = "../database"

  identifier      = var.config.name
  database_name   = "keycloak"
  master_username = "keycloak"
  master_password = var.database_password == null ? random_password.database[0].result : var.database_password
  environment     = var.config.environment
  instance_class  = "db.t4g.small"

  allocated_storage              = 20
  max_allocated_storage          = 40
  backup_retention_period        = 7
  multi_az                       = false
  deletion_protection            = !var.config.disposable
  skip_final_snapshot            = var.config.disposable
  allow_destroy                  = var.config.disposable
  secret_recovery_window_in_days = var.config.disposable ? 0 : 7
  vpc_id                         = var.config.vpc_id
  subnet_ids                     = var.config.subnet_ids
  allowed_security_group_ids     = [aws_security_group.keycloak.id]
}

resource "aws_vpc_security_group_ingress_rule" "from_alb" {
  for_each                     = toset(["8080", "9000"])
  security_group_id            = aws_security_group.keycloak.id
  referenced_security_group_id = var.config.alb_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.key)
  to_port                      = tonumber(each.key)
}

resource "aws_vpc_security_group_egress_rule" "alb_to_keycloak" {
  for_each                     = toset(["8080", "9000"])
  security_group_id            = var.config.alb_security_group_id
  referenced_security_group_id = aws_security_group.keycloak.id
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.key)
  to_port                      = tonumber(each.key)
}

resource "aws_vpc_security_group_ingress_rule" "admin_from_bastion" {
  security_group_id            = var.config.alb_security_group_id
  referenced_security_group_id = var.config.bastion_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 8080
  to_port                      = 8080
}

resource "aws_vpc_security_group_egress_rule" "admin_from_bastion" {
  security_group_id            = var.config.bastion_security_group_id
  referenced_security_group_id = var.config.alb_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 8080
  to_port                      = 8080
}

resource "aws_vpc_security_group_egress_rule" "database" {
  security_group_id            = aws_security_group.keycloak.id
  referenced_security_group_id = module.database.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

resource "aws_vpc_security_group_egress_rule" "endpoints" {
  security_group_id            = aws_security_group.keycloak.id
  referenced_security_group_id = var.config.endpoints_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_ingress_rule" "endpoints" {
  security_group_id            = var.config.endpoints_security_group_id
  referenced_security_group_id = aws_security_group.keycloak.id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_egress_rule" "s3" {
  security_group_id = aws_security_group.keycloak.id
  prefix_list_id    = var.config.s3_prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

resource "aws_lb_target_group" "keycloak" {
  name        = substr(var.config.name, 0, 32)
  target_type = "ip"
  vpc_id      = var.config.vpc_id
  protocol    = "HTTP"
  port        = 8080

  health_check {
    path = "/health/ready"
    port = "9000"
  }
}

resource "aws_lb_listener_rule" "public_oidc" {
  listener_arn = var.config.alb_listener_arn
  priority     = 60

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.keycloak.arn
  }

  condition {
    path_pattern {
      values = ["/realms/reboot", "/realms/reboot/*", "/resources/*"]
    }
  }
}

resource "aws_lb_listener" "admin" {
  load_balancer_arn = var.config.alb_arn
  port              = 8080
  protocol          = "HTTP"

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.keycloak.arn
  }
}

resource "aws_cloudwatch_log_group" "keycloak" {
  name              = "/ecs/${var.config.name}"
  retention_in_days = 14
}

resource "aws_ecs_task_definition" "keycloak" {
  count                    = var.config.deploy_ecs ? 1 : 0
  family                   = var.config.name
  network_mode             = "awsvpc"
  requires_compatibilities = ["FARGATE"]
  cpu                      = 1024
  memory                   = 2048
  execution_role_arn       = var.config.execution_role_arn

  container_definitions = jsonencode([{
    name      = "keycloak"
    image     = "${var.config.repository_url}@${data.aws_ecr_image.keycloak[0].image_digest}"
    essential = true
    command   = ["start", "--import-realm"]
    portMappings = [
      { containerPort = 8080 },
      { containerPort = 9000 },
    ]
    environment = [
      { name = "KC_DB", value = "postgres" },
      { name = "KC_DB_URL", value = "jdbc:postgresql://${module.database.endpoint}:${module.database.port}/keycloak?sslmode=require" },
      { name = "KC_DB_USERNAME", value = "keycloak" },
      { name = "KC_HOSTNAME", value = var.config.public_url },
      { name = "KC_HOSTNAME_ADMIN", value = "http://localhost:18080" },
      { name = "KC_HTTP_ENABLED", value = "true" },
      { name = "KC_PROXY_HEADERS", value = "forwarded" },
      { name = "KC_HEALTH_ENABLED", value = "true" },
      { name = "KC_BOOTSTRAP_ADMIN_USERNAME", value = "bootstrap-admin" },
    ]
    secrets = [
      { name = "KC_DB_PASSWORD", valueFrom = "${module.database.secret_arn}:password::" },
      { name = "KC_BOOTSTRAP_ADMIN_PASSWORD", valueFrom = local.bootstrap_secret_arn },
    ]
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.keycloak.name
        awslogs-region        = var.config.region
        awslogs-stream-prefix = "ecs"
      }
    }
  }])
}

resource "aws_ecs_service" "keycloak" {
  count                             = var.config.deploy_ecs ? 1 : 0
  name                              = var.config.name
  cluster                           = var.config.cluster
  task_definition                   = aws_ecs_task_definition.keycloak[0].arn
  launch_type                       = "FARGATE"
  desired_count                     = 1
  health_check_grace_period_seconds = 180

  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  network_configuration {
    subnets         = var.config.subnet_ids
    security_groups = [aws_security_group.keycloak.id]
  }

  load_balancer {
    target_group_arn = aws_lb_target_group.keycloak.arn
    container_name   = "keycloak"
    container_port   = 8080
  }

  depends_on = [
    aws_lb_listener.admin,
    aws_lb_listener_rule.public_oidc,
    aws_vpc_security_group_ingress_rule.from_alb,
    aws_vpc_security_group_egress_rule.alb_to_keycloak,
    aws_vpc_security_group_ingress_rule.endpoints,
    aws_vpc_security_group_egress_rule.endpoints,
    aws_vpc_security_group_egress_rule.database,
    aws_vpc_security_group_egress_rule.s3,
  ]
}

output "service_name" {
  value = one(aws_ecs_service.keycloak[*].name)
}

output "bootstrap_secret_arn" {
  description = "ARN of the secret used to bootstrap the Keycloak administrator."
  value       = local.bootstrap_secret_arn
}
