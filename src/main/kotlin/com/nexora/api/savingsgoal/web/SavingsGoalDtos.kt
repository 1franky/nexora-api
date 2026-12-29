package com.nexora.api.savingsgoal.web

import com.nexora.api.account.domain.AccountType
import com.nexora.api.savingsgoal.domain.ContributionInput
import com.nexora.api.savingsgoal.domain.SavingsFrequency
import com.nexora.api.savingsgoal.domain.SavingsGoalStatus
import com.nexora.api.savingsgoal.domain.SavingsGoalView
import com.nexora.api.savingsgoal.domain.SavingsPlanInput
import com.nexora.api.savingsgoal.domain.SavingsPlanPreview
import com.nexora.api.savingsgoal.domain.SavingsSlotStatus
import com.nexora.api.savingsgoal.domain.SavingsStrategy
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.constraints.DecimalMin
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class SavingsPlanPreviewRequest(
    @field:NotNull(message = "La meta es obligatoria.")
    @field:DecimalMin(value = "0.0", inclusive = false, message = "La meta debe ser mayor a cero.")
    @field:Schema(description = "Monto a juntar, en pesos enteros, en la moneda de la cuenta destino.")
    val targetAmount: BigDecimal,

    @field:NotNull(message = "La frecuencia es obligatoria.")
    @field:Schema(description = "SEMIMONTHLY (quincenal: días 15 y último del mes) o MONTHLY.")
    val frequency: SavingsFrequency,

    @field:Min(1) @field:Max(31)
    @field:Schema(description = "Solo para MONTHLY: día de aportación (si el mes no lo tiene, el último día).")
    val dayOfMonth: Int? = null,

    @field:NotNull(message = "La fecha de inicio es obligatoria.")
    val startDate: LocalDate,

    @field:NotNull(message = "La fecha de fin es obligatoria.")
    @field:Schema(description = "Inclusive. Anual = 31 de diciembre; semestral = 6 meses después del inicio.")
    val endDate: LocalDate,

    @field:Schema(description = "Incremento de las escaleras en pesos enteros. Si se omite, se sugiere uno.")
    val ladderStep: BigDecimal? = null,

    @field:Schema(description = "Semilla del orden aleatorio. Si se omite, se genera una; mándala al crear para conservar el orden.")
    val seed: Int? = null,
) {
    fun toInput() = SavingsPlanInput(targetAmount, frequency, dayOfMonth, startDate, endDate, ladderStep, seed)
}

data class SavingsGoalRequest(
    @field:NotBlank(message = "El nombre es obligatorio.")
    @field:Size(max = 120)
    val name: String,

    @field:NotNull(message = "La cuenta destino es obligatoria.")
    @field:Schema(description = "Cuenta de ahorro (SAVINGS) donde caen todas las aportaciones. No se puede cambiar después.")
    val accountId: UUID,

    @field:NotNull(message = "El plan es obligatorio.")
    val strategy: SavingsStrategy,

    @field:NotNull(message = "La meta es obligatoria.")
    @field:DecimalMin(value = "0.0", inclusive = false, message = "La meta debe ser mayor a cero.")
    val targetAmount: BigDecimal,

    @field:NotNull(message = "La frecuencia es obligatoria.")
    val frequency: SavingsFrequency,

    @field:Min(1) @field:Max(31)
    val dayOfMonth: Int? = null,

    @field:NotNull(message = "La fecha de inicio es obligatoria.")
    val startDate: LocalDate,

    @field:NotNull(message = "La fecha de fin es obligatoria.")
    val endDate: LocalDate,

    val ladderStep: BigDecimal? = null,

    @field:Schema(description = "Para LADDER_SHUFFLED: la semilla que devolvió la vista previa, para guardar el mismo orden.")
    val seed: Int? = null,
) {
    fun toInput() = SavingsPlanInput(targetAmount, frequency, dayOfMonth, startDate, endDate, ladderStep, seed)
}

@Schema(description = "Solo se cambian el nombre y la meta; la cuenta destino y el plan son fijos.")
data class SavingsGoalUpdateRequest(
    @field:NotBlank(message = "El nombre es obligatorio.")
    @field:Size(max = 120)
    val name: String,

    @field:NotNull(message = "La meta es obligatoria.")
    @field:DecimalMin(value = "0.0", inclusive = false, message = "La meta debe ser mayor a cero.")
    @field:Schema(description = "La diferencia con la meta anterior se reparte entre las aportaciones pendientes.")
    val targetAmount: BigDecimal,
)

data class ContributionRequest(
    @field:NotNull(message = "El periodo es obligatorio.")
    val periodId: UUID,

    @field:NotNull(message = "La cuenta de origen es obligatoria.")
    @field:Schema(description = "Cuenta de débito o ahorro de donde sale el dinero; se elige en cada aportación.")
    val fromAccountId: UUID,

    @field:DecimalMin(value = "0.0", inclusive = false, message = "El monto debe ser mayor a cero.")
    @field:Schema(description = "Si se omite, el monto que toca. Si es menor, lo que falta se reparte en lo pendiente; si es mayor, lo pendiente no cambia.")
    val amount: BigDecimal? = null,

    @field:Schema(description = "Fecha de la transferencia; por defecto hoy.")
    val date: LocalDate? = null,

    @field:Schema(description = "Solo para BOARD: la casilla que se tacha.")
    val cellId: UUID? = null,
) {
    fun toInput() = ContributionInput(periodId, fromAccountId, amount, date, cellId)
}

data class SavingsPlanOptionResponse(
    val strategy: SavingsStrategy,
    @field:Schema(description = "Montos en el orden de los periodos (BOARD/ROULETTE: las casillas, de menor a mayor).")
    val amounts: List<BigDecimal>,
    val minAmount: BigDecimal,
    val maxAmount: BigDecimal,
)

