package kz.lifeops.phone

import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** An account's balance now: the full node's newest day, or a fresher notification. */
data class BalanceNow(
    val account: Account,
    val minor: Long,
    val date: LocalDate,
    /** False when estimated from operations after the last printed balance. */
    val exact: Boolean,
    /** From a notification newer than what the full node knows. */
    val fromPhone: Boolean,
)

/**
 * Account balances on the phone (stage 5a2). The full node walks the days;
 * the phone adds only a balance a notification printed after the node's
 * newest day, and the figures built on them. Pure, so it is tested without
 * a device.
 */
object Balances {

    /**
     * The account an operation moved, by the same rule as the full node: the
     * one reconciliation set, else the bank's account named by the product
     * word, else the bank's only debit account in that currency.
     */
    fun accountFor(tx: Tx, accounts: List<Account>): Account? {
        tx.accountId?.let { id -> accounts.firstOrNull { it.id == id }?.let { return it } }
        val bank = StatementLines.bankOf(tx.packageName) ?: return null
        val same = accounts.filter { it.isOwn && it.bank == bank && it.tracked != "false" && it.balanceCurrency == tx.currency }
        val hint = tx.accountHint
        val pick = if (hint != null) same.filter { it.product.contains(hint, ignoreCase = true) } else same.filter { it.kind == "debit" }
        return pick.singleOrNull()
    }

    fun now(accounts: List<Account>, txs: List<Tx>, zone: ZoneId): List<BalanceNow> {
        val printed = txs.asSequence()
            .filter { it.balanceAfterMinor != null && it.state != TxState.DELETED }
            .mapNotNull { tx -> accountFor(tx, accounts)?.let { it.id to tx } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, list) -> list.maxBy { it.occurredAtMillis } }
        return accounts.filter { it.isOwn }.mapNotNull { account ->
            val nodeDate = account.balanceDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            val phone = printed[account.id]
            val phoneDate = phone?.day(zone)
            when {
                phone != null && phoneDate != null && (nodeDate == null || phoneDate.isAfter(nodeDate)) ->
                    BalanceNow(account, phone.balanceAfterMinor!!, phoneDate, exact = true, fromPhone = true)
                account.balanceMinor != null && nodeDate != null ->
                    BalanceNow(account, account.balanceMinor, nodeDate, account.balanceExact, fromPhone = false)
                else -> null
            }
        }
    }

    /** What counts as own money: tracked debit accounts in tenge. A credit card's «Доступно» is the bank's. */
    fun isOwnMoney(account: Account): Boolean =
        !account.isCredit && account.balanceCurrency == Report.BASE_CURRENCY && account.tracked != "false"

    fun ownTotal(now: List<BalanceNow>): Long = now.filter { isOwnMoney(it.account) }.sumOf { it.minor }

    /** Average daily spending over the last [days] days, today included. */
    fun averageDailySpend(txs: List<Tx>, today: LocalDate, zone: ZoneId, days: Int = 30): Long {
        val from = today.minusDays(days.toLong())
        val spent = txs.filter {
            it.state != TxState.DELETED && it.currency == Report.BASE_CURRENCY && Report.isSpending(it) &&
                it.day(zone).isAfter(from) && !it.day(zone).isAfter(today)
        }.sumOf { it.amountMinor }
        return spent / days
    }

    /** How many days [own] money lasts at [daily] spending; null when nothing is spent. */
    fun runwayDays(own: Long, daily: Long): Int? = if (daily <= 0 || own <= 0) null else (own / daily).toInt()

    /**
     * The next income from the rhythm of past ones: the same date next month
     * for monthly pay, else the last income plus the median gap between
     * incomes. Null with fewer than two incomes, or when
     * they come too often to have a rhythm (a gap under a week).
     */
    fun nextIncome(txs: List<Tx>, zone: ZoneId): LocalDate? {
        val days = txs.filter { it.state != TxState.DELETED && it.direction == Direction.INFLOW && it.category == Categories.INCOME }
            .map { it.day(zone) }.distinct().sorted()
        if (days.size < 2) return null
        val gaps = days.zipWithNext { a, b -> ChronoUnit.DAYS.between(a, b) }.sorted()
        // Monthly pay comes on a date, not every N days.
        if (gaps.all { it in 27..32 }) return days.last().plusMonths(1)
        val median = gaps[gaps.size / 2]
        if (median < 7) return null
        return days.last().plusDays(median)
    }

    /**
     * One line for the morning report and the app: own money, how long it
     * lasts, when the next income is due. Null when no own balance is known.
     * Never sent to the AI model (spec D4): the report text stays on the phone
     * and in Telegram.
     */
    fun summary(now: List<BalanceNow>, txs: List<Tx>, today: LocalDate, zone: ZoneId): String? {
        val own = now.filter { isOwnMoney(it.account) }
        if (own.isEmpty()) return null
        val total = own.sumOf { it.minor }
        val approx = if (own.any { !it.exact || it.date.isBefore(today.minusDays(1)) }) "≈ " else ""
        val parts = mutableListOf("На счетах $approx${Report.money(total)}")
        runwayDays(total, averageDailySpend(txs, today, zone))?.let { parts += "хватит примерно на $it дн." }
        nextIncome(txs, zone)?.takeIf { !it.isBefore(today) }?.let { next ->
            val days = ChronoUnit.DAYS.between(today, next)
            parts += if (days == 0L) "зарплата ожидается сегодня" else "зарплата через $days дн."
        }
        return parts.joinToString(" · ")
    }

    /**
     * A closed month checked against the balances: how much own money
     * changed, minus what the operations explain (inflows − spending). What
     * is left went where nothing is tracked. Null when an own account lacks a
     * balance on the day before the month or on its last day.
     */
    fun untracked(accounts: List<Account>, month: YearMonth, receivedMinor: Long, cashbackMinor: Long, spentMinor: Long): Long? {
        val own = accounts.filter { it.isOwn && isOwnMoney(it) && it.balanceDays.isNotEmpty() }
        if (own.isEmpty()) return null
        val before = month.atDay(1).minusDays(1).toString()
        val last = month.atEndOfMonth().toString()
        var delta = 0L
        for (account in own) {
            val start = account.balanceDays.firstOrNull { it.date == before } ?: return null
            val end = account.balanceDays.firstOrNull { it.date == last } ?: return null
            delta += end.minor - start.minor
        }
        return delta - (receivedMinor + cashbackMinor - spentMinor)
    }
}
