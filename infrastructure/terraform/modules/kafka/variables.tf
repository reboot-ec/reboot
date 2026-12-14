variable "extra_topics" {
  type    = set(string)
  default = []

  validation {
    condition     = alltrue([for name in var.extra_topics : can(regex("^[A-Za-z0-9][A-Za-z0-9._-]*$", name))])
    error_message = "Invalid Kafka topic name."
  }
}

variable "project_name" {
  type = string
}

variable "environment" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "private_subnet_id" {
  type = string
}

variable "allowed_security_group_ids" {
  description = "ECS task security groups keyed by service name."
  type        = map(string)
}

variable "ami_id" {
  description = "Linux x86_64 AMI with cloud-init, systemd, Docker and confluentinc/cp-kafka:7.6.0 preloaded."
  type        = string
}

variable "instance_type" {
  type    = string
  default = "t3.medium"
}

variable "volume_size" {
  type = number
}

variable "enable_snapshots" {
  type    = bool
  default = false
}

variable "snapshot_role_arn" {
  description = "Existing IAM role trusted by Amazon Data Lifecycle Manager."
  type        = string
  default     = null

  validation {
    condition     = !var.enable_snapshots || var.snapshot_role_arn != null
    error_message = "An existing DLM execution role is required when snapshots are enabled."
  }
}
