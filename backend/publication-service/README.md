# Publication Service

## Donación · REBOOT-91

Las rutas privadas `/api/v1/internal/publications/{id}/donation-eligibility` y `/api/v1/internal/publications/{id}/donation-holds/{attemptId}` con su subruta `/closure` requieren JWT RS256 de workload. Mantener `donation.enabled=false` hasta verificar HTTPS privado, exclusión de API Gateway, credenciales y migraciones. No publicar estas rutas en Swagger público. Usar azp `reboot-donation-service`, sub de servicio propio, audiencia exacta, iat, exp y vigencia máxima de cinco minutos.

Aplicar Device V5 antes de Publication V4. Revisar anuncios previos sin revisión acreditada. Definir `donation.issuer`, `donation.jwks-uri`, `donation.audience`, `donation.subject` y `donation.device-token-file`. El archivo montado debe contener un JWT rotado externamente de `reboot-publication-service` para `device:eligibility:donation`. Donation usa `publication:eligibility:donation`, `publication:hold:donation` y `publication:close:donation`. Liberar Device primero. Ante fallo de verificación conservar HELD y consultar GET. CLOSED es permanente.

Consultar los parámetros, respuestas, métricas y recuperación en `reboot-documentation/microservices/publication-service/donation-contracts.md`.

Servicio REST para borradores y publicaciones. Usa Java 17, Spring Boot 3.2.5,
PostgreSQL 16, Flyway y Hibernate. Mantiene una base independiente
(`publication_db`); los UUID de dispositivos y propietarios son referencias
externas y no tienen claves foráneas hacia otras bases. Publicar/cerrar/cancelar
escribe un evento en el Outbox dentro de la misma transacción. Un productor
independiente lo envía a Kafka después del commit.

## Desarrollo local con Docker Compose

Completa las variables `PUBLICATION_*` de `.env` con credenciales locales. El
ejemplo de `.env.example` contiene solo valores de reemplazo. Desde la raíz:

```powershell
$publicationCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.publication.yml')
docker compose @publicationCompose config --quiet
docker compose @publicationCompose up -d kafka-topics
docker compose @publicationCompose up -d --build --wait publication-service
Invoke-RestMethod http://127.0.0.1:8084/actuator/health
docker compose @publicationCompose ps publication-service publication-db
```

PostgreSQL expone el puerto 5435 y el servicio el 8084, ambos solo en loopback.
El volumen `publication_data` conserva la base al detener los contenedores. El
script de inicialización crea un rol de aplicación separado del administrador;
solo se ejecuta al inicializar un volumen vacío. Para detenerlos sin borrar los
datos, usa:

```powershell
docker compose @publicationCompose stop publication-service publication-db
```

| Variable | Uso |
|---|---|
| `PUBLICATION_DB_NAME` | Nombre de la base; predeterminado `publication_db`. |
| `PUBLICATION_DB_USER` | Rol de aplicación; predeterminado `publication_user`. |
| `PUBLICATION_DB_PASSWORD` | Contraseña local del rol de aplicación. |
| `PUBLICATION_DB_ADMIN_USER` | Administrador de inicialización; predeterminado `pub_admin`. |
| `PUBLICATION_DB_ADMIN_PASSWORD` | Contraseña local del administrador. |
| `PUBLICATION_DB_HOST_PORT` | Puerto PostgreSQL publicado; predeterminado `5435`. |
| `PUBLICATION_HOST_PORT` | Puerto HTTP publicado; predeterminado `8084`. |
| `PUBLICATION_JWT_SECRET` | Secreto HS256 de al menos 32 bytes. Sin configurar, todas las rutas protegidas rechazan el token. |

## Base aislada para pruebas de integración

Las pruebas de integración de Publication usan una base separada de la base
local de desarrollo. La base `publication_test_db` se expone solo en
`127.0.0.1:15435` y conserva sus datos en el volumen independiente
`publication_test_data`; no usa `publication_data`.

