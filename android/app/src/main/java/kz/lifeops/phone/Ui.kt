package kz.lifeops.phone

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The app's colours for the light or the dark theme. */
class Palette(dark: Boolean) {
    val bg = if (dark) 0xFF0E1014.toInt() else 0xFFF4F5F9.toInt()
    val surface = if (dark) 0xFF181B21.toInt() else 0xFFFFFFFF.toInt()
    val surfaceAlt = if (dark) 0xFF23272F.toInt() else 0xFFECEEF3.toInt()
    val text = if (dark) 0xFFECEEF3.toInt() else 0xFF12141A.toInt()
    val muted = if (dark) 0xFF9AA1AE.toInt() else 0xFF6B7280.toInt()
    val primary = if (dark) 0xFF8B8CFF.toInt() else 0xFF4F46E5.toInt()
    val onPrimary = if (dark) 0xFF0E1014.toInt() else 0xFFFFFFFF.toInt()
    val primarySoft = if (dark) 0xFF262A45.toInt() else 0xFFEEEFFF.toInt()
    val positive = if (dark) 0xFF34D399.toInt() else 0xFF059669.toInt()
    val warning = if (dark) 0xFFFBBF24.toInt() else 0xFFD97706.toInt()
    val warningSoft = if (dark) 0xFF3A2E12.toInt() else 0xFFFFF4E0.toInt()
    val negative = if (dark) 0xFFF87171.toInt() else 0xFFDC2626.toInt()
    val divider = if (dark) 0xFF2A2F38.toInt() else 0xFFE7E9EF.toInt()
    val heroStart = if (dark) 0xFF3B36C4.toInt() else 0xFF4F46E5.toInt()
    val heroEnd = if (dark) 0xFF6D28D9.toInt() else 0xFF7C3AED.toInt()
    val ripple = if (dark) 0x33FFFFFF else 0x1F000000
}

/** An icon and a colour per standard category; custom ones get their first letter. */
object CategoryStyle {
    private val icons = mapOf(
        "groceries" to "🛒", "food" to "☕", "transport" to "🚕", "shopping" to "🛍️",
        "subscriptions" to "🔁", "utilities" to "💡", "healthcare" to "💊", "entertainment" to "🎬",
        "travel" to "✈️", "transfers" to "👤", "own_transfer" to "🔄", "fees" to "🧾",
        "cash" to "💵", "loans" to "🏦", "other" to "📦", "income" to "💼",
        "incoming" to "📥", "refund" to "↩️", "cashback" to "🎁",
    )
    private val colors = mapOf(
        "groceries" to 0xFF10B981, "food" to 0xFFF59E0B, "transport" to 0xFF3B82F6, "shopping" to 0xFFEC4899,
        "subscriptions" to 0xFF8B5CF6, "utilities" to 0xFF06B6D4, "healthcare" to 0xFFEF4444, "entertainment" to 0xFFF97316,
        "travel" to 0xFF0EA5E9, "transfers" to 0xFF6366F1, "own_transfer" to 0xFF64748B, "fees" to 0xFF78716C,
        "cash" to 0xFF22C55E, "loans" to 0xFFA855F7, "other" to 0xFF94A3B8, "income" to 0xFF10B981,
        "incoming" to 0xFF14B8A6, "refund" to 0xFF84CC16, "cashback" to 0xFFEAB308,
    ).mapValues { it.value.toInt() }
    private val spare = listOf(0xFF0EA5E9, 0xFFF43F5E, 0xFF8B5CF6, 0xFF14B8A6, 0xFFF59E0B, 0xFF6366F1).map { it.toInt() }

    fun icon(id: String?, label: String): String = when (id) {
        null -> "?"
        else -> icons[id] ?: label.trim().take(1).uppercase(Locale("ru")).ifEmpty { "•" }
    }

    fun color(id: String?, palette: Palette): Int = when (id) {
        null -> palette.warning
        else -> colors[id] ?: spare[Math.floorMod(id.hashCode(), spare.size)]
    }
}

enum class Weight(val value: Int) { REGULAR(400), MEDIUM(500), BOLD(700) }

enum class Icon { CHART, ASK, LIST, DUMBBELL, SLIDERS }

