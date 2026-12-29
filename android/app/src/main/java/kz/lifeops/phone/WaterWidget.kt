package kz.lifeops.phone

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.widget.RemoteViews
import kotlin.concurrent.thread

/**
 * The home-screen widget of water: a ring with today's glasses; a tap adds
 * one ([WaterReceiver]). Drawn again when a glass is added anywhere on the
 * phone and by the system's periodic update. It is one picture: what is on it
 * and where are [WaterFace] and [RingGeometry].
 */
class WaterWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = later { draw(context, manager, ids) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        later { draw(context, manager, intArrayOf(id)) }

    /** The database is read off the main thread. */
    private fun later(work: () -> Unit) {
        val result = goAsync()
        thread {
            try {
                runCatching(work)
            } finally {
                result?.finish()
            }
        }
    }

    companion object {
        private const val TRACK_ALPHA = 0x40000000

        /** Off the main thread. */
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, WaterWidget::class.java))
            if (ids.isNotEmpty()) draw(context, manager, ids)
        }

        private fun draw(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val day = PhoneWater.water(context).day()
            ids.forEach { id ->
                val form = WaterForm.of(manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0))
                manager.updateAppWidget(id, views(context, WaterFace.of(day, form), form))
            }
        }

        private fun views(context: Context, face: WaterFace, form: WaterForm) = RemoteViews(context.packageName, R.layout.water_widget).apply {
            val density = context.resources.displayMetrics.density
            fun picture(dark: Boolean) = picture(face, RingGeometry(form, form.heightDp * density), Palette(dark))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Both at once: the launcher takes the one of its theme, also when it changes later.
                setIcon(R.id.water_widget, "setImageIcon", Icon.createWithBitmap(picture(dark = false)), Icon.createWithBitmap(picture(dark = true)))
            } else {
                val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                setImageViewBitmap(R.id.water_widget, picture(dark = night == Configuration.UI_MODE_NIGHT_YES))
            }
            setContentDescription(R.id.water_widget, face.spoken)
            setOnClickPendingIntent(R.id.water_widget, WaterReceiver.press(context, WaterSource.WIDGET))
        }

        private fun picture(face: WaterFace, at: RingGeometry, colours: Palette): Bitmap {
            val bitmap = Bitmap.createBitmap(at.width.toInt(), at.height.toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = colours.surface
            canvas.drawRoundRect(0f, 0f, at.width, at.height, at.corner, at.corner, paint)

            val ring = RectF(at.centre - at.radius, at.centre - at.radius, at.centre + at.radius, at.centre + at.radius)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = at.stroke
            val colour = when (face.colour) { RingColour.USUAL -> colours.primary; RingColour.LONG_AGO -> colours.warning }
            // The whole ring has a pale tint of the colour, so it is seen with no glass today as well.
            paint.color = (colour and 0x00FFFFFF) or TRACK_ALPHA
            canvas.drawArc(ring, 0f, 360f, false, paint)
            paint.color = colour
            paint.strokeCap = Paint.Cap.ROUND
            if (face.sweep > 0f) canvas.drawArc(ring, RingGeometry.START, face.sweep, false, paint)

            paint.style = Paint.Style.FILL
            paint.color = colours.text
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = at.insideSize(face.inside)
            canvas.drawText(face.inside, at.centre, at.centre - (paint.ascent() + paint.descent()) / 2, paint)

            paint.textAlign = Paint.Align.LEFT
            paint.textSize = at.besideSize
            face.beside.forEachIndexed { index, line ->
                val middle = at.centre + (index - (face.beside.size - 1) / 2f) * at.lineHeight
                paint.typeface = if (index == 0) Typeface.DEFAULT else Typeface.DEFAULT_BOLD
                paint.color = if (index == 0) colours.muted else colours.text
                canvas.drawText(line, at.besideLeft, middle - (paint.ascent() + paint.descent()) / 2, paint)
            }
            return bitmap
        }
    }
}
