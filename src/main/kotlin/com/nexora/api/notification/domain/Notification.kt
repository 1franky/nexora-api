package com.nexora.api.notification.domain

import com.nexora.api.common.domain.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Eventos de notificación (plan.md, sección 9). B6 genera PAYMENT_DUE,
 * PAYMENT_DUE_SOON e INSTALLMENT_DUE; B15 agrega BUDGET_NEAR_LIMIT y
 * BUDGET_EXCEEDED (presupuestos, plan.md sección 22: una de cada una por
 * presupuesto y mes, con [Notification.forDate] = día 1 del mes). Los demás
 * quedan declarados para no migrar el enum otra vez, pero todavía no se disparan:
 *
 * - PAYMENT_OVERDUE requeriría llevar el estado de pago por ciclo/estado de
 *   cuenta (qué ciclo ya se pagó y cuál no); hoy solo sabemos la *próxima*
 *   fecha límite (siempre futura por construcción, ver BillingCycleCalculator),
 *   no si la anterior quedó sin pagar.
 * - UNUSUAL_EXPENSE necesita detección de anomalías/gastos recurrentes
 *   (sección 31, también posterior al MVP).
 *
 * SAT_SYNC_COMPLETED/SAT_SYNC_FAILED (B11) sí se generan, pero no desde
 * [NotificationService.generateForUser] — [SatSyncService] las crea
 * directamente al terminar una sincronización, porque son un evento
 * puntual disparado por un job async, no una regla recurrente evaluada
 * contra "hoy" como el resto de este enum.
 *
 * SCHEDULED_CHARGE_POSTED/SCHEDULED_CHARGE_FAILED (B14) siguen el mismo
 * patrón: las crea [com.nexora.api.scheduledcharge.domain.ScheduledChargeService]
 * cuando el job diario registra (o no puede registrar) un cargo programado.
 *
 * SAVINGS_CONTRIBUTION_DUE_SOON/SAVINGS_CONTRIBUTION_DUE (B16) son recordatorios de
 * aportación a una meta de ahorro, como los de pago de tarjeta ([Notification.relatedEntityId]
 * = id del periodo). SAVINGS_GOAL_COMPLETED la crea
 * [com.nexora.api.savingsgoal.domain.SavingsGoalService] al alcanzar la meta.
 */
enum class NotificationType {
    PAYMENT_DUE,
    PAYMENT_DUE_SOON,
    PAYMENT_OVERDUE,
    INSTALLMENT_DUE,
    BUDGET_NEAR_LIMIT,
    BUDGET_EXCEEDED,
    UNUSUAL_EXPENSE,
    SAT_SYNC_COMPLETED,
    SAT_SYNC_FAILED,
    SCHEDULED_CHARGE_POSTED,
    SCHEDULED_CHARGE_FAILED,
    SAVINGS_CONTRIBUTION_DUE_SOON,
    SAVINGS_CONTRIBUTION_DUE,
    SAVINGS_GOAL_COMPLETED,
}

enum class NotificationStatus {
    UNREAD,
    READ,
}

/**
 * Aviso para el usuario. Web y Android lo leen con GET /api/v1/notifications, y esta misma tabla es
 * la cola de los canales push y email (B17, plan-notificaciones-push-email.md): basta con guardar
 * un aviso para que [com.nexora.api.notification.delivery] lo entregue.
 */
@Entity
@Table(name = "notifications")
class Notification(

    @Column(name = "user_id", nullable = false)
    var userId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    var type: NotificationType,

    @Column(nullable = false)
    var title: String,

    @Column(nullable = false, length = 1000)
    var message: String,

    /** id de la tarjeta, la cuota o el presupuesto al que se refiere, según [type]. */
    @Column(name = "related_entity_id")
    var relatedEntityId: UUID? = null,

    /**
     * Fecha de referencia ("hoy") con la que se generó — no [BaseEntity.createdAt]
     * (ese es el timestamp real de auditoría). Evita generar la misma
     * notificación dos veces el mismo día lógico, incluso si alguien llama a
     * generateForUser con una fecha explícita distinta a la real.
     */
    @Column(name = "for_date", nullable = false)
    var forDate: LocalDate,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: NotificationStatus = NotificationStatus.UNREAD,

    @Column(name = "read_at")
    var readAt: Instant? = null,

    /** Cuándo se resolvió el push: enviado, o descartado por preferencias o antigüedad. null = pendiente. */
    @Column(name = "push_processed_at")
    var pushProcessedAt: Instant? = null,

    /** Igual que [pushProcessedAt], para el correo resumen diario. */
    @Column(name = "email_processed_at")
    var emailProcessedAt: Instant? = null,

) : BaseEntity()
