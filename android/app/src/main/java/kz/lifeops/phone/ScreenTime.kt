package kz.lifeops.phone

import org.json.JSONObject
import java.time.Instant
import java.util.UUID

/*
 * Screen time (stage 6 spec section 5, ticket 06): app sessions, screen-on
 * periods and unlocks, built from UsageStatsManager events. This file is the
 * pure part, without Android types; [UsageCollector] reads the events and
 * stores the records. Only which app was in front and when: never what was on
 * the screen, never notifications.
 */

/** The usage events screen time is built from; every other event type is not read. */
enum class UsageKind { APP_RESUMED, APP_PAUSED, SCREEN_ON, SCREEN_OFF, UNLOCK, SHUTDOWN, STARTUP }

/** One usage event: its time, kind, and the package for app events. */
data class UsageEvent(val atMillis: Long, val kind: UsageKind, val pkg: String? = null)

/** One stretch of one app in the foreground, from start to end (CONTEXT "App session"). */
data class AppSession(val pkg: String, val startMillis: Long, val endMillis: Long)

/** A stretch with the screen on (CONTEXT "Screen-on period"). */
data class ScreenOnPeriod(val startMillis: Long, val endMillis: Long)

/**
 * Where reading stopped: events before [readUntilMillis] are done, and what
 * was still open then (an app in front, maybe paused; the screen on). The
 * next read starts from here, so a session open across two reads is written
 * once, whole, when it ends.
 */
data class UsageCursor(
    val readUntilMillis: Long,
    val openPackage: String? = null,
    val openSince: Long? = null,
    val pausedAt: Long? = null,
    val screenOnSince: Long? = null,
    val lastEventAt: Long? = null,
) {
    fun toJson(): String = JSONObject()
        .put("read_until", readUntilMillis)
        .apply {
            openPackage?.let { put("open_package", it) }
            openSince?.let { put("open_since", it) }
            pausedAt?.let { put("paused_at", it) }
            screenOnSince?.let { put("screen_on_since", it) }
            lastEventAt?.let { put("last_event_at", it) }
        }
        .toString()

    companion object {
        /** Null when there is no stored cursor or it does not parse: reading starts afresh. */
        fun fromJson(text: String?): UsageCursor? {
            if (text.isNullOrBlank()) return null
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            if (!json.has("read_until")) return null
            fun long(key: String): Long? = if (json.has(key) && !json.isNull(key)) json.optLong(key) else null
            return UsageCursor(
                readUntilMillis = json.optLong("read_until"),
                openPackage = json.optString("open_package").takeIf { json.has("open_package") && it.isNotEmpty() },
                openSince = long("open_since"),
                pausedAt = long("paused_at"),
                screenOnSince = long("screen_on_since"),
                lastEventAt = long("last_event_at"),
            )
        }
    }
}

/** What one read found: finished sessions and periods, unlocks, and the cursor for the next read. */
data class UsageRead(
    val sessions: List<AppSession>,
    val screenOn: List<ScreenOnPeriod>,
    val unlocks: List<Long>,
    val cursor: UsageCursor,
)

/**
 * Builds sessions from events. The app in front is the last one resumed: a
 * session ends when another app is resumed (at the pause if there was one,
 * else at the other app's resume, so sessions never overlap), when the
 * screen goes off or the phone shuts down. Activities of one app resumed in
 * a row are one session. A session or screen-on period is written when it
 * ends; one still open stays in the cursor.
 */
