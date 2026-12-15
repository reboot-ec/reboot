# QA

## REBOOT-61 · Recuperar una inicialización parcial

### Migración única del bucket web antes del primer plan remoto

El proveedor AWS 6.73.0 consulta Object Lock al refrescar `aws_s3_bucket`. La SCP lo impide incluso sin configurar retención. QA usa AWS CLI para crear únicamente el contenedor web durante un `initialize` aprobado. S3 cifra por defecto con SSE-S3 y el flujo lo comprueba. En remoto solo se comprueba el contenedor. Terraform registra el nombre en `terraform_data.qa_web` y conserva el sitio, bloqueo de acceso público y política en `module.web`. Los bloques removed protegen contra destrucción, pero el flujo exige resolver la dirección antigua antes del refresco.

1. Suspende escrituras y ejecuciones concurrentes. Usa un checkout limpio del cambio revisado, Terraform 1.13.5, sesión Academy autorizada y almacenamiento local cifrado privado fuera del repositorio. Nunca adjuntes estado, planes ni secretos a Jira o Actions. Ejecuta cada instrucción por separado en PowerShell y detente ante cualquier error o diferencia.

```powershell
Set-Location infrastructure/terraform/environments/qa
aws sts get-caller-identity --query Account
terraform init -input=false -lockfile=readonly -backend-config=bucket=reboot-terraform-state-553205503252 -backend-config=key=qa/terraform.tfstate -backend-config=region=us-east-1 -backend-config=encrypt=true -backend-config=use_lockfile=true
terraform workspace show
$backend = @('--bucket','reboot-terraform-state-553205503252','--key','qa/terraform.tfstate','--expected-bucket-owner','553205503252','--region','us-east-1')
$version = aws s3api head-object @backend --query VersionId --output text
$version
```

2. Exige cuenta `553205503252`, workspace `default`, versión válida y backend privado con versionado activo. Define `$env:QA_PRIVATE_DIR` como directorio protegido nuevo. Guarda una copia exacta de esa versión. Contrasta el linaje con el registro de operaciones y verifica el entorno, la VPC y las direcciones en privado.

```powershell
$copy = Join-Path $env:QA_PRIVATE_DIR 'qa-before-migration.json'
aws s3api get-object @backend --version-id $version $copy
Get-FileHash -Algorithm SHA256 $copy
$snapshot = Get-Content -Raw -Encoding UTF8 $copy | ConvertFrom-Json
$snapshot.lineage
$snapshot.serial
$snapshot.outputs.environment.value
$snapshot.outputs.vpc_id.value
terraform state list
$web = @('--bucket','reboot-qa-web-553205503252','--expected-bucket-owner','553205503252','--region','us-east-1')
aws s3api get-bucket-location @web
aws s3api get-bucket-encryption @web
aws s3api get-public-access-block @web
aws s3api get-bucket-policy @web
```

3. Exige región us-east-1 (LocationConstraint null), AES256, ACL públicas bloqueadas e ignoradas y política ausente (`NoSuchBucketPolicy`) o exactamente la HTTPS de este módulo. Verifica que solo haya objetos destinados a publicación bajo `assets/*` e `index.html`. Documenta en REBOOT-61 cuenta, nombre, región, versión, SHA-256, linaje, serial, dirección, revisión y aprobador. Si ya existe el marcador correcto, omite la migración. Si falta la dirección antigua, exige evidencia de propiedad y aprobación de adopción antes del paso 5. Ante otra dirección, otro propietario, duplicados o datos ambiguos, detente.

4. Solo si figura `aws_s3_bucket.qa_web`, comprueba en privado que id y bucket coinciden con `reboot-qa-web-553205503252`. Exige que el ensayo seleccione exactamente esa instancia. Obtén aprobación humana explícita antes del último comando y confirma que la versión no cambió. La operación manual desvincula solo el contenedor. Conserva los recursos auxiliares, objetos y versiones.

```powershell
terraform state show aws_s3_bucket.qa_web
terraform state rm -dry-run aws_s3_bucket.qa_web
aws s3api head-object @backend --query VersionId --output text
```

