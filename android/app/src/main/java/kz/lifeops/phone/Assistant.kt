package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

/** One Messages API request: the frame is fixed, only [messages] grows. */
data class ModelRequest(
    val system: String,
    /** Per-request context after the cached system prompt: today's date and the category list. */
    val context: String,
    val tools: JSONArray,
    val messages: JSONArray,
    val maxTokens: Int,
)

/** The reply as the API returned it; [content] is passed back unchanged within a tool loop. */
data class ModelResponse(val stopReason: String, val content: JSONArray)

class ModelException(val reason: Reason) : Exception(reason.name) {
    enum class Reason { NETWORK, UNAVAILABLE, KEY_REJECTED, BAD_REQUEST }
}

/** The cloud model. [AnthropicModel] is the real one; tests use a fake. */
interface Model {
    fun send(request: ModelRequest): ModelResponse
}

data class LoopResult(val text: String, val tools: List<String>, val rounds: Int)

/**
 * The tool-use loop: ask, run the tools the model asks for, return their
 * results, repeat until it answers. Tool results come from [execute], which
 * returns text already minimised (see [PhoneTools]). The assistant's content
 * blocks go back exactly as received.
 */
class ToolLoop(private val model: Model, private val maxRounds: Int = 6) {

    fun run(system: String, context: String, tools: JSONArray, history: List<ChatTurn>, question: String, execute: (String, JSONObject) -> String): LoopResult {
        val messages = JSONArray()
        history.forEach { messages.put(JSONObject().put("role", it.role).put("content", it.text)) }
        messages.put(JSONObject().put("role", "user").put("content", question))
        val used = mutableListOf<String>()
        for (round in 1..maxRounds) {
            val response = model.send(ModelRequest(system, context, tools, messages, MAX_TOKENS))
            messages.put(JSONObject().put("role", "assistant").put("content", response.content))
            val calls = blocks(response.content, "tool_use")
            if (response.stopReason == "tool_use" && calls.isNotEmpty()) {
                // Every result in one user message, in the order asked.
                val results = JSONArray()
                calls.forEach { call ->
                    val name = call.optString("name")
                    used += name
                    val output = runCatching { execute(name, call.optJSONObject("input") ?: JSONObject()) }
                        .getOrElse { Minimise.apply(ToolData.Failure("инструмент не сработал"), EMPTY_CONTEXT) }
                    results.put(JSONObject().put("type", "tool_result").put("tool_use_id", call.optString("id")).put("content", output))
                }
                messages.put(JSONObject().put("role", "user").put("content", results))
                continue
            }
            val text = blocks(response.content, "text").joinToString("\n") { it.optString("text") }.trim()
            return when {
                response.stopReason == "refusal" -> LoopResult(REFUSED, used, round)
                text.isEmpty() -> LoopResult(NO_ANSWER, used, round)
                response.stopReason == "max_tokens" -> LoopResult("$text…", used, round)
                else -> LoopResult(text, used, round)
            }
        }
        return LoopResult(TOO_LONG, used, maxRounds)
    }

    private fun blocks(content: JSONArray, type: String): List<JSONObject> =
        (0 until content.length()).mapNotNull { content.optJSONObject(it) }.filter { it.optString("type") == type }

    companion object {
        const val MAX_TOKENS = 2048
        const val REFUSED = "На это ответить не могу."
        const val NO_ANSWER = "Не получилось ответить. Попробуйте спросить иначе."
        const val TOO_LONG = "Не получилось ответить за несколько шагов. Спросите проще."
        private val EMPTY_CONTEXT = MinimiseContext(CategoryBook(emptyList()), MemoryPseudonyms(), java.time.ZoneOffset.UTC)
    }
}

/**
 * The model's tools over the phone database, read-only. Each returns
 * [ToolData], and [execute] turns it into text through [Minimise] only.
 */
class PhoneTools(private val data: BotData, private val pseudonyms: Pseudonyms) {
    private val figures = Figures(data)

