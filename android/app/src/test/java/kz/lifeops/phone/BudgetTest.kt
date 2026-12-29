package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset

class BudgetTest {
    private val zone: ZoneId = ZoneOffset.ofHours(5)
    private val november = YearMonth.of(2026, 11)
    private val from = november.atDay(1)
    private val to = from.plusMonths(1)

    private fun tx(id: String, amount: Long, category: String?, currency: String = "KZT", direction: Direction = Direction.OUTFLOW) = Tx(
        id = id, notificationKey = id, packageName = "kz.kaspi.mobile",
        occurredAtMillis = from.plusDays(3).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        amountMinor = amount, currency = currency, direction = direction, kind = Kind.PURCHASE,
        merchant = "CAFE", category = category, note = "", state = TxState.ANSWERED, updatedAtMillis = 0,
    )

    private fun report(vararg items: Tx) = Report.build(items.toList(), emptyList(), from, to, zone)

    @Test
    fun monthLimitOverridesEveryMonthDefault() {
        val budgets = listOf(
            Budget("food", Budgets.EVERY_MONTH, 10_000_000),
            Budget("food", "2026-11", 15_000_000),
            Budget("food", "2026-10", 1),
            Budget("groceries", Budgets.EVERY_MONTH, 20_000_000),
        )
        assertEquals(mapOf("food" to 15_000_000L, "groceries" to 20_000_000L), Budgets.limitsFor(november, budgets))
        assertEquals(mapOf("food" to 10_000_000L, "groceries" to 20_000_000L), Budgets.limitsFor(YearMonth.of(2026, 12), budgets))
    }

    @Test
    fun zeroLimitRemovesTheBudget() {
        val budgets = listOf(
            Budget("food", Budgets.EVERY_MONTH, 10_000_000),
            Budget("food", "2026-11", 0),
            Budget("transport", Budgets.EVERY_MONTH, 0),
        )
        assertTrue(Budgets.limitsFor(november, budgets).isEmpty())
        assertEquals(mapOf("food" to 10_000_000L), Budgets.limitsFor(YearMonth.of(2026, 12), budgets))
    }

    @Test
    fun progressShowsSpentShareAndDaysLeft() {
        val progress = Report.budgetProgress(
            report(tx("a", 4_000_000, "food"), tx("b", 2_000_000, "food"), tx("c", 9_900_000, "groceries")),
            listOf(Budget("food", Budgets.EVERY_MONTH, 10_000_000)),
            today = LocalDate.of(2026, 11, 25),
        )
        assertEquals(1, progress.size)
        val food = progress.single()
        assertEquals("food", food.categoryId)
        assertEquals(6_000_000L, food.spentMinor)
        assertEquals(10_000_000L, food.limitMinor)
        assertEquals(60, food.percent)
        assertEquals(4_000_000L, food.leftMinor)
        // 25th to 30th November, today included.
        assertEquals(6, food.daysLeft)
    }

    @Test
    fun budgetWithNothingSpentIsStillShownAndOverspendGoesPastHundred() {
        val progress = Report.budgetProgress(
            report(tx("a", 12_500_000, "food")),
            listOf(Budget("transport", Budgets.EVERY_MONTH, 5_000_000), Budget("food", Budgets.EVERY_MONTH, 10_000_000)),
            today = LocalDate.of(2026, 11, 1),
        )
        assertEquals(listOf("food", "transport"), progress.map { it.categoryId })
        assertEquals(125, progress[0].percent)
        assertEquals(-2_500_000L, progress[0].leftMinor)
        assertEquals(0L, progress[1].spentMinor)
        assertEquals(30, progress[1].daysLeft)
    }

    @Test
    fun pastMonthHasNoDaysLeft() {
        val progress = Report.budgetProgress(report(), listOf(Budget("food", Budgets.EVERY_MONTH, 100)), today = LocalDate.of(2026, 12, 3))
        assertEquals(0, progress.single().daysLeft)
    }

    @Test
    fun onlyKztSpendingCounts() {
        val progress = Report.budgetProgress(
            report(
                tx("a", 1_000_000, "food"),
                tx("b", 5_000, "food", currency = "USD"),
                tx("c", 300_000, Categories.REFUND, direction = Direction.INFLOW),
            ),
            listOf(Budget("food", Budgets.EVERY_MONTH, 10_000_000)),
            today = LocalDate.of(2026, 11, 25),
        )
        assertEquals(1_000_000L, progress.single().spentMinor)
    }

    @Test
    fun weekReportHasNoBudgetProgress() {
        val week = Report.build(emptyList(), emptyList(), LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 30), zone)
        assertTrue(Report.budgetProgress(week, listOf(Budget("food", Budgets.EVERY_MONTH, 100)), LocalDate.of(2026, 11, 25)).isEmpty())
    }
}
