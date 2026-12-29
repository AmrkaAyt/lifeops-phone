package kz.lifeops.phone

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.SystemClock
import java.time.ZoneId
import kotlin.concurrent.thread

/**
 * NFC places on the phone (ticket 11): taps from [TagActivity], the
 * significant-motion sensor that ends a stay when the phone is lifted, and
 * the question other features ask: is the phone on the bed now? The rules
 * are in [Stays]; this object only feeds them and stores what they decide.
 */
object Places {
    /** What a tap did. */
    sealed interface TapResult {
        /** A LifeOps tag never seen here: ask what it is. */
        data class Unknown(val id: String) : TapResult
        data class Retired(val tag: NfcTag) : TapResult
        data class Recorded(val tag: NfcTag, val step: PresenceStep, val before: PresenceState) : TapResult
    }

    private var listener: TriggerEventListener? = null

    /**
     * Whether the phone lies on the bed place now: a stay on a tag whose
     * role is the bed is open. Check-in quiet (ticket 09) and evening phone
     * (ticket 08) ask this. Reads the database: call it off the main thread.
     */
    fun isOnBedPlace(context: Context, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val store = Store.get(context)
        return Stays.isOnBed(store.presenceState(), store::tag, nowMillis)
    }

    /** A tag tapped at [nowMillis]. Off the main thread. */
    @Synchronized
    fun tap(context: Context, id: String, nowMillis: Long = System.currentTimeMillis()): TapResult {
        val store = Store.get(context)
        val tag = store.tag(id) ?: return TapResult.Unknown(id)
        if (tag.retired) return TapResult.Retired(tag)
        val before = store.presenceState()
        val step = Stays.tap(before, tag, nowMillis)
        val meal = if (step.meal) Meal.new("", nowMillis, ZoneId.systemDefault(), nowMillis) else null
        store.applyPresence(step, meal)
        if (step.armMotion) arm(context) else if (step.state.stayTagId == null) disarm(context)
        return TapResult.Recorded(tag, step, before)
    }

    /** What an unknown tag is, as the owner answered at its first tap. Off the main thread. */
    fun assign(context: Context, id: String, kind: TagKind, role: String, name: String, nowMillis: Long = System.currentTimeMillis()): NfcTag =
        Store.get(context).saveTag(NfcTag(id, kind, role, name.trim().take(NfcTag.MAX_NAME), updatedAtMillis = nowMillis), nowMillis)

    /** The phone was lifted: the open stay ends, estimated. */
    @Synchronized
    private fun lifted(context: Context, atMillis: Long) {
        val store = Store.get(context)
        val step = Stays.lifted(store.presenceState(), atMillis)
        if (step.records.isNotEmpty() || step.state != store.presenceState()) store.applyPresence(step, null)
    }

    fun hasMotionSensor(context: Context): Boolean = motionSensor(context) != null

    private fun sensorManager(context: Context) = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager

    private fun motionSensor(context: Context): Sensor? = sensorManager(context).getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)

    /**
     * Arms the significant-motion sensor once: it fires on the next real
     * movement and then disarms itself, so it is armed again after each stay
     * starts. It lives in this process: the bot's foreground service keeps
     * the process; after the process dies [rearm] restores it when the app
     * runs again, and a stay whose lift was missed ends at the next tap.
     */
    @Synchronized
    fun arm(context: Context) {
        val app = context.applicationContext
        val sensor = motionSensor(app) ?: return
        val manager = sensorManager(app)
        listener?.let { manager.cancelTriggerSensor(it, sensor) }
        val next = object : TriggerEventListener() {
            override fun onTrigger(event: TriggerEvent) {
                // The event's time is on the elapsed-realtime clock.
                val agoMillis = ((SystemClock.elapsedRealtimeNanos() - event.timestamp) / 1_000_000).coerceAtLeast(0)
                val at = System.currentTimeMillis() - agoMillis
                synchronized(this@Places) { if (listener === this) listener = null }
                thread { runCatching { lifted(app, at) } }
            }
        }
        listener = next
        manager.requestTriggerSensor(next, sensor)
    }

    @Synchronized
    fun disarm(context: Context) {
        val app = context.applicationContext
        val sensor = motionSensor(app) ?: return
        listener?.let { sensorManager(app).cancelTriggerSensor(it, sensor) }
        listener = null
    }

    /** Arms the sensor again when a stay is open and nothing listens (the process was restarted). Off the main thread. */
    fun rearm(context: Context) {
        if (listener != null) return
        if (Store.get(context).presenceState().stayTagId != null) arm(context)
    }
}
