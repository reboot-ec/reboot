variable "bastion_instance_profile_name" {
  description = "Existing EC2 profile for Session Manager access to private resources."
  type        = string
  default     = null
}

module "bastion" {
  source                = "../../modules/bastion"
  name                  = "${var.project_name}-${var.environment}-bastion"
  vpc_id                = module.networking.vpc_id
  subnet_id             = module.networking.public_subnet_ids[0]
  instance_profile_name = var.bastion_instance_profile_name
  private_routes = merge({
    identity = {
      security_group_id = module.databases["identity"].security_group_id
      port              = module.databases["identity"].port
    }
    organization = {
      security_group_id = module.databases["organization"].security_group_id
      port              = module.databases["organization"].port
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
