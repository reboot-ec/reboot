# Módulo de Application Load Balancer (ALB)

El módulo crea un ALB por ambiente. En el despliegue actual es interno y
privado; no crea un ALB por microservicio. Target groups y reglas se generan
desde el mapa `services`.

## Seguridad y red

- El ALB interno permite TCP/80 únicamente desde el security group del VPC
  Link.
- El módulo ECS agrega reglas de salida desde el security group del ALB al
  security group individual de cada servicio, limitadas al puerto del servicio.
- Cada servicio permite ingreso desde el ALB solo en su puerto.
- Los target groups usan `target_type = "ip"`, compatible con Fargate `awsvpc`.
- El listener responde con un `404` JSON cuando no hay una regla coincidente.

## Configuración de servicios

Cada entrada del mapa `services` incluye:

| Atributo | Descripción |
| --- | --- |
| `port` | Puerto HTTP del target group. |
| `path_prefix` | Prefijo del servicio, por ejemplo `/api/v1/identity`. |
| `priority` | Prioridad única de la regla del listener. |
| `health_check_path` | Endpoint HTTP de salud, actualmente `/actuator/health`. |

El módulo genera un target group y una regla interna por entrada. El ALB solo
acepta tráfico desde el security group del VPC Link; el ambiente mantiene las
rutas API Gateway deshabilitadas hasta que el servicio esté saludable. Para
Identity y Organization conserva los nombres, puertos, prefijos, prioridades
y health checks existentes. Keycloak conserva su regla independiente en el
módulo Keycloak; reserva su prioridad al configurar nuevos servicios.

Las rutas no deben solaparse y las prioridades deben ser únicas. La
configuración de cada servicio en ALB, API Gateway y ECS debe usar el mismo
puerto, prefijo y clave de mapa.

## Outputs

- `alb_dns_name`, `alb_security_group_id` y `http_listener_arn`.
- `target_group_arns`: ARNs keyed por nombre de microservicio.
- `target_group_names`: nombres keyed por nombre de microservicio.
- `identity_target_group_arn` y `organization_target_group_arn`: outputs
  heredados que se mantienen para consumidores actuales.

Consulta [ECS Services](../ecs-services/README.md) para el procedimiento de
alta de una nueva entrada y las consideraciones de migración de estado.
