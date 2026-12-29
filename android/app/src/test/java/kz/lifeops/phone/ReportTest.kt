package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class ReportTest {
    private val zone: ZoneId = ZoneOffset.ofHours(5)
    private val from = LocalDate.of(2026, 11, 23)
    private val to = from.plusDays(7)

    private fun tx(
        id: String,
        amount: Long,
        category: String?,
        direction: Direction = Direction.OUTFLOW,
        kind: Kind = Kind.PURCHASE,
        merchant: String = "MAGNUM",
        currency: String = "KZT",
        state: String = TxState.ANSWERED,
        day: Int = 0,
    ) = Tx(
        id = id, notificationKey = id, packageName = "kz.kaspi.mobile",
        occurredAtMillis = from.plusDays(day.toLong()).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        amountMinor = amount, currency = currency, direction = direction, kind = kind,
        merchant = merchant, category = category, note = "", state = state, updatedAtMillis = 0,
    )

    @Test
    fun aSliceAddsUpToItsLineOfTheReport() {
        val items = listOf(
            tx("a", 250_000, "groceries", merchant = "MAGNUM", day = 0),
            tx("b", 100_000, "groceries", merchant = "Magnum", day = 1),
            tx("c", 70_000, null, merchant = "SHOP", state = TxState.PENDING, day = 1),
            tx("d", 9_000, "groceries", currency = "USD", day = 1),
            tx("e", 40_000, "groceries", state = TxState.DELETED, day = 1),
            tx("f", 5_000_000, Categories.OWN_TRANSFER, kind = Kind.TRANSFER, day = 1),
            tx("g", 30_000, "transfers", kind = Kind.TRANSFER, merchant = "Aigerim", day = 2),
        )
        val report = Report.build(items, emptyList(), from, to, zone)
        report.byCategory.forEach { line ->
            val slice = Report.slice(items, Report.Slice.OfCategory(line.category), zone)
            assertEquals(line.category, line.amountMinor, slice.sumOf { it.amountMinor })
            assertEquals(line.count, slice.size)
        }
        report.topMerchants.forEach { line ->
            assertEquals(line.amountMinor, Report.slice(items, Report.Slice.OfMerchant(line.merchant), zone).sumOf { it.amountMinor })
        }
        report.byDay.forEach { (day, amount) ->
            assertEquals(amount, Report.slice(items, Report.Slice.OfDay(day), zone).sumOf { it.amountMinor })
        }
        // Newest first; "Не уточнено" is the null category.
        assertEquals(listOf("b", "a"), Report.slice(items, Report.Slice.OfCategory("groceries"), zone).map { it.id })
        assertEquals(listOf("c"), Report.slice(items, Report.Slice.OfCategory(null), zone).map { it.id })
    }

    @Test
    fun ownTransfersAndInflowsAreNotSpending() {
        val report = Report.build(
            listOf(
                tx("a", 250_000, "groceries"),
                tx("b", 5_000_000, Categories.OWN_TRANSFER, kind = Kind.TRANSFER),
                tx("c", 1_500_000, Categories.INCOMING, direction = Direction.INFLOW, kind = Kind.TRANSFER),
            ),
            emptyList(), from, to, zone,
        )
        assertEquals(250_000L, report.spentMinor)
        assertEquals(1_500_000L, report.receivedMinor)
    }

    @Test
    fun groupsByCategoryLargestFirst() {
        val report = Report.build(
            listOf(
                tx("a", 100_000, "food"),
                tx("b", 300_000, "groceries"),
                tx("c", 50_000, "food"),
            ),
            emptyList(), from, to, zone,
        )
        assertEquals(listOf("groceries", "food"), report.byCategory.map { it.category })
        assertEquals(150_000L, report.byCategory[1].amountMinor)
    }

    @Test
    fun otherCurrenciesAreCountedNotSummed() {
        val report = Report.build(
            listOf(tx("a", 1_299, "subscriptions", currency = "USD"), tx("b", 100_000, "food")),
            emptyList(), from, to, zone,
        )
        assertEquals(100_000L, report.spentMinor)
        assertEquals(1, report.otherCurrencyCount)
    }

    @Test
    fun deletedAreIgnoredAndPendingCounted() {
        val report = Report.build(
            listOf(tx("a", 100_000, null, state = TxState.PENDING), tx("b", 900_000, "food", state = TxState.DELETED)),
            emptyList(), from, to, zone,
        )
        assertEquals(100_000L, report.spentMinor)
        assertEquals(1, report.pendingCount)
    }

    @Test
    fun dailySeriesCoversEveryDay() {
        val report = Report.build(listOf(tx("a", 100_000, "food", day = 2)), emptyList(), from, to, zone)
        assertEquals(7, report.byDay.size)
        assertEquals(100_000L, report.byDay[2].second)
        assertEquals(0L, report.byDay[0].second)
    }

    @Test
    fun formatsMoney() {
        assertEquals("2 500 ₸", Report.money(250_000))
        assertEquals("1 234,50 ₸", Report.money(123_450))
        assertEquals("12,99 USD", Report.money(1_299, "USD"))
    }

    @Test
    fun cashbackIsReportedSeparately() {
        val report = Report.build(
            listOf(
                tx("a", 500_000, "groceries"),
                tx("b", 30_000, Categories.CASHBACK, direction = Direction.INFLOW, kind = Kind.CASHBACK),
                tx("c", 1_000_000, Categories.INCOMING, direction = Direction.INFLOW, kind = Kind.TRANSFER),
            ),
            emptyList(), from, to, zone,
        )
        assertEquals(500_000L, report.spentMinor)
        assertEquals(30_000L, report.cashbackMinor)
        assertEquals(1_000_000L, report.receivedMinor)
    }

    @Test
    fun pairedOwnTransferChangesNeitherSpendingNorInflows() {
        val purchases = listOf(tx("a", 250_000, "groceries"), tx("i", 1_500_000, Categories.INCOMING, direction = Direction.INFLOW))
        val out = tx("out", 5_000_000, "transfers", kind = Kind.TRANSFER)
        val into = tx("in", 5_000_000, Categories.INCOMING, direction = Direction.INFLOW, kind = Kind.TRANSFER)
        val (pairedOut, pairedIn) = Pairing.link(out, into.copy(packageName = "kz.freedom.bank"), now = 1)
        val without = Report.build(purchases, emptyList(), from, to, zone)
        val with = Report.build(purchases + pairedOut + pairedIn, emptyList(), from, to, zone)
        assertEquals(without.spentMinor, with.spentMinor)
        assertEquals(without.receivedMinor, with.receivedMinor)
        assertEquals(without.byCategory, with.byCategory)
    }
}
