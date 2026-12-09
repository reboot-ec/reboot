data "aws_caller_identity" "current" {}

locals {
  web_bucket_name  = "${var.project_name}-${var.environment}-web-${data.aws_caller_identity.current.account_id}"
  web_url          = module.web.url
  web_https_origin = "https://${local.web_bucket_name}.s3.${var.aws_region}.amazonaws.com"
  web_cors_origins = distinct(concat(var.cors_allowed_origins, [local.web_url, local.web_https_origin]))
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

output "web_https_url" {
  description = "HTTPS URL of the frontend index.html object in S3."
  value       = "${local.web_https_origin}/index.html"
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
