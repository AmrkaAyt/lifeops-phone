package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Stage 5a2 on the phone: balances. Synthetic data only. */
class BalancesTest {
    private val zone: ZoneId = ZoneId.of("Asia/Almaty")

    private fun account(
        id: String, bank: String = "kaspi", product: String = "Kaspi Gold", kind: String = "debit",
        balance: Long? = null, date: String? = null, exact: Boolean = true, meaning: String = "own",
        days: List<BalanceDay> = emptyList(),
    ) = Account(id, "$product *1111", bank, product, kind, true, "true", null, null, null, null, 0, 0, emptyList(), false, 0, 1, 0,
        balanceMinor = balance, balanceDate = date, balanceExact = exact, balanceMeaning = meaning, balanceDays = days)

    private fun tx(
        id: String, day: Int, amount: Long = 100_00, pkg: String = "kz.kaspi.mobile", balance: Long? = null,
        hint: String? = null, direction: Direction = Direction.OUTFLOW, category: String? = "groceries", month: Int = 11,
    ) = Tx(
        id = id, notificationKey = id, packageName = pkg,
        occurredAtMillis = LocalDate.of(2026, month, day).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        amountMinor = amount, currency = "KZT", direction = direction, kind = Kind.PURCHASE, merchant = "SHOP",
        category = category, note = "", state = TxState.AUTO, updatedAtMillis = 1, accountHint = hint, balanceAfterMinor = balance,
    )

    // --- parser -----------------------------------------------------------------

    @Test fun parserKeepsTheBalanceItSkips() {
        val kaspi = Parser.parse("Kaspi Gold", "Покупка: 650 ₸\nIP KAMAL\nДоступно: 849,78 ₸")!!
        assertEquals(650_00L, kaspi.amountMinor)
        assertEquals(849_78L, kaspi.balanceMinor)
        assertEquals(11_587_45L, Parser.parse("Покупка Ip\"saliev r.a.\"", "-5 000 ₸\nДоступно 11 587,45 ₸")!!.balanceMinor)
        assertEquals(50_000_00L, Parser.parse("Halyk", "Остаток 50 000 KZT. Оплата 1 200 KZT Yandex.Go")!!.balanceMinor)
        assertNull(Parser.parse("Покупка", "1 500 ₸ SHOP")!!.balanceMinor)
        // A limit alone is not what is left.
        assertNull(Parser.parse("Покупка", "1 500 ₸ SHOP. Лимит 100 000 ₸")!!.balanceMinor)
        // A balance in another currency than the operation is not kept.
        assertNull(Parser.parse("Покупка", "10 USD SHOP. Доступно 5 000 ₸")!!.balanceMinor)
    }

    @Test fun balanceTravelsInTheWireFormat() {
        val sent = ServerClient.txJson(tx("t1", 20, balance = 849_78), { java.time.Instant.ofEpochMilli(it).toString() })
        assertEquals(849_78L, sent.getLong("balance_after_minor"))
        assertTrue(ServerClient.txJson(tx("t2", 20), { "x" }).isNull("balance_after_minor"))
        val account = Account.fromJson(JSONObject("""{"id":"a","balance_minor":500,"balance_date":"2026-11-25","balance_exact":true,
            "balance_meaning":"own","balance_currency":"KZT","balance_days":[{"d":"2026-11-24","m":400,"e":true},{"d":"2026-11-25","m":500,"e":false}]}"""), 0)
        assertEquals(500L, account.balanceMinor)
        assertEquals(listOf(BalanceDay("2026-11-24", 400, true), BalanceDay("2026-11-25", 500, false)), account.balanceDays)
    }

    // --- accounts ---------------------------------------------------------------

    @Test fun operationFindsItsAccount() {
        val gold = account("gold")
        val red = account("red", product = "Kaspi Red", kind = "credit", meaning = "available_limit")
        val freedom = account("fr", bank = "freedom", product = "Super Card")
        val accounts = listOf(gold, red, freedom)
        assertEquals(gold, Balances.accountFor(tx("a", 20), accounts)) // the only Kaspi debit
        assertEquals(red, Balances.accountFor(tx("b", 20, hint = "Red"), accounts))
        assertEquals(freedom, Balances.accountFor(tx("c", 20, pkg = "ffinbank.MyFreedom"), accounts))
        assertNull(Balances.accountFor(tx("d", 20, pkg = "kz.forte.bank"), accounts))
        assertEquals(red, Balances.accountFor(tx("e", 20).copy(accountId = "red"), accounts))
    }

    @Test fun aNewerNotificationWinsOverTheFullNode() {
        val gold = account("gold", balance = 1_000_00, date = "2026-11-24")
        val older = tx("a", 23, balance = 900_00)
        val newer = tx("b", 26, balance = 700_00)
        val now = Balances.now(listOf(gold), listOf(older, newer), zone).single()
        assertEquals(700_00L, now.minor)
        assertTrue(now.fromPhone && now.exact)
        val nodeOnly = Balances.now(listOf(gold), listOf(older), zone).single()
        assertEquals(1_000_00L, nodeOnly.minor)
        assertFalse(nodeOnly.fromPhone)
    }

    @Test fun ownMoneyLeavesCreditOut() {
        val gold = account("gold", balance = 1_000_00, date = "2026-11-25")
        val red = account("red", product = "Kaspi Red", kind = "credit", balance = 50_000_00, date = "2026-11-25", meaning = "available_limit")
        assertEquals(1_000_00L, Balances.ownTotal(Balances.now(listOf(gold, red), emptyList(), zone)))
    }

    // --- figures ----------------------------------------------------------------

    @Test fun runwayAndNextIncome() {
        val today = LocalDate.of(2026, 11, 27)
        val spending = (1..30).map { tx("s$it", 27 - (it - 1) % 27, amount = 3_000_00) }
        assertEquals(3_000_00L, Balances.averageDailySpend(spending, today, zone))
        assertEquals(10, Balances.runwayDays(30_000_00, 3_000_00))
        assertNull(Balances.runwayDays(30_000_00, 0))
        val incomes = listOf(
            tx("i1", 5, direction = Direction.INFLOW, category = Categories.INCOME, month = 9),
            tx("i2", 5, direction = Direction.INFLOW, category = Categories.INCOME, month = 10),
            tx("i3", 5, direction = Direction.INFLOW, category = Categories.INCOME, month = 11),
        )
        assertEquals(LocalDate.of(2026, 12, 5), Balances.nextIncome(incomes, zone))
        assertNull(Balances.nextIncome(incomes.take(1), zone))
    }

    @Test fun aMonthAgainstItsBalances() {
        val days = listOf(BalanceDay("2026-09-30", 100_000_00, true), BalanceDay("2026-10-31", 120_000_00, true))
        val gold = account("gold", days = days)
        // Received 300 000, spent 250 000: +50 000 explained, +20 000 seen.
        assertEquals(-30_000_00L, Balances.untracked(listOf(gold), YearMonth.of(2026, 10), 300_000_00, 0, 250_000_00))
        assertNull(Balances.untracked(listOf(gold), YearMonth.of(2026, 11), 0, 0, 0))
    }
}
