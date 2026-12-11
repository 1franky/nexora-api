package com.nexora.api.savingsgoal.domain

import com.nexora.api.common.domain.BusinessRuleException
import com.nexora.api.common.domain.clampedDayOfMonth
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.YearMonth
import kotlin.random.Random

/** Máximo de periodos de una meta (10 años quincenales): evita generar planes absurdos por error. */
const val MAX_SAVINGS_PERIODS = 240

private val NICE_STEPS = listOf(1, 2, 5, 10, 20, 25, 50, 100, 200, 250, 500, 1000, 2000, 2500, 5000, 10000)

/**
 * Fechas y montos de una meta de ahorro (B16, plan-metas-ahorro.md reglas 1 y 2).
 * Funciones puras, sin Spring: lo más delicado de la feature (que todo sume
 * exactamente la meta) se prueba aquí sin base de datos.
 *
 * Los montos son pesos enteros; el residuo de redondeo va a la casilla más grande.
 */
object SavingsPlanGenerator {

    /** Fechas de aportación entre [start] y [end] (inclusive), en orden. */
    fun periodDates(frequency: SavingsFrequency, dayOfMonth: Int?, start: LocalDate, end: LocalDate): List<LocalDate> {
        if (end < start) throw BusinessRuleException("La fecha de fin no puede ser anterior a la de inicio.")
        val dates = mutableListOf<LocalDate>()
        var month = YearMonth.from(start)
        val lastMonth = YearMonth.from(end)
        while (month <= lastMonth) {
            val candidates = when (frequency) {
                SavingsFrequency.SEMIMONTHLY -> listOf(month.atDay(15), month.atEndOfMonth())
                SavingsFrequency.MONTHLY -> {
                    val day = requireNotNull(dayOfMonth) { "dayOfMonth es obligatorio para la frecuencia mensual." }
                    listOf(clampedDayOfMonth(month, day))
                }
            }
            candidates.filterTo(dates) { it in start..end }
            month = month.plusMonths(1)
        }
        if (dates.isEmpty()) throw BusinessRuleException("No hay ninguna fecha de aportación en ese plazo.")
        if (dates.size > MAX_SAVINGS_PERIODS) {
            throw BusinessRuleException("El plazo es demasiado largo: máximo $MAX_SAVINGS_PERIODS aportaciones.")
        }
        return dates
    }

    /**
     * Incremento de escalera sugerido: el valor "bonito" más grande que deja la
     * primera casilla en la mitad del promedio o más (100, 125, 150… se lee mejor
     * que 97, 131, 165…).
     */
    fun suggestedLadderStep(target: BigDecimal, periods: Int): BigDecimal {
        if (periods < 2) return BigDecimal.ZERO
        val average = target.toDouble() / periods
        val ideal = average / (periods - 1)
        val step = NICE_STEPS.lastOrNull { it <= ideal } ?: 0
        return BigDecimal(step)
    }

    /** El incremento más grande con el que la primera casilla sigue siendo de al menos $1. */
    fun maxLadderStep(target: BigDecimal, periods: Int): BigDecimal {
        if (periods < 2) return BigDecimal.ZERO
        val triangle = BigDecimal(periods.toLong() * (periods - 1) / 2)
        return (target - BigDecimal(periods)).max(BigDecimal.ZERO).divide(triangle, 0, RoundingMode.DOWN)
    }

    /**
     * Montos de la estrategia, en el orden de los periodos (para BOARD y ROULETTE,
     * en orden de casilla: ascendente). Siempre suman exactamente [target].
     */
    fun amounts(strategy: SavingsStrategy, target: BigDecimal, periods: Int, ladderStep: BigDecimal, seed: Int): List<BigDecimal> {
        validateTarget(target, periods)
        return when (strategy) {
            SavingsStrategy.FIXED -> fixed(target, periods)
            SavingsStrategy.LADDER_UP, SavingsStrategy.BOARD, SavingsStrategy.ROULETTE -> ladder(target, periods, ladderStep)
            SavingsStrategy.LADDER_DOWN -> ladder(target, periods, ladderStep).reversed()
            SavingsStrategy.LADDER_SHUFFLED -> ladder(target, periods, ladderStep).shuffled(Random(seed))
        }
    }