    fun context() = MinimiseContext(data.categories(), pseudonyms, data.zone)

    fun execute(name: String, input: JSONObject): String = Minimise.apply(run(name, input), context())

    fun run(name: String, input: JSONObject): ToolData = try {
        when (name) {
            "spending_summary" -> spending(input)
            "list_operations" -> operations(input)
            "budgets" -> budgets(input)
            "daily_summaries" -> summaries(input)
            "categories" -> ToolData.CategoryList(data.categories())
            else -> ToolData.Failure("нет такого инструмента")
        }
    } catch (error: IllegalArgumentException) {
        ToolData.Failure(error.message ?: "неверные параметры")
    }

    private fun spending(input: JSONObject): ToolData {
        val today = data.today()
        val period = input.optString("period")
        val range = when {
            period.isNotBlank() && period != "custom" -> Periods.of(PeriodKind.parse(period) ?: bad("неизвестный период $period"), today)
            else -> {
                val from = date(input, "from")
                Periods.custom(from, date(input, "to").plusDays(1).also { if (!it.isAfter(from)) bad("to раньше from") })
            }
        }
        val label = range.kind?.label ?: "${range.from}..${range.toExclusive.minusDays(1)}"
        val budgets = if (range.isWholeMonth) Report.budgetProgress(figures.report(range), data.budgets(), today) else emptyList()
        return ToolData.Spending(label, figures.report(range), budgets)
    }

    private fun operations(input: JSONObject): ToolData {
        val from = date(input, "from")
        val to = date(input, "to")
        if (to.isBefore(from)) bad("to раньше from")
        val limit = input.optInt("limit", 30).coerceIn(1, 100)
        val book = data.categories()
        val category = input.optString("category").trim().lowercase().takeIf { it.isNotEmpty() }
        val merchant = input.optString("merchant").trim().takeIf { it.isNotEmpty() }
        val personKey = merchant?.let { pseudonyms.keyOf(it) }
        val merchantKey = merchant?.let { Parser.merchantKey(it) }
        val matched = data.transactions(from, to.plusDays(1))
            .filter { it.state != TxState.DELETED }
            .filter { tx -> category == null || tx.category?.lowercase() == category || book.label(tx.category).lowercase() == category }
            .filter { tx ->
                when {
                    merchant == null -> true
                    personKey != null -> Minimise.isPersonal(tx) && Parser.merchantKey(tx.merchant) == personKey
                    Minimise.isPersonal(tx) -> false // people are found only by pseudonym, never by name
                    else -> !merchantKey.isNullOrEmpty() && Parser.merchantKey(tx.merchant).contains(merchantKey)
                }
            }
            .sortedByDescending { it.occurredAtMillis }
        return ToolData.Operations(matched.take(limit), truncated = matched.size > limit)
    }

    private fun budgets(input: JSONObject): ToolData {
        val today = data.today()
        val month = input.optString("month").takeIf { it.isNotBlank() }
            ?.let { runCatching { YearMonth.parse(it) }.getOrNull() ?: bad("month должен быть YYYY-MM") }
            ?: YearMonth.from(today)
        return ToolData.BudgetStatus(month.toString(), figures.budgets(today, month))
    }

    private fun summaries(input: JSONObject): ToolData {
        val from = date(input, "from")
        val to = date(input, "to")
        if (to.isBefore(from)) bad("to раньше from")
        if (to.toEpochDay() - from.toEpochDay() > 92) bad("не больше 92 дней")
        return ToolData.Summaries(data.summaries(from, to))
    }

    private fun date(input: JSONObject, key: String): LocalDate =
        runCatching { LocalDate.parse(input.getString(key)) }.getOrNull() ?: bad("$key должен быть датой YYYY-MM-DD")

    private fun bad(message: String): Nothing = throw IllegalArgumentException(message)

    companion object {
        val NAMES = listOf("spending_summary", "list_operations", "budgets", "daily_summaries", "categories")
    }
}