Tras la aprobación, ejecuta una sola vez `terraform state rm -lock-timeout=120s aws_s3_bucket.qa_web`. Compara `terraform state list` y la nueva versión de S3 con la copia. Exige el mismo linaje, serial mayor y solo esa dirección ausente. Registra la versión nueva. Ante diferencias congela escrituras y solicita revisión del respaldo sin sobrescribir el estado.

5. En el entorno GitHub `qa` establece temporalmente `QA_WEB_MIGRATION_LINEAGE` al linaje aprobado exacto. Sigue la tabla de recuperación. Tras el apply comprueba `terraform state show terraform_data.qa_web`, elimina esa variable y repite plan antes de desplegar. Una instalación limpia no necesita esta variable. Si falla la creación parcial, revisa estado, marcador y bucket antes de reintentar. Nunca repitas initialize con historial.

### Ejecuciones de recuperación

Si ya existe historial en `qa/terraform.tfstate`, usa **remote** incluso si falló la primera aplicación. Omite la sección de inicialización. Conserva la cuenta, región, bucket original, clave de cifrado del plan, revisores y protección de ramas. No cambies el estado, el bloqueo, el cifrado, el versionado ni el bloqueo de acceso público del backend.

1. En el entorno GitHub `qa` establece `TF_STATE_MODE=remote`, `TF_STATE_KEY=qa/terraform.tfstate`, `TF_STATE_BUCKET` original y `AWS_ACCOUNT_ID=553205503252`. Renueva juntos los tres secretos temporales si expiran. Mantén `TF_PLAN_KEY` y la aprobación en `qa-terraform-apply`.
2. Usa en `QA_SSM_INSTANCE_PROFILE` el nombre existente verificado en EC2. El flujo lo pasa como `QA_PROFILE`. El JSON tiene prioridad si define `bastion_instance_profile_name`. Usa null para delegar en la variable. Elimina saltos de línea. No uses el ARN ni el nombre del rol. Verifica que se permite asociar el perfil y pasar su rol.
3. Actualiza estos campos **dentro del secreto completo** `TF_VARS_JSON`. Conserva las redes, bases, contraseñas, roles existentes, imágenes y los cuatro servicios. En un clúster sin despliegue usa `image_ready=false`, `start_stopped=true` y `routes_enabled=false` en cada entrada de `service_overrides`. Conserva capacidad positiva para la entrega, por ejemplo `ecs_desired_count=1` y `desired_count=1` donde se sobrescriba. El plan comprueba cada perfil utilizado con `iam:GetInstanceProfile` y exige un rol asociado. n8n administrado por bastión puede prescindir de perfil propio. Si ya tiene uno, conserva su nombre verificado en lugar de null.

```json
{
  "environment": "qa",
  "aws_region": "us-east-1",
  "bastion_instance_profile_name": null,
  "prepare_cluster": true,
  "deploy_ecs": false,
  "enable_kafka": true,
  "kafka_ami_id": null,
  "enable_keycloak": true,
  "keycloak_image_tag": "qa",
  "deploy_keycloak": false,
  "enable_organization_oidc": false,
  "oidc_audience": "reboot-api",
  "enable_api_access_logs": true,
  "enable_n8n": true,
  "n8n_instance_profile_name": null,
  "n8n_allow_direct_editor": false,
  "enable_n8n_login_notifications": false
}
```

4. En **Actions → CI → Run workflow** elige la rama revisada `qa`. Solo usa `dev` con la excepción autorizada descrita abajo. Para las tres ejecuciones usa `target_env=qa`, `allow_destroy=false`, `local_profile=smoke` y `run_qa_load_tests=false`. Usa `build_client_artifacts=false` durante plan y apply si aún falta el origen HTTPS. Con el origen configurado usa true, siempre true para la entrega.

| Orden | infrastructure | deploy_to_aws | Condición |
|---|---|---|---|
| 1 | plan | false | Revisar el resumen y detenerse ante sustituciones, duplicados o cambios inesperados |
| 2 | apply | false | Se genera otro plan. Revisar de nuevo y aprobar exclusivamente el plan cifrado de esa ejecución con su SHA-256 |
| 3 | off | true | Solo después de la recuperación, con SSM operativo y los orígenes HTTPS configurados según Primera entrega |

