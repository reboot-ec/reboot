variable "kafka_ami_id" {
  description = "Existing QA broker AMI for recovery when the public AL2023 parameter has advanced."
  type        = string
  default     = null

  validation {
    condition     = var.kafka_ami_id == null || can(regex("^ami-[0-9a-f]{17}$", var.kafka_ami_id))
    error_message = "Provide the existing QA broker AMI ID or null."
  }
}

variable "enable_kafka" {
  type    = bool
  default = true
}

data "aws_ssm_parameter" "kafka_ami" {
  count = var.enable_kafka && var.kafka_ami_id == null ? 1 : 0
  name  = "/aws/service/ami-amazon-linux-latest/al2023-ami-kernel-default-x86_64"
}

module "kafka" {
  count  = var.enable_kafka ? 1 : 0
  source = "../../modules/kafka"

  project_name      = var.project_name
  environment       = var.environment
  vpc_id            = module.networking.vpc_id
  private_subnet_id = module.networking.public_subnet_ids[0]
  bootstrap_al2023  = true
  ami_id            = var.kafka_ami_id == null ? data.aws_ssm_parameter.kafka_ami[0].value : var.kafka_ami_id
  instance_type     = "t3.small"
  volume_size       = 20
  allowed_security_group_ids = {
    for name, id in module.ecs_services.service_security_group_ids : name => id if contains(["device", "publication"], name)
  }
  extra_topics = [
    "device.archived.v1", "device.condition-updated.v1", "publication.device-events.dlt.v1",
    "publication.published.v1", "publication.closed.v1", "publication.cancelled.v1",
    "reboot.publication.events.v1"
  ]
}

output "kafka_broker_endpoint" {
  description = "Private Kafka bootstrap address when Kafka is enabled."
  value       = one(module.kafka[*].kafka_broker_endpoint)
}