Define `PUBLICATION_TEST_DB_USER` y `PUBLICATION_TEST_DB_PASSWORD` con
credenciales locales de prueba. No reutilices credenciales de producción.
Desde la raíz, inicia únicamente la base de pruebas:

```powershell
$publicationTestCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.publication-test.yml')
docker compose @publicationTestCompose up -d --wait publication-test-db
$env:PUBLICATION_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:15435/publication_test_db?sslmode=disable'
.\mvnw.cmd -B -ntp -pl backend\publication-service -am clean verify
```

The initialization role script runs only when `publication_test_data` is empty.
Stopping or recreating the test service does not touch `publication_data`.

Para configurar OIDC en vez de HS256, define `publication.jwt.oidc-enabled`,
`publication.jwt.issuer`, `publication.jwt.audience` y
`publication.jwt.public-key` en el despliegue. La clave RSA/certificado debe
estar codificada en Base64. En HS256 el `sub` debe coincidir con el UUID
devuelto por Identity. En OIDC la identidad local procede de Identity.

## CORS

Define `CORS_ALLOWED_ORIGINS` en el entorno o en el archivo `.env` de Compose
con orígenes exactos separados por comas. El valor predeterminado es
`http://localhost:3000,http://localhost:5173`. Si copiaste `.env.example`, su lista reemplaza estos valores.

Se permiten GET, POST, PATCH y OPTIONS con las cabeceras `Authorization`,
`Content-Type` y `X-Request-Id`. El navegador puede leer `X-Request-Id`.
El preflight se procesa sin token. Las rutas protegidas siguen exigiendo autenticación.

## API y autorización

OpenAPI/Swagger UI está disponible en `/swagger-ui/index.html`; el documento
OpenAPI está en `/v3/api-docs`.

| Método y ruta | Comportamiento |
|---|---|
| `POST /api/v1/publications` | Crea un borrador personal u organizacional. El actor procede del JWT y de Identity. |
| `GET /api/v1/publications` | Busca publicaciones `PUBLISHED` con filtros opcionales `type`, `category`, `location`, `page` y `pageSize`. |
| `GET /api/v1/publications/mine` | Lista las publicaciones personales del usuario autenticado; filtra por `status` y `type`. |
| `GET /api/v1/publications/{id}` | Devuelve una publicación publicada o un borrador propio; los recursos privados de terceros responden 404. |
| `PATCH /api/v1/publications/{id}` | Edita solo publicaciones propias en `DRAFT` o `PENDING_CONFIRMATION`. |
| `POST /api/v1/publications/{id}/confirm-ai-draft` | Confirma revisión por el usuario de un borrador IA propio. |
| `POST /api/v1/publications/{id}/publish` | Publica el borrador propio; exige confirmación cuando fue generado por IA. |
| `POST /api/v1/publications/{id}/close` | Retira una publicación publicada. |
| `POST /api/v1/publications/{id}/cancel` | Cancela un borrador o publicación propia. |

Las rutas de consulta pública solo muestran publicaciones `PUBLISHED`. Los
conflictos de estado, el índice parcial de publicación activa por dispositivo y
el bloqueo optimista (`version`) se comunican como `409`. La API aún no permite modificar medios.

## Autorización y comunicación

Configura `PUBLICATION_IDENTITY_BASE_URL`, `PUBLICATION_ORGANIZATION_BASE_URL`
y `PUBLICATION_DEVICE_BASE_URL` como orígenes HTTPS. Por defecto solo se admite HTTP en loopback.
El complemento local activa `PUBLICATION_ALLOW_LOCAL_DOCKER_HTTP=true` y admite
únicamente estos destinos HTTP adicionales, cada uno para su dependencia en `services-network`:
`http://identity-service:8081`, `http://organization-service:8082` y `http://device-service:8083`.
Para incluirlos, añade `-f tests/e2e/compose.yml -f infrastructure/docker/compose.device.yml`
a la configuración de Compose de Publication.
Se propagan el bearer y el ID de solicitud sin redirecciones. Cada consulta
tiene 1 s para conectar y 2 s de lectura. Un fallo de verificación devuelve
503. Se rechazan credenciales inválidas con 401 y permisos insuficientes con 403.

