package kz.lifeops.phone

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * A fixed month of data for the bot, the tools and the eval set. "Today" is
 * Wednesday 2026-11-25; the week started Monday the 23rd.
 *
 * Totals the tests rely on (KZT):
 *   today 10 800 · yesterday 7 450 · this week 27 500 · last week 42 590
 *   November 180 780 · October 40 000
 *   food (Кафе и еда) this week 10 200, November 21 400 of a 40 000 budget
 *   groceries November 36 850 of a 30 000 budget · Magnum November 34 750 (6×)
 *   transfers to people November 20 000 · cashback 1 200 · taxi November 3 600
 */
object EvalFixture {
    val zone: ZoneId = ZoneOffset.ofHours(5)
    val today: LocalDate = LocalDate.of(2026, 11, 25)
    val book = CategoryBook(Categories.SEED)

    private var n = 0
    private fun tx(
        date: String, time: String, amount: Long, merchant: String, category: String?,
        kind: Kind = Kind.PURCHASE, direction: Direction = Direction.OUTFLOW, state: String = TxState.ANSWERED,
        currency: String = "KZT", note: String = "",
    ): Tx {
        n++
        val at = LocalDate.parse(date).atTime(java.time.LocalTime.parse(time)).atZone(zone).toInstant().toEpochMilli()
        return Tx(
            id = "notif-fixture-%02d".format(n), notificationKey = "notif-fixture-%02d".format(n),
            packageName = "kz.kaspi.mobile", occurredAtMillis = at, amountMinor = amount * 100, currency = currency,
            direction = direction, kind = kind, merchant = merchant, category = category, note = note,
            state = state, updatedAtMillis = at,
        )
    }

    val transactions: List<Tx> = listOf(
        // This week
        tx("2026-11-23", "09:10", 4_150, "MAGNUM AKSAY 12", "groceries"),
        tx("2026-11-23", "13:30", 3_900, "WOLT", "food"),
        tx("2026-11-23", "19:05", 1_200, "Yandex.Go", "transport"),
        tx("2026-11-24", "08:40", 650, "IP KAMAL", null, state = TxState.PENDING),
        tx("2026-11-24", "12:15", 1_800, "COFFEE BOOM", "food"),
        tx("2026-11-24", "18:00", 5_000, "Ерлан Б", "transfers", kind = Kind.TRANSFER),
        tx("2026-11-25", "10:00", 6_300, "MAGNUM AKSAY 12", "groceries"),
        tx("2026-11-25", "11:00", 50_000, "Kaspi Gold", Categories.OWN_TRANSFER, kind = Kind.TRANSFER),
        tx("2026-11-25", "13:20", 4_500, "WOLT", "food"),
        // Last week
        tx("2026-11-16", "10:00", 4_990, "NETFLIX.COM", "subscriptions"),
        tx("2026-11-17", "18:30", 3_200, "MAGNUM AKSAY 12", "groceries"),
        tx("2026-11-18", "20:00", 6_000, "WOLT", "food"),
        tx("2026-11-19", "09:00", 2_100, "SMALL", "groceries"),
        tx("2026-11-19", "17:00", 3_300, "APTEKA PLUS", "healthcare"),
        tx("2026-11-20", "19:40", 5_600, "MAGNUM AKSAY 12", "groceries"),
        tx("2026-11-21", "23:10", 2_400, "Yandex.Go", "transport"),
        tx("2026-11-22", "15:00", 15_000, "Айгерим С.", "transfers", kind = Kind.TRANSFER),
        // Earlier in November
        tx("2026-11-03", "18:00", 8_000, "MAGNUM AKSAY 12", "groceries"),
        tx("2026-11-05", "10:00", 600_000, "ТОО Работа", Categories.INCOME, kind = Kind.INCOME, direction = Direction.INFLOW),
        tx("2026-11-08", "16:00", 89_990, "TECHNODOM", "shopping", note = "наушники"),
        tx("2026-11-10", "18:00", 7_500, "MAGNUM AKSAY 12", "groceries"),
        tx("2026-11-12", "20:00", 5_200, "WOLT", "food"),
        tx("2026-11-14", "12:00", 1_200, "Freedom", Categories.CASHBACK, kind = Kind.CASHBACK, direction = Direction.INFLOW),
        // October
        tx("2026-10-06", "18:00", 9_000, "MAGNUM AKSAY 12", "groceries"),
        tx("2026-10-12", "20:00", 7_000, "WOLT", "food"),
        tx("2026-10-15", "12:00", 20_000, "Ерлан Б", "transfers", kind = Kind.TRANSFER),
        tx("2026-10-20", "09:00", 4_000, "SMALL", "groceries"),
    )

