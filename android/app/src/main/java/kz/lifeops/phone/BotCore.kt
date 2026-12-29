package kz.lifeops.phone

import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime

/** What the bot reads from the phone node. [PhoneBot] is the real one, over [Store]. */
interface BotData {
    val zone: ZoneId
    fun today(): LocalDate
    fun now(): ZonedDateTime = ZonedDateTime.now(zone)
    /** Live operations with purchase time in [from, toExclusive). */
    fun transactions(from: LocalDate, toExclusive: LocalDate): List<Tx>
    fun pending(): List<Tx>
    fun budgets(): List<Budget>
    fun categories(): CategoryBook
    /** Summaries for dates in [from, toInclusive], oldest first. */
    fun summaries(from: LocalDate, toInclusive: LocalDate): List<DailySummaryRow>
    fun latestSummary(): DailySummaryRow?
    fun suggestions(tx: Tx): List<String>
    fun status(): BotStatus
    /** Reconciliation questions not answered yet (stage 5a). */
    fun openQuestions(): List<Question> = emptyList()
    fun accounts(): List<Account> = emptyList()
    fun transaction(id: String): Tx? = null
    /** An app group's label as the owner named it (ticket 07). */
    fun appGroupLabel(id: String): String = AppGroups.seedLabel(id)
}

enum class StatementOutcome { SAVED, KNOWN, FAILED }

/** What the bot changes. Each goes through the same code the app uses (Ledger, Store). */
interface BotActions {
    fun answer(txId: String, categoryId: String)
    /** Stores a meal eaten at [eatenAtMillis], its kind from that time; returns it. */
    fun saveMeal(text: String, eatenAtMillis: Long): Meal
    /** Changes a meal's kind (the button under the confirmation); null when the meal is gone. */
    fun setMealKind(mealId: String, kind: MealKind): Meal? = null
    fun saveStatement(document: TgDocument): StatementOutcome
    /** Free text for the model; never throws, the reply explains a failure. */
    fun ask(question: String): String
    fun newConversation()
    /** A reconciliation answer from a button; goes to the full node at the next push. */
    fun answerQuestion(questionId: String, answer: String) {}
    /** A view (stage 6 §4): /today, /week or a report's button was used. Never throws. */
    fun viewed(kind: ViewKind) {}
    /** A check-in button ("ci:..."), ADR-0013. */
    fun checkInPress(data: String): CheckInPress = CheckInPress.Closed
    /** `/pause_survey N`: the day check-ins come back, or null when resumed (N = 0). */
    fun pauseCheckIns(days: Int): LocalDate? = null
    /** Workouts, measurements and goals, shared with the app's tab. */
    val training: Training
    /** Where the bot is in a workout. */
    val trainingState: TrainingStateStore
}

/** Report figures from the phone's data, shared by commands, tools and scheduled reports. */
class Figures(private val data: BotData) {
    fun report(range: PeriodRange): SpendingReport = Report.build(
        data.transactions(range.from, range.toExclusive),
        data.transactions(range.previousFrom, range.previousTo),
        range.from, range.toExclusive, data.zone,
    )

    /** Budget progress for the month that holds [today] (or [month]). */
    fun budgets(today: LocalDate, month: YearMonth = YearMonth.from(today)): List<BudgetProgress> {
        val first = month.atDay(1)
        val monthReport = Report.build(data.transactions(first, first.plusMonths(1)), emptyList(), first, first.plusMonths(1), data.zone)
        return Report.budgetProgress(monthReport, data.budgets(), today)
    }

    fun periodText(kind: PeriodKind): String {
        val today = data.today()
        val range = Periods.of(kind, today)
        return BotTexts.period(range, report(range), budgets(today), data.categories(), today)
    }
}

/**
 * Callback data stays under Telegram's 64-byte limit by carrying short
 * hashes of the operation and category ids, resolved against the pending
 * list and the categories when the button is pressed.
 */
object CallbackCodes {
    fun answer(txId: String, categoryId: String) = "a:${hash(txId, 10)}:${hash(categoryId, 8)}"

    /** A meal's kind: "mk:<meal id>:<kind>"; null when it would not fit Telegram's 64 bytes. */
    fun mealKind(mealId: String, kind: MealKind): String? =
        "mk:$mealId:${kind.wire}".takeIf { it.toByteArray(Charsets.UTF_8).size <= 64 }