/** Small line icons drawn in code, so the app needs no image resources. */
class IconDrawable(private val icon: Icon, color: Int, private val sizePx: Int) : Drawable() {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }

    override fun draw(canvas: Canvas) {
        val u = bounds.width() / 24f
        stroke.strokeWidth = 1.9f * u
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        fun r(l: Float, t: Float, rr: Float, b: Float) = RectF(l * u, t * u, rr * u, b * u)
        when (icon) {
            Icon.CHART -> {
                canvas.drawRoundRect(r(4f, 12f, 8f, 20f), 1.6f * u, 1.6f * u, fill)
                canvas.drawRoundRect(r(10f, 5f, 14f, 20f), 1.6f * u, 1.6f * u, fill)
                canvas.drawRoundRect(r(16f, 9f, 20f, 20f), 1.6f * u, 1.6f * u, fill)
            }
            Icon.ASK -> {
                val bubble = Path().apply {
                    addRoundRect(r(3f, 4f, 21f, 17f), 4f * u, 4f * u, Path.Direction.CW)
                }
                canvas.drawPath(bubble, stroke)
                val tail = Path().apply {
                    moveTo(8f * u, 17f * u); lineTo(7.5f * u, 21f * u); lineTo(12f * u, 17f * u)
                }
                canvas.drawPath(tail, stroke)
                listOf(8f, 12f, 16f).forEach { canvas.drawCircle(it * u, 10.5f * u, 1.3f * u, fill) }
            }
            Icon.LIST -> {
                listOf(6.5f, 12f, 17.5f).forEach { y ->
                    canvas.drawCircle(4.5f * u, y * u, 1.4f * u, fill)
                    canvas.drawLine(9f * u, y * u, 20f * u, y * u, stroke)
                }
            }
            Icon.DUMBBELL -> {
                canvas.drawLine(7f * u, 12f * u, 17f * u, 12f * u, stroke)
                listOf(7f, 17f).forEach { canvas.drawLine(it * u, 6.5f * u, it * u, 17.5f * u, stroke) }
                listOf(3.5f, 20.5f).forEach { canvas.drawLine(it * u, 9.5f * u, it * u, 14.5f * u, stroke) }
            }
            Icon.SLIDERS -> {
                canvas.drawLine(4f * u, 7f * u, 6.5f * u, 7f * u, stroke)
                canvas.drawLine(11.5f * u, 7f * u, 20f * u, 7f * u, stroke)
                canvas.drawCircle(9f * u, 7f * u, 2.5f * u, stroke)
                canvas.drawLine(4f * u, 17f * u, 12.5f * u, 17f * u, stroke)
                canvas.drawLine(17.5f * u, 17f * u, 20f * u, 17f * u, stroke)
                canvas.drawCircle(15f * u, 17f * u, 2.5f * u, stroke)
            }
        }
        canvas.restore()
    }

    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { stroke.colorFilter = colorFilter; fill.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * An account's balance over days as a line with a soft fill. Estimated days
 * (after the last printed balance) are drawn dashed. The lowest and highest
 * values are labelled.
 */
class BalanceChart(
    context: Context,
    private val ui: Ui,
    private val days: List<BalanceDay>,
    private val format: (Long) -> String,
) : View(context) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ui.dpf(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ui.p.primary
    }
    private val dashed = Paint(line).apply { pathEffect = android.graphics.DashPathEffect(floatArrayOf(ui.dpf(6f), ui.dpf(5f)), 0f) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.p.muted; textSize = ui.sp(11f) }
    private val zero = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ui.p.divider; strokeWidth = ui.dpf(1f) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ui.dp(170))
    }

    override fun onDraw(canvas: Canvas) {
        if (days.size < 2) return
        val top = ui.dpf(18f)
        val bottom = height - ui.dpf(18f)
        // The scale hugs the values; zero shows only when the balance goes below it.
        val low = days.minOf { it.minor }
        val high = days.maxOf { it.minor }
        val pad = ((high - low) / 6).coerceAtLeast(1)
        val min = if (low < 0) low - pad else (low - pad).coerceAtLeast(0)
        val max = (high + pad / 2).coerceAtLeast(min + 1)
        fun x(i: Int) = i * width.toFloat() / (days.size - 1)
        fun y(value: Long) = bottom - (value - min).toFloat() / (max - min) * (bottom - top)
        if (min < 0) canvas.drawLine(0f, y(0), width.toFloat(), y(0), zero)
        val area = Path().apply {
            moveTo(0f, bottom)
            days.forEachIndexed { i, day -> lineTo(x(i), y(day.minor)) }
            lineTo(width.toFloat(), bottom)
            close()
        }
        fill.shader = android.graphics.LinearGradient(0f, top, 0f, bottom, ui.withAlpha(ui.p.primary, 0.22f), ui.withAlpha(ui.p.primary, 0f), android.graphics.Shader.TileMode.CLAMP)
        canvas.drawPath(area, fill)
        for (i in 1 until days.size) {
            val paint = if (days[i].exact) line else dashed
            canvas.drawLine(x(i - 1), y(days[i - 1].minor), x(i), y(days[i].minor), paint)
        }
        val highest = days.indices.maxBy { days[it].minor }
        val lowest = days.indices.minBy { days[it].minor }
        fun mark(i: Int, above: Boolean) {
            val text = format(days[i].minor)
            val w = label.measureText(text)
            val tx = (x(i) - w / 2).coerceIn(0f, width - w)
            val ty = if (above) y(days[i].minor) - ui.dpf(6f) else y(days[i].minor) + ui.dpf(14f)
            canvas.drawText(text, tx, ty.coerceIn(label.textSize, height.toFloat() - ui.dpf(2f)), label)
            canvas.drawCircle(x(i), y(days[i].minor), ui.dpf(3.5f), line.let { Paint(it).apply { style = Paint.Style.FILL } })
        }
        mark(highest, above = true)
        if (lowest != highest) mark(lowest, above = false)
    }
}

/** Lays children out in rows, wrapping to the next row when one is full (chips). */
class FlowLayout(context: Context, private val gapH: Int, private val gapV: Int) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            child.measure(MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x > 0 && x + child.measuredWidth > maxWidth) {
                x = 0
                y += rowHeight + gapV
                rowHeight = 0
            }
            x += child.measuredWidth + gapH
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowHeight + paddingTop + paddingBottom)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxWidth = r - l - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            if (x > 0 && x + child.measuredWidth > maxWidth) {
                x = 0
                y += rowHeight + gapV
                rowHeight = 0
            }
            child.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + child.measuredWidth, paddingTop + y + child.measuredHeight)
            x += child.measuredWidth + gapH
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
    }
}

/** A rounded progress bar. */
class ProgressView(context: Context, private val fraction: Float, private val color: Int, private val track: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val radius = h / 2
        paint.color = track
        canvas.drawRoundRect(0f, 0f, width.toFloat(), h, radius, radius, paint)
        val f = fraction.coerceIn(0f, 1f)
        if (f > 0f) {
            paint.color = color
            canvas.drawRoundRect(0f, 0f, (width * f).coerceAtLeast(h), h, radius, radius, paint)
        }
    }
}

