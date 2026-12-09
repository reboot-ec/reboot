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

data "aws_ecr_image" "service" {
  for_each = local.deployable_services

  repository_name = aws_ecr_repository.service[each.key].name
  image_tag       = each.value.image_tag
}

moved {
  from = aws_ecs_cluster.main
  to   = aws_ecs_cluster.main[0]
}
