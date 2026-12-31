# Donation Service

REBOOT-74 · Java 17 · Spring Boot 3.2.5 · puerto 8086 · PostgreSQL 16, base privada `donation_db`.
Implementa Donation SDD 1.1 de REBOOT-73 y los proveedores REBOOT-91. Consultar en el repositorio
`reboot-documentation` los archivos de `services/donation-service/` y
`microservices/{device-service,publication-service}/donation-contracts.md`.

## Arranque local

Desde la raíz, configurar un archivo local ignorado a partir de `.env.example`. Usar secretos propios
para `DONATION_DB_ADMIN_PASSWORD`, `DONATION_DB_PASSWORD`, `DONATION_CURSOR_SECRET` (mínimo 32 caracteres)
y `JWT_SECRET` (HS256 local compartido, mínimo 32 bytes). El inicializador de PostgreSQL crea
`DONATION_DB_USER=donation_user` sin privilegios administrativos solo en el primer arranque del volumen
`donation_data`. No reutilizar credenciales de otros servicios. Puerto de host de base de datos 5437.

```powershell
$files = @('--env-file','.env','-f','infrastructure/docker/compose.yml','-f','infrastructure/docker/compose.donation.yml')
docker compose @files up -d --wait donation-db kafka
docker compose @files run --rm --no-deps kafka-topics
docker compose @files up -d --build donation-service
```

