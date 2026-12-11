package com.nexora.api.transaction.domain

import com.nexora.api.common.domain.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * Tipos de movimiento (plan.md, sección 3). B2 implementó INCOME, EXPENSE y
 * TRANSFER; B3 agrega CREDIT_CARD_PURCHASE y CREDIT_CARD_PAYMENT. REFUND y
 * ADJUSTMENT quedan para más adelante, ya declarados para no migrar el enum
 * otra vez.
 */
enum class TransactionType {
    INCOME,
    EXPENSE,
    TRANSFER,
    CREDIT_CARD_PURCHASE,
    CREDIT_CARD_PAYMENT,
    REFUND,
    ADJUSTMENT,
}

enum class TransactionStatus {
    POSTED,
    VOIDED,
}

/**
 * Un movimiento afecta a **una** cuenta ([accountId]). Una transferencia se
 * modela como **dos** filas (una por cuenta) que comparten [transferGroupId]
 * y se referencian mutuamente por [counterAccountId] — así nunca se
 * contabiliza como ingreso + gasto (plan.md, regla arquitectónica #4), y el
 * saldo de cada cuenta se calcula igual sin importar el tipo de movimiento.
 *
 * [amount] es siempre la magnitud (> 0) que se muestra al usuario;
 * [balanceEffect] es el valor con signo que realmente se suma al saldo de
 * la cuenta (positivo = entra dinero, negativo = sale dinero).
 */
@Entity
@Table(name = "transactions")
class Transaction(

    @Column(name = "account_id", nullable = false)
    var accountId: UUID,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    var type: TransactionType,

    @Column(nullable = false, precision = 19, scale = 4)
    var amount: BigDecimal,

    @Column(name = "balance_effect", nullable = false, precision = 19, scale = 4)
    var balanceEffect: BigDecimal,

    @Column(nullable = false)
    var date: LocalDate,

    var description: String? = null,

    var reference: String? = null,

    /** Comercio donde se hizo la compra (plan.md, sección 5). Solo aplica a CREDIT_CARD_PURCHASE. */
    var merchant: String? = null,

    @Column(name = "category_id")
    var categoryId: UUID? = null,

    @Column(name = "transfer_group_id")
    var transferGroupId: UUID? = null,

    @Column(name = "counter_account_id")
    var counterAccountId: UUID? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: TransactionStatus = TransactionStatus.POSTED,

    /** Cargo programado que generó este movimiento (B14), si lo generó uno. */
    @Column(name = "scheduled_charge_id")
    var scheduledChargeId: UUID? = null,

    /** Meta de ahorro de la que esta transferencia es una aportación (B16), si lo es. */
    @Column(name = "savings_goal_id")
    var savingsGoalId: UUID? = null,

) : BaseEntity()
