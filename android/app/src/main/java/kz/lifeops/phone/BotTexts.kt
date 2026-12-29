package kz.lifeops.phone

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The parts of a daily summary the bot shows. Raw events never reach the phone. */
data class DaySummary(
    val date: LocalDate,
    val sleepMin: Int?,
    val steps: Int?,
    val activeMin: Int?,
    val doomscrollingMin: Int?,
    val meals: Int?,
    val weightKg: Double?,
    /** collected.screen_time (tickets 06-08); null on a day without phone data. */
    val screen: ScreenDay? = null,
    /** collected.places (ticket 11); null on a day without tags in use. */
    val places: PlacesDay? = null,
    /** collected.check_ins (ticket 09); null on a day without check-ins. */
    val checkIns: CheckInDay? = null,
) {
    companion object {
        fun parse(row: DailySummaryRow): DaySummary? {
            val date = runCatching { LocalDate.parse(row.date) }.getOrNull() ?: return null
            val json = runCatching { JSONObject(row.payload) }.getOrNull()
            val sleep = int(json?.optJSONObject("sleep"), "total_min")?.takeIf { it > 0 }
                ?: int(json?.optJSONObject("health"), "sleep_minutes")
            val weight = json?.optJSONObject("weight")?.takeIf { it.has("latest_kg") }?.optDouble("latest_kg")
                ?: json?.optJSONObject("health")?.takeIf { it.has("weight_kg") }?.optDouble("weight_kg")
            val collected = json?.optJSONObject("collected")
            return DaySummary(
                date = date,
                sleepMin = sleep,
                steps = int(json?.optJSONObject("health"), "steps"),
                activeMin = int(json?.optJSONObject("activity"), "active_min"),
                doomscrollingMin = int(json?.optJSONObject("activity"), "doomscrolling_min"),
                meals = int(json?.optJSONObject("nutrition"), "meal_count"),
                weightKg = weight,
                screen = collected?.optJSONObject("screen_time")?.let(ScreenDay::parse),
                places = collected?.optJSONObject("places")?.let(PlacesDay::parse),
                checkIns = collected?.optJSONObject("check_ins")?.let(CheckInDay::parse),
            )
        }

        private fun int(obj: JSONObject?, key: String): Int? = obj?.takeIf { it.has(key) && !it.isNull(key) }?.optInt(key)

        private fun double(obj: JSONObject?, key: String): Double? =
            obj?.takeIf { it.has(key) && !it.isNull(key) }?.optDouble(key)?.takeIf { !it.isNaN() }

        /** Minutes keyed by a name; values that are not numbers are dropped. */
        private fun minutes(obj: JSONObject?): Map<String, Int> =
            obj?.keys()?.asSequence()?.mapNotNull { key -> (obj.opt(key) as? Number)?.let { key to it.toInt() } }?.toMap().orEmpty()
    }

    /** The day's phone use: totals and minutes per app group id. */
    data class ScreenDay(
        val phoneMin: Int,
        val groupMin: Map<String, Int>,
        val unlocks: Int,
        val longestSessionMin: Int,
        val eveningMin: Int,
    ) {
        companion object {
            fun parse(json: JSONObject) = ScreenDay(
                phoneMin = int(json, "phone_min") ?: 0,
                groupMin = minutes(json.optJSONObject("group_min")).filterKeys { it in AppGroups.IDS && it != AppGroups.SYSTEM },
                unlocks = int(json, "unlocks") ?: 0,
                longestSessionMin = int(json, "longest_session_min") ?: 0,
                eveningMin = int(json, "evening_phone_min") ?: 0,
            )
        }
    }

    /** Minutes per place name, and home time when home is known. */
    data class PlacesDay(val minutesByPlace: Map<String, Int>, val homeMin: Int?) {
        companion object {
            fun parse(json: JSONObject) = PlacesDay(minutes(json.optJSONObject("minutes_by_place")), int(json, "home_min"))
        }
    }

    /** Check-ins answered (fully or partly) and skipped, and each scale's average. */
    data class CheckInDay(
        val answered: Int,
        val skipped: Int,
        val mood: Double?,
        val energy: Double?,
        val hunger: Double?,
        val stress: Double?,
        val sleep: Double?,
    ) {
        companion object {
            fun parse(json: JSONObject) = CheckInDay(
                answered = int(json, "answered") ?: 0,
                skipped = int(json, "skipped") ?: 0,
                mood = double(json, "mood_avg"),
                energy = double(json, "energy_avg"),
                hunger = double(json, "hunger_avg"),
                stress = double(json, "stress_avg"),
                sleep = double(json, "sleep_avg"),
            )
        }
    }
}

