variable "state_bucket_name" {
  description = "Nombre globalmente único del bucket S3 para los estados de Terraform de QA y producción."
  type        = string
}

variable "aws_region" {
  description = "Región de AWS donde se creará el bucket de estado."
  type        = string
}
