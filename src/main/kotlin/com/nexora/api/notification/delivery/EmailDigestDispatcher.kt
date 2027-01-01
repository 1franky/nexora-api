package com.nexora.api.notification.delivery

import com.nexora.api.email.EmailSender
import com.nexora.api.email.notificationDigestEmailContent
import com.nexora.api.notification.domain.Notification
import com.nexora.api.notification.domain.NotificationRepository
import com.nexora.api.notification.domain.NotificationStatus
import com.nexora.api.user.domain.UserRepository
import com.nexora.api.user.domain.UserStatus
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val MAX_ATTEMPTS = 3
private const val RETRY_DELAY_MILLIS = 2_000L

/** Manda a cada usuario un solo correo con sus avisos pendientes (plan-notificaciones-push-email.md). */
@Service
class EmailDigestDispatcher(
    private val notificationRepository: NotificationRepository,
    private val userRepository: UserRepository,
    private val preferenceService: NotificationPreferenceService,
    private val emailSender: EmailSender,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun dispatchPending(today: LocalDate = LocalDate.now(), now: Instant = Instant.now()) {
        notificationRepository.findAllByEmailProcessedAtIsNullOrderByCreatedAt()
            .groupBy { it.userId }
            .forEach { (userId, pending) ->
                // Un usuario con problemas no debe dejar sin correo a los demás.
                runCatching { dispatchForUser(userId, pending, today, now) }
                    .onFailure { log.error("No se pudo enviar el resumen de avisos al usuario {}", userId, it) }
            }
    }

    private fun dispatchForUser(userId: UUID, pending: List<Notification>, today: LocalDate, now: Instant) {
        val user = userRepository.findById(userId).orElse(null)
        val preferences = preferenceService.forUser(userId)
        val toSend = pending.filter {
            user?.status == UserStatus.ACTIVE &&
                it.status == NotificationStatus.UNREAD &&
                !it.isOutdated(today) &&
                preferences.getValue(it.type.category).emailEnabled
        }
        // Si falla queda pendiente para el día siguiente, cuando se descarta lo que ya no sea cierto.
        if (user != null && toSend.isNotEmpty() && !sendWithRetries(user.email, toSend)) return
        notificationRepository.markEmailProcessed(pending.map { requireNotNull(it.id) }, now)
    }

    private fun sendWithRetries(to: String, notifications: List<Notification>): Boolean {
        val content = notificationDigestEmailContent(notifications.map { it.title to it.message })
        repeat(MAX_ATTEMPTS) { attempt ->
            if (attempt > 0) Thread.sleep(RETRY_DELAY_MILLIS)
            if (emailSender.send(to, content.subject, content.text, content.html)) return true
        }
        return false
    }
}
