data "aws_caller_identity" "current" {}

locals {
  web_bucket_name  = "${var.project_name}-${var.environment}-web-${data.aws_caller_identity.current.account_id}"
  web_url          = "${local.web_https_origin}/index.html"
  web_https_origin = "https://${local.web_bucket_name}.s3.${var.aws_region}.amazonaws.com"
  web_cors_origins = distinct(concat(var.cors_allowed_origins, [local.web_https_origin]))
}

resource "aws_s3_bucket" "qa_web" {
  bucket = local.web_bucket_name
}

module "web" {
  source      = "../../modules/static-web"
  bucket_name = aws_s3_bucket.qa_web.id
  https_only  = true
}

output "web_url" {
  description = "Public HTTPS entry point for the QA frontend."
  value       = local.web_url
}

output "web_bucket_name" {
  description = "Bucket used to publish the web build."
  value       = local.web_bucket_name
}

output "web_https_url" {
  description = "HTTPS URL of the frontend index.html object in S3."
  value       = local.web_url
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
