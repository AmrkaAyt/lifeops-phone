package kz.lifeops.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.random.Random

/** Check-ins (ADR-0013) with a fake clock: plan, quiet, expiry, pause, answers. */
class CheckInsTest {
    private val zone = ZoneOffset.ofHours(5)
    private val state = MemoryState()
    private val log = MemoryLog()
    private val quiet = FakeQuiet()
    private var times = CheckInTimes()
    private fun checkIns(seed: Int = 1) = CheckIns(state, log, quiet, { times }, Random(seed))

    private fun at(time: String, date: String = "2026-12-10") = ZonedDateTime.of(LocalDate.parse(date), LocalTime.parse(time), zone)
    private fun payloads() = log.records.map { JSONObject(it.payload) }

    /** Runs the scheduler every minute over [from, to), sending whatever is due. Returns what went out, with the minute. */
    private fun run(c: CheckIns, from: ZonedDateTime, to: ZonedDateTime): List<Pair<ZonedDateTime, CheckInMessage>> {
        val sent = mutableListOf<Pair<ZonedDateTime, CheckInMessage>>()
        var now = from
        while (now.isBefore(to)) {
            c.tick(now).send.forEach { message ->
                sent += now to message
                c.markSent(message.ref, now, 1000L + sent.size)
            }
            now = now.plusMinutes(1)
        }
        return sent
    }

    // --- the plan ------------------------------------------------------------

    @Test fun oneCheckInPerWindowAtARandomMomentInside() {
        repeat(20) { seed ->
            state.value = null
            val sent = run(checkIns(seed), at("00:00"), at("23:59"))
            assertEquals(3, sent.size)
            val windows = CheckInTimes.DEFAULT
            sent.forEachIndexed { index, (moment, _) ->
                val time = moment.toLocalTime()
                assertTrue("$time in ${windows[index]}", !time.isBefore(windows[index].from) && !time.isAfter(windows[index].to))
            }
        }
    }

    @Test fun theMomentsDifferFromDayToDay() {
        val c = checkIns(7)
        val first = run(c, at("00:00"), at("23:59")).map { it.first.toLocalTime() }
        val second = run(c, at("00:00", "2026-12-11"), at("23:59", "2026-12-11")).map { it.first.toLocalTime() }
        assertEquals(3, second.size)
        assertTrue(first != second)
    }

    @Test fun aRestartNeitherReRollsNorSendsTwice() {
        // The plan is made at 08:00; the bot restarts (new instance, other seed) before the moment.
        checkIns(1).tick(at("08:00"))
        val planned = state.value
        val sentBefore = run(checkIns(99), at("08:01"), at("12:01"))
        assertEquals(1, sentBefore.size)
        val moment = sentBefore.single().first
        // The same moment as planned by the first instance.
        val again = CheckIns(MemoryState(planned), MemoryLog(), quiet, { times }, Random(5))
        assertEquals(moment, run(again, at("08:01"), at("12:01")).single().first)
        // After sending, a restart in the same window sends nothing more.
        assertTrue(run(checkIns(42), moment.plusMinutes(1), at("12:00")).isEmpty())
    }

    @Test fun aPlanMadeMidWindowPicksALaterMomentAndSkipsEndedWindows() {
        val sent = run(checkIns(3), at("15:30"), at("23:59"))
        assertEquals(2, sent.size)
        val first = sent[0].first.toLocalTime()
        assertTrue(first.toString(), !first.isBefore(LocalTime.of(15, 30)) && !first.isAfter(LocalTime.of(17, 0)))
        // The morning window had ended before check-ins were ever planned:
        // nothing sent and nothing recorded for it.
        assertTrue(payloads().none { it.getString("window") == "morning" })
    }

    @Test fun aWindowThatPassesWhileTheBotIsOffSendsNothingLaterAndIsRecordedOnceAsMissed() {
        val c = checkIns(4)
        c.tick(at("08:00"))
        val planned = JSONObject(state.value!!).getJSONArray("slots").getJSONObject(0).getLong("at")
        // Off (or dozing) from 08:00 to 12:30: the morning moment is gone.
        assertTrue(c.tick(at("12:30")).send.isEmpty())
        val missed = payloads().single()
        assertEquals("skipped", missed.getString("status"))
        assertEquals("missed", missed.getString("skipped_reason"))
        assertEquals("morning", missed.getString("window"))
        assertTrue(!missed.has("sent_at_ms"))
        // At the planned moment.
        assertEquals(planned, log.records.single().occurredAtMillis)
        assertEquals(2, run(c, at("12:31"), at("23:59")).size)
        // Recorded once, however many passes follow.
        assertEquals(1, payloads().count { it.getString("window") == "morning" })
    }

