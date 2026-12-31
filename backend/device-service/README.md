# Device Service

## Donación · REBOOT-91

Las rutas privadas `/api/v1/internal/devices/{id}/donation-eligibility` y `/api/v1/internal/devices/{id}/reservations/{reservationId}` con su subruta `/transfers/{transferId}` requieren JWT RS256 de workload. Mantener `donation.enabled=false` hasta verificar HTTPS privado, exclusión de API Gateway, credenciales y migraciones. No publicar estas rutas en Swagger público. Usar azp `reboot-donation-service`, sub de servicio propio, audiencia exacta, iat, exp y vigencia máxima de cinco minutos.

Flyway V5 añade revisión de titularidad desde 1, consentimiento y evidencia de transferencia. Conservar `reservation.issuer`, `reservation.jwks-uri`, `reservation.audience` y las credenciales de Repair. Definir `reservation.donation.subject` y `reservation.publication.subject` distintos. Donation usa `device:eligibility:donation`, `device:reserve:donation` y `device:transfer:donation`. Publication solo puede leer elegibilidad con azp `reboot-publication-service`. Para adquirir y transferir por primera vez enviar `X-Requester-Authorization` con Bearer del donante o representante receptor respectivamente. Reintentar con los mismos identificadores tras consultar la prueba. No liberar COMPLETED.

Consultar los parámetros, respuestas, métricas y recuperación en `reboot-documentation/microservices/device-service/donation-contracts.md`.

## Reservas internas de equipos

Flyway V4 conserva las identidades sin caducidad. El índice parcial permite una reserva activa por equipo.
Reservar y archivar bloquean la misma fila de `devices`. El archivo responde 409 `DEVICE_RESERVED` si existe
una reserva activa. Toda futura transferencia deberá aplicar ese mismo bloqueo y control antes de cambiar titular.
Las reservas no generan historial ni Outbox del equipo.

### Activación privada

Mantén la ruta fuera de API Gateway. Antes de activar, verifica TLS de extremo a extremo, acceso privado
restringido a Repair y salida HTTPS al emisor y JWKS. Los endpoints privados de AWS de REBOOT-89 no garantizan
esa salida. El ALB HTTP compartido con VPC Link no aísla rutas. No reutilices la excepción HTTP de invitaciones.
Excluye ambos encabezados Bearer y los parámetros de consulta de registros y trazas.

Configura en Device `RESERVATION_ISSUER` y `RESERVATION_JWKS_URI` con URLs HTTPS de confianza,
`RESERVATION_AUDIENCE=reboot-device`, `RESERVATION_SUBJECT` con el sub exacto de la cuenta de servicio
y `RESERVATION_CLIENT_ID` con su azp. Sin configuración completa la verificación queda deshabilitada y deniega acceso.
Asigna solo a ese cliente confidencial el scope `device:reserve:repair`. Repair custodia su secreto y obtiene
tokens RS256 con iat y exp, de hasta 300 segundos. Mantén estable el sub para recuperar operaciones pendientes.

### Contrato y recuperación

Antes de enviar, persiste un UUID de reserva nuevo y su vínculo completo. Usa sin cuerpo
`/api/v1/internal/devices/{deviceId}/reservations/{reservationId}?purpose=REPAIR&operationId={uuid}&requesterId={uuid}`.
Incluye `Authorization: Bearer <workload>` y un `X-Request-Id` opaco. PUT requiere además
`X-Requester-Authorization: Bearer <usuario>` del titular personal activo, verificado e INDIVIDUAL.
Device valida el JWT en el modo configurado y consulta Identity. GET y DELETE solo requieren el servicio autorizado.

| Método | Resultado |
| --- | --- |
| PUT | 201 ACTIVE o 200 al repetir. 409 DEVICE_ARCHIVED, DEVICE_RESERVED o RESERVATION_CLOSED. |
| GET | 200 con estado confirmado o 404 si no existe. |
| DELETE | 200 RELEASED, CANCELLED si llega antes de PUT, o el resultado terminal anterior. |

