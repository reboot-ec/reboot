data "aws_caller_identity" "current" {}

locals {
  web_bucket_name = "${var.project_name}-${var.environment}-web-${data.aws_caller_identity.current.account_id}"
  web_url         = module.web.url
}

module "web" {
  source      = "../../modules/static-web"
  bucket_name = local.web_bucket_name
}

output "web_url" {
  description = "Public S3 website URL for the frontend."
  value       = local.web_url
}

output "web_bucket_name" {
  description = "Bucket used to publish the web build."
  value       = local.web_bucket_name
}

removed {
  from = aws_s3_bucket.web

  lifecycle {
    destroy = false
  }
}

moved {
  from = aws_s3_bucket_website_configuration.web
  to   = module.web.aws_s3_bucket_website_configuration.web
}

moved {
  from = aws_s3_bucket_public_access_block.web
  to   = module.web.aws_s3_bucket_public_access_block.web
}

moved {
  from = aws_s3_bucket_policy.web
  to   = module.web.aws_s3_bucket_policy.web
}
