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
  for_each = { for name, service in local.deployable_services : name => service if !contains(keys(var.image_digests), name) }

  repository_name = aws_ecr_repository.service[each.key].name
  image_tag       = each.value.image_tag
}

moved {
  from = aws_ecs_cluster.main
  to   = aws_ecs_cluster.main[0]
}

variable "prepare_cluster" {
  type    = bool
  default = false
}

variable "image_digests" {
  type    = map(string)
  default = {}

  validation {
    condition = alltrue([
      for name, digest in var.image_digests :
      contains(["identity", "organization", "device", "publication"], name) &&
      contains(keys(var.services), name) && can(regex("^sha256:[a-f0-9]{64}$", digest))
    ])
    error_message = "Provide SHA-256 digests for configured REBOOT services only."
  }
}

locals {
  service_digests = merge({ for name, image in data.aws_ecr_image.service : name => image.image_digest }, var.image_digests)
}

output "service_image_digests" {
  value = local.service_digests
}