    fun resolveMealKind(data: String): Pair<String, MealKind>? {
        val parts = data.split(':')
        if (parts.size != 3 || parts[0] != "mk" || parts[1].isEmpty()) return null
        val kind = MealKind.fromWire(parts[2]) ?: return null
        return parts[1] to kind
    }

    /** A workout in a button's data, short enough beside the longest exercise id. */
    fun workout(workoutId: String): String = hash(workoutId, 10)

    /** A button of an open workout: "tr:<action>:<workout>:<exercise>[:<value>]". */
    fun training(action: String, workoutId: String, exerciseId: String, value: Int? = null): String =
        "${TrainingBot.PREFIX}:$action:${workout(workoutId)}:$exerciseId" + value?.let { ":$it" }.orEmpty()

    /** A glass under the day of `/train`: "wt:d:<date>". */
    fun waterOnDay(date: LocalDate): String = "${WaterBot.PREFIX}:d:$date"

    /** A glass under a finished workout, and the bar that is shown after it. */
    const val WATER_WORKOUT = "${WaterBot.PREFIX}:f"
    const val WATER_BAR = "${WaterBot.PREFIX}:i"

    /** A glass under a meal: "wt:m:<meal id>:<kind>", the kind its message shows; null when it would not fit. */
    fun waterOnMeal(mealId: String, kind: MealKind): String? =
        "${WaterBot.PREFIX}:m:$mealId:${kind.wire}".takeIf { it.toByteArray(Charsets.UTF_8).size <= 64 }

    fun waterUndo(glassId: String): String = "${WaterBot.PREFIX}:u:$glassId"

    fun resolveWater(data: String): WaterPress? {
        val parts = data.split(':')
        val argument = parts.getOrNull(2).orEmpty()
        return when {
            data == WATER_WORKOUT -> WaterPress.OnWorkout
            data == WATER_BAR -> WaterPress.Bar
            argument.isEmpty() || parts[0] != WaterBot.PREFIX -> null
            parts[1] == "d" -> runCatching { LocalDate.parse(argument) }.getOrNull()?.let(WaterPress::OnDay)
            parts[1] == "m" -> MealKind.fromWire(parts.getOrNull(3))?.let { WaterPress.OnMeal(argument, it) }
            parts[1] == "u" -> WaterPress.Undo(argument)
            else -> null
        }
    }

    /** A question's option by index: "q:<hash>:<n>". */
    fun question(questionId: String, option: Int) = "q:${hash(questionId, 10)}:$option"

    fun resolveQuestion(data: String, open: List<Question>): Pair<Question, String>? {
        val parts = data.split(':')
        if (parts.size != 3 || parts[0] != "q") return null
        val question = open.firstOrNull { hash(it.id, 10) == parts[1] } ?: return null
        val option = parts[2].toIntOrNull()?.let { question.options.getOrNull(it) } ?: return null
        return question to option
    }

    fun resolve(data: String, pending: List<Tx>, book: CategoryBook): Pair<Tx, Category>? {
        val parts = data.split(':')
        if (parts.size != 3 || parts[0] != "a") return null
        val tx = pending.firstOrNull { hash(it.id, 10) == parts[1] } ?: return null
        val category = book.all.firstOrNull { hash(it.id, 8) == parts[2] } ?: return null
        return tx to category
    }

    private fun hash(value: String, length: Int): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(length)
}

/**
 * The bot's behaviour, without Android or the network: one update in, the
 * messages to send out. Only [allowedChatId] is answered; anything else is
 * ignored silently, as on the full node. Commands never depend on the model.
 */
