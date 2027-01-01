package com.nexora.api.notification.delivery

import com.nexora.api.notification.domain.Notification
import com.nexora.api.notification.domain.NotificationRepository
import com.nexora.api.notification.domain.NotificationStatus
import com.nexora.api.user.domain.UserRepository
import com.nexora.api.user.domain.UserStatus
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

private val MAX_PUSH_AGE: Duration = Duration.ofHours(24)

/** Con FCM caído, cada intento puede tardar segundos: se corta la ronda y sigue en la próxima. */
private const val MAX_FAILURES_PER_RUN = 5

/** Entrega por push los avisos pendientes (plan-notificaciones-push-email.md). */
@Service
class PushDispatcher(
    private val notificationRepository: NotificationRepository,
    private val userRepository: UserRepository,
    private val preferenceService: NotificationPreferenceService,
    private val deviceService: PushDeviceService,
    private val pushSender: PushSender,
) {

    /** Sin transacción a propósito: cada aviso se marca al enviarse y no se retiene una conexión durante el HTTP. */
    fun dispatchPending(today: LocalDate = LocalDate.now(), now: Instant = Instant.now()) {
        var failures = 0
        for (notification in notificationRepository.findTop500ByPushProcessedAtIsNullOrderByCreatedAt()) {
            val done = !shouldSend(notification, today, now) || deliver(notification)
            if (done) {
                notificationRepository.markPushProcessed(listOf(requireNotNull(notification.id)), now)
            } else if (++failures >= MAX_FAILURES_PER_RUN) {
                return
            }
        }
    }

    private fun shouldSend(notification: Notification, today: LocalDate, now: Instant): Boolean =
        notification.status == NotificationStatus.UNREAD &&
            !notification.isOutdated(today) &&
            requireNotNull(notification.createdAt) > now.minus(MAX_PUSH_AGE) &&
            preferenceService.forUser(notification.userId).getValue(notification.type.category).pushEnabled &&
            userRepository.findById(notification.userId).orElse(null)?.status == UserStatus.ACTIVE

    /**
     * false = ningún dispositivo lo recibió y conviene reintentar. Si al menos uno lo recibió se da
     * por entregado: reintentar lo repetiría en ese teléfono.
     */
    private fun deliver(notification: Notification): Boolean {
        val results = deviceService.forUser(notification.userId).map { device ->
            pushSender.send(device.token, notification.toPushData()).also { result ->
                if (result == PushResult.INVALID_TOKEN) deviceService.unregister(device.userId, device.token)
            }
        }
        return PushResult.SENT in results || PushResult.RETRY !in results
    }

    private fun Notification.toPushData(): Map<String, String> = buildMap {
        put("notificationId", id.toString())
        put("type", type.name)
        put("title", title)
        put("message", message)
    }
}
