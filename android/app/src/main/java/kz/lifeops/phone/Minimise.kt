package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Stable names for the people in transfers ("Человек 1"). The mapping is kept
 * on the phone ([Store], table `pseudonyms`) and never leaves it: the model
 * sees only the pseudonym, the same one in every conversation.
 */
interface Pseudonyms {
    /** The pseudonym for a counterparty, by its merchant key; created on first use. */
    fun pseudonym(counterpartyKey: String): String

    /** The counterparty key behind a pseudonym, to filter by it; null when unknown. */
    fun keyOf(pseudonym: String): String?
}

/** In memory: for tests and as a fallback. */
class MemoryPseudonyms : Pseudonyms {
    private val names = linkedMapOf<String, String>()

    override fun pseudonym(counterpartyKey: String): String =
        names.getOrPut(counterpartyKey) { Minimise.pseudonymLabel(names.size + 1) }

    override fun keyOf(pseudonym: String): String? = names.entries.firstOrNull { it.value == pseudonym }?.key
}

/** What a tool found on the phone, before minimisation. Tools return only these. */
sealed interface ToolData {
    data class Operations(val items: List<Tx>, val truncated: Boolean) : ToolData
    data class Spending(val label: String, val report: SpendingReport, val budgets: List<BudgetProgress>) : ToolData
    data class BudgetStatus(val month: String, val progress: List<BudgetProgress>) : ToolData
    data class Summaries(val rows: List<DailySummaryRow>) : ToolData
    data class CategoryList(val book: CategoryBook) : ToolData
    data class Failure(val message: String) : ToolData
}

class MinimiseContext(val book: CategoryBook, val pseudonyms: Pseudonyms, val zone: ZoneId)

/**
 * Data minimisation (ADR-0008), in code rather than in the prompt. Every tool
 * result passes through [apply] before it leaves the phone, and [apply] is the
 * only way a tool result becomes text.
 *
 * Sent: amounts, currency, category, merchant, time, the user's note, and
 * daily-summary aggregates. Never sent: notification text, balances, card
 * numbers or masked fragments, notification keys, package names, device ids.
 * Names of people in transfers become pseudonyms.
 *
 * Pure apart from [Pseudonyms], which may create a new pseudonym.
 */
object Minimise {
    private val minute = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")

    fun pseudonymLabel(n: Int) = "Человек $n"

    /** Places in one day's totals, and a place name's length, as sent. */
    private const val MAX_PLACES = 20
    private const val MAX_PLACE_NAME = 40

    fun apply(data: ToolData, context: MinimiseContext): String = when (data) {
        is ToolData.Operations -> JSONObject()
            .put("operations", JSONArray().apply { data.items.forEach { put(operation(it, context)) } })
            .put("count", data.items.size)
            .put("truncated", data.truncated)
        is ToolData.Spending -> spending(data, context)
        is ToolData.BudgetStatus -> JSONObject().put("month", data.month).put("budgets", budgets(data.progress, context))
        is ToolData.Summaries -> JSONObject().put("days", JSONArray().apply { data.rows.forEach { put(summary(it)) } })
        is ToolData.CategoryList -> JSONObject().put("categories", JSONArray().apply {
            data.book.all.filter { !it.hidden }.forEach { category ->
                put(JSONObject().put("name", category.label).put("direction", direction(category.direction)))
            }
        })
        is ToolData.Failure -> JSONObject().put("error", scrub(data.message))
    }.toString()

    /** Who an operation was with, as the model may see it. */
    fun counterparty(tx: Tx, pseudonyms: Pseudonyms): String = when {
        tx.category == Categories.OWN_TRANSFER -> "свой счёт"
        isPersonal(tx) -> Parser.merchantKey(tx.merchant).let { if (it.isEmpty()) "неизвестно" else pseudonyms.pseudonym(it) }
        else -> scrub(tx.merchant)
    }

