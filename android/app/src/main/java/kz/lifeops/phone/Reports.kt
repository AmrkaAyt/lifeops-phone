package kz.lifeops.phone

/**
 * The scheduled reports' text from its parts, and the one place that builds
 * what the AI comment sees. [training] lines (the plan day, the week's
 * counts) go into the owner's text only: [withComment] hands the model the
 * minimised spending and daily summaries and never the text itself (ADR-0008).
 */
object Reports {
    fun morning(numbers: String, statements: List<String>, summary: String, training: String?): String = listOfNotNull(
        "Доброе утро. Итоги вчерашнего дня.",
        numbers,
        statements.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        summary,
        training,
    ).joinToString("\n\n")

    fun weekly(numbers: String, summary: String, training: String?): String =
        listOfNotNull("Итоги недели.", numbers, summary, training).joinToString("\n\n")

    /** D4: numbers from code, two or three sentences from the model; without them if it fails. */
    fun withComment(
        text: String, spending: ToolData.Spending, summaries: List<DailySummaryRow>, context: MinimiseContext, comment: (String) -> String?,
    ): String {
        val figures = Minimise.apply(spending, context)
        val days = Minimise.apply(ToolData.Summaries(summaries), context)
        val said = runCatching { comment("""{"report":$figures,"summaries":$days}""") }.getOrNull()
        return if (said.isNullOrBlank()) text else "$text\n\n$said"
    }
}
