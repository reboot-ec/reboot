# Despliegue de QA y Prod

## Preparación

Activa Docker Engine y las credenciales de AWS. Confirma la cuenta con `aws sts get-caller-identity`. Usa Terraform 1.10 o posterior y prepara el [bucket de estado S3](bootstrap-state/README.md). Configura `terraform.tfvars` desde el ejemplo del ambiente e inyecta los secretos con variables `TF_VAR_*` obtenidas de tu almacén de secretos. En QA, sustituye el ARN de LabRole si pertenece a otra cuenta. El rol de ejecución ECS debe permitir ECR, CloudWatch Logs y Secrets Manager. Para el bastion, proporciona `bastion_instance_profile_name` con un perfil EC2 autorizado para Session Manager.

Crea previamente el bucket web dedicado, `reboot-qa-web-<cuenta>` o `reboot-prod-web-<cuenta>` con los valores de ejemplo. Terraform configura el sitio y sus permisos. Los clientes usan el output `api_base_url` para la API HTTPS. El sitio estático de S3 conserva su URL HTTP.

## Despliegue por etapas

Puedes usar Terraform directamente desde el directorio del ambiente. En estos ambientes existentes conserva `deploy_ecs = true`: cambiarlo a `false` elimina del estado los recursos ECS gestionados, incluidos Identity y Organization. Los ejemplos mantienen ECS activo para esos dos servicios y dejan Device y Publication sin imagen. Usa `deploy_ecs = false` solo para Foundation de un ambiente nuevo y vacío; el script `deploy.ps1 -Stage Foundation` aplica ese valor y rechaza estados que ya gestionan ECS. Ejecuta `terraform plan -out=qa.tfplan` y revisa el plan antes de `terraform apply qa.tfplan`.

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

Cada ambiente reutiliza su ECS Cluster, API Gateway HTTP API, VPC Link, ALB,
VPC y endpoints privados. Los mapas generan ECR, RDS, security groups,
target groups y CloudWatch log groups independientes para `device` y
`publication`; no crean componentes compartidos duplicados.

Los ejemplos versionados de QA y Production incluyen ambos servicios:

| Servicio | Puerto | Ruta pendiente de activar | Health check | Desired count objetivo |
| --- | ---: | --- | --- | ---: |
| Device | 8083 | `/api/v1/devices` | `/actuator/health` | QA 1 / Production 2 |
| Publication | 8084 | `/api/v1/publications` | `/actuator/health` | QA 1 / Production 2 |

El health check del ALB requiere HTTP 200; el servicio futuro debe exponer
`/actuator/health` en su puerto. CPU/memoria son 512/1024 MiB por tarea en los
ejemplos. La retención de logs ECS es configurable por ambiente y se conserva
en 7 días para no alterar la retención actual de servicios existentes.

### Bases y credenciales de aplicación

Cada servicio usa su propia instancia RDS privada, DB (`device_db` o
`publication_db`), usuario administrador distinto y secreto de administrador.
El usuario de aplicación (`device_user` o `publication_user`) y su contraseña
se mantienen en un secreto de aplicación independiente. El rol de ejecución
ECS existente debe tener autorización para recuperarlo; este cambio no crea
políticas IAM. Los valores se
inyectan por `TF_VAR_additional_database_passwords` y
`TF_VAR_additional_database_application_passwords`; nunca se colocan en
tfvars versionados. Terraform state y planes guardados contienen valores
sensibles y deben protegerse.

Terraform no ejecuta SQL dentro de RDS. Después de crear las instancias y
antes de activar las aplicaciones, ejecutar una vez el script correspondiente
de `modules/database/scripts/` mediante `psql` sobre una conexión privada con
TLS, autenticando como administrador. `\password` solicita la contraseña de
aplicación sin mostrarla; debe ingresarse el mismo valor suministrado a
Secrets Manager. Los scripts revocan `CONNECT` público, conceden `CONNECT` al
usuario de aplicación, restringen el esquema/objetos a su propia DB y revocan
el acceso público a las bases administrativas `postgres` y `template1`, dejando
acceso al administrador. No usar el administrador en el servicio.

### Activación diferida

Los ejemplos mantienen `deploy_ecs = true` para conservar Identity y
Organization, mientras que Device y Publication usan `image_ready = false`,
`start_stopped = true` y `routes_enabled = false`. Así no se consultan imágenes
inexistentes ni se crean Task Definitions/Services para los nuevos servicios.
Las rutas de API Gateway no se publican y el ALB solo admite al VPC Link; no se
crean imágenes temporales. En un ambiente nuevo, usa Foundation para crear
los recursos compartidos sin ECS.