/** What /status shows. */
data class BotStatus(
    val lastSync: String,
    val summariesLatest: String?,
    val host: String,
    val aiUsed: Int,
    val aiCap: Int,
    val unsentStatements: Int,
    val unsentMeals: Int,
)

/**
 * Every text the bot sends, built from [Report] and [Budgets] figures. Pure:
 * the same numbers as the Отчёт tab, worded for a chat.
 */
object BotTexts {
    private val ru = Locale("ru")
    private val dayMonth = DateTimeFormatter.ofPattern("d MMMM", ru)
    private val shortDate = DateTimeFormatter.ofPattern("dd.MM", ru)
    private val opTime = DateTimeFormatter.ofPattern("d MMM, HH:mm", ru)

    const val HELP = """Команды:
/today — траты и сводка за сегодня
/week — то же за неделю
/month — за месяц
/pending — уточнить операции
/daily, /weekly — сводка дня и недели
/status — состояние телефона
/meal <что ели> — записать еду (можно с временем: /meal 13:30 плов, /meal час назад плов)
/train — тренировка на сегодня, разминка, растяжка и шаги
/water — записать стакан воды (/water 500 — столько миллилитров)
/m <числа> — записать замеры: вес, пульс, обхваты (/m — как писать)
/progress — неделя тренировок и замеры
/progress <часть названия> — последние тренировки одного упражнения
/pause_survey N — без опросов N дней, /pause_survey 0 — снова включить
/new — начать разговор с ИИ заново

Можно просто спросить: «сколько я потратил на еду на этой неделе?»
Пришлите PDF или CSV выписки — сохраню и отправлю на компьютер."""

    const val DEFERRED_HEALTH = "Пока только с компьютера — появится с Health Connect."
    const val DEFERRED_WEIGHT = "$DEFERRED_HEALTH\nЗаписать вручную можно сейчас: /m 82.4"
    const val QUESTION_ANSWERED = "Принято, передам на компьютер"

    // --- check-ins (ADR-0013) ---
    const val CHECK_IN_DONE = "Спасибо, записал"
    const val CHECK_IN_CLOSED = "Опрос закрыт"
    const val CHECK_INS_RESUMED = "Опросы снова включены."
    const val PAUSE_SURVEY_HINT = "Формат: /pause_survey N — без опросов N дней (до 365), /pause_survey 0 — снова включить."

    /** [until] is the day they come back. */
    fun checkInsPaused(until: LocalDate): String =
        "Опросы на паузе до %02d.%02d включительно, вернутся %02d.%02d.".format(
            until.minusDays(1).dayOfMonth, until.minusDays(1).monthValue, until.dayOfMonth, until.monthValue,
        )

    fun newQuestions(count: Int): String =
        "По выпискам $count ${StatementLines.plural(count, "новый вопрос", "новых вопроса", "новых вопросов")}. Ответить: /pending"

    private val lineDate = DateTimeFormatter.ofPattern("dd.MM", Locale("ru"))
    private val lineTime = DateTimeFormatter.ofPattern("dd.MM HH:mm", Locale("ru"))