    fun validateTarget(target: BigDecimal, periods: Int) {
        if (target.stripTrailingZeros().scale() > 0) throw BusinessRuleException("La meta debe ser en pesos enteros.")
        if (target < BigDecimal(periods)) {
            throw BusinessRuleException("La meta debe ser de al menos \$1 por aportación (\$$periods en este plazo).")
        }
    }

    private fun fixed(target: BigDecimal, periods: Int): List<BigDecimal> {
        val base = target.divide(BigDecimal(periods), 0, RoundingMode.DOWN)
        val residue = target - base * BigDecimal(periods)
        return List(periods) { i -> if (i == periods - 1) base + residue else base }
    }

    private fun ladder(target: BigDecimal, periods: Int, step: BigDecimal): List<BigDecimal> {
        if (step < BigDecimal.ZERO || step.stripTrailingZeros().scale() > 0) {
            throw BusinessRuleException("El incremento debe ser en pesos enteros, cero o más.")
        }
        val triangle = BigDecimal(periods.toLong() * (periods - 1) / 2)
        val first = (target - step * triangle).divide(BigDecimal(periods), 0, RoundingMode.DOWN)
        if (first < BigDecimal.ONE) {
            throw BusinessRuleException(
                "Con un incremento de \$${step.toPlainString()} la primera aportación quedaría en cero o negativa. " +
                    "El máximo para esta meta es \$${maxLadderStep(target, periods).toPlainString()}.",
            )
        }
        val amounts = List(periods) { i -> first + step * BigDecimal(i) }.toMutableList()
        val residue = target - amounts.fold(BigDecimal.ZERO, BigDecimal::add)
        amounts[periods - 1] = amounts[periods - 1] + residue
        return amounts
    }
}

/**
 * Reparte [delta] entre [pending] (plan-metas-ahorro.md, regla 5) para que la suma de las casillas
 * siga siendo la meta. delta > 0 suma (pagó de menos o subió la meta); delta < 0 resta (pagó de más
 * o bajó la meta). Se reparte en partes iguales de pesos enteros, el residuo a la última, y ninguna
 * queda negativa: las que llegan a cero pasan a COVERED.
 *
 * Devuelve lo que no se pudo restar (si lo pagado de más supera todo lo pendiente).
 */
fun redistribute(pending: List<SavingsGoalCell>, delta: BigDecimal): BigDecimal {
    if (delta.signum() == 0 || pending.isEmpty()) return delta
    val ordered = pending.sortedBy { it.position }
    if (delta > BigDecimal.ZERO) {
        val share = delta.divide(BigDecimal(ordered.size), 0, RoundingMode.DOWN)
        ordered.forEach { it.amount += share }
        ordered.last().amount += delta - share * BigDecimal(ordered.size)
        return BigDecimal.ZERO
    }
    var remaining = delta.negate()
    var active = ordered.filter { it.amount > BigDecimal.ZERO }
    while (remaining > BigDecimal.ZERO && active.isNotEmpty()) {
        val share = remaining.divide(BigDecimal(active.size), 0, RoundingMode.DOWN)
        if (share.signum() == 0) {
            // Queda menos de $1 por casilla: se toma de la última (y de la anterior si no alcanza).
            for (cell in active.asReversed()) {
                val taken = remaining.min(cell.amount)
                cell.amount -= taken
                remaining -= taken
                if (remaining.signum() == 0) break
            }
        } else {
            for (cell in active) {
                val taken = share.min(cell.amount)
                cell.amount -= taken
                remaining -= taken
            }
        }
        active = active.filter { it.amount > BigDecimal.ZERO }
    }
    ordered.filter { it.amount.signum() == 0 }.forEach { it.status = SavingsSlotStatus.COVERED }
    return remaining.negate()
}
