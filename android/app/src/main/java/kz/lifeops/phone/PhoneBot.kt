package kz.lifeops.phone

import android.app.NotificationManager
import android.content.Context
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * The bot's view of the phone node: [BotData] and [BotActions] over [Store],
 * [Ledger] and [Settings]. Answers go through [Ledger.answer], the same path
 * as the notification and the app.
 */
class PhoneBot(private val context: Context, private val telegram: TelegramApi) : BotData, BotActions {
    private val store = Store.get(context)
    private val settings = Settings(context)
    override val zone: ZoneId get() = ZoneId.systemDefault()

    val assistant: Assistant by lazy {
        val key = settings.secret(SecretName.AI_KEY)
        Assistant(
            model = key?.let { AnthropicModel(it) },
            prompts = Prompts.load { path -> context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() } },
            tools = PhoneTools(this, store.pseudonyms),
            memory = store,
            usage = store,
            cap = { settings.aiDailyCap },
            today = ::today,
        )
    }

    override fun today(): LocalDate = LocalDate.now(zone)

    private fun millis(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli()

    override fun transactions(from: LocalDate, toExclusive: LocalDate): List<Tx> = store.transactions(millis(from), millis(toExclusive))
    override fun pending(): List<Tx> = store.pendingTransactions()
    override fun budgets(): List<Budget> = store.budgets()
    override fun categories(): CategoryBook = store.categories()
    override fun summaries(from: LocalDate, toInclusive: LocalDate) = store.summaries(from.toString(), toInclusive.toString())
    override fun latestSummary(): DailySummaryRow? = store.latestSummary()
    override fun suggestions(tx: Tx): List<String> = Ledger.suggestions(store, tx)
    override fun openQuestions(): List<Question> = store.openQuestions()
    override fun accounts(): List<Account> = store.accounts()
    override fun transaction(id: String): Tx? = store.transaction(id)
    override fun appGroupLabel(id: String): String = store.appGroups().label(id)

    /** The owner's group labels, read once for a whole report. */
    private fun groupLabels(): (String) -> String = store.appGroups()::label

    override fun answerQuestion(questionId: String, answer: String) {
        store.answerQuestion(questionId, answer)
        SyncWorker.kickIfConfigured(context)
    }

    /**
     * What the bot announces once: new reconciliation questions and each
     * processed statement batch (one message per batch). Never repeated:
     * open questions stay in /pending and the morning counter.
     */
    fun notices(chat: Long): List<Pair<String, Outgoing.Text>> {
        val core = BotCore(this, this, chat)
        val out = mutableListOf<Pair<String, Outgoing.Text>>()
        store.accounts().forEach { account ->
            val id = account.lastBatchId ?: return@forEach
            val key = "announced_batch:$id"
            if (store.botState(key) != null) return@forEach
            batchMessage(account)?.let { out += key to Outgoing.Text(chat, it) }
        }
        val fresh = store.openQuestions().filter { store.botState("announced_question:${it.id}") == null }
        // A deleted operation is told at once, with [Вернуть] [Ок]. The rest
        // wait in /pending; a single message says how many arrived.
        val (vanished, others) = fresh.partition { it.kind == Question.VANISHED }
        vanished.forEach { out += "announced_question:${it.id}" to core.questionMessage(chat, it) }
        if (others.size == 1) {
            out += "announced_question:${others[0].id}" to core.questionMessage(chat, others[0])
        } else if (others.isNotEmpty()) {
            val keys = others.joinToString(",") { "announced_question:${it.id}" }
            out += keys to Outgoing.Text(chat, BotTexts.newQuestions(others.size))
        }
        return out
    }

    /** Marks one or several (comma-separated) notices sent. */
    fun markAnnounced(keys: String) = keys.split(',').forEach { store.setBotState(it, "1") }

    override fun status(): BotStatus = BotStatus(
        lastSync = settings.lastSyncStatus,
        summariesLatest = store.summaryStats().second?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?.let { "%02d.%02d".format(it.dayOfMonth, it.monthValue) },
        host = if (settings.botOnPhone) "телефоне" else "компьютере",
        aiUsed = store.used(today()),
        aiCap = settings.aiDailyCap,
        unsentStatements = store.unsyncedStatementCount().toInt(),
        unsentMeals = store.unsyncedMealCount().toInt(),
    )

    override fun answer(txId: String, categoryId: String) = Ledger.answer(context, txId, categoryId, null)

    override fun saveMeal(text: String, eatenAtMillis: Long): Meal {
        val meal = Meal.new(text, eatenAtMillis, zone, System.currentTimeMillis())
        store.saveMeal(meal)
        return meal
    }

    override fun setMealKind(mealId: String, kind: MealKind): Meal? {
        val meal = store.meal(mealId)?.takeIf { !it.deleted } ?: return null
        if (meal.kind == kind) return meal
        return store.editMeal(meal.copy(kind = kind))
    }

    /** Downloaded to app-private storage, deduplicated by sha256, never parsed (ADR-0002). */
    override fun saveStatement(document: TgDocument): StatementOutcome {
        val dir = File(context.filesDir, "statements").apply { mkdirs() }
        val temp = File(dir, "incoming-" + UUID.randomUUID())
        return try {
            val sha = telegram.download(document.fileId, temp, BotCore.MAX_STATEMENT_BYTES)
            if (store.hasStatement(sha)) {
                temp.delete()
                return StatementOutcome.KNOWN
            }
            val target = File(dir, sha)
            if (!temp.renameTo(target)) {
                temp.delete()
                return StatementOutcome.FAILED
            }
            val saved = store.saveStatement(
                StoredStatement(sha, document.fileName.take(200), document.mimeType, target.length(), target.absolutePath, System.currentTimeMillis())
            )
            if (saved) StatementOutcome.SAVED else StatementOutcome.KNOWN
        } catch (error: Exception) {
            temp.delete()
            StatementOutcome.FAILED
        }
    }

    override fun ask(question: String): String = assistant.ask(question)

    override fun newConversation() = assistant.newConversation()

    // --- scheduled reports (ADR-0008, D4) ---------------------------------------

    /** The morning report: yesterday's numbers, this month's budgets, last night's sleep. */
    fun morningReport(): String {
        val today = today()
        val figures = Figures(this)
        val range = Periods.of(PeriodKind.YESTERDAY, today)
        val report = figures.report(range)
        val budgets = figures.budgets(today)
        val numbers = BotTexts.period(range, report, budgets, categories(), today)
        val day = BotTexts.morningDay(summaries(today.minusDays(1), today).mapNotNull(DaySummary::parse), latestSummary()?.let(DaySummary::parse), today)
        val statementLines = StatementLines.build(
            lastWeek = transactions(today.minusDays(7), today),
            accounts = store.accounts(),
            openQuestions = store.openQuestions().size,
            skewMillis = store.syncState(SyncKeys.CLOCK_SKEW_MS)?.toLongOrNull(),
            today = today,
            zone = zone,
        )
        // Balances stay in the text: the model gets only the minimised figures (spec D4).
        val recent = transactions(today.minusDays(200), today.plusDays(1))
        val balance = Balances.summary(Balances.now(store.accounts(), recent, zone), recent, today, zone)
        val text = Reports.morning(
            numbers, listOfNotNull(balance) + statementLines, BotTexts.summaryLines(day, today, groupLabels()),
            // As with the week's block: the report goes out without it rather than not at all.
            runCatching { training.programme.let { it.planDay(today).let { day -> TrainingTexts.morningLine(day, it.title(day)) } } }.getOrNull(),
        )
        return withComment(text, ToolData.Spending(range.kind!!.label, report, budgets), today.minusDays(1), today)
    }

    fun weeklyReport(): String {
        val today = today()
        val figures = Figures(this)
        val range = Periods.of(PeriodKind.WEEK, today)
        val report = figures.report(range)
        val budgets = figures.budgets(today)
        val days = summaries(range.from, today).mapNotNull(DaySummary::parse)
        // A report goes out without the training block rather than not at all.
        val week = runCatching { TrainingTexts.weeklyBlock(training.week(today)) }.getOrNull()
        val text = Reports.weekly(
            BotTexts.period(range, report, budgets, categories(), today), BotTexts.weekSummaryLines(days, today, groupLabels()), week,
        )
        return withComment(text, ToolData.Spending(range.kind!!.label, report, budgets), range.from, today)
    }

    /** The comment sees the spending and the summaries only, never [text]: see [Reports.withComment]. */
    private fun withComment(text: String, spending: ToolData.Spending, summariesFrom: LocalDate, summariesTo: LocalDate): String =
        Reports.withComment(
            text, spending, summaries(summariesFrom, summariesTo), PhoneTools(this, store.pseudonyms).context(), assistant::reportComment,
        )

    fun dueReports(now: ZonedDateTime): List<DueReport> {
        val times = settings.reportTimes
        val last = ReportKind.values().associateWith { kind ->
            store.botState("report_${kind.name.lowercase()}")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        }
        if (last.values.any { it == null }) {
            ReportSchedule.initialMarks(now, times).forEach { (kind, slot) ->
                if (last[kind] == null) store.setBotState("report_${kind.name.lowercase()}", slot.toString())
            }
            return emptyList()
        }
        return ReportSchedule.due(now, times, last)
    }

    /** A scheduled report Telegram took: its slot is done, and its delivery is a view (stage 6 §4). */
    fun markSent(report: DueReport) {
        store.setBotState("report_${report.kind.name.lowercase()}", report.slot.toString())
        Views.record(store, ViewKind.REPORT_DELIVERED)
    }

    override fun viewed(kind: ViewKind) {
        Views.record(store, kind)
    }

    // --- training ----------------------------------------------------------------

    override val training: Training by lazy { PhoneSteps.training(context) }

    override val trainingState: TrainingStateStore = object : TrainingStateStore {
        override fun load() = store.botState(TrainingBot.STATE_KEY)
        override fun save(value: String) = store.setBotState(TrainingBot.STATE_KEY, value)
    }

    // --- check-ins (ADR-0013) --------------------------------------------------

    val checkIns: CheckIns by lazy { checkIns(context) }

    override fun checkInPress(data: String): CheckInPress = synchronized(CheckIns.LOCK) {
        val press = checkIns.press(data, ZonedDateTime.now(zone))
        if (press == CheckInPress.Completed) SyncWorker.kickIfConfigured(context)
        press
    }

    override fun pauseCheckIns(days: Int): LocalDate? = synchronized(CheckIns.LOCK) {
        checkIns.pause(days, today()).also { BotService.scheduleAlarm(context) }
    }

    var offset: Long
        get() = store.botState("telegram_offset")?.toLongOrNull() ?: 0L
        set(value) = store.setBotState("telegram_offset", value.toString())

    companion object {
        /** Check-ins over the phone's bot_state, collected log, Do Not Disturb and the check-in windows setting. */
        fun checkIns(context: Context): CheckIns {
            val store = Store.get(context)
            val settings = Settings(context)
            return CheckIns(
                state = object : CheckInStateStore {
                    override fun load() = store.botState(CheckIns.STATE_KEY)
                    override fun save(value: String) = store.setBotState(CheckIns.STATE_KEY, value)
                },
                log = store,
                quiet = PhoneQuiet(context),
                times = { settings.checkInTimes },
            )
        }
    }
}

/**
 * Do Not Disturb from [NotificationManager.getCurrentInterruptionFilter]
 * (no permission needed): anything but "all" is quiet. The bed place is a
 * stay open on a place tag with role bed ([Places.isOnBedPlace], ticket 11);
 * it reads the database, and the scheduler's passes run off the main thread
 * (the bot's poll thread and the alarm's worker thread). A failed read is
 * not quiet: a check-in rather than a silent skip.
 */
class PhoneQuiet(
    private val context: Context,
    private val now: () -> Long = System::currentTimeMillis,
) : QuietSignals {
    override fun doNotDisturb(): Boolean {
        val filter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter ?: return false
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    override fun isOnBedPlace(): Boolean = runCatching { Places.isOnBedPlace(context, now()) }.getOrDefault(false)
}
