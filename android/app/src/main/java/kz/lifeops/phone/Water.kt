package kz.lifeops.phone

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.UUID

/** Where a glass was pressed. [guarded]: Android may deliver one press twice there, so [WaterRules.isRepeat] applies. */
enum class WaterSource(val wire: String, val guarded: Boolean = false) {
    TAB("tab"),
    BOT("bot"),
    NOTIFICATION("notification", guarded = true),
    WIDGET("widget", guarded = true);

    companion object {
        fun fromWire(value: String?): WaterSource? = values().firstOrNull { it.wire == value }
    }
}

/**
 * One glass of water (CONTEXT "Glass"), a versioned entity like a workout. A
 * record is one glass whatever its amount; [amountMl] is as it was when
 * pressed, so a glass size changed later does not touch it.
 */
data class Glass(
    val id: String,
    val localDate: LocalDate,
    val drunkAtMillis: Long,
    val amountMl: Int,
    val source: WaterSource,
    val updatedAtMillis: Long,
    val deleted: Boolean = false,
) {
    companion object {
        /** What one record may hold, also the glass size in Settings. */
        val AMOUNT = 50..2_000

        /** The id of the glass one Telegram update makes: the same update again makes the same id. */
        fun idFor(key: String): String = UUID.nameUUIDFromBytes("water:$key".toByteArray(Charsets.UTF_8)).toString()
    }
}

/** The owner's water settings. The goal is a mark to aim at, not a norm. */
data class WaterSettings(
    val glassMl: Int = 250,
    val glassesPerDay: Int = 8,
    /** The last glass is "long ago" after more than this. */
    val longAgoHours: Int = 2,
    /** The line and the action in the bot's permanent notification. */
    val inNotification: Boolean = true,
) {
    /** Within what makes sense, so a typed value can not break a bar. */
    fun sane() = copy(
        glassMl = glassMl.coerceIn(Glass.AMOUNT), glassesPerDay = glassesPerDay.coerceIn(PER_DAY), longAgoHours = longAgoHours.coerceIn(HOURS),
    )

    companion object {
        val PER_DAY = 1..30
        val HOURS = 1..12
    }
}

/** Where glasses live; [Store] is the real one. An edit is stamped newer than the version it replaces (ADR-0002). */
interface WaterStore {
    /** A glass whose id is there already is left as it is. */
    fun saveGlass(glass: Glass)
    fun editGlass(glass: Glass, nowMillis: Long): Glass
    /** Also a deleted one. */
    fun glass(id: String): Glass?
    /** Glasses not deleted with a local date in [from, toInclusive], oldest first. */
    fun glasses(from: LocalDate, toInclusive: LocalDate): List<Glass>
}

/** Today's water as every place shows it. */
data class WaterDay(
    val count: Int,
    val goal: Int,
    /** Whole hours since the last glass of today; null when there is none. */
    val hoursAgo: Int?,
    /** The state the second colour and the notification's words stand for ([WaterRules.longAgo]). */
    val longAgo: Boolean,
) {
    val bar: GoalBar get() = GoalBar(count, goal)
}

/** The rules of water, from rows already read. Pure. */
object WaterRules {
    /** The day's quiet hours, 22:00–08:00: no state is "long ago" in them. */
    private val MORNING = LocalTime.of(8, 0)
    private val NIGHT = LocalTime.of(22, 0)
    private const val HOUR_MILLIS = 60 * 60 * 1000L
    /** Two presses of one place this close are one. */
    const val REPEAT_MILLIS = 1_000L

    /** Milliseconds since the last glass of [now]'s day; null when there is none. */
    fun sinceLast(glasses: List<Glass>, now: ZonedDateTime): Long? =
        glasses.filter { it.localDate == now.toLocalDate() }.maxOfOrNull { it.drunkAtMillis }
            ?.let { (now.toInstant().toEpochMilli() - it).coerceAtLeast(0) }

