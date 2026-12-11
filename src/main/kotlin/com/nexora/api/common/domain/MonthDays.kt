package com.nexora.api.common.domain

import java.time.LocalDate
import java.time.YearMonth

/**
 * El día [dayOfMonth] de [yearMonth], o el último día del mes si no lo tiene
 * (31 en abril, 29-31 en febrero). Compartido por los cargos programados (B14)
 * y las metas de ahorro (B16).
 */
fun clampedDayOfMonth(yearMonth: YearMonth, dayOfMonth: Int): LocalDate =
    yearMonth.atDay(minOf(dayOfMonth, yearMonth.lengthOfMonth()))
