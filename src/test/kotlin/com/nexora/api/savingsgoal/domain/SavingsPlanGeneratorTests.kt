package com.nexora.api.savingsgoal.domain

import com.nexora.api.common.domain.BusinessRuleException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Unitarios de [SavingsPlanGenerator] y [redistribute] (B16, plan-metas-ahorro.md reglas 1, 2 y 5). */
class SavingsPlanGeneratorTests {

    private val year2027Start = LocalDate.of(2027, 1, 1)
    private val year2027End = LocalDate.of(2027, 12, 31)

    @Test
    fun `quincenal en 2027 son 24 fechas, el 15 y el ultimo dia de cada mes`() {
        val dates = SavingsPlanGenerator.periodDates(SavingsFrequency.SEMIMONTHLY, null, year2027Start, year2027End)
        assertEquals(24, dates.size)
        assertEquals(LocalDate.of(2027, 1, 15), dates[0])
        assertEquals(LocalDate.of(2027, 2, 28), dates[3])
        assertEquals(LocalDate.of(2027, 12, 31), dates.last())
    }

    @Test
    fun `mensual el dia 31 cae en el ultimo dia de los meses cortos`() {
        val dates = SavingsPlanGenerator.periodDates(SavingsFrequency.MONTHLY, 31, year2027Start, year2027End)
        assertEquals(12, dates.size)
        assertEquals(LocalDate.of(2027, 2, 28), dates[1])
        assertEquals(LocalDate.of(2027, 4, 30), dates[3])
    }

    @Test
    fun `semestral quincenal desde mitad de mes solo cuenta fechas dentro del plazo`() {
        val dates = SavingsPlanGenerator.periodDates(
            SavingsFrequency.SEMIMONTHLY, null, LocalDate.of(2027, 1, 20), LocalDate.of(2027, 7, 19),
        )
        assertEquals(LocalDate.of(2027, 1, 31), dates.first())
        assertEquals(LocalDate.of(2027, 7, 15), dates.last())
        assertEquals(12, dates.size)
    }

    @Test
    fun `plazo sin fechas se rechaza`() {
        assertThrows<BusinessRuleException> {
            SavingsPlanGenerator.periodDates(SavingsFrequency.MONTHLY, 10, LocalDate.of(2027, 1, 11), LocalDate.of(2027, 2, 9))
        }
    }

    @Test
    fun `todas las estrategias suman exactamente la meta`() {
        for (target in listOf(24_000, 10_001, 7_777, 24)) {
            for (strategy in SavingsStrategy.entries) {
                val amounts = SavingsPlanGenerator.amounts(strategy, BigDecimal(target), 24, step(target), seed = 42)
                assertEquals(24, amounts.size)
                assertEquals(0, BigDecimal(target).compareTo(amounts.sum()), "$strategy con $target")
                assertTrue(amounts.all { it >= BigDecimal.ONE }, "$strategy con $target tiene montos < 1")
            }
        }
    }

