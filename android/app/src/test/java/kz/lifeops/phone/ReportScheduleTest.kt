package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ReportScheduleTest {
    private val times = ReportTimes()
    private fun at(date: String, time: String) = ZonedDateTime.of(LocalDate.parse(date), LocalTime.parse(time), ZoneOffset.ofHours(5))
    private fun d(date: String) = LocalDate.parse(date)

    @Test
    fun morningIsDueAtNineOnce() {
        val sent = mapOf(ReportKind.MORNING to d("2026-11-24"), ReportKind.WEEKLY to d("2026-11-22"))
        assertTrue(ReportSchedule.due(at("2026-11-25", "08:59"), times, sent).isEmpty())
        assertEquals(listOf(DueReport(ReportKind.MORNING, d("2026-11-25"))), ReportSchedule.due(at("2026-11-25", "09:00"), times, sent))
        val after = sent + (ReportKind.MORNING to d("2026-11-25"))
        assertTrue(ReportSchedule.due(at("2026-11-25", "15:00"), times, after).isEmpty())
    }

    @Test
    fun missedMorningFiresOnNextStartTheSameDay() {
        // Phone off from 08:00 to 13:00.
        val sent = mapOf(ReportKind.MORNING to d("2026-11-24"), ReportKind.WEEKLY to d("2026-11-22"))
        assertEquals(listOf(DueReport(ReportKind.MORNING, d("2026-11-25"))), ReportSchedule.due(at("2026-11-25", "13:00"), times, sent))
    }

    @Test
    fun missedMorningIsNotSentAfterTheNextOneIsDue() {
        // Off for two days: only today's report goes out, not yesterday's.
        val sent = mapOf(ReportKind.MORNING to d("2026-11-23"), ReportKind.WEEKLY to d("2026-11-22"))
        assertEquals(listOf(DueReport(ReportKind.MORNING, d("2026-11-25"))), ReportSchedule.due(at("2026-11-25", "09:30"), times, sent))
        // Before today's 09:00 the latest slot is yesterday's: that one, once.
        assertEquals(listOf(DueReport(ReportKind.MORNING, d("2026-11-24"))), ReportSchedule.due(at("2026-11-25", "07:00"), times, sent))
    }

    @Test
    fun weeklyOnSundayEvening() {
        val sent = mapOf(ReportKind.MORNING to d("2026-11-29"), ReportKind.WEEKLY to d("2026-11-22"))
        assertTrue(ReportSchedule.due(at("2026-11-29", "19:59"), times, sent).isEmpty())
        assertEquals(listOf(DueReport(ReportKind.WEEKLY, d("2026-11-29"))), ReportSchedule.due(at("2026-11-29", "20:00"), times, sent))
        // Missed on Sunday, phone back on Monday: sent once.
        assertEquals(DueReport(ReportKind.WEEKLY, d("2026-11-29")), ReportSchedule.due(at("2026-11-30", "08:00"), times, sent).single { it.kind == ReportKind.WEEKLY })
    }

    @Test
    fun nothingIsBackfilledWhenTheBotIsFirstTurnedOn() {
        val now = at("2026-11-25", "12:00")
        assertTrue(ReportSchedule.due(now, times, emptyMap()).isEmpty())
        val marks = ReportSchedule.initialMarks(now, times)
        assertEquals(d("2026-11-25"), marks[ReportKind.MORNING])
        assertEquals(d("2026-11-22"), marks[ReportKind.WEEKLY])
        assertTrue(ReportSchedule.due(now, times, marks).isEmpty())
        assertNull(ReportSchedule.due(at("2026-11-26", "09:01"), times, marks).firstOrNull { it.kind == ReportKind.WEEKLY })
    }

    @Test
    fun nextFire() {
        assertEquals(at("2026-11-25", "09:00"), ReportSchedule.nextFire(at("2026-11-25", "08:00"), times))
        assertEquals(at("2026-11-26", "09:00"), ReportSchedule.nextFire(at("2026-11-25", "09:00"), times))
        assertEquals(at("2026-11-29", "20:00"), ReportSchedule.nextFire(at("2026-11-29", "12:00"), times))
        assertEquals(at("2026-11-30", "09:00"), ReportSchedule.nextFire(at("2026-11-29", "20:00"), times))
    }

    @Test
    fun configurableTimes() {
        val custom = ReportTimes(morning = LocalTime.of(7, 30), weekly = LocalTime.of(18, 0))
        val sent = mapOf(ReportKind.MORNING to d("2026-11-24"), ReportKind.WEEKLY to d("2026-11-22"))
        assertEquals(1, ReportSchedule.due(at("2026-11-25", "07:30"), custom, sent).size)
        assertEquals(LocalTime.of(7, 5), ReportTimes.parseTime("07:05"))
        assertNull(ReportTimes.parseTime("25:00"))
        assertNull(ReportTimes.parseTime("утром"))
    }
}
