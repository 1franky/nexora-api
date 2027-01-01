package com.nexora.api.email

import org.springframework.web.util.HtmlUtils

data class NotificationDigestEmailContent(val subject: String, val text: String, val html: String)

private const val FOOTER = "Recibes este resumen porque activaste los avisos por correo. Puedes apagarlos en Configuración, dentro de Nexora."

/**
 * Resumen diario de avisos (B17), con los pares título/mensaje en orden. Mismas limitaciones de
 * HTML que [passwordResetEmailContent]. Los mensajes incluyen texto que escribe el usuario
 * (nombres de tarjetas, metas, cargos), así que en el HTML van escapados.
 */
fun notificationDigestEmailContent(notifications: List<Pair<String, String>>): NotificationDigestEmailContent {
    val subject = notifications.singleOrNull()?.first ?: "Tienes ${notifications.size} avisos en Nexora"
    val text = notifications.joinToString("\n\n") { (title, message) -> "$title\n$message" } + "\n\n$FOOTER"

    val items = notifications.joinToString("\n") { (title, message) ->
        """
                        <p style="margin:0 0 4px; font-size:15px; font-weight:600; color:#18181b;">${escape(title)}</p>
                        <p style="margin:0 0 20px; font-size:14px; color:#3f3f46;">${escape(message)}</p>
        """.trim('\n')
    }
    val html = """
<!DOCTYPE html>
<html lang="es">
  <body style="margin:0; padding:32px 16px; background-color:#f4f4f5; font-family:-apple-system,Helvetica,Arial,sans-serif;">
    <table role="presentation" width="100%" cellpadding="0" cellspacing="0">
      <tr>
        <td align="center">
          <table role="presentation" width="100%" style="max-width:480px;" cellpadding="0" cellspacing="0">
            <tr>
              <td style="background-color:#ffffff; border-radius:12px; padding:32px 28px;">
                <p style="margin:0 0 4px; font-size:15px; font-weight:600; color:#18181b;">Nexora</p>
                <p style="margin:0 0 24px; font-size:14px; color:#71717a;">Tus avisos de hoy</p>
$items
                <p style="margin:8px 0 0; font-size:13px; color:#a1a1aa;">$FOOTER</p>
              </td>
            </tr>
          </table>
        </td>
      </tr>
    </table>
  </body>
</html>
    """.trim()

    return NotificationDigestEmailContent(subject, text, html)
}

private fun escape(value: String): String = HtmlUtils.htmlEscape(value, "UTF-8")