    @Test fun aPlanMadeLateOnALaterDayRecordsTheEndedWindowsAsMissed() {
        val c = checkIns(2)
        run(c, at("15:30"), at("23:59"))
        val before = log.records.size
        // Off from 23:59 until 16:00 the next day: the morning of the 11th was missed;
        // the afternoon window is still open at 16:00.
        run(c, at("16:00", "2026-12-11"), at("16:05", "2026-12-11"))
        val missed = payloads().drop(before).filter { it.optString("skipped_reason") == "missed" }.map { it.getString("window") }
        assertEquals(listOf("morning"), missed)
    }

    @Test fun yesterdaysUnsentMomentsAreMissedWhenTheNextDayStarts() {
        val c = checkIns(5)
        run(c, at("00:00"), at("14:00"))
        val before = log.records.size
        // Stopped at 14:00; back the next morning.
        run(c, at("08:00", "2026-12-11"), at("08:01", "2026-12-11"))
        val after = payloads().drop(before)
        assertEquals(listOf("missed", "missed"), after.map { it.getString("skipped_reason") })
        assertEquals(listOf("afternoon", "evening"), after.map { it.getString("window") })
    }

    @Test fun aPausedMissedWindowRecordsNothing() {
        val c = checkIns(4)
        c.tick(at("08:00"))
        c.pause(2, LocalDate.parse("2026-12-10"))
        c.tick(at("12:30"))
        c.tick(at("18:00", "2026-12-11"))
        assertTrue(log.records.isEmpty())
    }

    @Test fun aPassJustAfterTheWindowStillSendsAMomentFromItsLastMinute() {
        times = CheckInTimes.parse("10:00-10:01")!!
        val c = checkIns()
        c.tick(at("09:00"))
        // The next pass comes at 10:01:20, after the window ended but soon after the moment.
        assertEquals(1, c.tick(at("10:01").plusSeconds(20)).send.size)
        // Much later (the phone was off) it is missed: not sent, recorded as missed.
        state.value = null
        val d = checkIns()
        d.tick(at("09:00"))
        assertTrue(d.tick(at("10:07")).send.isEmpty())
        assertEquals(listOf("missed"), payloads().map { it.getString("skipped_reason") })
    }

    @Test fun windowsAreASetting() {
        times = CheckInTimes.parse("09:00-09:30, 13:00-13:10")!!
        val sent = run(checkIns(2), at("00:00"), at("23:59"))
        assertEquals(2, sent.size)
        assertTrue(sent[0].first.toLocalTime().isBefore(LocalTime.of(9, 31)))
        assertTrue(sent[1].first.toLocalTime().isBefore(LocalTime.of(13, 11)))
    }

    @Test fun theWindowSettingRejectsTypos() {
        assertEquals(CheckInTimes.DEFAULT, CheckInTimes.parse(CheckInTimes.DEFAULT_TEXT)!!.windows)
        assertEquals(CheckInTimes.DEFAULT_TEXT, CheckInTimes().format())
        listOf("", "10-12", "12:00-10:00", "10:00-12:00, 11:00-13:00", "10:00", "aa:bb-cc:dd", "1:00-2:00,3:00-4:00,5:00-6:00,7:00-8:00,9:00-10:00,11:00-12:00")
            .forEach { assertNull(it, CheckInTimes.parse(it)) }
    }

    // --- the message ---------------------------------------------------------

    @Test fun theMorningOneAddsSleepTheOthersHaveFourRows() {
        val sent = run(checkIns(5), at("00:00"), at("23:59")).map { it.second }
        assertEquals(5, sent[0].buttons.size)
        assertTrue(sent[0].text.contains("как спал"))
        assertEquals(4, sent[1].buttons.size)
        assertEquals(4, sent[2].buttons.size)
        sent.forEach { message ->
            message.buttons.forEach { row -> assertEquals(listOf("1", "2", "3", "4", "5"), row.map { it.text }) }
            message.buttons.flatten().forEach { button ->
                assertTrue(button.data, button.data.startsWith("ci:"))
                assertTrue(button.data, button.data.toByteArray().size <= 64)
            }
        }
        assertEquals(listOf("ci:2612100:m:1", "ci:2612100:e:1", "ci:2612100:h:1", "ci:2612100:s:1", "ci:2612100:z:1"), sent[0].buttons.map { it[0].data })
    }

    // --- answers ---------------------------------------------------------------

    private fun sendMorning(c: CheckIns): Pair<ZonedDateTime, CheckInMessage> = run(c, at("09:59"), at("12:01")).single()