`data` incluye reservationId, deviceId, purpose, operationId, requesterId, serviceSubject, state y tiempos UTC
createdAt, acquiredAt y closedAt. Un vínculo distinto devuelve 409 RESERVATION_MISMATCH. Detén reintentos
ante conflictos definitivos, 403 o 422. Renueva credenciales ante 401.

Tras timeout, respuesta perdida o 503, consulta GET con el mismo vínculo. Continúa solo con ACTIVE confirmado.
Ante 404 repite PUT si aún se requiere. Para abandonar, repite DELETE incluso tras 404 hasta confirmar estado
terminal. Limita reintentos con espera progresiva y conserva casos inciertos para conciliación. Nunca cambies
el UUID para resolver incertidumbre. Observa `reboot.device.reservations` por método, propósito y resultado HTTP,
`reboot.device.reservation.latency` por plantilla y método, y correlaciona fallos mediante requestId.

## Contrato con Publication (REBOOT-55)

`GET /api/v1/devices/{id}/publication-access` exige el bearer del actor y
permiso de escritura. Sin `organizationId` exige propiedad personal. Con ese
parámetro exige la organización propietaria exacta y membresía activa OWNER
o ADMIN. Devuelve DeviceResponse con estado, condición y versión, sin serial
ni identificadores de propietario. Publication exige estado ACTIVE.

Flyway V3 mantiene la unicidad del registro inicial y permite cambios
sucesivos. Cada cambio de condición y archivo añade en la misma transacción
un evento `device.condition-updated.v1` o `device.archived.v1` al Outbox.
Ambos usan el sobre de registro y añaden `data.deviceVersion` numérico.
La clave es el UUID del dispositivo. El inicializador Kafka de Compose
con el complemento de Publication crea ambos temas.

Base técnica del registro de equipos e historial. Java 17, Spring Boot 3.2.5, Maven 3.9.6 y PostgreSQL 16 como referencia local. El módulo usa el parent del monorepo.

## Arranque local

Desde la raíz y con Docker Compose V2, añade las variables de Device de `.env.example` a tu `.env` ignorado por Git. Usa contraseñas locales distintas para el administrador de inicialización y para el rol de aplicación. Puedes conservar los valores existentes de Identity y Organization.

```powershell
$deviceCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.device.yml')
docker compose @deviceCompose config --quiet
docker compose @deviceCompose up -d --build --wait device-service
Invoke-RestMethod http://127.0.0.1:8083/actuator/health
docker compose @deviceCompose ps device-service device-db
```

El complemento inicia Device y su PostgreSQL. El datasource de la aplicación usa `device-db:5432` en un bridge dedicado a ambos contenedores. Los puertos del host se limitan a loopback. El volumen `device_data` conserva el esquema Flyway y los datos entre reinicios. Para detener ambos contenedores conservando el volumen, usa `docker compose @deviceCompose stop device-service device-db`.

| Variable local | Uso |
|---|---|
| `DEVICE_DB_NAME` | Base PostgreSQL. Predeterminado `device_db`. |
| `DEVICE_DB_USER` | Rol del servicio con permiso de migración en su esquema. Predeterminado `device_user`. |
| `DEVICE_DB_PASSWORD` | Contraseña del rol usado por Flyway y JPA. |
| `DEVICE_DB_ADMIN_PASSWORD` | Contraseña para inicializar PostgreSQL. Solo llega al contenedor de la base. |
| `DEVICE_DB_HOST_PORT` | Puerto PostgreSQL publicado en loopback. Predeterminado `5434`. |
| `DEVICE_HOST_PORT` | Puerto HTTP publicado en loopback. Predeterminado `8083`. |

PostgreSQL ejecuta el script de inicialización al crear un volumen vacío. Cambiar las variables de inicialización con datos existentes requiere actualizar los roles y credenciales de forma coordinada.

## CORS

Define `CORS_ALLOWED_ORIGINS` en el entorno o en el archivo `.env` de Compose
con orígenes exactos separados por comas. El valor predeterminado es
`http://localhost:3000,http://localhost:5173`. Si copiaste `.env.example`, su lista reemplaza estos valores.