/** A value against its goal: full at the goal, with a line at each of its marks. */
class GoalBarView(context: Context, private val ui: Ui, private val bar: GoalBar) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ui.dp(14))
    }

    override fun onDraw(canvas: Canvas) {
        val top = ui.dpf(2f)
        val bottom = height - top
        val radius = (bottom - top) / 2
        paint.color = ui.p.surfaceAlt
        canvas.drawRoundRect(0f, top, width.toFloat(), bottom, radius, radius, paint)
        if (bar.fraction > 0f) {
            paint.color = if (bar.fraction >= 1f) ui.p.positive else ui.p.primary
            canvas.drawRoundRect(0f, top, (width * bar.fraction).coerceAtLeast(bottom - top), bottom, radius, radius, paint)
        }
        paint.color = ui.p.text
        bar.marks.filter { it < bar.goal }.forEach { mark ->
            val x = width * mark.toFloat() / bar.goal
            canvas.drawRect(x - ui.dpf(1f), 0f, x + ui.dpf(1f), height.toFloat(), paint)
        }
    }
}

/** Spending per day as rounded bars; today and the biggest day stand out. */
class DayChart(
    context: Context,
    private val ui: Ui,
    private val days: List<Pair<LocalDate, Long>>,
    private val today: LocalDate,
    /** A tap on a day with spending; null makes the chart static. */
    private val onDay: ((LocalDate) -> Unit)? = null,
) : View(context) {
    init {
        if (onDay != null) {
            isClickable = true
            setOnTouchListener { view, event ->
                if (event.action == android.view.MotionEvent.ACTION_UP && days.isNotEmpty()) {
                    val index = (event.x / width * days.size).toInt().coerceIn(0, days.lastIndex)
                    val (day, amount) = days[index]
                    if (amount > 0) {
                        view.performClick()
                        onDay.invoke(day)
                    }
                }
                true
            }
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ui.p.muted
        textSize = ui.sp(11f)
        textAlign = Paint.Align.CENTER
    }
    private val weekday = DateTimeFormatter.ofPattern("EE", Locale("ru"))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ui.dp(150))
    }

    override fun onDraw(canvas: Canvas) {
        if (days.isEmpty()) return
        val n = days.size
        val labelSpace = ui.dpf(20f)
        val chartH = height - labelSpace
        val gap = if (n > 14) ui.dpf(3f) else ui.dpf(8f)
        val barW = ((width - gap * (n - 1)) / n).coerceAtLeast(1f)
        val max = days.maxOf { it.second }.coerceAtLeast(1L)
        val radius = (barW / 2).coerceAtMost(ui.dpf(6f))
        days.forEachIndexed { i, (day, amount) ->
            val x = i * (barW + gap)
            val isMax = amount == max && amount > 0
            if (amount > 0) {
                val h = (chartH * amount / max).coerceAtLeast(ui.dpf(4f))
                paint.color = when {
                    day == today || isMax -> ui.p.primary
                    else -> ui.withAlpha(ui.p.primary, 0.45f)
                }
                canvas.drawRoundRect(x, chartH - h, x + barW, chartH, radius, radius, paint)
            } else {
                paint.color = ui.p.divider
                canvas.drawRoundRect(x, chartH - ui.dpf(4f), x + barW, chartH, radius, radius, paint)
            }
            val show = n <= 14 || i == 0 || i == n - 1 || (day.dayOfMonth % 7 == 0 && i in 2 until n - 3)
            if (show) {
                val text = if (n <= 7) day.format(weekday) else day.dayOfMonth.toString()
                label.color = if (day == today) ui.p.primary else ui.p.muted
                val half = label.measureText(text) / 2
                canvas.drawText(text, (x + barW / 2).coerceIn(half, width - half), height - ui.dpf(4f), label)
            }
        }
    }
}

/** What the canvas charts share: their paints, and a tap that picks a mark. */
abstract class ChartView(context: Context, protected val ui: Ui) : View(context) {
    protected val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint().apply { color = ui.p.divider; strokeWidth = ui.dpf(1f) }
    private val goalLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ui.p.muted
        strokeWidth = ui.dpf(1.5f)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(ui.dpf(6f), ui.dpf(4f)), 0f)
    }
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Called with a tap's place; the view redraws itself after it. */
    protected abstract fun tapped(x: Float, y: Float)

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.action == android.view.MotionEvent.ACTION_UP) {
            performClick()
            tapped(event.x, event.y)
            invalidate()
        }
        return true
    }

    protected fun textWidth(text: String, sp: Float): Float = letters.apply { textSize = ui.sp(sp) }.measureText(text)

    /** Writes [text] around [center], kept within the view; with [halo] lines behind it do not cross it. Returns where it ends. */
    protected fun write(canvas: Canvas, text: String, center: Float, baseline: Float, sp: Float, color: Int, halo: Boolean = false): Float {
        val w = textWidth(text, sp)
        val x = (center - w / 2).coerceIn(0f, (width - w).coerceAtLeast(0f))
        if (halo) {
            letters.style = Paint.Style.STROKE
            letters.strokeWidth = ui.dpf(3f)
            letters.color = ui.p.surface
            canvas.drawText(text, x, baseline, letters)
            letters.style = Paint.Style.FILL
        }
        letters.color = color
        canvas.drawText(text, x, baseline, letters)
        return x + w
    }

    protected fun tickText(value: Double): String = TrainingTexts.number(value)

    /** The room the value labels take on the left. */
    protected fun gutter(scale: ValueScale): Float = scale.ticks.maxOf { textWidth(tickText(it), TICK_SP) } + ui.dpf(8f)

    protected fun drawScale(canvas: Canvas, scale: ValueScale, frame: ChartFrame) = scale.ticks.forEach { tick ->
        val y = scale.y(tick, frame)
        canvas.drawLine(frame.left, y, width.toFloat(), y, grid)
        write(canvas, tickText(tick), 0f, y + ui.sp(TICK_SP) * 0.35f, TICK_SP, ui.p.muted)
    }

    protected fun drawGoal(canvas: Canvas, goal: Double, y: Float, frame: ChartFrame) {
        canvas.drawPath(Path().apply { moveTo(frame.left, y); lineTo(width.toFloat(), y) }, goalLine)
        write(canvas, "цель ${tickText(goal)}", width.toFloat(), y - ui.dpf(4f), TICK_SP, ui.p.muted, halo = true)
    }

    /** The line above the chart: what was tapped, or that it can be. */
    protected fun drawPicked(canvas: Canvas, picked: String?, hint: String) =
        write(canvas, picked ?: hint, width / 2f, ui.sp(12f), if (picked != null) 13f else TICK_SP, if (picked != null) ui.p.text else ui.p.muted)

    protected companion object {
        const val TICK_SP = 11f
        val RUSSIAN = Locale("ru")
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", RUSSIAN)
        val DAY_AND_YEAR: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", RUSSIAN)
    }
}

