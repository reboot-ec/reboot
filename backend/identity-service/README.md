# Identity Service

## REBOOT-89 · Operación restringida

Solo el operador autorizado de Identity debe ejecutar el lote en un proceso aislado, con acceso a la base de Identity ya migrada y al manifiesto aprobado de solo lectura. Limita los permisos de ejecución y de lectura del archivo al operador. El campo `reviewer` documenta la revisión y no concede acceso.

Configura el entorno habitual de Identity y `SPRING_PROFILES_ACTIVE=classification-review`. Usa un arreglo JSON con una decisión por ID. Para marcar conflicto usa `expected=PENDING`, `outcome=CONFLICT` y `category=null`. Para verificar acepta origen `PENDING` o `CONFLICT` y categoría `INDIVIDUAL` u `ORGANIZATIONAL`. Usa una referencia nueva por decisión. Omite cuentas sin evidencia.

```json
[{"id":"00000000-0000-4000-8000-000000000001","expected":"PENDING","outcome":"VERIFIED","category":"INDIVIDUAL","reviewer":"reviewer-1","evidence":"case-1"}]
```

```sh
java -jar "$IDENTITY_JAR" --manifest="$MANIFEST"
java -jar "$IDENTITY_JAR" --manifest="$MANIFEST" --apply
```

Ejecuta primero la vista previa y coteja los totales. Aplica solo el mismo archivo aprobado. Cada cuenta tiene su propia transacción. Ante `INVALID`, `STALE` o `ERROR`, revisa los resultados antes de reintentar. Las decisiones idénticas devuelven `REPLAY`. Retira el perfil al terminar.

### Verificación de invitaciones

En QA usa [el realm de Keycloak](../../infrastructure/docker/keycloak/qa-realm.json). En un realm persistido configura el cliente confidencial `reboot-organization-invitations` y su cuenta de servicio siguiendo el JSON. Asigna el scope opcional `invitation:verify` solo a ese cliente. Comprueba con un token de 120 s el sujeto de servicio, `azp`, scope y audiencia. Guarda el secreto generado en Secrets Manager.

En QA y PROD omite `invitation_workload` hasta verificar la red. Para activar la excepción configura por entorno ese objeto de Terraform con `allow_private_http = true`, `subject` (el `sub` de la cuenta de servicio) y `client_secret_arn` (ARN de un secreto dedicado que contiene solo el valor del secreto). Comprueba que el rol de ejecución de ECS puede leerlo. Habilita el realm de Keycloak y verifica los siguientes valores que recibe ECS.

- Ambos servicios requieren `INVITATION_ISSUER` (URL HTTPS del realm) e `INVITATION_CLIENT_ID=reboot-organization-invitations`.
- Identity requiere `INVITATION_JWKS_URI` (URL HTTPS del realm seguida de `/protocol/openid-connect/certs`), `INVITATION_AUDIENCE=reboot-identity` e `INVITATION_SUBJECT` (valor exacto de `sub`).
- Solo Organization recibe `INVITATION_CLIENT_SECRET` desde Secrets Manager. El token y las claves JWKS requieren HTTPS. Con OIDC y la excepción activa, el perfil usa la URL HTTPS de API Gateway.
- La verificación exige HTTPS por defecto. Solo con `INVITATION_ALLOW_PRIVATE_HTTP=true` se acepta HTTP al origen exacto del ALB interno, fijado en `INVITATION_IDENTITY_BASE_URL` e `INVITATION_TRUSTED_ORIGIN`. La regla permite `POST /api/v1/internal/invitation-eligibility` sin ruta en API Gateway. No se siguen redirecciones.

Antes de activar, verifica la salida HTTPS de Organization e Identity hacia el emisor y JWKS. Las rutas privadas y los endpoints AWS declarados no proporcionan esa salida. El ALB comparte el puerto 80 con el VPC Link. Los grupos de seguridad no aíslan la ruta por aplicación. HTTP expone el token, el ID y la respuesta a interceptación o modificación en tránsito. Migra a TLS de extremo a extremo y retira la excepción cuando sea posible. Ante fallos de verificación se mantiene el 503.

En CI, Backend Integration Tests inicia PostgreSQL para Identity y ejecuta la migración V8 → V9. La prueba se omite sin las variables de la base efímera del runner.

Servicio REST de perfiles, roles y autenticación de REBOOT. Persiste en IdentityDB (PostgreSQL). El modo OIDC usa cuentas propias de Keycloak. El modo local permite la transición de los clientes existentes.

## Runtime y health checks

- Puerto local predeterminado: `8081` (`SERVER_PORT`).
- ALB/ECS pueden consultar `GET /actuator/health`, `/actuator/health/liveness` y `/actuator/health/readiness`. La respuesta no expone detalles ni componentes de health.
- Swagger UI local: <http://localhost:8081/swagger-ui/index.html>. OpenAPI JSON: <http://localhost:8081/v3/api-docs>.

## Variables de entorno de la aplicación

