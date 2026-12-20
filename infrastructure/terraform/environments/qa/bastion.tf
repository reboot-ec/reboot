variable "bastion_instance_profile_name" {
  description = "Existing EC2 profile for Session Manager access to private resources."
  type        = string
  default     = null

  validation {
    condition     = var.bastion_instance_profile_name == null ? !var.enable_n8n : can(regex("^[A-Za-z0-9_+=,.@-]{1,128}$", trimspace(var.bastion_instance_profile_name)))
    error_message = "Use an existing EC2 profile name. QA n8n requires the SSM bastion."
  }
}

module "bastion" {
  source                = "../../modules/bastion"
  name                  = "${var.project_name}-${var.environment}-bastion"
  vpc_id                = module.networking.vpc_id
  subnet_id             = module.networking.public_subnet_ids[0]
  instance_profile_name = var.bastion_instance_profile_name == null ? null : trimspace(var.bastion_instance_profile_name)
  private_routes = merge({
    for name, database in module.databases : name => {
      security_group_id = database.security_group_id
      port              = database.port
    }
    }, var.enable_n8n ? {
    n8n = {
      security_group_id = module.n8n[0].security_group_id
      port              = 5678
    }
  } : {})
}

output "bastion_instance_id" {
  description = "EC2 instance used for Session Manager port forwarding."
  value       = module.bastion.instance_id
}

output "n8n_private_ip" {
  description = "Private n8n address for the bastion tunnel."
  value       = one(module.n8n[*].private_ip)
}
