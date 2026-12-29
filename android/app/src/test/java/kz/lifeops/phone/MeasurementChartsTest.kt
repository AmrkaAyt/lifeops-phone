package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** The charts of «Замеры». Invented numbers only. */
class MeasurementChartsTest {
    private val today = LocalDate.of(2026, 11, 25)
    private val bench = TrainingBench()

    private fun enter(date: LocalDate, kind: MeasureKind, value: Double, moment: MeasureMoment, time: String = "07:00") {
        bench.at(date.toString(), time)
        bench.training.enter(moment, listOf(kind to value))
        bench.at(today.toString(), "20:00")
    }
    private fun weight(date: LocalDate, value: Double) = enter(date, MeasureKind.WEIGHT, value, MeasureMoment.MORNING)
    private fun chart(kind: MeasureKind, period: ChartPeriod = ChartPeriod.ALL) = MeasurementCharts.of(kind, bench.training.measurementsOf(kind), period, today)
    private fun points(kind: MeasureKind, series: Int = 0, period: ChartPeriod = ChartPeriod.ALL) = chart(kind, period).chart!!.series[series].points

    @Test fun theAverageLeavesMissingDaysOut() {
        weight(today.minusDays(10), 90.0)
        weight(today.minusDays(6), 84.0)
        weight(today.minusDays(3), 82.0)
        weight(today, 80.0)
        val averages = points(MeasureKind.WEIGHT, series = 1)
        // The day ten days back is within seven days of the next point and of no other.
        assertEquals(listOf(90.0, 87.0, 83.0, 82.0), averages.map { it.value })
        assertEquals(points(MeasureKind.WEIGHT).map { it.date }, averages.map { it.date })
        // A day exactly seven days back is out.
        assertEquals(listOf(70.0, 60.0), MeasurementCharts.averages(listOf(ChartPoint(today.minusDays(7), 70.0), ChartPoint(today, 60.0))).map { it.value })
    }

    @Test fun theMorningWeightIsTheScalesWhenThereIsOne() {
        weight(today, 82.4)
        enter(today, MeasureKind.WEIGHT, 83.9, MeasureMoment.PRE, "18:00")
        assertEquals(listOf(82.4), points(MeasureKind.WEIGHT).map { it.value })
        val at = today.atTime(6, 30).atZone(EvalFixture.zone).toInstant().toEpochMilli()
        WeightIntake(bench.store, { EvalFixture.zone }) { at }.take(listOf(HealthItem(HealthType.WEIGHT, "w1", "com.example.scale", "scale", at, null, 81.9, at)))
        assertEquals(listOf(81.9), points(MeasureKind.WEIGHT).map { it.value })
    }

    @Test fun thePeriodCutsThePointsButNotTheAverage() {
        weight(today.minusDays(28), 90.0)
        weight(today.minusDays(27), 80.0)
        assertEquals(listOf(80.0), points(MeasureKind.WEIGHT, 0, ChartPeriod.MONTH).map { it.value })
        assertEquals(listOf(85.0), points(MeasureKind.WEIGHT, 1, ChartPeriod.MONTH).map { it.value })
        assertEquals(2, points(MeasureKind.WEIGHT, 0, ChartPeriod.QUARTER).size)
    }

    @Test fun theChangeIsSaidInWords() {
        weight(today.minusWeeks(4).minusDays(2), 83.0)
        weight(today.minusWeeks(4), 84.0)
        weight(today.minusDays(1), 82.0)
        weight(today, 83.0)
        fun words() = MeasurementCharts.changes(bench.training.measurementsOf(MeasureKind.WEIGHT), today).map(TrainingTexts::weightChange)
        assertEquals(
            listOf("За 4 недели: −1 кг (среднее за 7 дней: было 83,5, стало 82,5)", "За 12 недель: сравнить не с чем, тогда веса не было"), words(),
        )
        weight(today.minusWeeks(12), 82.5)
        assertEquals("За 12 недель: без изменений (среднее за 7 дней: было 82,5, стало 82,5)", words().last())
        assertEquals("За 4 недели: нет веса за последние 7 дней", TrainingTexts.weightChange(WeightChange(4, 80.0, null)))
    }

    @Test fun theTapeHasOnePointAWeek() {
        val monday = LocalDate.of(2026, 11, 9)
        enter(monday, MeasureKind.WAIST, 92.0, MeasureMoment.OTHER)
        enter(monday.plusDays(6), MeasureKind.WAIST, 91.0, MeasureMoment.OTHER)
        enter(monday.plusDays(7), MeasureKind.WAIST, 90.0, MeasureMoment.OTHER)
        enter(monday.plusDays(7), MeasureKind.WAIST, 90.5, MeasureMoment.OTHER, "08:00")
        assertEquals(listOf(ChartPoint(monday.plusDays(6), 91.0), ChartPoint(monday.plusDays(7), 90.5)), points(MeasureKind.WAIST))
        assertEquals(1, chart(MeasureKind.WAIST).chart!!.series.size)
    }

    @Test fun pulseAndFeelingAreTwoLines() {
        listOf(MeasureKind.PULSE to (70.0 to 120.0), MeasureKind.FEELING to (3.0 to 4.0)).forEach { (kind, values) ->
            enter(today.minusDays(2), kind, values.first, MeasureMoment.PRE, "18:00")
            enter(today.minusDays(2), kind, values.second, MeasureMoment.POST, "19:00")
            val chart = chart(kind).chart!!
            assertEquals(listOf("До тренировки", "После тренировки"), chart.series.map { it.name })
            assertEquals(listOf(values.first, values.second), chart.series.map { it.points.single().value })
            assertTrue(chart.whole)
        }
        assertEquals(1.0..5.0, chart(MeasureKind.FEELING).chart!!.range)
        assertNull(chart(MeasureKind.PULSE).chart!!.range)
    }

    @Test fun aKindWithNoEntriesShowsALineOfText() {
        MeasurementCharts.KINDS.forEach { kind ->
            ChartPeriod.values().forEach { period ->
                val result = chart(kind, period)
                assertNull(result.chart)
                assertEquals(TrainingTexts.noMeasurements(kind), result.empty)
            }
        }
        weight(today.minusWeeks(6), 81.0)
        assertEquals("За 4 недели записей нет. Выберите период длиннее.", chart(MeasureKind.WEIGHT, ChartPeriod.MONTH).empty)
        assertNotNull(chart(MeasureKind.WEIGHT, ChartPeriod.QUARTER).chart)
        assertEquals(MeasureKind.values().toSet(), MeasurementCharts.KINDS.toSet())
    }

    /** Values are never logged: the code that has them makes no log call at all. */
    @Test fun nothingHereWritesToALog() {
        val call = Regex("""\bLog\s*\.|\bprint(ln)?\s*\(|printStackTrace|System\s*\.\s*(out|err)|Timber""")
        assertTrue(call.containsMatchIn("""Log.d("x", "${'$'}{item.value}")"""))
        listOf(
            "ChartGeometry.kt", "MeasurementCharts.kt", "ExerciseHistory.kt", "Ui.kt", "Training.kt", "TrainingTab.kt",
            "TrainingTexts.kt", "TrainingBot.kt", "TrainingViews.kt", "Measurements.kt",
        ).forEach { assertFalse(it, call.containsMatchIn(File("src/main/java/kz/lifeops/phone/$it").readText())) }
    }
}
