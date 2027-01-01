package com.nexora.api.notification.delivery

import com.nexora.api.notification.domain.Notification
import com.nexora.api.notification.domain.NotificationType
import java.time.LocalDate

/** Grupo de avisos que el usuario activa o desactiva por canal (B17). */
enum class NotificationCategory {
    CARDS,
    BUDGETS,
    SAVINGS_GOALS,
    SCHEDULED_CHARGES,
    SAT,
}

val NotificationType.category: NotificationCategory
    get() = when (this) {
        NotificationType.PAYMENT_DUE,
        NotificationType.PAYMENT_DUE_SOON,
        NotificationType.PAYMENT_OVERDUE,
        NotificationType.INSTALLMENT_DUE,
        -> NotificationCategory.CARDS

        NotificationType.BUDGET_NEAR_LIMIT,
        NotificationType.BUDGET_EXCEEDED,
        NotificationType.UNUSUAL_EXPENSE,
        -> NotificationCategory.BUDGETS

        NotificationType.SAVINGS_CONTRIBUTION_DUE_SOON,
        NotificationType.SAVINGS_CONTRIBUTION_DUE,
        NotificationType.SAVINGS_GOAL_COMPLETED,
        -> NotificationCategory.SAVINGS_GOALS

        NotificationType.SCHEDULED_CHARGE_POSTED,
        NotificationType.SCHEDULED_CHARGE_FAILED,
        -> NotificationCategory.SCHEDULED_CHARGES

        NotificationType.SAT_SYNC_COMPLETED,
        NotificationType.SAT_SYNC_FAILED,
        -> NotificationCategory.SAT
    }

/** Su texto dice «hoy» o «en N días»: fuera del día en que se generó ya no es cierto. */
private val DAY_RELATIVE_TYPES = setOf(
    NotificationType.PAYMENT_DUE,
    NotificationType.PAYMENT_DUE_SOON,
    NotificationType.INSTALLMENT_DUE,
    NotificationType.SAVINGS_CONTRIBUTION_DUE_SOON,
    NotificationType.SAVINGS_CONTRIBUTION_DUE,
)

fun Notification.isOutdated(today: LocalDate): Boolean = type in DAY_RELATIVE_TYPES && forDate != today
