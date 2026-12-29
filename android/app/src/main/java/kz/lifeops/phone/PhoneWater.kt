package kz.lifeops.phone

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.ZonedDateTime
import kotlin.concurrent.thread

/** [Water] over the phone's database and Settings, and the places that show its count. */
object PhoneWater {
    /** The open tab, which is not drawn again by itself when a glass comes from the shade; set while it is on screen. */
    @Volatile var onScreen: (() -> Unit)? = null

    fun water(context: Context): Water {
        val app = context.applicationContext
        val settings = Settings(app)
        return Water(Store.get(app), { settings.water }, { ZonedDateTime.now() }) { changed(app) }
    }

    /** A glass or a setting changed: draws the count again everywhere. Off the main thread. A place that fails does not undo the glass. */
    fun changed(context: Context) {
        runCatching { BotService.redrawWater() }
        runCatching { WaterWidget.refresh(context) }
        runCatching { onScreen?.invoke() }
    }
}

/** «+ стакан» in the notification and a tap on the widget: one glass, with no screen opened. Not exported. */
class WaterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val source = SOURCES.firstOrNull { action(it) == intent.action } ?: return
        // The moment of the press, before the wait for a thread.
        val at = ZonedDateTime.now()
        val result = goAsync()
        thread {
            try {
                runCatching { PhoneWater.water(context).add(source, at = at) }
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        private val SOURCES = listOf(WaterSource.NOTIFICATION, WaterSource.WIDGET)

        private fun action(source: WaterSource) = "kz.lifeops.phone.water.${source.name}"

        fun press(context: Context, source: WaterSource): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, WaterReceiver::class.java).setAction(action(source)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
