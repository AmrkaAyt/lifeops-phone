package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

data class EvalItem(
    val id: String,
    val question: String,
    val fastPath: PeriodKind?,
    val expectedTools: List<String>,
    val toolInput: JSONObject?,
    val facts: List<String>,
    val toolFacts: List<String>,
    val mustNot: List<String>,
) {
    companion object {
        fun load(): List<EvalItem> {
            val raw = EvalItem::class.java.getResource("/ai-eval.json")!!.readText()
            val items = JSONObject(raw).getJSONArray("items")
            fun strings(o: JSONObject, key: String): List<String> =
                o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            return (0 until items.length()).map { i ->
                val o = items.getJSONObject(i)
                EvalItem(
                    id = o.getString("id"),
                    question = o.getString("question"),
                    fastPath = o.optString("fast_path").takeIf { it.isNotEmpty() }?.let { PeriodKind.parse(it)!! },
                    expectedTools = strings(o, "expected_tools"),
                    toolInput = o.optJSONObject("tool_input"),
                    facts = strings(o, "facts"),
                    toolFacts = strings(o, "tool_facts"),
                    mustNot = strings(o, "must_not"),
                )
            }
        }
    }
}

/**
 * The eval set, checked without the real model: the fast path takes exactly
 * the period questions, and for every other question the tool the model
 * should call is wired through the loop and returns the facts the answer needs.
 */
class AiEvalTest {
    private val items = EvalItem.load()

    @Test
    fun setHasAboutTwentyQuestions() {
        assertTrue(items.size in 18..25)
        assertEquals(items.size, items.map { it.id }.toSet().size)
    }

    @Test
    fun fastPathTakesThePeriodQuestionsAndNothingElse() {
        val figures = Figures(FakeBotData())
        items.forEach { item ->
            assertEquals(item.id, item.fastPath, FastPath.match(item.question))
            if (item.fastPath != null) {
                val text = figures.periodText(item.fastPath).plain()
                item.facts.forEach { assertTrue("${item.id}: $it in $text", text.contains(it)) }
            }
        }
    }

    @Test
    fun expectedToolsExistAndReturnTheFacts() {
        items.filter { it.fastPath == null }.forEach { item ->
            item.expectedTools.forEach { assertTrue("${item.id}: $it", it in PhoneTools.NAMES) }
            val input = item.toolInput ?: return@forEach
            val tool = item.expectedTools.first()
            val model = ScriptedModel(ScriptedModel.tool(tool to input), ScriptedModel.text("ok"))
            val assistant = Assistant(model, loadPrompts(), PhoneTools(FakeBotData(), MemoryPseudonyms()), MemoryChat(), MemoryUsage(), { 50 }, { EvalFixture.today })
            assertEquals("ok", assistant.ask(item.question))
            val result = model.requests[1].messages.getJSONObject(2).getJSONArray("content").getJSONObject(0).getString("content")
            assertFalse("${item.id}: $result", JSONObject(result).has("error"))
            item.toolFacts.forEach { assertTrue("${item.id}: $it in $result", result.contains(it)) }
            item.mustNot.forEach { assertFalse("${item.id}: $it in $result", result.contains(it)) }
        }
    }

    @Test
    fun everyToolHasADescriptionWithAnExample() {
        val tools: JSONArray = loadPrompts().tools
        assertEquals(PhoneTools.NAMES, (0 until tools.length()).map { tools.getJSONObject(it).getString("name") })
        (0 until tools.length()).map { tools.getJSONObject(it) }.forEach { tool ->
            assertTrue(tool.getString("name"), tool.getString("description").contains("Пример: {"))
            assertNotNull(tool.getJSONObject("input_schema"))
        }
    }

    @Test
    fun promptsAreVersioned() {
        val prompts = loadPrompts()
        assertTrue(prompts.system.version.startsWith("system-"))
        assertTrue(prompts.reportComment.version.startsWith("report-comment-"))
        assertTrue(prompts.toolsVersion.startsWith("tools-"))
        // The system prompt carries the rules and a worked example per frequent question.
        listOf("нет данных", "₸", "Траты за период", "По категории", "Куда ушли деньги", "Сравнение", "Лимиты", "Один магазин", "Сон и активность")
            .forEach { assertTrue(it, prompts.system.text.contains(it)) }
        assertNull(runCatching { Prompts.parse("без версии\nтекст") }.getOrNull())
    }
}
