package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

class ChartGeometryTest {
    private val frame = ChartFrame(20f, 10f, 220f, 110f)
    private val day = LocalDate.of(2026, 11, 2)

    private fun points(vararg values: Pair<Long, Double>) = values.map { (offset, value) -> ChartPoint(day.plusDays(offset), value) }
    private fun line(points: List<ChartPoint>, goal: Double? = null) =
        LineGeometry(listOf(points), frame, ValueScale.of(points.map { it.value } + listOfNotNull(goal)), goal)

    // --- the value scale --------------------------------------------------------------

    @Test fun ticksAreRoundAndHoldTheValues() {
        assertEquals(listOf(81.0, 81.5, 82.0, 82.5, 83.0), ValueScale.of(listOf(81.2, 82.9)).ticks)
        assertEquals(listOf(0.0, 20.0, 40.0), ValueScale.of(listOf(3.0, 40.0), whole = true).ticks.filter { it % 20 == 0.0 })
        listOf(listOf(0.02, 0.03), listOf(60.0, 185.0), listOf(999.0, 1.0), listOf(82.4, 82.5)).forEach { values ->
            val scale = ValueScale.of(values)
            assertTrue("$values ${scale.ticks}", scale.low <= values.min() + 1e-9 && scale.high >= values.max() - 1e-9 && scale.ticks.size in 2..6)
        }
    }

