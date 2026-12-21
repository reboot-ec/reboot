terraform {
  required_version = ">= 1.10.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

resource "aws_security_group" "internal_alb" {
  name        = substr("${var.project_name}-${var.environment}-internal-alb-sg", 0, 255)
  description = "Security group for the internal application load balancer."
  vpc_id      = var.vpc_id

  tags = {
    Name        = "${var.project_name}-${var.environment}-internal-alb-sg"
    Environment = var.environment
  }
}

resource "aws_vpc_security_group_ingress_rule" "from_vpc_link" {
  security_group_id            = aws_security_group.internal_alb.id
  referenced_security_group_id = var.public_subnet_ids == null ? var.vpc_link_security_group_id : null
  cidr_ipv4                    = var.public_subnet_ids == null ? null : "0.0.0.0/0"
  from_port                    = 80
  to_port                      = 80
  ip_protocol                  = "tcp"
  description                  = var.public_subnet_ids == null ? "Allow HTTP traffic from the API Gateway VPC Link." : "Allow public HTTP traffic."
}

locals {
  alb_name = substr("${var.project_name}-${var.environment}-${var.public_subnet_ids == null ? "internal" : "public"}-alb", 0, 32)
}

resource "aws_lb" "internal" {
  name               = local.alb_name
  internal           = var.public_subnet_ids == null
  load_balancer_type = "application"
  subnets            = var.public_subnet_ids == null ? var.private_subnet_ids : var.public_subnet_ids
  security_groups    = [aws_security_group.internal_alb.id]

  tags = {
    Name        = local.alb_name
    Environment = var.environment
  }
}

resource "aws_lb_target_group" "service" {
  for_each = var.services

  name        = substr("${var.project_name}-${var.environment}-${each.key}-tg", 0, 32)
  port        = each.value.port
  protocol    = "HTTP"
  vpc_id      = var.vpc_id
  target_type = "ip"

  health_check {
    enabled             = true
    path                = each.value.health_check_path
    protocol            = "HTTP"
    interval            = 15
    timeout             = 5
    healthy_threshold   = 2
    unhealthy_threshold = 3
    matcher             = "200"
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-${each.key}-tg"
    Environment = var.environment
  }
}

resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.internal.arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type = "fixed-response"

    fixed_response {
      content_type = "application/json"
      message_body = "{\"error\":{\"code\":\"ROUTE_NOT_FOUND\",\"message\":\"No matching service route\"}}"
      status_code  = "404"
    }
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-internal-alb-http"
    Environment = var.environment
  }
}

variable "enable_invitation_http" {
  type    = bool
  default = false
}

resource "aws_lb_listener_rule" "invitation_verification" {
  count = var.enable_invitation_http && var.public_subnet_ids == null && contains(keys(var.services), "identity") ? 1 : 0

  listener_arn = aws_lb_listener.http.arn

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.service["identity"].arn
  }

  condition {
    host_header {
      values = [aws_lb.internal.dns_name]
    }
  }
  condition {
    http_request_method {
      values = ["POST"]
    }
  }
  condition {
    path_pattern {
      values = ["/api/v1/internal/invitation-eligibility"]
    }
  }
}

resource "aws_lb_listener_rule" "service" {
  for_each = var.services

  listener_arn = aws_lb_listener.http.arn
  priority     = each.value.priority

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.service[each.key].arn
  }

  condition {
    path_pattern {
      values = concat(
        [each.value.path_prefix, "${trimsuffix(each.value.path_prefix, "/")}/*"],
        each.key == "identity" ? ["/api/v1/me/account-category"] : []
      )
    }
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-${each.key}-route"
    Environment = var.environment
  }
}

moved {
  from = aws_lb_target_group.identity
  to   = aws_lb_target_group.service["identity"]
}

moved {
  from = aws_lb_target_group.organization
  to   = aws_lb_target_group.service["organization"]
}

moved {
  from = aws_lb_listener_rule.identity
  to   = aws_lb_listener_rule.service["identity"]
}

moved {
  from = aws_lb_listener_rule.organizations
  to   = aws_lb_listener_rule.service["organization"]
}
