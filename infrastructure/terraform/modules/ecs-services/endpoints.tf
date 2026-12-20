resource "aws_security_group" "endpoints" {
  count = var.private_aws_endpoints == null ? 0 : 1

  name        = "${var.project_name}-${var.environment}-endpoints-sg"
  description = "Allow ECS tasks to access the private AWS endpoints."
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "endpoints_from_services" {
  for_each = var.private_aws_endpoints == null ? {} : var.service_network

  security_group_id            = aws_security_group.endpoints[0].id
  referenced_security_group_id = aws_security_group.tasks[each.key].id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_endpoint" "interface" {
  for_each = toset(var.private_aws_endpoints == null ? [] : ["secretsmanager", "ecr.api", "ecr.dkr", "logs"])

  vpc_id              = var.vpc_id
  service_name        = "com.amazonaws.${var.aws_region}.${each.key}"
  vpc_endpoint_type   = "Interface"
  private_dns_enabled = true
  subnet_ids          = var.private_subnet_ids
  security_group_ids  = [aws_security_group.endpoints[0].id]

  tags = {
    Name = "${var.project_name}-${var.environment}-${each.key}"
  }
}

resource "aws_vpc_endpoint" "s3" {
  count = var.private_aws_endpoints == null ? 0 : 1

  vpc_id            = var.vpc_id
  service_name      = "com.amazonaws.${var.aws_region}.s3"
  vpc_endpoint_type = "Gateway"
  route_table_ids   = var.private_aws_endpoints.s3_route_table_ids
}

resource "aws_vpc_security_group_egress_rule" "services_to_endpoints" {
  for_each = var.private_aws_endpoints == null ? {} : var.service_network

  security_group_id            = aws_security_group.tasks[each.key].id
  referenced_security_group_id = aws_security_group.endpoints[0].id
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
}

resource "aws_vpc_security_group_egress_rule" "services_to_s3" {
  for_each = var.private_aws_endpoints == null ? {} : var.service_network

  security_group_id = aws_security_group.tasks[each.key].id
  prefix_list_id    = aws_vpc_endpoint.s3[0].prefix_list_id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

moved {
  from = aws_vpc_security_group_ingress_rule.endpoints_from_tasks[0]
  to   = aws_vpc_security_group_ingress_rule.endpoints_from_services["identity"]
}

moved {
  from = aws_vpc_security_group_egress_rule.tasks_to_endpoints[0]
  to   = aws_vpc_security_group_egress_rule.services_to_endpoints["identity"]
}

moved {
  from = aws_vpc_security_group_egress_rule.tasks_to_s3[0]
  to   = aws_vpc_security_group_egress_rule.services_to_s3["identity"]
}
