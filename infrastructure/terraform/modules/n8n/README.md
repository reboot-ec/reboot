# n8n en EC2

El módulo ejecuta n8n y PostgreSQL en una instancia EC2. Los volúmenes de Docker guardan los datos en el disco gp3 cifrado de la instancia.

## QA en AWS Academy

El flag `enable_n8n` aprovisiona EC2 y su Elastic IP en QA. El flag `enable_n8n_login_notifications` conecta Identity una vez que el workflow pueda enviar correo. Usa `n8n_public_ip` para abrir el túnel SSH desde el CIDR autorizado. El webhook de QA recibe tráfico en la IP privada y el puerto 5678 desde el grupo de las tareas ECS.

### 1. Crear la instancia

En el `terraform.tfvars` de QA, reemplaza el CIDR por el de tu conexión y usa el nombre de un par de claves EC2 cuyo archivo privado tengas. Retira las variables antiguas `n8n_db_password` y `n8n_encryption_key` de ese archivo. El bootstrap de QA genera ambos valores en la instancia y los conserva en `/opt/n8n/.env`.

```hcl
enable_n8n                     = true
n8n_admin_cidr                 = "192.0.2.10/32"
n8n_key_name                   = "vockey"
enable_n8n_login_notifications = false
```

Desde la raíz, conserva las etiquetas vigentes del entorno y genera el plan. Si ya existe una instancia de n8n con datos, revisa si el plan la reemplaza al cambiar el par de claves. En ese caso, conserva sus volúmenes y la clave de cifrado antes de aplicar.

```powershell
$qa = 'infrastructure/terraform/environments/qa'
$plan = Join-Path ([IO.Path]::GetTempPath()) ("reboot-qa-n8n-" + [guid]::NewGuid() + ".tfplan")
terraform "-chdir=$qa" plan -input=false -lock-timeout=30s -var=ecs_desired_count=1 "-out=$plan"
terraform "-chdir=$qa" show -no-color $plan
```

Aplica el plan revisado y elimina el archivo temporal después del ?xito.

```powershell
terraform "-chdir=$qa" apply -lock-timeout=30s $plan
Remove-Item -LiteralPath $plan
$n8nIp = terraform "-chdir=$qa" output -raw n8n_public_ip
ssh -o ExitOnForwardFailure=yes -i 'C:/ruta/clave.pem' -N -L 5678:127.0.0.1:5678 "ec2-user@$n8nIp"
```