No existe una opción manual `infrastructure=keycloak`. En la tercera ejecución CD consulta los digests del último éxito en el registro S3, prepara ECR si falta, publica y resuelve las imágenes. Con el registro de digests vacío invoca internamente `operation=keycloak`. Sin pins de aplicación en el estado, ese paso prepara la imagen y las bases antes de pedir aprobación para iniciar Keycloak. Con digests previos CD omite ese trabajo. Después invoca `operation=release`. Cada plan con cambios requiere su propia revisión. Si el registro y el estado divergen, concílialos en privado antes de continuar.

En remoto el flujo contrasta la AMI del broker registrado con EC2 mediante `ec2:DescribeInstances`, la VPC y la arquitectura x86_64. Con `kafka_ami_id=null` reutiliza la AMI registrada. Si se indica un ID debe coincidir exactamente. Fuera del flujo, null selecciona la AMI pública más reciente. Sin broker registrado, confirma primero que no exista uno fuera del estado.

Ante un error o cambios de configuración vuelve al paso 1. Si faltan el linaje, los outputs de entorno o VPC, la propiedad del inventario o parte de los digests, detente para conciliación privada. No autorices destrucción para resolver diferencias. El resumen es limitado y no sustituye la revisión privada de cambios ambiguos.

### Condiciones de recuperación

- **Bastión**. Comprueba que EC2 esté operativo y figure Online en Systems Manager. Revisa agente, confianza EC2, permisos del perfil, DNS, ruta pública y salida HTTPS a los servicios de SSM. El operador necesita autorización para abrir el túnel con `AWS-StartPortForwardingSessionToRemoteHost`. El bastión no recibe conexiones entrantes. El flujo de Keycloak usa PostgreSQL privado 5432 y TLS verify-full para Device y Publication. El plan de infraestructura no ejecuta SQL.
- **Kafka**. El parámetro público SSM solo selecciona la AMI cuando falta un ID fijo. El broker no necesita registrarse en Session Manager. No cambies user data durante la recuperación. Comprueba con acceso autorizado la instalación de Docker por HTTPS, el montaje del EBS cifrado, `reboot-kafka.service`, la salud del contenedor y los tópicos. Verifica metadatos desde Device o Publication por la IP privada y TCP 9092. La existencia de EC2 no demuestra disponibilidad.
- **Logs**. Identifica el principal y el grupo afectados por `CreateLogStream`. Solo si la restricción corresponde al stage HTTP y se admite una excepción temporal de observabilidad, configura `enable_api_access_logs=false` en QA y revisa otro plan. Se conserva el grupo. Restablece true al resolver el permiso. Esto no resuelve errores de logs de ECS ni de creación del grupo.
- **Web**. La ausencia de configuración pública de cuenta no garantiza permisos. Solo en el bucket web, Terraform conserva ambos bloqueos de ACL y desactiva BlockPublicPolicy y RestrictPublicBuckets para permitir GetObject por HTTPS de `index.html` y `assets/*`. Si se deniega una lectura, PutPublicAccessBlock, PutBucketWebsite o PutBucketPolicy, detente. Comprueba la política efectiva y los cuatro bloqueos tras cualquier fallo parcial. Si quedó sin política y se relajaron los bloqueos, restablece los cuatro en el bucket web antes de revisar alternativas de alojamiento aprobadas. Nunca cambies los bloqueos del backend. Tras publicar, comprueba HTTPS del índice y un asset, rechazo HTTP, acceso privado al resto, login, callback y CORS.
- **n8n**. Confirma cuota de EC2 y EIP. Usa el documento SSM anterior con destino bastión, host `n8n_private_ip`, puerto remoto y local 5678. Abre `http://localhost:5678` y configura el propietario. Los volúmenes Docker de PostgreSQL y n8n y la clave local en `/opt/n8n/.env` residen en el disco raíz cifrado. Persisten tras reinicios. Antes de reemplazar la instancia exige respaldo protegido y restauración comprobada de datos y clave. No publiques el editor. Identity comparte el puerto privado 5678 con el editor, sin filtrado por ruta en el grupo de seguridad. La salida específica desde Identity se habilita al activar las notificaciones. Configura primero SMTP, el [workflow](../../../n8n/workflows/login-email-notification.json), autenticación de cabecera y el secreto de Secrets Manager. Activa las notificaciones en una entrega posterior revisada de Identity.