    /** One operation in a question: date (and time when known), amount, merchant. */
    fun describe(tx: Tx, accounts: List<Account>, zone: ZoneId): String {
        val sign = if (tx.direction == Direction.INFLOW) "+" else "−"
        val whenText = if (tx.timeKnown) Instant.ofEpochMilli(tx.occurredAtMillis).atZone(zone).format(lineTime) else tx.day(zone).format(lineDate)
        val account = tx.accountId?.let { id -> accounts.firstOrNull { it.id == id }?.label }?.let { " ($it)" }.orEmpty()
        return "$whenText · $sign${Report.money(tx.amountMinor, tx.currency)} · ${tx.merchant.ifBlank { "—" }}$account"
    }

    private fun describeLine(line: QuestionLine): String {
        val date = runCatching { LocalDate.parse(line.date).format(lineDate) }.getOrDefault(line.date)
        val sign = if (line.amountMinor < 0) "−" else "+"
        val account = line.account.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        return "$date · $sign${Report.money(kotlin.math.abs(line.amountMinor), line.currency)} · ${line.merchant.ifBlank { "—" }}$account"
    }

    /** The text of a reconciliation question (stage 5a, section 7). */
    fun question(question: Question, transaction: (String) -> Tx?, accounts: List<Account>, zone: ZoneId): String {
        val ops = question.operationIds.mapNotNull(transaction).joinToString("\n") { "• " + describe(it, accounts, zone) }
        val line = question.line?.let(::describeLine).orEmpty()
        return when (question.kind) {
            Question.AMBIGUOUS -> "В выписке: $line\nЭто одна из этих операций?"
            Question.VANISHED -> "Этой операции нет в новой выписке:\n$ops\nУбрал её из отчётов."
            Question.OWN_TRANSFER -> "Это перевод между своими счетами?\n$ops"
            Question.PAIR_CONFLICT -> "Выписка не подтверждает пару «между своими»:\n$ops\nРазорвать пару?"
            Question.CATEGORY_CONFLICT -> "По выписке это похоже на перевод между своими:\n$ops\nПометить так?"
            Question.ACCOUNT_CHOICE -> "С какого счёта эта операция?\n$ops"
            else -> "Вопрос по выписке:\n$ops"
        }
    }

    /** A button label for one answer option. */
    fun optionLabel(question: Question, option: String, transaction: (String) -> Tx?, accounts: List<Account>, zone: ZoneId): String = when {
        option.startsWith("op:") -> transaction(option.removePrefix("op:"))?.let { describe(it, accounts, zone) }?.take(60) ?: "Операция"
        option.startsWith("account:") -> accounts.firstOrNull { it.id == option.removePrefix("account:") }?.label ?: "Счёт"
        option == "none" -> "Нет, другая"
        option == "restore" -> "Вернуть"
        option == "ok" -> "Ок"
        option == "yes" -> "Да"
        option == "yes_always" -> "Да, и всегда так"
        option == "no" -> "Нет"
        option == "apply" -> if (question.kind == Question.PAIR_CONFLICT) "Разорвать" else "Да"
        option == "keep" -> if (question.kind == Question.PAIR_CONFLICT) "Оставить" else "Нет"
        else -> option
    }
    const val INTERVENTIONS_PAUSED = "Вмешательства на паузе"
    const val MEAL_HINT = "Напишите, что ели: /meal омлет, творог, чай\nВремя можно указать: /meal 13:30 плов, /meal час назад плов"
    private val clock = DateTimeFormatter.ofPattern("HH:mm", ru)

    /** «Записал: обед, 13:30 — плов.»; another day than today is named. */
    fun mealSaved(meal: Meal, zone: ZoneId, today: LocalDate): String {
        val at = Instant.ofEpochMilli(meal.eatenAtMillis).atZone(zone)
        val day = when (at.toLocalDate()) {
            today -> ""
            today.minusDays(1) -> "вчера "
            else -> at.format(shortDate) + " "
        }
        val text = meal.description.ifBlank { "без описания" }
        return "Записал: ${meal.kind.label}, $day${at.format(clock)} — $text.\nОтправлю на компьютер при синхронизации."
    }

