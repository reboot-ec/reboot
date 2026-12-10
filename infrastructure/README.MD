# Infraestructura de REBOOT

- **Local** usa [Docker Compose](docker/compose.yml) para las dos bases PostgreSQL.
- **QA y Prod** usan VPC, RDS privados, ECR, Fargate y API Gateway con acceso HTTPS a un ALB interno. Los estados están separados en S3.
- **Acceso administrativo** usa un bastion de Session Manager. Keycloak es opcional y tiene su propia base.

Sigue la [guía de despliegue](terraform/README.md) y la [configuración del estado S3](terraform/bootstrap-state/README.md).
