package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** A model that plays back scripted replies and records every request. */
class ScriptedModel(private vararg val replies: ModelResponse) : Model {
    val requests = mutableListOf<ModelRequest>()
    var failWith: ModelException? = null

    override fun send(request: ModelRequest): ModelResponse {
        failWith?.let { throw it }
        // Snapshot: the loop keeps appending to the same array.
        requests += request.copy(messages = JSONArray(request.messages.toString()))
        return replies.getOrElse(requests.size - 1) { replies.last() }
    }

    companion object {
        fun text(value: String, stop: String = "end_turn") =
            ModelResponse(stop, JSONArray().put(JSONObject().put("type", "text").put("text", value)))

        fun tool(vararg calls: Pair<String, JSONObject>) = ModelResponse(
            "tool_use",
            JSONArray().apply {
                // A thinking block first, as adaptive thinking returns: it must go back unchanged.
                put(JSONObject().put("type", "thinking").put("thinking", "").put("signature", "sig-1"))
                calls.forEachIndexed { i, (name, input) ->
                    put(JSONObject().put("type", "tool_use").put("id", "toolu_$i").put("name", name).put("input", input))
                }
            },
        )
    }
}

class MemoryChat : ChatMemory {
    val turns = mutableListOf<Triple<ChatTurn, String?, String>>()
    override fun recent(limit: Int) = turns.filter { it.third == "chat" }.map { it.first }.takeLast(limit)
    override fun append(turn: ChatTurn, promptVersion: String?, kind: String) { turns += Triple(turn, promptVersion, kind) }
    override fun clear() { turns.clear() }
}

class MemoryUsage : AiUsage {
    val counts = mutableMapOf<LocalDate, Int>()
    override fun used(day: LocalDate) = counts[day] ?: 0
    override fun increment(day: LocalDate) { counts[day] = used(day) + 1 }
}

fun loadPrompts(): PromptSet = Prompts.load { File("src/main/assets/$it").readText() }

class AssistantTest {
    private val data = FakeBotData()
    private val pseudonyms = MemoryPseudonyms()
    private val tools = PhoneTools(data, pseudonyms)
    private val memory = MemoryChat()
    private val usage = MemoryUsage()
    private var cap = 50

    private fun assistant(model: Model?) = Assistant(model, loadPrompts(), tools, memory, usage, { cap }, { EvalFixture.today })

    @Test
    fun toolLoopRunsToolsAndReturnsTheirMinimisedResults() {
        val model = ScriptedModel(
            ScriptedModel.tool("spending_summary" to JSONObject().put("period", "week")),
            ScriptedModel.text("На этой неделе кафе и еда — 10 200 ₸."),
        )
        val answer = assistant(model).ask("сколько я потратил на еду на этой неделе?")
        assertEquals("На этой неделе кафе и еда — 10 200 ₸.", answer)
        assertEquals(2, model.requests.size)

        val second = model.requests[1].messages
        // user question, assistant tool call (thinking block kept as is), user tool results
        assertEquals(3, second.length())
        val assistantContent = second.getJSONObject(1).getJSONArray("content")
        assertEquals("sig-1", assistantContent.getJSONObject(0).getString("signature"))
        val result = second.getJSONObject(2).getJSONArray("content").getJSONObject(0)
        assertEquals("tool_result", result.getString("type"))
        assertEquals("toolu_0", result.getString("tool_use_id"))
        val output = JSONObject(result.getString("content"))
        assertEquals(27500, output.getInt("spent"))
        val categories = output.getJSONArray("by_category")
        val food = (0 until categories.length()).map { categories.getJSONObject(it) }.single { it.getString("category") == "Кафе и еда" }
        assertEquals(10200, food.getInt("amount"))
    }

