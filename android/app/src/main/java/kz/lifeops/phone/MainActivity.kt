package kz.lifeops.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/**
 * The whole app on one screen with five tabs. Everything shown here comes from
 * the phone's own database, so it works with the computer off.
 * Views are built in code to keep the project free of layout resources; the
 * look comes from [Ui].
 */
class MainActivity : Activity() {

    private enum class Tab(val label: String, val icon: Icon) {
        REPORT("Отчёт", Icon.CHART), PENDING("Уточнить", Icon.ASK), OPERATIONS("Операции", Icon.LIST),
        TRAINING("Тренировки", Icon.DUMBBELL), SETTINGS("Настройки", Icon.SLIDERS)
    }

    private enum class Period(val label: String, val kind: PeriodKind) {
        WEEK("Неделя", PeriodKind.WEEK), MONTH("Месяц", PeriodKind.MONTH), LAST_MONTH("Прошлый месяц", PeriodKind.LAST_MONTH)
    }

    private lateinit var settings: Settings
    private lateinit var store: Store
    private lateinit var ui: Ui
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var training: TrainingTab
    private val navItems = mutableMapOf<Tab, Ui.NavItem>()
    private var tab = Tab.REPORT
    private var period = Period.MONTH
    /** A line of the report opened up (category, merchant, day); null shows the report itself. */
    private var detail: Report.Slice? = null
    /** An account opened from the «Счета» card; null when none. */
    private var accountDetail: String? = null
    /** The report's headline card; «Счета» goes right under it. */
    private var heroView: View? = null
    /** Which screen is drawn: redrawing the same one (after an edit) keeps the scroll position. */
    private var drawn: Any? = null
    /** Settings shows the apps used this week and their groups (ticket 07). */
    private var appsScreen = false
    /** Operations on Уточнить with every category opened. */
    private val expandedPending = mutableSetOf<String>()

