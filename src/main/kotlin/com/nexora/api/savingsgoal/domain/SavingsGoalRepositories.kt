package com.nexora.api.savingsgoal.domain

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import java.time.LocalDate
import java.util.UUID

interface SavingsGoalRepository : JpaRepository<SavingsGoal, UUID> {
    fun findAllByUserId(userId: UUID): List<SavingsGoal>
    fun findAllByUserIdAndStatus(userId: UUID, status: SavingsGoalStatus): List<SavingsGoal>

    /** SELECT ... FOR UPDATE: dos aportaciones (o giros) simultáneos a la misma meta se serializan. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from SavingsGoal g where g.id = :id")
    fun findByIdForUpdate(id: UUID): SavingsGoal?
}

interface SavingsGoalPeriodRepository : JpaRepository<SavingsGoalPeriod, UUID> {
    fun findAllByGoalIdOrderByNumber(goalId: UUID): List<SavingsGoalPeriod>
    fun findAllByGoalIdInOrderByNumber(goalIds: Collection<UUID>): List<SavingsGoalPeriod>

    /** Periodos pendientes de metas activas de [goalIds] que vencen entre [from] y [to] (recordatorios). */
    fun findAllByGoalIdInAndStatusAndDueDateBetween(
        goalIds: Collection<UUID>,
        status: SavingsSlotStatus,
        from: LocalDate,
        to: LocalDate,
    ): List<SavingsGoalPeriod>
}

interface SavingsGoalCellRepository : JpaRepository<SavingsGoalCell, UUID> {
    fun findAllByGoalIdOrderByPosition(goalId: UUID): List<SavingsGoalCell>
    fun findAllByGoalIdInOrderByPosition(goalIds: Collection<UUID>): List<SavingsGoalCell>
}

interface SavingsContributionRepository : JpaRepository<SavingsContribution, UUID> {
    fun findAllByGoalId(goalId: UUID): List<SavingsContribution>
    fun findAllByGoalIdIn(goalIds: Collection<UUID>): List<SavingsContribution>
}