object SessionBuilder {
    fun build(events: List<UsageEvent>, cursor: UsageCursor, untilMillis: Long): UsageRead {
        val sessions = mutableListOf<AppSession>()
        val screenOn = mutableListOf<ScreenOnPeriod>()
        val unlocks = mutableListOf<Long>()
        var openPackage = cursor.openPackage
        var openSince = cursor.openSince
        var pausedAt = cursor.pausedAt
        var screenSince = cursor.screenOnSince
        var lastEventAt = cursor.lastEventAt

        fun closeSession(at: Long) {
            val pkg = openPackage
            val since = openSince
            if (pkg != null && since != null) {
                val end = minOf(pausedAt ?: at, at, since + ScreenTime.MAX_PERIOD_MILLIS)
                if (end > since) sessions += AppSession(pkg, since, end)
            }
            openPackage = null
            openSince = null
            pausedAt = null
        }

        fun closeScreen(at: Long) {
            val since = screenSince
            if (since != null) {
                val end = minOf(at, since + ScreenTime.MAX_PERIOD_MILLIS)
                if (end > since) screenOn += ScreenOnPeriod(since, end)
            }
            screenSince = null
        }

        events
            .filter { it.atMillis >= cursor.readUntilMillis && it.atMillis < untilMillis }
            .sortedBy { it.atMillis }
            .forEach { event ->
                val t = event.atMillis
                when (event.kind) {
                    UsageKind.APP_RESUMED -> {
                        val pkg = event.pkg
                        if (!pkg.isNullOrBlank()) {
                            if (pkg == openPackage) {
                                pausedAt = null
                            } else {
                                closeSession(t)
                                openPackage = pkg
                                openSince = t
                            }
                        }
                    }
                    UsageKind.APP_PAUSED -> if (event.pkg == openPackage && pausedAt == null) pausedAt = t
                    UsageKind.SCREEN_OFF -> {
                        closeSession(t)
                        closeScreen(t)
                    }
                    UsageKind.SCREEN_ON -> {
                        // On while already on: the screen-off was lost. Close what
                        // was open at the last moment known.
                        if (screenSince != null) {
                            val known = lastEventAt ?: t
                            closeSession(known)
                            closeScreen(known)
                        }
                        screenSince = t
                    }
                    UsageKind.UNLOCK -> unlocks += t
                    UsageKind.SHUTDOWN -> {
                        closeSession(t)
                        closeScreen(t)
                    }
                    UsageKind.STARTUP -> {
                        // A start without a shutdown before it: the phone died.
                        val known = lastEventAt ?: t
                        closeSession(known)
                        closeScreen(known)
                    }
                }
                lastEventAt = t
            }

        return UsageRead(
            sessions = sessions,
            screenOn = screenOn,
            unlocks = unlocks,
            cursor = UsageCursor(
                readUntilMillis = maxOf(untilMillis, cursor.readUntilMillis),
                openPackage = openPackage,
                openSince = openSince,
                pausedAt = pausedAt,
                screenOnSince = screenSince,
                lastEventAt = lastEventAt,
            ),
        )
    }
}

object ScreenTime {
    const val KIND_APP_SESSION = "app_session"
    const val KIND_SCREEN_ON_PERIOD = "screen_on_period"
    const val KIND_UNLOCK = "unlock"

    /** The full node refuses longer stretches (activity domain MaxPhonePeriod); clipped to it here. */
    const val MAX_PERIOD_MILLIS = 48 * 60 * 60 * 1000L

    /** How far back the first read looks. Android keeps event-level usage for about a week. */
    const val FIRST_READ_MILLIS = 7 * 24 * 60 * 60 * 1000L

    /**
     * UsageEvents.Event types, as numbers so this stays free of Android:
     * ACTIVITY_RESUMED 1, ACTIVITY_PAUSED 2, SCREEN_INTERACTIVE 15,
     * SCREEN_NON_INTERACTIVE 16, KEYGUARD_HIDDEN 18 (an unlock),
     * DEVICE_SHUTDOWN 26, DEVICE_STARTUP 27. Everything else, notifications
     * included, is not read.
     */
    fun kindOf(eventType: Int): UsageKind? = when (eventType) {
        1 -> UsageKind.APP_RESUMED
        2 -> UsageKind.APP_PAUSED
        15 -> UsageKind.SCREEN_ON
        16 -> UsageKind.SCREEN_OFF
        18 -> UsageKind.UNLOCK
        26 -> UsageKind.SHUTDOWN
        27 -> UsageKind.STARTUP
        else -> null
    }

    /** Where the next read starts: the cursor, or a week back on the first read (or after the clock moved back). */
    fun readFrom(cursor: UsageCursor?, nowMillis: Long): Long =
        cursor?.readUntilMillis?.takeIf { it <= nowMillis } ?: (nowMillis - FIRST_READ_MILLIS)

    /**
     * The collected records of a read. Ids come from the content, so reading
     * the same events again (a read cut off before its cursor was saved)
     * gives the same ids, which the store keeps once.
     */
    fun records(read: UsageRead): List<CollectedRecord> =
        read.sessions.map {
            record(KIND_APP_SESSION, it.startMillis, "${it.pkg}|${it.endMillis}",
                JSONObject().put("package", it.pkg).put("ended_at", iso(it.endMillis)))
        } + read.screenOn.map {
            record(KIND_SCREEN_ON_PERIOD, it.startMillis, "${it.endMillis}", JSONObject().put("ended_at", iso(it.endMillis)))
        } + read.unlocks.map { record(KIND_UNLOCK, it, "", JSONObject()) }

    private fun record(kind: String, at: Long, key: String, payload: JSONObject) = CollectedRecord(
        id = UUID.nameUUIDFromBytes("$kind|$at|$key".toByteArray(Charsets.UTF_8)).toString(),
        kind = kind,
        occurredAtMillis = at,
        payload = payload.toString(),
    )

    private fun iso(millis: Long): String = Instant.ofEpochMilli(millis).toString()
}