### Respaldo y restauración de n8n

El disco raíz puede perderse al sustituir EC2. Antes de cualquier sustitución o actualización detén las escrituras, guarda una copia coherente de PostgreSQL (volcado de `n8n_db` o copia en frío de `n8n_postgres_data`), `n8n_data`, la configuración de Compose y las versiones. Cifra las copias fuera de la instancia con acceso restringido y retención definida. Custodia aparte `N8N_ENCRYPTION_KEY` y `N8N_DB_PASSWORD` de `/opt/n8n/.env` en el almacén aprobado. Perder la clave impide descifrar las credenciales guardadas.

Ensaya en un entorno aislado con notificaciones y salidas desactivadas. Restaura los datos y permisos con versiones compatibles, recupera la clave original y la contraseña antes de iniciar n8n, protege el archivo con modo 0600 y ajusta `WEBHOOK_URL` a la IP privada actual. Verifica el acceso por túnel, los workflows, el descifrado de credenciales y el rechazo de solicitudes sin autenticación. Registra el resultado sin secretos antes de habilitar tráfico.

QA usa `qa/terraform.tfstate` y la red `10.30.0.0/16` con los valores de ejemplo. RDS omite el snapshot final y ECR permite eliminar repositorios con imágenes.

## Primer despliegue con GitHub Actions

Cuenta `553205503252`, región `us-east-1`. Respalda los estados locales fuera del repositorio.
Confirma que los cambios revisados están en `dev` y que el flujo CI admite ejecución manual en la rama predeterminada.
En Settings → Secrets and variables → Actions → Variables configura `QA_ALLOW_DEV_DEPLOY=true`
a nivel de repositorio. Limita quién puede cambiar `dev` y aprobar despliegues.
Permite `dev` en los entornos `qa` y `qa-terraform-apply` sin retirar revisores.
En este último configura el secreto `TF_APPROVAL_ENABLED=true` y exige revisión del plan guardado.
Desactiva la excepción de rama al terminar. La promoción a PROD sigue exigiendo origen `qa`.

En Settings → Environments → qa configura estas variables y secretos.

| Nombre | Procedencia |
|---|---|
| AWS_ACCOUNT_ID | `553205503252` |
| TF_STATE_BUCKET | Elegir un nombre globalmente disponible con prefijo `reboot-terraform-state-`. El bootstrap crea el bucket privado y versionado |
| TF_STATE_KEY | `qa/terraform.tfstate` |
| TF_STATE_MODE | `new` solo en la inicialización, después `remote` |
| AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY, AWS_SESSION_TOKEN | Secretos temporales de Learner Lab → AWS Details → AWS CLI → Show. Renovar juntos al cambiar la sesión |
| TF_PLAN_KEY | Secreto aleatorio de alta entropía de al menos 32 caracteres sin saltos de línea |
| TF_VARS_JSON | Secreto con el JSON local completo en UTF-8 sin BOM. Actualizar después de cada edición. El runner no recibe el archivo ignorado |
| QA_SSM_INSTANCE_PROFILE | Nombre real del perfil EC2 del bastión con permisos de Session Manager. Se usa cuando el JSON lo deja en null |
| QA_KEYCLOAK_SOURCE | Imagen oficial aprobada de Keycloak 26 por digest, con formato `quay.io/keycloak/keycloak@sha256:<digest>`. En Quay → keycloak/keycloak → Tags copia el digest de la versión elegida compatible con linux/amd64 |

### Antes de inicializar

