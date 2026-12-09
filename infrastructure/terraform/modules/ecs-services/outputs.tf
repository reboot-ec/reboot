output "ecs_cluster_name" {
  description = "Name of the shared ECS cluster."
  value       = one(aws_ecs_cluster.main[*].name)
}

output "endpoint_security_group_id" {
  value = one(aws_security_group.endpoints[*].id)
}

output "s3_prefix_list_id" {
  value = one(aws_vpc_endpoint.s3[*].prefix_list_id)
}

output "ecr_repository_urls" {
  description = "ECR repository URLs keyed by microservice name."
  value       = { for name, repository in aws_ecr_repository.service : name => repository.repository_url }
}

output "identity_ecr_repository_url" {
  description = "URL of the Identity ECR repository (legacy output)."
  value       = aws_ecr_repository.service["identity"].repository_url
}

output "organization_ecr_repository_url" {
  description = "URL of the Organization ECR repository (legacy output)."
  value       = aws_ecr_repository.service["organization"].repository_url
}

output "service_security_group_ids" {
  description = "ECS task security group IDs keyed by microservice name."
  value       = { for name, group in aws_security_group.tasks : name => group.id }
}

output "ecs_tasks_security_group_id" {
  description = "Identity task security group ID retained for existing integrations."
  value       = aws_security_group.tasks["identity"].id
}

output "ecs_service_names" {
  description = "Names of deployed ECS services keyed by microservice name."
  value = var.deploy_ecs ? {
    for name, service in aws_ecs_service.service : name => service.name
  } : null
}

output "identity_service_name" {
  description = "Name of the Identity ECS service."
  value       = try(aws_ecs_service.service["identity"].name, null)
}

output "organization_service_name" {
  description = "Name of the Organization ECS service."
  value       = try(aws_ecs_service.service["organization"].name, null)
}
