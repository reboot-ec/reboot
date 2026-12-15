# QA

## REBOOT-61 · Recuperar una inicialización parcial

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
- **Web**. El bucket existente debe estar registrado como `aws_s3_bucket.qa_web`. Si el refresco funciona y la cuenta permite la política, Terraform puede agregar la lectura HTTPS de `index.html` y `assets/*`. Si la SCP deniega una lectura requerida como `s3:GetBucketObjectLockConfiguration`, detente y consulta al administrador del laboratorio. Si se prohíbe la política pública, evalúa alojamiento HTTPS aprobado con origen privado y actualiza CORS, callbacks y orígenes de Keycloak. No uses la web HTTP de S3 ni omitas el refresco.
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
3. S3 → Block Public Access settings for this account. Comprueba que se admite lectura pública HTTPS de index.html y assets. Mantén privado el bucket de estado. El flujo crea ambos buckets, por lo que no debes crear previamente el de la web.
4. Solo sin historial ni infraestructura existente, usa Actions → CI → Run workflow → dev con `target_env=qa`, `infrastructure=initialize`, `deploy_to_aws=false`, `allow_destroy=false` y `build_client_artifacts=false`. Revisa el plan antes de aprobar. Ante un fallo parcial con estado remoto sigue la recuperación REBOOT-61.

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
