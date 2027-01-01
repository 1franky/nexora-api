package com.nexora.api.notification.domain

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

interface NotificationRepository : JpaRepository<Notification, UUID> {
    fun findAllByUserIdOrderByCreatedAtDesc(userId: UUID): List<Notification>
    fun findAllByUserIdAndStatusOrderByCreatedAtDesc(userId: UUID, status: NotificationStatus): List<Notification>
    fun findByIdAndUserId(id: UUID, userId: UUID): Notification?

    /** Evita generar la misma notificación dos veces para el mismo día lógico (ver [Notification.forDate]). */
    fun existsByUserIdAndTypeAndRelatedEntityIdAndForDate(
        userId: UUID,
        type: NotificationType,
        relatedEntityId: UUID,
        forDate: LocalDate,
    ): Boolean

    fun findTop500ByPushProcessedAtIsNullOrderByCreatedAt(): List<Notification>
    fun findAllByEmailProcessedAtIsNullOrderByCreatedAt(): List<Notification>

    // UPDATE directo y no save(): guardar la entidad completa pisaría un «leída» hecho mientras se enviaba.
    @Transactional
    @Modifying
    @Query("update Notification n set n.pushProcessedAt = :now where n.id in :ids")
    fun markPushProcessed(ids: List<UUID>, now: Instant)

    @Transactional
    @Modifying
    @Query("update Notification n set n.emailProcessedAt = :now where n.id in :ids")
    fun markEmailProcessed(ids: List<UUID>, now: Instant)
}