    fun mealKindSet(kind: MealKind) = "Теперь это ${kind.label}"
    const val STATEMENT_SAVED = "Выписка сохранена, отправлю на компьютер при синхронизации."
    const val STATEMENT_KNOWN = "Эта выписка уже сохранена, второй раз не отправлю."
    const val STATEMENT_TOO_BIG = "Файл больше 20 МБ — Telegram не отдаёт такие ботам. Выгрузите выписку за меньший период."
    const val STATEMENT_WRONG_TYPE = "Принимаю выписки в PDF или CSV."
    const val STATEMENT_FAILED = "Не смог забрать файл из Telegram. Попробуйте отправить ещё раз."
    const val NEW_CONVERSATION = "Начали разговор заново."
    const val NO_PENDING = "Уточнять нечего: все операции разобраны."
    const val ANSWER_GONE = "Эта операция уже разобрана."

    fun title(range: PeriodRange): String = when (range.kind) {
        PeriodKind.TODAY -> "Сегодня, ${range.from.format(dayMonth)}"
        PeriodKind.YESTERDAY -> "Вчера, ${range.from.format(dayMonth)}"
        PeriodKind.WEEK -> "Неделя с ${range.from.format(dayMonth)}"
        PeriodKind.LAST_WEEK -> "Прошлая неделя, с ${range.from.format(dayMonth)}"
        PeriodKind.MONTH, PeriodKind.LAST_MONTH -> range.from.format(DateTimeFormatter.ofPattern("LLLL yyyy", ru)).replaceFirstChar { it.uppercase() }
        null -> "С ${range.from.format(dayMonth)} по ${range.toExclusive.minusDays(1).format(dayMonth)}"
    }

    /** /today, /week, /month and the fast path. [budgets] is this month's progress. */
    fun period(range: PeriodRange, report: SpendingReport, budgets: List<BudgetProgress>, book: CategoryBook, today: LocalDate): String =
        buildString {
            appendLine(title(range))
            append("Потрачено: ${Report.money(report.spentMinor)}")
            if (report.previousSpentMinor > 0) {
                val change = (report.spentMinor - report.previousSpentMinor) * 100 / report.previousSpentMinor
                val sign = if (change > 0) "+" else ""
                append(" (${range.kind?.previousLabel ?: "до этого"}: ${Report.money(report.previousSpentMinor)}, $sign$change%)")
            }
            appendLine()
            if (range.kind != PeriodKind.TODAY && range.kind != PeriodKind.YESTERDAY) {
                // Whole tenge in chat; the tab shows tiyn.
                appendLine("В среднем в день: ${Report.money(report.spentMinor / range.elapsedDays(today) / 100 * 100)}")
            }
            if (report.receivedMinor > 0) appendLine("Поступления: ${Report.money(report.receivedMinor)}")
            if (report.cashbackMinor > 0) appendLine("Кешбэк: ${Report.money(report.cashbackMinor)}")
            if (report.operationCount == 0) appendLine("Операций нет.")
            if (report.byCategory.isNotEmpty()) {
                appendLine()
                appendLine("По категориям:")
                report.byCategory.take(5).forEach {
                    val share = if (report.spentMinor > 0) it.amountMinor * 100 / report.spentMinor else 0
                    appendLine("• ${book.label(it.category)} — ${Report.money(it.amountMinor)} ($share%)")
                }
            }
            if (report.topMerchants.isNotEmpty()) {
                appendLine()
                appendLine("Где больше всего:")
                report.topMerchants.take(3).forEach { appendLine("• ${it.merchant} — ${Report.money(it.amountMinor)} (${it.count}×)") }
            }
            append(budgetLines(budgets, book))
            if (report.otherCurrencyCount > 0) appendLine("\nЕщё ${report.otherCurrencyCount} операций в другой валюте не входят в сумму.")
            if (report.pendingCount > 0) appendLine("\nУточнить: ${report.pendingCount} → /pending")
        }.trimEnd()