    val budgets = listOf(
        Budget("food", Budgets.EVERY_MONTH, 40_000_00),
        Budget("groceries", Budgets.EVERY_MONTH, 30_000_00),
    )

    private fun summary(date: String, sleep: Int, steps: Int, active: Int, doom: Int) = DailySummaryRow(
        date,
        """{"date":"$date","event_count":300,"report":{"title":"День","summary":"Окно: YouTube","lines":["Telegram — Ерлан"]},
           "sleep":{"session_count":1,"total_min":$sleep},"activity":{"active_min":$active,"doomscrolling_min":$doom},
           "health":{"steps":$steps},"nutrition":{"meal_count":3}}""",
    )

    val summaries = listOf(
        summary("2026-11-19", 420, 7_000, 300, 20),
        summary("2026-11-20", 380, 9_200, 280, 35),
        summary("2026-11-21", 450, 5_100, 120, 60),
        summary("2026-11-22", 400, 4_300, 60, 15),
        summary("2026-11-23", 350, 10_100, 320, 10),
        summary("2026-11-24", 410, 8_450, 290, 25),
    )
}

/** [BotData] over the fixture, with a settable "today" and summaries. */
class FakeBotData(
    var txs: List<Tx> = EvalFixture.transactions,
    var summaryRows: List<DailySummaryRow> = EvalFixture.summaries,
    var todayValue: LocalDate = EvalFixture.today,
) : BotData {
    override val zone: ZoneId = EvalFixture.zone
    override fun today() = todayValue
    /** Unset: 13:40 on [todayValue]. */
    var nowValue: java.time.ZonedDateTime? = null
    override fun now() = nowValue ?: todayValue.atTime(13, 40).atZone(zone)

    override fun transactions(from: LocalDate, toExclusive: LocalDate): List<Tx> {
        val start = from.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = toExclusive.atStartOfDay(zone).toInstant().toEpochMilli()
        return txs.filter { it.occurredAtMillis in start until end && it.state != TxState.DELETED }.sortedByDescending { it.occurredAtMillis }
    }

    override fun pending() = txs.filter { it.state == TxState.PENDING }.sortedByDescending { it.occurredAtMillis }
    override fun budgets() = EvalFixture.budgets
    override fun categories() = EvalFixture.book
    override fun summaries(from: LocalDate, toInclusive: LocalDate) =
        summaryRows.filter { it.date >= from.toString() && it.date <= toInclusive.toString() }.sortedBy { it.date }
    override fun latestSummary() = summaryRows.maxByOrNull { it.date }
    override fun suggestions(tx: Tx) = listOf("groceries", "food")
    override fun status() = BotStatus("25.11 09:00 (кабель): ок", "24.11", "телефоне", 3, 50, 1, 0)
}

class FakeActions(val bench: TrainingBench = TrainingBench()) : BotActions {
    val answered = mutableListOf<Pair<String, String>>()
    val meals = mutableListOf<String>()
    val savedMeals = linkedMapOf<String, Meal>()
    val statements = mutableListOf<TgDocument>()
    val asked = mutableListOf<String>()
    var statementOutcome = StatementOutcome.SAVED
    var resets = 0

    override fun answer(txId: String, categoryId: String) { answered += txId to categoryId }
    override fun saveMeal(text: String, eatenAtMillis: Long): Meal {
        meals += text
        return Meal.new(text, eatenAtMillis, EvalFixture.zone, eatenAtMillis).also { savedMeals[it.id] = it }
    }
    override fun setMealKind(mealId: String, kind: MealKind): Meal? =
        savedMeals[mealId]?.copy(kind = kind)?.also { savedMeals[mealId] = it }
    override fun saveStatement(document: TgDocument): StatementOutcome { statements += document; return statementOutcome }
    override fun ask(question: String): String { asked += question; return "ответ модели" }
    override fun newConversation() { resets++ }
    val viewed = mutableListOf<ViewKind>()
    override fun viewed(kind: ViewKind) { viewed += kind }

    val checkInPresses = mutableListOf<String>()
    var checkInReply: CheckInPress = CheckInPress.Closed
    val pauses = mutableListOf<Int>()
    override fun checkInPress(data: String): CheckInPress { checkInPresses += data; return checkInReply }
    override fun pauseCheckIns(days: Int): LocalDate? { pauses += days; return if (days == 0) null else todayForPause.plusDays(days.toLong()) }
    var todayForPause: LocalDate = EvalFixture.today

    override val training get() = bench.training
    override val trainingState = MemoryTrainingState()
}

/** Money is grouped with no-break spaces; tests compare with plain ones. */
fun String.plain(): String = replace(' ', ' ')
