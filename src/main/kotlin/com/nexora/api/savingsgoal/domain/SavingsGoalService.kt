package com.nexora.api.savingsgoal.domain

import com.nexora.api.account.domain.Account
import com.nexora.api.account.domain.AccountService
import com.nexora.api.account.domain.AccountStatus
import com.nexora.api.account.domain.AccountType
import com.nexora.api.audit.domain.AuditEventType
import com.nexora.api.audit.domain.AuditLogService
import com.nexora.api.common.domain.BusinessRuleException
import com.nexora.api.common.domain.NotFoundException
import com.nexora.api.notification.domain.Notification
import com.nexora.api.notification.domain.NotificationRepository
import com.nexora.api.notification.domain.NotificationType
import com.nexora.api.scheduledcharge.domain.ScheduledChargeService
import com.nexora.api.transaction.domain.TransactionService
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.UUID
import kotlin.random.Random

/** Plazo y monto de una meta: lo que pide tanto la vista previa como el alta. */
data class SavingsPlanInput(
    val targetAmount: BigDecimal,
    val frequency: SavingsFrequency,
    val dayOfMonth: Int?,
    val startDate: LocalDate,
    val endDate: LocalDate,
    val ladderStep: BigDecimal?,
    val seed: Int?,
)

data class SavingsPlanOption(val strategy: SavingsStrategy, val amounts: List<BigDecimal>)

data class SavingsPlanPreview(
    val dates: List<LocalDate>,
    val ladderStep: BigDecimal,
    val maxLadderStep: BigDecimal,
    val seed: Int,
    val plans: List<SavingsPlanOption>,
)

data class ContributionInput(
    val periodId: UUID,
    val fromAccountId: UUID,
    /** null = el monto que toca en el plan. */
    val amount: BigDecimal?,
    val date: LocalDate?,
    /** Solo para BOARD: la casilla que se tacha. */
    val cellId: UUID?,
)

/** Una meta con todo lo necesario para mostrarla. */
data class SavingsGoalView(
    val goal: SavingsGoal,
    val account: Account,
    val periods: List<SavingsGoalPeriod>,
    val cells: List<SavingsGoalCell>,
    val contributions: List<SavingsContribution>,
    val today: LocalDate,
) {
    val contributedAmount: BigDecimal = contributions.fold(BigDecimal.ZERO) { acc, c -> acc + c.amount }

    /**
     * Periodos seguidos pagados a tiempo, contando hacia atrás desde el más reciente ya vencido.
     * Un periodo que vence hoy y sigue pendiente todavía no rompe la racha.
     */
    val streak: Int = run {
        val contributionByPeriod = contributions.associateBy { it.periodId }
        var count = 0
        for (period in periods.filter { it.dueDate <= today }.sortedByDescending { it.dueDate }) {
            val onTime = when (period.status) {
                SavingsSlotStatus.PAID -> contributionByPeriod[period.id]?.let { it.date <= period.dueDate } ?: false
                SavingsSlotStatus.COVERED -> true
                SavingsSlotStatus.PENDING -> if (period.dueDate == today) continue else false
            }
            if (!onTime) break
            count++
        }
        count
    }
}

/**
 * Metas de ahorro (B16, plan-metas-ahorro.md). Las reglas de negocio están en
 * la sección «Reglas de negocio» del plan; el reparto de montos en [SavingsPlanGenerator].
 */
