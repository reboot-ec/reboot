variable "project_name" {
  description = "REBOOT project name."
  type        = string
  default     = "reboot"
}

variable "environment" {
  description = "Deployment environment."
  type        = string
}

variable "private_subnet_ids" {
  description = "Private subnet identifiers exported by the networking module."
  type        = list(string)

  validation {
    condition     = length(var.private_subnet_ids) >= 2
    error_message = "At least two private subnet IDs are required for the VPC Link."
  }
}

variable "vpc_link_security_group_id" {
  description = "Security group ID attached to the API Gateway VPC Link."
  type        = string
}

variable "alb_security_group_id" {
  description = "Security group ID attached to the internal ALB."
  type        = string
}

variable "alb_listener_arn" {
  description = "ARN of the internal ALB HTTP listener used by the API integration."
  type        = string
}

variable "allow_origins" {
  description = "Origins allowed by the HTTP API CORS configuration."
  type        = list(string)

  validation {
    condition     = anytrue([for origin in var.allow_origins : origin != "null"])
    error_message = "Configure at least one CORS origin supported by API Gateway."
  }
}

variable "service_routes" {
  description = "Explicit API path prefixes keyed by microservice name."
  type        = map(string)

  validation {
    condition = (
      length(distinct(values(var.service_routes))) == length(var.service_routes) &&
      alltrue([for path in values(var.service_routes) :
        startswith(path, "/api/v1/") &&
        !endswith(path, "/") &&
        alltrue([for other_path in values(var.service_routes) :
          path == other_path || !startswith(other_path, "${path}/")
        ])
      ])
    )
    error_message = "Service API routes must be unique, versioned absolute paths without a trailing slash."
  }
}
