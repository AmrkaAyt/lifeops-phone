package kz.lifeops.phone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

// The charts' geometry: which value, day or mark lands where. Pure, in whatever
// unit the frame is given (the views in Ui.kt give pixels and only draw it).

data class ChartPoint(val date: LocalDate, val value: Double)

/** [DOTS]: points alone. [LINE]: a line alone (an average). [BOTH]: points joined by a line. */
enum class ChartStyle { DOTS, LINE, BOTH }

/** One set of points of a chart. [accent] is the one the eye should find first; the other is drawn quieter. */
data class ChartSeries(val name: String, val points: List<ChartPoint>, val style: ChartStyle = ChartStyle.BOTH, val accent: Boolean = true)

/** What a line chart shows. Tick labels carry no [unit]; a tapped point does. */
data class LineChart(
    val series: List<ChartSeries>,
    val unit: String = "",
    val goal: Double? = null,
    /** The whole scale when it is known (a feeling from 1 to 5); else it follows the values. */
    val range: ClosedFloatingPointRange<Double>? = null,
    /** Values without a fraction get ticks without one. */
    val whole: Boolean = false,
)

/** The box the marks are drawn in; labels go around it. */
data class ChartFrame(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** A value axis from [low] to [high] with round [ticks]. */
data class ValueScale(val low: Double, val high: Double, val ticks: List<Double>) {
    fun y(value: Double, frame: ChartFrame): Float = frame.bottom - ((value - low) / (high - low)).toFloat() * frame.height

    companion object {
        private const val INTERVALS = 4
        private const val EPSILON = 1e-6

        /**
         * The round scale that holds all [values]: hugging them, or up from
         * zero for bars. Equal values get room above and below. With a [range]
         * the scale is exactly that.
         */
        fun of(values: List<Double>, range: ClosedFloatingPointRange<Double>? = null, fromZero: Boolean = false, whole: Boolean = false): ValueScale {
            var low = range?.start ?: if (fromZero) 0.0 else values.minOrNull() ?: 0.0
            var high = range?.endInclusive ?: values.maxOrNull() ?: 1.0
            if (high <= low) {
                if (!fromZero && low >= 1) low -= 1
                high += 1
            }
            val nice = niceStep((high - low) / INTERVALS)
            val step = if (whole) maxOf(1.0, nice) else nice
            if (range != null) {
                val ticks = (ceil(low / step - EPSILON).toLong()..floor(high / step + EPSILON).toLong()).map { it * step }
                return ValueScale(low, high, ticks)
            }
            val ticks = (floor(low / step + EPSILON).toLong()..ceil(high / step - EPSILON).toLong()).map { it * step }
            return ValueScale(ticks.first(), ticks.last(), ticks)
        }

        /** The smallest of 1, 2, 5 times a power of ten that is not below [raw]. */
        private fun niceStep(raw: Double): Double {
            val power = 10.0.pow(floor(log10(raw) + EPSILON))
            return listOf(1.0, 2.0, 5.0, 10.0).first { it * power >= raw - EPSILON * power } * power
        }
    }
}

data class PlottedPoint(val series: Int, val point: ChartPoint, val x: Float, val y: Float)

/** A day's place on the date axis. */
data class DateTick(val date: LocalDate, val x: Float)

/**
 * A line chart: a day is always as wide as any other, so days without a value
 * show as distance. Points on one date only stand in the middle.
 */
class LineGeometry(series: List<List<ChartPoint>>, private val frame: ChartFrame, val scale: ValueScale, goal: Double? = null) {
    private val dates = series.flatten().map { it.date }
    private val first: LocalDate? = dates.minOrNull()
    private val span: Long = first?.let { ChronoUnit.DAYS.between(it, dates.max()) } ?: 0

    /** Each series' points by date; the line joins them in this order. */
    val plotted: List<List<PlottedPoint>> = series.mapIndexed { index, points ->
        points.sortedBy { it.date }.map { PlottedPoint(index, it, x(it.date), scale.y(it.value, frame)) }
    }

    val goalY: Float? = goal?.let { scale.y(it, frame) }

    private fun x(date: LocalDate): Float =
        if (span == 0L) (frame.left + frame.right) / 2 else frame.left + frame.width * ChronoUnit.DAYS.between(first, date) / span

    /** At most [count] days spread evenly, the first and the last among them. */
    fun dateTicks(count: Int = 4): List<DateTick> {
        val from = first ?: return emptyList()
        val n = minOf(count.toLong(), span + 1).toInt()
        if (n < 2) return listOf(DateTick(from, x(from)))
        return (0 until n).map { from.plusDays((span.toDouble() * it / (n - 1)).roundToLong()) }.map { DateTick(it, x(it)) }
    }

    /** The point a tap means: the nearest within [slop], else the nearest one above or below it; null when there is none. */
    fun hit(x: Float, y: Float, slop: Float): PlottedPoint? {
        val all = plotted.flatten()
        fun distance(point: PlottedPoint) = hypot(point.x - x, point.y - y)
        return all.filter { distance(it) <= slop }.minByOrNull(::distance)
            ?: all.filter { abs(it.x - x) <= slop }.minWithOrNull(compareBy({ abs(it.x - x) }, { abs(it.y - y) }))
    }
}

/** One week's bar, [monday] its first day; [value] is null for a week without one, which is a gap. */
data class WeekBar(val monday: LocalDate, val value: Double?, val left: Float, val right: Float, val top: Float, /** The middle of the week's place, for its label. */ val center: Float)

/** Bars by week, up from zero. [values] are by Monday; the weeks missing between the first and the last keep their place. */
class WeekBarsGeometry(values: Map<LocalDate, Double>, private val frame: ChartFrame, maxBar: Float, gap: Float, goal: Double? = null, whole: Boolean = false) {
    init { require(values.keys.all { it.dayOfWeek == DayOfWeek.MONDAY }) { "a week is known by its Monday" } }

    val scale: ValueScale = ValueScale.of(values.values + listOfNotNull(goal), fromZero = true, whole = whole)

    val goalY: Float? = goal?.let { scale.y(it, frame) }

    val bars: List<WeekBar> = run {
        val first = values.keys.minOrNull() ?: return@run emptyList()
        val weeks = generateSequence(first) { it.plusWeeks(1) }.takeWhile { it <= values.keys.max() }.toList()
        val slot = frame.width / weeks.size
        val half = (slot - gap).coerceIn(minOf(1f, slot), maxBar) / 2
        weeks.mapIndexed { index, monday ->
            val center = frame.left + slot * (index + 0.5f)
            WeekBar(monday, values[monday], center - half, center + half, scale.y(values[monday] ?: 0.0, frame), center)
        }
    }

    /** The bars that get a date under them: the last, and back from it so that no more than [count] do. */
    fun labelled(count: Int): List<WeekBar> {
        if (bars.isEmpty()) return emptyList()
        val step = (bars.size + count - 1) / count
        return bars.filterIndexed { index, _ -> (bars.lastIndex - index) % step == 0 }
    }

    /** The week whose place holds [x]; null outside the frame. */
    fun hit(x: Float): WeekBar? =
        if (bars.isEmpty() || x < frame.left || x > frame.right) null
        else bars[((x - frame.left) / frame.width * bars.size).toInt().coerceAtMost(bars.lastIndex)]
}

data class DayCell(val date: LocalDate, val left: Float, val top: Float, val right: Float, val bottom: Float)

/** A month in seven columns from Monday, [top] being the room above for the weekdays' names. */
class MonthGeometry(month: YearMonth, width: Float, cellHeight: Float, top: Float = 0f) {
    private val lead = month.atDay(1).dayOfWeek.value - 1

    val rows: Int = (lead + month.lengthOfMonth() + COLUMNS - 1) / COLUMNS
    val height: Float = top + rows * cellHeight

    val cells: List<DayCell> = (1..month.lengthOfMonth()).map { day ->
        val index = lead + day - 1
        val column = index % COLUMNS
        val y = top + index / COLUMNS * cellHeight
        DayCell(month.atDay(day), width * column / COLUMNS, y, width * (column + 1) / COLUMNS, y + cellHeight)
    }

    fun hit(x: Float, y: Float): DayCell? = cells.firstOrNull { x >= it.left && x < it.right && y >= it.top && y < it.bottom }

    companion object {
        const val COLUMNS = 7
        const val MAX_MARKS = 4

        /** Where [count] marks stand across a cell, [step] apart and centred; a mark keeps its place whether or not it is set. */
        fun marks(cell: DayCell, count: Int, step: Float): List<Float> {
            val n = count.coerceIn(0, MAX_MARKS)
            val center = (cell.left + cell.right) / 2
            return (0 until n).map { center + step * (it - (n - 1) / 2f) }
        }
    }
}