    @Test fun allRowsAnsweredIsRecordedAndClosed() {
        val c = checkIns()
        val (sentAt, message) = sendMorning(c)
        val now = sentAt.plusMinutes(3)
        val saved = c.press("ci:${message.ref}:m:4", now) as CheckInPress.Saved
        assertEquals(CheckInScale.MOOD, saved.scale)
        assertEquals("•4•", saved.buttons[0][3].text)
        c.press("ci:${message.ref}:m:5", now) // changing a row while open is allowed
        c.press("ci:${message.ref}:e:3", now)
        c.press("ci:${message.ref}:h:2", now)
        c.press("ci:${message.ref}:s:1", now)
        assertEquals(CheckInPress.Completed, c.press("ci:${message.ref}:z:4", now))
        val record = log.records.single()
        assertEquals("check_in", record.kind)
        assertEquals(sentAt.toInstant().toEpochMilli(), record.occurredAtMillis)
        val p = JSONObject(record.payload)
        assertEquals("answered", p.getString("status"))
        assertEquals("morning", p.getString("window"))
        assertEquals(sentAt.toInstant().toEpochMilli(), p.getLong("sent_at_ms"))
        assertEquals(now.toInstant().toEpochMilli(), p.getLong("closed_at_ms"))
        assertEquals(mapOf("mood" to 5, "energy" to 3, "hunger" to 2, "stress" to 1, "sleep" to 4), p.getJSONObject("scores").toMap())
        assertTrue(!p.has("skipped_reason"))
        // Later presses: closed, nothing more recorded.
        assertEquals(CheckInPress.Closed, c.press("ci:${message.ref}:m:1", now.plusMinutes(1)))
        assertEquals(1, log.records.size)
    }

    @Test fun partialAnswersAreKeptWhenItCloses() {
        val c = checkIns()
        val (sentAt, message) = sendMorning(c)
        c.press("ci:${message.ref}:m:2", sentAt.plusMinutes(10))
        c.press("ci:${message.ref}:s:5", sentAt.plusMinutes(11))
        assertTrue(log.records.isEmpty())
        // Two hours after sending the scheduler closes it.
        val tick = c.tick(sentAt.plusHours(2))
        assertEquals(listOf(1001L), tick.closedMessageIds)
        val p = payloads().single()
        assertEquals("partial", p.getString("status"))
        assertEquals(mapOf("mood" to 2, "stress" to 5), p.getJSONObject("scores").toMap())
        assertEquals(sentAt.plusHours(2).toInstant().toEpochMilli(), p.getLong("closed_at_ms"))
    }

    @Test fun unansweredForTwoHoursIsSkippedAndNeverRepeated() {
        val c = checkIns()
        val (sentAt, message) = sendMorning(c)
        assertTrue(c.tick(sentAt.plusMinutes(119)).closedMessageIds.isEmpty())
        assertTrue(log.records.isEmpty())
        // The rest of the day: the morning one never comes again.
        val later = run(c, sentAt.plusMinutes(120), at("23:59"))
        assertEquals(listOf("2612101", "2612102"), later.map { it.second.ref })
        val skipped = payloads().first { it.getString("window") == "morning" }
        assertEquals("skipped", skipped.getString("status"))
        assertEquals("unanswered", skipped.getString("skipped_reason"))
        assertEquals(0, skipped.getJSONObject("scores").length())
        assertEquals(CheckInPress.Closed, c.press("ci:${message.ref}:m:3", sentAt.plusHours(3)))
    }

    @Test fun aPressAfterTwoHoursClosesItEvenBeforeTheScheduler() {
        val c = checkIns()
        val (sentAt, message) = sendMorning(c)
        assertEquals(CheckInPress.Closed, c.press("ci:${message.ref}:m:3", sentAt.plusHours(2)))
        assertEquals("skipped", payloads().single().getString("status"))
        // The scheduler does not close it a second time.
        c.tick(sentAt.plusHours(3))
        assertEquals(1, log.records.size)
    }

    @Test fun anOpenEveningOneIsClosedAfterMidnight() {
        times = CheckInTimes.parse("22:30-23:30")!!
        val c = checkIns()
        val (sentAt, _) = run(c, at("22:00"), at("23:59")).single()
        // The phone sleeps till morning: the first pass of the new day closes it at sent + 2h.
        c.tick(at("07:00", "2026-12-11"))
        val p = payloads().single()
        assertEquals("skipped", p.getString("status"))
        assertEquals(sentAt.plusHours(2).toInstant().toEpochMilli(), p.getLong("closed_at_ms"))
    }

