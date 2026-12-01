# Bucket de estado de Terraform

QA y producción comparten un bucket S3 y usan las claves `qa/terraform.tfstate` y `prod/terraform.tfstate`, respectivamente. Usa Terraform 1.10 o posterior para el bloqueo nativo de S3 mediante `use_lockfile`.

## Crear el bucket una sola vez

Configura las credenciales de la cuenta AWS que alojará el bucket. En AWS Academy, inicia el Learner Lab y carga las credenciales temporales de la sesión, incluido el token, mediante variables de entorno o un perfil local de AWS. Sustituye `YOUR_AWS_ACCOUNT_ID` por el ID de esa cuenta.

Desde `infrastructure/terraform/bootstrap-state`, ejecuta en PowerShell:

```powershell
terraform init
terraform plan -var="state_bucket_name=reboot-terraform-state-YOUR_AWS_ACCOUNT_ID" -var="aws_region=us-east-1" -out=bootstrap.tfplan
terraform apply bootstrap.tfplan
terraform output -raw state_bucket_name
```

Revisa el plan antes de aplicarlo. Conserva una copia segura del estado local del bootstrap fuera del repositorio y usa el nombre que devuelve el output en ambos entornos.

## Inicializar QA y producción

Ejecuta estos pasos por separado desde `infrastructure/terraform/environments/qa` y `infrastructure/terraform/environments/prod`. Si hay estado local, guarda antes una copia en una ubicación segura.

```powershell
Copy-Item backend.hcl.example backend.hcl
```

Edita `backend.hcl` e indica el nombre del bucket en `bucket`. Conserva la clave del entorno y ajusta `region` si creaste el bucket en otra región. Terraform toma las credenciales del entorno o del perfil AWS. La identidad debe poder listar el bucket, leer y escribir el objeto de estado y leer, escribir y eliminar el objeto de bloqueo `.tflock`.

```powershell
terraform init -backend-config=backend.hcl -migrate-state
terraform state list
```

Si Terraform solicita confirmación, verifica el bucket y la clave antes de aceptar la migración. Comprueba que los recursos del estado previo aparecen en el estado remoto. En una instalación nueva sin estado previo, puedes ejecutar `terraform init -backend-config=backend.hcl`.

## Reinicio del Learner Lab

Renueva las credenciales temporales y comprueba la cuenta activa y la existencia del bucket y de los estados de ambos entornos. Si siguen disponibles, reutiliza el bucket y las mismas claves.

Si el reinicio eliminó el bucket o cambió la cuenta, ejecuta el bootstrap para el nuevo destino y actualiza ambos archivos `backend.hcl`. Si el backend anterior sigue accesible, migra el estado desde el directorio ya inicializado con `-migrate-state`. Si desapareció, inicializa el nuevo backend desde un directorio de trabajo limpio con una copia local recuperable de cada estado como `terraform.tfstate` y usa el mismo comando de migración. Conserva las copias originales hasta verificar ambos estados remotos. Si quedan recursos sin un estado recuperable, identifícalos e impórtalos antes de aplicar cambios.

Consulta la [documentación del backend S3](https://developer.hashicorp.com/terraform/language/backend/s3) y la [referencia de terraform init](https://developer.hashicorp.com/terraform/cli/commands/init).
