# Despliegue de QA y Prod

## Primer despliegue de QA

Sigue la [guía de QA](environments/qa/README.md) para inicializar desde GitHub Actions, configurar el estado remoto S3 y activar Keycloak y los cuatro servicios. El flujo crea el bucket web y publica la URL HTTPS. El script local de dos servicios no cubre esta entrega.

## Entornos existentes

Antes de aplicar, el script verifica el ambiente del estado S3 y vuelve a comprobar su línea de estado y serial. Terraform aplica el plan guardado con bloqueo. Si el directorio usa otro backend, sigue la guía de bootstrap para migrar o reconfigurar. En una instalación existente, revisa el reemplazo del ALB público por uno interno y el cambio de URL durante una ventana de mantenimiento. Verifica en el plan que se conserven las bases, repositorios y tareas que correspondan. Actualiza la URL de API de los clientes y de la automatización existente.

Los workflows de [QA](../../.github/workflows/cd.yml) y [promoción a PROD](environments/prod/README.md#promoción-desde-qa) usan Terraform para actualizar ECS. Mantener los cambios de infraestructura coordinados con las entregas del ambiente.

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

El health check del ALB requiere HTTP 200; cada servicio debe exponer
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

En el primer release QA el runner prepara los roles mediante SSM y psql antes de activar ECS. Consulta la [guía del entorno](environments/qa/README.md) para permisos y tiempos de aprobación.

### Activación diferida

QA comienza con las rutas deshabilitadas y el clúster preparado. La primera entrega habilita los servicios con imágenes verificadas por digest. En entornos con tareas activas conserva las revisiones gestionadas y revisa cualquier reemplazo antes de aplicar.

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

La primera entrega QA incluye Identity, Organization, Device, Publication y los clientes. Las siguientes usan el registro de despliegues para seleccionar cambios.

Los `moved` blocks convierten recursos fijos y módulos nombrados a instancias
indexadas sin cambiar nombres físicos. Antes de aplicar en QA o Prod, revisa
un plan con el backend y estado correctos. Los cambios intencionales de esta
refactorización son la separación del security group de Organization y la
limitación de la salida del ALB a grupos/puertos de servicio; investiga
cualquier reemplazo, eliminación o cambio adicional de bases, repositorios,
targets, API, integración o VPC Link.

## Validación y despliegue selectivos

El despliegue a QA es manual desde qa o desde dev con la excepción explícita QA_ALLOW_DEV_DEPLOY=true. Los pushes solo ejecutan CI y los planes opcionales. PROD conserva sus controles de promoción.

En QA con Keycloak, configura los secretos `QA_OIDC_ACCESS_TOKEN` y
`QA_OIDC_OUTSIDER_ACCESS_TOKEN` para probar las rutas autenticadas. Usa
tokens vigentes de dos cuentas de prueba distintas. La prueba crea una
organización, confirma la membresía OWNER y comprueba el 403 para la otra
cuenta. Activa la variable del ambiente `QA_REQUIRE_OIDC_AUTH=true` si el
pipeline debe fallar cuando falte un token. Renueva los tokens antes de la
prueba, ya que caducan.


## Bastion con Session Manager

El bastion no tiene puertos de entrada. La instancia usa HTTPS para registrarse en SSM. Usa AWS CLI y el plugin de Session Manager con una identidad autorizada para iniciar sesiones. Las APIs de AWS se administran con IAM. El bastion da acceso de red a los servicios privados.

Desde el directorio del ambiente ya inicializado:

```powershell
$bastion = terraform output -raw bastion_instance_id
$remoteHost = terraform output -raw identity_database_endpoint
aws ssm start-session --target $bastion --document-name AWS-StartPortForwardingSessionToRemoteHost --parameters "host=$remoteHost,portNumber=5432,localPortNumber=15432"
```

Para OrganizationDB usa `organization_database_endpoint` y el puerto local `15433`. Para n8n usa `n8n_private_ip` y el puerto remoto `5678`. La configuración con bastion deshabilita SSH y el editor directo de n8n. Configura el cliente PostgreSQL con TLS y las credenciales del ambiente. Para activar el correo sigue la [guía del workflow](../n8n/README.md).

## Keycloak de QA

Consulta [identidad y red](environments/qa/README.md#identidad-y-red) para la configuración del realm, clientes, roles y acceso administrativo.
