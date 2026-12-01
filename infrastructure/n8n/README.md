# Correo de alerta de inicio de sesión

1. En n8n, crea un flujo y selecciona **Import from File**. Abre [login-email-notification.json](workflows/login-email-notification.json).
2. En **Webhook**, selecciona una credencial **Header Auth** con el nombre `X-Reboot-Webhook-Key` y un valor secreto compartido con el emisor. Guarda el valor en n8n y en el almacén de secretos del emisor. Usa HTTPS fuera de una prueba en localhost. [Autenticación de webhooks en n8n](https://docs.n8n.io/integrations/builtin/core-nodes/n8n-nodes-base.webhook/#supported-authentication-methods)
3. En **Send Email**, selecciona una credencial **SMTP** y cambia **From Email** por la dirección autorizada. Para Gmail, usa `smtp.gmail.com`, puerto `465`, SSL/TLS activado, la dirección completa como usuario y una contraseña de aplicación como contraseña. Google requiere la verificación en dos pasos para generar esa contraseña. [Configuración de Gmail en n8n](https://docs.n8n.io/integrations/builtin/credentials/send-email/gmail/) · [Contraseñas de aplicación de Google](https://support.google.com/accounts/answer/185833)
4. Guarda y activa el flujo. Copia la **Production URL** del nodo **Webhook**. El emisor debe enviar el `POST` tras un inicio de sesión correcto, con el correo y nombre de la cuenta autenticada y, si está disponible, `clientType`. [URLs de prueba y producción en n8n](https://docs.n8n.io/integrations/builtin/core-nodes/n8n-nodes-base.webhook/#webhook-urls)

## Probar con PowerShell

Ajusta la URL y el destinatario de prueba. Carga previamente el valor del encabezado en `REBOOT_WEBHOOK_KEY` desde tu almacén de secretos.

```powershell
$loginWebhook = 'http://localhost:5678/webhook/reboot/login-email'
$loginHeaders = @{ 'X-Reboot-Webhook-Key' = $env:REBOOT_WEBHOOK_KEY }
$loginPayload = @{
    email = 'destinatario@example.com'
    fullName = 'Usuario de Prueba'
    clientType = 'Web'
}

Invoke-RestMethod -Uri $loginWebhook -Method Post -Headers $loginHeaders -ContentType 'application/json' -Body ($loginPayload | ConvertTo-Json)

$loginPayload.Remove('fullName')
Invoke-RestMethod -Uri $loginWebhook -Method Post -Headers $loginHeaders -ContentType 'application/json' -Body ($loginPayload | ConvertTo-Json)
```

La primera petición devuelve HTTP 200 con `{"ok":true}` después de que SMTP acepte el mensaje. La segunda devuelve HTTP 400 con un error de validación y no envía correo. La hora del mensaje corresponde a la ejecución del flujo y se muestra en UTC.