Estas órdenes preparan el servicio aislado. Los flujos completos requieren también Identity, Organization,
Device V5 y Publication V4 accesibles. La comprobación de salud no demuestra conectividad con los proveedores.
En host configurar `SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5437/donation_db?sslmode=disable`
solo para la base local, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` y
`KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:9092`. En despliegue exigir TLS verify-full y
`DONATION_DB_SSL_ROOT_CERT`. Flyway aplica V1 al iniciar. La aplicación nunca consulta bases ajenas.

## Identidad y conectividad

- `DONATION_IDENTITY_BASE_URL`, `DONATION_ORGANIZATION_BASE_URL`, `DONATION_DEVICE_BASE_URL` y
  `DONATION_PUBLICATION_BASE_URL` son orígenes sin rutas. Usar HTTPS. Para pruebas locales se admite loopback
  o, con `DONATION_ALLOW_LOCAL_DOCKER_HTTP=true`, los cuatro nombres exactos de Compose.
  No hay redirecciones. Límites iniciales de conexión y lectura de 1 y 2 segundos, presupuesto HTTP de 30 segundos.
- `DONATION_OIDC_ENABLED=true` requiere `DONATION_OIDC_ISSUER`, `DONATION_OIDC_AUDIENCE` y
  `DONATION_OIDC_PUBLIC_KEY`. Sin fallback a JWT local. Limitar `CORS_ALLOWED_ORIGINS`.
  Identity resuelve el actor y la categoría en cada llamada. Organization verifica tipo, estado, rol y membresía.
- `DONATION_PRIVATE_ENABLED=false` por defecto. La activación requiere issuer y JWKS HTTPS
  (`DONATION_WORKLOAD_ISSUER`, `DONATION_WORKLOAD_JWKS_URI`), `DONATION_WORKLOAD_SUBJECT` exclusivo,
  azp `reboot-donation-service` y `DONATION_TOKEN_DIRECTORY` montado de solo lectura. Proveer JWT RS256
  renovados externamente antes del vencimiento, sin prefijo Bearer, con iat, exp y máximo 300 segundos.
  Para Compose añadir el montaje mediante una superposición local ignorada. Los tokens nunca se guardan en la base.
- Cada archivo `{proveedor}-{operación}.jwt` requiere audiencia `reboot-{proveedor}` y scope
  `{proveedor}:{operación}:donation`. Usar `device-eligibility.jwt`, `device-reserve.jwt`,
  `device-transfer.jwt`, `publication-eligibility.jwt`, `publication-hold.jwt` y `publication-close.jwt`.
  El Bearer del actor se envía a Identity y Organization y en X-Requester-Authorization para reservar
  o transferir. El proceso de recuperación nunca reemplaza a un usuario.
- Antes de activar, confirmar aislamiento de rutas internas frente al gateway y ALB, TLS privado,
  salida al emisor, credenciales independientes de Repair y autorización de Publication para leer Device.
  Confirmar los indicadores de activación de ambos proveedores y el tema Kafka. Las entradas QA y PROD
  son ejemplos deshabilitados. La estabilización de infraestructura debe revisar el efecto del inventario
  de temas en user data, imágenes, rutas, secretos, base de datos y permisos. No ejecutar un reemplazo
  de broker sin revisión del plan.

## API

OpenAPI en `/v3/api-docs` y Swagger UI en `/swagger-ui.html`. Base `/api/v1/donations`.
Toda llamada requiere Authorization Bearer. El donante INDIVIDUAL omite organizationId.
El receptor ORGANIZATIONAL añade `?organizationId={uuid}` para una INSTITUTION activa.
OWNER y ADMIN escriben, MEMBER solo lee. Un rol global no sustituye estas comprobaciones.

| Método y ruta | Uso |
| --- | --- |
| POST base | Institución solicita con `{"publicationId":"b1bb34f1-2f37-4420-a00b-1b215f9230aa","purpose":"Aula de informática"}`. Propósito privado de 1 a 1000 puntos de código. Omitir datos personales y seriales. |
| GET base | status opcional, limit de 1 a 20 (10 predeterminado), cursor firmado ligado al actor, organización, filtro y límite. Devuelve items y nextCursor. |
| GET /{id} | Detalle de una parte autorizada, incluido el propósito. |
| POST /{id}/accept | Donante selecciona una solicitud REQUESTED. Solo tras ACTIVE y HELD pasa a ACCEPTED y rechaza las alternativas con OTHER_SELECTED. |
| POST /{id}/reject | Donante rechaza una REQUESTED sin reservar. |
| POST /{id}/cancel | Institución retira REQUESTED. Cualquiera de las dos partes puede cancelar ACCEPTED antes de la entrega. |
| POST /{id}/deliver | Donante registra la entrega de ACCEPTED y mantiene ambas reservas. |
| POST /{id}/confirm-receipt | Institución confirma DELIVERED. Requiere cierre permanente y prueba COMMITTED para pasar a COMPLETED. |

En cada POST enviar `Idempotency-Key` UUID. Las acciones reciben únicamente `{"expectedVersion":1}`
con la versión actual. La creación devuelve 201 y Location, la repetición confirmada 200 y el resultado
original. Una aceptación o transferencia pendiente devuelve 202 y Location para GET. Las respuestas
incluyen data y meta.requestId. Los comandos devuelven id, status, version y pendingAction
(ACCEPT, RELEASE, TRANSFER o null). Cancelación confirmada con limpieza pendiente devuelve 200.

Errores en error.code, message, details y requestId. 400 formato inválido, 401 credencial inválida,
403 permiso insuficiente, 404 inexistente o ajena, 409 conflicto de versión, fase, reserva o clave,
422 entrada o elegibilidad inválida, 503 evidencia no disponible y 500 fallo local. Conservar la clave
ante incertidumbre. No cambiar cuerpo, caso, acción ni versión en una repetición.

## Recuperación y eventos

Activar `DONATION_RECOVERY_ENABLED` y `DONATION_OUTBOX_ENABLED` explícitamente cuando sus dependencias
estén disponibles. Los sondeos predeterminados son de 1000 y 250 ms respectivamente. No aceptar tráfico
operativo sin recuperación y publicación habilitadas.

- Una aceptación interrumpida se reanuda con el donante y la clave originales. Tras cinco minutos
  en RESERVING o HOLDING se inicia RELEASING. Confirmar DELETE de Device y su estado terminal antes
  de liberar Publication. Verificar ambos vínculos. Solo ABORTED permite un intento nuevo.
- Nunca expirar ACTIVE. Tras entrega no cancelar, liberar ni reabrir. Verificar CLOSED antes de
  transferir. Si falta prueba, consultar con los identificadores guardados. Un GET 404 mantiene
  DELIVERED. Para repetir una escritura se requiere de nuevo al representante autorizado y la misma
  clave. Si el cierre ya es permanente y la transferencia fracasa, mantener congelado y escalar.
- El historial y el Outbox se confirman junto con cada transición. El productor envía
  `donation.status-changed.v1` con clave donationId, eventId, eventType, occurredAt UTC y
  data con donationId, version, fromStatus y toStatus. Solo avanza tras acuse del broker. Entrega al
  menos una vez. Deduplicar por eventId en destino. No hay consumidor entrante.
- Reintentos con espera exponencial de 1 a 300 segundos y suspensión tras diez intentos. El primer
  evento pendiente bloquea los posteriores del mismo caso, incluso agotado. Ante cuarentena o agotamiento,
  revisar pruebas y permisos con el operador autorizado. Para reanudar conservar fase, claves, evidencia,
  eventId y payload. Tras resolver la causa, restablecer solo el contador, fecha de próximo intento y
  marca de suspensión o agotamiento del registro revisado bajo control de cambios. Nunca fabricar
  una confirmación ni forzar un estado terminal. No hay endpoint público de reanudación administrativa.

## Operación y ODD

Salud en `/actuator/health`, readiness en `/actuator/health/readiness` y scrape privado en
`/actuator/prometheus` con scope `donation:metrics`. Correlación por X-Request-Id y requestId.
No registrar Bearers, cabeceras, cuerpos, partes ni identificadores de negocio en etiquetas.

| Señal Micrometer | Acción inicial |
| --- | --- |
| donation.transitions, donation.authorization, donation.acceptance.conflicts | Investigar conflictos superiores al 20 % durante 10 min fuera de contención prevista. |
| donation.reservations, donation.holds, donation.closure, donation.transfers, donation.recovery, donation.operations.pending y oldest.seconds | Revisar pendientes mayores de 5 min. Alertar de inmediato ante evidencia contradictoria o suspensión. |
| http.server.requests, donation.dependency y donation.dependency.errors | En 5 min con al menos 100 llamadas, investigar p95 mayor de 2 s, 5xx superiores al 1 % o fallos de dependencia superiores al 5 %. |
| donation.outbox.pending, donation.outbox.oldest.seconds, donation.outbox.exhausted y donation.outbox.latency | Investigar antigüedad mayor de 5 min o cualquier agotamiento. Confirmar drenaje tras recuperación. |

No se presupone que existan paneles ni alertas activas.

## Pruebas del desarrollador

Desde la raíz, para unitarias y HTTP sin contenedores:

```powershell
.\mvnw.cmd -pl backend/donation-service -am "-Dtest=DonationServiceTest,DonationControllerSecurityTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Para Failsafe usar una base de pruebas aislada y vacía en loopback. Configurar JWT_SECRET,
DONATION_TEST_DB_USER, DONATION_TEST_DB_PASSWORD y DONATION_TEST_JDBC_URL
(`jdbc:postgresql://127.0.0.1:5437/donation_db?sslmode=disable`). La suite usa PostgreSQL real
y proveedores simulados. La prueba de orden de envío presupone una cola aislada. CI aprovisiona Kafka
y expone `DONATION_TEST_KAFKA=127.0.0.1:9092`. Crear el tema con el inicializador local.
Ejecutar juntas las dos fases ordenadas de DonationRestartIT. El productor usa primero un
destino local inaccesible y luego el broker real. Se deduplican los eventos por eventId.

