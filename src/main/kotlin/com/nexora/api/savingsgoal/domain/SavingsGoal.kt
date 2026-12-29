package com.nexora.api.savingsgoal.domain

import com.nexora.api.common.domain.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** SEMIMONTHLY = quincenal: los días 15 y último de cada mes. MONTHLY: el día [SavingsGoal.dayOfMonth]. */
enum class SavingsFrequency {
    SEMIMONTHLY,
    MONTHLY,
}

/**
 * Cómo se reparten los montos (plan-metas-ahorro.md, regla 2):
 * - FIXED: meta ÷ periodos.
 * - LADDER_UP / LADDER_DOWN / LADDER_SHUFFLED: escalera a, a+d, a+2d… en orden ascendente,
 *   descendente o aleatorio (reproducible con [SavingsGoal.seed]).
 * - BOARD: tablero; el usuario elige qué casilla tachar en cada periodo.
 * - ROULETTE: el servidor sortea la casilla del periodo cuando el usuario gira.
 */
enum class SavingsStrategy {
    FIXED,
    LADDER_UP,
    LADDER_DOWN,
    LADDER_SHUFFLED,
    BOARD,
    ROULETTE,
    ;

    /** En estas la casilla de cada periodo ya se conoce al crear la meta. */
    val assignsCellsUpfront: Boolean get() = this != BOARD && this != ROULETTE

    val usesLadder: Boolean get() = this != FIXED
}

enum class SavingsGoalStatus {
    ACTIVE,
    COMPLETED,
    CANCELLED,
}

/**
 * Meta de ahorro (B16, plan-metas-ahorro.md). El destino ([accountId], una
 * cuenta SAVINGS) es fijo; el origen de cada aportación se elige al pagar.
 * El avance es la suma de las aportaciones registradas, no el saldo de la cuenta.
 */
@Entity
@Table(name = "savings_goals")
class SavingsGoal(

    @Column(name = "user_id", nullable = false)
    var userId: UUID,

    @Column(name = "account_id", nullable = false, updatable = false)
    var accountId: UUID,

    @Column(nullable = false, length = 120)
    var name: String,

    @Column(name = "target_amount", nullable = false, precision = 19, scale = 4)
    var targetAmount: BigDecimal,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var frequency: SavingsFrequency,

    /** Solo para [SavingsFrequency.MONTHLY]. */
    @Column(name = "day_of_month")
    var dayOfMonth: Int? = null,

    @Column(name = "start_date", nullable = false)
    var startDate: LocalDate,

    /** Inclusive. */
    @Column(name = "end_date", nullable = false)
    var endDate: LocalDate,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var strategy: SavingsStrategy,

    @Column(name = "ladder_step", precision = 19, scale = 4)
    var ladderStep: BigDecimal? = null,

    @Column(name = "seed")
    var seed: Int? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: SavingsGoalStatus = SavingsGoalStatus.ACTIVE,

) : BaseEntity()

/** PENDING: falta pagar. PAID: tiene aportación. COVERED: ya no hace falta (bajó la meta o, antes de V17, lo cubrieron pagos de más). */
enum class SavingsSlotStatus {
    PENDING,
    PAID,
    COVERED,
}

/** Una fecha de aportación de la meta. "Atrasado" no se guarda: es PENDING con [dueDate] < hoy. */
@Entity
@Table(name = "savings_goal_periods")
class SavingsGoalPeriod(

    @Column(name = "goal_id", nullable = false)
    var goalId: UUID,

    @Column(nullable = false)
    var number: Int,

    @Column(name = "due_date", nullable = false)
    var dueDate: LocalDate,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: SavingsSlotStatus = SavingsSlotStatus.PENDING,

    /** Casilla asignada: desde el alta (fijo/escalera), al girar (ruleta) o al pagar (tablero). */
    @Column(name = "cell_id")
    var cellId: UUID? = null,

) : BaseEntity()

/** Un monto de la meta. Pendiente vale lo que toca; pagada, lo aportado (que puede traer excedente). */
@Entity
@Table(name = "savings_goal_cells")
class SavingsGoalCell(

    @Column(name = "goal_id", nullable = false)
    var goalId: UUID,

    @Column(nullable = false)
    var position: Int,

    @Column(nullable = false, precision = 19, scale = 4)
    var amount: BigDecimal,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: SavingsSlotStatus = SavingsSlotStatus.PENDING,

    @Column(name = "period_id")
    var periodId: UUID? = null,

) : BaseEntity()

/** Una aportación: la transferencia [transferGroupId] de [fromAccountId] a la cuenta de la meta. */
@Entity
@Table(name = "savings_contributions")
class SavingsContribution(

    @Column(name = "goal_id", nullable = false)
    var goalId: UUID,

    @Column(name = "period_id", nullable = false)
    var periodId: UUID,

    @Column(name = "cell_id", nullable = false)
    var cellId: UUID,

    @Column(name = "from_account_id", nullable = false)
    var fromAccountId: UUID,

    @Column(nullable = false, precision = 19, scale = 4)
    var amount: BigDecimal,

    /** Parte del plan que cubrió: [amount] sin el excedente. Es lo que recupera la casilla si se borra. */
    @Column(name = "planned_amount", nullable = false, precision = 19, scale = 4)
    var plannedAmount: BigDecimal,

    @Column(nullable = false)
    var date: LocalDate,

    @Column(name = "transfer_group_id", nullable = false)
    var transferGroupId: UUID,

) : BaseEntity()