Configura las variables en el task definition de ECS. Usa AWS Secrets Manager o un mecanismo seguro de secretos para contraseñas y claves; no las incluyas en imágenes, build arguments, archivos versionados ni logs.

| Variable | Requerida en AWS | Uso y valor predeterminado |
|---|---:|---|
| `SERVER_PORT` | No | Puerto HTTP. Predeterminado `8081`, tambi?n utilizado por ECS y el ALB en QA. |
| `SPRING_DATASOURCE_URL` | Sí | JDBC URL del endpoint RDS de IdentityDB. En desarrollo: `jdbc:postgresql://localhost:5432/identity_db`. |
| `SPRING_DATASOURCE_USERNAME` | Sí | Usuario de IdentityDB. La configuración local usa `postgres`; el Terraform actual declara `identity_admin`. |
| `SPRING_DATASOURCE_PASSWORD` | Sí | Contraseña de IdentityDB; sin contraseña predeterminada. Se corresponde con el secreto `identity_db_password` de Terraform. |
| `JWT_SECRET` | Solo modo local | Clave de firma JWT. Provee una clave fuerte y privada desde Secrets Manager. |
| `JWT_ACCESS_EXPIRATION_MS` | No | Vigencia del access token en milisegundos. Predeterminado `900000`. |
| `JWT_REFRESH_EXPIRATION_MS` | No | Vigencia del refresh token en milisegundos. Predeterminado `604800000`. |
| `CORS_ALLOWED_ORIGINS` | Sí | Orígenes aprobados del frontend separados por comas. El valor predeterminado solo cubre localhost. |
| `IDENTITY_OIDC_ENABLED` | No | Activa Keycloak si vale `true`. Predeterminado `false`. |
| `IDENTITY_OIDC_ISSUER` | Con OIDC | Emisor HTTPS exacto del realm, tal como aparece en el token. |
| `IDENTITY_OIDC_JWK_SET_URI` | Una fuente de claves con OIDC | URL JWKS HTTPS accesible desde Identity. |
| `IDENTITY_OIDC_PUBLIC_KEY` | Alternativa a JWKS con OIDC | Clave pública RSA o certificado de firma X.509 en DER codificado en base64. Admite `x5c[0]` del JWK de firma activo. |
| `IDENTITY_OIDC_AUDIENCE` | No | Audiencia esperada del token. Predeterminado `reboot-api`. |
| `SMTP_HOST` | Para recuperación por email | Host SMTP. Predeterminado `localhost`. |
| `SMTP_PORT` | Para recuperación por email | Puerto SMTP. Predeterminado `587`. |
| `SMTP_USERNAME` | Según proveedor SMTP | Usuario SMTP; predeterminado vacío. |
| `SMTP_PASSWORD` | Según proveedor SMTP | Contraseña SMTP; predeterminada vacía. |
| `SMTP_AUTH` | No | Activa autenticación SMTP. Predeterminado `false`. |
| `SMTP_STARTTLS` | No | Activa STARTTLS. Predeterminado `true`. |
| `SMTP_FROM` | Para recuperación por email | Remitente de los emails; predeterminado `no-reply@reboot.local`. |
| `PASSWORD_RESET_URL` | Para recuperación por email | URL del frontend que recibe el token de recuperación; predeterminada `http://localhost:3000/reset-password`. |
| `PASSWORD_RESET_EXPIRATION_MS` | No | Vigencia del token de recuperación en milisegundos. Predeterminado `1800000` (30 minutos). |

## Keycloak y comunicación

Configura en el realm existente un cliente público con Authorization Code y PKCE S256, URIs exactas y un mapper de audiencia `reboot-api` para el access token. Para el registro web, activa **User registration** y **Verify email**, configura el SMTP del realm y conserva los scopes `profile` y `email`. El access token debe incluir `email_verified`, `email`, `name` y `preferred_username`.

Identity verifica firma, emisor, audiencia y vencimiento y resuelve el perfil por `(iss, sub)`. En el primer acceso con correo verificado, crea el perfil y el vínculo en la misma transacción y asigna el rol básico cuando está configurado. Si el correo o nombre de usuario ya existe, un administrador debe comprobar la titularidad antes de vincular la cuenta al UUID existente. Los perfiles vinculados conservan sus roles y los perfiles inactivos siguen rechazándose. Keycloak gestiona las credenciales y las sesiones.

Elige una sola fuente de claves. Usa JWKS HTTPS cuando ECS tenga conectividad. Si las tareas privadas no pueden alcanzar el issuer, fija para la prueba de QA la clave pública obtenida por HTTPS de la distribución de confianza. En ese caso, actualiza la clave y vuelve a desplegar si Keycloak rota la clave de firma. El Dockerfile admite como argumentos estos valores públicos de configuración para usar la definición ECS existente. Por ejemplo, desde la raíz:

```powershell
docker build -f backend/identity-service/Dockerfile -t reboot/identity-service:qa-oidc `
  --build-arg IDENTITY_OIDC_ENABLED=true `
  --build-arg "IDENTITY_OIDC_ISSUER=$issuer" `
  --build-arg "IDENTITY_OIDC_PUBLIC_KEY=$signingCertificate" .
