# Despliegue de QA y Prod

## Preparación

Activa Docker Engine y las credenciales de AWS. Confirma la cuenta con `aws sts get-caller-identity`. Usa Terraform 1.10 o posterior y prepara el [bucket de estado S3](bootstrap-state/README.md). Configura `terraform.tfvars` desde el ejemplo del ambiente e inyecta los secretos con variables `TF_VAR_*` obtenidas de tu almacén de secretos. En QA, sustituye el ARN de LabRole si pertenece a otra cuenta. El rol de ejecución ECS debe permitir ECR, CloudWatch Logs y Secrets Manager. Para el bastion, proporciona `bastion_instance_profile_name` con un perfil EC2 autorizado para Session Manager.

Crea previamente el bucket web dedicado, `reboot-qa-web-<cuenta>` o `reboot-prod-web-<cuenta>` con los valores de ejemplo. Terraform configura el sitio y sus permisos. Los clientes usan el output `api_base_url` para la API HTTPS. El sitio estático de S3 conserva su URL HTTP.

## Despliegue por etapas

Puedes usar Terraform directamente desde el directorio del ambiente. Configura `deploy_ecs = false` en `terraform.tfvars` para el aprovisionamiento inicial. Ejecuta `terraform plan -out=qa.tfplan` y, después de revisar el plan, `terraform apply qa.tfplan`. Para un despliegue con ECS, configura `deploy_ecs = true` y los tags ya publicados en ECR antes de generar el plan. Conserva ese valor y los tags del release activo para los planes posteriores.

Desde la raíz, usa la etapa Foundation únicamente para un ambiente nuevo. Crea ECR, red y datos y deja ECS para la etapa Release. Si ya hay un ECS gestionado en el estado remoto, ejecuta Release directamente.

```powershell
$stateBucket = 'reboot-terraform-state-123456789012'
.\infrastructure\terraform\deploy.ps1 -Environment qa -StateBucket $stateBucket -Stage Foundation -Apply
.\infrastructure\terraform\deploy.ps1 -Environment qa -StateBucket $stateBucket -ReleaseId v1.0.0 -Apply
```

Para Prod, usa `-Environment prod`. Los tags de una misma versión quedan como `qa-v1.0.0` y `prod-v1.0.0`. Si el tag ya existe, se reutiliza para reintentar el mismo release. La etapa Release publica y verifica las imágenes incluso sin `-Apply`. Terraform resuelve los digests antes de crear ECS. Después del apply, el script espera que ECS se estabilice, verifica que haya tareas y compara los digests de las definiciones activas.

Antes de aplicar, el script verifica el ambiente del estado S3 y vuelve a comprobar su línea de estado y serial. Terraform aplica el plan guardado con bloqueo. Si el directorio usa otro backend, sigue la guía de bootstrap para migrar o reconfigurar. En una instalación existente, revisa el reemplazo del ALB público por uno interno y el cambio de URL durante una ventana de mantenimiento. Verifica en el plan que se conserven las bases, repositorios y tareas que correspondan. Actualiza la URL de API de los clientes y de la automatización existente.

Este flujo actualiza ECS mediante Terraform. Si el workflow de GitHub Actions existente actualiza ECS directamente, concilia esa automatización antes de alternar ambos mecanismos sobre el mismo ambiente.

## Catálogo de servicios

Los ambientes conservan un ECS Cluster, API Gateway HTTP API, VPC Link y ALB
compartidos. El mapa `service_overrides` permite configurar, por servicio,
puerto, CPU, memoria, cantidad deseada, imagen, prefijo API, prioridad del
listener, health check, variables y referencias a secretos. Los módulos
generan repositorio ECR, log group, target group, reglas y recursos ECS por
servicio. Los outputs nuevos `service_ecr_repository_urls`,
`service_target_group_arns` y `service_security_group_ids` exponen mapas
indexados por servicio; los outputs antiguos de Identity y Organization se
mantienen para compatibilidad con los clientes y GitHub Actions actuales.
QA usa 1 tarea como base y Prod 2; las entradas de servicios nuevos heredan
ese valor y cada servicio puede sobrescribirlo de forma independiente.

