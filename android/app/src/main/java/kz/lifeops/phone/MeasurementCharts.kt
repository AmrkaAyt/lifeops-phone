package kz.lifeops.phone

import java.time.LocalDate

/** How far back a chart goes; [weeks] is null for everything. */
enum class ChartPeriod(val label: String, val weeks: Long?) {
    MONTH("4 недели", 4),
    QUARTER("12 недель", 12),
    ALL("Всё", null);

    fun from(today: LocalDate): LocalDate = weeks?.let { today.minusWeeks(it).plusDays(1) } ?: LocalDate.MIN
}

/** A measurement's chart, or [empty], the line shown when there is nothing to draw. */
data class MeasurementChart(val chart: LineChart?, val empty: String?)

/** The average over seven days now against the one [weeks] ago; either is null without a value. */
data class WeightChange(val weeks: Long, val before: Double?, val now: Double?)

/** The figures behind the charts of «Замеры», from rows already read. Pure. */
object MeasurementCharts {
    private const val AVERAGE_DAYS = 7L
    private val CHANGE_WEEKS = listOf(4L, 12L)

    /** The kinds that open a chart, in the order they are offered. */
    val KINDS: List<MeasureKind> = listOf(MeasureKind.WEIGHT) + MeasureKind.TAPE + MeasureKind.WORKOUT

    /** [items] are all measurements of [kind], whatever the period: an average at its start needs the days before it. */
    fun of(kind: MeasureKind, items: List<BodyMeasurement>, period: ChartPeriod, today: LocalDate): MeasurementChart {
        val all = series(kind, items.filter { it.kind == kind && it.localDate <= today })
        val from = period.from(today)
        val shown = all.map { line -> line.copy(points = line.points.filter { it.date >= from }) }.filter { it.points.isNotEmpty() }
        return when {
            all.all { it.points.isEmpty() } -> MeasurementChart(null, TrainingTexts.noMeasurements(kind))
            shown.isEmpty() -> MeasurementChart(null, TrainingTexts.noMeasurementsIn(period))
            else -> MeasurementChart(
                LineChart(
                    shown, kind.unit, whole = kind.whole,
                    range = if (kind == MeasureKind.FEELING) kind.range.first.toDouble()..kind.range.last.toDouble() else null,
                ),
                null,
            )
        }
    }

    private fun series(kind: MeasureKind, items: List<BodyMeasurement>): List<ChartSeries> = when (kind) {
        MeasureKind.WEIGHT -> mornings(items).let {
            listOf(ChartSeries("Вес утром", it, ChartStyle.DOTS, accent = false), ChartSeries("Среднее за 7 дней", averages(it), ChartStyle.LINE))
        }
        in MeasureKind.TAPE -> listOf(ChartSeries(kind.label.replaceFirstChar { it.uppercase() }, weekly(items)))
        else -> listOf(
            ChartSeries("До тренировки", daily(items.filter { it.moment == MeasureMoment.PRE }), accent = false),
            ChartSeries("После тренировки", daily(items.filter { it.moment == MeasureMoment.POST })),
        )
    }

    /** Each morning's weight, as [ScaleWeights.morning] chooses it. */
    fun mornings(items: List<BodyMeasurement>): List<ChartPoint> =
        items.groupBy { it.localDate }.values.mapNotNull(ScaleWeights::morning).map { ChartPoint(it.localDate, it.value) }.sortedBy { it.date }

    /** At each point, the average of the seven days that end there; missing days are left out, not counted as anything. */
    fun averages(points: List<ChartPoint>): List<ChartPoint> = points.mapNotNull { point -> average(points, point.date)?.let { ChartPoint(point.date, it) } }

    private fun average(points: List<ChartPoint>, end: LocalDate): Double? =
        points.filter { it.date > end.minusDays(AVERAGE_DAYS) && it.date <= end }.map { it.value }.takeIf { it.isNotEmpty() }?.average()

    /** The change of the weight's average over 4 and 12 weeks. */
    fun changes(items: List<BodyMeasurement>, today: LocalDate): List<WeightChange> {
        val points = mornings(items)
        return CHANGE_WEEKS.map { WeightChange(it, average(points, today.minusWeeks(it)), average(points, today)) }
    }

    /** One value a day: the one entered last, so entering it again corrects it. */
    private fun daily(items: List<BodyMeasurement>): List<ChartPoint> =
        items.groupBy { it.localDate }.values.map { day -> day.maxBy { it.measuredAtMillis } }.map { ChartPoint(it.localDate, it.value) }.sortedBy { it.date }

    /** One value a week, its last, on the day it was measured. */
    private fun weekly(items: List<BodyMeasurement>): List<ChartPoint> = daily(items).groupBy { TrainingViews.monday(it.date) }.values.map { it.last() }
}