1. IAM → Roles → LabRole. Contrasta el ARN del JSON, la confianza de ECS Tasks y el acceso a ECR, Logs y Secrets Manager. El ejecutor debe poder pasar el rol. En EC2 → Launch instance → Advanced details → IAM instance profile consulta el nombre real sin lanzar instancias. Confirma confianza EC2, acceso SSM y permiso del ejecutor para usar el documento AWS-StartPortForwardingSessionToRemoteHost.
2. Confirma disponibilidad de las dos zonas, cinco RDS PostgreSQL, cinco tareas Fargate, EC2, VPC endpoints, ALB, API Gateway y lectura del parámetro público de Amazon Linux 2023. El laboratorio debe permitir descargar imágenes de Quay y Docker Hub desde el runner y el broker respectivamente. Terraform reutiliza los roles existentes.
3. Revisa los bloqueos de cuenta y las restricciones del laboratorio. Solo la aplicación aprobada confirma si se permite la política pública HTTPS. Mantén privado el bucket de estado. El flujo crea ambos buckets, por lo que no debes crear previamente el de la web.
4. Solo sin historial ni infraestructura existente, usa Actions → CI → Run workflow → dev con `target_env=qa`, `infrastructure=initialize`, `deploy_to_aws=false`, `allow_destroy=false` y `build_client_artifacts=false`. Revisa el plan antes de aprobar. Ante un fallo parcial con estado remoto sigue la recuperación REBOOT-61.

### REBOOT-61 · Referencias residuales tras reiniciar Learner Lab

Solo en QA con `TF_STATE_MODE=new` e `infrastructure=initialize`, el inventario contrasta cada referencia etiquetada con una consulta de solo lectura por ID. Verifica la partición AWS, región, cuenta, tipo e identificador. API Gateway usa el segmento de cuenta vacío y la sesión de la cuenta verificada. Se mantienen los controles de historial de estado, inventario directo y aprobaciones.

| Recurso | Consulta | Código admitido |
|---|---|---|
| Regla de grupo de seguridad | DescribeSecurityGroupRules | InvalidSecurityGroupRuleId.NotFound |
| Endpoint VPC | DescribeVpcEndpoints | InvalidVpcEndpointId.NotFound |
| Instancia | DescribeInstances | InvalidInstanceID.NotFound |
| VPC | DescribeVpcs | InvalidVpcID.NotFound |
| Subred | DescribeSubnets | InvalidSubnetID.NotFound |
| Grupo de seguridad | DescribeSecurityGroups | InvalidGroup.NotFound |
| Tabla de rutas | DescribeRouteTables | InvalidRouteTableID.NotFound |
| VPC Link | GetVpcLink de API Gateway V2 | NotFoundException |

En EC2 también se admite una respuesta cuyo único campo sea la lista esperada vacía, por ejemplo `{"Reservations":[]}`. ECS exige el ARN exacto, estado INACTIVE, cero servicios activos, tareas pendientes, tareas en ejecución e instancias registradas, sin fallos en la respuesta. Un recurso en eliminación sigue bloqueando.

Cada línea `QA tag` incluye posición, tipo y los primeros 12 caracteres del SHA-256 del ARN en UTF-8. Correlaciona la huella en privado. `verified residual` solo descarta esa referencia en esa consulta. Ante `BLOCKED`, revisa el recurso en su servicio, la sesión y los permisos. Espera a que termine cualquier eliminación en curso. Un ARN desconocido, una respuesta ambigua, un fallo de red o una denegación detienen la inicialización. El flujo no elimina recursos ni etiquetas. DLM queda fuera de las consultas directas y una referencia DLM bloquea el proceso.

Para comprobar el cambio, ejecuta desde la raíz `python -m unittest discover -s scripts/ci -p test_qa_inventory.py` con respuestas simuladas. Después de confirmar que no hay estado ni historial, usa la rama revisada `qa` con los parámetros del paso 4, `local_profile=smoke` y `run_qa_load_tests=false`. Revisa los registros de bootstrap y el plan antes de aprobar. El inventario puede repetirse entre etapas y cambiar por consistencia eventual. Nunca uses initialize para recuperar un estado existente.

### Primera entrega

