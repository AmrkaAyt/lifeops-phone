package kz.lifeops.phone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

enum class ReportKind { MORNING, WEEKLY }

data class ReportTimes(
    val morning: LocalTime = LocalTime.of(9, 0),
    val weekly: LocalTime = LocalTime.of(20, 0),
    val weeklyDay: DayOfWeek = DayOfWeek.SUNDAY,
) {
    companion object {
        /** "09:00" → 09:00; anything else is null so a typo cannot silence reports. */
        fun parseTime(value: String): LocalTime? = runCatching {
            val (h, m) = value.trim().split(':').map { it.toInt() }
            LocalTime.of(h, m)
        }.getOrNull()
    }
}

/** A report that should go out now, for the slot on [slot]. */
data class DueReport(val kind: ReportKind, val slot: LocalDate)

/**
 * When the morning (daily) and weekly reports fire. Slots are identified by
 * their date; the phone remembers the last slot sent for each kind.
 *
 * A missed slot (phone off at 09:00) fires once on the next check, unless the
 * next slot of the same kind has already come: then that one fires instead,
 * so a report is never sent twice and old ones are not backfilled.
 */
object ReportSchedule {

    /** The most recent slot at or before [now]. */
    fun latestSlot(kind: ReportKind, now: ZonedDateTime, times: ReportTimes): LocalDate = when (kind) {
        ReportKind.MORNING -> {
            val today = now.toLocalDate()
            if (!now.toLocalTime().isBefore(times.morning)) today else today.minusDays(1)
        }
        ReportKind.WEEKLY -> {
            val candidate = now.toLocalDate().with(TemporalAdjusters.previousOrSame(times.weeklyDay))
            if (candidate == now.toLocalDate() && now.toLocalTime().isBefore(times.weekly)) candidate.minusWeeks(1) else candidate
        }
    }

    /**
     * Reports due at [now]. [lastSent] is the last slot sent per kind; a kind
     * with none yet is not due (call [initialMarks] when the bot is first
     * turned on, so it does not send last week's report at once).
     */
    fun due(now: ZonedDateTime, times: ReportTimes, lastSent: Map<ReportKind, LocalDate?>): List<DueReport> =
        ReportKind.values().mapNotNull { kind ->
            val last = lastSent[kind] ?: return@mapNotNull null
            val slot = latestSlot(kind, now, times)
            if (slot.isAfter(last)) DueReport(kind, slot) else null
        }

    fun initialMarks(now: ZonedDateTime, times: ReportTimes): Map<ReportKind, LocalDate> =
        ReportKind.values().associateWith { latestSlot(it, now, times) }

    /** The next moment a report becomes due, for the alarm. */
    fun nextFire(now: ZonedDateTime, times: ReportTimes): ZonedDateTime {
        val morningToday = now.with(times.morning).withSecond(0).withNano(0)
        val morning = if (morningToday.isAfter(now)) morningToday else morningToday.plusDays(1)
        val weeklyThisWeek = now.with(TemporalAdjusters.nextOrSame(times.weeklyDay)).with(times.weekly).withSecond(0).withNano(0)
        val weekly = if (weeklyThisWeek.isAfter(now)) weeklyThisWeek else weeklyThisWeek.plusWeeks(1)
        return if (morning.isBefore(weekly)) morning else weekly
    }
}
