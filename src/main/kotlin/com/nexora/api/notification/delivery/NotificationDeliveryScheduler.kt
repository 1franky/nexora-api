package com.nexora.api.notification.delivery

import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component

/**
 * Push cada minuto en horario diurno: lo que se genera de madrugada (cargos programados, SAT)
 * espera a las 8:00. El resumen por correo sale después de la generación de las 8:00
 * ([com.nexora.api.notification.domain.NotificationScheduler]).
 */
@Component
class NotificationDeliveryScheduler(
    private val pushDispatcher: PushDispatcher,
    private val emailDigestDispatcher: EmailDigestDispatcher,
) {

    @Scheduled(cron = "\${nexora.push.cron}", zone = "America/Mexico_City")
    fun dispatchPush() = pushDispatcher.dispatchPending()

    @Scheduled(cron = "\${nexora.mail.digest-cron}", zone = "America/Mexico_City")
    fun dispatchEmailDigest() = emailDigestDispatcher.dispatchPending()
}
