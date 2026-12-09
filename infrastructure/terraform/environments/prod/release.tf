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