    /** More than [hours] since the last glass of today, or since 08:00 when there is none; never in the quiet hours. */
    fun longAgo(glasses: List<Glass>, now: ZonedDateTime, hours: Int): Boolean {
        val time = now.toLocalTime()
        if (time < MORNING || time >= NIGHT) return false
        val waited = sinceLast(glasses, now)
            ?: (now.toInstant().toEpochMilli() - now.toLocalDate().atTime(MORNING).atZone(now.zone).toInstant().toEpochMilli())
        return waited > hours * HOUR_MILLIS
    }

    fun day(glasses: List<Glass>, now: ZonedDateTime, settings: WaterSettings) = WaterDay(
        count = glasses.count { it.localDate == now.toLocalDate() },
        goal = settings.glassesPerDay,
        hoursAgo = sinceLast(glasses, now)?.let { (it / HOUR_MILLIS).toInt() },
        longAgo = longAgo(glasses, now, settings.longAgoHours),
    )

    /** Days of the week from [monday] with at least [goal] glasses. */
    fun daysReached(glasses: List<Glass>, monday: LocalDate, goal: Int): Int =
        glasses.filter { it.localDate in monday..monday.plusDays(6) }.groupBy { it.localDate }.count { it.value.size >= goal }

    /** The same press delivered again: a glass of [source] within [REPEAT_MILLIS] of [atMillis]. */
    fun isRepeat(glasses: List<Glass>, source: WaterSource, atMillis: Long): Boolean =
        glasses.any { it.source == source && Math.abs(it.drunkAtMillis - atMillis) <= REPEAT_MILLIS }
}

/**
 * Everything done with glasses. The tab, the bot, the notification and the
 * widget all come through here, so they show one count; [changed] tells the
 * other places to draw it again. No Android in it.
 *
 * It reads the database: call it off the main thread.
 */
class Water(
    private val store: WaterStore,
    private val settings: () -> WaterSettings,
    private val now: () -> ZonedDateTime,
    private val changed: () -> Unit = {},
) {
    fun today(): LocalDate = now().toLocalDate()

    fun day(): WaterDay {
        val at = now()
        return WaterRules.day(store.glasses(at.toLocalDate(), at.toLocalDate()), at, settings())
    }

    /** Days with the goal reached in the week from [monday]. */
    fun daysReached(monday: LocalDate): Int =
        WaterRules.daysReached(store.glasses(monday, monday.plusDays(6)), monday, settings().glassesPerDay)

    /**
     * One press is one glass, of the size in Settings unless [amountMl] is
     * given. Null when it is a press already counted: the same [key] (a
     * Telegram update), or a repeat from a guarded place.
     */
    fun add(source: WaterSource, amountMl: Int? = null, key: String? = null, at: ZonedDateTime = now()): Glass? {
        val amount = amountMl ?: settings().glassMl
        require(amount in Glass.AMOUNT) { "the amount is out of range" }
        val millis = at.toInstant().toEpochMilli()
        val date = at.toLocalDate()
        val added = synchronized(LOCK) {
            if (source.guarded && WaterRules.isRepeat(store.glasses(date.minusDays(1), date), source, millis)) return null
            val id = key?.let(Glass::idFor) ?: UUID.randomUUID().toString()
            if (store.glass(id) != null) return null
            Glass(id, date, millis, amount, source, millis).also(store::saveGlass)
        }
        changed()
        return added
    }

    /** The glass that update made, also when it was taken back since; null when it made none. */
    fun stored(key: String): Glass? = store.glass(Glass.idFor(key))

    /** Takes back the last glass of today, wherever it was pressed; null when there is none. */
    fun undoLast(): Glass? = remove { store.glasses(today(), today()).maxByOrNull { it.drunkAtMillis } }

    /** Takes back that glass; null when it is gone. */
    fun undo(id: String): Glass? = remove { store.glass(id)?.takeIf { !it.deleted } }

    private fun remove(find: () -> Glass?): Glass? {
        val removed = synchronized(LOCK) { find()?.let { store.editGlass(it.copy(deleted = true), now().toInstant().toEpochMilli()) } } ?: return null
        changed()
        return removed
    }

    companion object {
        /** The bot, the app and the receivers write from different threads. */
        private val LOCK = Any()
    }
}