1. Tras la inicialización cambia `TF_STATE_MODE` a `remote`. Copia `api_base_url` del resumen a la variable de **repositorio** `QA_API_BASE_URL` sin barra final ni /api/v1. También figura en API Gateway → APIs → HTTP API de QA → Stages → $default → Invoke URL. El issuer se deriva añadiendo /realms/reboot. Deja vacías las variables VITE_IDENTITY_OIDC_* o hazlas coincidir con el realm y el cliente web.
2. Selecciona CI manual en la rama autorizada con `target_env=qa`, `infrastructure=off`, `deploy_to_aws=true` y `allow_destroy=false`. El runner publica las cuatro imágenes verificadas de CI. Durante la preparación del plan de Keycloak abre túneles SSM, aplica los [scripts de roles](../../modules/database/scripts) con TLS y comprueba cada inicio de sesión y permiso de creación en una transacción revertida. Estos cambios SQL y la publicación en ECR preceden a la aprobación del plan de ECS. Protege también el entorno qa con revisores.
3. La primera aprobación de Terraform inicia Keycloak con RDS privada y la imagen inmutable qa. El siguiente plan espera la estabilidad de ECS, obtiene la clave pública del realm por HTTPS y configura los cuatro servicios con audiencia reboot-api. Revisa los cuatro digests y las rutas antes de aprobar. Los despliegues posteriores usan el registro S3 para seleccionar cambios. El JSON base conserva deploy_ecs=false y prepare_cluster=true.
4. Comprueba el resultado de las pruebas de API y navegador. Si QA_REQUIRE_OIDC_AUTH está activo, prepara dos usuarios y los secretos temporales QA_OIDC_ACCESS_TOKEN y QA_OIDC_OUTSIDER_ACCESS_TOKEN antes de las pruebas. Los tokens deben seguir vigentes cuando se ejecute el trabajo.

### Identidad y red

El realm independiente [reboot](../../../docker/keycloak/qa-realm.json) se importa en el primer arranque. Las modificaciones posteriores al JSON no sobrescriben el realm persistido. Usa el bastión con Session Manager para redirigir el puerto 8080 de `alb_dns_name` a localhost:18080. Entra en http://localhost:18080/admin con bootstrap-admin y el secreto indicado por `keycloak_bootstrap_secret_arn`. Crea un administrador permanente y retira la cuenta temporal. En reboot → Users crea las cuentas de prueba con nombre, apellido, usuario y correo verificado. El registro público está cerrado.

Los clientes públicos usan código de autorización con PKCE S256. Los roles del realm son USER y ADMIN. Identity asigna el rol local básico en el primer acceso y mantiene los permisos locales independientes de ADMIN.

| Cliente | Callback |
|---|---|
| reboot-web | https://reboot-qa-web-553205503252.s3.us-east-1.amazonaws.com/index.html |
| reboot-native en Desktop | http://localhost:3000/oauth/callback |
| reboot-native en Mobile | com.reboot.mobile://oauth/callback |

La web usa la URL HTTPS de objeto, con /index.html. CORS admite el origen HTTPS de la web y los dos orígenes localhost de los clientes empaquetados. La API pública termina TLS. El ALB es interno. Device y Publication usan IPv4 pública para llamar a API Gateway por HTTPS, con entrada limitada al grupo del ALB. Identity, Organization, Keycloak y las bases conservan subredes privadas.

Kafka usa la AMI oficial de Amazon Linux 2023 obtenida por SSM, Docker y cp-kafka 7.6.0. La instancia usa IPv4 pública para descargas por HTTPS y anuncia exclusivamente su IP privada. El puerto 9092 acepta solo los grupos de Device y Publication. El broker de QA usa texto plano en la red privada y EBS cifrado. No hay NAT Gateway. Las IPv4 y los endpoints generan costes.

- n8n. Con el bastión SSM configura `enable_n8n=true`, conserva el editor directo desactivado y usa túnel al puerto 5678. No requiere key pair en este modo. Activa el workflow y guarda su clave de webhook como texto en Secrets Manager. Copia el ARN en `n8n_webhook_key_secret_arn` antes de activar `enable_n8n_login_notifications`. Prevé otra EIP.
