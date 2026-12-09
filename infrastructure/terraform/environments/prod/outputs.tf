output "environment" {
  description = "Current deployment environment."
  value       = var.environment
}

output "vpc_id" {
  description = "REBOOT VPC ID."
  value       = module.networking.vpc_id
}

output "private_subnet_ids" {
  description = "REBOOT private subnet IDs."
  value       = module.networking.private_subnet_ids
}

output "identity_database_endpoint" {
  description = "Identity PostgreSQL endpoint."
  value       = module.databases["identity"].endpoint
}

output "organization_database_endpoint" {
  description = "Organization PostgreSQL endpoint."
  value       = module.databases["organization"].endpoint
}
output "alb_dns_name" {
  description = "Private DNS name of the internal application load balancer."
  value       = module.alb.alb_dns_name
}

output "identity_target_group_arn" {
  description = "ARN of the Identity service target group for container registration."
  value       = module.alb.identity_target_group_arn
}

output "organization_target_group_arn" {
  description = "ARN of the Organization service target group for container registration."
  value       = module.alb.organization_target_group_arn
}
output "service_target_group_arns" {
  description = "ALB target group ARNs keyed by microservice name."
  value       = module.alb.target_group_arns
}

output "ecs_cluster_name" {
  description = "Name of the ECS cluster."
  value       = module.ecs_services.ecs_cluster_name
}

output "identity_ecr_repository_url" {
  description = "URL of the Identity ECR repository."
  value       = module.ecs_services.identity_ecr_repository_url
}

output "organization_ecr_repository_url" {
  description = "URL of the Organization ECR repository."
  value       = module.ecs_services.organization_ecr_repository_url
}
output "service_ecr_repository_urls" {
  description = "ECR repository URLs keyed by microservice name."
  value       = module.ecs_services.ecr_repository_urls
}

output "service_security_group_ids" {
  description = "ECS task security group IDs keyed by microservice name."
  value       = module.ecs_services.service_security_group_ids
}

output "database_endpoints" {
  description = "Private PostgreSQL endpoints keyed by microservice name."
  value       = { for name, database in module.databases : name => database.endpoint }
}

output "n8n_url" {
  description = "n8n editor URL, direct from the administration CIDR or local through the tunnel."
  value       = one(module.n8n[*].n8n_url)
}

output "n8n_public_ip" {
  description = "Public IPv4 address of the n8n instance."
  value       = one(module.n8n[*].n8n_public_ip)
}

output "api_base_url" {
  description = "Production API base URL for the three clients."
  value       = module.api_gateway.api_endpoint
}

output "ecs_service_names" {
  description = "Service names for AWS CLI deployment and diagnostics."
  value       = module.ecs_services.ecs_service_names
}

output "n8n_instance_id" {
  description = "EC2 instance ID for n8n administration."
  value       = one(module.n8n[*].n8n_instance_id)
}

output "n8n_login_webhook_url" {
  description = "Private login webhook URI in the production VPC."
  value       = one(module.n8n[*].login_webhook_url)
}