data class SavingsPlanPreviewResponse(
    val periodCount: Int,
    val dates: List<LocalDate>,
    val ladderStep: BigDecimal,
    @field:Schema(description = "El incremento más grande posible para esta meta y plazo.")
    val maxLadderStep: BigDecimal,
    val seed: Int,
    val plans: List<SavingsPlanOptionResponse>,
) {
    companion object {
        fun from(p: SavingsPlanPreview) = SavingsPlanPreviewResponse(
            periodCount = p.dates.size,
            dates = p.dates,
            ladderStep = p.ladderStep,
            maxLadderStep = p.maxLadderStep,
            seed = p.seed,
            plans = p.plans.map { SavingsPlanOptionResponse(it.strategy, it.amounts, it.amounts.min(), it.amounts.max()) },
        )
    }
}

data class SavingsContributionResponse(
    val id: UUID,
    val fromAccountId: UUID,
    val amount: BigDecimal,
    val date: LocalDate,
    @field:Schema(description = "Grupo de la transferencia que generó la aportación.")
    val transferGroupId: UUID,
)

data class SavingsPeriodResponse(
    val id: UUID,
    val number: Int,
    val dueDate: LocalDate,
    @field:Schema(description = "PENDING, PAID o COVERED (ya no hace falta para llegar a la meta).")
    val status: SavingsSlotStatus,
    @field:Schema(description = "Pendiente y con fecha anterior a hoy.")
    val overdue: Boolean,
    val cellId: UUID?,
    @field:Schema(description = "Lo que toca (o lo aportado si está pagado). null en tablero sin elegir o ruleta sin girar.")
    val amount: BigDecimal?,
    val contributions: List<SavingsContributionResponse>,
)

data class SavingsCellResponse(
    val id: UUID,
    val position: Int,
    @field:Schema(description = "null en la ruleta mientras no se sortee (el monto es sorpresa).")
    val amount: BigDecimal?,
    val status: SavingsSlotStatus,
    val periodId: UUID?,
)

data class SavingsGoalResponse(
    val id: UUID,
    val name: String,
    val accountId: UUID,
    val accountName: String,
    val accountType: AccountType,
    val currency: String,
    val targetAmount: BigDecimal,
    @field:Schema(description = "Suma de las aportaciones registradas (no el saldo de la cuenta).")
    val contributedAmount: BigDecimal,
    val remainingAmount: BigDecimal,
    val percent: BigDecimal,
    val status: SavingsGoalStatus,
    val strategy: SavingsStrategy,
    val frequency: SavingsFrequency,
    val dayOfMonth: Int?,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val ladderStep: BigDecimal?,
    @field:Schema(description = "Periodos seguidos pagados a tiempo, hasta hoy.")
    val streak: Int,
    val periodCount: Int,
    val paidPeriodCount: Int,
    @field:Schema(description = "El periodo pendiente más antiguo (puede estar atrasado). null si no queda ninguno.")
    val nextPeriod: SavingsPeriodResponse?,
    val periods: List<SavingsPeriodResponse>,
    val cells: List<SavingsCellResponse>,
    val createdAt: Instant,
) {
    companion object {
        fun from(v: SavingsGoalView): SavingsGoalResponse {
            val g = v.goal
            val cellById = v.cells.associateBy { it.id }
            val contributionsByPeriod = v.contributions.groupBy { it.periodId }
            val periods = v.periods.map { p ->
                SavingsPeriodResponse(
                    id = requireNotNull(p.id),
                    number = p.number,
                    dueDate = p.dueDate,
                    status = p.status,
                    overdue = p.status == SavingsSlotStatus.PENDING && p.dueDate < v.today,
                    cellId = p.cellId,
                    amount = p.cellId?.let { cellById[it]?.amount },
                    contributions = contributionsByPeriod[p.id].orEmpty().sortedBy { it.date }.map { c ->
                        SavingsContributionResponse(requireNotNull(c.id), c.fromAccountId, c.amount, c.date, c.transferGroupId)
                    },
                )
            }
            val hidden = g.strategy == SavingsStrategy.ROULETTE
            val remaining = (g.targetAmount - v.contributedAmount).max(BigDecimal.ZERO)
            return SavingsGoalResponse(
                id = requireNotNull(g.id),
                name = g.name,
                accountId = g.accountId,
                accountName = v.account.name,
                accountType = v.account.type,
                currency = v.account.currency,
                targetAmount = g.targetAmount,
                contributedAmount = v.contributedAmount,
                remainingAmount = remaining,
                percent = v.contributedAmount.multiply(BigDecimal(100))
                    .divide(g.targetAmount, 2, RoundingMode.HALF_UP).min(BigDecimal(100)),
                status = g.status,
                strategy = g.strategy,
                frequency = g.frequency,
                dayOfMonth = g.dayOfMonth,
                startDate = g.startDate,
                endDate = g.endDate,
                ladderStep = g.ladderStep,
                streak = v.streak,
                periodCount = periods.size,
                paidPeriodCount = periods.count { it.status == SavingsSlotStatus.PAID },
                nextPeriod = periods.firstOrNull { it.status == SavingsSlotStatus.PENDING },
                periods = periods,
                cells = v.cells.map { c ->
                    SavingsCellResponse(
                        id = requireNotNull(c.id),
                        position = c.position,
                        amount = if (hidden && c.periodId == null && c.status == SavingsSlotStatus.PENDING) null else c.amount,
                        status = c.status,
                        periodId = c.periodId,
                    )
                },
                createdAt = requireNotNull(g.createdAt),
            )
        }
    }
}