/** A [LineChart]: its first and last values are written out, a tap on a point shows its date and value. */
class LineChartView(context: Context, ui: Ui, private val chart: LineChart) : ChartView(context, ui) {
    private val scale = ValueScale.of(
        chart.series.flatMap { it.points }.map { it.value } + listOfNotNull(chart.goal), chart.range, whole = chart.whole,
    )
    private var frame = ChartFrame(0f, 0f, 0f, 0f)
    private var geometry: LineGeometry? = null
    private var picked: PlottedPoint? = null

    init {
        // For a screen reader: the same first and last values that are written on the chart.
        contentDescription = chart.series.filter { it.points.isNotEmpty() }.joinToString("; ", prefix = "График. ") { series ->
            val points = series.points.sortedBy { it.date }
            "${series.name}: " + listOf(points.first(), points.last()).distinct().joinToString(" → ") { "${it.date.format(DAY_AND_YEAR)} ${TrainingTexts.number(it.value, 1)}" }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ui.dp(210))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Above the frame: the tapped point's line and a value's label; under it: a value's label and the dates.
        frame = ChartFrame(gutter(scale) + ui.dpf(6f), ui.sp(16f) + ui.dpf(18f), w - ui.dpf(8f), h - ui.sp(TICK_SP) - ui.dpf(22f))
        geometry = LineGeometry(chart.series.map { it.points }, frame, scale, chart.goal)
        picked = null
    }

    override fun tapped(x: Float, y: Float) {
        picked = geometry?.hit(x, y, ui.dpf(24f))
    }

    private fun color(series: Int) = if (chart.series[series].accent) ui.p.primary else ui.p.muted

    override fun onDraw(canvas: Canvas) {
        val geometry = geometry ?: return
        drawScale(canvas, scale, frame)
        chart.goal?.let { drawGoal(canvas, it, geometry.goalY ?: return@let, frame) }
        drawDates(canvas, geometry)
        val chosen = picked
        if (chosen != null) {
            stroke.color = ui.p.muted
            stroke.strokeWidth = ui.dpf(1f)
            canvas.drawLine(chosen.x, frame.top, chosen.x, frame.bottom, stroke)
        }
        // The one to be found first goes on top.
        chart.series.indices.sortedBy { chart.series[it].accent }.forEach { drawSeries(canvas, it, geometry.plotted[it]) }
        labelEnds(canvas, geometry)
        if (chosen != null) marker(canvas, chosen, ui.dpf(6f), hollow = false)
        drawPicked(canvas, chosen?.let(::describe), "Нажмите на точку: дата и значение")
    }

    private fun describe(point: PlottedPoint): String {
        val name = chart.series[point.series].name.takeIf { chart.series.size > 1 }?.let { " · $it" }.orEmpty()
        return "${point.point.date.format(DAY_AND_YEAR)}$name: ${valueText(point)} ${chart.unit}".trim()
    }

    /** A value as it was entered; one that was worked out (an average) to one digit. */
    private fun valueText(point: PlottedPoint) = TrainingTexts.number(point.point.value, if (chart.series[point.series].style == ChartStyle.LINE) 1 else 2)

    private fun drawDates(canvas: Canvas, geometry: LineGeometry) {
        val ticks = geometry.dateTicks()
        val format = if (ticks.first().date.year == ticks.last().date.year) DAY else DateTimeFormatter.ofPattern("dd.MM.yy", RUSSIAN)
        var end = Float.NEGATIVE_INFINITY
        ticks.forEach { tick ->
            val text = tick.date.format(format)
            if (tick.x - textWidth(text, TICK_SP) / 2 < end + ui.dpf(4f)) return@forEach
            end = write(canvas, text, tick.x, height - ui.dpf(4f), TICK_SP, ui.p.muted)
        }
    }