    /** Transfers to and from people, whichever way they were categorised. */
    fun isPersonal(tx: Tx): Boolean =
        tx.kind == Kind.TRANSFER || tx.category == "transfers" || tx.category == Categories.INCOMING

    private fun operation(tx: Tx, context: MinimiseContext): JSONObject = JSONObject()
        .put("time", Instant.ofEpochMilli(tx.occurredAtMillis).atZone(context.zone).format(minute))
        .put("amount", amount(tx.amountMinor))
        .put("currency", tx.currency)
        .put("direction", if (tx.direction == Direction.OUTFLOW) "out" else "in")
        .put("kind", tx.kind.name.lowercase())
        .put("category", context.book.label(tx.category))
        .put("merchant", counterparty(tx, context.pseudonyms))
        .apply { scrub(tx.note).takeIf { it.isNotEmpty() }?.let { put("note", it) } }
        .apply { if (tx.state == TxState.PENDING) put("pending", true) }

    private fun spending(data: ToolData.Spending, context: MinimiseContext): JSONObject {
        val report = data.report
        return JSONObject()
            .put("period", data.label)
            .put("from", report.from.toString())
            .put("to_exclusive", report.toExclusive.toString())
            .put("currency", Report.BASE_CURRENCY)
            .put("spent", amount(report.spentMinor))
            .put("previous_period_spent", amount(report.previousSpentMinor))
            .put("received", amount(report.receivedMinor))
            .put("cashback", amount(report.cashbackMinor))
            .put("operations", report.operationCount)
            .put("pending", report.pendingCount)
            .put("other_currency_operations", report.otherCurrencyCount)
            .put("by_category", JSONArray().apply {
                report.byCategory.forEach {
                    put(JSONObject().put("category", context.book.label(it.category)).put("amount", amount(it.amountMinor)).put("count", it.count))
                }
            })
            .put("top_merchants", JSONArray().apply {
                // Report already leaves transfers out; scrubbed all the same.
                report.topMerchants.forEach {
                    put(JSONObject().put("merchant", scrub(it.merchant)).put("amount", amount(it.amountMinor)).put("count", it.count))
                }
            })
            .apply { if (data.budgets.isNotEmpty()) put("budgets", budgets(data.budgets, context)) }
    }

    private fun budgets(progress: List<BudgetProgress>, context: MinimiseContext) = JSONArray().apply {
        progress.forEach {
            put(
                JSONObject()
                    .put("category", context.book.label(it.categoryId))
                    .put("limit", amount(it.limitMinor))
                    .put("spent", amount(it.spentMinor))
                    .put("percent", it.percent)
                    .put("days_left", it.daysLeft)
            )
        }
    }