    @Test
    fun parallelToolCallsReturnInOneMessage() {
        val model = ScriptedModel(
            ScriptedModel.tool(
                "spending_summary" to JSONObject().put("period", "month"),
                "spending_summary" to JSONObject().put("period", "last_month"),
            ),
            ScriptedModel.text("Больше."),
        )
        assistant(model).ask("я в этом месяце трачу больше, чем в прошлом?")
        val results = model.requests[1].messages.getJSONObject(2).getJSONArray("content")
        assertEquals(2, results.length())
        assertEquals(180780, JSONObject(results.getJSONObject(0).getString("content")).getInt("spent"))
        assertEquals(40000, JSONObject(results.getJSONObject(1).getString("content")).getInt("spent"))
    }

    @Test
    fun onlyTheDateAndCategoriesAreSentUpFront() {
        val model = ScriptedModel(ScriptedModel.text("ок"))
        assistant(model).ask("привет")
        val request = model.requests.single()
        assertTrue(request.context.startsWith("Сегодня 2026-11-25 (среда)"))
        assertTrue(request.context.contains("Продукты"))
        assertFalse(request.context.contains("MAGNUM"))
        assertEquals(1, request.messages.length())
        assertEquals(loadPrompts().system.text, request.system)
        assertEquals(PhoneTools.NAMES, (0 until request.tools.length()).map { request.tools.getJSONObject(it).getString("name") })
    }

    @Test
    fun noRealNamesOrBalancesReachTheModelThroughTools() {
        val model = ScriptedModel(
            ScriptedModel.tool("list_operations" to JSONObject().put("from", "2026-10-01").put("to", "2026-11-25").put("limit", 100)),
            ScriptedModel.text("ok"),
        )
        assistant(model).ask("кому я переводил?")
        val sent = model.requests.joinToString { it.messages.toString() + it.context }
        listOf("Ерлан", "Айгерим", "notif-fixture", "kz.kaspi").forEach { assertFalse(it, sent.contains(it)) }
        assertTrue(sent.contains("Человек 1"))
        assertTrue(sent.contains("Человек 2"))
        assertTrue(sent.contains("свой счёт"))
    }

    @Test
    fun pseudonymFilterFindsThePerson() {
        val first = JSONObject(tools.execute("list_operations", JSONObject().put("from", "2026-10-01").put("to", "2026-11-25").put("limit", 100)))
        val name = (0 until first.getJSONArray("operations").length())
            .map { first.getJSONArray("operations").getJSONObject(it) }
            .first { it.getInt("amount") == 20000 }.getString("merchant")
        val byPerson = JSONObject(tools.execute("list_operations", JSONObject().put("from", "2026-10-01").put("to", "2026-11-25").put("merchant", name)))
        assertEquals(2, byPerson.getInt("count")) // Ерлан: October 20 000 and November 5 000
        // A real name finds nothing: people are reachable only by pseudonym.
        val byName = JSONObject(tools.execute("list_operations", JSONObject().put("from", "2026-10-01").put("to", "2026-11-25").put("merchant", "Ерлан")))
        assertEquals(0, byName.getInt("count"))
    }

    @Test
    fun merchantFilterSumsMagnum() {
        val out = JSONObject(tools.execute("list_operations", JSONObject().put("from", "2026-11-01").put("to", "2026-11-25").put("merchant", "Magnum").put("limit", 100)))
        val ops = out.getJSONArray("operations")
        assertEquals(6, ops.length())
        assertEquals(34750, (0 until ops.length()).sumOf { ops.getJSONObject(it).getInt("amount") })
    }

    @Test
    fun badToolInputComesBackAsAnError() {
        assertTrue(tools.execute("list_operations", JSONObject().put("from", "вчера")).contains("\"error\""))
        assertTrue(tools.execute("spending_summary", JSONObject().put("period", "decade")).contains("\"error\""))
        assertTrue(tools.execute("drop_tables", JSONObject()).contains("\"error\""))
    }

