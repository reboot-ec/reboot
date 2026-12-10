variable "deploy_ecs" {
  description = "Create the ECS cluster, task definitions and services after both release images exist in ECR."
  type        = bool
  default     = false
}

resource "aws_ecr_repository" "keycloak" {
  name                 = "${var.project_name}-${var.environment}-keycloak"
  image_tag_mutability = "IMMUTABLE"
  force_delete         = var.force_delete_ecr

  image_scanning_configuration {
    scan_on_push = true
  }
}

output "keycloak_ecr_repository_url" {
  value = aws_ecr_repository.keycloak.repository_url
}

output "keycloak_ecr_repository_name" {
  value = aws_ecr_repository.keycloak.name
}

data "aws_ecr_image" "identity" {
  count           = var.deploy_ecs ? 1 : 0
  repository_name = aws_ecr_repository.identity.name
  image_tag       = var.identity_image_tag
}

data "aws_ecr_image" "organization" {
  count           = var.deploy_ecs ? 1 : 0
  repository_name = aws_ecr_repository.organization.name
  image_tag       = var.organization_image_tag
}

moved {
  from = aws_ecs_cluster.main
  to   = aws_ecs_cluster.main[0]
}

moved {
  from = aws_ecs_task_definition.identity
  to   = aws_ecs_task_definition.identity[0]
}

moved {
  from = aws_ecs_task_definition.organization
  to   = aws_ecs_task_definition.organization[0]
}

moved {
  from = aws_ecs_service.identity
  to   = aws_ecs_service.identity[0]
}

moved {
  from = aws_ecs_service.organization
  to   = aws_ecs_service.organization[0]
}
