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
  El job AWS previo conserva sus filtros legacy para QA y la opcion manual.
  No consume los candidatos nuevos.

## Fase 3 · Backend CI

El job backend invoca backend-ci.yml con services en JSON. Cada entrada usa
un runner independiente con Java 17, Maven Wrapper y JaCoCo 0.8.12.
Identity y Organization usan H2 con Surefire para sus integraciones.
Device y Publication usan PostgreSQL, Kafka y Failsafe. El catalogo declara
las suites obligatorias. Una suite omitida o cobertura ausente bloquea CI.

Los artefactos por servicio son los XML de pruebas y cobertura, el JAR y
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

## Fase 4 · Frontend CI

`frontend-ci.yml` recibe `frontend_clients`, el entorno y la opcion de empaquetado.
Con Node 24 y npm ci ejecuta lint, typecheck, las pruebas de node:test del
cliente API y las de interfaz con Chrome una vez por seleccion de clientes.
Desde frontend se puede crear el directorio coverage y ejecutar
`npm run test:coverage` y `npm run test:ui`. El LCOV de Node cubre los modulos
TypeScript cargados por las pruebas del cliente API. No mide el navegador.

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
El artefacto Web de CI no sustituye la compilacion de despliegue que resuelve
los valores efectivos de Terraform. No incluir secretos en variables VITE_*.

El job e2e-tests consume tests aunque no haya clientes ni servicios seleccionados.
Con Playwright ejecuta Chromium sobre Vite local con JWT y los cuatro servicios.
Los reportes HTML y JUnit incluyen evidencias de fallos (capturas y trazas).
Usar solo datos sinteticos. Los reportes, LCOV, Web, NSIS, AppImage y APK debug
se conservan siete dias y el dist intermedio un dia. El control previo al
despliegue exige resultados de cada suite y de cada cliente seleccionado.
