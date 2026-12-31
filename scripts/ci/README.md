# CI y entrega selectiva

Desde la raiz ejecutar `python -B -m unittest discover -s scripts/ci`.
El comando `python -B scripts/ci/changes.py` imprime una linea por output.
Usa Python 3.12 y Git con historial completo.

- CI compara BASE_SHA y HEAD_SHA completos. GITHUB_EVENT_NAME=push usa
  el SHA previo al push. pull_request usa el ancestro comun. workflow_dispatch,
  referencias invalidas y rutas desconocidas seleccionan validacion completa.
- services.json registra modulo Maven, puerto y proveedores de contratos.
  Los cambios de contrato validan tambien consumidores y clientes.
  Electron y Android empaquetan Web. Ambos entornos usan los modulos Terraform.
- services, frontend_clients, terraform_envs y tests son arrays JSON ordenados.
  Usar fromJSON como eje de matriz tras comprobar que el output difiere de [].
  desktop corresponde a Electron. tests admite backend y playwright.
  Los jobs actuales mantienen sus booleanos y Terraform valida todos los directorios.
  Playwright comparte la pila E2E cuando se seleccionan ambas suites.
- cd_qa y cd_prod son informativos. Las variables de repositorio
  LAST_SUCCESSFUL_QA_SHA y LAST_SUCCESSFUL_PROD_SHA deben representar el ultimo
  despliegue completo verificado de cada entorno. No adelantarlas tras CI,
  despliegues parciales ni fallos. Esta fase no escribe estas variables.
  Sin un ancestro valido, baseline_valid=false y se enumeran todos los candidatos.
  Las pruebas, Compose local y workflows por si solos no generan artefactos de CD.
  CD calcula su propio alcance desde el registro persistente de QA.

## Fase 3 - Backend CI

### Maven y alta de servicios

El `pom.xml` raíz agrega los módulos en `modules` y hereda de Spring Boot
3.2.5. Cada `backend/<nombre>-service/pom.xml` declara como padre
`com.reboot:reboot-parent:1.0.0-SNAPSHOT` con `relativePath` igual a
`../../pom.xml`. Hereda Java 17, UTF-8 y la gestión de versiones de Boot,
Spring Cloud, Springdoc, MapStruct y JJWT. Declarar solo las dependencias
necesarias y sus alcances en cada servicio. Mantener allí los procesadores
y las excepciones de versión. Registrar el módulo en la raíz y usar el
sufijo `-service` para las aplicaciones por convención. Activar `spring-boot-maven-plugin`
en `build/plugins` solo para aplicaciones. Las bibliotecas omiten ese plugin.

Desde PowerShell en la raíz, `.\mvnw.cmd -pl backend/device-service -am package`
incluye las bibliotecas requeridas sin instalación previa. Usar el reactor
desde la raíz para compilar y probar consumidores. Para iniciar una aplicación
ejecutar su JAR `target/<artifactId>-<version>.jar`.

### Bibliotecas Java de uso explícito

- `shared/reboot-common-security` ofrece `RsaPublicKeys.parse` y
  `RoleAuthorities.fromRoles` a Organization, Device y Publication. Solo los
  dos últimos usan `AccessTokenDecoder.create` (HS256 local u OIDC con clave
  RSA fija, emisor HTTPS, audiencia, sujeto, vencimiento y tolerancia cero).
  Conservar en cada servicio la cadena de filtros, el principal y permisos.
- `shared/reboot-common-web` ofrece `ApiErrors` para detalles de validación
  y requestId, y `BearerClient` para GET de Device y Publication. Usar solo
  orígenes HTTPS configurados por el operador, con excepciones para loopback
  y el origen Docker exacto habilitado explícitamente. Pasar el token por
  llamada y rutas internas fijas con IDs tipados. No seguir redirecciones.
  Cada dependencia admite `<servicio>.<destino>-connect-timeout-ms` y
  `<servicio>.<destino>-read-timeout-ms` positivos (1000 y 2000 por defecto).
  Ejemplo: `publication.device-read-timeout-ms=3000`. El consumidor interpreta
  los estados y conserva sus DTO, excepciones y advice.
- `shared/reboot-common-events` escribe solo eventId, eventType y occurredAt UTC
  en el nodo Jackson de Device y Publication. Mantener en el productor el ID
  de Outbox, tipo versionado, datos, claves, temas, transacciones y reintentos.

Para reutilizar una biblioteca, declarar por ejemplo
`<dependency><groupId>com.reboot</groupId><artifactId>reboot-common-events</artifactId></dependency>`
y llamar a `EventMetadata.write(event, id, type, occurredAt)` antes de añadir
`data` si el contrato coincide. No hay registro automático de beans.
Extraer solo comportamiento técnico coincidente con pruebas en la biblioteca.
No importar servicios, entidades ni repositorios.

