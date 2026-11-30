# REBOOT prod en AWS Academy

Este entorno replica la topología de QA con su propio estado S3 (`prod/terraform.tfstate`), red `10.40.0.0/16`, repositorios ECR, bases, secretos y bucket web. El ALB público dirige los prefijos de Identity y Organization a tareas Fargate privadas. Los endpoints de Secrets Manager, ECR, CloudWatch Logs y S3 permiten arrancar sin NAT. La interfaz se publica independientemente en S3. Terraform añade su origen a CORS en ambos servicios.

El nombre `prod` identifica el entorno y los recursos de esta réplica académica. El ALB y el sitio web de S3 usan HTTP. Usa cuentas y datos de prueba. Para atender usuarios reales se necesita HTTPS de extremo a extremo para la web y la API. n8n y las notificaciones de login se habilitan por separado.

## 1. Preparar variables y estado

Desde la raíz, en PowerShell 7.4 o posterior, con Docker Linux, Node.js, Terraform y credenciales vigentes de Academy:

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$prod = 'infrastructure/terraform/environments/prod'
$region = 'us-east-1'
$account = aws sts get-caller-identity --region $region --query Account --output text
$env:TF_VAR_task_execution_role_arn = "arn:aws:iam::${account}:role/LabRole"

if (-not (Test-Path "$prod/terraform.tfvars")) {
    Copy-Item "$prod/terraform.tfvars.example" "$prod/terraform.tfvars"
}
if (-not (Test-Path "$prod/backend.hcl")) {
    Copy-Item "$prod/backend.hcl.example" "$prod/backend.hcl"
}
```

En `backend.hcl`, pon el bucket de estado existente y conserva la clave `prod/terraform.tfstate`. Si necesitas crear el bucket de estado, sigue el [bootstrap](../../bootstrap-state/README.md). Usa contraseñas y JWT propios de `prod`. En un entorno existente, conserva las contraseñas vigentes y los nombres, CIDRs y zonas del estado. Retira de los archivos locales las antiguas variables `directory_name`, `directory_password`, `deletion_protection` y `skip_final_snapshot`. Las dos últimas se gestionan con `disposable_environment`. Los valores en `terraform.tfvars` prevalecen sobre `TF_VAR_*`.

Para una instalación nueva, estas líneas generan los secretos una vez. Guárdalos en el almacén autorizado para reutilizarlos al actualizar.

```powershell
$env:TF_VAR_identity_db_password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:TF_VAR_organization_db_password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:TF_VAR_jwt_secret = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
```

Crea el bucket web dedicado una vez si aún no existe. El nombre de abajo corresponde a `project_name = "reboot"` y `environment = "prod"`. Academy bloquea la consulta de Object Lock que realiza el recurso de bucket del proveedor AWS. AWS CLI gestiona el bucket y Terraform gestiona la configuración del sitio, el bloqueo de ACL públicas y la política de solo lectura del HTML y los assets.

```powershell
aws s3api create-bucket --region $region --bucket "reboot-prod-web-$account"
terraform "-chdir=$prod" init -input=false "-backend-config=backend.hcl"
terraform "-chdir=$prod" validate
```

## 2. Aprovisionar con ECS en cero

```powershell
$tag = 'prod'
$tags = @("-var=identity_image_tag=$tag", "-var=organization_image_tag=$tag")
$plan = Join-Path ([IO.Path]::GetTempPath()) ("reboot-prod-infra-" + [guid]::NewGuid() + ".tfplan")
terraform "-chdir=$prod" plan -input=false -lock-timeout=30s -var=ecs_desired_count=0 @tags "-out=$plan"
terraform "-chdir=$prod" show -no-color $plan
```

Si migras un `prod` existente, programa una ventana para el cambio de ALB. El plan retira el API Gateway, el VPC Link y Managed AD que estén en el estado. También reduce las tareas a cero en esta fase. Confirma que las bases y sus datos se conservan. Si el entorno ya tiene n8n, revisa el posible reemplazo de la instancia al configurar la clave SSH y conserva sus volúmenes y clave de cifrado antes de aprobar el plan.

Con autorización explícita para aplicar en producción y tras revisar el plan:

```powershell
terraform "-chdir=$prod" apply -lock-timeout=30s $plan
Remove-Item -LiteralPath $plan
```

## 3. Publicar imágenes y activar ECS

```powershell
$identityRepo = terraform "-chdir=$prod" output -raw identity_ecr_repository_url
$organizationRepo = terraform "-chdir=$prod" output -raw organization_ecr_repository_url
$registry = ($identityRepo -split '/', 2)[0]
aws ecr get-login-password --region $region | docker login --username AWS --password-stdin $registry
docker build --platform linux/amd64 -f backend/identity-service/Dockerfile -t "${identityRepo}:$tag" .
docker build --platform linux/amd64 -f backend/organization-service/Dockerfile -t "${organizationRepo}:$tag" .
docker push "${identityRepo}:$tag"
docker push "${organizationRepo}:$tag"