Cada servicio debe tener una base y contraseña independientes. Agrega el
mismo identificador a `service_overrides` y `additional_database_configs` en
el archivo local no versionado del ambiente. Inyecta su password con
`TF_VAR_additional_database_passwords`; no lo escribas en tfvars, el código
ni los outputs. Consulta los README de los módulos [ECS](modules/ecs-services/README.md),
[ALB](modules/alb/README.md), [API Gateway](modules/api-gateway/README.md) y
[Database](modules/database/README.md).

La configuración versionada sigue declarando solo Identity y Organization.
Los ejemplos para una nueva entrada están documentados, pero no se agregaron
Device, Publication ni otro servicio a los ambientes. Antes de activar uno,
publica su imagen, revisa cuotas/costos, configura las variables/secretos y
actualiza el build y la evidencia de promoción de [GitHub Actions](../../.github/workflows/ci.yml)
y de `deploy.ps1`; ambos flujos de imagen actuales todavía enumeran Identity
y Organization.

Los `moved` blocks convierten recursos fijos y módulos nombrados a instancias
indexadas sin cambiar nombres físicos. Antes de aplicar en QA o Prod, revisa
un plan con el backend y estado correctos. Los cambios intencionales de esta
refactorización son la separación del security group de Organization y la
limitación de la salida del ALB a grupos/puertos de servicio; investiga
cualquier reemplazo, eliminación o cambio adicional de bases, repositorios,
targets, API, integración o VPC Link.

## Bastion con Session Manager

El bastion no tiene puertos de entrada. La instancia usa HTTPS para registrarse en SSM. Usa AWS CLI y el plugin de Session Manager con una identidad autorizada para iniciar sesiones. Las APIs de AWS se administran con IAM. El bastion da acceso de red a los servicios privados.

Desde el directorio del ambiente ya inicializado:

```powershell
$bastion = terraform output -raw bastion_instance_id
$remoteHost = terraform output -raw identity_database_endpoint
aws ssm start-session --target $bastion --document-name AWS-StartPortForwardingSessionToRemoteHost --parameters "host=$remoteHost,portNumber=5432,localPortNumber=15432"
```

Para OrganizationDB usa `organization_database_endpoint` y el puerto local `15433`. Para n8n usa `n8n_private_ip` y el puerto remoto `5678`. La configuración con bastion deshabilita SSH y el editor directo de n8n. Configura el cliente PostgreSQL con TLS y las credenciales del ambiente. Para activar el correo sigue la [guía del workflow](../n8n/README.md).

## Keycloak opcional

Define `bastion_instance_profile_name` y ejecuta `terraform init` con la configuración del backend para instalar el proveedor de contraseñas. Terraform genera y guarda en Secrets Manager las credenciales de PostgreSQL y del administrador inicial. Después del apply, `terraform output -raw keycloak_bootstrap_secret_arn` identifica el secreto de `bootstrap-admin`. Si ya usas credenciales existentes, conserva sus valores mediante `keycloak_bootstrap_secret_arn` y `TF_VAR_keycloak_database_password`. El estado y los planes requieren acceso restringido porque contienen valores sensibles.

Define `$keycloakImage` con el digest aprobado para la imagen oficial en formato `quay.io/keycloak/keycloak@sha256:<digest>`. La imagen construida importa el realm `reboot`.

```powershell
.\infrastructure\terraform\deploy.ps1 -Environment qa -StateBucket $stateBucket -ReleaseId v1.0.0 -WithKeycloak -KeycloakSource $keycloakImage -Apply
```

Si migras un ambiente que aún carece del repositorio Keycloak, aplica primero un Release sin `-WithKeycloak` para aprovisionarlo. Conserva `-WithKeycloak` después de activarlo. Comprueba `/.well-known/openid-configuration` bajo el output `keycloak_issuer`. Para la administración, abre un túnel al `alb_dns_name` con `portNumber=8080,localPortNumber=18080` y abre `http://localhost:18080/admin/`. Valida en QA tanto la consola administrativa como un login OIDC antes de promover el cambio.

La configuración del cliente OIDC, URIs de redirección, roles y migración de la validación JWT en Identity y Organization corresponden a la fase de aplicación. Las tareas de esos servicios aún usan su autenticación actual.