    fun budgetLines(budgets: List<BudgetProgress>, book: CategoryBook): String {
        if (budgets.isEmpty()) return ""
        return buildString {
            appendLine()
            appendLine("Лимиты на месяц:")
            budgets.forEach { item ->
                val left = if (item.leftMinor >= 0) {
                    "осталось ${Report.money(item.leftMinor)}" + if (item.daysLeft > 0) " на ${item.daysLeft} дн." else ""
                } else {
                    "сверх лимита ${Report.money(-item.leftMinor)}"
                }
                appendLine("• ${book.label(item.categoryId)}: ${Report.money(item.spentMinor)} из ${Report.money(item.limitMinor)} (${item.percent}%), $left")
            }
        }
    }

    /** One pending operation, asked as in the phone's notification. */
    fun pending(tx: Tx, zone: ZoneId): String =
        "${Report.money(tx.amountMinor, tx.currency)} · ${tx.merchant.ifBlank { "без названия" }} · " +
            "${Instant.ofEpochMilli(tx.occurredAtMillis).atZone(zone).format(opTime)}\nНа что потрачено?"

    fun answered(label: String) = "Записал: $label"

    /**
     * The full node's summaries, labelled with their date. Older than a day
     * means the computer has not synced: say so rather than present them as
     * current.
     */
    fun summaryLines(latest: DaySummary?, today: LocalDate, groupLabel: (String) -> String = AppGroups::seedLabel): String {
        if (latest == null) return "Сводок с компьютера пока нет."
        val stale = latest.date.isBefore(today.minusDays(1))
        return buildString {
            append(if (stale) "Сводки с компьютера за ${latest.date.format(shortDate)} (новее нет):" else "Сводка с компьютера за ${latest.date.format(shortDate)}:")
            // Sleep, steps and weight always get a line: missing is «нет
            // данных», never zero (no wearable, nothing in Health Connect).
            // The rest shows only what the day has.
            val lines = listOf(
                listOf(
                    latest.sleepMin?.let { "сон ${duration(it)}" } ?: "сон: $NO_DATA",
                    latest.steps?.let { "шаги ${group(it)}" } ?: "шаги: $NO_DATA",
                    latest.weightKg?.let { "вес ${kg(it)} кг" } ?: "вес: $NO_DATA",
                ),
                listOfNotNull(
                    latest.activeMin?.let { "за компьютером ${duration(it)}" },
                    latest.doomscrollingMin?.takeIf { it > 0 }?.let { "думскроллинг на ПК ${duration(it)}" },
                    latest.meals?.takeIf { it > 0 }?.let { "приёмов пищи $it" },
                ),
            ) + screenLines(latest.screen, groupLabel) + listOfNotNull(placesLine(latest.places), checkInLine(latest.checkIns))
            lines.filter { it.isNotEmpty() }.forEach { append("\n" + it.joinToString(" · ")) }
        }
    }

    /**
     * The day the morning report shows: yesterday's summary, with last
     * night's sleep from today's when that has synced (the full node counts a
     * night on the day it ends). Without yesterday's, the newest there is.
     */
    fun morningDay(recent: List<DaySummary>, latest: DaySummary?, today: LocalDate): DaySummary? {
        val yesterday = recent.firstOrNull { it.date == today.minusDays(1) }
        val thisMorning = recent.firstOrNull { it.date == today }
        return when {
            yesterday != null && thisMorning != null -> yesterday.copy(sleepMin = thisMorning.sleepMin)
            yesterday != null -> yesterday
            else -> thisMorning ?: latest
        }
    }

    /** Phone time and its groups; unlocks, the longest session and evening phone. */
    private fun screenLines(screen: DaySummary.ScreenDay?, groupLabel: (String) -> String): List<List<String>> {
        if (screen == null) return emptyList()
        val groups = screen.groupMin.entries.filter { it.value > 0 }.sortedByDescending { it.value }
            .map { "${groupLabel(it.key).lowercase(ru)} ${duration(it.value)}" }
        return listOf(
            listOf("телефон ${duration(screen.phoneMin)}") + groups,
            listOf(
                "разблокировок ${screen.unlocks}",
                "самая долгая сессия ${duration(screen.longestSessionMin)}",
                "вечерний телефон ${duration(screen.eveningMin)}",
            ),
        )
    }

