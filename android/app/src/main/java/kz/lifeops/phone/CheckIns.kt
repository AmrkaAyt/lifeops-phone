package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/** A check-in window: a check-in goes out once at a random moment in [from, to). */
data class CheckInWindow(val from: LocalTime, val to: LocalTime)

/**
 * The check-in windows (ADR-0013), a setting: 10–12, 15–17, 20–22 by default.
 * The first window is the morning one, which also asks how the owner slept.
 */
data class CheckInTimes(val windows: List<CheckInWindow> = DEFAULT) {
    /** "10:00-12:00, 15:00-17:00, 20:00-22:00", as the setting stores it. */
    fun format(): String = windows.joinToString(", ") { "%02d:%02d-%02d:%02d".format(it.from.hour, it.from.minute, it.to.hour, it.to.minute) }

    companion object {
        val DEFAULT = listOf(
            CheckInWindow(LocalTime.of(10, 0), LocalTime.of(12, 0)),
            CheckInWindow(LocalTime.of(15, 0), LocalTime.of(17, 0)),
            CheckInWindow(LocalTime.of(20, 0), LocalTime.of(22, 0)),
        )
        const val DEFAULT_TEXT = "10:00-12:00, 15:00-17:00, 20:00-22:00"

        /**
         * Parses the setting. Null on anything odd (a typo, an empty or
         * backwards window, overlapping windows, more than five), so a typo
         * cannot silence or flood check-ins: the caller keeps the old value.
         */
        fun parse(value: String): CheckInTimes? {
            val parts = value.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size > 5) return null
            val windows = parts.map { part ->
                val bounds = part.split('-', '–').map { it.trim() }
                if (bounds.size != 2) return null
                val from = ReportTimes.parseTime(bounds[0]) ?: return null
                val to = ReportTimes.parseTime(bounds[1]) ?: return null
                if (!to.isAfter(from)) return null
                CheckInWindow(from, to)
            }
            if (windows.zipWithNext().any { (a, b) -> b.from.isBefore(a.to) }) return null
            return CheckInTimes(windows)
        }
    }
}

/** The 1–5 scales. [code] is what callback data and payloads carry. */
enum class CheckInScale(val code: String, val key: String, val label: String) {
    MOOD("m", "mood", "Настроение"),
    ENERGY("e", "energy", "Энергия"),
    HUNGER("h", "hunger", "Голод"),
    STRESS("s", "stress", "Стресс"),
    SLEEP("z", "sleep", "Как спал");

    companion object {
        fun byCode(code: String) = values().firstOrNull { it.code == code }
    }
}

/**
 * Quiet signals (ADR-0013): no check-in while Do Not Disturb is on or the
 * phone lies on the bed place (NFC places, ticket 11: [PhoneQuiet] asks
 * [Places.isOnBedPlace]; called from [CheckIns.tick] only, off the main
 * thread, since it reads the database).
 */
interface QuietSignals {
    fun doNotDisturb(): Boolean
    fun isOnBedPlace(): Boolean = false
}

/** Where the check-in state lives between restarts: the bot_state table on the phone. */
interface CheckInStateStore {
    fun load(): String?
    fun save(value: String)
}

/** A check-in to send now; mark it with [CheckIns.markSent] once Telegram took it. */
data class CheckInMessage(val ref: String, val text: String, val buttons: List<List<TgButton>>)

/** What one scheduler pass asks of the bot: messages to send, and old keyboards to remove. */
data class CheckInTick(val send: List<CheckInMessage>, val closedMessageIds: List<Long>)

/** What a button press did. */
sealed interface CheckInPress {
    /** Kept; the keyboard shows the answers so far. */
    data class Saved(val scale: CheckInScale, val value: Int, val buttons: List<List<TgButton>>) : CheckInPress
    /** The last row answered: recorded and closed. */
    object Completed : CheckInPress
    /** Closed (answered, expired) or unknown: «опрос закрыт». */
    object Closed : CheckInPress
}

