# n8n en EC2

Activa `enable_n8n` en el ambiente correspondiente. Configura `bastion_instance_profile_name` para acceder al editor por un túnel de Session Manager al output `n8n_private_ip`, puerto 5678. El [flujo de despliegue](../../README.md#bastion-con-session-manager) describe los túneles. Sin bastion, la modalidad de laboratorio usa un túnel SSH con `n8n_admin_cidr` restringido y `n8n_key_name`. El acceso directo al editor es opcional para el laboratorio y queda deshabilitado cuando usas bastion.

Importa el [workflow de login](../../../n8n/README.md), configura SMTP y Header Auth y verifica el envío desde el túnel. Cuando funcione, guarda el valor de Header Auth en un secreto propio del ambiente. Configura `n8n_webhook_key_secret_arn` y `enable_n8n_login_notifications`, y vuelve a aplicar con el mismo identificador de release. Identity envía las notificaciones al webhook privado. El rol de ejecución ECS debe poder leer el secreto.