    @Test fun wholeValuesGetNoFractionsAndAKnownRangeIsKept() {
        assertEquals(listOf(37.0, 38.0, 39.0), ValueScale.of(listOf(37.0, 39.0), whole = true).ticks)
        val feeling = ValueScale.of(listOf(3.0, 4.0), range = 1.0..5.0, whole = true)
        assertEquals(1.0, feeling.low, 0.0)
        assertEquals(5.0, feeling.high, 0.0)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0), feeling.ticks)
    }

    @Test fun equalValuesHaveRoomAboveAndBelow() {
        val scale = ValueScale.of(listOf(82.4, 82.4, 82.4))
        assertTrue(scale.low < 82.4 && scale.high > 82.4)
        line(points(0L to 82.4, 1L to 82.4)).plotted.single().forEach { assertTrue(it.y > frame.top && it.y < frame.bottom) }
        assertEquals(0.0, ValueScale.of(listOf(0.0, 0.0)).low, 0.0)
        assertTrue(ValueScale.of(emptyList()).high > 0)
    }

    // --- points -------------------------------------------------------------------------

    @Test fun onePointStandsInTheMiddle() {
        val geometry = line(points(0L to 70.0))
        assertEquals(120f, geometry.plotted.single().single().x, 0f)
        assertEquals(60f, geometry.plotted.single().single().y, 0.01f)
        assertEquals(listOf(DateTick(day, 120f)), geometry.dateTicks())
    }

    @Test fun manyPointsRunFromEdgeToEdgeInTheOrderOfTheirDates() {
        val geometry = line(points(*(0L..364L).reversed().map { it to 60.0 + it % 7 }.toTypedArray()))
        val plotted = geometry.plotted.single()
        assertEquals(365, plotted.size)
        assertEquals(frame.left, plotted.first().x, 0f)
        assertEquals(frame.right, plotted.last().x, 0f)
        assertTrue(plotted.zipWithNext().all { (a, b) -> a.x < b.x })
        assertTrue(plotted.all { it.y in frame.top..frame.bottom })
        // More is higher.
        assertTrue(plotted.first { it.point.value == 66.0 }.y < plotted.first { it.point.value == 60.0 }.y)
        assertEquals(listOf(day, day.plusDays(121), day.plusDays(243), day.plusDays(364)), geometry.dateTicks().map { it.date })
    }

    @Test fun aGapOfDaysShowsAsDistance() {
        val xs = line(points(0L to 1.0, 1L to 2.0, 10L to 3.0)).plotted.single().map { it.x }
        assertEquals(listOf(20f, 40f, 220f), xs)
        assertEquals(listOf(day, day.plusDays(1)), line(points(0L to 1.0, 1L to 2.0)).dateTicks().map { it.date })
    }

    @Test fun twoSeriesShareTheAxesAndAnEmptyOneIsHarmless() {
        val before = points(0L to 70.0, 4L to 72.0)
        val after = points(2L to 120.0)
        val geometry = LineGeometry(listOf(before, after, emptyList()), frame, ValueScale.of((before + after).map { it.value }))
        assertEquals(120f, geometry.plotted[1].single().x, 0f)
        assertTrue(geometry.plotted[2].isEmpty())
        val empty = LineGeometry(listOf(emptyList()), frame, ValueScale.of(emptyList()))
        assertTrue(empty.dateTicks().isEmpty())
        assertNull(empty.hit(50f, 50f, 24f))
    }

    @Test fun theGoalIsInsideTheChart() {
        val geometry = line(points(0L to 3.0, 1L to 5.0), goal = 9.0)
        assertTrue(geometry.goalY!! in frame.top..frame.bottom)
        assertTrue(geometry.goalY!! < geometry.plotted.single().minOf { it.y })
        assertNull(line(points(0L to 3.0)).goalY)
    }

    @Test fun aTapFindsTheNearestPoint() {
        val before = points(0L to 60.0, 10L to 60.0)
        val after = points(0L to 160.0, 10L to 160.0)
        val geometry = LineGeometry(listOf(before, after), frame, ValueScale.of(listOf(60.0, 160.0)))
        val (low, high) = geometry.plotted.map { it.first() }
        assertEquals(low, geometry.hit(low.x + 5, low.y - 5, 24f))
        assertEquals(high, geometry.hit(high.x + 5, high.y + 5, 24f))
        // Above or below a point, but nearer to the higher one.
        assertEquals(high, geometry.hit(high.x + 3, (high.y + low.y) / 2 - 10, 24f))
        assertNull(geometry.hit(120f, 60f, 24f))
    }

    // --- weeks -----------------------------------------------------------------------------

    @Test fun weeksWithoutAValueKeepTheirPlace() {
        val geometry = WeekBarsGeometry(mapOf(day to 4.0, day.plusWeeks(3) to 2.0), frame, maxBar = 24f, gap = 2f, goal = 4.0, whole = true)
        assertEquals(listOf(4.0, null, null, 2.0), geometry.bars.map { it.value })
        assertEquals(listOf(45f, 95f, 145f, 195f), geometry.bars.map { it.center })
        assertTrue(geometry.bars.all { it.right - it.left == 24f })
        assertEquals(0.0, geometry.scale.low, 0.0)
        assertEquals(geometry.goalY!!, geometry.bars.first().top, 0f)
        assertEquals(frame.bottom, geometry.bars[1].top, 0f)
        assertEquals((frame.bottom + geometry.bars.first().top) / 2, geometry.bars.last().top, 0.01f)
        assertEquals(day.plusWeeks(1), geometry.hit(75f)!!.monday)
        assertEquals(day.plusWeeks(3), geometry.hit(220f)!!.monday)
        assertNull(geometry.hit(5f))
    }

    @Test fun manyWeeksFitAndOnlySomeAreLabelled() {
        val geometry = WeekBarsGeometry((0L..59L).associate { day.plusWeeks(it) to 3.0 }, frame, maxBar = 24f, gap = 2f)
        assertTrue(geometry.bars.zipWithNext().all { (a, b) -> a.right < b.left })
        assertEquals(4, geometry.labelled(4).size)
        assertEquals(geometry.bars.last(), geometry.labelled(4).last())
        assertTrue(WeekBarsGeometry(emptyMap(), frame, 24f, 2f).let { it.bars.isEmpty() && it.labelled(4).isEmpty() && it.hit(50f) == null })
    }

    // --- the month ---------------------------------------------------------------------------

    @Test fun aMonthMayStartOnAnyWeekday() {
        val starts = (1..12).map { YearMonth.of(2026, it) }.associateBy { it.atDay(1).dayOfWeek }
        assertEquals(DayOfWeek.values().toSet(), starts.keys)
        starts.forEach { (weekday, month) ->
            val geometry = MonthGeometry(month, width = 700f, cellHeight = 40f, top = 16f)
            assertEquals(month.lengthOfMonth(), geometry.cells.size)
            geometry.cells.forEach { assertEquals("$it", (it.date.dayOfWeek.value - 1) * 100f, it.left, 0.01f) }
            assertEquals(16f, geometry.cells.first().top, 0f)
            assertEquals(geometry.height, geometry.cells.last().bottom, 0f)
            // Every Monday but the first day begins a row.
            geometry.cells.zipWithNext().forEach { (a, b) -> assertEquals(b.date.dayOfWeek == DayOfWeek.MONDAY, b.top > a.top) }
            if (weekday != DayOfWeek.MONDAY) assertNull(geometry.hit(5f, 20f))
            geometry.cells.forEach { assertEquals(it, geometry.hit(it.left + 50f, it.top + 20f)) }
        }
        assertEquals(4, MonthGeometry(YearMonth.of(2027, 2), 700f, 40f).rows)
        assertEquals(6, MonthGeometry(YearMonth.of(2026, 8), 700f, 40f).rows)
        assertNull(MonthGeometry(YearMonth.of(2026, 8), 700f, 40f, top = 16f).hit(550f, 5f))
    }

    @Test fun marksAreCentredAndKeepTheirPlaces() {
        val cell = DayCell(day, 100f, 0f, 200f, 40f)
        assertEquals(listOf(135f, 145f, 155f, 165f), MonthGeometry.marks(cell, 4, 10f))
        assertEquals(listOf(150f), MonthGeometry.marks(cell, 1, 10f))
        assertEquals(4, MonthGeometry.marks(cell, 9, 10f).size)
        assertTrue(MonthGeometry.marks(cell, 0, 10f).isEmpty())
    }

    @Test fun theGeometryHasNoAndroidInIt() =
        listOf("ChartGeometry.kt", "MeasurementCharts.kt", "ExerciseHistory.kt").forEach {
            assertFalse(it, File("src/main/java/kz/lifeops/phone/$it").readText().contains("import android"))
        }
}
