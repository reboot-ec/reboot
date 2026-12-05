output "state_bucket_name" {
  description = "Nombre del bucket S3 de estado."
  value       = data.aws_s3_bucket.state.id
}

output "state_bucket_arn" {
  description = "ARN del bucket S3 de estado."
  value       = data.aws_s3_bucket.state.arn
}
