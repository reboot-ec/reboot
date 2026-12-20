variable "deploy_ecs" {
  description = "Enable ECS only after release images have been published to ECR."
  type        = bool

  validation {
    condition = var.deploy_ecs || alltrue([
      for service in values(var.service_overrides) : !try(service.routes_enabled == true, false)
    ])
    error_message = "Do not enable service API routes while ECS deployment is disabled."
  }
}

variable "prepare_cluster" {
  description = "Provision the cluster even while image-dependent services are disabled."
  type        = bool
  default     = false
}

variable "image_digests" {
  description = "Immutable image pins by service. Unpinned legacy services resolve their configured tags."
  type        = map(string)
  default     = {}
}

output "service_image_digests" {
  value = module.ecs_services.service_image_digests
}

output "release_routes" {
  value = { for name, service in local.service_definitions : name => service.path_prefix if service.routes_enabled }
}