    @Test
    fun budgetsAndSummariesTools() {
        val budgets = JSONObject(tools.execute("budgets", JSONObject()))
        assertEquals("2026-11", budgets.getString("month"))
        assertEquals(122, budgets.getJSONArray("budgets").getJSONObject(0).getInt("percent"))
        val days = JSONObject(tools.execute("daily_summaries", JSONObject().put("from", "2026-11-23").put("to", "2026-11-25"))).getJSONArray("days")
        assertEquals(2, days.length())
        assertFalse(days.toString().contains("YouTube"))
    }

    @Test
    fun repliesAreRememberedWithThePromptVersionAndTheLastTenGoBack() {
        val model = ScriptedModel(ScriptedModel.text("ответ"))
        val assistant = assistant(model)
        repeat(7) { assistant.ask("вопрос $it") }
        assertEquals(loadPrompts().version, memory.turns.last().second)
        val last = model.requests.last().messages
        assertEquals(Assistant.MEMORY + 1, last.length()) // the last 10 remembered messages and the question
        assertEquals("user", last.getJSONObject(0).getString("role"))
        assertEquals("вопрос 6", last.getJSONObject(last.length() - 1).getString("content"))
    }

    @Test
    fun newConversationForgets() {
        val model = ScriptedModel(ScriptedModel.text("ответ"))
        val assistant = assistant(model)
        assistant.ask("раз")
        assistant.newConversation()
        assistant.ask("два")
        assertEquals(1, model.requests.last().messages.length())
    }

    @Test
    fun dailyCapStopsTheModelButNotCommands() {
        cap = 2
        val model = ScriptedModel(ScriptedModel.text("ответ"))
        val assistant = assistant(model)
        assistant.ask("1"); assistant.ask("2")
        assertEquals(Assistant.CAP_REACHED, assistant.ask("3"))
        assertEquals(2, model.requests.size)
        assertNull(assistant.reportComment("{}"))
        val bot = BotCore(data, object : BotActions by FakeActions() { override fun ask(question: String) = assistant.ask(question) }, 42)
        val today = bot.handle(TgUpdate(1, message = TgMessage(42, "/today", null))).single() as Outgoing.Text
        assertTrue(today.text.plain().contains("10 800"))
    }

    @Test
    fun errorsGiveAShortMessage() {
        val model = ScriptedModel(ScriptedModel.text("x")).apply { failWith = ModelException(ModelException.Reason.NETWORK) }
        assertTrue(assistant(model).ask("?").startsWith("Нет связи с ИИ"))
        model.failWith = ModelException(ModelException.Reason.UNAVAILABLE)
        assertTrue(assistant(model).ask("?").startsWith("ИИ сейчас недоступен"))
        assertEquals(Assistant.NO_KEY, assistant(null).ask("?"))
    }

    @Test
    fun refusalAndEndlessToolUse() {
        assertEquals(ToolLoop.REFUSED, assistant(ScriptedModel(ScriptedModel.text("", stop = "refusal"))).ask("?"))
        val looping = ScriptedModel(ScriptedModel.tool("categories" to JSONObject()))
        assertEquals(ToolLoop.TOO_LONG, assistant(looping).ask("?"))
        assertEquals(6, looping.requests.size)
    }

    @Test
    fun reportCommentUsesItsTemplateAndNoTools() {
        val model = ScriptedModel(ScriptedModel.text("Трат больше, чем днём раньше."))
        val comment = assistant(model).reportComment("""{"spent":10800}""")
        assertEquals("Трат больше, чем днём раньше.", comment)
        val request = model.requests.single()
        assertEquals(loadPrompts().reportComment.text, request.system)
        assertEquals(0, request.tools.length())
        assertEquals("report", memory.turns.last().third)
        assertTrue(memory.recent(10).isEmpty())
    }

    @Test
    fun reportCommentFailureIsNull() {
        val model = ScriptedModel(ScriptedModel.text("x")).apply { failWith = ModelException(ModelException.Reason.NETWORK) }
        assertNull(assistant(model).reportComment("{}"))
    }
}
