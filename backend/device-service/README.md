# Device Service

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

## Pruebas con PostgreSQL local

Ejecuta Failsafe contra la base local de Device. Usa la contraseña de aplicación configurada en tu `.env`. Ajusta el puerto JDBC si cambiaste el puerto publicado.

```powershell
docker compose @deviceCompose up -d --wait device-db
$env:DEVICE_TEST_JDBC_URL = 'jdbc:postgresql://127.0.0.1:5434/device_db?sslmode=disable'
$env:DEVICE_TEST_DB_USER = 'device_user'
$deviceTestPassword = Read-Host 'Contraseña local de Device' -AsSecureString
$env:DEVICE_TEST_DB_PASSWORD = [System.Net.NetworkCredential]::new('', $deviceTestPassword).Password
.\mvnw.cmd -B -ntp -pl backend/device-service -am clean verify
Remove-Item Env:DEVICE_TEST_DB_PASSWORD
```

Si el wrapper de Windows no se inicia, usa el mismo comando con `mvn` de una instalación Maven 3.9.6 y `JAVA_HOME` apuntando a JDK 17.

La URL de pruebas admite solo `127.0.0.1` o `localhost`, con puerto explícito y base `device_db`. Puedes añadir `sslmode`, `stringtype`, `allowEncodingChanges`, `ApplicationName`, `connectTimeout` o `socketTimeout`. La base del ejemplo local usa `sslmode=disable`. Las credenciales se proporcionan con las variables de pruebas.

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

El ALB consulta `GET /actuator/health` en el puerto 8083. Actuator muestra el estado y los nombres de los grupos, con los detalles y los componentes ocultos. Readiness comprueba PostgreSQL y liveness comprueba el proceso. La cadena de seguridad habilita esas tres sondas y deniega el resto de las rutas. Habilitar la API funcional requiere la configuración de autenticación aprobada, los permisos de red y de Secrets Manager, y comprobar la versión efectiva de RDS.
