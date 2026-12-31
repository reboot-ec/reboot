# Organization Service

Servicio REST para administrar organizaciones y sus membresías. Usa Java 17, Spring Boot, PostgreSQL, JWT y Flyway. El puerto predeterminado es `8082`.

## Variables de entorno

| Variable | Obligatoria | Valor predeterminado | Descripción |
|---|---:|---|---|
| `SERVER_PORT` | No | `8082` | Puerto HTTP del servicio |
| `SPRING_DATASOURCE_URL` | No | `jdbc:postgresql://localhost:5432/organization_db` | URL JDBC de PostgreSQL |
| `SPRING_DATASOURCE_USERNAME` | No | `postgres` | Usuario de la base de datos |
| `SPRING_DATASOURCE_PASSWORD` | No | vacío | Contraseña de la base de datos |
| `JWT_SECRET` | Sí | — | Secreto HMAC para validar JWT; debe tener al menos 32 bytes |
| `CORS_ALLOWED_ORIGINS` | No | `http://localhost:3000,http://localhost:5173` | Orígenes CORS permitidos, separados por comas |

La aplicación valida el esquema existente con Hibernate y aplica las migraciones de Flyway al iniciar. Asegúrate de que PostgreSQL esté disponible y que la base de datos exista. No guardes secretos en el repositorio ni en imágenes Docker.

## Keycloak y QA

Organization valida firma, emisor, vencimiento y audiencia `reboot-api` del access token de Keycloak. Usa REST con JSON para consultar `GET /api/v1/identity/me` y resolver el UUID de REBOOT. Reenvía el token y conserva el mismo `X-Request-Id` en los reintentos. La autorización y las membresías siguen en OrganizationDB.

- **Timeout:** 1 segundo para conectar y 2 segundos para esperar la respuesta de cada intento.
- **Retry:** Hasta dos reintentos de la consulta GET ante fallos de conexión o estados `500`, `502`, `503` y `504`, con esperas de 100 y 200 ms. Las escrituras de Organization no se reintentan.
- **Circuit breaker:** Evalúa hasta 10 llamadas lógicas, con un mínimo de 5. Abre durante 20 segundos si falla al menos el 50 % y permite dos consultas de prueba para recuperar el acceso. Las respuestas `4xx` quedan fuera del conteo.
- **Respuesta al cliente:** Un token rechazado recibe `401`. Identity indisponible o un circuito abierto devuelve `503 IDENTITY_UNAVAILABLE`. El directorio público puede consultarse sin resolver la identidad.

Configura `ORGANIZATION_OIDC_ENABLED=true`, `ORGANIZATION_OIDC_ISSUER`, `ORGANIZATION_OIDC_PUBLIC_KEY` y `ORGANIZATION_IDENTITY_BASE_URL` para ejecutar ese modo localmente. La audiencia es configurable mediante `ORGANIZATION_OIDC_AUDIENCE`. El modo local anterior usa `JWT_SECRET` con OIDC deshabilitado.

En AWS, publica la imagen de Organization con estos cambios, selecciona su etiqueta y activa `enable_organization_oidc = true` en el ambiente después de configurar Keycloak e `identity_oidc_public_key`. Terraform usa el ALB privado como destino de Identity y limita el acceso desde el grupo de seguridad de las tareas de Organization. Revisa el plan antes de aplicar.

Para validar, entra desde el perfil a **My organizations**, registra una organización y comprueba que la primera cuenta figura como `OWNER`. Comprueba que una segunda cuenta obtiene `403` al intentar editar esa organización. Repite la prueba con las apps que se vayan a publicar.

## Maven

Ejecuta estos comandos desde la raíz del repositorio:

```powershell
.\mvnw.cmd -pl backend\organization-service -am clean test
.\mvnw.cmd -pl backend\organization-service -am clean package
java -jar backend\organization-service\target\organization-service-1.0.0-SNAPSHOT.jar
```

Configura las variables de entorno antes de iniciar la aplicación. Por ejemplo, en PowerShell:

```powershell
$env:JWT_SECRET = "<secreto-de-al-menos-32-bytes>"
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://localhost:5432/organization_db"
java -jar backend\organization-service\target\organization-service-1.0.0-SNAPSHOT.jar
```

## Docker

Construye la imagen desde la raíz para incluir el reactor y la biblioteca de seguridad.

```powershell
docker build -f backend/organization-service/Dockerfile -t reboot-organization-service:local .
```

Iníciala configurando un JWT secret y la conexión a PostgreSQL:

```powershell
docker run --rm -p 8082:8082 `
  -e JWT_SECRET="<secreto-de-al-menos-32-bytes>" `
  -e SPRING_DATASOURCE_URL="jdbc:postgresql://host.docker.internal:5432/organization_db" `
  -e SPRING_DATASOURCE_USERNAME="postgres" `
  -e SPRING_DATASOURCE_PASSWORD="<contraseña>" `
  reboot-organization-service:local
```

La etapa de ejecución usa Temurin 17 JRE y corre como el usuario no-root `appuser`.

## API y Swagger

- API base: `http://localhost:8082/api/v1/organizations`
- Swagger UI: `http://localhost:8082/swagger-ui/index.html`
- OpenAPI JSON: `http://localhost:8082/v3/api-docs`

Las rutas protegidas requieren `Authorization: Bearer <JWT>`. El servicio devuelve las respuestas exitosas en el sobre `{ "data": ..., "meta": { "requestId": ... } }`.
