locals {
  name = "${var.project_name}-${var.environment}-kafka"
}

data "aws_subnet" "private" {
  id = var.private_subnet_id
}

resource "aws_security_group" "broker" {
  name        = "${local.name}-sg"
  description = "Private Kafka broker"
  vpc_id      = var.vpc_id
}

resource "aws_vpc_security_group_ingress_rule" "from_services" {
  for_each = var.allowed_security_group_ids

  security_group_id            = aws_security_group.broker.id
  referenced_security_group_id = each.value
  ip_protocol                  = "tcp"
  from_port                    = 9092
  to_port                      = 9092
}

resource "aws_vpc_security_group_egress_rule" "to_broker" {
  for_each = var.allowed_security_group_ids

  security_group_id            = each.value
  referenced_security_group_id = aws_security_group.broker.id
  ip_protocol                  = "tcp"
  from_port                    = 9092
  to_port                      = 9092
}

resource "aws_ebs_volume" "data" {
  availability_zone = data.aws_subnet.private.availability_zone
  type              = "gp3"
  size              = var.volume_size
  encrypted         = true

  tags = {
    Name = "${local.name}-data"
  }

  lifecycle {
    prevent_destroy = true
  }
}

variable "bootstrap_al2023" {
  type    = bool
  default = false
}

resource "aws_vpc_security_group_egress_rule" "bootstrap_https" {
  count             = var.bootstrap_al2023 ? 1 : 0
  security_group_id = aws_security_group.broker.id
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  cidr_ipv4         = "0.0.0.0/0"
}

resource "aws_instance" "broker" {
  ami                         = var.ami_id
  instance_type               = var.instance_type
  subnet_id                   = var.private_subnet_id
  associate_public_ip_address = var.bootstrap_al2023
  depends_on                  = [aws_vpc_security_group_egress_rule.bootstrap_https]
  vpc_security_group_ids      = [aws_security_group.broker.id]
  monitoring                  = var.enable_snapshots
  user_data_replace_on_change = true
  user_data = templatefile("${path.module}/bootstrap.sh.tftpl", {
    install_docker = var.bootstrap_al2023
    volume_serial  = replace(aws_ebs_volume.data.id, "-", "")
    topics_script = join("\n", concat(
      [replace(file("${path.module}/create-topics.sh"), "\r\n", "\n")],
      [for topic in var.extra_topics : "kafka-topics --bootstrap-server \"$1\" --create --if-not-exists --topic ${topic} --partitions 1 --replication-factor 1"]
    ))
  })

  metadata_options {
    http_tokens = "required"
  }

  root_block_device {
    volume_type = "gp3"
    encrypted   = true
  }

  tags = {
    Name = local.name
  }

  lifecycle {
    ignore_changes = [ami, user_data]
  }
}

resource "aws_volume_attachment" "data" {
  device_name                    = "/dev/xvdf"
  volume_id                      = aws_ebs_volume.data.id
  instance_id                    = aws_instance.broker.id
  stop_instance_before_detaching = true
}

resource "aws_dlm_lifecycle_policy" "snapshots" {
  count = var.enable_snapshots ? 1 : 0

  description        = "Daily snapshots of ${local.name} data"
  execution_role_arn = var.snapshot_role_arn
  state              = "ENABLED"

  policy_details {
    resource_types = ["VOLUME"]
    target_tags    = aws_ebs_volume.data.tags

    schedule {
      name      = "daily"
      copy_tags = true

      create_rule {
        interval      = 24
        interval_unit = "HOURS"
        times         = ["05:00"]
      }

      retain_rule {
        count = 7
      }
    }
  }
}