El borrador admite deviceId ausente o nulo. PATCH permite asociarlo una vez
en DRAFT. Publicar sin dispositivo devuelve 409 DEVICE_REQUIRED. Al asociar y
al publicar se comprueban el ámbito, el estado ACTIVE y la condición.
Una membresía ACTIVE permite leer con MEMBER, ADMIN u OWNER y escribir con
ADMIN u OWNER. La lista `mine` sigue siendo personal.

```mermaid
flowchart LR
  P[Publication] -->|me| I[Identity]
  P -->|members| O[Organization]
  P -->|publication-access| D[Device]
  D -->|Outbox| K[Kafka]
  K -->|Inbox| P
  P -->|Outbox| K
```

## Entrega y consistencia

Configura `KAFKA_BOOTSTRAP_SERVERS`. El servicio HTTP y su readiness dependen
de PostgreSQL y pueden funcionar sin broker. El override Compose de Publication
añade el topic común, los topics anteriores (conservados para compatibilidad),
los temas de entrada de Device y la DLT al inicializador local. En otros
entornos deben existir antes de habilitar el flujo.

* Salida por el topic único `reboot.publication.events.v1`, con clave
  publicationId, eventId, eventType, occurredAt y data con publicationId,
  publicationType, status y version. Los valores de `eventType` siguen siendo
  `publication.published.v1`, `publication.closed.v1` y
  `publication.cancelled.v1`. Las filas Outbox pendientes guardadas con los
  topics anteriores se reenvían al topic común; el Outbox registra el nuevo
  destino al confirmar el ack. No se eliminan los topics anteriores ni sus datos.
  Cada réplica bloquea la primera fila pendiente por anuncio con SKIP LOCKED.
  Solo se marca tras acks=all. El reintento exponencial espera de 1 a 256 s.
  Al décimo fallo se conserva la fila con next_attempt_at infinito y se
  bloquean los eventos posteriores del mismo anuncio. Tras corregir la causa,
  ejecutar en PublicationDB con el UUID revisado como parámetro de psql
  (event_id). El contador se conserva y otro fallo vuelve a pausar el evento.

  ```sql
  UPDATE publication_outbox SET next_attempt_at = CURRENT_TIMESTAMP
  WHERE event_id = :'event_id' AND published_at IS NULL AND next_attempt_at = 'infinity';
  ```

  Una caída entre acuse y commit puede repetir el mismo eventId. Los
  consumidores deben deduplicar por eventId y comparar version ante reintentos
  o entregas fuera de orden.
* Entrada por `device.archived.v1` y `device.condition-updated.v1` en el grupo
  `publication-device-v1`. El Inbox, la versión observada, la cancelación de
  anuncios activos y su Outbox se confirman juntos antes del offset por registro.
  Los fallos transitorios se reintentan tras 1, 2 y 4 s. Los mensajes inválidos
  o con reintentos agotados pasan a publication.device-events.dlt.v1. Si falla
  el acuse de la DLT se mantiene el offset pendiente. Revisar la DLT y reenviar
  al tema original con la misma clave y eventId tras resolver la causa.
  Hasta entonces puede quedar pendiente la invalidación del anuncio.
* REST y Kafka serializan la observación por dispositivo en PublicationDB.
  Un evento anterior o igual a la versión ya verificada no invalida un anuncio
  nuevo. El archivo es terminal. Si Device archiva después de la consulta,
  puede haber visibilidad temporal hasta consumir el evento. La convergencia
  depende de que Kafka conserve y entregue los eventos.

## Persistencia y pruebas

