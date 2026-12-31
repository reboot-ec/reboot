variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_id" {
  type = string
}

variable "instance_profile_name" {
  description = "Existing EC2 profile with SSM managed-instance permissions. Null disables the bastion."
  type        = string
  default     = null
}

data "aws_ssm_parameter" "ami" {
  count = var.instance_profile_name == null ? 0 : 1
  name  = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64"
}

resource "aws_security_group" "bastion" {
  count       = var.instance_profile_name == null ? 0 : 1
  name        = "${var.name}-sg"
  description = "Session Manager bastion with no inbound access."
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_egress_rule" "ssm" {
  count             = length(aws_security_group.bastion)
  security_group_id = aws_security_group.bastion[0].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
}

variable "private_routes" {
  description = "Private destinations reachable through Session Manager port forwarding."
  type = map(object({
    security_group_id = string
    port              = number
  }))
}

resource "aws_vpc_security_group_egress_rule" "private" {
  for_each                     = var.instance_profile_name == null ? {} : var.private_routes
  security_group_id            = aws_security_group.bastion[0].id
  referenced_security_group_id = each.value.security_group_id
  ip_protocol                  = "tcp"
  from_port                    = each.value.port
  to_port                      = each.value.port
}

resource "aws_instance" "bastion" {
  count                       = length(aws_security_group.bastion)
  ami                         = data.aws_ssm_parameter.ami[0].value
  instance_type               = "t3.micro"
  subnet_id                   = var.subnet_id
  associate_public_ip_address = true
  iam_instance_profile        = var.instance_profile_name
  vpc_security_group_ids      = [aws_security_group.bastion[0].id]

  metadata_options {
    http_tokens = "required"
  }

  root_block_device {
    encrypted = true
  }

  tags = { Name = var.name }

  lifecycle {
    ignore_changes = [ami, user_data]
  }
}

output "instance_id" {
  value = one(aws_instance.bastion[*].id)
}

output "security_group_id" {
  value = one(aws_security_group.bastion[*].id)
}
