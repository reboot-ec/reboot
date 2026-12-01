# Despliegue de REBOOT QA en AWS Academy

QA usa un ALB público HTTP en las subredes `10.30.101.0/24` y `10.30.102.0/24`. Las tareas Fargate y las dos bases PostgreSQL están en las subredes privadas `10.30.1.0/24` y `10.30.2.0/24`. DNS privado y los endpoints de Secrets Manager, ECR API, ECR Docker y CloudWatch Logs permiten el arranque sin NAT. S3 usa un endpoint Gateway asociado a la tabla privada para descargar las capas de ECR. API Gateway, VPC Link y Directory Service salen de QA. n8n es opcional. La [guía de n8n](../../modules/n8n/README.md#qa-en-aws-academy) explica c?mo crear la instancia y activar las notificaciones de login.

El ALB enruta `/api/v1/identity` y sus subrutas a Identity en 8081, y `/api/v1/organizations` y sus subrutas a Organization en 8082. Ambos target groups consultan `/actuator/health` directamente. Identity mantiene el chequeo de PostgreSQL y excluye los sondeos SMTP y LDAP en QA. La entrega de correos de recuperación requiere un SMTP alcanzable y una URL de recuperación configurada. Usa credenciales y datos de prueba en el ALB HTTP. Una web alojada en HTTPS requiere un endpoint HTTPS para la API.

```mermaid
flowchart LR
    Browser["Navegador"] -->|HTML, JavaScript y CSS| Web["S3 Website"]
    Browser -->|API HTTP 80| ALB
    Clients["Electron y Android"] -->|API HTTP 80| ALB
    subgraph Public["Subredes públicas"]
        ALB["Application Load Balancer"]
    end
    subgraph Private["Subredes privadas"]
        Identity["Identity · Fargate"]
        Organization["Organization · Fargate"]
        Identity -->|5432| IdentityDB["RDS · IdentityDB"]
        Organization -->|5432| OrgDB["RDS · OrganizationDB"]
        Identity -->|443| Endpoints
        Organization -->|443| Endpoints
        Endpoints["Endpoints de VPC · Interface y S3 Gateway"]
    end
    ALB -->|8081| Identity
    ALB -->|8082| Organization
    Endpoints --> AWS["Secrets Manager, ECR, CloudWatch Logs y S3"]
```

## 1. Preparar la sesión y el estado

Ejecuta los bloques en orden desde la raíz del repositorio en PowerShell 7.4 o posterior, con Docker en modo Linux, Terraform 1.10 o posterior, AWS CLI v2 y credenciales vigentes del Learner Lab. El rol de ejecución existente debe confiar en `ecs-tasks.amazonaws.com` y permitir ECR, escritura de logs y `secretsmanager:GetSecretValue`. La sesión que despliega debe poder pasar ese rol mediante `iam:PassRole` y gestionar los recursos del plan. El primer despliegue en una cuenta también requiere el rol vinculado al servicio de ECS y el de ELB, ya existentes o que la cuenta permita aprovisionar. El código no declara roles IAM.

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$qa = 'infrastructure/terraform/environments/qa'
$region = 'us-east-1'
$account = aws sts get-caller-identity --region $region --query Account --output text
$env:TF_VAR_task_execution_role_arn = "arn:aws:iam::${account}:role/LabRole"

if (-not (Test-Path "$qa/terraform.tfvars")) {
    Copy-Item "$qa/terraform.tfvars.example" "$qa/terraform.tfvars"
}
```

En una cuenta nueva, crea el bucket dedicado antes de aplicar Terraform. Con los valores de la plantilla, el nombre es `reboot-qa-web-$account`. Academy deniega la consulta de Object Lock que realiza el proveedor Terraform. AWS CLI crea y elimina el bucket, y Terraform administra el sitio y la pol?tica de lectura. Si el bucket ya existe en tu cuenta, ?salo directamente.

```powershell
aws s3api create-bucket --region us-east-1 --bucket "reboot-qa-web-$account"
```

En QA existente, conserva CIDRs, zonas, el nombre del proyecto, las contraseñas activas de RDS y la configuración del bucket. Elimina de `terraform.tfvars` los inputs antiguos de AD, `deletion_protection`, `skip_final_snapshot` y `n8n_secret_arn`, si aparecen. Un valor en `terraform.tfvars` prevalece sobre `TF_VAR_*`. Conserva o ajusta el `task_execution_role_arn` si está declarado allí y el laboratorio cambió de cuenta. Si el bucket de estado aún no existe, usa el [bootstrap de estado](../../bootstrap-state/README.md) primero. Para un directorio nuevo, copia `backend.hcl.example` a `backend.hcl` y pon el nombre del bucket de esa cuenta. Para QA existente, inicializa con su `backend.hcl` actual. El estado y los planes contienen secretos.

En QA nuevo, genera los valores requeridos. En QA existente, proporciona las contraseñas de RDS ya usadas y decide si rotar JWT, lo que invalida los tokens emitidos. Si un valor aparece en `terraform.tfvars`, actualízalo allí o retíralo de ese archivo para usar la variable de entorno.

```powershell
$env:TF_VAR_identity_db_password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:TF_VAR_organization_db_password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
$env:TF_VAR_jwt_secret = [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(48))
```

Guarda los valores en el almacén autorizado para volver a cargar los mismos en sesiones posteriores. Luego inicializa y valida.

```powershell
terraform fmt -recursive infrastructure/terraform
terraform "-chdir=$qa" init -input=false -backend-config=backend.hcl
terraform "-chdir=$qa" validate
```

## 2. Crear o migrar la infraestructura con ECS en cero

Usa la misma etiqueta durante el aprovisionamiento y el despliegue. Este plan detiene el servicio en un QA activo durante la migración. Revisa que conserve ambas instancias RDS, reemplace el ALB interno y retire los recursos antiguos de Gateway y Directory que estén en el estado. Si n8n está desplegado, decide si necesitas conservarlo y configura `enable_n8n = true` y revisa los inputs del túnel SSH antes de aplicar.

```powershell
$tag = 'qa'
$tags = @("-var=identity_image_tag=$tag", "-var=organization_image_tag=$tag")
$bootstrapPlan = Join-Path ([IO.Path]::GetTempPath()) ("reboot-qa-bootstrap-" + [guid]::NewGuid() + ".tfplan")
terraform "-chdir=$qa" plan -input=false -lock-timeout=30s -var=ecs_desired_count=0 @tags "-out=$bootstrapPlan"
terraform "-chdir=$qa" show -no-color $bootstrapPlan
```

Aplica el plan revisado.

```powershell
terraform "-chdir=$qa" apply -lock-timeout=30s $bootstrapPlan
Remove-Item -LiteralPath $bootstrapPlan
```

## 3. Construir y subir las imágenes

```powershell
$identityRepo = terraform "-chdir=$qa" output -raw identity_ecr_repository_url
$organizationRepo = terraform "-chdir=$qa" output -raw organization_ecr_repository_url
$registry = ($identityRepo -split '/', 2)[0]
aws ecr get-login-password --region $region | docker login --username AWS --password-stdin $registry

docker build --platform linux/amd64 -f backend/identity-service/Dockerfile -t "${identityRepo}:$tag" .
docker build --platform linux/amd64 -f backend/organization-service/Dockerfile -t "${organizationRepo}:$tag" .
docker push "${identityRepo}:$tag"
docker push "${organizationRepo}:$tag"
```

## 4. Activar, forzar y comprobar ECS

```powershell
terraform "-chdir=$qa" plan -input=false -lock-timeout=30s -var=ecs_desired_count=1 @tags
terraform "-chdir=$qa" apply -input=false -lock-timeout=30s -var=ecs_desired_count=1 @tags

$cluster = terraform "-chdir=$qa" output -raw ecs_cluster_name
$services = terraform "-chdir=$qa" output -json ecs_service_names | ConvertFrom-Json
aws ecs update-service --region $region --cluster $cluster --service $services.identity --force-new-deployment --query service.serviceName --output text
aws ecs update-service --region $region --cluster $cluster --service $services.organization --force-new-deployment --query service.serviceName --output text
aws ecs wait services-stable --region $region --cluster $cluster --services $services.identity $services.organization
```

Repite la publicación y los comandos de ECS al reemplazar imágenes con la misma etiqueta. Con una etiqueta nueva, pásala también a Terraform. Tras el waiter, confirma que los dos servicios tienen una tarea en ejecución y que ambos target groups tienen un destino `healthy`.

```powershell
aws ecs describe-services --region $region --cluster $cluster --services $services.identity $services.organization --query 'services[].{Name:serviceName,Desired:desiredCount,Running:runningCount,Rollout:deployments[0].rolloutState}' --output table
foreach ($output in 'identity_target_group_arn', 'organization_target_group_arn') {
    $targetGroup = terraform "-chdir=$qa" output -raw $output
    aws elbv2 describe-target-health --region $region --target-group-arn $targetGroup --output table
}
$api = terraform "-chdir=$qa" output -raw api_base_url
curl.exe -sS -i "$api/api/v1/identity/me"                    # 401 con JSON de Identity
curl.exe -fsS -i "$api/api/v1/organizations?pageSize=1"      # 200 con JSON de Organization
curl.exe -sS -i "$api/no-existe"                             # 404 del ALB

foreach ($origin in 'http://localhost:5173', 'http://localhost', 'null') {
    curl.exe -sS -i -X OPTIONS "$api/api/v1/identity/login" -H "Origin: $origin" -H "Access-Control-Request-Method: POST" -H "Access-Control-Request-Headers: content-type,x-request-id"
    curl.exe -sS -i -X OPTIONS "$api/api/v1/organizations" -H "Origin: $origin" -H "Access-Control-Request-Method: GET" -H "Access-Control-Request-Headers: authorization,x-request-id"
}
```

Cada preflight debe devolver `Access-Control-Allow-Origin` con el origen correspondiente. Para depurar arranques, consulta los eventos de `aws ecs describe-services`, el `stoppedReason` de las tareas detenidas mediante `aws ecs describe-tasks` y los grupos `/ecs/<servicio ECS>` en CloudWatch. Si el motivo es `AccessDenied`, revisa permisos del LabRole y de la sesión. Si es timeout de inicialización, comprueba los cinco endpoints, DNS privado, reglas 443 y la tabla de rutas S3.

## 5. Probar los tres clientes

La interfaz web se publica en S3. Terraform a?ade el origen de S3 a CORS en ambos servicios. Desde la ra?z, compila con la URL del ALB, sube los assets y publica el HTML al final. El modo `s3` usa rutas con `#` para poder recargar una pantalla.

```powershell
$env:VITE_API_BASE_URL = terraform "-chdir=$qa" output -raw api_base_url
$bucket = terraform "-chdir=$qa" output -raw web_bucket_name
$web = terraform "-chdir=$qa" output -raw web_url
Push-Location frontend
npm.cmd ci
npm.cmd run build --workspace=@reboot/web -- --mode s3
Pop-Location
aws s3 sync frontend/web/dist/assets "s3://$bucket/assets" --region $region --only-show-errors
aws s3 cp frontend/web/dist/index.html "s3://$bucket/index.html" --region $region --content-type text/html --cache-control no-cache --only-show-errors
curl.exe -fsS "$web/"
```

Abre `web_url` en el navegador. El sitio S3 y el ALB usan HTTP. Usa cuentas y datos de prueba.

Configura `cors_allowed_origins` en QA con los orígenes de la prueba. La plantilla incluye Web/Vite en `http://localhost:5173`, Android en `http://localhost` y Electron empaquetado en `null`. Incluye este último solo cuando necesites probar Electron desde archivos locales. Los tres clientes comparten el código de API y reciben el mismo valor público sin el sufijo `/api/v1`. El shell prevalece sobre sus archivos Vite.

```powershell
$env:VITE_API_BASE_URL = $api
Push-Location frontend
npm.cmd ci
npm.cmd run build
npm.cmd run build:desktop
npm.cmd run build:mobile
npm.cmd run dev --workspace=@reboot/web -- --host localhost --port 5173 --strictPort
```

Android requiere el SDK Platform 36 y un JDK compatible con Capacitor 8. El APK de pruebas queda en `mobile/android/app/build/outputs/apk/debug/app-debug.apk`. El instalador de Windows queda en `desktop/release`. En Electron empaquetado, deja `APP_URL` sin definir para abrir la web incluida. En cada cliente registra e inicia sesión con un usuario de pruebas, visita su perfil y consulta organizaciones. Detén Vite con Ctrl+C y ejecuta `Pop-Location` para volver a la raíz.

## 6. Eliminar QA

Para un QA existente, aplica la migración antes de intentar destruirlo: así AWS recibe la actualización que desactiva la protección de RDS y Terraform registra `force_delete` en ECR. Revisa el plan de destrucción antes de confirmar. La eliminación omite el snapshot final de RDS y vacía los repositorios ECR. El bucket de estado tiene un estado separado.

```powershell
$destroyPlan = Join-Path ([IO.Path]::GetTempPath()) ("reboot-qa-destroy-" + [guid]::NewGuid() + ".tfplan")
terraform "-chdir=$qa" plan -destroy -input=false -lock-timeout=30s @tags "-out=$destroyPlan"
terraform "-chdir=$qa" show -no-color $destroyPlan
```

```powershell
terraform "-chdir=$qa" apply -lock-timeout=30s $destroyPlan
Remove-Item -LiteralPath $destroyPlan
```

Si el entorno anterior dejó un Directory Service o un VPC Link fuera del estado, localiza primero el recurso propietario con `aws ds describe-directories`, `aws apigatewayv2 get-vpc-links` y `aws ec2 describe-network-interfaces`. Retira el recurso propietario con los permisos del laboratorio y espera a que AWS libere sus ENIs antes de reintentar. Un secreto de AD retirado a partir de un estado anterior puede quedar pendiente de borrado durante su ventana histórica. Los secretos que administra la configuración nueva de QA usan recuperación de cero días.


Para eliminar tambi?n la web, guarda `$bucket = terraform "-chdir=$qa" output -raw web_bucket_name` antes de destruir el entorno. Despu?s de aplicar el plan de destrucci?n, ejecuta `aws s3 rb "s3://$bucket" --force --region $region` para borrar ese bucket dedicado y sus archivos publicados.
