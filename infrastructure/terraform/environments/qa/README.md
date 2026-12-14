# QA

QA usa `qa/terraform.tfstate` y la red `10.30.0.0/16` con los valores de ejemplo. Es un ambiente desechable. RDS omite el snapshot final y ECR permite eliminar repositorios con imágenes.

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
4. Actions → CI → Run workflow → dev. Usa `target_env=qa`, `infrastructure=initialize`, `deploy_to_aws=false`, `allow_destroy=false` y `build_client_artifacts=false`. Revisa el plan antes de aprobar. Se preparan los repositorios y el clúster sin tareas ni imágenes de ECR. Se generan las credenciales de Keycloak en Secrets Manager si no existen. Ante un fallo parcial, concilia el inventario y el estado antes de volver a inicializar.

### Primera entrega

1. Tras la inicialización cambia `TF_STATE_MODE` a `remote`. Copia `api_base_url` del resumen a la variable de **repositorio** `QA_API_BASE_URL` sin barra final ni /api/v1. También figura en API Gateway → APIs → HTTP API de QA → Stages → $default → Invoke URL. El issuer se deriva añadiendo /realms/reboot. Deja vacías las variables VITE_IDENTITY_OIDC_* o hazlas coincidir con el realm y el cliente web.
2. Selecciona CI manual en dev con `target_env=qa`, `infrastructure=off`, `deploy_to_aws=true` y `allow_destroy=false`. El runner publica las cuatro imágenes verificadas de CI. Durante la preparación del plan de Keycloak abre túneles SSM, aplica los [scripts de roles](../../modules/database/scripts) con TLS y comprueba cada inicio de sesión y permiso de creación en una transacción revertida. Estos cambios SQL y la publicación en ECR preceden a la aprobación del plan de ECS. Protege también el entorno qa con revisores.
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