```

`$signingCertificate` es `x5c[0]` de la clave RSA activa con uso `sig`, obtenida del JWKS HTTPS del realm. Verifica el `kid` activo en Keycloak antes de seleccionarla. En QA, aplica Flyway y comprueba `GET /api/v1/identity/me` con un perfil vinculado y un access token del cliente. La respuesta debe contener el UUID existente. Organization mantiene su contrato actual hasta su propia migración.

## Resiliencia de la notificación

Identity envía el aviso a n8n mediante un POST asíncrono autenticado por `X-Reboot-Webhook-Key`. Usa `N8N_WEBHOOK_ENABLED`, `N8N_LOGIN_WEBHOOK_URL` y `N8N_LOGIN_WEBHOOK_KEY` de la configuración actual. En modo local, encola tras confirmar la transacción. En modo OIDC, la primera petición autenticada con un `sid` del emisor permite un intento de correo. La clave única en PostgreSQL evita duplicados entre réplicas.

El envío tiene timeouts de conexión y lectura de 1 y 2 segundos, una cola acotada y un Circuit Breaker. El circuito abre si fallan al menos el 50 % de cinco llamadas y prueba la recuperación con una llamada tras 15 segundos. Los fallos de correo y el rechazo de la cola dejan disponible la autenticación. La entrega es de mejor esfuerzo y la cola de trabajo no es persistente. Kafka, RabbitMQ y DLQ se reservan para flujos que necesiten entrega independiente y reintentos.

## Variables de Terraform

Consulta la [gu?a de despliegue de QA](../../infrastructure/terraform/environments/qa/README.md). QA inyecta la contrase?a de IdentityDB y el JWT desde Secrets Manager. QA usa autenticaci?n local y deja el indicador SMTP fuera del health check. Configura `MANAGEMENT_HEALTH_MAIL_ENABLED=true` cuando quieras incluir el estado de un SMTP configurado en Actuator.

## Build y pruebas

Ejecuta estos comandos desde la raíz del repositorio:

```powershell
.\mvnw.cmd -pl backend\identity-service -am clean test
.\mvnw.cmd -pl backend\identity-service -am clean package -DskipTests
```

## Docker

El contexto de build es la raíz del monorepo para reutilizar su Maven Wrapper. El Dockerfile copia únicamente el wrapper, el POM y fuentes de producción; `.dockerignore` excluye `.env`, certificados y otros secretos del contexto. La etapa de ejecución usa JRE Java 17 y el usuario no-root `appuser`.

```powershell
docker build -f backend/identity-service/Dockerfile -t reboot/identity-service:local .
```

Ejemplo local (sustituye los placeholders mediante variables de entorno seguras):

```powershell
docker run --rm -p 8081:8081 `
  -e SERVER_PORT=8081 `
  -e SPRING_DATASOURCE_URL="jdbc:postgresql://host.docker.internal:5432/identity_db" `
  -e SPRING_DATASOURCE_USERNAME="postgres" `
  -e SPRING_DATASOURCE_PASSWORD="$env:SPRING_DATASOURCE_PASSWORD" `
  -e JWT_SECRET="$env:JWT_SECRET" `
  reboot/identity-service:local
```

## Publicar en Amazon ECR

Requiere Docker y AWS CLI configurados con credenciales IAM de mínimo privilegio para ECR. Los siguientes valores son inputs del flujo de publicación, no variables de la aplicación:

| Variable de entorno | Uso |
|---|---|
| `AWS_REGION` | Región de ECR; debe coincidir con `TF_VAR_aws_region`. |
| `AWS_ACCOUNT_ID` | ID de la cuenta, normalmente obtenido con `aws sts get-caller-identity`. |
| `ECR_REPOSITORY` | Nombre del repositorio ECR, por ejemplo `reboot-identity-service`. |
| `IMAGE_TAG` | Tag inmutable de release, por ejemplo el SHA del commit. |
| `AWS_PROFILE` | Opcional; perfil local de AWS CLI. En ECS usa un task execution role en vez de este perfil. |

Ejecuta desde la raíz del repositorio en PowerShell:

```powershell
$env:AWS_REGION = "us-east-1"
$env:AWS_ACCOUNT_ID = aws sts get-caller-identity --query Account --output text
$env:ECR_REPOSITORY = "reboot-identity-service"
$env:IMAGE_TAG = "latest"
$registry = "$env:AWS_ACCOUNT_ID.dkr.ecr.$env:AWS_REGION.amazonaws.com"

aws ecr create-repository --repository-name $env:ECR_REPOSITORY --region $env:AWS_REGION
aws ecr get-login-password --region $env:AWS_REGION |
  docker login --username AWS --password-stdin $registry
docker build -f backend/identity-service/Dockerfile -t reboot/identity-service:local .
docker tag reboot/identity-service:local "$registry/$env:ECR_REPOSITORY:$env:IMAGE_TAG"
docker push "$registry/$env:ECR_REPOSITORY:$env:IMAGE_TAG"
```