$plan = Join-Path ([IO.Path]::GetTempPath()) ("reboot-prod-ecs-" + [guid]::NewGuid() + ".tfplan")
terraform "-chdir=$prod" plan -input=false -lock-timeout=30s -var=ecs_desired_count=1 @tags "-out=$plan"
terraform "-chdir=$prod" show -no-color $plan
```

Revisa y aplica el segundo plan autorizado.

```powershell
terraform "-chdir=$prod" apply -lock-timeout=30s $plan
Remove-Item -LiteralPath $plan
$cluster = terraform "-chdir=$prod" output -raw ecs_cluster_name
$services = terraform "-chdir=$prod" output -json ecs_service_names | ConvertFrom-Json
aws ecs wait services-stable --region $region --cluster $cluster --services $services.identity $services.organization
foreach ($output in 'identity_target_group_arn', 'organization_target_group_arn') {
    $target = terraform "-chdir=$prod" output -raw $output
    aws elbv2 describe-target-health --region $region --target-group-arn $target --output table
}
```

Si vuelves a publicar con la misma etiqueta, fuerza una nueva descarga y espera a que ambos servicios estén estables.

```powershell
aws ecs update-service --region $region --cluster $cluster --service $services.identity --force-new-deployment --query service.serviceName --output text
aws ecs update-service --region $region --cluster $cluster --service $services.organization --force-new-deployment --query service.serviceName --output text
aws ecs wait services-stable --region $region --cluster $cluster --services $services.identity $services.organization
```

## 4. Publicar y verificar la web

```powershell
$api = terraform "-chdir=$prod" output -raw api_base_url
$site = terraform "-chdir=$prod" output -raw web_url
$bucket = terraform "-chdir=$prod" output -raw web_bucket_name
$env:VITE_API_BASE_URL = $api
Push-Location frontend
npm.cmd ci
npm.cmd run build --workspace=@reboot/web -- --mode s3
Pop-Location
aws s3 sync frontend/web/dist/assets "s3://$bucket/assets" --region $region --only-show-errors
aws s3 cp frontend/web/dist/index.html "s3://$bucket/index.html" --region $region --content-type text/html --cache-control no-cache --only-show-errors

curl.exe -fsS "$site/"
curl.exe -sS -i "$api/api/v1/identity/me"
curl.exe -fsS -i "$api/api/v1/organizations?pageSize=1"
curl.exe -fsS -i -X OPTIONS "$api/api/v1/identity/register" -H "Origin: $site" -H "Access-Control-Request-Method: POST" -H "Access-Control-Request-Headers: content-type,x-request-id"
curl.exe -fsS -i -X OPTIONS "$api/api/v1/organizations" -H "Origin: $site" -H "Access-Control-Request-Method: GET" -H "Access-Control-Request-Headers: authorization,x-request-id"
```

Espera el HTML en S3, `401` en Identity sin token, `200` en Organization y el valor exacto de `$site` en ambos encabezados `Access-Control-Allow-Origin`. En el navegador, abre `$site` y prueba inicio de sesión y organizaciones con datos de prueba. Para Electron y Android, recompila con el mismo `VITE_API_BASE_URL` y añade sus orígenes a `cors_allowed_origins` si los vas a utilizar.

## 5. Activar los correos de inicio de sesión

Usa el [procedimiento de n8n para prod](../../modules/n8n/README.md#prod-en-aws-academy) para crear la instancia, configurar el workflow y probar SMTP. Una vez probado, habilita la integración privada de Identity en un segundo plan. Usa un secreto del webhook y una credencial SMTP autorizada para este entorno.

## 6. Retirar un laboratorio desechable

Por defecto RDS conserva protección contra borrado y requiere snapshot final, los repositorios ECR deben estar vacíos para eliminarlos y Secrets Manager conserva una ventana de siete días. Para un laboratorio autorizado a perder sus datos, fija `disposable_environment = true` en `terraform.tfvars`, revisa y aplica primero ese cambio. Después genera y revisa un plan `terraform plan -destroy` antes de aplicarlo con autorización explícita. Guarda previamente el valor de `web_bucket_name` y elimina el bucket web dedicado con `aws s3 rb "s3://$bucket" --force --region $region` después de retirar su configuración con Terraform. El bucket de estado queda disponible para ambos entornos.

