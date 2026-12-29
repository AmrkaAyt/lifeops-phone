package kz.lifeops.phone

/**
 * Period questions answered from [Report] without the model: cheaper,
 * instant, exact, and not counted against the AI cap. Deliberately narrow:
 * a question must ask how much was spent, name one clear period, and say
 * nothing else. "на еду", "в Magnum", "больше чем" and the like go to the model.
 */
object FastPath {
    private val periods: List<Pair<Regex, PeriodKind>> = listOf(
        "на прошлой неделе|за прошлую неделю|прошлую неделю" to PeriodKind.LAST_WEEK,
        "в прошлом месяце|за прошлый месяц|прошлый месяц" to PeriodKind.LAST_MONTH,
        "на этой неделе|за эту неделю|за неделю|на неделе|эту неделю" to PeriodKind.WEEK,
        "в этом месяце|за этот месяц|за месяц|в месяце|этот месяц" to PeriodKind.MONTH,
        "за сегодня|сегодня" to PeriodKind.TODAY,
        "за вчера|вчера" to PeriodKind.YESTERDAY,
    ).map { (pattern, kind) -> Regex("(?<![\\p{L}])(?:$pattern)(?![\\p{L}])") to kind }

    private val asking = Regex("(?<![\\p{L}])сколько(?![\\p{L}])")
    private val spending = Regex("(?<![\\p{L}])(потратил|потратила|потрачено|потратили|ушло|трат)(?![\\p{L}])")

    /** Words that may surround the question without changing it. */
    private val filler = setOf("сколько", "я", "мы", "всего", "уже", "денег", "деньги", "всё", "все", "ну", "а", "и", "в", "итого", "у", "меня")

    fun match(text: String): PeriodKind? {
        var normal = text.lowercase().replace('ё', 'е')
            .replace(Regex("[^\\p{L}\\p{Nd}\\s]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (!asking.containsMatchIn(normal) || !spending.containsMatchIn(normal)) return null
        val found = periods.filter { it.first.containsMatchIn(normal) }
        if (found.isEmpty()) return null
        val kind = found.first().second
        // Two different periods ("сегодня и вчера") is a comparison: the model's job.
        normal = found.first().first.replace(normal, " ")
        if (periods.any { it.first.containsMatchIn(normal) }) return null
        normal = spending.replace(normal, " ")
        val rest = normal.split(' ').filter { it.isNotBlank() && it !in filler }
        return if (rest.isEmpty()) kind else null
    }
}
