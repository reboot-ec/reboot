variable "name" {
  type = string
}

variable "vpc_id" {
  type = string
}

variable "subnet_id" {
  type = string
}

variable "instance_profile_name" {
  type    = string
  default = null
}

variable "bastion_security_group_id" {
  type    = string
  default = null
}

variable "service_security_group_ids" {
  type    = map(string)
  default = {}
}

variable "scrape_targets" {
  type    = map(string)
  default = {}
}

variable "ami_id" {
  type    = string
  default = null
}

variable "instance_type" {
  type    = string
  default = "t3.small"
}

variable "data_volume_size" {
  type    = number
  default = 30
}

variable "retention" {
  type    = string
  default = "15d"
}

variable "allow_data_destroy" {
  type    = bool
  default = false
}

variable "grafana_admin_password" {
  type      = string
  sensitive = true
}

