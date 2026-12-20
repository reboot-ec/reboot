output "ecs_cluster_name" {
  description = "Name of the shared ECS cluster."
  value       = one(aws_ecs_cluster.main[*].name)
}

output "configured_ecs_cluster_name" {
  description = "Stable name assigned to the cluster when deploy_ecs is enabled."
  value       = "${var.project_name}-${var.environment}-cluster"
}

output "service_names" {
  description = "Configured service names keyed by service, whether or not ECS resources have been activated."
  value = {
    for name, service in var.services : name => "${var.project_name}-${var.environment}-${name}-service"
    if service.enabled
  }
}

output "task_definition_families" {
  description = "Configured task definition family names keyed by enabled service."
  value = {
    for name, service in var.services : name => "${var.project_name}-${var.environment}-${name}-service"
    if service.enabled
  }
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

output "log_group_names" {
  description = "CloudWatch log group names keyed by microservice name."
  value       = { for name, log_group in aws_cloudwatch_log_group.service : name => log_group.name }
}

output "task_definition_arns" {
  description = "Task definition ARNs keyed by service when images are marked ready and ECS is enabled."
  value       = { for name, task_definition in aws_ecs_task_definition.service : name => task_definition.arn }
}

output "service_target_desired_counts" {
  description = "Configured active task counts keyed by microservice name, before any start-stopped override."
  value       = { for name, service in var.services : name => service.desired_count }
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