Se permiten GET, POST, PATCH y OPTIONS con las cabeceras `Authorization`,
`Content-Type` y `X-Request-Id`. El navegador puede leer `X-Request-Id`.
El preflight se procesa sin token. Las rutas protegidas siguen exigiendo autenticación.

## Pruebas con PostgreSQL local

Ejecuta Failsafe contra la base local de Device. Usa la contraseña de aplicación configurada en tu `.env`. Ajusta el puerto JDBC si cambiaste el puerto publicado.

```powershell
$deviceTestCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.device-test.yml')
docker compose @deviceTestCompose up -d --wait device-test-db
$env:DEVICE_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:15434/device_test_db?sslmode=disable'
$env:DEVICE_TEST_DB_USER = 'device_test_user'
$deviceTestPassword = Read-Host 'Contraseña local de Device' -AsSecureString
$env:DEVICE_TEST_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $deviceTestPassword).Password
.\mvnw.cmd -B -ntp -pl backend/device-service -am clean verify
Remove-Item Env:DEVICE_TEST_DB_PASSWORD
```

Para incluir Kafka real en `verify`, configura también `$env:DEVICE_TEST_KAFKA = '127.0.0.1:9092'` antes de ejecutar Maven. Ese es el puerto loopback publicado por `infrastructure/docker/compose.yml`. Usa un broker local exclusivo para pruebas con el tópico `device.registered.v1` creado y una DeviceDB de pruebas sin eventos pendientes ni otros publicadores. Sin esta variable se omite únicamente el caso de Kafka real.

La prueba lee desde los offsets finales iniciales de todas las particiones. Ejecuta el publicador dentro de transacciones independientes, simula la indisponibilidad con un productor sin conexión y reintenta contra el broker real. Comprueba el `eventId`, la clave, el marcado de publicación y la ausencia de mensajes de la operación revertida. El mensaje confirmado queda en el tópico de pruebas. El caso cubre un fallo anterior al acuse de Kafka y conserva la garantía de entrega al menos una vez.

Si el wrapper de Windows no se inicia, usa el mismo comando con `mvn` de una instalación Maven 3.9.6 y `JAVA_HOME` apuntando a JDK 17.

La URL de pruebas admite solo `127.0.0.1` o `localhost`, con puerto explícito y base `device_test_db`. Puedes añadir `sslmode`, `stringtype`, `allowEncodingChanges`, `ApplicationName`, `connectTimeout` o `socketTimeout`. La base del ejemplo usa `sslmode=disable`. Las credenciales se proporcionan con las variables de pruebas.

La migración versionada crea `devices`, `device_history` y sus restricciones. Flyway aplica el esquema e Hibernate valida los mapeos. Las pruebas de integración comprueban estos pasos, el rol de aplicación, persistencia JPA, concurrencia optimista y salud. Las pruebas que guardan entidades revierten sus transacciones.

## Configuración para ECS y RDS

| Variable de aplicación | Uso |
|---|---|
| `SPRING_DATASOURCE_URL` | URL JDBC completa, incluido el endpoint, puerto y base. |
| `SPRING_DATASOURCE_USERNAME` | Rol de aplicación. ECS lo inyecta desde el campo `username` del secreto de Device. |
| `SPRING_DATASOURCE_PASSWORD` | ECS la inyecta desde el campo `password` del mismo secreto. |
| `SERVER_PORT` | Puerto HTTP. Predeterminado `8083`. |
| `DEVICE_DB_SSL_ROOT_CERT` | Ruta alternativa al bundle de RDS si la ejecución lo suministra externamente. La imagen incluye el bundle público en `/app/rds/global-bundle.pem`. |

Para RDS, usa el DNS del endpoint privado en `jdbc:postgresql://<endpoint>:5432/device_db`. La configuración JDBC verifica la cadena de confianza y el hostname con `verify-full`. Spring usa el rol de aplicación también para Flyway. En Compose, el parámetro JDBC `sslmode=disable` se aplica solo en la red local de desarrollo. La imagen se construye desde la raíz con `docker build -f backend/device-service/Dockerfile .`. [Documentación de TLS de Amazon RDS para PostgreSQL](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/PostgreSQL.Concepts.General.SSL.html).

