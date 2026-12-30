# Recycling Service

Servicio propietario del bounded context de reciclaje. Coordina la solicitud de reciclaje de un equipo, la reserva de sus dependencias, la recepción física, el procesamiento y el cierre. No realiza físicamente la reparación, el transporte ni el reciclaje.

Escucha en el puerto `8087`, mantiene la base PostgreSQL privada `recycling_db` y publica cambios en Kafka mediante `recycling.status-changed.v1`, usando `recyclingId` como clave. Sus dependencias son Identity, Organization, Device y Publication; no comparte bases de datos con ellas.

## Configuración

Los valores entre paréntesis son los predeterminados de `src/main/resources/application.yml`.

| Variable | Uso y valor predeterminado |
| --- | --- |
| `SERVER_PORT` | Puerto HTTP (`8087`). |
| `SPRING_DATASOURCE_URL` | JDBC (`jdbc:postgresql://localhost:5437/recycling_db`). |
| `SPRING_DATASOURCE_USERNAME` | Usuario de aplicación; sin valor predeterminado. |
| `SPRING_DATASOURCE_PASSWORD` | Contraseña de aplicación; sin valor predeterminado. |
| `RECYCLING_DB_SSL_ROOT_CERT` | Certificado raíz (`/app/rds/global-bundle.pem`). |
| `KAFKA_BOOTSTRAP_SERVERS` | Brokers (`localhost:9092`). |
| `CORS_ALLOWED_ORIGINS` | Orígenes (`http://localhost:3000,http://localhost:5173`). |
| `RECYCLING_EVENT_TOPIC` | Tópico (`recycling.status-changed.v1`). |
| `RECYCLING_IDENTITY_BASE_URL` | Origen de Identity. |
| `RECYCLING_ORGANIZATION_BASE_URL` | Origen de Organization. |
| `RECYCLING_DEVICE_BASE_URL` | Origen privado de Device. |
| `RECYCLING_PUBLICATION_BASE_URL` | Origen privado de Publication. |
| `RECYCLING_CONNECT_TIMEOUT` | Timeout de conexión (`1000ms`). |
| `RECYCLING_READ_TIMEOUT` | Timeout de lectura (`2000ms`). |
| `RECYCLING_PRIVATE_ENABLED` | Llamadas privadas con workload JWT (`false`). |
| `RECYCLING_OUTBOX_ENABLED` | Publicador Outbox (`false`). |
| `RECYCLING_RECOVERY_ENABLED` | Recuperación de operaciones (`false`). |
| `RECYCLING_WORKLOAD_ISSUER` / `RECYCLING_WORKLOAD_JWKS_URI` | Emisor y JWKS workload (vacíos). |
| `RECYCLING_WORKLOAD_SUBJECT` | Sujeto workload (`reboot-recycling-service`). |
| `RECYCLING_TOKEN_DIRECTORY` | Directorio de tokens rotativos (vacío). |
| `RECYCLING_PUBLICATION_TOKEN_FILE` | Token para Publication (vacío). |
| `RECYCLING_DEVICE_TOKEN_FILE` | Token para Device (vacío). |
| `RECYCLING_ALLOW_LOCAL_DOCKER_HTTP` | HTTP local hacia Docker (`false`). |
| `RECYCLING_OIDC_ENABLED` | OIDC (`false`). |
| `RECYCLING_OIDC_ISSUER` / `RECYCLING_OIDC_AUDIENCE` / `RECYCLING_OIDC_PUBLIC_KEY` | Parámetros OIDC (vacíos). |

Flyway está habilitado y no permite `clean`. Hikari usa `3000ms` de conexión y `1000ms` de validación. Kafka usa `acks=all`, idempotencia, `max.block.ms=3000`, `request.timeout.ms=3000` y `delivery.timeout.ms=10000`. Las dependencias HTTP usan `1000ms` de conexión y `2000ms` de lectura. Una indisponibilidad puede dejar la operación pendiente para Outbox/Recovery; `202` no significa que haya terminado.

No guardes secretos en Git: usa `.env` ignorado o el gestor de secretos del entorno desplegado.

## API

Todas las rutas funcionales usan `/api/v1/recycling` y JWT. Las mutaciones requieren `Idempotency-Key` UUID; `X-Request-Id` es opcional y se conserva o genera. Las respuestas usan `{ "data": ..., "meta": { "requestId": "..." } }`. Las acciones reciben `{ "expectedVersion": n }`; el `organizationId` opcional solo selecciona ámbito y no concede permisos.

