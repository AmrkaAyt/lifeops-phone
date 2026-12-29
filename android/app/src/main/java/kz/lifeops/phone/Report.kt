package kz.lifeops.phone

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

data class CategoryTotal(val category: String?, val amountMinor: Long, val count: Int)

data class MerchantTotal(val merchant: String, val amountMinor: Long, val count: Int)

data class SpendingReport(
    val from: LocalDate,
    val toExclusive: LocalDate,
    val spentMinor: Long,
    val receivedMinor: Long,
    val cashbackMinor: Long,
    val previousSpentMinor: Long,
    val byCategory: List<CategoryTotal>,
    val topMerchants: List<MerchantTotal>,
    val byDay: List<Pair<LocalDate, Long>>,
    val pendingCount: Int,
    val operationCount: Int,
    val otherCurrencyCount: Int,
) {
    val days: Int get() = (toExclusive.toEpochDay() - from.toEpochDay()).toInt().coerceAtLeast(1)
}

/**
 * Builds spending figures for a period. Spending means outflows the user chose
 * to make: money moved between their own accounts is excluded, so paying off a
 * credit card does not count on top of the purchases it covers. Only KZT is
 * summed; operations in other currencies are counted and reported separately
 * rather than converted at a guessed rate.
 */
object Report {
    const val BASE_CURRENCY = "KZT"

    fun build(
        current: List<Tx>,
        previous: List<Tx>,
        from: LocalDate,
        toExclusive: LocalDate,
        zone: ZoneId,
    ): SpendingReport {
        val live = current.filter { it.state != TxState.DELETED }
        val base = live.filter { it.currency == BASE_CURRENCY }
        val spending = spending(current)
        val inflows = base.filter { it.direction == Direction.INFLOW && !Categories.isExcludedFromSpending(it.category) }
        // Cashback is shown on its own: it is a discount on spending already
        // made, not income, and mixing it into inflows hides how much it is.
        val cashback = inflows.filter { it.kind == Kind.CASHBACK || it.category == Categories.CASHBACK }
        val receiving = inflows - cashback.toSet()

        val byCategory = spending
            .groupBy { it.category }
            .map { (category, items) -> CategoryTotal(category, items.sumOf { it.amountMinor }, items.size) }
            .sortedByDescending { it.amountMinor }

        val topMerchants = spending
            .filter(::isMerchantSpending)
            .groupBy { Parser.merchantKey(it.merchant) }
            .map { (_, items) -> MerchantTotal(items.first().merchant, items.sumOf { it.amountMinor }, items.size) }
            .sortedByDescending { it.amountMinor }
            .take(5)

        val perDay = spending.groupBy { day(it, zone) }.mapValues { (_, items) -> items.sumOf { it.amountMinor } }
        val byDay = generateSequence(from) { it.plusDays(1) }
            .takeWhile { it.isBefore(toExclusive) }
            .map { it to (perDay[it] ?: 0L) }
            .toList()

        return SpendingReport(
            from = from,
            toExclusive = toExclusive,
            spentMinor = spending.sumOf { it.amountMinor },
            receivedMinor = receiving.sumOf { it.amountMinor },
            cashbackMinor = cashback.sumOf { it.amountMinor },
            previousSpentMinor = previous
                .filter { it.state != TxState.DELETED && it.currency == BASE_CURRENCY }
                .filter(::isSpending)
                .sumOf { it.amountMinor },
            byCategory = byCategory,
            topMerchants = topMerchants,
            byDay = byDay,
            pendingCount = live.count { it.state == TxState.PENDING },
            operationCount = live.size,
            otherCurrencyCount = live.count { it.currency != BASE_CURRENCY },
        )
    }

    /** The operations the report sums as spending: live, in KZT, outflows that are not own transfers. */
    fun spending(current: List<Tx>): List<Tx> =
        current.filter { it.state != TxState.DELETED && it.currency == BASE_CURRENCY && isSpending(it) }

    private fun isMerchantSpending(tx: Tx) = tx.merchant.isNotBlank() && tx.kind != Kind.TRANSFER

    /** One line of the report opened up: a category, a merchant or a day. */
    sealed interface Slice {
        /** null is "Не уточнено". */
        data class OfCategory(val id: String?) : Slice
        data class OfMerchant(val merchant: String) : Slice
        data class OfDay(val day: LocalDate) : Slice
    }

    /**
     * The spending behind [slice], newest first. Built from the same
     * selection as [build], so the operations add up to the figure the
     * report shows for that line.
     */
    fun slice(current: List<Tx>, slice: Slice, zone: ZoneId): List<Tx> = spending(current).filter { tx ->
        when (slice) {
            is Slice.OfCategory -> tx.category == slice.id
            is Slice.OfMerchant -> isMerchantSpending(tx) && Parser.merchantKey(tx.merchant) == Parser.merchantKey(slice.merchant)
            is Slice.OfDay -> day(tx, zone) == slice.day
        }
    }.sortedByDescending { it.occurredAtMillis }

    /**
     * Budget progress for a whole-month report: every category with a limit
     * that month, most used share first. Empty for any other period. Exposed
     * here, not only in the UI, so the morning report can show it too.
     */
    fun budgetProgress(report: SpendingReport, budgets: List<Budget>, today: LocalDate): List<BudgetProgress> {
        val month = YearMonth.from(report.from)
        if (report.from != month.atDay(1) || report.toExclusive != month.atDay(1).plusMonths(1)) return emptyList()
        val spent = report.byCategory.associate { it.category to it.amountMinor }
        val daysLeft = when {
            today.isBefore(report.from) -> month.lengthOfMonth()
            !today.isBefore(report.toExclusive) -> 0
            else -> month.lengthOfMonth() - today.dayOfMonth + 1
        }
        return Budgets.limitsFor(month, budgets)
            .map { (category, limit) -> BudgetProgress(category, limit, spent[category] ?: 0L, daysLeft) }
            .sortedWith(compareByDescending<BudgetProgress> { it.percent }.thenBy { it.categoryId })
    }

    fun isSpending(tx: Tx): Boolean =
        tx.direction == Direction.OUTFLOW && !Categories.isExcludedFromSpending(tx.category)

    /** Days are grouped by local date: an operation from a statement has no time (stage 5a). */
    private fun day(tx: Tx, zone: ZoneId): LocalDate = tx.day(zone)

    fun money(minor: Long, currency: String = BASE_CURRENCY): String {
        val whole = minor / 100
        val cents = kotlin.math.abs(minor % 100)
        val grouped = String.format(java.util.Locale.US, "%,d", whole).replace(',', ' ')
        val symbol = if (currency == BASE_CURRENCY) "₸" else currency
        return if (cents == 0L) "$grouped $symbol" else "$grouped,${"%02d".format(cents)} $symbol"
    }
}
