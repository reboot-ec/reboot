# Recycling Service

Servicio de coordinación del ciclo de reciclaje de equipos electrónicos. Usa
Java 17, Spring Boot 3.2.5, PostgreSQL 16, Flyway y Kafka. La base es privada
(`recycling_db`) y el servicio escucha en el puerto 8087.

## Arranque local

Completa las variables `RECYCLING_*` de `.env` con credenciales locales y
levanta el complemento desde la raíz del monorepo:

```powershell
$recyclingCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.recycling.yml')
docker compose @recyclingCompose up -d --build --wait recycling-service
Invoke-RestMethod http://127.0.0.1:8087/actuator/health
```

El complemento publica PostgreSQL en `127.0.0.1:5438` y HTTP en
`127.0.0.1:8087`. El volumen `recycling_data` conserva los datos. Flyway
crea el esquema al iniciar una base vacía.

## Variables principales

| Variable | Uso |
|---|---|
| `RECYCLING_DB_NAME` | Base PostgreSQL; predeterminado `recycling_db`. |
| `RECYCLING_DB_USER` | Rol de aplicación; predeterminado `recycling_user`. |
| `RECYCLING_DB_PASSWORD` | Contraseña del rol de aplicación. |
| `RECYCLING_DB_ADMIN_PASSWORD` | Contraseña usada al inicializar PostgreSQL. |
| `RECYCLING_DB_HOST_PORT` | Puerto PostgreSQL publicado; predeterminado `5438`. |
| `RECYCLING_HOST_PORT` | Puerto HTTP publicado; predeterminado `8087`. |
| `RECYCLING_IDENTITY_BASE_URL` | Origen de Identity. |
| `RECYCLING_ORGANIZATION_BASE_URL` | Origen de Organization. |
| `RECYCLING_DEVICE_BASE_URL` | Origen privado de Device. |
| `RECYCLING_PUBLICATION_BASE_URL` | Origen privado de Publication. |
| `RECYCLING_PRIVATE_ENABLED` | Habilita llamadas privadas con workload JWT. |
| `RECYCLING_WORKLOAD_ISSUER` / `RECYCLING_WORKLOAD_JWKS_URI` | Emisor y JWKS RS256 de workload. |
| `RECYCLING_TOKEN_DIRECTORY` | Directorio de tokens rotativos por archivo. |
| `RECYCLING_OIDC_ENABLED` / `RECYCLING_OIDC_ISSUER` / `RECYCLING_OIDC_AUDIENCE` / `RECYCLING_OIDC_PUBLIC_KEY` | Configuración OIDC RS256. |
| `KAFKA_BOOTSTRAP_SERVERS` | Broker Kafka; predeterminado local `localhost:9092`. |

Los tiempos de dependencias son 1000 ms para conexión y 2000 ms para lectura.
No guardes secretos en el repositorio; usa `.env` ignorado o el gestor de
secretos del entorno desplegado.

## API

Todas las rutas funcionales usan `/api/v1/recycling`, JWT y `Idempotency-Key`
UUID en mutaciones.

| Método y ruta | Operación |
|---|---|
| `POST /api/v1/recycling` | Crea una solicitud `REQUESTED`. |
| `GET /api/v1/recycling/{id}` | Consulta una solicitud autorizada. |
| `GET /api/v1/recycling/{id}/history` | Consulta su historial. |
| `POST /api/v1/recycling/{id}/accept` | Acepta y coordina reserva/hold. |
| `POST /api/v1/recycling/{id}/reject` | Rechaza antes de aceptación. |
| `POST /api/v1/recycling/{id}/receive` | Confirma recepción física. |
| `POST /api/v1/recycling/{id}/process` | Inicia procesamiento. |
| `POST /api/v1/recycling/{id}/complete` | Verifica cierre y completa el reciclaje. |
| `POST /api/v1/recycling/{id}/cancel` | Cancela antes de `RECEIVED`. |

OpenAPI está disponible en `/v3/api-docs` y Swagger UI en
`/swagger-ui/index.html`. El evento Kafka usa el tópico
`recycling.status-changed.v1` y la clave `recyclingId`.