    @Test
    fun `escalera ascendente sube de a d y el residuo va a la ultima`() {
        val amounts = SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_UP, BigDecimal(10_000), 4, BigDecimal(25), seed = 0)
        // first = floor((10000 - 25*6)/4) = 2462; residuo 2 a la última.
        assertEquals(listOf(2462, 2487, 2512, 2539).map(::BigDecimal), amounts)
    }

    @Test
    fun `escalera descendente es la ascendente al reves`() {
        val up = SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_UP, BigDecimal(24_000), 24, BigDecimal(50), 0)
        val down = SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_DOWN, BigDecimal(24_000), 24, BigDecimal(50), 0)
        assertEquals(up.reversed(), down)
    }

    @Test
    fun `orden aleatorio es reproducible con la misma semilla`() {
        val a = SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_SHUFFLED, BigDecimal(24_000), 24, BigDecimal(50), 7)
        val b = SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_SHUFFLED, BigDecimal(24_000), 24, BigDecimal(50), 7)
        val c = SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_SHUFFLED, BigDecimal(24_000), 24, BigDecimal(50), 8)
        assertEquals(a, b)
        assertNotEquals(a, c)
        assertEquals(a.sorted(), c.sorted())
    }

    @Test
    fun `incremento demasiado grande se rechaza y el maximo si es valido`() {
        val max = SavingsPlanGenerator.maxLadderStep(BigDecimal(24_000), 24)
        assertThrows<BusinessRuleException> {
            SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_UP, BigDecimal(24_000), 24, max + BigDecimal.ONE, 0)
        }
        val amounts = SavingsPlanGenerator.amounts(SavingsStrategy.LADDER_UP, BigDecimal(24_000), 24, max, 0)
        assertTrue(amounts.first() >= BigDecimal.ONE)
    }

    @Test
    fun `incremento sugerido es un valor redondo`() {
        assertEquals(BigDecimal(25), SavingsPlanGenerator.suggestedLadderStep(BigDecimal(24_000), 24)) // 1000/23 ≈ 43
        assertEquals(BigDecimal.ZERO, SavingsPlanGenerator.suggestedLadderStep(BigDecimal(500), 1))
    }

    @Test
    fun `meta con centavos o menor a un peso por periodo se rechaza`() {
        assertThrows<BusinessRuleException> {
            SavingsPlanGenerator.amounts(SavingsStrategy.FIXED, BigDecimal("1000.50"), 12, BigDecimal.ZERO, 0)
        }
        assertThrows<BusinessRuleException> {
            SavingsPlanGenerator.amounts(SavingsStrategy.FIXED, BigDecimal(10), 12, BigDecimal.ZERO, 0)
        }
    }

    @Test
    fun `repartir pago de menos suma en partes iguales y el residuo a la ultima`() {
        val cells = cells(100, 100, 100)
        val left = redistribute(cells, BigDecimal(50))
        assertEquals(BigDecimal.ZERO, left)
        assertEquals(listOf(116, 116, 118).map(::BigDecimal), cells.map { it.amount })
    }

    @Test
    fun `repartir pago de mas no deja montos negativos y marca cubiertas las que llegan a cero`() {
        val cells = cells(10, 100, 100)
        val left = redistribute(cells, BigDecimal(-60))
        assertEquals(0, left.signum())
        assertEquals(listOf(0, 75, 75).map(::BigDecimal), cells.map { it.amount })
        assertEquals(SavingsSlotStatus.COVERED, cells[0].status)
        assertEquals(BigDecimal(150), cells.map { it.amount }.sum())
    }

    @Test
    fun `repartir pago de mas con centavos los toma de la ultima`() {
        val cells = cells(100, 100)
        redistribute(cells, BigDecimal("-0.50"))
        assertEquals(0, BigDecimal("199.50").compareTo(cells.map { it.amount }.sum()))
        assertEquals(0, BigDecimal("99.50").compareTo(cells[1].amount))
    }

    @Test
    fun `pago de mas mayor a todo lo pendiente devuelve el sobrante`() {
        val cells = cells(100, 100)
        val left = redistribute(cells, BigDecimal(-250))
        assertEquals(0, BigDecimal(-50).compareTo(left))
        assertTrue(cells.all { it.status == SavingsSlotStatus.COVERED })
    }

    private fun step(target: Int) =
        SavingsPlanGenerator.suggestedLadderStep(BigDecimal(target), 24)

    private fun cells(vararg amounts: Int): List<SavingsGoalCell> {
        val goalId = UUID.randomUUID()
        return amounts.mapIndexed { i, a -> SavingsGoalCell(goalId = goalId, position = i + 1, amount = BigDecimal(a)) }
    }

    private fun List<BigDecimal>.sum(): BigDecimal = fold(BigDecimal.ZERO, BigDecimal::add)
}
