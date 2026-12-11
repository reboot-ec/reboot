# Estado remoto de Terraform

El bootstrap, QA y Prod usan un bucket S3 privado con claves independientes `bootstrap/terraform.tfstate`, `qa/terraform.tfstate` y `prod/terraform.tfstate`. Terraform 1.10 o posterior usa el archivo `.tflock` de S3 para el bloqueo.

## Cuenta nueva

Activa las credenciales de AWS. Crea el bucket con AWS CLI antes de inicializar Terraform. Para otra región, ajusta los comandos y proporciona el `LocationConstraint` correspondiente.

```powershell
$account = aws sts get-caller-identity --query Account --output text
$stateBucket = "reboot-terraform-state-$account"
aws s3api create-bucket --bucket $stateBucket --region us-east-1
aws s3api put-public-access-block --bucket $stateBucket --public-access-block-configuration 'BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true'
aws s3api put-bucket-versioning --bucket $stateBucket --versioning-configuration Status=Enabled
```

Copia `backend.hcl.example` a `backend.hcl` en este directorio, indica el bucket real y conserva la clave de bootstrap. Terraform administra el versionado, cifrado y bloqueo de acceso público del bucket existente.

```powershell
terraform init -input=false '-backend-config=backend.hcl'
terraform state list
terraform plan "-var=state_bucket_name=$stateBucket" "-var=aws_region=us-east-1" -out=bootstrap.tfplan
terraform state list
terraform apply bootstrap.tfplan
```

El primer `state list` puede estar vacío en un bootstrap nuevo. El bucket se conserva cuando termina el ciclo de vida del bootstrap. Mantén cualquier plan fuera del control de versiones.

## Migración y recuperación

Si existe un estado local del bootstrap, guarda una copia segura, inicializa con `terraform init '-backend-config=backend.hcl' -migrate-state` desde el directorio que conserva el backend anterior y comprueba los recursos migrados antes de planificar. Para QA y Prod, usa sus propios ejemplos de backend y conserva la clave correspondiente. El recurso Terraform del bucket anterior se retira del estado sin borrar el bucket.

La identidad de Terraform necesita listar el prefijo, leer y escribir el estado y leer, escribir y eliminar el archivo `.tflock`. Si el Learner Lab se reinicia, confirma cuenta, bucket y claves. Si existen recursos con estados ausentes, restaura una versión del objeto, migra una copia recuperable o importa los recursos antes de aplicar.
