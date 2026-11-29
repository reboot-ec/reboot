data "aws_caller_identity" "current" {}

removed {
  from = aws_s3_bucket.web

  lifecycle {
    destroy = false
  }
}

resource "aws_s3_bucket_website_configuration" "web" {
  bucket = local.web_bucket_name

  index_document {
    suffix = "index.html"
  }
}

resource "aws_s3_bucket_public_access_block" "web" {
  bucket = local.web_bucket_name

  block_public_acls       = true
  ignore_public_acls      = true
  block_public_policy     = false
  restrict_public_buckets = false
}

resource "aws_s3_bucket_policy" "web" {
  bucket = local.web_bucket_name
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = "*"
      Action    = "s3:GetObject"
      Resource = [
        "arn:aws:s3:::${local.web_bucket_name}/index.html",
        "arn:aws:s3:::${local.web_bucket_name}/assets/*",
      ]
    }]
  })

  depends_on = [aws_s3_bucket_public_access_block.web]
}

locals {
  web_bucket_name = "${var.project_name}-${var.environment}-web-${data.aws_caller_identity.current.account_id}"
  web_url         = "http://${aws_s3_bucket_website_configuration.web.website_endpoint}"
}

output "web_url" {
  description = "Public S3 website URL for the QA frontend."
  value       = local.web_url
}

output "web_bucket_name" {
  description = "Bucket used to publish the QA web build."
  value       = local.web_bucket_name
}
