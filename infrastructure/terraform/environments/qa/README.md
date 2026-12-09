# QA

QA usa `qa/terraform.tfstate` y la red `10.30.0.0/16` con los valores de ejemplo. Es un ambiente desechable. RDS omite el snapshot final y ECR permite eliminar repositorios con imágenes.

Usa `-Environment qa` con el [flujo de despliegue](../../README.md). Configura el rol ECS para la cuenta activa y el bucket web `reboot-qa-web-<cuenta>`.
