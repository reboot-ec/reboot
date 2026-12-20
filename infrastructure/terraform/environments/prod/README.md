# Prod

Prod usa `prod/terraform.tfstate` y la red `10.40.0.0/16` con los valores de ejemplo. RDS protege contra borrado y exige snapshot final por defecto. Los secretos tienen siete días de recuperación.

## Capacidad en AWS Academy

| Recurso | QA | Prod académico |
|---|---:|---:|
| Tareas Fargate por microservicio después de publicar imágenes | 1 | 2 |
| Almacenamiento inicial por instancia RDS de aplicación | 30 GiB | 40 GiB |
| Tope de autoescalado de almacenamiento por instancia RDS | 60 GiB | 80 GiB |
| Retención de backups automatizados | 7 días | 14 días |

Ambos ambientes usan `db.t4g.small`, RDS Single-AZ y la misma arquitectura de red y servicios. Con `deploy_ecs = false` se aprovisiona la base sin tareas. Dos tareas permiten demostrar replicación en Prod, pero la configuración mantiene RDS Single-AZ y carece de redundancia regional.

`ecs_desired_count` es el valor heredado para Identity y Organization. Para
ajustar la capacidad de un solo servicio, usa su entrada en
`service_overrides`; la misma configuración estructurada se utiliza en QA y
Prod, con valores independientes por ambiente. Las bases adicionales heredan
la clase, almacenamiento y backups de Prod salvo que se configuren overrides.

Antes del plan de Prod, revisa **AWS Academy Learner Lab → Launch AWS Academy Learner Lab** y consulta los créditos restantes, las restricciones de servicios y las cuotas de la cuenta activa en `us-east-1`. Cuenta también los recursos de QA si ambos ambientes estarán activos a la vez. Si la cuota o el saldo no permiten dos tareas por microservicio, ajusta `ecs_desired_count = 1` para esa sesión y conserva el perfil de almacenamiento y respaldo de Prod según el presupuesto disponible.

## Promoción desde QA

Desde `main`, iniciar [Manual QA to PROD promotion](../../../../.github/workflows/promote.yml) con el ID de la última ejecución manual exitosa de QA en `qa_run`. Reservar `initialize` para infraestructura vacía con `TF_STATE_MODE=new`. El [workflow de producción](../../../../.github/workflows/production.yml) comprueba el árbol Git y la evidencia de QA, transfiere imágenes por digest y empaqueta los clientes seleccionados con configuración PROD. Revisar y aprobar los planes según la [guía de Actions](../../github-actions.md). Comprobar ECS, salud, smoke y manifiesto antes de dar la entrega por válida.

 Proporciona un rol ECS y secretos propios de Prod. En una migración, revisa el cambio de ALB y que las bases se conserven en el plan.
