output "instance_id" { value = aws_instance.monitoring.id }
output "security_group_id" { value = aws_security_group.monitoring.id }
output "grafana_secret_arn" { value = aws_secretsmanager_secret.grafana.arn }
