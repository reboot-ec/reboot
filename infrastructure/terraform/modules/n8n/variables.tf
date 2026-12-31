variable "vpc_id" {
  description = "VPC containing the public subnet and n8n security group."
  type        = string
}

variable "public_subnet_id" {
  description = "Public subnet ID with a route to an internet gateway."
  type        = string
}

variable "instance_type" {
  description = "EC2 instance type compatible with the x86_64 AMI."
  type        = string
  default     = "t3.micro"
}

variable "data_volume_size" {
  description = "Size of the persistent EBS volume mounted at /home/node/.n8n."
  type        = number
  default     = 20
}

variable "allow_data_destroy" {
  description = "Explicitly allow destruction of the n8n data volume."
  type        = bool
  default     = false
}

variable "allowed_ssh_cidr" {
  description = "IPv4 CIDR allowed to connect via SSH."
  type        = string
  default     = "0.0.0.0/0"
}

variable "key_name" {
  description = "Optional existing EC2 key pair name for SSH access."
  type        = string
  default     = null
}

variable "allow_direct_editor" {
  description = "Allow direct HTTP access to the editor from the administration CIDR in a lab."
  type        = bool
  default     = false
}

variable "bastion_security_group_id" {
  description = "Allow editor access through the bastion and disable direct administration."
  type        = string
  default     = null
}

variable "use_bastion" {
  type    = bool
  default = false
}

variable "allocate_elastic_ip" {
  description = "Allocate and associate a stable public IPv4 address for SSH."
  type        = bool
  default     = false
}

variable "instance_profile_name" {
  description = "Optional existing EC2 instance profile for Session Manager administration."
  type        = string
  default     = null
}

variable "n8n_db_password" {
  description = "Password for the dedicated n8n PostgreSQL role."
  type        = string
  sensitive   = true
  default     = null

  validation {
    condition     = try(length(var.n8n_db_password) > 0 && length(regexall("[[:cntrl:]]", var.n8n_db_password)) == 0, var.webhook_access != null && var.n8n_db_password == null)
    error_message = "The database password must be nonempty and contain no control characters."
  }
}

variable "n8n_encryption_key" {
  description = "Persistent key used by n8n to encrypt stored credentials."
  type        = string
  sensitive   = true
  default     = null

  validation {
    condition     = try(length(var.n8n_encryption_key) > 0 && length(regexall("[[:cntrl:]]", var.n8n_encryption_key)) == 0, var.webhook_access != null && var.n8n_encryption_key == null)
    error_message = "The encryption key must be nonempty and contain no control characters."
  }
}

variable "webhook_access" {
  description = "Restrict webhook access to the specified ECS security group and use SSH for the editor."
  type = object({
    security_group_id = string
  })
  default = null
}
