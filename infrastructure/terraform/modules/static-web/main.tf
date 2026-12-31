data "aws_s3_bucket" "web" {
  bucket = var.bucket_name
}

variable "bucket_created_during_apply" {
  type    = bool
  default = false
}

locals {
  # A deferred lookup must not make an existing bucket ID unknown during migration.
  bucket_id = var.bucket_created_during_apply ? var.bucket_name : data.aws_s3_bucket.web.id
}

resource "aws_s3_bucket_website_configuration" "web" {
  bucket = local.bucket_id

  index_document {
    suffix = "index.html"
  }

  error_document {
    key = "index.html"
  }
}

resource "aws_s3_bucket_public_access_block" "web" {
  bucket = local.bucket_id

  block_public_acls       = true
  ignore_public_acls      = true
  block_public_policy     = false
  restrict_public_buckets = false
}

variable "https_only" {
  type    = bool
  default = false
}

resource "aws_s3_bucket_policy" "web" {
  bucket = local.bucket_id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [merge({
      Effect    = "Allow"
      Principal = "*"
      Action    = "s3:GetObject"
      Resource = [
        "arn:aws:s3:::${var.bucket_name}/index.html",
        "arn:aws:s3:::${var.bucket_name}/assets/*",
      ]
      }, var.https_only ? {
      Condition = { Bool = { "aws:SecureTransport" = "true" } }
    } : {})]
  })

  depends_on = [aws_s3_bucket_public_access_block.web]
}

variable "bucket_name" {
  description = "Name of the dedicated bucket created before deployment."
  type        = string
}

output "url" {
  description = "Canonical HTTPS URL of the frontend index.html object."
  value       = "https://${var.bucket_name}.s3.${data.aws_region.current.name}.amazonaws.com/index.html"
}

data "aws_region" "current" {}