    private fun placesLine(places: DaySummary.PlacesDay?): List<String>? {
        if (places == null) return null
        val named = places.minutesByPlace.entries.filter { it.value > 0 }.sortedByDescending { it.value }.take(MAX_PLACES)
            .map { "${it.key} ${duration(it.value)}" }
        val parts = named + listOfNotNull(places.homeMin?.let { "дома ${duration(it)}" })
        return parts.takeIf { it.isNotEmpty() }?.let { listOf("места: " + it.first()) + it.drop(1) }
    }

    private fun checkInLine(checkIns: DaySummary.CheckInDay?): List<String>? {
        if (checkIns == null || checkIns.answered + checkIns.skipped == 0) return null
        return listOf("опросы: ответов ${checkIns.answered}, пропущено ${checkIns.skipped}") + scales(checkIns)
    }

    private fun scales(c: DaySummary.CheckInDay) = listOfNotNull(
        c.mood?.let { "настроение ${score(it)}" },
        c.energy?.let { "энергия ${score(it)}" },
        c.stress?.let { "стресс ${score(it)}" },
        c.hunger?.let { "голод ${score(it)}" },
        c.sleep?.let { "сон ${score(it)}" },
    )

    /** Averages over the week's summaries, for /weekly and the weekly report. */
    fun weekSummaryLines(days: List<DaySummary>, today: LocalDate, groupLabel: (String) -> String = AppGroups::seedLabel): String {
        if (days.isEmpty()) return "Сводок с компьютера за неделю нет."
        val latest = days.maxOf { it.date }
        return buildString {
            append("Сводки с компьютера (${days.size} дн., последняя за ${latest.format(shortDate)})")
            if (latest.isBefore(today.minusDays(1))) append(", новее нет")
            append(":")
            val sleep = days.mapNotNull { it.sleepMin }.takeIf { it.isNotEmpty() }?.average()?.toInt()
            val steps = days.mapNotNull { it.steps }.takeIf { it.isNotEmpty() }?.average()?.toInt()
            val weight = days.filter { it.weightKg != null }.maxByOrNull { it.date }?.weightKg
            val active = days.mapNotNull { it.activeMin }.takeIf { it.isNotEmpty() }?.average()?.toInt()
            val doom = days.mapNotNull { it.doomscrollingMin }.takeIf { it.isNotEmpty() }?.sum()
            val meals = days.mapNotNull { it.meals }.sum()
            val lines = listOf(
                listOf(
                    sleep?.let { "сон в среднем ${duration(it)}" } ?: "сон: $NO_DATA",
                    steps?.let { "шагов в среднем ${group(it)}" } ?: "шаги: $NO_DATA",
                    weight?.let { "вес ${kg(it)} кг" } ?: "вес: $NO_DATA",
                ),
                listOfNotNull(
                    active?.let { "за компьютером в среднем ${duration(it)}" },
                    meals.takeIf { it > 0 }?.let { "приёмов пищи всего $it" },
                ),
            ) + weekScreenLines(days, doom ?: 0, groupLabel) + listOfNotNull(weekPlacesLine(days), weekCheckInLine(days))
            lines.filter { it.isNotEmpty() }.forEach { append("\n" + it.joinToString(" · ")) }
        }
    }