### Crear

`POST /api/v1/recycling` requiere `Authorization`, `Idempotency-Key`, `X-Request-Id` opcional y JSON:

```json
{"deviceId":"11111111-1111-1111-1111-111111111111","providerOrganizationId":"22222222-2222-2222-2222-222222222222","notes":"Equipo para reciclaje"}
```

Respuesta `201`:

```json
{"data":{"id":"33333333-3333-3333-3333-333333333333","status":"REQUESTED","version":1,"pendingAction":null},"meta":{"requestId":"req-123"}}
```

La misma clave y cuerpo devuelve `200`; una coordinación pendiente devuelve `202` con `pendingAction` no nulo.

### Consultar

`GET /api/v1/recycling/{id}` devuelve `id`, `deviceId`, `ownerId`, `providerOrganizationId`, `notes`, `status`, `version` y `pendingAction` dentro de `data`.

`GET /api/v1/recycling/{id}/history` devuelve en `data` la lista de entradas con versión, estados, actor y fecha UTC. `RecyclingController` no expone listado general ni paginación.

### Transiciones

Todas son `POST /api/v1/recycling/{id}/{action}` con `Authorization`, `Idempotency-Key`, `X-Request-Id` opcional, JSON `{ "expectedVersion": n }` y, cuando corresponde, `?organizationId=<uuid>`.

| Acción | Transición válida | Actor |
| --- | --- | --- |
| `accept` | `REQUESTED` -> `ACCEPTED` | Centro de reciclaje autorizado |
| `reject` | `REQUESTED` -> `REJECTED` | Centro autorizado |
| `receive` | `ACCEPTED` -> `RECEIVED` | Centro autorizado |
| `process` | `RECEIVED` -> `PROCESSING` | Centro autorizado |
| `complete` | `PROCESSING` -> `COMPLETED` | Centro autorizado |
| `cancel` | `REQUESTED` o `ACCEPTED` -> `CANCELLED` | Solicitante o proveedor según ámbito |

Respuesta síncrona típica `200`:

```json
{"data":{"id":"33333333-3333-3333-3333-333333333333","status":"ACCEPTED","version":2,"pendingAction":null},"meta":{"requestId":"req-123"}}
```

Si continúa una coordinación externa, la acción responde `202` con el resumen y `pendingAction`. `cancel` no es válido después de `RECEIVED`.

### Códigos HTTP

| Código | Significado |
| --- | --- |
| `200` | Consulta, transición o reintento idempotente completado. |
| `201` | Solicitud creada como `REQUESTED`. |
| `202` | Operación aceptada pero pendiente. |
| `400` | JSON, UUID, header o versión inválidos/ausentes. |
| `401` | JWT ausente o inválido. |
| `403` | Actor sin permiso o fuera de la organización requerida. |
| `404` | Solicitud inexistente o no visible para el actor. |
| `409` | Conflicto de versión, clave reutilizada, operación pendiente o recurso reservado. |
| `422` | Transición inválida o solicitud no elegible. |
| `503` | Dependencia no disponible. |

OpenAPI está en `/v3/api-docs`, Swagger UI en `/swagger-ui/index.html`, y Actuator expone `/actuator/health` y Prometheus.

## Pruebas

Estos comandos son instrucciones para el desarrollador o CI; no fueron ejecutados durante esta actualización.

```powershell
.\mvnw.cmd -pl backend/recycling-service test
.\mvnw.cmd -pl backend/recycling-service verify
```

Para E2E, con las dependencias locales disponibles:

```powershell
$env:E2E_RECYCLING = 'true'
python tests/e2e/run.py -k recycling
```

Para carga, usa una cuenta aislada propietaria de `RECYCLING_DEVICE_ID` y un centro existente:

```powershell
$env:RECYCLING_LOAD_USERNAME = 'usuario-de-carga'
$env:RECYCLING_LOAD_PASSWORD = 'contraseña-local'
$env:RECYCLING_DEVICE_ID = '11111111-1111-1111-1111-111111111111'
$env:RECYCLING_PROVIDER_ORGANIZATION_ID = '22222222-2222-2222-2222-222222222222'
k6 run -e RECYCLING_LOAD_PROFILE=smoke tests/load/recycling-load.js
```

El script mide creación con `Idempotency-Key`, consulta por ID e historial. Sus umbrales son `recycling_latency` p95 `< 2000ms`, errores inesperados `< 1%` y checks `> 99%`.