Cuando exista la imagen real, publicarla en el ECR del ambiente y solo
entonces marcar `image_ready = true`. `deploy_ecs` ya permanece activo en
ambientes existentes. El plan valida
que el tag exista antes de crear Task Definition/Service. Con
`start_stopped = true`, ECS crea el servicio con cero tareas y conserva
`desired_count` como objetivo explícito (QA 1, Production 2). Tras validar la
app y el health check, cambiar
`start_stopped = false` para arrancar las tareas; verificar que estén
saludables y después `routes_enabled = true` para publicar las rutas de API
Gateway. Terraform rechaza habilitar rutas nuevas si la imagen no está marcada
como disponible, el servicio sigue detenido, el desired count es cero o ECS
está deshabilitado. La salud real del target sigue requiriendo verificación
operativa. La API Gateway no configura un authorizer; no habilites estas rutas
hasta que la aplicación implemente y valide autenticación y autorización. Las
reglas de ALB ya existen, pero no son accesibles desde Internet.

Outputs por mapa: `service_ecr_repository_urls`,
`service_target_group_arns`, `service_target_group_names`,
`service_security_group_ids`, `service_log_group_names`,
`service_task_definition_arns`, `service_target_desired_counts`,
`database_endpoints`, `database_names` y
`database_application_secret_arns`. También se exponen `ecs_cluster_name`,
`configured_ecs_cluster_name`, `ecs_service_names`, `service_names`,
`service_task_definition_families`, `api_base_url`, `api_gateway_id` y
`api_gateway_vpc_link_id`. Los nombres configurados permanecen disponibles
antes de activar ECS; los ARNs de task definitions y servicios reales solo
aparecen después de habilitarlos. Los ARNs de secretos no contienen valores.

Consulta los README de los módulos [ECS](modules/ecs-services/README.md),
[ALB](modules/alb/README.md), [API Gateway](modules/api-gateway/README.md) y
[Database](modules/database/README.md). Antes de aplicar, revisa planes
separados contra el backend y estado autorizados de ambos ambientes. Hay dos
instancias RDS nuevas por ambiente; confirma cuotas y coste recurrente de AWS
Academy. No se debe aplicar Production para validar configuración.

La configuración versionada declara Device y Publication en los ejemplos de
QA y Production, pero no marca sus imágenes como disponibles ni publica sus
rutas o tareas. Los workflows de [GitHub Actions](../../.github/workflows/ci.yml)
y `deploy.ps1` siguen construyendo/publicando solo Identity y Organization;
la futura activación de los nuevos servicios requiere imágenes y promoción
reales, en una actualización posterior de esos pipelines.

Los `moved` blocks convierten recursos fijos y módulos nombrados a instancias
indexadas sin cambiar nombres físicos. Antes de aplicar en QA o Prod, revisa
un plan con el backend y estado correctos. Los cambios intencionales de esta
refactorización son la separación del security group de Organization y la
limitación de la salida del ALB a grupos/puertos de servicio; investiga
cualquier reemplazo, eliminación o cambio adicional de bases, repositorios,
targets, API, integración o VPC Link.

## Validación y despliegue selectivos

GitHub Actions verifica con Maven los módulos afectados por el cambio. Los
archivos de build compartidos activan ambos módulos. Las pruebas E2E de
integración siguen levantando Identity y Organization cuando cambia uno de
ellos, porque prueban los permisos y los contratos entre servicios.

En un push a `qa`, se construyen y publican las imágenes afectadas. ECS se
actualiza si cambia el digest y la web se publica si cambia el frontend web
o una de sus dependencias compartidas. Se comprueban ambos servicios, los
targets del ALB y la API. Los cambios exclusivos de documentación omiten
el despliegue.

Para recuperar un despliegue fallido o preparar una promoción a producción,
ejecuta CI manualmente desde `qa` con `deploy_to_aws=true`, `target_env=qa`
y `publish_qa_web=true`. Esa ejecución valida ambos servicios y guarda el
manifiesto con los dos digests para el commit. Usa `run_qa_load_tests`
para incluir k6.

En QA con Keycloak, configura los secretos `QA_OIDC_ACCESS_TOKEN` y
`QA_OIDC_OUTSIDER_ACCESS_TOKEN` para probar las rutas autenticadas. Usa
tokens vigentes de dos cuentas de prueba distintas. La prueba crea una
organización, confirma la membresía OWNER y comprueba el 403 para la otra
cuenta. Activa la variable del ambiente `QA_REQUIRE_OIDC_AUTH=true` si el
pipeline debe fallar cuando falte un token. Renueva los tokens antes de la
prueba, ya que caducan.

Para la primera ejecución en un Lab vacío, prepara el estado remoto y
ejecuta Foundation y Release con `deploy.ps1`. Release comprueba el digest,
el ALB y las rutas básicas, y repite el plan de QA con los mismos parámetros.
Los rollouts de GitHub Actions actualizan ECS en un ambiente aprovisionado.
Al volver a aplicar Terraform, usa los tags correspondientes a las imágenes
activas y revisa que el plan no revierta los rollouts de CI.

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
