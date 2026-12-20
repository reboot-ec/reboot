# REBOOT-60 · Infraestructura desde CI

El workflow reutilizable `terraform.yml` recibe `target`, `operation`, `digests` y
`allow_destroy`. CI lo invoca después de los controles obligatorios. QA usa la rama
`qa` y PROD usa `main`. La [excepción manual para dev](environments/qa/README.md)
requiere QA_ALLOW_DEV_DEPLOY=true en el repositorio y autorización de los entornos QA.

## Configuración previa

En cada Environment `qa` y `prod` configura las siguientes variables y secretos.

| Nombre | Uso |
| --- | --- |
| AWS_ACCOUNT_ID | Cuenta Academy esperada en us-east-1 |
| TF_STATE_BUCKET | Nombre exacto del bucket, normalmente reboot-terraform-state-<cuenta> |
| TF_STATE_KEY | Clave existente, normalmente qa/terraform.tfstate o prod/terraform.tfstate |
| TF_STATE_MODE | remote para estado verificado, new para entorno vacío, pending para bloquear migraciones |
| AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY, AWS_SESSION_TOKEN | Secretos temporales de la misma sesión Academy |
| TF_VARS_JSON | Secreto con los valores completos del entorno en formato tfvars JSON, incluidos los overrides y bases de Device y Publication |
| TF_PLAN_KEY | Secreto aleatorio exclusivo del entorno de al menos 32 caracteres, sin saltos de línea |

Crea `qa-terraform-apply` y `prod-terraform-apply` con revisores obligatorios,
sin autoaprobación ni bypass. Solo después configura el secreto de entorno
`TF_APPROVAL_ENABLED=true` exclusivamente allí. La revisión depende de esas
reglas externas. No definas ese secreto en el repositorio ni en la organización.

## Operación

- En CI manual selecciona la rama y target correspondientes. El valor inicial
  `off` mantiene los controles locales. `plan` consulta infraestructura existente.
  `apply` genera un plan nuevo para revisión dentro de la misma ejecución.
- Reserva `initialize` para una cuenta e inventario revisados, con modo `new`.
  Descarta previamente estados locales, claves alternativas y recursos huérfanos.
  La búsqueda automática cubre etiquetas y nombres conocidos, sin garantizar
  detección de recursos renombrados o sin etiquetas. El bootstrap puede crear
  y proteger el bucket antes de la revisión del plan. Conserva el cifrado KMS
  existente y deja intacta la clave bootstrap/terraform.tfstate. Los controles
  de un backend existente deben estar activos antes de operar en modo remote.
- Para iniciar sin imágenes configura `deploy_ecs=false` y desactiva rutas en los
  overrides. CI activa `prepare_cluster=true`. Conserva ambos valores en las
  ejecuciones posteriores hasta la fase de despliegue. Tras inicializar cambia
  el modo a remote. Ante un fallo parcial, revisa el estado antes de reintentar.
- Revisa las acciones y direcciones del resumen. Para inspección completa en
  un equipo autorizado, descifra review.gpg con GPG, verifica el SHA-256 del ZIP
  contra el resumen y consulta review.tfplan con Terraform 1.13.5 y los mismos
  proveedores. Mantén los archivos descifrados fuera del repositorio y de logs.
  El artefacto cifrado expira en un día. Apply usa ese plan guardado. Cualquier
  eliminación o reemplazo requiere además `allow_destroy`. Los cambios de tareas
  y servicios ECS quedan bloqueados incluso con esa autorización.
- Si la sesión vence, renueva los tres secretos y vuelve a planificar. Ante
  migraciones pendientes, bloqueos o inconsistencias, detén el flujo y revisa
  el backend manualmente. El runner no puede consultar estados de otros equipos.

## Selección y contrato

La variable de repositorio `TF_BRANCH_PLANS=true` habilita solo planes en pushes
seleccionados. Mantén `LAST_SUCCESSFUL_QA_SHA` y `LAST_SUCCESSFUL_PROD_SHA` como
referencias del último despliegue confirmado. Una referencia inválida amplía la
selección por precaución. Para cada prefijo QA o PROD, usa `<PREFIJO>_PENDING_DEPLOYMENT=true`
para marcar pendientes y `<PREFIJO>_IMAGE_DIGESTS` para un mapa JSON parcial de
identity, organization, device y publication con valores sha256 de 64 dígitos
hexadecimales. Se compara como texto con `<PREFIJO>_APPLIED_IMAGE_DIGESTS`.
Estas referencias son externas y no se actualizan durante el refactor.

Los digests explícitos prevalecen sobre los de tfvars, ECS activo y estado, en
ese orden. Las configuraciones heredadas sin digest conservan resolución por
tag. El output JSON `deployment` expone únicamente salidas permitidas del
estado aplicado o sin cambios. Las claves opcionales pueden faltar mientras
los servicios estén inactivos. No se publican imágenes ni se promueven versiones.