    @Test fun wrongButtonsAreRefused() {
        val c = checkIns()
        val (sentAt, message) = run(c, at("14:00"), at("17:00")).single()
        val now = sentAt.plusMinutes(1)
        assertEquals(CheckInPress.Closed, c.press("ci:${message.ref}:z:3", now)) // sleep is morning only
        assertEquals(CheckInPress.Closed, c.press("ci:${message.ref}:m:6", now))
        assertEquals(CheckInPress.Closed, c.press("ci:${message.ref}:x:3", now))
        assertEquals(CheckInPress.Closed, c.press("ci:9999990:m:3", now))
        assertEquals(CheckInPress.Closed, c.press("a:1:2", now))
        assertTrue(log.records.isEmpty())
    }

    // --- quiet -----------------------------------------------------------------

    @Test fun doNotDisturbSkipsWithTheReason() {
        quiet.dnd = true
        val c = checkIns()
        assertTrue(run(c, at("09:00"), at("12:00")).isEmpty())
        val p = payloads().single()
        assertEquals("skipped", p.getString("status"))
        assertEquals("dnd", p.getString("skipped_reason"))
        assertTrue(!p.has("sent_at_ms"))
        // Quiet at the moment only: off again, the next window sends.
        quiet.dnd = false
        assertEquals(1, run(c, at("12:00"), at("17:00")).size)
        assertEquals(1, log.records.size)
    }

    @Test fun theBedPlaceSkipsWithItsReason() {
        quiet.bed = true
        assertTrue(run(checkIns(), at("19:00"), at("23:00")).isEmpty())
        assertEquals("bed", payloads().single().getString("skipped_reason"))
    }

    @Test fun withoutPlacesTheBedSeamIsFalse() {
        assertEquals(false, object : QuietSignals { override fun doNotDisturb() = false }.isOnBedPlace())
    }

    // --- pause -----------------------------------------------------------------

    @Test fun pauseStopsCheckInsForNDaysAndRecordsNothing() {
        val c = checkIns()
        assertEquals(LocalDate.parse("2026-12-12"), c.pause(2, LocalDate.parse("2026-12-10")))
        assertTrue(run(c, at("00:00"), at("23:59")).isEmpty())
        assertTrue(run(c, at("00:00", "2026-12-11"), at("23:59", "2026-12-11")).isEmpty())
        assertTrue(log.records.isEmpty())
        assertEquals(3, run(c, at("00:00", "2026-12-12"), at("23:59", "2026-12-12")).size)
    }

    @Test fun pauseZeroResumes() {
        val c = checkIns()
        c.pause(5, LocalDate.parse("2026-12-10"))
        assertEquals(LocalDate.parse("2026-12-15"), c.pausedUntil(LocalDate.parse("2026-12-10")))
        assertNull(c.pause(0, LocalDate.parse("2026-12-10")))
        assertNull(c.pausedUntil(LocalDate.parse("2026-12-10")))
        assertEquals(3, run(c, at("00:00"), at("23:59")).size)
    }

    @Test fun pauseKeepsTheOpenOneOpen() {
        val c = checkIns()
        val (sentAt, message) = sendMorning(c)
        c.pause(1, LocalDate.parse("2026-12-10"))
        assertTrue(c.press("ci:${message.ref}:m:3", sentAt.plusMinutes(5)) is CheckInPress.Saved)
    }

    // --- the alarm -------------------------------------------------------------

    @Test fun nextWakeIsThePlannedMomentThenTheExpiry() {
        val c = checkIns()
        assertEquals(at("08:00"), c.nextWake(at("08:00"))) // no plan for today yet: now
        c.tick(at("08:00"))
        val wake = c.nextWake(at("08:00"))!!
        val (sentAt, _) = sendMorning(c)
        // Sent at the first pass at or after the planned moment (passes run each minute here).
        assertTrue("$wake $sentAt", !sentAt.isBefore(wake) && sentAt.isBefore(wake.plusMinutes(1)))
        // Open: the expiry (before 14:00) comes before the afternoon moment (after 15:00).
        assertEquals(sentAt.plusHours(2), c.nextWake(sentAt))
        run(c, sentAt, at("23:59"))
        c.tick(at("23:59"))
        assertEquals(at("00:00", "2026-12-11"), c.nextWake(at("23:59")))
    }

    // --- fakes -----------------------------------------------------------------

    private class MemoryState(var value: String? = null) : CheckInStateStore {
        override fun load() = value
        override fun save(value: String) { this.value = value }
    }

    private class MemoryLog : CollectedLog {
        val records = mutableListOf<CollectedRecord>()
        override fun collect(record: CollectedRecord): Boolean { records += record; return true }
    }

    private class FakeQuiet(var dnd: Boolean = false, var bed: Boolean = false) : QuietSignals {
        override fun doNotDisturb() = dnd
        override fun isOnBedPlace() = bed
    }
}
