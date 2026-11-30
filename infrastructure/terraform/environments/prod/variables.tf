variable "project_name" {
  description = "REBOOT project name."
  type        = string
  default     = "reboot"
}

variable "environment" {
  description = "Deployment environment."
  type        = string
}

variable "aws_region" {
  description = "AWS deployment region."
  type        = string
  default     = "us-east-1"
}

variable "vpc_cidr" {
  description = "REBOOT VPC CIDR."
  type        = string
}

variable "private_subnet_cidrs" {
  description = "Private subnet CIDR blocks."
  type        = list(string)
}

variable "availability_zones" {
  description = "AWS availability zones."
  type        = list(string)
}

variable "db_instance_class" {
  description = "RDS instance class."
  type        = string
}

variable "db_allocated_storage" {
  description = "Initial RDS storage in GB."
  type        = number
}

variable "db_max_allocated_storage" {
  description = "Maximum RDS storage in GB."
  type        = number
}

variable "backup_retention_period" {
  description = "Backup retention in days."
  type        = number
}

variable "multi_az" {
  description = "Enable Multi-AZ deployment."
  type        = bool
}

variable "identity_db_password" {
  description = "Identity database administrator password."
  type        = string
  sensitive   = true
}

variable "organization_db_password" {
  description = "Organization database administrator password."
  type        = string
  sensitive   = true
}

variable "public_subnet_cidrs" {
  description = "Public subnet CIDR blocks."
  type        = list(string)
}

variable "cors_allowed_origins" {
  description = "Origins allowed by both Spring services."
  type        = list(string)
  default     = []
}

variable "task_execution_role_arn" {
  description = "Existing ECS execution role ARN, such as the AWS Academy LabRole."
  type        = string
}

variable "identity_image_tag" {
  description = "Identity image tag to deploy in production."
  type        = string
  default     = "prod"
}

variable "organization_image_tag" {
  description = "Organization image tag to deploy in production."
  type        = string
  default     = "prod"
}

variable "jwt_secret" {
  description = "JWT signing secret stored in AWS Secrets Manager."
  type        = string
  sensitive   = true

  validation {
    condition     = length(var.jwt_secret) >= 32
    error_message = "Provide a random JWT secret of at least 32 characters."
  }
}

variable "n8n_db_password" {
  description = "Password for the dedicated n8n PostgreSQL role."
  type        = string
  sensitive   = true
  default     = null

  validation {
    condition     = !var.enable_n8n || try(length(trimspace(var.n8n_db_password)) > 0, false)
    error_message = "Provide n8n_db_password when enable_n8n is true."
  }
}

variable "n8n_encryption_key" {
  description = "Persistent encryption key for n8n credentials."
  type        = string
  sensitive   = true
  default     = null

  validation {
    condition     = !var.enable_n8n || try(length(trimspace(var.n8n_encryption_key)) > 0, false)
    error_message = "Provide n8n_encryption_key when enable_n8n is true."
  }
}

variable "enable_n8n" {
  description = "Deploy the optional n8n EC2 instance in production."
  type        = bool
  default     = false
}

variable "ecs_desired_count" {
  description = "Task count per service. Set to zero for initial provisioning before pushing images."
  type        = number
  default     = 1

  validation {
    condition     = var.ecs_desired_count >= 0 && floor(var.ecs_desired_count) == var.ecs_desired_count
    error_message = "The task count must be a non-negative integer."
  }
}

variable "disposable_environment" {
  description = "Permit teardown without a final RDS snapshot, emptying ECR and deleting secrets immediately. Enable only for disposable lab environments."
  type        = bool
  default     = false
}