    private fun drawSeries(canvas: Canvas, index: Int, points: List<PlottedPoint>) {
        val series = chart.series[index]
        if (series.style != ChartStyle.DOTS && points.size > 1) {
            stroke.color = color(index)
            stroke.strokeWidth = ui.dpf(2f)
            canvas.drawPath(Path().apply { points.forEachIndexed { i, it -> if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }, stroke)
        }
        // A line of one point would not be seen without its marker.
        if (series.style == ChartStyle.LINE && points.size > 1) return
        val radius = ui.dpf(if (points.size > MANY) 2f else 4f)
        points.forEach { marker(canvas, it, radius, hollow = !series.accent && points.size <= MANY) }
    }

    private fun marker(canvas: Canvas, point: PlottedPoint, radius: Float, hollow: Boolean) {
        fill.color = ui.p.surface
        if (radius >= ui.dpf(3f)) canvas.drawCircle(point.x, point.y, radius + ui.dpf(2f), fill)
        if (hollow) {
            stroke.color = color(point.series)
            stroke.strokeWidth = ui.dpf(2f)
            canvas.drawCircle(point.x, point.y, radius - ui.dpf(1f), stroke)
        } else {
            fill.color = color(point.series)
            canvas.drawCircle(point.x, point.y, radius, fill)
        }
    }

    /** The first and last value of each series; an average beside its own points is left to a tap. Of two at one end the higher is written above. */
    private fun labelEnds(canvas: Canvas, geometry: LineGeometry) {
        val lines = geometry.plotted.filterIndexed { index, points -> points.isNotEmpty() && (chart.series.size == 1 || chart.series[index].style != ChartStyle.LINE) }
        fun label(point: PlottedPoint, others: List<PlottedPoint>) {
            val above = others.none { it.y < point.y || it.y == point.y && it.series < point.series }
            write(canvas, valueText(point), point.x, if (above) point.y - ui.dpf(9f) else point.y + ui.dpf(9f) + ui.sp(9f), 12f, ui.p.text, halo = true)
        }
        lines.forEach { points -> label(points.last(), lines.filter { it !== points }.map { it.last() }) }
        lines.forEach { points ->
            // Two labels on one place can not be read; the last one stands.
            if (points.last().x - points.first().x > ui.dpf(44f)) label(points.first(), lines.filter { it !== points }.map { it.first() })
        }
    }

    private companion object {
        /** More points than this get small dots. */
        const val MANY = 40
    }
}

/** Bars by week, from [values] by Monday; a tap on a week shows its date and value. */
class WeekBarsView(
    context: Context, ui: Ui, private val values: Map<LocalDate, Double>, private val unit: String, private val goal: Double?, private val whole: Boolean,
) : ChartView(context, ui) {
    private var frame = ChartFrame(0f, 0f, 0f, 0f)
    private var geometry: WeekBarsGeometry? = null
    private var picked: WeekBar? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), ui.dp(180))

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val scale = ValueScale.of(values.values + listOfNotNull(goal), fromZero = true, whole = whole)
        frame = ChartFrame(gutter(scale), ui.sp(16f) + ui.dpf(14f), w.toFloat(), h - ui.sp(TICK_SP) - ui.dpf(10f))
        geometry = WeekBarsGeometry(values, frame, ui.dpf(24f), ui.dpf(2f), goal, whole)
        picked = null
    }

    override fun tapped(x: Float, y: Float) {
        picked = geometry?.hit(x)
    }

    override fun onDraw(canvas: Canvas) {
        val geometry = geometry ?: return
        drawScale(canvas, geometry.scale, frame)
        geometry.bars.filter { (it.value ?: 0.0) > 0 }.forEach { bar ->
            fill.color = if (picked == null || picked == bar) ui.p.primary else ui.withAlpha(ui.p.primary, 0.45f)
            val r = minOf(ui.dpf(4f), (bar.right - bar.left) / 2)
            canvas.drawPath(Path().apply {
                addRoundRect(RectF(bar.left, bar.top, bar.right, frame.bottom), floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW)
            }, fill)
        }
        goal?.let { drawGoal(canvas, it, geometry.goalY ?: return@let, frame) }
        geometry.labelled(4).forEach { write(canvas, it.monday.format(DAY), it.center, height - ui.dpf(4f), TICK_SP, ui.p.muted) }
        drawPicked(canvas, picked?.let(::describe), "Нажмите на неделю: дата и значение")
    }

    private fun describe(bar: WeekBar): String {
        val value = bar.value?.let { "${tickText(it)} $unit".trim() } ?: BotTexts.NO_DATA
        return "${bar.monday.format(DAY)} – ${bar.monday.plusDays(6).format(DAY_AND_YEAR)}: $value"
    }
}

/**
 * A month as days in seven columns. A day in [marks] has up to four marks, each
 * always on its own place with its own colour from [colors]: filled when set, a
 * faint dot when not. A day that is not in [marks] has none.
 */
class MonthGridView(
    context: Context, ui: Ui, private val month: java.time.YearMonth, private val today: LocalDate,
    private val marks: Map<LocalDate, List<Boolean>>, private val colors: List<Int>, private val onDay: ((LocalDate) -> Unit)?,
) : ChartView(context, ui) {
    private var geometry = grid(0f)

    private fun grid(width: Float) = MonthGeometry(month, width, ui.dpf(44f), ui.sp(16f))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), geometry.height.toInt())

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        geometry = grid(w.toFloat())
    }

    override fun tapped(x: Float, y: Float) {
        geometry.hit(x, y)?.let { onDay?.invoke(it.date) }
    }

    override fun onDraw(canvas: Canvas) {
        java.time.DayOfWeek.values().forEachIndexed { column, day ->
            val center = width * (column + 0.5f) / MonthGeometry.COLUMNS
            write(canvas, day.getDisplayName(java.time.format.TextStyle.SHORT, RUSSIAN), center, ui.sp(11f), TICK_SP, ui.p.muted)
        }
        geometry.cells.forEach { cell ->
            val center = (cell.left + cell.right) / 2
            if (cell.date == today) {
                fill.color = ui.p.primarySoft
                canvas.drawRoundRect(cell.left + ui.dpf(1f), cell.top + ui.dpf(1f), cell.right - ui.dpf(1f), cell.bottom - ui.dpf(1f), ui.dpf(10f), ui.dpf(10f), fill)
            }
            write(canvas, cell.date.dayOfMonth.toString(), center, cell.top + ui.sp(18f), 13f, if (cell.date > today) ui.p.muted else ui.p.text)
            val set = marks[cell.date]?.take(MonthGeometry.MAX_MARKS) ?: return@forEach
            MonthGeometry.marks(cell, set.size, ui.dpf(9f)).forEachIndexed { slot, x ->
                fill.color = if (set[slot]) colors[slot] else ui.withAlpha(ui.p.muted, 0.35f)
                canvas.drawCircle(x, cell.bottom - ui.dpf(9f), ui.dpf(if (set[slot]) 3.5f else 1.5f), fill)
            }
        }
    }
}