El ALB consulta `GET /actuator/health` en el puerto 8083. Actuator muestra el estado y los nombres de los grupos, con los detalles y los componentes ocultos. Readiness comprueba PostgreSQL y liveness comprueba el proceso. OpenAPI está disponible en `/v3/api-docs` y Swagger UI en `/swagger-ui/index.html`.

## API de dispositivos

Las rutas funcionales requieren identidad autenticada y usan el usuario del contexto de seguridad como propietario; no aceptan `ownerUserId` ni `ownerOrganizationId` del cuerpo. La respuesta estándar usa `{ "data": ..., "meta": { "requestId": "..." } }`; los errores usan el formato `{ "error": { "code": "...", "message": "...", "details": [], "requestId": "..." } }`.

| Método y ruta | Operación |
|---|---|
| `POST /api/v1/devices` | Registra un dispositivo personal |
| `GET /api/v1/devices/{deviceId}` | Consulta un dispositivo propio |
| `GET /api/v1/devices?page=0&pageSize=20&status=ACTIVE&condition=WORKING` | Lista dispositivos propios; página 0-indexada, tamaño máximo 100 |
| `PATCH /api/v1/devices/{deviceId}` | Modifica detalles de un dispositivo activo |
| `PATCH /api/v1/devices/{deviceId}/condition` | Cambia la condición de un dispositivo activo |
| `POST /api/v1/devices/{deviceId}/archive` | Archiva un dispositivo activo |
| `GET /api/v1/devices/{deviceId}/history` | Consulta el historial versionado del dispositivo propio |

El número de serie se acepta al crear/actualizar, pero no se devuelve. Las modificaciones guardan su historial en la misma transacción; solo se puede modificar un dispositivo `ACTIVE`, y archivar es una transición terminal en esta entrega.

## Autenticación e integración

Device verifica el JWT antes de reenviarlo a `GET /api/v1/identity/me` y exige una cuenta activa. Para un dispositivo organizacional, consulta `GET /api/v1/organizations/{organizationId}/members` y verifica el usuario, la organización y el estado de la membresía. Los miembros activos pueden consultar dispositivos e historial. El registro, la edición y el archivado requieren `OWNER` o `ADMIN` activos. Los roles globales y las afirmaciones de pertenencia del token no otorgan acceso a otra organización.

Envía `organizationId` como parámetro de consulta de `POST /api/v1/devices` o `GET /api/v1/devices` para seleccionar el ámbito organizacional. Por defecto se usa el ámbito personal. El cuerpo se valida contra los campos admitidos y los endpoints por ID comprueban la propiedad almacenada. Un JWT inválido produce `401`, un acceso denegado produce `403` y una dependencia de autorización inaccesible produce `503`.

| Variable | Uso |
|---|---|
| `DEVICE_IDENTITY_BASE_URL` | Origen de Identity Service para validar el perfil. |
| `DEVICE_ORGANIZATION_BASE_URL` | Origen de Organization Service para verificar los permisos organizacionales. |
| `JWT_SECRET` | Secreto compartido con Identity para HS256, de al menos 32 bytes UTF-8. |
| `DEVICE_OIDC_ENABLED` | Activa JWT RS256 con la misma configuración OIDC que Identity y Organization. Predeterminado `false`. |
| `DEVICE_OIDC_ISSUER`, `DEVICE_OIDC_AUDIENCE`, `DEVICE_OIDC_PUBLIC_KEY` | Emisor HTTPS, audiencia y clave pública RSA o certificado X.509 en DER codificado en Base64. |
| `KAFKA_BOOTSTRAP_SERVERS` | Dirección del broker existente. Predeterminado `localhost:9092` para ejecución en el host. |
| `DEVICE_OUTBOX_ENABLED` | Activa el publicador. Predeterminado `true`. Los registros se encolan aunque el publicador esté desactivado. |

