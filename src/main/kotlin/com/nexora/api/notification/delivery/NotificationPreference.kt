package com.nexora.api.notification.delivery

import com.nexora.api.common.domain.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Entity
@Table(name = "notification_preferences")
class NotificationPreference(

    @Column(name = "user_id", nullable = false)
    var userId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    var category: NotificationCategory,

    @Column(name = "push_enabled", nullable = false)
    var pushEnabled: Boolean,

    @Column(name = "email_enabled", nullable = false)
    var emailEnabled: Boolean,

) : BaseEntity()

interface NotificationPreferenceRepository : JpaRepository<NotificationPreference, UUID> {
    fun findAllByUserId(userId: UUID): List<NotificationPreference>
}

/** Canales activos de una categoría. Los valores por defecto son los de quien nunca tocó Ajustes. */
data class ChannelSettings(val pushEnabled: Boolean = true, val emailEnabled: Boolean = false)

@Service
class NotificationPreferenceService(
    private val repository: NotificationPreferenceRepository,
) {

    /** Siempre trae todas las categorías, en el orden del enum. */
    fun forUser(userId: UUID): Map<NotificationCategory, ChannelSettings> {
        val saved = repository.findAllByUserId(userId).associateBy { it.category }
        return NotificationCategory.entries.associateWith { category ->
            saved[category]?.let { ChannelSettings(it.pushEnabled, it.emailEnabled) } ?: ChannelSettings()
        }
    }

    /** Las categorías que no vengan en [changes] se quedan como estaban. */
    @Transactional
    fun update(userId: UUID, changes: Map<NotificationCategory, ChannelSettings>) {
        val saved = repository.findAllByUserId(userId).associateBy { it.category }
        for ((category, settings) in changes) {
            val preference = saved[category]
                ?: NotificationPreference(userId, category, settings.pushEnabled, settings.emailEnabled)
            preference.pushEnabled = settings.pushEnabled
            preference.emailEnabled = settings.emailEnabled
            repository.save(preference)
        }
    }
}