```powershell
.\mvnw.cmd -pl backend/donation-service -am "-Dit.test=DonationPersistenceIT,DonationRestartIT" "-Dfailsafe.failIfNoSpecifiedTests=false" verify
```

### Ejemplo de solicitud y consulta

Con un token institucional de prueba y los UUID de la institución y del anuncio en variables locales,
conservar la clave para repetir la misma solicitud si se pierde la respuesta.

```powershell
$base = 'http://127.0.0.1:8086/api/v1/donations'
$key = [guid]::NewGuid().ToString()
$headers = @{Authorization="Bearer $env:RECIPIENT_TOKEN"; 'Idempotency-Key'=$key}
$body = @{publicationId=$env:PUBLICATION_ID; purpose='Laboratorio'} | ConvertTo-Json
$created = Invoke-RestMethod -Method Post -Uri "${base}?organizationId=$env:INSTITUTION_ID" -Headers $headers -ContentType 'application/json' -Body $body
Invoke-RestMethod -Uri "$base/$($created.data.id)?organizationId=$env:INSTITUTION_ID" -Headers $headers
```

### REBOOT-75 · E2E y carga local

Estado de todas las ejecuciones **Not Run**. El controlador declara las ocho operaciones con
`@Operation`. El recorrido de transferencia comprueba rutas y métodos de `/v3/api-docs`.
La matriz y la guía de evidencias están en `reboot-documentation/services/donation-service/reboot-75.md`.

Usar el entorno Linux aislado de [CI](../../.github/workflows/ci.yml) con los seis servicios,
PostgreSQL, Kafka, `E2E_REPAIR=true`, `E2E_DONATION=true` y `RUNNER_TEMP`. El emisor de pruebas
renueva los JWT cada minuto. La prueba de interrupción pausa y reanuda únicamente el proceso
Publication del runner durante la limpieza. No usar el recorrido contra servicios compartidos.

```powershell
python tests/e2e/run.py -k donation
k6 run -e DONATION_LOAD_PROFILE=smoke --summary-export k6-donation-smoke.json tests/load/donation-load.js
```

Seleccionar un perfil por entorno local limpio con `DONATION_LOAD_PROFILE` o `local_profile` en CI.
Nunca dirigir carga a AWS.

| Perfil | Tráfico |
| --- | --- |
| smoke | 5 VU durante 30 s |
| baseline | 10 solicitudes/s durante 10 min, 80 % lecturas y 20 % escrituras |
| load | 20 VU durante 2 min |
| stress | 20, 40 y 60 VU durante 1 min por nivel |
| spike | 5, 60 y 5 VU durante 30 s por nivel |

Exigir p95 inferior a 2000 ms, errores inesperados inferiores al 1 % y comprobaciones exitosas
superiores al 99 %. Revisar `donation_requests`, `donation_latency`, `donation_active_vus` y
`donation_unexpected`. Baseline exige 6000 solicitudes medidas sin iteraciones perdidas.
La verificación final exige un conflicto esperado entre dos instituciones, rechazo de la alternativa,
cancelación, visibilidad restaurada y archivo del equipo tras la liberación. Conservar los XML
sanitizados y el resumen k6 con SHA y perfil. Verificar por separado el drenaje del Outbox.