Por defecto, los clientes REST requieren HTTPS salvo en loopback. El complemento local activa `DEVICE_ALLOW_LOCAL_DOCKER_HTTP=true` exclusivamente para Identity en `http://identity-service:8081` y Organization en `http://organization-service:8082` sobre `services-network`. Para incluir ambas APIs, añade `-f tests/e2e/compose.yml` al Compose base y al complemento de Device. Los clientes propagan el Bearer y el ID de solicitud, rechazan redirecciones y aplican tiempos de espera de 1 s para la conexión y 2 s para la lectura. Para probar el flujo completo desde el host, ejecuta el JAR de Device con PostgreSQL de Compose, los orígenes locales de Identity y Organization y el broker existente publicado en el host. El complemento Compose de Device por sí solo inicia la API y DeviceDB para comprobar el arranque y la salud.

## Evento de registro

La migración Flyway V2 añade `device_outbox`. Un registro confirmado en DeviceDB guarda el dispositivo, el historial y un único `device.registered.v1` en la misma transacción. El mensaje JSON contiene `eventId`, `eventType` (`device.registered.v1`), `occurredAt` en UTC y `data.deviceId`. La clave Kafka es el UUID del dispositivo.

Cada réplica toma una fila pendiente con `FOR UPDATE SKIP LOCKED` y conserva el bloqueo hasta confirmar el envío o programar el próximo intento. El productor usa `acks=all` e idempotencia. Los fallos se reintentan con espera exponencial de 1 a 300 segundos y los eventos pendientes sobreviven al reinicio. La entrega es al menos una vez. Si Kafka acepta el mensaje y se interrumpe el proceso antes de guardar `published_at`, se reenvía el mismo `eventId` y el consumidor debe usarlo para deduplicar.

El registro se envía primero y los eventos posteriores siguen el orden de `data.deviceVersion`. Tras diez fallos, el publicador suspende el evento (`next_attempt_at = 'infinity'`). Solo quedan en espera los eventos posteriores del mismo dispositivo.

### Recuperación del Outbox

Solo un operador autorizado de DeviceDB debe reactivar un evento. Identifica el `eventId` en los logs, comprueba el dispositivo y los intentos en `device_outbox` y corrige la causa del fallo. En psql, asigna el UUID revisado a la variable `event_id` y ejecuta una sola vez:

```sql
UPDATE device_outbox
SET attempts = 0, next_attempt_at = CURRENT_TIMESTAMP
WHERE event_id = :'event_id' AND published_at IS NULL AND next_attempt_at = 'infinity'
RETURNING event_id, device_id;
```

Comprueba que se actualizó una fila y que el publicador completa `published_at`. Si no se actualizó ninguna, revisa el estado antes de continuar. Conserva el identificador y el contenido originales para que el consumidor pueda deduplicar el reenvío.

Las pruebas unitarias del servicio se ejecutan desde la raíz con:

```powershell
.\mvnw.cmd -B -ntp -pl backend\device-service -am -DskipITs test
```

## Base aislada para integración

Las pruebas de integración usan `device_test_db` en `127.0.0.1:15434` y el
volumen independiente `device_test_data`; no usan `device_data`.

```powershell
$deviceTestCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.device-test.yml')
docker compose @deviceTestCompose up -d --wait device-test-db
$env:DEVICE_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:15434/device_test_db?sslmode=disable'
$env:DEVICE_TEST_DB_USER = 'device_test_user'
$deviceTestPassword = Read-Host 'Device test password' -AsSecureString
$env:DEVICE_TEST_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $deviceTestPassword).Password
.\mvnw.cmd -B -ntp -pl backend\device-service -am clean verify
Remove-Item Env:DEVICE_TEST_DB_PASSWORD
```

Define `DEVICE_TEST_DB_PASSWORD`, `DEVICE_TEST_DB_ADMIN_USER` y
`DEVICE_TEST_DB_ADMIN_PASSWORD` en `.env`. El script crea el rol de aplicación
solo cuando `device_test_data` está vacío.