/**
 * Check-ins (ADR-0013): the scheduler, the answers and the pause, over a
 * state store, the collected log and a clock the caller passes in.
 *
 * When a day starts (the first pass on a new date) each window gets one
 * random moment, kept in the state so a restart neither re-rolls nor sends
 * twice. A window that has already ended when the day's plan is made, or
 * passes while the bot is not running or the phone dozes, sends nothing and
 * is recorded once as skipped with the reason `missed`, at its planned
 * moment (the window's start when the plan came too late to pick one):
 * skips are data (ADR-0013). Only the very first plan records nothing for
 * the windows already over: check-ins were not running before it. A pass up
 * to [LATE_MILLIS] after the moment still sends, so a moment in the window's
 * last minute is not lost between passes.
 * At the moment: paused → nothing, missed included; quiet → recorded as
 * skipped with the reason; otherwise sent. Open for [OPEN_MILLIS]; then closed and recorded,
 * as partial when some rows were answered, as skipped when none were. It is
 * never repeated. Every record is a collected `check_in` (ADR-0012).
 *
 * Not thread-safe by itself: callers on several threads hold [LOCK].
 */
class CheckIns(
    private val state: CheckInStateStore,
    private val log: CollectedLog,
    private val quiet: QuietSignals,
    private val times: () -> CheckInTimes,
    private val random: Random = Random.Default,
) {
    fun tick(now: ZonedDateTime): CheckInTick {
        val doc = load()
        val nowMillis = now.toInstant().toEpochMilli()
        val closed = mutableListOf<Long>()
        // Expiry first, so an open one from yesterday is closed before the new plan.
        doc.slots.filter { it.status == OPEN && nowMillis >= it.sentAt!! + OPEN_MILLIS }.forEach { slot ->
            close(slot, slot.sentAt!! + OPEN_MILLIS)
            slot.messageId?.let { closed += it }
        }
        val today = now.toLocalDate()
        fun pausedOn(day: LocalDate?) = day != null && doc.pausedUntil?.let { day.isBefore(it) } == true
        if (doc.day != today) {
            val first = doc.day == null
            // The old day's moments that never came while the bot ran.
            if (!pausedOn(doc.day)) doc.slots.filter { it.status == PLANNED }.forEach { skip(it, MISSED_REASON, nowMillis) }
            doc.slots.removeAll { it.status != OPEN }
            val planned = plan(today, now)
            // Windows already over today: missed, unless nothing was ever planned before.
            if (!first && !pausedOn(today)) planned.filter { it.status == MISSED }.forEach { skip(it, MISSED_REASON, nowMillis) }
            doc.slots += planned
            doc.day = today
        }
        val send = mutableListOf<CheckInMessage>()
        doc.slots.filter { it.status == PLANNED && it.at <= nowMillis }.forEach { slot ->
            when {
                pausedOn(today) -> slot.status = PAUSED
                // A pass a little late for a moment at the window's end still sends.
                nowMillis >= slot.end && nowMillis - slot.at >= LATE_MILLIS -> skip(slot, MISSED_REASON, nowMillis)
                quiet.doNotDisturb() -> skip(slot, "dnd", nowMillis)
                quiet.isOnBedPlace() -> skip(slot, "bed", nowMillis)
                else -> send += CheckInMessage(slot.ref, text(slot), buttons(slot))
            }
        }
        save(doc)
        return CheckInTick(send, closed)
    }

    /** Telegram took the message: the check-in is open from [now]. */
    fun markSent(ref: String, now: ZonedDateTime, messageId: Long?) {
        val doc = load()
        val slot = doc.slots.firstOrNull { it.ref == ref && it.status == PLANNED } ?: return
        slot.status = OPEN
        slot.sentAt = now.toInstant().toEpochMilli()
        slot.messageId = messageId
        save(doc)
    }

    /** A button: "ci:<ref>:<scale>:<value>". */
    fun press(data: String, now: ZonedDateTime): CheckInPress {
        val parts = data.split(':')
        if (parts.size != 4 || parts[0] != PREFIX) return CheckInPress.Closed
        val doc = load()
        val nowMillis = now.toInstant().toEpochMilli()
        val slot = doc.slots.firstOrNull { it.ref == parts[1] && it.status == OPEN } ?: return CheckInPress.Closed
        if (nowMillis >= slot.sentAt!! + OPEN_MILLIS) {
            close(slot, slot.sentAt!! + OPEN_MILLIS)
            save(doc)
            return CheckInPress.Closed
        }
        val scale = CheckInScale.byCode(parts[2])?.takeIf { it in scales(slot) } ?: return CheckInPress.Closed
        val value = parts[3].toIntOrNull()?.takeIf { it in 1..5 } ?: return CheckInPress.Closed
        slot.answers[scale] = value
        if (scales(slot).all { it in slot.answers }) {
            close(slot, nowMillis)
            save(doc)
            return CheckInPress.Completed
        }
        save(doc)
        return CheckInPress.Saved(scale, value, buttons(slot))
    }

    /**
     * `/pause_survey N`: no check-ins for N days counting today, so they
     * come back on today + N; 0 resumes now. An open one stays open.
     * Returns the day they come back, or null when resumed.
     */
    fun pause(days: Int, today: LocalDate): LocalDate? {
        val doc = load()
        doc.pausedUntil = if (days <= 0) null else today.plusDays(days.toLong())
        save(doc)
        return doc.pausedUntil
    }

    fun pausedUntil(today: LocalDate): LocalDate? = load().pausedUntil?.takeIf { today.isBefore(it) }

    /**
     * The next moment the scheduler has something to do (a planned moment
     * or an expiry), for the alarm; null when the plan holds nothing more.
     * The next day's plan is made by the first pass after midnight.
     */
    fun nextWake(now: ZonedDateTime): ZonedDateTime? {
        val doc = load()
        val nowMillis = now.toInstant().toEpochMilli()
        val candidates = doc.slots.mapNotNull {
            when (it.status) {
                PLANNED -> it.at
                OPEN -> it.sentAt!! + OPEN_MILLIS
                else -> null
            }
        }
        val next = candidates.minOrNull()
        val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone).toInstant().toEpochMilli()
        val at = when {
            doc.day != now.toLocalDate() -> nowMillis
            next == null -> midnight
            else -> maxOf(next, nowMillis)
        }
        return Instant.ofEpochMilli(at).atZone(now.zone)
    }

    // --- the plan ------------------------------------------------------------

    private fun plan(day: LocalDate, now: ZonedDateTime): List<Slot> {
        val nowMillis = now.toInstant().toEpochMilli()
        return times().windows.mapIndexed { index, window ->
            val start = day.atTime(window.from).atZone(now.zone).toInstant().toEpochMilli()
            val end = day.atTime(window.to).atZone(now.zone).toInstant().toEpochMilli()
            val ref = day.format(REF_DAY) + index
            if (end <= nowMillis) {
                Slot(ref, index, start, end, MISSED)
            } else {
                val from = maxOf(start, nowMillis)
                Slot(ref, index, from + random.nextLong(end - from), end, PLANNED)
            }
        }
    }

    private fun scales(slot: Slot): List<CheckInScale> =
        listOf(CheckInScale.MOOD, CheckInScale.ENERGY, CheckInScale.HUNGER, CheckInScale.STRESS) +
            listOfNotNull(CheckInScale.SLEEP.takeIf { slot.window == 0 })

    private fun text(slot: Slot): String {
        val rows = scales(slot).joinToString(", ") { it.label.lowercase() }
        return "Как вы сейчас? От 1 (мало, плохо) до 5 (много, хорошо).\nРяды сверху вниз: $rows.\nМожно ответить не на все. Открыт 2 часа."
    }

    private fun buttons(slot: Slot): List<List<TgButton>> = scales(slot).map { scale ->
        (1..5).map { value ->
            val label = if (slot.answers[scale] == value) "•$value•" else value.toString()
            TgButton(label, "$PREFIX:${slot.ref}:${scale.code}:$value")
        }
    }

    // --- records -------------------------------------------------------------

    private fun skip(slot: Slot, reason: String, nowMillis: Long) {
        slot.status = DONE
        record(slot, "skipped", reason, nowMillis)
    }

    private fun close(slot: Slot, closedAt: Long) {
        slot.status = DONE
        val complete = scales(slot).all { it in slot.answers }
        when {
            complete -> record(slot, "answered", null, closedAt)
            slot.answers.isEmpty() -> record(slot, "skipped", "unanswered", closedAt)
            else -> record(slot, "partial", null, closedAt)
        }
    }

    private fun record(slot: Slot, status: String, reason: String?, closedAt: Long) {
        log.collect(CollectedRecord.new(KIND, slot.sentAt ?: slot.at, payload(slot, status, reason, closedAt)))
    }

    private fun payload(slot: Slot, status: String, reason: String?, closedAt: Long): String {
        val scores = JSONObject()
        slot.answers.forEach { (scale, value) -> scores.put(scale.key, value) }
        return JSONObject()
            .put("check_in", slot.ref)
            .put("window", windowName(slot.window))
            .put("status", status)
            .apply { if (reason != null) put("skipped_reason", reason) }
            .put("planned_at_ms", slot.at)
            .apply { slot.sentAt?.let { put("sent_at_ms", it) } }
            .put("closed_at_ms", closedAt)
            .put("scores", scores)
            .toString()
    }

    // --- state ---------------------------------------------------------------

    private class Slot(
        val ref: String,
        val window: Int,
        val at: Long,
        val end: Long,
        var status: String,
        var sentAt: Long? = null,
        var messageId: Long? = null,
        val answers: MutableMap<CheckInScale, Int> = linkedMapOf(),
    )

    private class Doc(var day: LocalDate?, var pausedUntil: LocalDate?, val slots: MutableList<Slot>)

    private fun load(): Doc {
        val json = state.load()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Doc(null, null, mutableListOf())
        val slots = json.optJSONArray("slots") ?: JSONArray()
        return Doc(
            day = json.optString("day").takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            pausedUntil = json.optString("paused_until").takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            slots = (0 until slots.length()).map { index ->
                val s = slots.getJSONObject(index)
                val answers = linkedMapOf<CheckInScale, Int>()
                s.optJSONObject("answers")?.let { a -> a.keys().forEach { code -> CheckInScale.byCode(code)?.let { answers[it] = a.getInt(code) } } }
                Slot(
                    ref = s.getString("ref"),
                    window = s.getInt("window"),
                    at = s.getLong("at"),
                    end = s.getLong("end"),
                    status = s.getString("status"),
                    sentAt = if (s.has("sent_at")) s.getLong("sent_at") else null,
                    messageId = if (s.has("message_id")) s.getLong("message_id") else null,
                    answers = answers,
                )
            }.toMutableList(),
        )
    }

    private fun save(doc: Doc) {
        val slots = JSONArray()
        doc.slots.forEach { slot ->
            val answers = JSONObject()
            slot.answers.forEach { (scale, value) -> answers.put(scale.code, value) }
            slots.put(
                JSONObject()
                    .put("ref", slot.ref).put("window", slot.window).put("at", slot.at).put("end", slot.end)
                    .put("status", slot.status)
                    .apply { slot.sentAt?.let { put("sent_at", it) } }
                    .apply { slot.messageId?.let { put("message_id", it) } }
                    .put("answers", answers),
            )
        }
        state.save(
            JSONObject()
                .apply { doc.day?.let { put("day", it.toString()) } }
                .apply { doc.pausedUntil?.let { put("paused_until", it.toString()) } }
                .put("slots", slots)
                .toString(),
        )
    }

    companion object {
        const val KIND = "check_in"
        /** Callback prefix; the others in use are a, q, cmd, report, meal, mk, weight, sleep, fb, iv, menu, tr. */
        const val PREFIX = "ci"
        const val OPEN_MILLIS = 2 * 60 * 60 * 1000L
        /** How late after its moment a pass may still send once the window has ended. */
        const val LATE_MILLIS = 5 * 60 * 1000L
        const val MAX_PAUSE_DAYS = 365
        /** The bot_state key the phone keeps the state under. */
        const val STATE_KEY = "check_ins"
        val LOCK = Any()

        private const val PLANNED = "planned"
        private const val OPEN = "open"
        private const val DONE = "done"
        /** A window over before the first plan ever: never recorded. */
        private const val MISSED = "missed"
        /** The skipped_reason of a window that passed with no send. */
        const val MISSED_REASON = "missed"
        private const val PAUSED = "paused"
        private val REF_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyMMdd")

        fun windowName(index: Int) = when (index) {
            0 -> "morning"
            1 -> "afternoon"
            2 -> "evening"
            else -> "window_${index + 1}"
        }
    }
}
