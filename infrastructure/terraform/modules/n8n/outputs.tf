output "n8n_instance_id" {
  description = "EC2 instance ID for n8n."
  value       = aws_instance.n8n.id
}

output "data_volume_id" {
  description = "Persistent n8n data volume ID."
  value       = local.data_volume.id
}

output "n8n_public_ip" {
  description = "Public IPv4 address for n8n SSH administration."
  value       = var.allocate_elastic_ip ? aws_eip.n8n[0].public_ip : aws_instance.n8n.public_ip
  depends_on  = [aws_eip_association.n8n]
}

output "n8n_url" {
  description = "HTTP URL for the n8n lab instance."
  value       = !var.use_bastion && (var.webhook_access == null || var.allow_direct_editor) ? "http://${var.allocate_elastic_ip ? aws_eip.n8n[0].public_ip : aws_instance.n8n.public_ip}:5678" : "http://localhost:5678"
  depends_on  = [aws_eip_association.n8n]
}

output "login_webhook_url" {
  description = "Private login webhook URL for Identity."
  value       = "http://${aws_instance.n8n.private_ip}:5678/webhook/reboot/login-email"
}

output "private_ip" {
  description = "Private address for Session Manager port forwarding."
  value       = aws_instance.n8n.private_ip
}

output "security_group_id" {
  description = "Security group of the n8n instance."
  value       = aws_security_group.n8n.id
}
