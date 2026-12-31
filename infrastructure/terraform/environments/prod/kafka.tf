variable "kafka_ami_id" {
  description = "Optional Linux x86_64 AMI with cloud-init, systemd, Docker and confluentinc/cp-kafka:7.6.0 preloaded. Set it to provision Kafka."
  type        = string
  default     = null
}

variable "kafka_snapshot_role_arn" {
  description = "Existing DLM execution role for daily Kafka EBS snapshots."
  type        = string
  default     = null
}

variable "bootstrap_extra_topics" {
  description = "New brokers only. Changing user data replaces an existing broker."
  type        = bool
  default     = false
}

module "kafka" {
  count  = var.kafka_ami_id == null ? 0 : 1
  source = "../../modules/kafka"

  project_name               = var.project_name
  environment                = var.environment
  vpc_id                     = module.networking.vpc_id
  private_subnet_id          = module.networking.private_subnet_ids[0]
  allowed_security_group_ids = module.ecs_services.service_security_group_ids
  ami_id                     = var.kafka_ami_id
  instance_type              = "t3.medium"
  volume_size                = 50
  enable_snapshots           = true
  snapshot_role_arn          = var.kafka_snapshot_role_arn
  extra_topics               = var.bootstrap_extra_topics ? compact(split("\n", replace(file("${path.module}/../../modules/kafka/extra-topics.txt"), "\r", ""))) : []
}

output "kafka_broker_endpoint" {
  description = "Private Kafka bootstrap address when Kafka is enabled."
  value       = var.kafka_ami_id == null ? null : module.kafka[0].kafka_broker_endpoint
}