Docker usa el contexto raíz filtrado por `.dockerignore`. Los builds con
`--reactor` montan el contexto de solo lectura y copian los POM de
`backend/*` y `shared/*` conservando sus rutas. Copiar explícitamente solo
los `src/main` del servicio y sus bibliotecas transitivas. Identity conserva
su build independiente mientras no necesite bibliotecas del reactor.
CI conserva la etapa de ejecución y usa el JAR validado.

`changes.py` resuelve grupo y artefacto literales por ruta del reactor,
incluido el grupo heredado. Los cambios en código compartido seleccionan
consumidores directos e indirectos. Cambiar POM amplía la validación a todo
el backend para incluir dependencias eliminadas y nuevas. Configuración
compartida desconocida también amplía la selección. Los modelos ambiguos
bloquean la evidencia si no se puede determinar qué bibliotecas probar.
Los cambios solo en pruebas no proponen desplegar el servicio.
Unit valida los informes de bibliotecas bajo `backend-evidence/shared/`.
Functional e Integration admiten bibliotecas sin casos de esa categoría y
siguen exigiendo informes con pruebas ejecutadas en cada servicio.

Registrar módulo, puerto, contratos e integraciones en `scripts/ci/services.json`.
Revisar los filtros de `backend.sh` y los informes de `backend.py` al añadir
servicios. Unit usa `*Test` y `*Tests` salvo `*IntegrationTest` y
`*ControllerSecurityTest`. En Identity y Organization, Surefire divide
`*IntegrationTest` por la etiqueta JUnit `functional` y su complemento.
En Device y Publication, Functional usa `*ControllerSecurityTest` y
Integration usa `*IT` mediante `maven-failsafe-plugin`, declarado en el
servicio con ejecuciones gestionadas en la raíz. `verify` incluye esas
integraciones con su entorno preparado. E2E y carga se ejecutan fuera de Maven.

### Ejecución y caché

El job backend invoca backend-ci.yml con services en JSON. Unit prepara la
caché común de Maven. Functional e Integration se ejecutan después en paralelo,
incluso si Unit falla, salvo cancelación. El empaquetado admite dos servicios
simultáneos. Cada job recorre su selección y usa Java 17 y el
Maven Wrapper desde la raiz. Identity y Organization usan H2 con Surefire
para sus integraciones. Device y Publication usan PostgreSQL, Kafka y
Failsafe. Las credenciales y los proyectos Compose son efimeros y aislados
por servicio, ejecucion y categoria.

La acción local backend-java guarda el repositorio Maven y la distribución del
wrapper entre ejecuciones con actions/cache. Las claves separan sistema, arquitectura,
JDK, POM, wrapper, servicios y tarea. Al faltar una clave exacta se intenta recuperar
una caché compatible. Una tarea exitosa puede guardar sus complementos adicionales
sin competir por la misma clave que Unit. La expulsión y el alcance por rama pueden
producir arranques en frío. Los reintentos de transferencias transitorias usan
`-U` y esperas de 45, 90 y 180 segundos más 0–15 segundos aleatorios por intento.

Buildx exporta a GHA las capas de la imagen de ejecución por servicio. CI entrega
el JAR verificado al constructor y E2E usa los JAR sin recompilar en Compose.
En compilaciones locales desde fuentes, una fase compile sin fuentes resuelve el
classpath antes de copiar el código. El montaje bloqueado reboot-maven comparte
descargas entre servicios del mismo constructor. Su contenido puede perderse al
limpiar o cambiar el constructor y no viaja con las capas exportadas.

Cada artefacto suite-<categoria>-reports conserva los reportes JUnit por
servicio y categoria. El empaquetado espera las tres categorias, exige sus
evidencias, valida los resultados y compila sin repetir pruebas. Solo el
empaquetado conserva matriz por servicio para publicar los JAR y las imagenes
individuales que consume CD. Los nombres backend-jar-<servicio>-<sha> y
backend-image-<servicio>-<sha> no cambian.

Los artefactos por servicio son los XML de pruebas, el JAR y
backend-image-<servicio>-<sha>. Este ultimo contiene image.tar.gz (docker save),
tag, image-id y SHA256SUMS. Los JAR y las imagenes se conservan siete dias.
Para reutilizar una imagen en una fase posterior, descargar el artefacto de
la ejecucion validada del mismo SHA, comprobar sha256sum -c SHA256SUMS,
cargarlo con docker load -i image.tar.gz y cotejar la etiqueta y el ID.
[CD de QA](../../.github/workflows/cd.yml) verifica y consume las imágenes
seleccionadas de la ejecución de CI. La [promoción a PROD](../../.github/workflows/promote.yml)
conserva los digests ECR validados en QA. Los clientes se empaquetan según
la configuración de destino.

