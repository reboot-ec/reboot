# ECS y ECR

El módulo crea los repositorios ECR de Identity, Organization y Keycloak, grupos de logs y redes de las tareas. Con `deploy_ecs=true`, Terraform consulta ambos tags de aplicación en ECR antes de crear el clúster, definiciones y servicios. Fargate usa los digests devueltos por ECR. Keycloak agrega su propio servicio mediante el módulo correspondiente.

Las tareas de Identity y Organization solo reciben tráfico desde el ALB interno. Los endpoints privados de Secrets Manager, ECR, CloudWatch Logs y S3 permiten arrancar sin NAT. El rol de ejecución debe leer los secretos referenciados, descargar imágenes de ECR y publicar logs. Las bases y las tareas tienen direcciones privadas.

Los tags `qa-*` y `prod-*` quedan protegidos contra sobrescritura en los repositorios de su ambiente. Los alias existentes se conservan para que las automatizaciones anteriores puedan migrar. El [flujo de despliegue](../../README.md) publica, comprueba y aplica las versiones gestionadas por Terraform.
