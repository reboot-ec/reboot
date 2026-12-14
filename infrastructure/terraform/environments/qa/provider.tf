provider "aws" {
  region              = var.aws_region
  allowed_account_ids = ["553205503252"]

  default_tags {
    tags = {
      Project     = "REBOOT"
      Environment = var.environment
      ManagedBy   = "Terraform"
    }
  }
}