El contexto temporal sustituye la etapa Maven del Dockerfile por una copia
del JAR verificado. Conservar la etapa final basada en eclipse-temurin y la
ruta del JAR al actualizar los Dockerfiles. E2E consume los JAR de la matriz
y empaqueta los servicios restantes solo para completar el entorno de prueba.

## Fase 4 - Frontend CI

`frontend-ci.yml` recibe `frontend_clients`, el entorno y la opcion de empaquetado.
Con Node 24 y npm ci ejecuta lint, typecheck, las pruebas de node:test del
cliente API y las de interfaz con Chrome una vez por seleccion de clientes.
El job de unidad ejecuta `npm run test` para las pruebas Node del cliente API
y `npm run test:ui` para las pruebas de interfaz. No se generan reportes de
cobertura.

Web usa s3. Electron y Capacitor comparten un unico dist nativo sin archivos
.env locales. Si se introducen diferencias de modo, variables o plugins entre
los dos clientes, separar sus builds. Los comandos locales conservan sus modos.
En PR y ramas ordinarias se valida con JWT, Electron desempaquetado y cap sync.
Los pushes a qa y main generan artefactos para QA y PROD respectivamente.
En ejecucion manual se respetan target_env y build_client_artifacts y se conserva
el empaquetado obligatorio del despliegue completo.

Definir QA_API_BASE_URL y PROD_API_BASE_URL como origenes HTTPS publicos sin
puerto ni ruta. Los clientes nativos usan /realms/reboot y reboot-native.
Web admite las variables publicas VITE_IDENTITY_OIDC_ISSUER,
VITE_IDENTITY_OIDC_CLIENT_ID y VITE_IDENTITY_OIDC_REDIRECT_URI del flujo actual.
CD compara el paquete web de CI con los valores de Terraform. No incluir secretos en variables VITE_*.

Los jobs e2e-tests consumen tests aunque no haya clientes ni servicios seleccionados.
Con Playwright ejecuta Chromium sobre Vite local con JWT y los servicios registrados.
Los reportes HTML y JUnit incluyen evidencias de fallos (capturas y trazas).
Usar solo datos sinteticos. Los reportes, Web, NSIS, AppImage y APK debug
se conservan siete dias y el dist intermedio un dia. El control previo al
despliegue exige resultados de cada suite y de cada cliente seleccionado.

## Fase 6 - CD selectivo QA

En qa o dev con QA_ALLOW_DEV_DEPLOY=true, usar CI manual con target_env=qa, deploy_to_aws=true e
infrastructure=off. CI manual valida los servicios registrados, sus dependencias
y clientes. CD solo publica los componentes pendientes. Los pushes no despliegan.
run_qa_load_tests habilita k6 en QA. Sus umbrales son informativos.

Preparar antes el backend remoto con el flujo initialize si la cuenta es nueva.
Usar TF_STATE_MODE=remote para CD. Configurar los servicios registrados en TF_VARS_JSON
con puertos, rutas, bases, secretos y conteos positivos dentro de la cuota.
El release activa las rutas después de preparar [PostgreSQL y Keycloak](../../infrastructure/terraform/environments/qa/README.md). Proteger qa y qa-terraform-apply con
revisores y restricciones de rama. Cada plan con cambios requiere aprobacion.
El primer plan dirigido a ECR solo se usa cuando faltan repositorios.
Terraform rechaza cambios ECS de servicios fuera de la seleccion. Ante diferencias
de configuracion no previstas, reconciliar las entradas antes de reintentar.

El bucket privado versionado de Terraform conserva releases/qa/current.json,
separado del estado. Autorizar lectura, listado de versiones y escritura
condicional de ese objeto. La primera entrega incluye todo. Las siguientes
comparan success.commit con el SHA solicitado e incluyen pending aunque se
haya revertido el cambio. Una rama divergente bloquea la entrega.
El manifiesto se archiva antes de sustituir success y retirar pending.

Ante expiracion de la sesion, renovar las tres credenciales temporales y
reintentar los jobs fallidos mientras existan artefactos y el plan siga vigente.
Si otra entrega tomo el control, el plan quedo obsoleto o faltan artefactos,
iniciar una nueva entrega manual desde qa. No borrar el registro ni el estado.
No hay rollback automatico. Comprobar la revision en ejecucion si falla el apply.

### Registro de un microservicio