/**
 * The app's design kit: views built in code (the project has no layout
 * resources), styled with one palette that follows the system's dark mode.
 */
class Ui(private val context: Context) {
    val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    val p = Palette(dark)
    private val density = context.resources.displayMetrics.density
    private val scaledDensity = context.resources.displayMetrics.scaledDensity

    fun dp(value: Int): Int = (value * density).toInt()
    fun dpf(value: Float): Float = value * density
    @Suppress("DEPRECATION")
    fun sp(value: Float): Float = value * scaledDensity

    fun withAlpha(color: Int, alpha: Float): Int = (color and 0x00FFFFFF) or ((alpha * 255).toInt() shl 24)

    fun rounded(color: Int, radiusDp: Float, strokeColor: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dpf(radiusDp)
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    fun ripple(content: Drawable?, radiusDp: Float = 0f): Drawable =
        RippleDrawable(ColorStateList.valueOf(p.ripple), content, if (radiusDp > 0) rounded(Color.WHITE, radiusDp) else ColorDrawable(Color.WHITE))

    fun matchWrap(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = dp(top)
        bottomMargin = dp(bottom)
    }

    fun weighted(weight: Float = 1f, start: Int = 0, end: Int = 0) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight).apply {
        marginStart = dp(start)
        marginEnd = dp(end)
    }

    // --- text ---------------------------------------------------------------

