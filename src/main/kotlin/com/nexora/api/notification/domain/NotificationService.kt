package com.nexora.api.notification.domain

import com.nexora.api.budget.domain.BudgetService
import com.nexora.api.budget.domain.BudgetStatus
import com.nexora.api.common.domain.NotFoundException
import com.nexora.api.creditcard.domain.CardPaymentScheduleService
import com.nexora.api.creditcard.domain.CreditCardService
import com.nexora.api.installment.domain.InstallmentPlanService
import com.nexora.api.installment.domain.InstallmentRepository
import com.nexora.api.installment.domain.InstallmentStatus
import com.nexora.api.savingsgoal.domain.SavingsGoalService
import com.nexora.api.savingsgoal.domain.SavingsStrategy
import com.nexora.api.user.domain.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val DUE_SOON_WINDOW_DAYS = 3L

@Service
class NotificationService(
    private val notificationRepository: NotificationRepository,
    private val userRepository: UserRepository,
    private val creditCardService: CreditCardService,
    private val cardPaymentScheduleService: CardPaymentScheduleService,
    private val installmentPlanService: InstallmentPlanService,
    private val installmentRepository: InstallmentRepository,
    private val budgetService: BudgetService,
    private val savingsGoalService: SavingsGoalService,
) {

    private val log = LoggerFactory.getLogger(NotificationService::class.java)

    /**
     * Revisa tarjetas, cuotas y presupuestos del usuario y genera las notificaciones que
     * falten (no duplica si ya se generó una del mismo tipo/entidad hoy).
     * Se llama tanto al listar (para que el usuario siempre vea datos al
     * día al abrir la app) como desde [NotificationScheduler] (para poder
     * empujarlas luego por push/email aunque el usuario no abra la app).
     */
    @Transactional
    fun generateForUser(userId: UUID, today: LocalDate = LocalDate.now()): List<Notification> {
        val created = mutableListOf<Notification>()

        val cards = creditCardService.listForUser(userId)
        val upcomingPaymentsByCard = cardPaymentScheduleService.upcomingPaymentsForUser(userId, today)
        for (card in cards) {
            if (card.currentDebt <= BigDecimal.ZERO) continue
            // El pago que de verdad toca (considera el período de gracia del ciclo ya cerrado),
            // no card.nextPaymentDueDate, que siempre apunta al corte siguiente.
            val payment = upcomingPaymentsByCard[card.creditCard.id] ?: continue
            if (payment.expectedPayment <= BigDecimal.ZERO) continue
            val daysUntilDue = ChronoUnit.DAYS.between(today, payment.dueDate)
            val type = when {
                daysUntilDue == 0L -> NotificationType.PAYMENT_DUE
                daysUntilDue in 1..DUE_SOON_WINDOW_DAYS -> NotificationType.PAYMENT_DUE_SOON
                else -> null
            } ?: continue

            val amount = payment.expectedPayment.setScale(2, RoundingMode.HALF_UP)
            val message = if (type == NotificationType.PAYMENT_DUE) {
                "Tu tarjeta ${card.creditCard.name} vence hoy. Pago estimado: \$$amount."
            } else {
                "Tu tarjeta ${card.creditCard.name} vence en $daysUntilDue día(s). Pago estimado: \$$amount."
            }
            ensureNotification(userId, type, requireNotNull(card.creditCard.id), "Pago de tarjeta", message, today)
                ?.let { created += it }
        }

        val activePlans = installmentPlanService.listActivePlansForUser(userId)
        if (activePlans.isNotEmpty()) {
            val cardNameByCardId = cards.associate { it.creditCard.id to it.creditCard.name }
            val planIds = activePlans.mapNotNull { it.id }
            val dueInstallments = installmentRepository.findAllByInstallmentPlanIdInAndStatusAndDueDateBetween(
                planIds, InstallmentStatus.PENDING, today, today.plusDays(DUE_SOON_WINDOW_DAYS),
            )
            val planById = activePlans.associateBy { it.id }
            for (installment in dueInstallments) {
                val plan = planById[installment.installmentPlanId] ?: continue
                val daysUntilDue = ChronoUnit.DAYS.between(today, installment.dueDate)
                val cardName = cardNameByCardId[plan.creditCardId] ?: "tu tarjeta"
                val amount = installment.amount.setScale(2, RoundingMode.HALF_UP)
                val message = if (daysUntilDue == 0L) {
                    "Tu cuota ${installment.number}/${plan.installmentCount} de $cardName vence hoy. Monto: \$$amount."
                } else {
                    "Tu cuota ${installment.number}/${plan.installmentCount} de $cardName vence en $daysUntilDue día(s). Monto: \$$amount."
                }
                ensureNotification(
                    userId, NotificationType.INSTALLMENT_DUE, requireNotNull(installment.id), "Cuota por vencer", message, today,
                )?.let { created += it }
            }
        }

        created += generateBudgetAlerts(userId, today)
        created += generateSavingsReminders(userId, today)
        return created
    }

    /**
     * Recordatorios de aportación a metas de ahorro (B16, plan-metas-ahorro.md regla 9): igual que
     * el pago de tarjeta, el mismo día (SAVINGS_CONTRIBUTION_DUE) y los días previos
     * (SAVINGS_CONTRIBUTION_DUE_SOON). La aportación es manual: el usuario elige de qué cuenta sale.
     */
    private fun generateSavingsReminders(userId: UUID, today: LocalDate): List<Notification> {
        val created = mutableListOf<Notification>()
        for ((goal, period) in savingsGoalService.pendingPeriodsDueBetween(userId, today, today.plusDays(DUE_SOON_WINDOW_DAYS))) {
            val daysUntilDue = ChronoUnit.DAYS.between(today, period.dueDate)
            val type = if (daysUntilDue == 0L) NotificationType.SAVINGS_CONTRIBUTION_DUE else NotificationType.SAVINGS_CONTRIBUTION_DUE_SOON
            val what = when {
                goal.strategy == SavingsStrategy.ROULETTE && period.cellId == null -> "Gira la ruleta para ver cuánto te toca."
                goal.strategy == SavingsStrategy.BOARD && period.cellId == null -> "Elige qué casilla del tablero vas a tachar."
                else -> savingsGoalService.plannedAmount(period)
                    ?.let { "Monto: \$${it.setScale(2, RoundingMode.HALF_UP)}." } ?: ""
            }
            val whenText = if (daysUntilDue == 0L) "es hoy" else "es en $daysUntilDue día(s)"
            val message = "Tu aportación a «${goal.name}» $whenText. $what".trim()
            ensureNotification(userId, type, requireNotNull(period.id), "Aportación a tu meta", message, today)
                ?.let { created += it }
        }
        return created
    }

    /**
     * B15 (plan.md sección 22): BUDGET_NEAR_LIMIT al llegar al 80 % y BUDGET_EXCEEDED al pasarse,
     * cada una **una vez por presupuesto y mes** (forDate = día 1 del mes). Si ya se avisó que se
     * pasó, no se avisa después que está cerca (p. ej. si se borró un gasto).
     */
    private fun generateBudgetAlerts(userId: UUID, today: LocalDate): List<Notification> {
        val month = YearMonth.from(today)
        val monthKey = month.atDay(1)
        return budgetService.progressForUser(userId, month).mapNotNull { progress ->
            val budgetId = requireNotNull(progress.budget.id)
            val name = progress.category?.let { "de ${it.name}" } ?: "general"
            val spent = progress.spent
            val limit = progress.budget.amount.setScale(2, RoundingMode.HALF_UP)
            when (progress.status) {
                BudgetStatus.EXCEEDED -> ensureNotification(
                    userId, NotificationType.BUDGET_EXCEEDED, budgetId, "Presupuesto excedido",
                    "Te pasaste del presupuesto $name: llevas \$$spent de \$$limit este mes.", monthKey,
                )
                BudgetStatus.NEAR_LIMIT -> {
                    val alreadyExceeded = notificationRepository.existsByUserIdAndTypeAndRelatedEntityIdAndForDate(
                        userId, NotificationType.BUDGET_EXCEEDED, budgetId, monthKey,
                    )
                    if (alreadyExceeded) null else ensureNotification(
                        userId, NotificationType.BUDGET_NEAR_LIMIT, budgetId, "Presupuesto cerca del límite",
                        "Llevas el ${progress.percentUsed.stripTrailingZeros().toPlainString()} % del presupuesto $name: " +
                            "\$$spent de \$$limit este mes.",
                        monthKey,
                    )
                }
                BudgetStatus.OK -> null
            }
        }
    }

    /**
     * Corre la generación para todos los usuarios (usado por el scheduler
     * diario). Cada usuario se procesa en su propia transacción (vía
     * [generateForUser]); si uno falla no debe afectar a los demás.
     */
    fun generateForAllUsers(today: LocalDate = LocalDate.now()) {
        userRepository.findAll().forEach { user ->
            try {
                generateForUser(requireNotNull(user.id), today)
            } catch (ex: Exception) {
                log.warn("No se pudieron generar notificaciones para el usuario {}", user.id, ex)
            }
        }
    }

    fun listForUser(userId: UUID, unreadOnly: Boolean): List<Notification> =
        if (unreadOnly) notificationRepository.findAllByUserIdAndStatusOrderByCreatedAtDesc(userId, NotificationStatus.UNREAD)
        else notificationRepository.findAllByUserIdOrderByCreatedAtDesc(userId)

    @Transactional
    fun markAsRead(userId: UUID, notificationId: UUID): Notification {
        val notification = notificationRepository.findByIdAndUserId(notificationId, userId)
            ?: throw NotFoundException("Notificación no encontrada.")
        if (notification.status == NotificationStatus.UNREAD) {
            notification.status = NotificationStatus.READ
            notification.readAt = Instant.now()
            notificationRepository.save(notification)
        }
        return notification
    }

    @Transactional
    fun markAllAsRead(userId: UUID) {
        val unread = notificationRepository.findAllByUserIdAndStatusOrderByCreatedAtDesc(userId, NotificationStatus.UNREAD)
        val now = Instant.now()
        unread.forEach {
            it.status = NotificationStatus.READ
            it.readAt = now
        }
        notificationRepository.saveAll(unread)
    }

    private fun ensureNotification(
        userId: UUID,
        type: NotificationType,
        relatedEntityId: UUID,
        title: String,
        message: String,
        today: LocalDate,
    ): Notification? {
        val alreadyGeneratedForThisDay = notificationRepository.existsByUserIdAndTypeAndRelatedEntityIdAndForDate(
            userId, type, relatedEntityId, today,
        )
        if (alreadyGeneratedForThisDay) return null
        return notificationRepository.save(Notification(userId, type, title, message, relatedEntityId, today))
    }
}
