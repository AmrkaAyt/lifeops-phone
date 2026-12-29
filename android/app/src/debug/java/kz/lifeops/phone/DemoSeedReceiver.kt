package kz.lifeops.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.random.Random

/**
 * Debug builds only. Fills an empty install with made-up operations, limits
 * and a few uncategorised ones, so the screens can be designed with data.
 * Merchants and amounts are invented; nothing comes from a real statement.
 * Ids start with "demo-", so a second run adds nothing.
 */
class DemoSeedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Thread {
            try {
                val added = seed(context)
                pending.resultCode = -1
                pending.resultData = "demo: $added operations"
            } finally {
                pending.finish()
            }
        }.start()
    }

    private data class Spend(val merchant: String, val category: String, val from: Long, val to: Long, val perWeek: Double)

    private fun seed(context: Context): Int {
        val store = Store.get(context)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val random = Random(42)
        val now = System.currentTimeMillis()
        val spends = listOf(
            Spend("Зелёный рынок", "groceries", 2_500, 18_000, 3.0),
            Spend("Супермаркет «Утро»", "groceries", 4_000, 25_000, 1.5),
            Spend("Кофейня «Зерно»", "food", 1_200, 3_200, 4.0),
            Spend("Доставка «Вок»", "food", 4_500, 9_000, 1.0),
            Spend("Такси Город", "transport", 900, 3_500, 3.0),
            Spend("АЗС Север", "transport", 8_000, 16_000, 0.5),
            Spend("Маркетплейс", "shopping", 3_000, 40_000, 0.7),
            Spend("Музыка Плюс", "subscriptions", 1_990, 1_990, 0.25),
            Spend("Аптека 24", "healthcare", 1_500, 9_000, 0.5),
            Spend("Кинотеатр «Луч»", "entertainment", 3_000, 7_000, 0.3),
            Spend("Мобильная связь", "utilities", 4_990, 4_990, 0.25),
        )
        val items = mutableListOf<Tx>()
        fun add(day: LocalDate, minute: Int, merchant: String, category: String?, minor: Long, direction: Direction = Direction.OUTFLOW, kind: Kind = Kind.PURCHASE, state: String = TxState.AUTO) {
            val at = day.atStartOfDay(zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli()
            if (at > now) return
            items += Tx(
                id = "demo-${items.size}-$day", notificationKey = null, packageName = "demo.bank",
                occurredAtMillis = at, amountMinor = minor, currency = "KZT", direction = direction, kind = kind,
                merchant = merchant, category = category, note = "", state = state, updatedAtMillis = now,
            )
        }
        for (back in 0L..45L) {
            val day = today.minusDays(back)
            spends.forEach { spend ->
                if (random.nextDouble() < spend.perWeek / 7) {
                    val tenge = if (spend.from == spend.to) spend.from else random.nextLong(spend.from, spend.to)
                    add(day, random.nextInt(8 * 60, 22 * 60), spend.merchant, spend.category, tenge / 10 * 1000)
                }
            }
        }
        // Income, cashback, an own transfer, and three waiting for a category.
        add(YearMonth.from(today).atDay(1).coerceAtMost(today), 10 * 60, "Зарплата", "income", 650_000_00, Direction.INFLOW, Kind.INCOME)
        add(today.minusDays(3), 11 * 60, "Кешбэк за месяц", "cashback", 4_820_00, Direction.INFLOW, Kind.CASHBACK)
        add(today.minusDays(2), 9 * 60, "На депозит", Categories.OWN_TRANSFER, 100_000_00, kind = Kind.TRANSFER)
        add(today, 13 * 60 + 5, "ИП Садыков", null, 7_500_00, state = TxState.PENDING)
        add(today.minusDays(1), 19 * 60 + 40, "Перевод Айгерим", null, 15_000_00, kind = Kind.TRANSFER, state = TxState.PENDING)
        add(today.minusDays(1), 12 * 60 + 15, "SHOP 4421", null, 3_250_00, state = TxState.PENDING)

        // Fresh uncategorised ones on every run, so Уточнить always has something to show.
        val run = now / 1000
        listOf("ИП Садыков" to 7_500_00L, "SHOP 4421" to 3_250_00L, "Перевод Айгерим" to 15_000_00L).forEachIndexed { index, (merchant, minor) ->
            items += Tx(
                id = "demo-pending-$run-$index", notificationKey = null, packageName = "demo.bank",
                occurredAtMillis = now - (index + 1) * 3_600_000L, amountMinor = minor, currency = "KZT",
                direction = Direction.OUTFLOW, kind = if (merchant.startsWith("Перевод")) Kind.TRANSFER else Kind.PURCHASE,
                merchant = merchant, category = null, note = "", state = TxState.PENDING, updatedAtMillis = now,
            )
        }

        // Made-up accounts with 90 days of balance, as the full node would send them.
        fun account(id: String, bank: String, product: String, kind: String, meaning: String, end: Long, swing: Long): String {
            val days = org.json.JSONArray()
            var value = end
            val list = mutableListOf<Pair<String, Long>>()
            for (back in 0L until 90L) {
                list += today.minusDays(back).toString() to value
                value += random.nextLong(-swing, swing)
                if (back % 30 == 29L) value -= 300_000_00 // the salary, seen backwards
                if (value < 0) value = random.nextLong(swing, swing * 4)
            }
            list.reversed().forEachIndexed { i, (date, minor) ->
                days.put(org.json.JSONObject().put("d", date).put("m", minor).put("e", i < 85))
            }
            val json = org.json.JSONObject()
                .put("id", id).put("label", "$product *0000").put("bank", bank).put("product", product).put("kind", kind)
                .put("is_own", true).put("tracked", "true").put("covered_through", today.minusDays(6).toString())
                .put("statement_count", 1).put("updated_at", java.time.Instant.ofEpochMilli(now).toString())
                .put("balance_minor", end).put("balance_date", today.toString()).put("balance_exact", false)
                .put("balance_meaning", meaning).put("balance_currency", "KZT").put("balance_days", days)
            store.putPulled(Account.fromJson(json, now), json.toString())
            return id
        }
        if (store.accounts().none { it.id.startsWith("demo-") }) {
            account("demo-gold", "kaspi", "Kaspi Gold", "debit", "own", 184_350_00, 25_000_00)
            account("demo-freedom", "freedom", "Super Card", "debit", "own", 62_120_00, 12_000_00)
            account("demo-red", "kaspi", "Kaspi Red", "credit", "available_limit", 420_000_00, 15_000_00)
        }
        // Half the operations belong to Kaspi Gold.
        for (i in items.indices) {
            if (i % 2 == 0) items[i] = items[i].copy(accountId = "demo-gold")
        }

        val added = items.count { store.insertTransaction(it) }
        if (store.budgets().none { it.limitMinor > 0 }) {
            store.saveBudget(Budget("food", Budgets.EVERY_MONTH, 60_000_00, now))
            store.saveBudget(Budget("groceries", Budgets.EVERY_MONTH, 120_000_00, now))
            store.saveBudget(Budget("transport", Budgets.EVERY_MONTH, 25_000_00, now))
        }
        return added
    }
}