    /**
     * Aggregates only. The summary's report text, signals and per-window
     * details stay on the phone; a payload that does not parse sends the date.
     */
    private fun summary(row: DailySummaryRow): JSONObject {
        val out = JSONObject().put("date", row.date)
        val json = runCatching { JSONObject(row.payload) }.getOrNull() ?: return out
        val sleep = json.optJSONObject("sleep")
        val activity = json.optJSONObject("activity")
        val health = json.optJSONObject("health")
        fun copyInt(from: JSONObject?, key: String, to: String) {
            if (from != null && from.has(key) && !from.isNull(key)) from.optInt(key).let { out.put(to, it) }
        }
        fun copyDouble(from: JSONObject?, key: String, to: String) {
            if (from != null && from.has(key) && !from.isNull(key)) out.put(to, from.optDouble(key))
        }
        copyInt(sleep, "total_min", "sleep_min")
        copyInt(sleep, "session_count", "sleep_sessions")
        copyInt(health, "sleep_minutes", "health_sleep_min")
        copyInt(health, "steps", "steps")
        copyInt(health, "workout_minutes", "workout_min")
        copyDouble(health, "resting_heart_rate_bpm", "resting_hr")
        copyInt(activity, "active_min", "computer_active_min")
        copyInt(activity, "afk_min", "computer_afk_min")
        copyInt(activity, "coding_min", "coding_min")
        copyInt(activity, "work_min", "work_min")
        copyInt(activity, "browser_min", "browser_min")
        copyInt(activity, "doomscrolling_min", "doomscrolling_min")
        copyInt(json.optJSONObject("nutrition"), "meal_count", "meals")
        copyDouble(json.optJSONObject("weight"), "latest_kg", "weight_kg")
        if (!out.has("weight_kg")) copyDouble(health, "weight_kg", "weight_kg")
        // Screen time (ticket 06): the named totals only, never a package.
        val screenTime = json.optJSONObject("collected")?.optJSONObject("screen_time")
        copyInt(screenTime, "phone_min", "phone_min")
        copyInt(screenTime, "screen_on_min", "phone_screen_on_min")
        copyInt(screenTime, "unlocks", "phone_unlocks")
        copyInt(screenTime, "longest_session_min", "phone_longest_session_min")
        // Evening phone (ticket 08): minutes only, never which apps or when.
        copyInt(screenTime, "evening_phone_min", "phone_evening_min")
        // Minutes per app group (ticket 07): only the standard group ids pass,
        // so a package can never reach the model, whatever the summary holds.
        screenTime?.optJSONObject("group_min")?.let { groups ->
            val passed = JSONObject()
            AppGroups.IDS.filter { it != AppGroups.SYSTEM }.forEach { id ->
                val minutes = groups.opt(id)
                if (minutes is Number) passed.put(id, minutes.toInt())
            }
            if (passed.length() > 0) out.put("phone_group_min", passed)
        }
        // NFC places (ticket 11): minutes per place name only (the agreed
        // rule, ticket 08), never home time, a timeline, a tag id or anything
        // else the summary may carry. Home time stays in the reports.
        val places = json.optJSONObject("collected")?.optJSONObject("places")
        places?.optJSONObject("minutes_by_place")?.let { byPlace ->
            val minutes = JSONObject()
            byPlace.keys().asSequence().sorted().take(MAX_PLACES).forEach { name ->
                val value = byPlace.optInt(name, -1)
                val label = scrub(name).take(MAX_PLACE_NAME)
                if (value >= 0 && label.isNotEmpty()) minutes.put(label, value)
            }
            if (minutes.length() > 0) out.put("place_minutes", minutes)
        }
        return out
    }

    private fun direction(value: CategoryDirection) = when (value) {
        CategoryDirection.OUTFLOW -> "out"
        CategoryDirection.INFLOW -> "in"
        CategoryDirection.BOTH -> "own_transfer"
    }

    /** Tenge as a number: whole when there are no tiyn. */
    fun amount(minor: Long): Number =
        if (minor % 100 == 0L) minor / 100 else BigDecimal.valueOf(minor, 2)

    // --- scrubbing free text (merchant, note) ---------------------------------

    /** "Доступно: 849,78 ₸" and everything after it. */
    private val balanceTail = Regex("""(?iu)(доступно|остаток|баланс|available|balance)(?!\p{L}).*$""", RegexOption.DOT_MATCHES_ALL)

    /** Card numbers, masked or not: "4400 43** **** 9876", "*1234", "•• 1234", long digit runs. */
    private val cardPatterns = listOf(
        Regex("""\d[\d*•xX ]{10,}\d"""),
        Regex("""[*•]+\s?\d{2,4}(?!\d)"""),
        Regex("""(?<!\d)\d{9,}(?!\d)"""),
        Regex("""(?iu)(?<![\p{L}\d])KZ\d{2}[A-Z0-9]{10,}"""),
    )

    fun scrub(text: String): String {
        var out = text.replace(balanceTail, "")
        cardPatterns.forEach { out = out.replace(it, " ") }
        return out.replace(Regex("""[*•]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd(',', ';', ':', '-', '—')
            .trim()
    }
}