Con el túnel abierto, entra en [http://localhost:5678](http://localhost:5678) y crea el usuario propietario. Si el editor no responde tras el arranque, consulta `/var/log/cloud-init-output.log` y `sudo docker compose --project-directory /opt/n8n ps` en EC2.

Si tu red bloquea SSH, configura `n8n_instance_profile_name` con un perfil existente autorizado para Systems Manager. Una vez que la instancia aparezca en línea, instala el [plugin de Session Manager](https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager-working-with-install-plugin.html) y abre el puerto local.

```powershell
$instanceId = terraform "-chdir=$qa" output -raw n8n_instance_id
aws ssm start-session --region us-east-1 --target $instanceId --document-name AWS-StartPortForwardingSession --parameters portNumber=5678,localPortNumber=5678
```

Para una prueba de acceso directo en Academy, puedes establecer `n8n_allow_direct_editor = true` y aplicar el plan. Entonces `n8n_url` devuelve la Elastic IP con el puerto 5678. El acceso HTTP queda limitado a `n8n_admin_cidr`. Usa el túnel para configurar credenciales.

### 2. Configurar y probar el workflow

1. Importa [login-email-notification.json](../../../n8n/workflows/login-email-notification.json). Crea un secreto de texto plano en Secrets Manager en la misma región del entorno. Usa el mismo valor en la credencial **Header Auth** de n8n con el encabezado `X-Reboot-Webhook-Key`. Conserva el ARN.
2. En **Send Email**, configura una credencial SMTP con el remitente autorizado. Los campos SMTP de Identity corresponden a recuperación de contraseña. [Credenciales SMTP de n8n](https://docs.n8n.io/integrations/builtin/credentials/send-email/)
3. Activa el workflow y ejecuta la [prueba por PowerShell](../../../n8n/README.md) con el túnel abierto y un destinatario de prueba que controles. Confirma la recepción antes de conectar Identity.

### 3. Activar Identity

Configura `enable_n8n_login_notifications = true` y `n8n_webhook_key_secret_arn` con el ARN del secreto. El rol de ejecución ECS debe poder leerlo. Repite el plan y apply del paso 1. Espera a que Identity esté estable e inicia sesión con una cuenta de prueba. Verifica que llegue el correo y que indique el cliente que se usó para iniciar sesión. Si falla la notificación, Identity registra un aviso y permite completar el inicio de sesión.

## Configuración existente de prod

Desde `infrastructure/terraform/environments/prod`, completa las variables requeridas del entorno. Inyecta los secretos mediante `TF_VAR_n8n_db_password` y `TF_VAR_n8n_encryption_key` desde el almacén aprobado. Usa valores distintos por entorno y conserva la clave de cifrado para poder recuperar las credenciales de n8n. Limita el acceso al estado de Terraform y a los datos de arranque de EC2.

```powershell
terraform init
terraform plan -target="module.n8n"
terraform apply -target="module.n8n"
terraform output -raw n8n_url
terraform output -raw n8n_public_ip
```

Terraform puede crear o actualizar dependencias de red de n8n aunque el plan esté dirigido al módulo. Revisa el plan antes de aplicar y obtén aprobación antes de ejecutar `apply` en producción. [Selección de recursos en Terraform](https://developer.hashicorp.com/terraform/cli/commands/plan#resource-targeting)

## Crear el flujo de alerta

1. Abre `http://<n8n_public_ip>:5678` cuando termine el arranque y crea la cuenta propietaria. Usa el acceso HTTP para el laboratorio con datos de prueba. Para tráfico real, configura HTTPS en el editor y en el webhook.
2. Crea un flujo con un nodo **Webhook**. Configura **HTTP Method** como `POST`, **Path** como `login-alert` y **Respond** como **Immediately**. Configura **Header Auth** con una credencial cuyo encabezado y valor coincidan con los del emisor.
3. Conecta **Gmail** con la operación **Send** y una credencial OAuth2, o **Send Email** con una credencial SMTP. Para la alerta de laboratorio, fija una dirección de pruebas en **To**, usa el asunto `Alerta de inicio de sesión` y un mensaje breve en texto plano. Mantén las credenciales en n8n.
4. Guarda y activa el flujo. Copia la **Production URL** del nodo Webhook, que en el laboratorio será `http://<n8n_public_ip>:5678/webhook/login-alert`. [Nodo Webhook](https://docs.n8n.io/integrations/builtin/core-nodes/n8n-nodes-base.webhook/) · [Nodo Send Email](https://docs.n8n.io/integrations/builtin/core-nodes/n8n-nodes-base.sendemail/)

## Conectar identity-service

En el entorno donde se ejecuta `identity-service`, asigna la URL completa a la propiedad que consume su cliente de alertas de inicio de sesión. Configura también el encabezado de autenticación en ese cliente con la misma credencial del nodo Webhook. Reinicia o vuelve a desplegar el servicio para cargar la configuración. El nombre de la propiedad del cliente debe confirmarse en la configuración de Spring Boot de la versión desplegada.

El emisor debe enviar un `POST` tras autenticar al usuario correctamente. Usa un cuerpo mínimo, por ejemplo `{"event":"login.succeeded"}`, y omite contraseñas, tokens y datos personales innecesarios. Si la versión desplegada carece de cliente para esa alerta, hace falta implementar el envío en Identity antes de que el flujo pueda dispararse desde un inicio de sesión.

Comprueba el flujo iniciando sesión con una cuenta de prueba. Revisa que la ejecución aparezca en **Executions** y que llegue el correo a la dirección configurada. Si cambia la IP pública tras detener e iniciar EC2, actualiza `WEBHOOK_URL` en `/opt/n8n/.env`, recrea el contenedor y actualiza la URL en Identity.
