terraform {
  required_version = ">= 1.10.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

resource "aws_vpc_security_group_egress_rule" "vpc_link_to_alb" {
  security_group_id            = var.vpc_link_security_group_id
  referenced_security_group_id = var.alb_security_group_id
  from_port                    = 80
  to_port                      = 80
  ip_protocol                  = "tcp"
  description                  = "Allow HTTP traffic to the internal ALB."
}

resource "aws_apigatewayv2_vpc_link" "main" {
  name               = "${var.project_name}-${var.environment}-vpc-link"
  subnet_ids         = var.private_subnet_ids
  security_group_ids = [var.vpc_link_security_group_id]

  depends_on = [aws_vpc_security_group_egress_rule.vpc_link_to_alb]

  tags = {
    Name        = "${var.project_name}-${var.environment}-vpc-link"
    Environment = var.environment
  }
}

resource "aws_apigatewayv2_api" "http" {
  name          = "${var.project_name}-${var.environment}-http-api"
  protocol_type = "HTTP"

  cors_configuration {
    # API Gateway rejects the opaque Origin sent by file:// clients.
    allow_origins = [for origin in var.allow_origins : origin if origin != "null"]
    allow_methods = ["GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"]
    allow_headers = [
      "Authorization",
      "Content-Type",
      "X-Request-Id",
      "Idempotency-Key"
    ]
    expose_headers = ["X-Request-Id"]
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-http-api"
    Environment = var.environment
  }
}

resource "aws_apigatewayv2_integration" "alb" {
  api_id                 = aws_apigatewayv2_api.http.id
  integration_type       = "HTTP_PROXY"
  integration_method     = "ANY"
  integration_uri        = var.alb_listener_arn
  connection_type        = "VPC_LINK"
  connection_id          = aws_apigatewayv2_vpc_link.main.id
  payload_format_version = "1.0"
  request_parameters = {
    "overwrite:path" = "$request.path"
  }
}

variable "enable_keycloak" {
  type    = bool
  default = false
}

resource "aws_apigatewayv2_route" "keycloak" {
  for_each = toset(var.enable_keycloak ? [
    "GET /realms/reboot",
    "ANY /realms/reboot/{proxy+}",
    "GET /resources/{proxy+}",
  ] : [])

  api_id    = aws_apigatewayv2_api.http.id
  route_key = each.key
  target    = "integrations/${aws_apigatewayv2_integration.alb.id}"
}

resource "aws_apigatewayv2_route" "account_category" {
  count = contains(keys(var.service_routes), "identity") ? 1 : 0

  api_id    = aws_apigatewayv2_api.http.id
  route_key = "POST /api/v1/me/account-category"
  target    = "integrations/${aws_apigatewayv2_integration.alb.id}"
}

resource "aws_apigatewayv2_route" "service_root" {
  for_each = var.service_routes

  api_id    = aws_apigatewayv2_api.http.id
  route_key = "ANY ${each.value}"
  target    = "integrations/${aws_apigatewayv2_integration.alb.id}"
}

resource "aws_apigatewayv2_route" "service_proxy" {
  for_each = var.service_routes

  api_id    = aws_apigatewayv2_api.http.id
  route_key = "ANY ${trimsuffix(each.value, "/")}/{proxy+}"
  target    = "integrations/${aws_apigatewayv2_integration.alb.id}"
}

moved {
  from = aws_apigatewayv2_route.identity
  to   = aws_apigatewayv2_route.service_root["identity"]
}

moved {
  from = aws_apigatewayv2_route.identity_proxy
  to   = aws_apigatewayv2_route.service_proxy["identity"]
}

moved {
  from = aws_apigatewayv2_route.organizations
  to   = aws_apigatewayv2_route.service_root["organization"]
}

moved {
  from = aws_apigatewayv2_route.organizations_proxy
  to   = aws_apigatewayv2_route.service_proxy["organization"]
}

resource "aws_cloudwatch_log_group" "api_access" {
  name              = "/aws/apigateway/${var.project_name}-${var.environment}-http-api"
  retention_in_days = 7

  tags = {
    Name        = "${var.project_name}-${var.environment}-api-access-logs"
    Environment = var.environment
  }
}

variable "enable_access_logs" {
  type     = bool
  default  = true
  nullable = false
}

resource "aws_apigatewayv2_stage" "default" {
  api_id      = aws_apigatewayv2_api.http.id
  name        = "$default"
  auto_deploy = true

  depends_on = [
    aws_apigatewayv2_route.service_root,
    aws_apigatewayv2_route.service_proxy,
    aws_apigatewayv2_route.keycloak
  ]

  dynamic "access_log_settings" {
    for_each = var.environment == "qa" && !var.enable_access_logs ? [] : [true]
    content {
      destination_arn = aws_cloudwatch_log_group.api_access.arn
      format = jsonencode({
        requestId      = "$context.requestId"
        sourceIp       = "$context.identity.sourceIp"
        requestTime    = "$context.requestTime"
        httpMethod     = "$context.httpMethod"
        routeKey       = "$context.routeKey"
        status         = "$context.status"
        protocol       = "$context.protocol"
        responseLength = "$context.responseLength"
      })
    }
  }

  tags = {
    Name        = "${var.project_name}-${var.environment}-default-stage"
    Environment = var.environment
  }
}
