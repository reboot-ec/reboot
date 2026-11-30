variable "project_name" {
  description = "Project name used in resource names and tags."
  type        = string
  default     = "reboot"
}

variable "environment" {
  description = "Deployment environment name."
  type        = string
}

variable "vpc_id" {
  description = "ID of the VPC hosting the ALB and target groups."
  type        = string
}

variable "vpc_cidr" {
  description = "CIDR block used to limit ALB egress to targets within the VPC."
  type        = string
}

variable "private_subnet_ids" {
  description = "Private subnet IDs for the internal ALB."
  type        = list(string)
  default     = []

  validation {
    condition     = length(var.public_subnet_ids != null ? var.public_subnet_ids : var.private_subnet_ids) >= 2
    error_message = "At least two subnet IDs are required for the ALB."
  }
}

variable "vpc_link_security_group_id" {
  description = "Security group ID of the API Gateway VPC Link allowed to reach the ALB."
  type        = string
  default     = null
}

variable "public_subnet_ids" {
  description = "Public subnets for an internet-facing ALB. Omit for an internal ALB."
  type        = list(string)
  default     = null
}