class BotCore(
    private val data: BotData,
    private val actions: BotActions,
    private val allowedChatId: Long,
) {
    private val figures = Figures(data)
    private val training = TrainingBot(actions.training, actions.trainingState)
    private val water = WaterBot(actions.training.water)

    fun handle(update: TgUpdate): List<Outgoing> {
        update.message?.let { message ->
            if (message.chatId != allowedChatId) return emptyList()
            return handleMessage(message, update.updateId)
        }
        update.callback?.let { callback ->
            if (callback.chatId != allowedChatId) return emptyList()
            return handleCallback(callback)
        }
        return emptyList()
    }

    private fun handleMessage(message: TgMessage, updateId: Long): List<Outgoing> {
        val chat = message.chatId
        message.document?.let { return listOf(Outgoing.Text(chat, statement(it))) }
        val text = message.text?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()

        if (text.startsWith("/")) {
            val command = text.substringBefore(' ').substringBefore('@').lowercase()
            val argument = text.substringAfter(' ', "").trim()
            if (command == "/water") return water.command(chat, argument, key = "update:$updateId")
            return command(chat, command, argument)
        }
        if (text.lowercase().startsWith("еда:")) return listOf(meal(chat, text.substring(4).trim()))

        FastPath.match(text)?.let { return listOf(Outgoing.Text(chat, figures.periodText(it))) }
        return listOf(Outgoing.Text(chat, actions.ask(text)))
    }

    private fun command(chat: Long, command: String, argument: String): List<Outgoing> = when (command) {
        "/start", "/help", "/menu" -> listOf(Outgoing.Text(chat, BotTexts.HELP, MENU))
        "/today" -> { actions.viewed(ViewKind.BOT_TODAY); listOf(Outgoing.Text(chat, daily())) }
        "/week" -> { actions.viewed(ViewKind.BOT_WEEK); listOf(Outgoing.Text(chat, weekly())) }
        "/month" -> listOf(Outgoing.Text(chat, figures.periodText(PeriodKind.MONTH)))
        "/pending" -> pending(chat)
        "/daily" -> listOf(Outgoing.Text(chat, daily()))
        "/weekly" -> listOf(Outgoing.Text(chat, weekly()))
        "/status" -> listOf(Outgoing.Text(chat, BotTexts.status(data.status())))
        "/meal" -> listOf(meal(chat, argument))
        "/weight" -> listOf(Outgoing.Text(chat, BotTexts.DEFERRED_WEIGHT))
        "/sleep" -> listOf(Outgoing.Text(chat, BotTexts.DEFERRED_HEALTH))
        "/train" -> training.train(chat)
        "/m" -> training.measure(chat, argument)
        "/progress" -> training.progress(chat, argument)
        "/new" -> { actions.newConversation(); listOf(Outgoing.Text(chat, BotTexts.NEW_CONVERSATION)) }
        "/pause_survey" -> listOf(Outgoing.Text(chat, pauseSurvey(argument)))
        else -> listOf(Outgoing.Text(chat, BotTexts.HELP, MENU))
    }

    private fun handleCallback(callback: TgCallback): List<Outgoing> {
        val chat = callback.chatId ?: return emptyList()
        val data = callback.data
        val kind = data.substringBefore(':')
        fun answer(text: String) = Outgoing.CallbackAnswer(callback.id, text)
        return when (kind) {
            // Interventions are paused while the bot runs on the phone (D3): nothing is recorded.
            "fb", "iv" -> listOf(answer(BotTexts.INTERVENTIONS_PAUSED))
            "a" -> {
                val resolved = CallbackCodes.resolve(data, this.data.pending(), this.data.categories())
                    ?: return listOf(answer(BotTexts.ANSWER_GONE))
                val (tx, category) = resolved
                actions.answer(tx.id, category.id)
                listOf(answer(BotTexts.answered(category.label)), Outgoing.Text(chat, "${BotTexts.answered(category.label)} — ${Report.money(tx.amountMinor, tx.currency)} ${tx.merchant}".trim()))
            }
            "q" -> {
                val resolved = CallbackCodes.resolveQuestion(data, this.data.openQuestions())
                    ?: return listOf(answer(BotTexts.ANSWER_GONE))
                val (question, option) = resolved
                actions.answerQuestion(question.id, option)
                val label = BotTexts.optionLabel(question, option, this.data::transaction, this.data.accounts(), this.data.zone)
                listOf(answer(BotTexts.QUESTION_ANSWERED), Outgoing.Text(chat, "${BotTexts.QUESTION_ANSWERED}: $label"))
            }
            CheckIns.PREFIX -> when (val press = actions.checkInPress(data)) {
                is CheckInPress.Saved -> listOf(answer("${press.scale.label}: ${press.value}")) +
                    listOfNotNull(callback.messageId?.let { Outgoing.EditButtons(chat, it, press.buttons) })
                CheckInPress.Completed -> listOf(answer(BotTexts.CHECK_IN_DONE)) +
                    listOfNotNull(callback.messageId?.let { Outgoing.EditButtons(chat, it, emptyList()) })
                CheckInPress.Closed -> listOf(answer(BotTexts.CHECK_IN_CLOSED))
            }
            TrainingBot.PREFIX -> training.press(callback, chat)
            WaterBot.PREFIX -> waterPress(callback, chat)
            "cmd" -> listOf(answer("Ок")) + command(chat, "/" + data.substringAfter(':'), "")
            // Buttons on messages the full-node bot sent earlier.
            "report" -> {
                actions.viewed(ViewKind.BOT_REPORT_BUTTON)
                listOf(answer("Ок"), Outgoing.Text(chat, if (data.endsWith("weekly")) weekly() else daily()))
            }
            "meal" -> listOf(answer("Ок"), Outgoing.Text(chat, BotTexts.MEAL_HINT))
            "mk" -> {
                val (mealId, mealKind) = CallbackCodes.resolveMealKind(data) ?: return listOf(answer(BotTexts.ANSWER_GONE))
                val meal = actions.setMealKind(mealId, mealKind) ?: return listOf(answer(BotTexts.ANSWER_GONE))
                listOf(answer(BotTexts.mealKindSet(mealKind)), mealMessage(chat, meal))
            }
            "weight", "sleep" -> listOf(answer(BotTexts.DEFERRED_HEALTH))
            else -> listOf(answer("Ок"), Outgoing.Text(chat, BotTexts.HELP, MENU))
        }
    }

    /** A glass, or taking one back, with the buttons of its message drawn again in place. */
    private fun waterPress(callback: TgCallback, chat: Long): List<Outgoing> {
        fun reply(text: String, buttons: List<List<TgButton>>?) = listOf(Outgoing.CallbackAnswer(callback.id, text)) +
            listOfNotNull(callback.messageId?.let { id -> buttons?.let { Outgoing.EditButtons(chat, id, it) } })
        return when (val press = CallbackCodes.resolveWater(callback.data)) {
            null -> reply(WaterTexts.GONE, null)
            WaterPress.Bar -> reply(water.bar(), null)
            is WaterPress.Undo -> reply(water.undo(press.glassId), emptyList())
            WaterPress.OnWorkout -> reply(water.glass(callback.id), water.rows(CallbackCodes.WATER_WORKOUT))
            is WaterPress.OnMeal -> reply(water.glass(callback.id), mealButtons(press.mealId, press.kind))
            // The other buttons of that message are for its own day only.
            is WaterPress.OnDay ->
                if (press.date != actions.training.today()) reply(TrainingTexts.OTHER_DAY, null)
                else reply(water.glass(callback.id), training.todayButtons())
        }
    }

    /** A question with its option buttons, as /pending and the first announcement show it. */
    fun questionMessage(chat: Long, question: Question): Outgoing.Text {
        val text = BotTexts.question(question, data::transaction, data.accounts(), data.zone)
        val buttons = question.options.mapIndexed { index, option ->
            TgButton(BotTexts.optionLabel(question, option, data::transaction, data.accounts(), data.zone), CallbackCodes.question(question.id, index))
        }.chunked(if (question.kind == Question.AMBIGUOUS) 1 else 2)
        return Outgoing.Text(chat, text, buttons)
    }

    private fun pending(chat: Long): List<Outgoing> {
        val questions = data.openQuestions()
        val items = data.pending()
        if (items.isEmpty() && questions.isEmpty()) return listOf(Outgoing.Text(chat, BotTexts.NO_PENDING))
        val asked = if (questions.isEmpty()) emptyList() else
            listOf(Outgoing.Text(chat, "Вопросы по выпискам: ${questions.size}.")) + questions.take(MAX_PENDING).map { questionMessage(chat, it) }
        if (items.isEmpty()) return asked
        return asked + pendingOperations(chat, items)
    }

    private fun pendingOperations(chat: Long, items: List<Tx>): List<Outgoing> {
        val book = data.categories()
        val shown = items.take(MAX_PENDING)
        val header = if (items.size > shown.size) "Уточнить: ${items.size}, показываю ${shown.size} последних." else "Уточнить: ${items.size}."
        return listOf(Outgoing.Text(chat, header)) + shown.map { tx ->
            Outgoing.Text(chat, BotTexts.pending(tx, data.zone), answerButtons(tx, book))
        }
    }

    private fun answerButtons(tx: Tx, book: CategoryBook): List<List<TgButton>> {
        val offered = book.offered(tx.direction).map { it.id }
        // "Другое" is always there, last.
        val ids = (data.suggestions(tx) + offered)
            .distinct()
            .filter { it != Categories.OTHER && book.byId(it) != null }
            .take(5) + listOfNotNull(Categories.OTHER.takeIf { book.byId(it) != null })
        return ids.map { TgButton(book.label(it), CallbackCodes.answer(tx.id, it)) }.chunked(2)
    }

    private fun pauseSurvey(argument: String): String {
        val days = argument.toIntOrNull()?.takeIf { it in 0..CheckIns.MAX_PAUSE_DAYS } ?: return BotTexts.PAUSE_SURVEY_HINT
        val until = actions.pauseCheckIns(days) ?: return BotTexts.CHECK_INS_RESUMED
        return BotTexts.checkInsPaused(until)
    }

    /** `/meal 13:30 плов`, `/meal час назад плов`, `/meal плов` (now); the kind follows the time. */
    private fun meal(chat: Long, text: String): Outgoing {
        if (text.isBlank()) return Outgoing.Text(chat, BotTexts.MEAL_HINT)
        val entry = MealInput.parse(text, data.now())
        val meal = actions.saveMeal(entry.text, entry.eatenAt.toInstant().toEpochMilli())
        return mealMessage(chat, meal)
    }

    /** The confirmation, with a button per kind to change it and a glass of water. */
    private fun mealMessage(chat: Long, meal: Meal): Outgoing.Text =
        Outgoing.Text(chat, BotTexts.mealSaved(meal, data.zone, data.today()), mealButtons(meal.id, meal.kind))

    private fun mealButtons(mealId: String, chosen: MealKind): List<List<TgButton>> {
        val kinds = MealKind.values().mapNotNull { kind ->
            CallbackCodes.mealKind(mealId, kind)?.let { TgButton((if (kind == chosen) "✓ " else "") + kind.label, it) }
        }.chunked(2)
        return kinds + CallbackCodes.waterOnMeal(mealId, chosen)?.let(water::rows).orEmpty()
    }

    private fun statement(document: TgDocument): String {
        if (document.size > MAX_STATEMENT_BYTES) return BotTexts.STATEMENT_TOO_BIG
        if (!isStatement(document)) return BotTexts.STATEMENT_WRONG_TYPE
        return when (actions.saveStatement(document)) {
            StatementOutcome.SAVED -> BotTexts.STATEMENT_SAVED
            StatementOutcome.KNOWN -> BotTexts.STATEMENT_KNOWN
            StatementOutcome.FAILED -> BotTexts.STATEMENT_FAILED
        }
    }

    /** /today, /daily: today's spending and the latest day's summary lines. */
    fun daily(): String {
        val today = data.today()
        return figures.periodText(PeriodKind.TODAY) + "\n\n" +
            BotTexts.summaryLines(data.latestSummary()?.let(DaySummary::parse), today, data::appGroupLabel)
    }

    /** /week, /weekly: the week's spending and the week's summary lines. */
    fun weekly(): String {
        val today = data.today()
        val days = data.summaries(today.minusDays(6), today).mapNotNull(DaySummary::parse)
        return figures.periodText(PeriodKind.WEEK) + "\n\n" + BotTexts.weekSummaryLines(days, today, data::appGroupLabel)
    }

    companion object {
        /** Telegram's limit for files a bot may download. */
        const val MAX_STATEMENT_BYTES = 20L * 1024 * 1024
        const val MAX_PENDING = 10

        val MENU = listOf(
            listOf(TgButton("Сегодня", "cmd:today"), TgButton("Неделя", "cmd:week"), TgButton("Месяц", "cmd:month")),
            listOf(TgButton("Уточнить", "cmd:pending"), TgButton("Сводка дня", "cmd:daily")),
            listOf(TgButton("Тренировка", "cmd:train"), TgButton("Прогресс", "cmd:progress"), TgButton("Замеры", "cmd:m")),
        )

        fun isStatement(document: TgDocument): Boolean {
            val name = document.fileName.lowercase()
            val mime = document.mimeType.lowercase()
            return name.endsWith(".pdf") || name.endsWith(".csv") ||
                mime == "application/pdf" || mime == "text/csv" || mime == "text/comma-separated-values"
        }
    }
}