    /**
     * Phone time per day on the days with phone data, and the week's phone
     * doomscrolling: evening phone plus the PC's doomscrolling (CONTEXT
     * "Phone doomscrolling"). Without phone data, the PC's alone, named so.
     */
    private fun weekScreenLines(days: List<DaySummary>, pcDoom: Int, groupLabel: (String) -> String): List<List<String>> {
        val screens = days.mapNotNull { it.screen }
        if (screens.isEmpty()) {
            return listOf(listOfNotNull(pcDoom.takeIf { it > 0 }?.let { "думскроллинг на ПК всего ${duration(it)}" }))
        }
        val n = screens.size
        val groups = screens.flatMap { it.groupMin.entries }.groupBy({ it.key }, { it.value })
            .mapValues { it.value.sum() / n }.filter { it.value > 0 }.entries.sortedByDescending { it.value }
            .map { "${groupLabel(it.key).lowercase(ru)} ${duration(it.value)}" }
        val evening = screens.sumOf { it.eveningMin }
        return listOf(
            listOf("телефон в среднем ${duration(screens.sumOf { it.phoneMin } / n)} в день") + groups,
            listOf(
                "разблокировок в среднем ${screens.sumOf { it.unlocks } / n}",
                "самая долгая сессия ${duration(screens.maxOf { it.longestSessionMin })}",
            ),
            listOf("думскроллинг (телефон вечером + ПК) всего ${duration(evening + pcDoom)}: вечерний телефон ${duration(evening)}, ПК ${duration(pcDoom)}"),
        )
    }

    private fun weekPlacesLine(days: List<DaySummary>): List<String>? {
        val places = days.mapNotNull { it.places }
        if (places.isEmpty()) return null
        val named = places.flatMap { it.minutesByPlace.entries }.groupBy({ it.key }, { it.value })
            .mapValues { it.value.sum() }.filter { it.value > 0 }.entries.sortedByDescending { it.value }.take(MAX_PLACES)
            .map { "${it.key} ${duration(it.value)}" }
        val home = places.mapNotNull { it.homeMin }.takeIf { it.isNotEmpty() }?.average()?.toInt()
        val parts = named + listOfNotNull(home?.let { "дома в среднем ${duration(it)}" })
        return parts.takeIf { it.isNotEmpty() }?.let { listOf("места за неделю: " + it.first()) + it.drop(1) }
    }

    /** The week's check-ins; each scale's average weighs a day by its answers. */
    private fun weekCheckInLine(days: List<DaySummary>): List<String>? {
        val checkIns = days.mapNotNull { it.checkIns }
        val answered = checkIns.sumOf { it.answered }
        val skipped = checkIns.sumOf { it.skipped }
        if (answered + skipped == 0) return null
        fun avg(scale: (DaySummary.CheckInDay) -> Double?): Double? {
            val weighed = checkIns.mapNotNull { day -> scale(day)?.let { it to day.answered.coerceAtLeast(1) } }
            if (weighed.isEmpty()) return null
            return weighed.sumOf { it.first * it.second } / weighed.sumOf { it.second }
        }
        val week = DaySummary.CheckInDay(answered, skipped, avg { it.mood }, avg { it.energy }, avg { it.hunger }, avg { it.stress }, avg { it.sleep })
        return listOf("опросы: ответов $answered, пропущено $skipped") + scales(week)
    }

    private fun kg(value: Double) = "%.1f".format(Locale.US, value).replace('.', ',')

    /** A 1-5 average: one decimal, comma, whole numbers without it. */
    private fun score(value: Double): String {
        val rounded = Math.round(value * 10) / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else "%.1f".format(Locale.US, rounded).replace('.', ',')
    }

    /** Places named in a report line, the most used first. */
    private const val MAX_PLACES = 5

    /** A source with nothing for the period, as reports say it. */
    const val NO_DATA = "нет данных"

    fun status(s: BotStatus): String = buildString {

        appendLine("Последняя синхронизация: ${s.lastSync}")
        appendLine("Сводки с компьютера: ${s.summariesLatest?.let { "последняя за $it" } ?: "нет"}")
        appendLine("Бот работает на: ${s.host}")
        appendLine("Запросов к ИИ сегодня: ${s.aiUsed} из ${s.aiCap}")
        append("Ждут отправки на компьютер: выписок ${s.unsentStatements}, записей еды ${s.unsentMeals}")
    }

    fun duration(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> "$m мин"
            m == 0 -> "$h ч"
            else -> "$h ч $m мин"
        }
    }

    private fun group(value: Int): String = String.format(Locale.US, "%,d", value).replace(',', ' ')
}