    fun text(value: CharSequence, size: Float = 15f, color: Int = p.text, weight: Weight = Weight.REGULAR) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = Typeface.create(Typeface.DEFAULT, weight.value, false)
        setLineSpacing(0f, 1.1f)
    }

    fun muted(value: CharSequence, size: Float = 13f) = text(value, size, p.muted)

    /** Tabular figures, so amounts line up. */
    fun amount(value: CharSequence, size: Float, color: Int = p.text, weight: Weight = Weight.BOLD) =
        text(value, size, color, weight).apply { fontFeatureSettings = "tnum" }

    fun screenTitle(title: String, subtitle: String? = null) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), dp(12), dp(4), dp(16))
        addView(text(title, 30f, weight = Weight.BOLD).apply { letterSpacing = -0.01f })
        if (subtitle != null) addView(muted(subtitle, 15f).apply { setPadding(0, dp(2), 0, 0) })
    }

    /** "‹ Отчёт" above a screen opened from another one. */
    fun backBar(label: String, onClick: () -> Unit) = text("‹  $label", 16f, p.primary, Weight.MEDIUM).apply {
        setPadding(dp(8), dp(10), dp(12), dp(10))
        background = ripple(null, 12f)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        setOnClickListener { onClick() }
    }

    fun sectionLabel(value: String) = text(value, 13f, p.muted, Weight.MEDIUM).apply {
        letterSpacing = 0.03f
        setPadding(dp(4), dp(20), dp(4), dp(8))
    }

    // --- containers -----------------------------------------------------------

    fun card(paddingDp: Int = 16, color: Int = p.surface) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(color, 20f)
        setPadding(dp(paddingDp), dp(paddingDp - 2), dp(paddingDp), dp(paddingDp - 2))
        layoutParams = matchWrap(bottom = 12)
    }

    fun heroCard() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(p.heroStart, p.heroEnd)).apply { cornerRadius = dpf(24f) }
        setPadding(dp(20), dp(20), dp(20), dp(20))
        layoutParams = matchWrap(top = 4, bottom = 12)
    }

    /** A card's title with an optional action on the right. */
    fun cardTitle(title: String, action: String? = null, onAction: (() -> Unit)? = null) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(4), 0, dp(8))
        addView(text(title, 17f, weight = Weight.BOLD), weighted())
        if (action != null && onAction != null) {
            addView(text(action, 14f, p.primary, Weight.MEDIUM).apply {
                setPadding(dp(10), dp(6), dp(10), dp(6))
                background = ripple(null, 10f)
                setOnClickListener { onAction() }
            })
        }
    }

    fun divider(insetStartDp: Int = 0) = View(context).apply {
        setBackgroundColor(p.divider)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (density * 0.75f).toInt().coerceAtLeast(1)).apply { marginStart = dp(insetStartDp) }
    }

    fun empty(emoji: String, title: String, body: String) = card(24).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        addView(text(emoji, 40f).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)) })
        addView(text(title, 17f, weight = Weight.BOLD).apply { gravity = Gravity.CENTER })
        addView(muted(body, 14f).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(8)) })
    }

    // --- controls ---------------------------------------------------------------

    /** A pill-shaped segmented control. */
    fun segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        background = rounded(p.surfaceAlt, 14f)
        setPadding(dp(4), dp(4), dp(4), dp(4))
        layoutParams = matchWrap(bottom = 4)
        options.forEachIndexed { index, label ->
            val on = index == selected
            addView(text(label, 14f, if (on) p.text else p.muted, if (on) Weight.MEDIUM else Weight.REGULAR).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), dp(9), dp(8), dp(9))
                background = if (on) rounded(p.surface, 10f) else ripple(null, 10f)
                if (on) elevation = dpf(1f)
                setOnClickListener { if (!on) onSelect(index) }
            }, weighted())
        }
    }

    fun chip(label: String, outlined: Boolean = false, onClick: () -> Unit) = text(label, 14f, if (outlined) p.text else p.primary, Weight.MEDIUM).apply {
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = ripple(if (outlined) rounded(Color.TRANSPARENT, 99f, p.divider) else rounded(p.primarySoft, 99f), 99f)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) }
        setOnClickListener { onClick() }
    }

    /** Chips that wrap onto as many rows as they need. */
    fun chipFlow(chips: List<View>) = FlowLayout(context, dp(8), dp(8)).apply {
        layoutParams = matchWrap(top = 6, bottom = 4)
        chips.forEach(::addView)
    }

    fun chipRow(chips: List<View>) = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        layoutParams = matchWrap(top = 4, bottom = 4)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            chips.forEach(::addView)
        })
    }

    private fun button(label: String, fg: Int, bg: Drawable?, onClick: (View) -> Unit) = text(label, 15f, fg, Weight.MEDIUM).apply {
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(13), dp(16), dp(13))
        background = ripple(bg, 14f)
        layoutParams = matchWrap(top = 6, bottom = 6)
        setOnClickListener(onClick)
    }

    fun primaryButton(label: String, onClick: (View) -> Unit) = button(label, p.onPrimary, rounded(p.primary, 14f), onClick)

    fun tonalButton(label: String, onClick: (View) -> Unit) = button(label, p.primary, rounded(p.primarySoft, 14f), onClick)

    fun textButton(label: String, onClick: (View) -> Unit) = button(label, p.primary, null, onClick)

    fun badge(label: String, color: Int) = text(label, 11f, color, Weight.MEDIUM).apply {
        setPadding(dp(7), dp(2), dp(7), dp(2))
        background = rounded(withAlpha(color, if (dark) 0.22f else 0.13f), 6f)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
    }

    fun progress(fraction: Float, color: Int, heightDp: Int = 8) = ProgressView(context, fraction, color, p.surfaceAlt).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)).apply { topMargin = dp(6) }
    }

    /** A goal as a bar: the title, "6 200 из 10 000", and its marks under it when there are any. */
    fun goalBar(title: String, bar: GoalBar) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text(title, 14f), weighted(end = 8))
            addView(amount(
                "${TrainingTexts.group(bar.value)} из ${TrainingTexts.group(bar.goal)}", 14f,
                if (bar.fraction >= 1f) p.positive else p.muted, Weight.MEDIUM,
            ))
        })
        addView(GoalBarView(context, this@Ui, bar), matchWrap(top = 4))
        if (bar.marks.isNotEmpty()) {
            addView(text(bar.marksText(), 12f, if (bar.marks.all { bar.value >= it }) p.positive else p.muted).apply { setPadding(0, dp(3), 0, 0) })
        }
    }

    /** A chart of points by date, with the names of its series under it when there are two. */
    fun lineChart(chart: LineChart) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = matchWrap(top = 4, bottom = 4)
        addView(LineChartView(context, this@Ui, chart), matchWrap())
        if (chart.series.size > 1) addView(FlowLayout(context, dp(16), dp(4)).apply {
            layoutParams = matchWrap(top = 4)
            chart.series.forEach { series ->
                // The key is drawn as the series is: a line, a dot or a ring.
                val key = when { series.style == ChartStyle.LINE -> "━ "; series.accent -> "● "; else -> "○ " }
                addView(LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    addView(text(key, 13f, if (series.accent) p.primary else p.muted))
                    addView(muted(series.name))
                })
            }
        })
    }

    /** Bars by week, [values] by Monday; weeks missing in between keep their place. No screen has it yet: it is for the weeks against their goals (ticket 27). */
    fun weekBars(values: Map<LocalDate, Double>, unit: String = "", goal: Double? = null, whole: Boolean = false): View =
        WeekBarsView(context, this, values, unit, goal, whole).apply { layoutParams = matchWrap(top = 4, bottom = 4) }

    /**
     * A month of days with up to four marks each (see [MonthGridView]). No screen has it yet: it is for the month card (ticket 27).
     * [marks] holds the days to judge, so leave the coming ones out; [colors] is one colour for each place, named by the caller beside the grid.
     */
    fun monthGrid(month: java.time.YearMonth, today: LocalDate, marks: Map<LocalDate, List<Boolean>>, colors: List<Int>, onDay: ((LocalDate) -> Unit)? = null): View =
        MonthGridView(context, this, month, today, marks, colors, onDay).apply { layoutParams = matchWrap(top = 4, bottom = 4) }

    /** A soft circle with the category's icon. */
    fun avatar(categoryId: String?, label: String, sizeDp: Int = 42): TextView {
        val color = CategoryStyle.color(categoryId, p)
        val icon = CategoryStyle.icon(categoryId, label)
        return text(icon, if (icon.length <= 2 && icon[0].isLetterOrDigit() || icon == "?") 16f else 19f, color, Weight.BOLD).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(withAlpha(color, if (dark) 0.24f else 0.14f)) }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { marginEnd = dp(12) }
        }
    }

    /** A circle in the bank's colour with its first letter. */
    fun bankAvatar(bank: String, sizeDp: Int = 42): TextView {
        val color = when (bank) {
            "kaspi" -> 0xFFF14635.toInt()
            "halyk" -> 0xFF1E8C4E.toInt()
            "freedom" -> 0xFF2DB55D.toInt()
            "forte" -> 0xFF9B2C8C.toInt()
            else -> p.muted
        }
        return text(bank.take(1).uppercase(Locale("ru")).ifEmpty { "•" }, (sizeDp * 0.4f), color, Weight.BOLD).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(withAlpha(color, if (dark) 0.24f else 0.14f)) }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { marginEnd = dp(12) }
        }
    }

    /** A neutral circle with a letter or a number. */
    fun letter(value: String, sizeDp: Int = 42) = text(value, 15f, p.muted, Weight.BOLD).apply {
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.surfaceAlt) }
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { marginEnd = dp(12) }
    }

    /** A list row: icon, title and subtitle, an amount on the right. */
    fun row(
        leading: View?,
        title: String,
        subtitle: CharSequence? = null,
        trailing: String? = null,
        trailingColor: Int = p.text,
        trailingSub: String? = null,
        badges: List<View> = emptyList(),
        onClick: (() -> Unit)? = null,
    ) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(10), 0, dp(10))
        if (leading != null) addView(leading)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 15f, weight = Weight.MEDIUM).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            if (!subtitle.isNullOrEmpty()) addView(muted(subtitle).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(1), 0, 0) })
            if (badges.isNotEmpty()) addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(5), 0, 0)
                badges.forEach(::addView)
            })
        }, weighted())
        if (trailing != null || trailingSub != null) addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(dp(12), 0, 0, 0)
            if (trailing != null) addView(amount(trailing, 15f, trailingColor, Weight.MEDIUM).apply { gravity = Gravity.END })
            if (trailingSub != null) addView(muted(trailingSub, 12f).apply { gravity = Gravity.END })
        })
        if (onClick != null) {
            background = ripple(null, 12f)
            setOnClickListener { onClick() }
        }
    }

    fun statusRow(ok: Boolean, label: String) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(7), 0, dp(7))
        val color = if (ok) p.positive else p.negative
        addView(text(if (ok) "✓" else "!", 12f, color, Weight.BOLD).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(withAlpha(color, if (dark) 0.24f else 0.14f)) }
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(12) }
        })
        addView(text(label, 14f), weighted())
    }

    fun switchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        addView(text(label, 15f), weighted())
        addView(Switch(context).apply {
            isChecked = checked
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(p.primary, if (dark) 0xFF9AA1AE.toInt() else Color.WHITE))
            trackTintList = ColorStateList(states, intArrayOf(withAlpha(p.primary, 0.45f), p.divider))
            setOnCheckedChangeListener { _, on -> onChange(on) }
        })
    }

    fun checkbox(label: CharSequence, checked: Boolean, onChange: (Boolean) -> Unit) = CheckBox(context).apply {
        text = label
        textSize = 14f
        setTextColor(p.text)
        isChecked = checked
        buttonTintList = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(p.primary, p.muted))
        setPadding(dp(8), dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, on -> onChange(on) }
    }

    fun field(hint: String, value: String, type: Int) = EditText(context).apply {
        this.hint = hint
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT or type
        isSingleLine = true
        textSize = 15f
        setTextColor(p.text)
        setHintTextColor(p.muted)
        background = rounded(p.surfaceAlt, 12f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        layoutParams = matchWrap(top = 4, bottom = 8)
    }

    /** A label above a field. */
    fun labeled(label: String, field: View) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(muted(label).apply { setPadding(dp(2), dp(6), 0, 0) })
        addView(field)
    }

    fun iconButton(label: String, onClick: () -> Unit) = text(label, 16f, p.muted, Weight.MEDIUM).apply {
        gravity = Gravity.CENTER
        background = ripple(rounded(p.surfaceAlt, 99f), 99f)
        layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginStart = dp(6) }
        setOnClickListener { onClick() }
    }

    /** One tab of the bottom bar. */
    inner class NavItem(icon: Icon, label: String, onClick: () -> Unit) {
        private val activeIcon = IconDrawable(icon, p.primary, dp(24))
        private val idleIcon = IconDrawable(icon, p.muted, dp(24))
        private val image = View(context).apply { background = idleIcon }
        private val pill = FrameLayout(context).apply {
            addView(image, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
        }
        private val badge = text("", 10f, Color.WHITE, Weight.BOLD).apply {
            gravity = Gravity.CENTER
            background = rounded(p.negative, 99f)
            setPadding(dp(5), 0, dp(5), 0)
            minWidth = dp(18)
            visibility = View.GONE
        }
        // Five tabs share the width: about 70 dp each on a 360 dp phone.
        private val title = text(label, 11f, p.muted).apply { gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val view: View = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(6), 0, dp(4))
            background = ripple(null, 16f)
            setOnClickListener { onClick() }
            addView(FrameLayout(context).apply {
                addView(pill, FrameLayout.LayoutParams(dp(56), dp(32), Gravity.CENTER))
                addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(18), Gravity.TOP or Gravity.END).apply { topMargin = 0; marginEnd = dp(2) })
            }, LinearLayout.LayoutParams(dp(64), dp(34)))
            addView(title.apply { setPadding(0, dp(3), 0, 0) })
        }

        fun select(on: Boolean) {
            image.background = if (on) activeIcon else idleIcon
            pill.background = if (on) rounded(p.primarySoft, 99f) else null
            title.setTextColor(if (on) p.text else p.muted)
            title.typeface = Typeface.create(Typeface.DEFAULT, if (on) Weight.MEDIUM.value else Weight.REGULAR.value, false)
        }

        fun count(value: Int) {
            badge.visibility = if (value > 0) View.VISIBLE else View.GONE
            badge.text = if (value > 99) "99+" else value.toString()
        }
    }
}
