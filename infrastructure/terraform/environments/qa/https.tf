# Public IPv4 for outbound API Gateway requests only. Keep the ALB internal.
resource "aws_vpc_security_group_egress_rule" "api" {
  for_each = toset([for name in ["device", "publication"] : name if var.deploy_ecs && contains(keys(local.service_definitions), name)])

  security_group_id = module.ecs_services.service_security_group_ids[each.key]
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  cidr_ipv4         = "0.0.0.0/0"
}
