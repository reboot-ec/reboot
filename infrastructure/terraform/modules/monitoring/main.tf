data "aws_ssm_parameter" "ami" {
  count = var.ami_id == null ? 1 : 0
  name  = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64"
}

resource "aws_secretsmanager_secret" "grafana" {
  name_prefix             = "${var.name}-grafana-"
  recovery_window_in_days = 7
}

resource "aws_secretsmanager_secret_version" "grafana" {
  secret_id = aws_secretsmanager_secret.grafana.id
  secret_string = jsonencode({
    username = "admin"
    password = var.grafana_admin_password
  })
}

resource "aws_security_group" "monitoring" {
  name   = "${var.name}-sg"
  vpc_id = var.vpc_id

  dynamic "ingress" {
    for_each = var.bastion_security_group_id == null ? [] : [var.bastion_security_group_id]
    content {
      from_port       = 9090
      to_port         = 9090
      protocol        = "tcp"
      security_groups = [ingress.value]
    }
  }

  dynamic "ingress" {
    for_each = var.bastion_security_group_id == null ? [] : [var.bastion_security_group_id]
    content {
      from_port       = 3000
      to_port         = 3000
      protocol        = "tcp"
      security_groups = [ingress.value]
    }
  }

  dynamic "egress" {
    for_each = var.service_security_group_ids
    content {
      protocol                  = "tcp"
      from_port                 = 8081
      to_port                   = 8087
      security_groups = [egress.value]
    }
  }
}

resource "aws_ebs_volume" "data" {
  availability_zone = data.aws_subnet.private.availability_zone
  type              = "gp3"
  size              = var.data_volume_size
  encrypted         = true
  tags              = { Name = "${var.name}-data" }
  lifecycle { prevent_destroy = true }
}

data "aws_subnet" "private" { id = var.subnet_id }

resource "aws_instance" "monitoring" {
  ami                         = var.ami_id == null ? data.aws_ssm_parameter.ami[0].value : var.ami_id
  instance_type               = var.instance_type
  subnet_id                   = var.subnet_id
  iam_instance_profile        = var.instance_profile_name
  vpc_security_group_ids      = [aws_security_group.monitoring.id]
  associate_public_ip_address = false
  user_data = <<-USERDATA
    #!/bin/bash
    set -euo pipefail
    dnf install -y docker
    systemctl enable --now docker
    mkdir -p /var/lib/monitoring
    mount /dev/xvdf /var/lib/monitoring || true
    mkdir -p /var/lib/monitoring/prometheus /var/lib/monitoring/grafana
    cat >/var/lib/monitoring/prometheus.yml <<'CONFIG'
    global:
      scrape_interval: 15s
    scrape_configs:
%{ for name, target in var.scrape_targets ~}
      - job_name: ${name}
        metrics_path: /actuator/prometheus
        static_configs:
          - targets: ["${target}"]
%{ endfor ~}
    CONFIG
    docker volume create prometheus-data || true
    docker volume create grafana-data || true
    docker run -d --restart unless-stopped --name prometheus -p 9090:9090 -v /var/lib/monitoring/prometheus:/prometheus -v /var/lib/monitoring/prometheus.yml:/etc/prometheus/prometheus.yml prom/prometheus --storage.tsdb.retention.time=${var.retention}
    grafana_password=$(aws secretsmanager get-secret-value --secret-id '${aws_secretsmanager_secret.grafana.arn}' --query SecretString --output text | sed -n 's/.*"password":"\([^"]*\)".*/\1/p')
    docker run -d --restart unless-stopped --name grafana -p 3000:3000 -e GF_SECURITY_ADMIN_PASSWORD="$grafana_password" -v /var/lib/monitoring/grafana:/var/lib/grafana grafana/grafana
  USERDATA
  lifecycle { ignore_changes = [ami, user_data] }
}

resource "aws_volume_attachment" "data" {
  device_name  = "/dev/xvdf"
  volume_id    = aws_ebs_volume.data.id
  instance_id  = aws_instance.monitoring.id
}

