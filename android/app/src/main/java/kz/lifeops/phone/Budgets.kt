package kz.lifeops.phone

import java.time.YearMonth

/**
 * A monthly spending limit for one category (ADR-0010). [month] is
 * "YYYY-MM" for one month or [Budgets.EVERY_MONTH] for the default. A limit
 * of 0 means "no budget": rows are never deleted, so removing a budget
 * propagates through sync like any other edit (ADR-0002).
 */
data class Budget(
    val categoryId: String,
    val month: String,
    val limitMinor: Long,
    val updatedAtMillis: Long = 0,
)

/** How one budgeted category stands this month. Shown in the report; no alerts. */
data class BudgetProgress(
    val categoryId: String,
    val limitMinor: Long,
    val spentMinor: Long,
    val daysLeft: Int,
) {
    val percent: Int get() = if (limitMinor > 0) (spentMinor * 100 / limitMinor).toInt() else 0
    val leftMinor: Long get() = limitMinor - spentMinor
}

object Budgets {
    const val EVERY_MONTH = "*"

    fun key(month: YearMonth): String = month.toString()

    /** Limit per category for [month]: a row for that month wins over the every-month default. */
    fun limitsFor(month: YearMonth, budgets: List<Budget>): Map<String, Long> {
        val monthKey = key(month)
        val defaults = budgets.filter { it.month == EVERY_MONTH }.associate { it.categoryId to it.limitMinor }
        val specific = budgets.filter { it.month == monthKey }.associate { it.categoryId to it.limitMinor }
        return (defaults + specific).filterValues { it > 0 }
    }
}