Flyway aplica V1, V2 y `V3__device_observations.sql`. Hibernate usa `ddl-auto=validate`.
Las migraciones crean las publicaciones, sus medios, el
outbox y el registro de eventos consumidos documentados. Incluye checks de
tipos/estados/precio/orden/reintentos, índices de consulta y el índice único
parcial que limita a un anuncio activo por dispositivo, además de bloqueo
optimista para modificaciones concurrentes. El único FK es de
`publication_media` a `publications`, dentro de PublicationDB.

Las pruebas unitarias se ejecutan sin base de datos. Las pruebas Failsafe apuntan únicamente a una base PostgreSQL local de
loopback, inician la aplicación, validan migraciones y health check, y
comprueban persistencia, restricciones, bloqueo optimista, aislamiento de
acceso, transacciones Inbox/Outbox y recuperación de eventos. Los escenarios
Kafka cubren publicación de eventos, duplicados y versiones fuera de orden,
reintentos del Outbox hasta `infinity`, recuperación, y mensajes inválidos en
la DLT. Los datos se generan con UUID aleatorios; los IT limpian sus registros
al finalizar. Primero inicia la base local:

```powershell
$publicationCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.publication-test.yml')
docker compose @publicationCompose up -d --wait publication-test-db
$env:PUBLICATION_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:15435/publication_test_db?sslmode=disable'
$env:PUBLICATION_TEST_DB_USER = 'publication_user'
$publicationTestPassword = Read-Host 'Publication test database password' -AsSecureString
$env:PUBLICATION_TEST_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $publicationTestPassword).Password
.\mvnw.cmd -B -ntp -pl backend\publication-service -am clean verify
Remove-Item Env:PUBLICATION_TEST_DB_PASSWORD, Env:PUBLICATION_TEST_DB_USER, Env:PUBLICATION_TEST_JDBC_URL
```

Para incluir la integración de mensajería define `PUBLICATION_TEST_KAFKA`
antes de verify, por ejemplo `127.0.0.1:9092`. Usa una base y un broker
exclusivos de pruebas con `reboot.publication.events.v1`, los temas de entrada
de Device y la DLT. La prueba conserva registros y eventos, usa JWT firmado y
simula los tres servicios por HTTP local.

Comandos de validación desde la raíz:

```powershell
.\mvnw.cmd -pl backend\publication-service -am clean test
.\mvnw.cmd -B -ntp -pl backend\publication-service -am clean verify
```

`clean test` ejecuta pruebas unitarias, funcionales y de seguridad sin
PostgreSQL. `clean verify` añade los IT de PostgreSQL si se configuraron las
variables anteriores; `PublicationMessagingIT` se omite si
`PUBLICATION_TEST_KAFKA` no apunta a un broker local. También puede ejecutar
el viaje Identity → Organization → Device → Publication, incluida la
verificación del evento en Kafka, con `python tests/e2e/run.py` (vea la
[guía E2E](../../tests/e2e/README.md)). Los perfiles k6 locales están en
`tests/load/publication-load.js` y se documentan en la
[guía de carga](../../tests/load/README.md). Ambos flujos escriben datos
sintéticos persistentes: ejecútelos solo contra entornos locales y aislados.

## QA y Production (ECS/RDS)

Las configuraciones Terraform existentes ya definen una base RDS separada
`publication_db`, el usuario administrador `pub_admin`, el usuario de
aplicación `publication_user`, el contenedor en el puerto 8084 y
`/actuator/health`. ECS inyecta `SPRING_DATASOURCE_URL`,
`SPRING_DATASOURCE_USERNAME` y `SPRING_DATASOURCE_PASSWORD`; los valores
sensibles se gestionan mediante Secrets Manager. La imagen incluye el bundle
público de Amazon RDS y usa `sslmode=verify-full` para verificar certificado y
hostname. No introduzcas credenciales reales en `.env.example`, archivos
versionados o argumentos de build.

Construye la imagen desde la raíz:

```powershell
docker build -f backend/publication-service/Dockerfile .
```
