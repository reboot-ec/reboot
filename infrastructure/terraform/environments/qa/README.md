# QA

QA usa `qa/terraform.tfstate` y la red `10.30.0.0/16` con los valores de ejemplo. Es un ambiente desechable. RDS omite el snapshot final y ECR permite eliminar repositorios con imágenes.

Usa `-Environment qa` con el [flujo de despliegue](../../README.md). Configura el rol ECS para la cuenta activa y el bucket web `reboot-qa-web-<cuenta>`.

El ejemplo de configuración mantiene Identity y Organization. Para consultar
el esquema de los mapas `service_overrides` y
`additional_database_configs`, y agregar un servicio sin aprovisionarlo en
este ambiente, revisa la [guía del catálogo](../../README.md#catálogo-de-servicios).