data class ChatTurn(val role: String, val text: String)

/** Conversation memory, on the phone only. */
interface ChatMemory {
    /** The last [limit] turns of the current conversation, oldest first. */
    fun recent(limit: Int): List<ChatTurn>
    fun append(turn: ChatTurn, promptVersion: String?, kind: String = "chat")
    fun clear()
}

/** Model requests made per day, for the cap (D5). */
interface AiUsage {
    fun used(day: LocalDate): Int
    fun increment(day: LocalDate)
}

/** The frame the model works in: versioned resources (see assets/prompts/). */
data class PromptSet(val system: Prompt, val reportComment: Prompt, val tools: JSONArray, val toolsVersion: String) {
    val version: String get() = "${system.version}+${toolsVersion}"
}

/**
 * Free-text questions and report comments (ADR-0008, D1, D4, D5). Each
 * question or comment is one request against the daily cap; the fast path
 * and commands never reach here.
 */
class Assistant(
    private val model: Model?,
    private val prompts: PromptSet,
    private val tools: PhoneTools,
    private val memory: ChatMemory,
    private val usage: AiUsage,
    private val cap: () -> Int,
    private val today: () -> LocalDate,
) {
    fun ask(question: String): String {
        val model = model ?: return NO_KEY
        val day = today()
        if (usage.used(day) >= cap()) return CAP_REACHED
        usage.increment(day)
        // The API wants the first message from the user.
        val history = memory.recent(MEMORY).dropWhile { it.role != "user" }
        return try {
            val result = ToolLoop(model).run(prompts.system.text, requestContext(), prompts.tools, history, question, tools::execute)
            memory.append(ChatTurn("user", question), null)
            memory.append(ChatTurn("assistant", result.text), prompts.version)
            result.text
        } catch (error: ModelException) {
            failure(error)
        }
    }

    /** Two or three sentences for a scheduled report, or null: the numbers go out without it. */
    fun reportComment(minimisedFigures: String): String? {
        val model = model ?: return null
        val day = today()
        if (usage.used(day) >= cap()) return null
        usage.increment(day)
        return try {
            val result = ToolLoop(model, maxRounds = 1).run(
                prompts.reportComment.text, requestContext(), JSONArray(), emptyList(), minimisedFigures,
            ) { _, _ -> "" }
            if (result.text in setOf(ToolLoop.REFUSED, ToolLoop.NO_ANSWER, ToolLoop.TOO_LONG)) return null
            memory.append(ChatTurn("assistant", result.text), prompts.reportComment.version, kind = "report")
            result.text
        } catch (error: ModelException) {
            null
        }
    }

    fun newConversation() = memory.clear()

    /** Sent up front: only the date and the category names. */
    private fun requestContext(): String {
        val day = today()
        return "Сегодня ${day} (${day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale("ru"))}).\n" +
            "Категории: " + Minimise.apply(ToolData.CategoryList(tools.context().book), tools.context())
    }

    private fun failure(error: ModelException) = when (error.reason) {
        ModelException.Reason.NETWORK -> "Нет связи с ИИ. Команды работают: /today, /week, /pending."
        ModelException.Reason.UNAVAILABLE -> "ИИ сейчас недоступен. Команды работают: /today, /week, /pending."
        ModelException.Reason.KEY_REJECTED -> "Ключ ИИ не принят. Передайте его заново: phone-sync.ps1 -Secrets."
        ModelException.Reason.BAD_REQUEST -> "ИИ не понял запрос. Попробуйте /new и спросите ещё раз."
    }

    companion object {
        /** Conversation memory: the last 10 messages (5 exchanges) go with each new question. */
        const val MEMORY = 10
        const val CAP_REACHED = "Лимит запросов к ИИ на сегодня исчерпан. Команды работают: /today, /week, /pending."
        const val NO_KEY = "Ключ ИИ не передан на телефон: phone-sync.ps1 -Secrets. Команды работают: /today, /week, /pending."
    }
}