@Service
class SavingsGoalService(
    private val goalRepository: SavingsGoalRepository,
    private val periodRepository: SavingsGoalPeriodRepository,
    private val cellRepository: SavingsGoalCellRepository,
    private val contributionRepository: SavingsContributionRepository,
    private val transactionService: TransactionService,
    private val accountService: AccountService,
    private val notificationRepository: NotificationRepository,
    private val auditLogService: AuditLogService,
) {

    /** Los seis planes para el monto y plazo dados, sin guardar nada. */
    fun preview(input: SavingsPlanInput): SavingsPlanPreview {
        validateFrequency(input.frequency, input.dayOfMonth)
        val dates = SavingsPlanGenerator.periodDates(input.frequency, input.dayOfMonth, input.startDate, input.endDate)
        SavingsPlanGenerator.validateTarget(input.targetAmount, dates.size)
        val step = input.ladderStep ?: SavingsPlanGenerator.suggestedLadderStep(input.targetAmount, dates.size)
        val seed = input.seed ?: Random.nextInt()
        val plans = SavingsStrategy.entries.map { strategy ->
            SavingsPlanOption(strategy, SavingsPlanGenerator.amounts(strategy, input.targetAmount, dates.size, step, seed))
        }
        return SavingsPlanPreview(dates, step, SavingsPlanGenerator.maxLadderStep(input.targetAmount, dates.size), seed, plans)
    }

    @Transactional
    fun create(
        userId: UUID,
        name: String,
        accountId: UUID,
        strategy: SavingsStrategy,
        input: SavingsPlanInput,
        today: LocalDate = today(),
    ): SavingsGoalView {
        val account = requireSavingsAccount(userId, accountId)
        validateFrequency(input.frequency, input.dayOfMonth)
        val dates = SavingsPlanGenerator.periodDates(input.frequency, input.dayOfMonth, input.startDate, input.endDate)
        val step = if (strategy.usesLadder) {
            input.ladderStep ?: SavingsPlanGenerator.suggestedLadderStep(input.targetAmount, dates.size)
        } else {
            null
        }
        val seed = if (strategy == SavingsStrategy.LADDER_SHUFFLED) input.seed ?: Random.nextInt() else null
        val amounts = SavingsPlanGenerator.amounts(strategy, input.targetAmount, dates.size, step ?: BigDecimal.ZERO, seed ?: 0)

        val goal = goalRepository.save(
            SavingsGoal(
                userId = userId,
                accountId = accountId,
                name = requireName(name),
                targetAmount = input.targetAmount,
                frequency = input.frequency,
                dayOfMonth = input.dayOfMonth,
                startDate = input.startDate,
                endDate = input.endDate,
                strategy = strategy,
                ladderStep = step,
                seed = seed,
            ),
        )
        val goalId = requireNotNull(goal.id)
        val periods = periodRepository.saveAll(
            dates.mapIndexed { i, date -> SavingsGoalPeriod(goalId = goalId, number = i + 1, dueDate = date) },
        )
        val cells = cellRepository.saveAll(
            amounts.mapIndexed { i, amount -> SavingsGoalCell(goalId = goalId, position = i + 1, amount = amount) },
        )
        if (strategy.assignsCellsUpfront) {
            periods.zip(cells).forEach { (period, cell) ->
                period.cellId = cell.id
                cell.periodId = period.id
            }
        }
        auditLogService.record(
            userId, AuditEventType.SAVINGS_GOAL_CREATED, "SavingsGoal", goalId,
            "Meta de ahorro '${goal.name}' de \$${money(goal.targetAmount)} en '${account.name}' ($strategy, ${dates.size} aportaciones).",
        )
        return SavingsGoalView(goal, account, periods, cells, emptyList(), today)
    }

    fun listForUser(userId: UUID, today: LocalDate = today()): List<SavingsGoalView> {
        val goals = goalRepository.findAllByUserId(userId)
        if (goals.isEmpty()) return emptyList()
        val ids = goals.mapNotNull { it.id }
        val periods = periodRepository.findAllByGoalIdInOrderByNumber(ids).groupBy { it.goalId }
        val cells = cellRepository.findAllByGoalIdInOrderByPosition(ids).groupBy { it.goalId }
        val contributions = contributionRepository.findAllByGoalIdIn(ids).groupBy { it.goalId }
        val accounts = goals.map { it.accountId }.distinct().associateWith { accountService.getOwned(userId, it) }
        return goals
            .map { g ->
                SavingsGoalView(
                    g, accounts.getValue(g.accountId), periods[g.id].orEmpty(), cells[g.id].orEmpty(),
                    contributions[g.id].orEmpty(), today,
                )
            }
            .sortedWith(compareBy({ it.goal.status.ordinal }, { it.goal.endDate }, { it.goal.name }))
    }

    fun getOwned(userId: UUID, id: UUID, today: LocalDate = today()): SavingsGoalView =
        view(requireOwned(userId, goalRepository.findById(id).orElse(null)), today)

    /** Cambia nombre y/o meta. La diferencia de monto se reparte entre las casillas pendientes (regla 8). */
    @Transactional
    fun update(userId: UUID, id: UUID, name: String, targetAmount: BigDecimal, today: LocalDate = today()): SavingsGoalView {
        val goal = lockOwned(userId, id)
        if (goal.status == SavingsGoalStatus.CANCELLED) throw BusinessRuleException("Una meta cancelada ya no se puede editar.")
        goal.name = requireName(name)
        val delta = targetAmount - goal.targetAmount
        if (delta.signum() != 0) {
            if (targetAmount.stripTrailingZeros().scale() > 0) throw BusinessRuleException("La meta debe ser en pesos enteros.")
            val contributed = contributedAmount(id)
            if (targetAmount <= contributed) {
                throw BusinessRuleException("Ya aportaste \$${money(contributed)}: la nueva meta tiene que ser mayor.")
            }
            val pending = cellRepository.findAllByGoalIdOrderByPosition(id).filter { it.status == SavingsSlotStatus.PENDING }
            if (pending.isEmpty()) throw BusinessRuleException("La meta ya no tiene aportaciones pendientes donde repartir el cambio.")
            redistribute(pending, delta)
            goal.targetAmount = targetAmount
            reconcile(goal, today)
        }
        auditLogService.record(
            userId, AuditEventType.SAVINGS_GOAL_UPDATED, "SavingsGoal", id,
            "Meta de ahorro '${goal.name}' editada: meta actual \$${money(goal.targetAmount)}.",
        )
        return view(goal, today)
    }

    /** Baja lógica: las transferencias ya hechas se quedan como están. */
    @Transactional
    fun cancel(userId: UUID, id: UUID) {
        val goal = lockOwned(userId, id)
        if (goal.status == SavingsGoalStatus.CANCELLED) return
        goal.status = SavingsGoalStatus.CANCELLED
        auditLogService.record(userId, AuditEventType.SAVINGS_GOAL_CANCELLED, "SavingsGoal", id, "Meta de ahorro '${goal.name}' cancelada.")
    }

    /** Ruleta: sortea una casilla pendiente para el periodo. Una vez sorteada no se vuelve a girar. */
    @Transactional
    fun spin(userId: UUID, goalId: UUID, periodId: UUID, today: LocalDate = today()): SavingsGoalView {
        val goal = lockOwned(userId, goalId)
        requireActive(goal)
        if (goal.strategy != SavingsStrategy.ROULETTE) throw BusinessRuleException("Solo las metas de ruleta se giran.")
        val period = requirePeriod(goal, periodId)
        if (period.status != SavingsSlotStatus.PENDING) throw BusinessRuleException("Ese periodo ya no está pendiente.")
        if (period.cellId != null) throw BusinessRuleException("La ruleta de este periodo ya se giró.")
        val available = cellRepository.findAllByGoalIdOrderByPosition(goalId)
            .filter { it.status == SavingsSlotStatus.PENDING && it.periodId == null }
        if (available.isEmpty()) throw BusinessRuleException("Ya no quedan montos por sortear.")
        val cell = available.random()
        cell.periodId = period.id
        period.cellId = cell.id
        return view(goal, today)
    }

    /**
     * Registra una aportación: transferencia de [ContributionInput.fromAccountId] a la cuenta de la
     * meta. Lo que falte respecto a lo que toca se reparte en lo pendiente; lo que se aporte de más
     * es ahorro extra y no cambia las demás casillas (regla 5).
     */
    @Transactional
    fun contribute(userId: UUID, goalId: UUID, input: ContributionInput, today: LocalDate = today()): SavingsGoalView {
        val goal = lockOwned(userId, goalId)
        requireActive(goal)
        val period = requirePeriod(goal, input.periodId)
        if (period.status != SavingsSlotStatus.PENDING) throw BusinessRuleException("Ese periodo ya está pagado.")
        val cells = cellRepository.findAllByGoalIdOrderByPosition(goalId)
        val cell = resolveCell(goal, period, cells, input.cellId)

        val amount = input.amount ?: cell.amount
        if (amount <= BigDecimal.ZERO) throw BusinessRuleException("El monto debe ser mayor a cero.")
        if (amount.stripTrailingZeros().scale() > 2) throw BusinessRuleException("El monto admite máximo dos decimales.")
        val destination = accountService.getOwned(userId, goal.accountId)
        requireSourceAccount(userId, input.fromAccountId, destination)

        val others = cells.filter { it.status == SavingsSlotStatus.PENDING && it.id != cell.id }
        val shortfall = (cell.amount - amount).max(BigDecimal.ZERO)
        // Pagó de menos la última casilla: no hay dónde repartir, así que lo que falte para la meta
        // se queda en ella (nada, si un excedente anterior ya lo cubre).
        val leftover = if (others.isEmpty()) {
            val missing = goal.targetAmount - contributedAmount(goalId) - amount
            shortfall.min(missing.max(BigDecimal.ZERO))
        } else {
            BigDecimal.ZERO
        }
        val plannedAmount = if (others.isEmpty()) cell.amount - leftover else cell.amount - shortfall

        val date = input.date ?: today
        val transfer = transactionService.recordTransfer(
            userId = userId,
            fromAccountId = input.fromAccountId,
            toAccountId = goal.accountId,
            amount = amount,
            date = date,
            description = "Aportación a meta: ${goal.name}",
            reference = null,
            savingsGoalId = goalId,
        )
        contributionRepository.save(
            SavingsContribution(
                goalId = goalId,
                periodId = requireNotNull(period.id),
                cellId = requireNotNull(cell.id),
                fromAccountId = input.fromAccountId,
                amount = amount,
                plannedAmount = plannedAmount,
                date = date,
                transferGroupId = requireNotNull(transfer.outgoing.transferGroupId),
            ),
        )

        if (leftover > BigDecimal.ZERO) {
            cell.amount = leftover
        } else {
            cell.amount = amount
            cell.status = SavingsSlotStatus.PAID
            cell.periodId = period.id
            period.cellId = cell.id
            period.status = SavingsSlotStatus.PAID
            redistribute(others, shortfall)
        }
        reconcile(goal, today)
        return view(goal, today)
    }

    /**
     * Borra una aportación y su transferencia. El periodo vuelve a quedar pendiente y la casilla
     * recupera la parte del plan que cubría, sin el excedente (regla 6).
     */
    @Transactional
    fun deleteContribution(userId: UUID, goalId: UUID, contributionId: UUID, today: LocalDate = today()): SavingsGoalView {
        val goal = lockOwned(userId, goalId)
        if (goal.status == SavingsGoalStatus.CANCELLED) throw BusinessRuleException("La meta está cancelada.")
        val contribution = contributionRepository.findById(contributionId).orElse(null)
            ?.takeIf { it.goalId == goalId } ?: throw NotFoundException("Aportación no encontrada.")
        transactionService.deleteSavingsGoalTransfer(userId, contribution.transferGroupId)
        contributionRepository.delete(contribution)

        val cell = cellRepository.findById(contribution.cellId).orElseThrow()
        val period = periodRepository.findById(contribution.periodId).orElseThrow()
        val restored = if (cell.status == SavingsSlotStatus.PENDING) cell.amount + contribution.plannedAmount else contribution.plannedAmount
        // Si el excedente borrado cubría un faltante de otra casilla, ese faltante vuelve a esta.
        val otherPending = cellRepository.findAllByGoalIdOrderByPosition(goalId)
            .filter { it.status == SavingsSlotStatus.PENDING && it.id != cell.id }
            .fold(BigDecimal.ZERO) { acc, c -> acc + c.amount }
        cell.amount = restored.max(goal.targetAmount - contributedAmount(goalId) - otherPending)
        cell.status = SavingsSlotStatus.PENDING
        period.status = SavingsSlotStatus.PENDING
        if (goal.strategy == SavingsStrategy.BOARD) {
            // En el tablero la casilla se elige al pagar: se libera para poder elegir otra.
            cell.periodId = null
            period.cellId = null
        }
        if (goal.status == SavingsGoalStatus.COMPLETED) goal.status = SavingsGoalStatus.ACTIVE
        reconcile(goal, today)
        return view(goal, today)
    }

    /** Periodos pendientes de metas activas del usuario que vencen entre [from] y [to] (para recordatorios). */
    fun pendingPeriodsDueBetween(userId: UUID, from: LocalDate, to: LocalDate): List<Pair<SavingsGoal, SavingsGoalPeriod>> {
        val goals = goalRepository.findAllByUserIdAndStatus(userId, SavingsGoalStatus.ACTIVE).associateBy { requireNotNull(it.id) }
        if (goals.isEmpty()) return emptyList()
        return periodRepository.findAllByGoalIdInAndStatusAndDueDateBetween(goals.keys, SavingsSlotStatus.PENDING, from, to)
            .map { goals.getValue(it.goalId) to it }
    }

    /** Monto que toca en el periodo, si ya se conoce (null en tablero sin elegir o ruleta sin girar). */
    fun plannedAmount(period: SavingsGoalPeriod): BigDecimal? =
        period.cellId?.let { cellRepository.findById(it).orElse(null)?.amount }

    /**
     * Deja la meta consistente tras un cambio de montos: marca COVERED los periodos cuya casilla
     * llegó a cero (o, en tablero/ruleta, los que sobran porque ya no quedan casillas), y completa
     * la meta si no queda nada pendiente.
     */
    private fun reconcile(goal: SavingsGoal, today: LocalDate) {
        val goalId = requireNotNull(goal.id)
        val periods = periodRepository.findAllByGoalIdOrderByNumber(goalId)
        val cells = cellRepository.findAllByGoalIdOrderByPosition(goalId)
        val cellById = cells.associateBy { it.id }
        periods.filter { it.status == SavingsSlotStatus.PENDING && it.cellId != null }
            .filter { cellById[it.cellId]?.status == SavingsSlotStatus.COVERED }
            .forEach { it.status = SavingsSlotStatus.COVERED }
        // Un periodo COVERED cuya casilla volvió a quedar pendiente (borraron una aportación) se reabre.
        periods.filter { it.status == SavingsSlotStatus.COVERED && it.cellId != null }
            .filter { cellById[it.cellId]?.status == SavingsSlotStatus.PENDING }
            .forEach { it.status = SavingsSlotStatus.PENDING }

        if (!goal.strategy.assignsCellsUpfront) {
            val unassignedCells = cells.count { it.status == SavingsSlotStatus.PENDING && it.periodId == null }
            val open = periods.filter { it.status == SavingsSlotStatus.PENDING && it.cellId == null }
            // Sobran periodos sin casilla: se cubren los últimos. Si faltan (se reabrió una casilla), se reabren.
            open.drop(unassignedCells).forEach { it.status = SavingsSlotStatus.COVERED }
            val missing = unassignedCells - open.size
            if (missing > 0) {
                periods.filter { it.status == SavingsSlotStatus.COVERED && it.cellId == null }
                    .take(missing)
                    .forEach { it.status = SavingsSlotStatus.PENDING }
            }
        }

        val anyPending = cells.any { it.status == SavingsSlotStatus.PENDING }
        if (!anyPending && goal.status == SavingsGoalStatus.ACTIVE) {
            goal.status = SavingsGoalStatus.COMPLETED
            periods.filter { it.status == SavingsSlotStatus.PENDING }.forEach { it.status = SavingsSlotStatus.COVERED }
            notifyCompleted(goal, today)
        }
    }

    private fun contributedAmount(goalId: UUID): BigDecimal =
        contributionRepository.findAllByGoalId(goalId).fold(BigDecimal.ZERO) { acc, c -> acc + c.amount }

    private fun notifyCompleted(goal: SavingsGoal, today: LocalDate) {
        val goalId = requireNotNull(goal.id)
        if (notificationRepository.existsByUserIdAndTypeAndRelatedEntityIdAndForDate(
                goal.userId, NotificationType.SAVINGS_GOAL_COMPLETED, goalId, today,
            )
        ) {
            return
        }
        notificationRepository.save(
            Notification(
                userId = goal.userId,
                type = NotificationType.SAVINGS_GOAL_COMPLETED,
                title = "¡Meta cumplida!",
                message = "Completaste tu meta «${goal.name}» de \$${money(goal.targetAmount)}.",
                relatedEntityId = goalId,
                forDate = today,
            ),
        )
    }

    private fun resolveCell(goal: SavingsGoal, period: SavingsGoalPeriod, cells: List<SavingsGoalCell>, cellId: UUID?): SavingsGoalCell {
        val cellById = cells.associateBy { it.id }
        return when (goal.strategy) {
            SavingsStrategy.BOARD -> {
                val id = period.cellId ?: cellId ?: throw BusinessRuleException("Elige la casilla del tablero que vas a tachar.")
                val cell = cellById[id] ?: throw NotFoundException("Casilla no encontrada.")
                if (cell.status != SavingsSlotStatus.PENDING) throw BusinessRuleException("Esa casilla ya está tachada.")
                if (cell.periodId != null && cell.periodId != period.id) throw BusinessRuleException("Esa casilla ya está tachada.")
                cell
            }

            SavingsStrategy.ROULETTE -> {
                val id = period.cellId ?: throw BusinessRuleException("Gira la ruleta para saber cuánto te toca.")
                cellById.getValue(id)
            }

            else -> cellById.getValue(requireNotNull(period.cellId))
        }
    }

    private fun view(goal: SavingsGoal, today: LocalDate): SavingsGoalView {
        val id = requireNotNull(goal.id)
        return SavingsGoalView(
            goal,
            accountService.getOwned(goal.userId, goal.accountId),
            periodRepository.findAllByGoalIdOrderByNumber(id),
            cellRepository.findAllByGoalIdOrderByPosition(id),
            contributionRepository.findAllByGoalId(id),
            today,
        )
    }

    private fun lockOwned(userId: UUID, id: UUID): SavingsGoal = requireOwned(userId, goalRepository.findByIdForUpdate(id))

    private fun requireOwned(userId: UUID, goal: SavingsGoal?): SavingsGoal =
        goal?.takeIf { it.userId == userId } ?: throw NotFoundException("Meta de ahorro no encontrada.")

    private fun requireActive(goal: SavingsGoal) {
        when (goal.status) {
            SavingsGoalStatus.ACTIVE -> Unit
            SavingsGoalStatus.COMPLETED -> throw BusinessRuleException("Esta meta ya está cumplida.")
            SavingsGoalStatus.CANCELLED -> throw BusinessRuleException("La meta está cancelada.")
        }
    }

    private fun requirePeriod(goal: SavingsGoal, periodId: UUID): SavingsGoalPeriod =
        periodRepository.findById(periodId).orElse(null)?.takeIf { it.goalId == goal.id }
            ?: throw NotFoundException("Periodo no encontrado.")

    private fun requireSavingsAccount(userId: UUID, accountId: UUID): Account {
        val account = accountService.getOwned(userId, accountId)
        if (account.type != AccountType.SAVINGS) throw BusinessRuleException("La cuenta destino de una meta debe ser una cuenta de ahorro.")
        if (account.status != AccountStatus.ACTIVE) throw BusinessRuleException("La cuenta '${account.name}' está archivada.")
        return account
    }

    private fun requireSourceAccount(userId: UUID, accountId: UUID, destination: Account) {
        if (accountId == destination.id) throw BusinessRuleException("La cuenta de origen no puede ser la misma cuenta de la meta.")
        val source = accountService.getOwned(userId, accountId)
        if (source.type != AccountType.DEBIT && source.type != AccountType.SAVINGS) {
            throw BusinessRuleException("La aportación debe salir de una cuenta de débito o de ahorro.")
        }
        if (source.status != AccountStatus.ACTIVE) throw BusinessRuleException("La cuenta '${source.name}' está archivada.")
        if (source.currency != destination.currency) {
            throw BusinessRuleException("La cuenta de origen debe estar en ${destination.currency}, igual que la de la meta.")
        }
    }

    private fun validateFrequency(frequency: SavingsFrequency, dayOfMonth: Int?) {
        when (frequency) {
            SavingsFrequency.MONTHLY -> if (dayOfMonth == null || dayOfMonth !in 1..31) {
                throw BusinessRuleException("Para aportaciones mensuales indica el día del mes (1 a 31).")
            }

            SavingsFrequency.SEMIMONTHLY -> if (dayOfMonth != null) {
                throw BusinessRuleException("Las aportaciones quincenales caen el 15 y el último día del mes: no lleva día.")
            }
        }
    }

    private fun requireName(name: String): String =
        name.trim().ifEmpty { throw BusinessRuleException("La meta necesita un nombre.") }

    private fun money(amount: BigDecimal): String = amount.setScale(2, RoundingMode.HALF_UP).toPlainString()

    private fun today(): LocalDate = ScheduledChargeService.today()
}