    /** Categories as stored now. Cached by the store, so cheap on the UI thread after the first read. */
    private val book: CategoryBook get() = store.categories()

    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val russian = Locale("ru")
    private val dateTime = DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale("ru"))
    private val timeOnly = DateTimeFormatter.ofPattern("HH:mm", Locale("ru"))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        store = Store.get(this)
        ui = Ui(this)
        Asker.ensureChannel(this)
        SyncWorker.schedulePeriodic(this)
        // Screen time: runs always, reads only once usage access is granted.
        UsageWorker.schedule(this)
        // Health Connect: hourly, and once now while the app is on screen.
        HealthWorker.schedulePeriodic(this)
        HealthWorker.runNow(this)
        requestNotificationPermission()
        // After a force-stop the boot receiver does not run; opening the app brings the bot back.
        BotService.start(this)

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(24))
            // The container takes focus before its buttons, so the scroll view
            // does not jump down to the first button when a tab is drawn.
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        training = TrainingTab(this, ui, settings, store, content, clear = { clearContent(Tab.TRAINING) }, visible = { tab == Tab.TRAINING })
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(ui.p.surface)
            setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6))
        }
        Tab.values().forEach { item ->
            val navItem = ui.NavItem(item.icon, item.label) { detail = null; accountDetail = null; appsScreen = false; show(item) }
            navItems[item] = navItem
            nav.addView(navItem.view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ui.p.bg)
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(ui.divider())
            addView(nav)
        }
        // Android 15 draws apps edge to edge: without this the status bar
        // covers the top of the screen and the gesture bar the tabs.
        actionBar?.hide()
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, 0)
                nav.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6) + bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        window.setBackgroundDrawable(ColorDrawable(ui.p.bg))
        setContentView(root)
        styleSystemBars()

        thread {
            // Picks up notifications stored by an older version or captured
            // before a parser change.
            Ledger.reparse(this)
            // An open stay's lift sensor, lost when the process was restarted.
            Places.rearm(this)
            runOnUiThread { show(tab) }
        }
        handleIntent(intent)
    }

    /** Dark icons on the light theme, light ones on the dark. */
    @Suppress("DEPRECATION")
    private fun styleSystemBars() {
        window.statusBarColor = ui.p.bg
        window.navigationBarColor = ui.p.surface
        if (Build.VERSION.SDK_INT >= 30) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (ui.dark) 0 else light, light)
        } else if (!ui.dark) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        show(tab)
        training.resume()
    }

    /** The microphone never outlives the screen (spec, "Counting repetitions by exhale"). */
    override fun onPause() {
        training.pause()
        super.onPause()
    }

    /** Back closes an opened report line, then returns to the report, then leaves. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            tab == Tab.REPORT && (detail != null || accountDetail != null) -> closeDetail()
            tab == Tab.SETTINGS && appsScreen -> { appsScreen = false; show(Tab.SETTINGS) }
            tab != Tab.REPORT -> { detail = null; show(Tab.REPORT) }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun handleIntent(intent: Intent?) {
        val txId = intent?.getStringExtra(Asker.EXTRA_TX) ?: return
        thread { store.transaction(txId)?.let { tx -> runOnUiThread { editDialog(tx) } } }
    }

    private fun show(target: Tab) {
        if (target != Tab.TRAINING) training.hide()
        tab = target
        navItems.forEach { (item, nav) -> nav.select(item == target) }
        thread {
            val pending = store.pendingTransactions().size
            runOnUiThread { navItems[Tab.PENDING]?.count(pending) }
        }
        when (target) {
            Tab.REPORT -> {
                // Opening the report tab (or coming back to the app on it) is a view of what it shows.
                viewed(detail?.let(Views::of) ?: if (accountDetail != null) ViewKind.APP_ACCOUNT else ViewKind.APP_REPORT)
                showReport()
            }
            Tab.PENDING -> showPending()
            Tab.OPERATIONS -> showOperations()
            Tab.TRAINING -> training.show()
            Tab.SETTINGS -> if (appsScreen) showApps() else showSettings()
        }
    }

    // --- report ------------------------------------------------------------

    private fun showReport() {
        accountDetail?.let { showAccount(it); return }
        detail?.let { showDetail(it); return }
        thread {
            val today = LocalDate.now(zone)
            val range = Periods.of(period.kind, today)
            val report = Report.build(
                store.transactions(millis(range.from), millis(range.toExclusive)),
                store.transactions(millis(range.previousFrom), millis(range.previousTo)),
                range.from, range.toExclusive, zone,
            )
            val elapsedDays = range.elapsedDays(today)
            val budgets = store.budgets()
            val progress = Report.budgetProgress(report, budgets, today)
            store.categories()
            // Balances (stage 5a2): the full node's days, a fresher notification on top.
            val accounts = store.accounts()
            val recent = store.transactions(millis(today.minusDays(200)), millis(today.plusDays(1)))
            val balances = Balances.now(accounts, recent, zone)
            val summary = Balances.summary(balances, recent, today, zone)
            val untracked = if (period == Period.LAST_MONTH) {
                Balances.untracked(accounts, YearMonth.from(range.from), report.receivedMinor, report.cashbackMinor, report.spentMinor)
            } else null
            // Meals since yesterday morning: today's and last night's (stage 6).
            val meals = store.meals(millis(today.minusDays(1)), millis(today.plusDays(1)))
            runOnUiThread {
                if (tab == Tab.REPORT) {
                    renderReport(report, elapsedDays, progress, budgets, today)
                    addAccountsCard(balances, summary, untracked, today)
                    addMealsCard(meals, today)
                }
            }
        }
    }

    private fun renderReport(report: SpendingReport, elapsedDays: Int, progress: List<BudgetProgress>, budgets: List<Budget>, today: LocalDate) {
        clearContent(Tab.REPORT to period)
        content.addView(ui.screenTitle("Отчёт", today.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", russian)).replaceFirstChar { it.uppercase(russian) }))
        content.addView(ui.segmented(Period.values().map { it.label }, period.ordinal) { period = Period.values()[it]; showReport() })

        // The headline: spent in the period, against the previous one.
        val white = 0xFFFFFFFF.toInt()
        val soft = 0xCCFFFFFF.toInt()
        val hero = ui.heroCard()
        hero.addView(ui.text("Потрачено с ${report.from.format(DateTimeFormatter.ofPattern("d MMMM", russian))}", 14f, soft))
        hero.addView(ui.amount(Report.money(report.spentMinor), 38f, white).apply { setPadding(0, ui.dp(2), 0, ui.dp(4)) })
        if (report.previousSpentMinor > 0) {
            val change = (report.spentMinor - report.previousSpentMinor) * 100 / report.previousSpentMinor
            val sign = if (change > 0) "+" else ""
            hero.addView(ui.text("$sign$change% к прошлому периоду · ${Report.money(report.previousSpentMinor)}", 13f, white, Weight.MEDIUM).apply {
                setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4))
                background = ui.rounded(0x26FFFFFF, 99f)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
        }
        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(16), 0, 0) }
        fun stat(label: String, value: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(ui.text(label, 12f, soft))
            addView(ui.amount(value, 16f, white, Weight.MEDIUM))
        }
        stats.addView(stat("В среднем в день", Report.money(report.spentMinor / elapsedDays.coerceAtLeast(1))), ui.weighted())
        stats.addView(stat("Поступления", Report.money(report.receivedMinor)), ui.weighted())
        if (report.cashbackMinor > 0) stats.addView(stat("Кешбэк", Report.money(report.cashbackMinor)), ui.weighted())
        hero.addView(stats)
        if (report.cashbackMinor > 0) {
            hero.addView(ui.text("С учётом кешбэка потрачено ${Report.money(report.spentMinor - report.cashbackMinor)}", 12f, soft).apply { setPadding(0, ui.dp(10), 0, 0) })
        }
        content.addView(hero)
        heroView = hero

        if (report.pendingCount > 0) {
            content.addView(ui.card(color = ui.p.warningSoft).apply {
                addView(ui.row(
                    ui.avatar(null, ""),
                    "Уточнить ${report.pendingCount} ${plural(report.pendingCount, "операцию", "операции", "операций")}",
                    "Без категории они попадают в «Не уточнено»",
                    trailing = "→",
                    trailingColor = ui.p.warning,
                ) { show(Tab.PENDING) })
            })
        }

        if (period != Period.WEEK) {
            val month = YearMonth.from(report.from)
            val limits = ui.card()
            limits.addView(ui.cardTitle("Лимиты", if (progress.isEmpty()) null else "+ Ещё") { budgetDialog(null, month, budgets) })
            progress.forEachIndexed { index, item ->
                if (index > 0) limits.addView(ui.divider().apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, ui.dp(4), 0, ui.dp(4)) })
                val over = item.leftMinor < 0
                val color = when {
                    over || item.percent >= 100 -> ui.p.negative
                    item.percent >= 80 -> ui.p.warning
                    else -> ui.p.positive
                }
                val left = if (!over) {
                    "осталось ${Report.money(item.leftMinor)}" + if (item.daysLeft > 0) " на ${item.daysLeft} дн." else ""
                } else {
                    "сверх лимита ${Report.money(-item.leftMinor)}"
                }
                limits.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, ui.dp(8), 0, ui.dp(8))
                    background = ui.ripple(null, 12f)
                    setOnClickListener { openDetail(Report.Slice.OfCategory(item.categoryId)) }
                    val label = book.label(item.categoryId)
                    addView(LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        addView(ui.avatar(item.categoryId, label, 32).apply { textSize = 15f })
                        addView(ui.text(label, 15f, weight = Weight.MEDIUM), ui.weighted())
                        addView(ui.amount("${Report.money(item.spentMinor)} / ${Report.money(item.limitMinor)}", 13f, ui.p.muted, Weight.REGULAR))
                    })
                    addView(ui.progress(item.percent / 100f, color))
                    addView(ui.text("${item.percent}% · $left", 12f, if (over) ui.p.negative else ui.p.muted).apply { setPadding(0, ui.dp(6), 0, 0) })
                })
            }
            if (progress.isEmpty()) {
                limits.addView(ui.muted("Лимит на категорию показывает, сколько осталось до конца месяца.", 14f).apply { setPadding(0, 0, 0, ui.dp(4)) })
                limits.addView(ui.tonalButton("+ Задать лимит на категорию") { budgetDialog(null, month, budgets) })
            }
            content.addView(limits)
        }
        if (report.operationCount == 0) {
            content.addView(ui.empty("🌱", "За этот период операций нет", "Они появятся, когда банк пришлёт уведомление о покупке."))
            return
        }

        val categories = ui.card()
        categories.addView(ui.cardTitle("По категориям"))
        report.byCategory.forEach { item ->
            val share = if (report.spentMinor > 0) item.amountMinor.toFloat() / report.spentMinor else 0f
            val label = book.label(item.category)
            categories.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, ui.dp(2), 0, ui.dp(8))
                background = ui.ripple(null, 12f)
                setOnClickListener { openDetail(Report.Slice.OfCategory(item.category)) }
                addView(ui.row(
                    ui.avatar(item.category, label),
                    label,
                    "${item.count} ${plural(item.count, "операция", "операции", "операций")}",
                    trailing = Report.money(item.amountMinor),
                    trailingSub = "${(share * 100).toInt()}%",
                ).apply { setPadding(0, ui.dp(6), 0, 0) })
                addView(ui.progress(share, CategoryStyle.color(item.category, ui.p), 5).apply {
                    (layoutParams as LinearLayout.LayoutParams).marginStart = ui.dp(54)
                })
            })
        }
        content.addView(categories)

        if (report.topMerchants.isNotEmpty()) {
            val merchants = ui.card()
            merchants.addView(ui.cardTitle("Где больше всего"))
            report.topMerchants.forEachIndexed { index, item ->
                if (index > 0) merchants.addView(ui.divider(54))
                merchants.addView(ui.row(
                    ui.letter("${index + 1}"),
                    item.merchant,
                    "${item.count} ${plural(item.count, "раз", "раза", "раз")}",
                    trailing = Report.money(item.amountMinor),
                ) { openDetail(Report.Slice.OfMerchant(item.merchant)) })
            }
            content.addView(merchants)
        }

        val days = ui.card()
        days.addView(ui.cardTitle("По дням"))
        days.addView(DayChart(this, ui, report.byDay, today) { openDetail(Report.Slice.OfDay(it)) }, ui.matchWrap(top = 4, bottom = 4))
        report.byDay.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.let { (day, amount) ->
            days.addView(ui.muted(
                "Больше всего — ${day.format(DateTimeFormatter.ofPattern("d MMMM", russian))}: ${Report.money(amount)}\nНажмите на столбик, чтобы увидеть операции дня."
            ).apply { setPadding(0, ui.dp(8), 0, ui.dp(2)) })
        }
        content.addView(days)

        if (report.otherCurrencyCount > 0) {
            content.addView(ui.muted("Ещё ${report.otherCurrencyCount} операций в другой валюте не входят в сумму.").apply { setPadding(ui.dp(4), 0, ui.dp(4), 0) })
        }
    }

    private fun millis(day: LocalDate): Long = day.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun plural(n: Int, one: String, few: String, many: String): String {
        val mod100 = n % 100
        val mod10 = n % 10
        return when {
            mod100 in 11..14 -> many
            mod10 == 1 -> one
            mod10 in 2..4 -> few
            else -> many
        }
    }

    // --- a report line opened up -----------------------------------------------

    private fun openDetail(slice: Report.Slice) {
        detail = slice
        viewed(Views.of(slice))
        showReport()
    }

    /** A view (stage 6 §4): only its kind and the time, written off the UI thread. */
    private fun viewed(kind: ViewKind) {
        thread { Views.record(store, kind) }
    }

    private fun closeDetail() {
        detail = null
        accountDetail = null
        showReport()
    }

    // --- accounts and balances (stage 5a2) ------------------------------------------

    /** "сегодня", "вчера", "на 25 нояб." */
    private fun balanceWhen(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "сегодня"
        today.minusDays(1) -> "вчера"
        else -> "на " + date.format(DateTimeFormatter.ofPattern("d MMM", russian))
    }

    private fun addAccountsCard(balances: List<BalanceNow>, summary: String?, untracked: Long?, today: LocalDate) {
        if (balances.isEmpty()) return
        val card = ui.card()
        card.addView(ui.cardTitle("Счета"))
        summary?.let { card.addView(ui.text(it, 14f, weight = Weight.MEDIUM).apply { setPadding(0, 0, 0, ui.dp(6)) }) }
        // Own money first, biggest first; credit cards last.
        val ordered = balances.sortedWith(compareBy<BalanceNow> { !Balances.isOwnMoney(it.account) }.thenByDescending { it.minor })
        ordered.forEachIndexed { index, balance ->
            if (index > 0) card.addView(ui.divider(54))
            val account = balance.account
            val subtitle = listOfNotNull(
                "доступно по кредитке".takeIf { account.isCredit },
                balanceWhen(balance.date, today),
                "примерно".takeIf { !balance.exact },
            ).joinToString(" · ")
            card.addView(ui.row(
                ui.bankAvatar(account.bank),
                account.label,
                subtitle,
                trailing = (if (balance.exact) "" else "≈ ") + Report.money(balance.minor, account.balanceCurrency),
                trailingColor = if (account.isCredit) ui.p.muted else ui.p.text,
            ) { openAccount(account.id) })
        }
        if (untracked != null) {
            card.addView(ui.divider().apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, ui.dp(8), 0, ui.dp(8)) })
            val text = if (kotlin.math.abs(untracked) < 1_000_00) {
                "Остатки за месяц сходятся с операциями."
            } else {
                val way = if (untracked < 0) "ушло" else "пришло"
                "За месяц $way ${Report.money(kotlin.math.abs(untracked))} мимо учтённых операций: остатки изменились иначе, чем по поступлениям и расходам."
            }
            card.addView(ui.muted(text, 13f))
        }
        val at = heroView?.let { content.indexOfChild(it) }?.takeIf { it >= 0 }?.plus(1) ?: content.childCount
        content.addView(card, at)
    }

    // --- meals (stage 6) ---------------------------------------------------------------

    /** «Еда»: the «Поел» button and today's and yesterday's meals; a meal opens its editor. Goes right under the headline. */
    private fun addMealsCard(meals: List<Meal>, today: LocalDate) {
        val card = ui.card()
        card.addView(ui.cardTitle("Еда"))
        card.addView(ui.primaryButton("Поел") {
            thread {
                val now = System.currentTimeMillis()
                store.saveMeal(Meal.new("", now, zone, now))
                SyncWorker.kickIfConfigured(this)
                runOnUiThread {
                    Toast.makeText(this, "Записал. Что ели — можно дописать", Toast.LENGTH_SHORT).show()
                    show(Tab.REPORT)
                }
            }
        })
        meals.forEach { meal ->
            val at = Instant.ofEpochMilli(meal.eatenAtMillis).atZone(zone)
            val day = if (at.toLocalDate() == today) "" else "вчера, "
            card.addView(ui.divider(54))
            card.addView(ui.row(
                ui.letter(meal.kind.label.take(1).uppercase(russian)),
                meal.description.ifBlank { "без описания" },
                "${meal.kind.label} · $day${at.format(timeOnly)}",
            ) { mealDialog(meal) })
        }
        val at = heroView?.let { content.indexOfChild(it) }?.takeIf { it >= 0 }?.plus(1) ?: content.childCount
        content.addView(card, at)
    }

    /** Edits a meal: text, time eaten (same day) and kind; or deletes it. Stamped now, so it wins (ADR-0002). */
    private fun mealDialog(meal: Meal) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        val eaten = Instant.ofEpochMilli(meal.eatenAtMillis).atZone(zone)
        val text = EditText(this).apply {
            hint = "Что ели"
            setText(meal.description)
        }
        val time = EditText(this).apply {
            hint = "Время, например 13:30"
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
            setText(eaten.format(timeOnly))
        }
        val kinds = MealKind.values()
        val kind = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, kinds.map { it.label })
            setSelection(kinds.indexOf(meal.kind))
        }
        listOf(text, time, kind).forEach(form::addView)
        val shown = AlertDialog.Builder(this)
            .setTitle("Еда")
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .setNeutralButton("Удалить") { _, _ ->
                thread { store.editMeal(meal.copy(deleted = true)); SyncWorker.kickIfConfigured(this); runOnUiThread { show(tab) } }
            }
            .show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val parsed = runCatching { java.time.LocalTime.parse(time.text.toString().trim().replace('.', ':').padStart(5, '0')) }.getOrNull()
            if (parsed == null) {
                time.error = "Время как 13:30"
                return@setOnClickListener
            }
            val newEaten = eaten.with(parsed).withSecond(0).withNano(0)
            val newKind = kinds[kind.selectedItemPosition].let { chosen ->
                // A new time changes the kind unless the owner picked another one here.
                if (chosen == meal.kind && newEaten.toLocalTime() != eaten.toLocalTime()) MealKind.at(newEaten.toLocalTime()) else chosen
            }
            val edited = meal.copy(
                description = text.text.toString(),
                eatenAtMillis = if (parsed == eaten.toLocalTime().withSecond(0).withNano(0)) meal.eatenAtMillis else newEaten.toInstant().toEpochMilli(),
                kind = newKind,
            )
            if (edited != meal) {
                thread { store.editMeal(edited); SyncWorker.kickIfConfigured(this); runOnUiThread { show(tab) } }
            }
            shown.dismiss()
        }
    }

    private fun openAccount(id: String) {
        accountDetail = id
        viewed(ViewKind.APP_ACCOUNT)
        showReport()
    }

    private fun showAccount(id: String) {
        thread {
            val today = LocalDate.now(zone)
            val range = Periods.of(period.kind, today)
            val accounts = store.accounts()
            val account = accounts.firstOrNull { it.id == id }
            val recent = store.transactions(millis(today.minusDays(200)), millis(today.plusDays(1)))
            val now = account?.let { a -> Balances.now(listOf(a), recent, zone).firstOrNull() }
            val operations = store.transactions(millis(range.from), millis(range.toExclusive))
                .filter { it.state != TxState.DELETED && Balances.accountFor(it, accounts)?.id == id }
                .sortedByDescending { it.occurredAtMillis }
            val labels = accounts.associate { it.id to it.label }
            store.categories()
            runOnUiThread {
                if (tab == Tab.REPORT && accountDetail == id) renderAccount(account, now, operations, range, today, labels)
            }
        }
    }

    private fun renderAccount(account: Account?, now: BalanceNow?, operations: List<Tx>, range: PeriodRange, today: LocalDate, labels: Map<String, String>) {
        clearContent("account:${account?.id}")
        accountLabels = labels
        content.addView(ui.backBar("Отчёт") { closeDetail() })
        if (account == null) {
            content.addView(ui.empty("🏦", "Счёт не найден", "Он мог исчезнуть после синхронизации."))
            return
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(16))
            addView(ui.bankAvatar(account.bank, 56))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.text(account.label, 22f, weight = Weight.BOLD))
                addView(ui.muted(account.product, 14f))
            }, ui.weighted())
        })

        val card = ui.card()
        card.addView(ui.muted(if (account.isCredit) "Доступно по кредитке" else "Остаток", 14f))
        if (now == null) {
            card.addView(ui.text("Пока неизвестен", 22f, weight = Weight.BOLD).apply { setPadding(0, ui.dp(2), 0, ui.dp(6)) })
            card.addView(ui.muted("Остаток появится после выписки этого счёта или уведомления банка с суммой «Доступно».", 13f))
        } else {
            card.addView(ui.amount((if (now.exact) "" else "≈ ") + Report.money(now.minor, account.balanceCurrency), 32f).apply { setPadding(0, ui.dp(2), 0, ui.dp(6)) })
            val how = when {
                now.fromPhone -> "по уведомлению банка"
                now.exact -> "по выписке"
                else -> "примерно: последний точный остаток плюс операции после него"
            }
            card.addView(ui.muted("${balanceWhen(now.date, today).replaceFirstChar { it.uppercase(russian) }} · $how", 13f))
        }
        if (account.isCredit) {
            card.addView(ui.muted("Это остаток лимита банка, а не ваши деньги; в «На счетах» он не входит. Долг появится, когда загрузите кредитные обязательства.", 13f).apply { setPadding(0, ui.dp(8), 0, 0) })
        }
        content.addView(card)

        // The balance over the period, or the last 60 days when the period has too few.
        val inPeriod = account.balanceDays.filter { it.date >= range.from.toString() && it.date < range.toExclusive.toString() }
        val (title, days) = if (inPeriod.size >= 2) "Остаток по дням" to inPeriod else "Остаток за 60 дней" to account.balanceDays.takeLast(60)
        if (days.size >= 2) {
            content.addView(ui.card().apply {
                addView(ui.cardTitle(title))
                addView(BalanceChart(this@MainActivity, ui, days) { Report.money((it + 50) / 100 * 100, account.balanceCurrency) }, ui.matchWrap(top = 4, bottom = 4))
                val first = LocalDate.parse(days.first().date).format(DateTimeFormatter.ofPattern("d MMM", russian))
                val last = LocalDate.parse(days.last().date).format(DateTimeFormatter.ofPattern("d MMM", russian))
                addView(ui.muted("$first — $last" + if (days.any { !it.exact }) " · пунктир — примерная оценка" else "", 12f).apply { setPadding(0, ui.dp(6), 0, 0) })
            })
        }

        val inflow = operations.filter { it.direction == Direction.INFLOW && it.currency == account.balanceCurrency }.sumOf { it.amountMinor }
        val outflow = operations.filter { it.direction == Direction.OUTFLOW && it.currency == account.balanceCurrency }.sumOf { it.amountMinor }
        content.addView(ui.card().apply {
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                fun stat(label: String, value: String, color: Int) = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(ui.muted(label, 12f))
                    addView(ui.amount(value, 16f, color, Weight.MEDIUM))
                }
                addView(stat("Пришло за период", "+" + Report.money(inflow, account.balanceCurrency), ui.p.positive), ui.weighted())
                addView(stat("Ушло за период", "−" + Report.money(outflow, account.balanceCurrency), ui.p.text), ui.weighted())
            })
        })

        if (operations.isEmpty()) {
            content.addView(ui.empty("🗂️", "Операций за период нет", "Здесь видны операции из уведомлений и выписок этого счёта."))
            return
        }
        content.addView(ui.sectionLabel("Операции · нажмите, чтобы сменить категорию"))
        val list = ui.card(paddingDp = 14)
        operations.forEachIndexed { index, tx ->
            if (index > 0) list.addView(ui.divider(54))
            list.addView(operationRow(tx, withDate = true) { pickCategory(tx) })
        }
        content.addView(list)
    }

    private fun showDetail(slice: Report.Slice) {
        thread {
            val today = LocalDate.now(zone)
            val range = Periods.of(period.kind, today)
            val items = store.transactions(millis(range.from), millis(range.toExclusive))
            val operations = Report.slice(items, slice, zone)
            val total = Report.spending(items).sumOf { it.amountMinor }
            val labels = store.accounts().associate { it.id to it.label }
            val budgets = store.budgets()
            store.categories()
            runOnUiThread {
                if (tab == Tab.REPORT && detail == slice) renderDetail(slice, operations, total, range, today, budgets, labels)
            }
        }
    }

    private fun renderDetail(
        slice: Report.Slice,
        operations: List<Tx>,
        periodTotal: Long,
        range: PeriodRange,
        today: LocalDate,
        budgets: List<Budget>,
        labels: Map<String, String>,
    ) {
        clearContent(slice)
        accountLabels = labels
        content.addView(ui.backBar("Отчёт") { closeDetail() })

        val month = YearMonth.from(range.from)
        val periodText = when (period) {
            Period.WEEK -> "Неделя с ${range.from.format(DateTimeFormatter.ofPattern("d MMMM", russian))}"
            else -> month.atDay(1).format(DateTimeFormatter.ofPattern("LLLL yyyy", russian)).replaceFirstChar { it.uppercase(russian) }
        }
        val (title, subtitle, leading) = when (slice) {
            is Report.Slice.OfCategory -> Triple(book.label(slice.id), periodText, ui.avatar(slice.id, book.label(slice.id), 56).apply { textSize = 24f })
            is Report.Slice.OfMerchant -> Triple(slice.merchant, periodText, ui.letter(slice.merchant.trim().take(1).uppercase(russian), 56).apply { textSize = 22f })
            is Report.Slice.OfDay -> Triple(friendlyDay(slice.day, today), slice.day.format(DateTimeFormatter.ofPattern("d MMMM yyyy, EEEE", russian)), null)
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(16))
            if (leading != null) addView(leading)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.text(title, 24f, weight = Weight.BOLD))
                addView(ui.muted(subtitle, 14f))
            }, ui.weighted())
        })

        // The figures for this line.
        val sum = operations.sumOf { it.amountMinor }
        val summary = ui.card()
        summary.addView(ui.muted("Потрачено", 14f))
        summary.addView(ui.amount(Report.money(sum), 32f).apply { setPadding(0, ui.dp(2), 0, ui.dp(10)) })
        summary.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            fun stat(label: String, value: String) = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(ui.muted(label, 12f))
                addView(ui.amount(value, 15f, weight = Weight.MEDIUM))
            }
            addView(stat("Операций", operations.size.toString()), ui.weighted())
            addView(stat("Средний чек", Report.money(if (operations.isEmpty()) 0 else (sum / operations.size + 50) / 100 * 100)), ui.weighted())
            addView(stat("Доля расходов", "${if (periodTotal > 0) sum * 100 / periodTotal else 0}%"), ui.weighted())
        })
        // A category with a limit this month shows how it stands.
        val categoryId = (slice as? Report.Slice.OfCategory)?.id
        val limit = categoryId?.takeIf { period != Period.WEEK }?.let { Budgets.limitsFor(month, budgets)[it] }
        if (limit != null && limit > 0) {
            val percent = (sum * 100 / limit).toInt()
            val color = when {
                percent >= 100 -> ui.p.negative
                percent >= 80 -> ui.p.warning
                else -> ui.p.positive
            }
            summary.addView(ui.divider().apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, ui.dp(14), 0, ui.dp(10)) })
            summary.addView(ui.text("Лимит ${Report.money(limit)} · $percent%", 14f, weight = Weight.MEDIUM))
            summary.addView(ui.progress(percent / 100f, color))
            summary.addView(ui.muted(
                if (sum <= limit) "осталось ${Report.money(limit - sum)}" else "сверх лимита ${Report.money(sum - limit)}",
                12f,
            ).apply { setPadding(0, ui.dp(6), 0, 0) })
        }
        content.addView(summary)

        // Actions for the line itself.
        val category = book.byId(categoryId)
        when {
            slice is Report.Slice.OfCategory && slice.id == null && operations.isNotEmpty() ->
                content.addView(ui.primaryButton("Уточнить ${operations.size} ${plural(operations.size, "операцию", "операции", "операций")}") { detail = null; show(Tab.PENDING) })
            category != null -> content.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                if (category.direction == CategoryDirection.OUTFLOW) {
                    addView(ui.tonalButton(if (limit != null && limit > 0) "Изменить лимит" else "+ Лимит") {
                        budgetDialog(category.id, month, budgets)
                    }, ui.weighted(end = 6))
                }
                addView(ui.tonalButton("Настроить") { categoryDialog(category, budgets) }, ui.weighted(start = 6))
            })
        }

        if (slice !is Report.Slice.OfDay && operations.isNotEmpty()) {
            val perDay = operations.groupBy { it.day(zone) }.mapValues { (_, items) -> items.sumOf { it.amountMinor } }
            val days = generateSequence(range.from) { it.plusDays(1) }.takeWhile { it.isBefore(range.toExclusive) }.map { it to (perDay[it] ?: 0L) }.toList()
            content.addView(ui.card().apply {
                addView(ui.cardTitle("По дням"))
                addView(DayChart(this@MainActivity, ui, days, today), ui.matchWrap(top = 4, bottom = 8))
            })
        }

        if (operations.isEmpty()) {
            content.addView(ui.empty("🗂️", "Здесь пусто", "За этот период таких расходов нет."))
            return
        }
        content.addView(ui.sectionLabel("Операции · нажмите, чтобы сменить категорию"))
        // One card; the date is in each row, except for a single day.
        val card = ui.card(paddingDp = 14)
        operations.forEachIndexed { index, tx ->
            if (index > 0) card.addView(ui.divider(54))
            card.addView(operationRow(tx, withDate = slice !is Report.Slice.OfDay) { pickCategory(tx) })
        }
        content.addView(card)
    }

    /** A quick change of category; the full form is one tap further. */
    private fun pickCategory(tx: Tx) {
        val options = book.offered(tx.direction) + listOfNotNull(book.byId(Categories.OWN_TRANSFER))
        val labels = options.map { "${CategoryStyle.icon(it.id, it.label)}   ${it.label}" + if (it.id == tx.category) "   ✓" else "" }
        AlertDialog.Builder(this)
            .setTitle("${tx.merchant.ifBlank { "Операция" }} · ${Report.money(tx.amountMinor, tx.currency)}")
            .setItems(labels.toTypedArray()) { _, which ->
                val chosen = options[which]
                if (chosen.id == tx.category) return@setItems
                thread {
                    Ledger.edit(this, tx.copy(category = chosen.id, state = TxState.ANSWERED))
                    runOnUiThread {
                        Toast.makeText(this, "Теперь: ${chosen.label}", Toast.LENGTH_SHORT).show()
                        show(tab)
                    }
                }
            }
            .setNeutralButton("Подробнее…") { _, _ -> editDialog(tx) }
            .setNegativeButton("Отмена", null)
            .show()
    }

    // --- pending -----------------------------------------------------------

    private fun showPending() {
        thread {
            val pending = store.pendingTransactions()
            val suggestions = pending.associate { it.id to Ledger.suggestions(store, it) }
            val labels = store.accounts().associate { it.id to it.label }
            runOnUiThread {
                if (tab != Tab.PENDING) return@runOnUiThread
                clearContent(Tab.PENDING)
                accountLabels = labels
                content.addView(ui.screenTitle("Уточнить", "На что потрачено?"))
                if (pending.isEmpty()) {
                    content.addView(ui.empty("✅", "Всё уточнено", "Новые операции без категории появятся здесь."))
                    return@runOnUiThread
                }
                pending.forEach { tx ->
                    val card = ui.card()
                    card.addView(operationRow(tx, withDate = true, inPending = true))
                    fun answer(category: String) {
                        expandedPending -= tx.id
                        thread { Ledger.answer(this@MainActivity, tx.id, category, null); runOnUiThread { show(Tab.PENDING) } }
                    }
                    val suggested = suggestions[tx.id].orEmpty()
                    // Every category, opened in place: one tap answers.
                    val others = (book.offered(tx.direction) + listOfNotNull(book.byId(Categories.OWN_TRANSFER)))
                        .filter { it.id !in suggested }
                    val all = ui.chipFlow(
                        others.map { category ->
                            ui.chip("${CategoryStyle.icon(category.id, category.label)}  ${category.label}", outlined = true) { answer(category.id) }
                        } + ui.chip("Подробнее…", outlined = true) { editDialog(tx) }
                    ).apply { visibility = if (tx.id in expandedPending) View.VISIBLE else View.GONE }
                    lateinit var toggle: android.widget.TextView
                    toggle = ui.chip(if (tx.id in expandedPending) "Свернуть ▴" else "Все категории ▾", outlined = true) {
                        val open = tx.id !in expandedPending
                        if (open) expandedPending += tx.id else expandedPending -= tx.id
                        all.visibility = if (open) View.VISIBLE else View.GONE
                        toggle.text = if (open) "Свернуть ▴" else "Все категории ▾"
                    }
                    val chips = suggested.map { category ->
                        ui.chip("${CategoryStyle.icon(category, book.label(category))}  ${book.label(category)}") { answer(category) }
                    } + toggle
                    card.addView(ui.chipFlow(chips))
                    card.addView(all)
                    content.addView(card)
                }
            }
        }
    }

    // --- operations --------------------------------------------------------

    /**
     * The day feed: newest day first; within a day, operations with a time
     * first, then those from a statement, which have none (stage 5a).
     */
    private fun showOperations() {
        thread {
            val items = store.recentTransactions(300)
            val labels = store.accounts().associate { it.id to it.label }
            runOnUiThread {
                if (tab != Tab.OPERATIONS) return@runOnUiThread
                clearContent(Tab.OPERATIONS)
                accountLabels = labels
                content.addView(ui.screenTitle("Операции"))
                content.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(ui.tonalButton("↻ Обновить") { refreshFromShade() }, ui.weighted(end = 6))
                    addView(ui.primaryButton("+ Расход вручную") { editDialog(null) }, ui.weighted(start = 6))
                })
                if (items.isEmpty()) {
                    content.addView(ui.empty("🧾", "Пока нет операций", "Они появятся, когда банк пришлёт уведомление. Наличные можно добавить вручную."))
                    return@runOnUiThread
                }
                val today = LocalDate.now(zone)
                items.groupBy { it.day(zone) }.toSortedMap(compareByDescending { it }).forEach { (day, ofDay) ->
                    val spent = ofDay.filter { it.currency == Report.BASE_CURRENCY && it.state != TxState.DELETED && Report.isSpending(it) }.sumOf { it.amountMinor }
                    content.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.BOTTOM
                        addView(ui.sectionLabel(friendlyDay(day, today)), ui.weighted())
                        if (spent > 0) addView(ui.sectionLabel("−${Report.money(spent)}").apply { fontFeatureSettings = "tnum" })
                    })
                    val card = ui.card(paddingDp = 14)
                    val (timed, untimed) = ofDay.partition { it.timeKnown }
                    var first = true
                    timed.sortedByDescending { it.occurredAtMillis }.forEach {
                        if (!first) card.addView(ui.divider(54))
                        card.addView(operationRow(it) { pickCategory(it) })
                        first = false
                    }
                    if (untimed.isNotEmpty()) {
                        card.addView(ui.text("Из выписки, без времени", 12f, ui.p.muted, Weight.MEDIUM).apply { setPadding(0, ui.dp(if (first) 6 else 12), 0, ui.dp(2)) })
                        untimed.forEachIndexed { index, tx ->
                            if (index > 0) card.addView(ui.divider(54))
                            card.addView(operationRow(tx) { pickCategory(tx) })
                        }
                    }
                    content.addView(card)
                }
            }
        }
    }

    private var accountLabels: Map<String, String> = emptyMap()

    /** "Сегодня", "Вчера", "25 ноября, среда"; another year adds the year. */
    private fun friendlyDay(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "Сегодня"
        today.minusDays(1) -> "Вчера"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMMM, EEEE" else "d MMMM yyyy", russian))
    }

    private fun operationRow(tx: Tx, withDate: Boolean = false, inPending: Boolean = false, onClick: (() -> Unit)? = null): View {
        val inflow = tx.direction == Direction.INFLOW
        val sign = if (inflow) "+" else "−"
        val label = book.label(tx.category)
        val time = when {
            !tx.timeKnown -> if (withDate) tx.day(zone).format(DateTimeFormatter.ofPattern("d MMM", russian)) else null
            withDate -> Instant.ofEpochMilli(tx.occurredAtMillis).atZone(zone).format(dateTime)
            else -> Instant.ofEpochMilli(tx.occurredAtMillis).atZone(zone).format(timeOnly)
        }
        // An operation from a statement, or a manual one with an account, shows the account.
        val account = tx.accountId?.takeIf { tx.source != TxSource.NOTIFICATION }?.let { accountLabels[it] }
        // "Не уточнено" shows once: as the badge, or not at all on the Уточнить tab.
        val shownLabel = label.takeIf { tx.category != null }
        val subtitle = listOfNotNull(shownLabel, time, account).joinToString(" · ") + if (tx.note.isNotBlank()) "\n${tx.note}" else ""
        val badges = buildList {
            if (tx.state == TxState.PENDING && !inPending) add(ui.badge("не уточнено", ui.p.warning))
            if (tx.transferPairId != null) add(ui.badge("пара найдена", ui.p.primary))
            if (tx.statementConfirmed) add(ui.badge("✓ выписка", ui.p.positive))
        }
        val color = when {
            tx.category == Categories.OWN_TRANSFER -> ui.p.muted
            inflow -> ui.p.positive
            else -> ui.p.text
        }
        return ui.row(
            ui.avatar(tx.category, label),
            tx.merchant.ifBlank { "—" },
            subtitle,
            trailing = "$sign${Report.money(tx.amountMinor, tx.currency)}",
            trailingColor = color,
            badges = badges,
        ) { (onClick ?: { editDialog(tx) })() }
    }

    /** Edits an operation, or creates a manual one when [existing] is null. */
    private fun editDialog(existing: Tx?, fromNotification: CapturedNotification? = null) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        val amount = EditText(this).apply {
            hint = "Сумма, ₸"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            existing?.let { setText(BigDecimal(it.amountMinor).movePointLeft(2).stripTrailingZeros().toPlainString()) }
        }
        val merchant = EditText(this).apply {
            hint = "Где / кому"
            setText(existing?.merchant ?: fromNotification?.title.orEmpty())
        }
        val inflow = CheckBox(this).apply {
            text = "Это поступление, а не расход"
            isChecked = existing?.direction == Direction.INFLOW
        }
        val own = CheckBox(this).apply {
            text = "Перевод между своими счетами"
            isChecked = existing?.category == Categories.OWN_TRANSFER
        }
        val spinner = Spinner(this)
        val categories = book
        var options = emptyList<Category>()
        fun bindOptions(selected: String?) {
            val direction = if (inflow.isChecked) Direction.INFLOW else Direction.OUTFLOW
            // A hidden category is not offered, but an operation that has one keeps it.
            val kept = categories.byId(selected)?.takeIf { it.hidden && it.direction.name == direction.name }
            options = categories.offered(direction) + listOfNotNull(kept)
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, options.map { it.label })
            val index = options.indexOfFirst { it.id == selected }
                .takeIf { it >= 0 } ?: options.indexOfFirst { it.id == Categories.OTHER }
            spinner.setSelection(if (index >= 0) index else options.lastIndex.coerceAtLeast(0))
        }
        bindOptions(existing?.category)
        spinner.isEnabled = !own.isChecked
        inflow.setOnCheckedChangeListener { _, _ -> bindOptions(null) }
        own.setOnCheckedChangeListener { _, checked -> spinner.isEnabled = !checked }
        val note = EditText(this).apply {
            hint = "На что именно (необязательно)"
            setText(existing?.note.orEmpty())
        }
        // Manual entry: an optional account from the synced ones; none means cash.
        val accounts = store.accounts().filter { it.isOwn }
        val accountSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Наличные / без счёта") + accounts.map { it.label })
            setSelection(accounts.indexOfFirst { it.id == existing?.accountId }.let { if (it >= 0) it + 1 else 0 })
        }
        val manual = existing == null || existing.source == TxSource.MANUAL
        fromNotification?.let { form.addView(ui.muted("${it.title}\n${it.body}")) }
        listOf(amount, merchant, inflow, own, spinner, note).forEach(form::addView)
        if (manual && fromNotification == null && accounts.isNotEmpty()) form.addView(accountSpinner)

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Новая операция" else "Операция")
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
        if (existing != null) {
            dialog.setNeutralButton("Это не операция") { _, _ ->
                thread { Ledger.edit(this, existing.copy(state = TxState.DELETED)); runOnUiThread { show(tab) } }
            }
        }
        val shown = dialog.show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val minor = parseMinor(amount.text.toString())
            if (minor == null) {
                amount.error = "Введите сумму"
                return@setOnClickListener
            }
            val direction = if (inflow.isChecked) Direction.INFLOW else Direction.OUTFLOW
            val category = if (own.isChecked) Categories.OWN_TRANSFER else options.getOrNull(spinner.selectedItemPosition)?.id
            val now = System.currentTimeMillis()
            val base = existing ?: Tx(
                id = fromNotification?.key ?: "manual-${UUID.randomUUID()}",
                notificationKey = fromNotification?.key,
                packageName = fromNotification?.packageName ?: "manual",
                occurredAtMillis = fromNotification?.postedAtMillis ?: now,
                amountMinor = minor,
                currency = Report.BASE_CURRENCY,
                direction = direction,
                kind = Kind.PURCHASE,
                merchant = "",
                category = category,
                note = "",
                state = TxState.ANSWERED,
                updatedAtMillis = now,
            )
            val chosenAccount = if (manual && fromNotification == null) accounts.getOrNull(accountSpinner.selectedItemPosition - 1)?.id else base.accountId
            val updated = base.copy(
                amountMinor = minor,
                direction = direction,
                merchant = merchant.text.toString().trim(),
                category = category,
                note = note.text.toString().trim(),
                state = TxState.ANSWERED,
                accountId = chosenAccount,
            )
            thread { Ledger.edit(this, updated); runOnUiThread { show(tab) } }
            shown.dismiss()
        }
    }

    private fun parseMinor(raw: String): Long? = runCatching {
        val value = BigDecimal(raw.replace(" ", "").replace(" ", "").trim().replace(',', '.'))
        value.movePointRight(2).toLong().takeIf { it > 0 }
    }.getOrNull()

    // --- settings ----------------------------------------------------------

    private fun showSettings() {
        thread {
            val unsyncedNotifications = store.unsyncedNotificationCount()
            val unsyncedTransactions = store.unsyncedTransactionCount()
            val unsyncedOther = store.unsyncedOtherCount()
            val summaries = store.summaryStats()
            val seen = store.seenPackages()
            val recent = store.recentNotifications(20)
            val budgets = store.budgets()
            val paired = settings.deviceKey != null
            // Right after usage access is granted, the first read happens here.
            UsageCollector.collectQuietly(this)
            store.categories()
            val appGroups = store.appGroups()
            runOnUiThread {
                if (tab != Tab.SETTINGS || appsScreen) return@runOnUiThread
                renderSettings(unsyncedNotifications, unsyncedTransactions, unsyncedOther, summaries, seen, recent, budgets, paired, appGroups)
            }
        }
    }

    private fun renderSettings(
        unsyncedNotifications: Long,
        unsyncedTransactions: Long,
        unsyncedOther: Long,
        summaries: Pair<Long, String?>,
        seen: List<SeenPackage>,
        recent: List<CapturedNotification>,
        budgets: List<Budget>,
        paired: Boolean,
        appGroups: AppGroupBook,
    ) {
        clearContent(Tab.SETTINGS)
        val listening = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        val canPost = NotificationManagerCompat.from(this).areNotificationsEnabled()
        val battery = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

        content.addView(ui.screenTitle("Настройки"))
        content.addView(ui.sectionLabel("Состояние"))
        val state = ui.card()
        state.addView(ui.statusRow(listening, if (listening) "Читаю уведомления банков" else "Нет доступа к уведомлениям"))
        state.addView(ui.statusRow(canPost, if (canPost) "Могу спрашивать «на что потрачено»" else "Уведомления от LifeOps запрещены"))
        state.addView(ui.statusRow(battery, if (battery) "Батарея не усыпляет приложение" else "Батарея может усыплять приложение"))
        val usage = UsageCollector.hasAccess(this)
        state.addView(ui.statusRow(
            usage,
            if (usage) {
                "Считаю экранное время" + (UsageCollector.lastRead(this)?.let { (at, count) ->
                    ", последнее чтение ${dateTime.format(Instant.ofEpochMilli(at).atZone(zone))}: записей $count"
                } ?: "")
            } else {
                "Нет доступа к истории использования (экранное время)"
            },
        ))
        state.addView(ui.statusRow(
            paired,
            if (paired) "Подключён к компьютеру (ключ устройства в Android Keystore)" else "Не подключён к компьютеру: phone-sync.ps1 -Pair",
        ))
        state.addView(ui.divider().apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, ui.dp(8), 0, ui.dp(8)) })
        state.addView(ui.muted(buildString {
            appendLine("Не отправлено на компьютер: уведомлений $unsyncedNotifications, операций $unsyncedTransactions, категорий, групп приложений, лимитов и правил $unsyncedOther")
            appendLine(
                summaries.second?.let { "Сводки с компьютера: ${summaries.first} дн., последняя за ${dayLabel(it)}" }
                    ?: "Сводки с компьютера: пока нет"
            )
            append("Последняя синхронизация: ${settings.lastSyncStatus}")
        }))
        if (!listening) state.addView(ui.tonalButton("Дать доступ к уведомлениям") {
            startActivity(Intent(AndroidSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        })
        if (!canPost) state.addView(ui.tonalButton("Разрешить уведомления LifeOps") {
            startActivity(Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(AndroidSettings.EXTRA_APP_PACKAGE, packageName))
        })
        if (!battery) state.addView(ui.tonalButton("Не ограничивать батарею") { requestBatteryExemption() })
        if (!usage) {
            state.addView(ui.muted("Экранное время: какие приложения открыты и сколько, разблокировки. Только время, без содержимого.", 13f))
            state.addView(ui.tonalButton("Дать доступ к истории использования") {
                startActivity(UsageCollector.accessSettingsIntent())
            })
        }
        content.addView(state)

        content.addView(ui.card().apply {
            addView(ui.switchRow("Спрашивать «на что потрачено» после покупки", settings.askEnabled) { settings.askEnabled = it })
        })

        renderBot()

        renderHealth()

        content.addView(ui.sectionLabel("Цели тренировок"))
        content.addView(training.goalsCard())

        content.addView(ui.sectionLabel(WaterTexts.TITLE))
        content.addView(training.waterCard())

        // NFC places (ticket 11): tags, places and actions on their own screen.
        content.addView(ui.sectionLabel("Метки"))
        content.addView(ui.card().apply {
            addView(ui.muted("NFC-метки дома: кухня, рабочий стол, кровать, прихожая и действия вроде «проветрил».", 14f))
            addView(ui.tonalButton("Метки") { startActivity(Intent(this@MainActivity, TagsActivity::class.java)) })
        })

        renderCategories(budgets)

        renderAppGroups(appGroups)

        content.addView(ui.sectionLabel("Синхронизация по кабелю"))
        content.addView(ui.card().apply {
            addView(ui.text(
                "Подключи телефон к компьютеру по USB и запусти на компьютере scripts\\dev\\phone-sync.ps1. " +
                    "В первый раз — с ключом -Pair: компьютер выдаст телефону ключ устройства. " +
                    "Нужна «Отладка по USB» в параметрах разработчика. Настраивать здесь ничего не нужно.",
                14f,
            ))
            addView(ui.muted("Идентификатор телефона").apply { setPadding(0, ui.dp(12), 0, ui.dp(2)) })
            addView(ui.text(settings.deviceId, 13f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) })
        })

        content.addView(ui.sectionLabel("Синхронизация по сети (необязательно)"))
        val network = ui.card()
        network.addView(ui.muted(
            "Адрес компьютера в домашней сети. Работает только после подключения по кабелю (-Pair): " +
                "телефон входит своим ключом устройства. Сейчас компьютер слушает только себя (127.0.0.1), " +
                "поэтому по сети он не ответит, пока это не включат.",
            14f,
        ).apply { setPadding(0, 0, 0, ui.dp(6)) })
        val url = ui.field("Адрес, например http://192.168.1.10:8080", settings.serverUrl, InputType.TYPE_TEXT_VARIATION_URI)
        network.addView(url)
        network.addView(ui.primaryButton("Сохранить и синхронизировать") {
            settings.serverUrl = url.text.toString()
            SyncWorker.schedulePeriodic(this)
            syncNow()
        })
        content.addView(network)

        content.addView(ui.sectionLabel("Какие приложения считать банками"))
        val banks = ui.card()
        banks.addView(ui.muted("Здесь появляются приложения, приславшие уведомления. Текст читается только у отмеченных.", 14f))
        val selected = settings.packages
        val counts = seen.associate { it.packageName to it.count }
        (selected + seen.map { it.packageName }).distinct().forEach { name ->
            banks.addView(ui.checkbox("${appLabel(name)}\n$name · уведомлений: ${counts[name] ?: 0}", name in selected) { checked ->
                settings.packages = if (checked) settings.packages + name else settings.packages - name
                // A newly ticked bank may already have notifications in the shade.
                if (checked) thread { BankNotificationListener.refresh(this@MainActivity) }
            })
        }
        content.addView(banks)

        content.addView(ui.sectionLabel("Последние уведомления банков"))
        val notifications = ui.card()
        notifications.addView(ui.muted("Нажми, если операция не распозналась, чтобы добавить её вручную.", 14f).apply { setPadding(0, 0, 0, ui.dp(4)) })
        if (recent.isEmpty()) notifications.addView(ui.text("Пока нет.", 14f).apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) })
        recent.forEachIndexed { index, item ->
            if (index > 0) notifications.addView(ui.divider())
            notifications.addView(ui.row(
                null,
                item.title,
                "${item.body}\n${Instant.ofEpochMilli(item.postedAtMillis).atZone(zone).format(dateTime)} · ${appLabel(item.packageName)}",
            ) {
                thread {
                    val existing = store.transaction(item.key)
                    runOnUiThread { if (existing != null) editDialog(existing) else editDialog(null, item) }
                }
            })
        }
        content.addView(notifications)
    }

    // --- the Telegram bot (stage 4) ----------------------------------------

    private fun renderBot() {
        content.addView(ui.sectionLabel("Telegram-бот"))
        val bot = ui.card()
        SecretName.values().forEach { name ->
            val has = settings.hasSecret(name)
            bot.addView(ui.statusRow(has, if (has) name.label else "${name.label}: phone-sync.ps1 -Secrets"))
        }
        bot.addView(ui.muted("Состояние: ${settings.botStatus}").apply { setPadding(0, ui.dp(6), 0, ui.dp(12)) })

        bot.addView(ui.muted("Бот работает на").apply { setPadding(ui.dp(2), 0, 0, ui.dp(6)) })
        bot.addView(ui.segmented(listOf("Телефоне", "Компьютере"), if (settings.botOnPhone) 0 else 1) { index ->
            val phone = index == 0
            if (phone == settings.botOnPhone) return@segmented
            if (phone) {
                AlertDialog.Builder(this)
                    .setTitle("Перенести бота на телефон?")
                    .setMessage(
                        "Сначала остановите бота на компьютере и задайте там LIFEOPS_TELEGRAM_BOT_HOST=phone. " +
                            "Если он ещё работает, телефон получит ответ 409 и остановится сам."
                    )
                    .setPositiveButton("Перенести") { _, _ ->
                        settings.botHost = Settings.HOST_PHONE
                        BotService.start(this)
                        BotService.scheduleAlarm(this)
                        show(Tab.SETTINGS)
                    }
                    .setNegativeButton("Отмена") { _, _ -> show(Tab.SETTINGS) }
                    .show()
            } else {
                settings.botHost = Settings.HOST_FULL
                BotService.stop(this)
                BotService.scheduleAlarm(this)
                show(Tab.SETTINGS)
            }
        })
        if (settings.botOnPhone) {
            bot.addView(ui.textButton("Перезапустить бота") { BotService.stop(this); settings.botHost = Settings.HOST_PHONE; BotService.start(this); show(Tab.SETTINGS) })
        }

        val morning = ui.field("09:00", settings.morningAt, InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
        val weekly = ui.field("20:00", settings.weeklyAt, InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
        val cap = ui.field("50", settings.aiDailyCap.toString(), InputType.TYPE_CLASS_NUMBER)
        bot.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ui.dp(8), 0, 0)
            addView(ui.labeled("Утренний отчёт", morning), ui.weighted(end = 6))
            addView(ui.labeled("Недельный, вс", weekly), ui.weighted(start = 6))
        })
        bot.addView(ui.labeled("Запросов к ИИ в день, не больше", cap))
        val checkInWindows = ui.field(CheckInTimes.DEFAULT_TEXT, settings.checkInWindows, InputType.TYPE_CLASS_TEXT)
        bot.addView(ui.labeled("Опросы: окна, со следующего дня", checkInWindows))
        bot.addView(ui.muted("Опрос — в случайный момент каждого окна, молчит при «Не беспокоить». Пауза: /pause_survey N в боте."))
        bot.addView(ui.tonalButton("Сохранить время и лимит") {
            val m = ReportTimes.parseTime(morning.text.toString())
            val w = ReportTimes.parseTime(weekly.text.toString())
            val c = cap.text.toString().toIntOrNull()
            val windows = CheckInTimes.parse(checkInWindows.text.toString())
            if (m == null || w == null || c == null || windows == null) {
                Toast.makeText(this, "Время — как 09:00, лимит — число, окна — как 10:00-12:00, 15:00-17:00", Toast.LENGTH_SHORT).show()
                return@tonalButton
            }
            settings.morningAt = "%02d:%02d".format(m.hour, m.minute)
            settings.weeklyAt = "%02d:%02d".format(w.hour, w.minute)
            settings.aiDailyCap = c
            settings.checkInWindows = windows.format()
            BotService.scheduleAlarm(this)
            Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show()
        })
        if (settings.botOnPhone) {
            bot.addView(ui.textButton("Отправить утренний отчёт сейчас") { BotService.start(this, BotService.ACTION_SEND_MORNING) })
            bot.addView(ui.textButton("Отправить недельный отчёт сейчас") { BotService.start(this, BotService.ACTION_SEND_WEEKLY) })
        }
        content.addView(bot)
    }

    // --- Health Connect (stage 6, ADR-0009) -----------------------------------

    private fun renderHealth() {
        content.addView(ui.sectionLabel("Здоровье"))
        val card = ui.card()
        card.addView(ui.muted("Читаю Health Connect…", 14f))
        content.addView(card)
        thread {
            val availability = HealthConnect.availability(this)
            val granted = if (availability == HealthConnect.Availability.AVAILABLE) {
                runCatching { kotlinx.coroutines.runBlocking { HealthConnect.granted(this@MainActivity) } }.getOrDefault(emptySet())
            } else emptySet()
            val writers = store.healthWriters()
            runOnUiThread {
                if (tab != Tab.SETTINGS) return@runOnUiThread
                card.removeAllViews()
                fillHealth(card, availability, granted, writers)
            }
        }
    }

    private fun fillHealth(card: LinearLayout, availability: HealthConnect.Availability, granted: Set<String>, writers: List<HealthWriter>) {
        when (availability) {
            HealthConnect.Availability.NOT_INSTALLED -> {
                card.addView(ui.statusRow(false, "Health Connect не установлен"))
                card.addView(ui.muted("На Android 13 и раньше это отдельное приложение Google; с Android 14 оно встроено в систему.", 13f))
                card.addView(ui.tonalButton("Установить Health Connect") {
                    runCatching { startActivity(HealthConnect.installIntent()) }
                })
                return
            }
            HealthConnect.Availability.UPDATE_REQUIRED -> {
                card.addView(ui.statusRow(false, "Health Connect нужно обновить"))
                card.addView(ui.tonalButton("Обновить Health Connect") {
                    runCatching { startActivity(HealthConnect.installIntent()) }
                })
                return
            }
            HealthConnect.Availability.AVAILABLE -> Unit
        }
        val types = HealthConnect.readPermissions.count { it.value in granted }
        val all = HealthConnect.readPermissions.size
        card.addView(ui.statusRow(types == all, "Чтение данных: разрешено $types из $all (сон, шаги, вес и состав тела, пульс, тренировки)"))
        card.addView(ui.statusRow(HealthConnect.READ_HISTORY in granted, if (HealthConnect.READ_HISTORY in granted) "Вся история доступна" else "История: только 30 дней до разрешения"))
        card.addView(ui.statusRow(HealthConnect.READ_IN_BACKGROUND in granted, if (HealthConnect.READ_IN_BACKGROUND in granted) "Читаю в фоне, раз в час" else "В фоне не читаю: только когда приложение открыто"))
        card.addView(ui.muted("Только чтение. Записи уходят на компьютер при синхронизации; в ИИ — только итоги за день.", 13f).apply { setPadding(0, ui.dp(6), 0, ui.dp(6)) })
        card.addView(ui.muted("Последнее чтение: ${settings.healthStatus}", 13f))
        if (!granted.containsAll(HealthConnect.allPermissions)) card.addView(ui.tonalButton("Дать доступ к данным здоровья") {
            // Android 14+: the contract's intent is an androidx-internal action that only
            // registerForActivityResult understands; a plain Activity asks the platform directly.
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) requestPermissions(HealthConnect.allPermissions.toTypedArray(), REQUEST_HEALTH)
                else startActivityForResult(HealthConnect.permissionIntent(this), REQUEST_HEALTH)
            }
                .onFailure { Toast.makeText(this, "Health Connect не открылся", Toast.LENGTH_SHORT).show() }
        })
        card.addView(ui.textButton("Прочитать сейчас") { HealthWorker.runNow(this); Toast.makeText(this, "Читаю", Toast.LENGTH_SHORT).show() })
        card.addView(ui.textButton("Перечитать всю историю") { HealthWorker.runNow(this, restart = true); Toast.makeText(this, "Читаю всю историю", Toast.LENGTH_SHORT).show() })

        card.addView(ui.divider().apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, ui.dp(8), 0, ui.dp(8)) })
        card.addView(ui.muted("Чему верить, если пишут несколько устройств: первым идёт выбранное, затем остальные по порядку кольцо → часы → телефон.", 13f).apply { setPadding(0, 0, 0, ui.dp(6)) })
        val priority = settings.healthPriority
        HealthPriority.KINDS.forEach { (kind, label) ->
            card.addView(ui.muted(label).apply { setPadding(ui.dp(2), ui.dp(6), 0, ui.dp(4)) })
            card.addView(ui.segmented(HealthPriority.CLASS_LABELS, HealthPriority.CLASSES.indexOf(HealthPriority.first(priority, kind))) { index ->
                val chosen = HealthPriority.CLASSES[index]
                val current = settings.healthPriority
                if (HealthPriority.first(current, kind) == chosen) return@segmented
                val version = settings.changeHealthPriority(HealthPriority.withFirst(current, kind, chosen))
                thread { store.collect(version) }
            })
        }

        if (writers.isNotEmpty()) {
            card.addView(ui.divider().apply { (layoutParams as LinearLayout.LayoutParams).setMargins(0, ui.dp(8), 0, ui.dp(8)) })
            card.addView(ui.muted("Кто пишет (записи за последние дни):", 13f))
            writers.take(12).forEach { writer ->
                card.addView(ui.text("${appLabel(writer.writer)} · ${writer.writer}${writer.device?.let { " · $it" } ?: ""} · ${writer.count}", 13f))
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_HEALTH) {
            HealthWorker.runNow(this)
            show(Tab.SETTINGS)
        }
        if (requestCode == TrainingTab.REQUEST_MICROPHONE) {
            training.permissionResult(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_HEALTH) {
            HealthWorker.runNow(this)
            show(Tab.SETTINGS)
        }
    }

    // --- categories and budgets --------------------------------------------


    private fun renderCategories(budgets: List<Budget>) {
        val month = YearMonth.now(zone)
        val limits = Budgets.limitsFor(month, budgets)
        content.addView(ui.sectionLabel("Категории"))
        content.addView(ui.muted("Нажми, чтобы переименовать, скрыть, задать слова для угадывания или лимит. Скрытые не предлагаются, но остаются у старых операций.").apply {
            setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(8))
        })
        val groups = listOf(
            "Расходы" to CategoryDirection.OUTFLOW,
            "Поступления" to CategoryDirection.INFLOW,
            "Особые" to CategoryDirection.BOTH,
        )
        groups.forEach { (title, direction) ->
            val card = ui.card()
            card.addView(ui.cardTitle(title, if (direction == CategoryDirection.OUTFLOW) "+ Новая" else null) { categoryDialog(null, budgets) })
            book.all.filter { it.direction == direction }.forEachIndexed { index, category ->
                if (index > 0) card.addView(ui.divider(54))
                val details = listOfNotNull(
                    "скрыта".takeIf { category.hidden },
                    limits[category.id]?.let { "лимит ${Report.money(it)}" },
                ).joinToString(" · ")
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(ui.row(ui.avatar(category.id, category.label), category.label, details.ifEmpty { null }) {
                    categoryDialog(category, budgets)
                }.apply { alpha = if (category.hidden) 0.5f else 1f }, ui.weighted())
                if (direction != CategoryDirection.BOTH) {
                    listOf("↑" to true, "↓" to false).forEach { (arrow, up) ->
                        row.addView(ui.iconButton(arrow) {
                            thread {
                                store.saveCategories(Categories.move(store.categories().all, category.id, up, System.currentTimeMillis()))
                                runOnUiThread { show(Tab.SETTINGS) }
                            }
                        })
                    }
                }
                card.addView(row)
            }
            content.addView(card)
        }
    }

    /** Edits a category, or creates one when [existing] is null. There is no delete, only hide. */
    private fun categoryDialog(existing: Category?, budgets: List<Budget>) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        val label = EditText(this).apply {
            hint = "Название"
            setText(existing?.label.orEmpty())
        }
        val inflow = CheckBox(this).apply {
            text = "Для поступлений, а не расходов"
            isChecked = existing?.direction == CategoryDirection.INFLOW
        }
        val keywords = EditText(this).apply {
            hint = "Слова для угадывания через запятую: zoo, зоомагазин"
            setText(existing?.keywords?.joinToString(", ").orEmpty())
        }
        val hidden = CheckBox(this).apply {
            text = "Скрыть (не предлагать)"
            isChecked = existing?.hidden == true
        }
        form.addView(label)
        if (existing == null) form.addView(inflow)
        if (existing?.direction != CategoryDirection.BOTH) form.addView(keywords)
        if (existing != null && Categories.canHide(existing.id)) form.addView(hidden)

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Новая категория" else "Категория")
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
        if (existing?.direction == CategoryDirection.OUTFLOW) {
            dialog.setNeutralButton("Лимит…") { _, _ -> budgetDialog(existing.id, YearMonth.now(zone), budgets) }
        }
        val shown = dialog.show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = label.text.toString().trim()
            if (name.isEmpty()) {
                label.error = "Введите название"
                return@setOnClickListener
            }
            val now = System.currentTimeMillis()
            thread {
                val all = store.categories().all
                val saved = if (existing == null) {
                    val direction = if (inflow.isChecked) CategoryDirection.INFLOW else CategoryDirection.OUTFLOW
                    Category(
                        id = Categories.newId(),
                        label = name,
                        direction = direction,
                        keywords = Categories.parseKeywords(keywords.text.toString()),
                        sortOrder = (all.filter { it.direction == direction }.maxOfOrNull { it.sortOrder } ?: 0) + 10,
                        updatedAtMillis = now,
                    )
                } else {
                    existing.copy(
                        label = name,
                        keywords = if (existing.direction == CategoryDirection.BOTH) existing.keywords else Categories.parseKeywords(keywords.text.toString()),
                        hidden = Categories.canHide(existing.id) && hidden.isChecked,
                        updatedAtMillis = now,
                    )
                }
                store.saveCategories(listOf(saved))
                val moved = Ledger.recategorize(this)
                runOnUiThread {
                    if (moved > 0) {
                        AlertDialog.Builder(this)
                            .setMessage("Из «Другое» перенесено операций: $moved.")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                    // Settings, or a category opened from the report.
                    show(tab)
                }
            }
            shown.dismiss()
        }
    }

    /**
     * Sets a monthly limit. Empty or 0 removes it. "Только этот месяц" writes
     * an override for [month]; otherwise the limit applies to every month.
     */
    private fun budgetDialog(categoryId: String?, month: YearMonth, budgets: List<Budget>) {
        val options = book.offered(Direction.OUTFLOW).let { offered ->
            val current = book.byId(categoryId)
            if (current != null && current !in offered) offered + current else offered
        }
        if (options.isEmpty()) return
        val monthName = month.atDay(1).format(DateTimeFormatter.ofPattern("LLLL yyyy", russian))
        val monthKey = Budgets.key(month)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options.map { it.label })
            setSelection(options.indexOfFirst { it.id == categoryId }.coerceAtLeast(0))
        }
        val amount = EditText(this).apply {
            hint = "Лимит в месяц, ₸ (пусто — без лимита)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        val onlyThisMonth = CheckBox(this).apply { text = "Только на $monthName" }
        fun fill() {
            val id = options.getOrNull(spinner.selectedItemPosition)?.id
            val limit = Budgets.limitsFor(month, budgets)[id]
            amount.setText(limit?.let { BigDecimal(it).movePointLeft(2).stripTrailingZeros().toPlainString() }.orEmpty())
            onlyThisMonth.isChecked = budgets.any { it.categoryId == id && it.month == monthKey }
        }
        fill()
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = fill()
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        listOf(spinner, amount, onlyThisMonth).forEach(form::addView)

        val shown = AlertDialog.Builder(this)
            .setTitle("Лимит на месяц")
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val raw = amount.text.toString().trim()
            val minor = if (raw.isEmpty() || raw == "0") 0L else parseMinor(raw)
            if (minor == null) {
                amount.error = "Введите сумму"
                return@setOnClickListener
            }
            val id = options.getOrNull(spinner.selectedItemPosition)?.id ?: return@setOnClickListener
            val now = System.currentTimeMillis()
            thread {
                if (onlyThisMonth.isChecked) {
                    store.saveBudget(Budget(id, monthKey, minor, now))
                } else {
                    store.saveBudget(Budget(id, Budgets.EVERY_MONTH, minor, now))
                    // An older override for this month would hide the new default.
                    if (budgets.any { it.categoryId == id && it.month == monthKey }) {
                        store.saveBudget(Budget(id, monthKey, minor, now))
                    }
                }
                runOnUiThread { show(tab) }
            }
            shown.dismiss()
        }
    }

    // --- app groups (ticket 07) ------------------------------------------------------

    /** «Группы приложений»: the apps of the week, then each group (tap to rename or hide). */
    private fun renderAppGroups(book: AppGroupBook) {
        content.addView(ui.sectionLabel("Группы приложений"))
        content.addView(ui.muted("Экранное время считается по группам. Нажми на группу, чтобы переименовать или скрыть её; скрытые не предлагаются, но их приложения считаются.").apply {
            setPadding(ui.dp(4), 0, ui.dp(4), ui.dp(8))
        })
        val card = ui.card()
        card.addView(ui.row(ui.letter("≡"), "Приложения за неделю", "Какие открывались и в какой они группе; нажми на приложение, чтобы перенести") {
            appsScreen = true
            show(Tab.SETTINGS)
        })
        book.all.forEach { group ->
            card.addView(ui.divider(54))
            val details = listOfNotNull(
                "скрыта".takeIf { group.hidden },
                "не входит в отчёты".takeIf { !group.counted },
            ).joinToString(" · ")
            card.addView(ui.row(ui.letter(group.label.take(1).uppercase(russian)), group.label, details.ifEmpty { null }) {
                appGroupDialog(group)
            }.apply { alpha = if (group.hidden) 0.5f else 1f })
        }
        content.addView(card)
    }

    /** Renames or hides a group; there is no add or delete. Stamped now, so it wins (ADR-0002). */
    private fun appGroupDialog(group: AppGroup) {
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
        }
        val label = EditText(this).apply {
            hint = "Название"
            setText(group.label)
        }
        val hidden = CheckBox(this).apply {
            text = "Скрыть (не предлагать при переносе)"
            isChecked = group.hidden
        }
        form.addView(label)
        if (AppGroups.canHide(group.id)) form.addView(hidden)
        val shown = AlertDialog.Builder(this)
            .setTitle("Группа приложений")
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = label.text.toString().trim()
            if (name.isEmpty()) {
                label.error = "Введите название"
                return@setOnClickListener
            }
            val edited = AppGroups.edit(group, name, hidden.isChecked, System.currentTimeMillis())
            if (edited.label != group.label || edited.hidden != group.hidden) {
                thread { store.saveAppGroup(edited); SyncWorker.kickIfConfigured(this); runOnUiThread { show(tab) } }
            }
            shown.dismiss()
        }
    }

    /** The apps used in the last 7 days, from the phone's own app sessions, with their group. */
    private fun showApps() {
        thread {
            val now = System.currentTimeMillis()
            val from = now - 7 * 24 * 60 * 60 * 1000L
            val book = store.appGroups()
            val used = AppGroups.usedApps(store.appSessionRecords(from), from, now, book)
            val labels = used.associate { it.packageName to appLabel(it.packageName) }
            runOnUiThread { if (tab == Tab.SETTINGS && appsScreen) renderApps(used, labels, book) }
        }
    }

    private fun renderApps(used: List<UsedApp>, labels: Map<String, String>, book: AppGroupBook) {
        clearContent("apps")
        content.addView(ui.backBar("Настройки") { appsScreen = false; show(Tab.SETTINGS) })
        content.addView(ui.screenTitle("Приложения за неделю", "Нажми на приложение, чтобы перенести его в другую группу"))
        if (used.isEmpty()) {
            content.addView(ui.empty("📱", "Пока пусто", "Приложения появятся после чтения экранного времени. Нужен доступ к истории использования."))
            return
        }
        book.all.forEach { group ->
            val apps = used.filter { it.groupId == group.id }
            if (apps.isEmpty()) return@forEach
            val total = apps.sumOf { it.minutes }
            content.addView(ui.sectionLabel("${group.label} · ${minutesText(total)}" + if (group.counted) "" else " · не входит в отчёты"))
            val card = ui.card(paddingDp = 14)
            apps.forEachIndexed { index, app ->
                if (index > 0) card.addView(ui.divider(54))
                val name = labels[app.packageName] ?: app.packageName
                card.addView(ui.row(
                    ui.letter(name.take(1).uppercase(russian)),
                    name,
                    app.packageName + if (book.assignment(app.packageName) != null) " · перенесено" else "",
                    trailing = minutesText(app.minutes),
                ) { moveAppDialog(app, name, book) })
            }
            content.addView(card)
        }
    }

    private fun minutesText(minutes: Int): String = if (minutes >= 60) "${minutes / 60} ч ${minutes % 60} мин" else "$minutes мин"

    /** Moves an app to another group: stamped now, sent at the next sync, the report follows after it. */
    private fun moveAppDialog(app: UsedApp, name: String, book: AppGroupBook) {
        val options = book.offered().let { offered -> if (offered.none { it.id == app.groupId }) offered + listOfNotNull(book.byId(app.groupId)) else offered }
        AlertDialog.Builder(this)
            .setTitle(name)
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), options.indexOfFirst { it.id == app.groupId }) { dialog, which ->
                val chosen = options[which].id
                if (chosen != app.groupId) {
                    thread {
                        store.saveAppAssignment(AppGroups.move(book, app.packageName, chosen, System.currentTimeMillis()))
                        SyncWorker.kickIfConfigured(this)
                        runOnUiThread { show(Tab.SETTINGS) }
                    }
                }
                dialog.dismiss()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Re-reads bank notifications still in the shade and re-parses stored ones. */
    private fun refreshFromShade() {
        thread {
            val before = store.recentTransactions(Int.MAX_VALUE).size
            val seen = BankNotificationListener.refresh(this)
            Ledger.reparse(this)
            val added = store.recentTransactions(Int.MAX_VALUE).size - before
            val message = when {
                seen == null -> "Нет доступа к уведомлениям. Проверь «Состояние» в Настройках."
                added > 0 -> "Добавлено операций: $added."
                else -> "Новых операций нет. Проверено уведомлений банков в шторке: $seen.\n" +
                    "Смахнутые уведомления Android приложениям не отдаёт."
            }
            runOnUiThread {
                AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show()
                show(tab)
            }
        }
    }

    /** "2026-11-25" as "25.11.2026"; anything else as it is. */
    private fun dayLabel(date: String): String =
        runCatching { LocalDate.parse(date).format(DateTimeFormatter.ofPattern("dd.MM.yyyy")) }.getOrDefault(date)

    private fun syncNow() {
        thread {
            val client = ServerClient(settings.serverUrl, settings.deviceKey, settings.deviceId, pushContext = Syncer.pushContext(this))
            val message = try {
                "✓ " + Syncer(this, client).run("сеть")
            } catch (error: ServerException) {
                "✗ ${error.message}"
            }
            runOnUiThread {
                AlertDialog.Builder(this).setMessage(message).setPositiveButton("OK", null).show()
                show(Tab.SETTINGS)
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun requestBatteryExemption() {
        val intent = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:$packageName"))
        runCatching { startActivity(intent) }
            .onFailure { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    // --- view helpers ------------------------------------------------------

    private fun appLabel(name: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, 0)).toString()
    }.getOrDefault(name)

    private companion object {
        /** The Health Connect permission screen. */
        const val REQUEST_HEALTH = 2
    }

    /** Empties the tab and returns to its top, or keeps the place when the same screen is redrawn. */
    private fun clearContent(screen: Any) {
        val keepScroll = screen == drawn
        drawn = screen
        val y = scroll.scrollY
        content.removeAllViews()
        content.requestFocus()
        if (keepScroll) scroll.post { scroll.scrollTo(0, y) } else scroll.scrollTo(0, 0)
    }
}