1. Registrar el módulo en `pom.xml` y declarar padre, coordenadas y dependencias
   en su POM. Crear aplicación, migraciones propias, pruebas y Dockerfile
   multi-stage con JAR ejecutable. Mantener el caché Maven y el usuario sin privilegios.
2. Añadir una entrada a `scripts/ci/services.json`, fuente de registro para CI.
   Usar clave corta, ruta real, coordenadas grupo:artefacto:versión, puerto,
   prefijo REST, salud, prioridad ALB única, proveedores de contrato en
   `requires` y clases de integración obligatorias. El POM determina el build.
   Las bibliotecas solo se registran en Maven. No guardar secretos ni capacidad aquí.
3. Alinear Spring, Docker y Compose con `<id>-service`, `SERVER_PORT`,
   `/actuator/health` y la ruta del controlador. Identity, Organization, Device
   y Publication usan 8081–8084 respectivamente. Se proponen 8085 para Repair,
   8086 para Donation y 8087 para Recycling. Confirmar disponibilidad al dar de alta.
   Añadir base `<id>-db`, volumen y red propios, `<ID>_DB_*` en el ejemplo y
   `SPRING_DATASOURCE_URL/USERNAME/PASSWORD` en ejecución. Registrar `postgresPort`
   para pruebas externas y usar `compose.<id>.yml`. Si un override privado ocupa
   5434, ajustar `DEVICE_DB_HOST_PORT` y el JDBC del proceso local.
4. Registrar en QA y PROD `service_overrides` y `additional_database_configs`
   con la misma clave, nombre `<id>_db`, credenciales de aplicación privadas
   y rutas desactivadas hasta tener imagen. Revisar inicialización del rol de
   base en `qa_bootstrap.py` y su equivalente operativo en PROD. Mantener las
   excepciones históricas de Identity y Organization en `services.tf`.
   Los mapas alimentan ECR y ECS (`<proyecto>-<entorno>-<id>-service`),
   grupos de seguridad, ALB, API Gateway y logs de CloudWatch.
   Mantener paridad de dependencias, salud y opciones JWT/OIDC entre entornos.
   Conservar URL, secretos, CPU, memoria, réplicas, capacidad RDS, copias,
   retención, disponibilidad y escalado por entorno. n8n requiere activación separada.
5. Configurar en Compose y ECS las dependencias reales. Device y Publication
   usan `<ID>_<DESTINO>_BASE_URL` y admiten `_CONNECT_TIMEOUT_MS` y
   `_READ_TIMEOUT_MS` con el mismo prefijo. Preservar las claves JWT/OIDC
   específicas y las referencias de Secrets Manager. Si hay cliente, actualizar
   `frontend/packages/api-client/src/index.ts` y ejemplos Vite con
   `VITE_<ID>_API_URL` para local y `VITE_API_BASE_URL` para gateway.
6. Integrar arranque y escenarios E2E y k6 con `<ID>_BASE_URL`, perfiles en
   `local_jobs` y evidencia Unit, Functional e Integration. CI prepara
   `e2e-jars/<id>.jar`. La detección ejecuta `test_changes.py` y
   `test_registration.py` por descubrimiento antes de calcular matrices.
   Estos controles comparan declaraciones literales, no valores privados ni estado real.
   Revisar Required Validation y los planes de ambos entornos por separado.

#### Kafka opcional

Marcar `kafka: true` solo si corresponde. Usar `KAFKA_BOOTSTRAP_SERVERS`
(kafka:29092 en Compose, localhost:9092 en host). Ejecutar el servicio
`kafka-topics` del Compose base antes de iniciar consumidores. En
`infrastructure/terraform/modules/kafka/`, `create-topics.sh` conserva
`device.registered.v1` y dos nombres históricos sin flujo activo,
`repair.status-changed.v1` y `donation.completed.v1`. Mantener ese script
estable porque se incrusta en user data. Añadir los demás nombres en
`extra-topics.txt`, uno por línea. Incluye archivo y cambio de condición
de Device, la DLT y el canal agregado de Publication. Los tres nombres
por tipo de evento de Publication se conservan por compatibilidad.

QA usa `enable_kafka`. PROD requiere AMI y rol de snapshots existentes.
En instalaciones nuevas usar `bootstrap_extra_topics = true` desde el primer
arranque y conservar el valor. El valor predeterminado es false para proteger
brokers anteriores. En ambos entornos, cambiar user data puede reemplazar
el broker. Ante un reemplazo, detener el despliegue. Para brokers existentes
comparar el inventario con los temas presentes y coordinar la creación aditiva
de los faltantes con `kafka-topics --create --if-not-exists` desde la red
autorizada antes de habilitar mensajería. Conservar particiones y retención
existentes. El bootstrap actual usa una partición y una réplica. No activar
la creación automática.
