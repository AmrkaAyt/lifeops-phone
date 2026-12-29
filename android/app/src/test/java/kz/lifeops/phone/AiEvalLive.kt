package kz.lifeops.phone

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The eval set against the real model (scripts/dev/ai-eval.ps1). Skipped in
 * normal test runs: it needs -PaiEval=true and LIFEOPS_ANTHROPIC_API_KEY.
 * Runs the same loop, tools and minimisation as the phone, over EvalFixture
 * (no real data), and writes the answers to build/ai-eval/report.md for the
 * user to read. Nothing fails on a wrong answer: the report says.
 */
class AiEvalLive {
    @Test
    fun run() {
        assumeTrue(System.getProperty("lifeops.aiEval") == "true")
        val key = System.getenv("LIFEOPS_ANTHROPIC_API_KEY").orEmpty()
        assumeTrue("LIFEOPS_ANTHROPIC_API_KEY not set", key.isNotBlank())
        val limit = System.getProperty("lifeops.aiEvalCount")?.toIntOrNull() ?: Int.MAX_VALUE

        val items = EvalItem.load()
        val model = CountingModel(AnthropicModel(key))
        val prompts = loadPrompts()
        val report = StringBuilder()
        report.appendLine("# ai-eval: ${AnthropicModel.MODEL}, prompts ${prompts.version}")
        report.appendLine()
        var modelQuestions = 0
        var factsOk = 0
        var toolsOk = 0
        var asked = 0
        val figures = Figures(FakeBotData())
        for (item in items) {
            val fast = FastPath.match(item.question)
            val tools = mutableListOf<String>()
            val answer: String
            val before = model.calls
            if (fast != null) {
                answer = figures.periodText(fast).plain()
            } else {
                if (modelQuestions >= limit) continue
                modelQuestions++
                val phoneTools = PhoneTools(FakeBotData(), MemoryPseudonyms())
                val recording = object : Model {
                    override fun send(request: ModelRequest): ModelResponse = model.send(request).also { response ->
                        (0 until response.content.length()).map { response.content.getJSONObject(it) }
                            .filter { it.optString("type") == "tool_use" }.forEach { tools += it.optString("name") }
                    }
                }
                answer = Assistant(recording, prompts, phoneTools, MemoryChat(), MemoryUsage(), { 1000 }, { EvalFixture.today })
                    .ask(item.question).plain()
            }
            asked++
            val normal = answer.replace(Regex("(?<=\\d)[  ](?=\\d{3})"), " ")
            val missing = item.facts.filterNot { normal.contains(it, ignoreCase = true) }
            val leaked = item.mustNot.filter { normal.contains(it) }
            val toolMatch = fast != null || item.expectedTools.isEmpty() && tools.isEmpty() || tools.any { it in item.expectedTools }
            if (missing.isEmpty() && leaked.isEmpty()) factsOk++
            if (toolMatch) toolsOk++
            report.appendLine("## ${item.id}: ${item.question}")
            report.appendLine(if (fast != null) "- путь: быстрый (${fast.code}), без модели" else "- инструменты: ${tools.joinToString().ifEmpty { "нет" }} (ожидались: ${item.expectedTools.joinToString().ifEmpty { "нет" }}), запросов: ${model.calls - before}")
            report.appendLine("- факты: " + if (missing.isEmpty()) "все (${item.facts.joinToString()})" else "нет ${missing.joinToString()}")
            if (leaked.isNotEmpty()) report.appendLine("- УТЕЧКА: ${leaked.joinToString()}")
            report.appendLine()
            report.appendLine(answer.lines().joinToString("\n") { "> $it" })
            report.appendLine()
        }
        report.appendLine("---")
        report.appendLine("Вопросов: $asked (к модели: $modelQuestions), факты верны: $factsOk, инструменты как ожидалось: $toolsOk, запросов к API: ${model.calls}")
        val out = File("build/ai-eval/report.md")
        out.parentFile.mkdirs()
        out.writeText(report.toString())
    }

    private class CountingModel(private val inner: Model) : Model {
        var calls = 0
        override fun send(request: ModelRequest): ModelResponse {
            calls++
            return inner.send(request)
        }
    }
}
