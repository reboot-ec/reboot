# Publication Service

Base de persistencia del Publication Service. Usa Java 17, Spring Boot 3.2.5,
PostgreSQL 16, Flyway y Hibernate. Mantiene una base independiente
(`publication_db`); los UUID de dispositivos y propietarios son referencias
externas y no tienen claves foráneas hacia otras bases. Esta entrega no incluye
operaciones funcionales de publicación ni integración REST o Kafka. Actuator
expone únicamente la salud del servicio.

## Desarrollo local con Docker Compose

Completa las variables `PUBLICATION_*` de `.env` con credenciales locales. El
ejemplo de `.env.example` contiene solo valores de reemplazo. Desde la raíz:

```powershell
$publicationCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.publication.yml')
docker compose @publicationCompose config --quiet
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

## Persistencia y pruebas

Flyway aplica `V1__create_publication_schema.sql`; Hibernate usa
`ddl-auto=validate`. La migración crea las publicaciones, sus medios, el
outbox y el registro de eventos consumidos documentados. Incluye checks de
tipos/estados/precio/orden/reintentos, índices de consulta y el índice único
parcial que limita a un anuncio activo por dispositivo. El único FK es de
`publication_media` a `publications`, dentro de PublicationDB.

Las pruebas Failsafe apuntan únicamente a una base PostgreSQL local de
loopback, inician la aplicación, validan migraciones y health check, y
comprueban persistencia y el índice único. Primero inicia la base local:

```powershell
$publicationCompose = @('--env-file', '.env', '-f', 'infrastructure/docker/compose.yml', '-f', 'infrastructure/docker/compose.publication.yml')
docker compose @publicationCompose up -d --wait publication-db
$env:PUBLICATION_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:5435/publication_db?sslmode=disable'
$env:PUBLICATION_TEST_DB_USER = 'publication_user'
$publicationTestPassword = Read-Host 'Publication test database password' -AsSecureString
$env:PUBLICATION_TEST_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $publicationTestPassword).Password
.\mvnw.cmd -B -ntp -pl backend\publication-service -am clean verify
Remove-Item Env:PUBLICATION_TEST_DB_PASSWORD, Env:PUBLICATION_TEST_DB_USER, Env:PUBLICATION_TEST_JDBC_URL
```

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
