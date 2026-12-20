# REBOOT-60 fase 2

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
nombre del directorio como `artifactId`. Activar `spring-boot-maven-plugin`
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

Docker usa el contexto raíz. En los Dockerfile con `--reactor` copiar primero
todos los POM del agregador y después solo los `src/main` necesarios.
Actualizar esas listas al agregar módulos. CI conserva la imagen de ejecución
a partir del JAR validado. `changes.py` sigue dependencias Maven directas e
indirectas por artifactId literal. Mantenerlo igual al nombre del directorio.
Rutas compartidas desconocidas o dependencias ambiguas amplían la selección.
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
El despliegue existente aun no consume estos artefactos.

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
Con Playwright ejecuta Chromium sobre Vite local con JWT y los cuatro servicios.
Los reportes HTML y JUnit incluyen evidencias de fallos (capturas y trazas).
Usar solo datos sinteticos. Los reportes, Web, NSIS, AppImage y APK debug
se conservan siete dias y el dist intermedio un dia. El control previo al
despliegue exige resultados de cada suite y de cada cliente seleccionado.

## Fase 6 - CD selectivo QA

En qa o dev con QA_ALLOW_DEV_DEPLOY=true, usar CI manual con target_env=qa, deploy_to_aws=true e
infrastructure=off. CI manual valida los cuatro servicios, sus dependencias
y clientes. CD solo publica los componentes pendientes. Los pushes no despliegan.
run_qa_load_tests habilita k6 en QA. Sus umbrales son informativos.

Preparar antes el backend remoto con el flujo initialize si la cuenta es nueva.
Usar TF_STATE_MODE=remote para CD. Configurar los cuatro servicios en TF_VARS_JSON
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
