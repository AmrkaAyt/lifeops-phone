package kz.lifeops.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Screen time (stage 6, ticket 06): app sessions, screen-on periods and unlocks from usage events. */
class ScreenTimeTest {
    private val minute = 60_000L
    private fun at(day: Int, hour: Int, min: Int, sec: Int = 0): Long =
        LocalDateTime.of(2026, 12, day, hour, min, sec).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun resumed(t: Long, pkg: String) = UsageEvent(t, UsageKind.APP_RESUMED, pkg)
    private fun paused(t: Long, pkg: String) = UsageEvent(t, UsageKind.APP_PAUSED, pkg)
    private fun screenOn(t: Long) = UsageEvent(t, UsageKind.SCREEN_ON)
    private fun screenOff(t: Long) = UsageEvent(t, UsageKind.SCREEN_OFF)
    private fun unlock(t: Long) = UsageEvent(t, UsageKind.UNLOCK)

    private val first = UsageCursor(readUntilMillis = at(10, 0, 0))

    @Test fun anAppSwitchEndsOneSessionAndStartsTheNext() {
        val read = SessionBuilder.build(listOf(
            screenOn(at(10, 9, 0)),
            unlock(at(10, 9, 0, 2)),
            resumed(at(10, 9, 0, 3), "org.telegram.messenger"),
            paused(at(10, 9, 5), "org.telegram.messenger"),
            resumed(at(10, 9, 5, 1), "com.google.android.youtube"),
            paused(at(10, 9, 20), "com.google.android.youtube"),
            screenOff(at(10, 9, 20, 1)),
        ), first, untilMillis = at(10, 10, 0))
        assertEquals(listOf(
            AppSession("org.telegram.messenger", at(10, 9, 0, 3), at(10, 9, 5)),
            AppSession("com.google.android.youtube", at(10, 9, 5, 1), at(10, 9, 20)),
        ), read.sessions)
        assertEquals(listOf(ScreenOnPeriod(at(10, 9, 0), at(10, 9, 20, 1))), read.screenOn)
        assertEquals(listOf(at(10, 9, 0, 2)), read.unlocks)
        // Nothing is left open, and the next read starts where this one ended.
        assertNull(read.cursor.openPackage)
        assertNull(read.cursor.screenOnSince)
        assertEquals(at(10, 10, 0), read.cursor.readUntilMillis)
    }

    @Test fun activitiesWithinOneAppAreOneSession() {
        val read = SessionBuilder.build(listOf(
            resumed(at(10, 9, 0), "a.b"),
            paused(at(10, 9, 1), "a.b"),
            resumed(at(10, 9, 1, 1), "a.b"), // another activity of the same app
            paused(at(10, 9, 7), "a.b"),
            resumed(at(10, 9, 7), "launcher"),
        ), first, untilMillis = at(10, 10, 0))
        assertEquals(AppSession("a.b", at(10, 9, 0), at(10, 9, 7)), read.sessions.single())
    }

    @Test fun overlappingAppsNeverGiveOverlappingSessions() {
        // Split screen: b comes to the front while a is still resumed, and a's
        // pause arrives after b's resume.
        val read = SessionBuilder.build(listOf(
            resumed(at(10, 9, 0), "a"),
            resumed(at(10, 9, 10), "b"),
            paused(at(10, 9, 10, 1), "a"),
            resumed(at(10, 9, 15), "a"),
            screenOff(at(10, 9, 20)),
        ), first, untilMillis = at(10, 10, 0))
        assertEquals(listOf(
            AppSession("a", at(10, 9, 0), at(10, 9, 10)),
            AppSession("b", at(10, 9, 10), at(10, 9, 15)),
            AppSession("a", at(10, 9, 15), at(10, 9, 20)),
        ), read.sessions)
        read.sessions.zipWithNext().forEach { (one, next) -> assertTrue(one.endMillis <= next.startMillis) }
    }

    @Test fun theScreenGoingOffEndsTheSessionWithoutAPause() {
        val read = SessionBuilder.build(listOf(
            screenOn(at(10, 9, 0)),
            resumed(at(10, 9, 1), "a"),
            screenOff(at(10, 9, 30)),
            // The same app on top again after the screen comes back: a new session.
            screenOn(at(10, 11, 0)),
            resumed(at(10, 11, 0, 5), "a"),
            paused(at(10, 11, 10), "a"),
        ), first, untilMillis = at(10, 12, 0))
        assertEquals(AppSession("a", at(10, 9, 1), at(10, 9, 30)), read.sessions[0])
        assertEquals(listOf(ScreenOnPeriod(at(10, 9, 0), at(10, 9, 30))), read.screenOn)
        // The second one is paused, not ended: it stays open until the next app or screen off.
        assertEquals(1, read.sessions.size)
        assertEquals("a", read.cursor.openPackage)
        assertEquals(at(10, 11, 0, 5), read.cursor.openSince)
        assertEquals(at(10, 11, 10), read.cursor.pausedAt)
        assertEquals(at(10, 11, 0), read.cursor.screenOnSince)
    }

    @Test fun aPausedAppThenTheScreenOffEndsAtThePause() {
        val read = SessionBuilder.build(listOf(
            resumed(at(10, 9, 0), "a"),
            paused(at(10, 9, 4), "a"),
            screenOff(at(10, 9, 5)),
        ), first, untilMillis = at(10, 10, 0))
        assertEquals(AppSession("a", at(10, 9, 0), at(10, 9, 4)), read.sessions.single())
    }

    @Test fun aSessionAcrossMidnightIsKeptWhole() {
        // The phone keeps the session as it happened; the days' totals split it.
        val read = SessionBuilder.build(listOf(
            resumed(at(10, 23, 50), "a"),
            paused(at(11, 0, 20), "a"),
            screenOff(at(11, 0, 20, 1)),
        ), first, untilMillis = at(11, 1, 0))
        assertEquals(AppSession("a", at(10, 23, 50), at(11, 0, 20)), read.sessions.single())
    }

    @Test fun aReadResumesASessionLeftOpenByThePreviousRead() {
        val events = listOf(
            screenOn(at(10, 9, 0)),
            resumed(at(10, 9, 1), "a"),
            unlock(at(10, 9, 0, 1)),
            paused(at(10, 9, 40), "a"),
            resumed(at(10, 9, 40, 1), "b"),
            screenOff(at(10, 9, 50)),
        ).sortedBy { it.atMillis }
        val cut = at(10, 9, 30)
        val firstRead = SessionBuilder.build(events.filter { it.atMillis < cut }, first, untilMillis = cut)
        assertTrue(firstRead.sessions.isEmpty())
        assertEquals("a", firstRead.cursor.openPackage)
        // The cursor goes through its stored form between reads.
        val stored = UsageCursor.fromJson(firstRead.cursor.toJson())!!
        assertEquals(firstRead.cursor, stored)
        val secondRead = SessionBuilder.build(events.filter { it.atMillis >= cut }, stored, untilMillis = at(10, 10, 0))
        val whole = SessionBuilder.build(events, first, untilMillis = at(10, 10, 0))
        assertEquals(whole.sessions, firstRead.sessions + secondRead.sessions)
        assertEquals(whole.screenOn, firstRead.screenOn + secondRead.screenOn)
        assertEquals(whole.unlocks, firstRead.unlocks + secondRead.unlocks)
        assertEquals(listOf(AppSession("a", at(10, 9, 1), at(10, 9, 40)), AppSession("b", at(10, 9, 40, 1), at(10, 9, 50))), secondRead.sessions)
    }

    @Test fun aMissedScreenOffClosesAtTheLastKnownMoment() {
        val read = SessionBuilder.build(listOf(
            screenOn(at(10, 9, 0)),
            resumed(at(10, 9, 1), "a"),
            paused(at(10, 9, 3), "a"),
            // The screen-off was lost: the next thing is the screen coming on.
            screenOn(at(10, 15, 0)),
        ), first, untilMillis = at(10, 16, 0))
        assertEquals(AppSession("a", at(10, 9, 1), at(10, 9, 3)), read.sessions.single())
        assertEquals(ScreenOnPeriod(at(10, 9, 0), at(10, 9, 3)), read.screenOn.single())
        assertEquals(at(10, 15, 0), read.cursor.screenOnSince)
    }

    @Test fun aShutdownClosesEverything() {
        val read = SessionBuilder.build(listOf(
            screenOn(at(10, 9, 0)),
            resumed(at(10, 9, 1), "a"),
            UsageEvent(at(10, 9, 10), UsageKind.SHUTDOWN),
        ), first, untilMillis = at(10, 10, 0))
        assertEquals(AppSession("a", at(10, 9, 1), at(10, 9, 10)), read.sessions.single())
        assertEquals(ScreenOnPeriod(at(10, 9, 0), at(10, 9, 10)), read.screenOn.single())
        assertNull(read.cursor.openPackage)
    }

    @Test fun aStretchLongerThanTheFullNodeTakesIsClipped() {
        val read = SessionBuilder.build(listOf(
            resumed(at(10, 9, 0), "a"),
            screenOff(at(13, 9, 0)),
        ), first, untilMillis = at(13, 10, 0))
        assertEquals(at(10, 9, 0) + ScreenTime.MAX_PERIOD_MILLIS, read.sessions.single().endMillis)
    }

    @Test fun eventsBeforeTheCursorAreIgnored() {
        val cursor = UsageCursor(readUntilMillis = at(10, 9, 0))
        val read = SessionBuilder.build(listOf(unlock(at(10, 8, 59)), unlock(at(10, 9, 0))), cursor, untilMillis = at(10, 10, 0))
        assertEquals(listOf(at(10, 9, 0)), read.unlocks)
    }

    // --- Android event codes ------------------------------------------------

    @Test fun onlyTheUsageEventsScreenTimeNeedsAreKept() {
        assertEquals(UsageKind.APP_RESUMED, ScreenTime.kindOf(1))
        assertEquals(UsageKind.APP_PAUSED, ScreenTime.kindOf(2))
        assertEquals(UsageKind.SCREEN_ON, ScreenTime.kindOf(15))
        assertEquals(UsageKind.SCREEN_OFF, ScreenTime.kindOf(16))
        assertEquals(UsageKind.UNLOCK, ScreenTime.kindOf(18))
        assertEquals(UsageKind.SHUTDOWN, ScreenTime.kindOf(26))
        assertEquals(UsageKind.STARTUP, ScreenTime.kindOf(27))
        // Notifications, configuration changes, shortcuts, the keyguard shown: not read.
        listOf(10, 12, 5, 8, 17, 23).forEach { assertNull(ScreenTime.kindOf(it)) }
    }

    // --- collected records ----------------------------------------------------

    @Test fun theRecordsCarryOnlyPackagesAndTimes() {
        val read = UsageRead(
            sessions = listOf(AppSession("org.telegram.messenger", at(10, 9, 0), at(10, 9, 5))),
            screenOn = listOf(ScreenOnPeriod(at(10, 8, 59), at(10, 9, 6))),
            unlocks = listOf(at(10, 8, 59, 30)),
            cursor = first,
        )
        val records = ScreenTime.records(read)
        assertEquals(listOf("app_session", "screen_on_period", "unlock"), records.map { it.kind })
        val session = records[0]
        assertEquals(at(10, 9, 0), session.occurredAtMillis)
        val payload = JSONObject(session.payload)
        assertEquals(setOf("package", "ended_at"), payload.keySet())
        assertEquals("org.telegram.messenger", payload.getString("package"))
        assertEquals(at(10, 9, 5), Instant.parse(payload.getString("ended_at")).toEpochMilli())
        assertEquals(setOf("ended_at"), JSONObject(records[1].payload).keySet())
        assertEquals(0, JSONObject(records[2].payload).length())
    }

    @Test fun aRepeatedReadGivesTheSameIdsSoItIsStoredOnce() {
        val read = UsageRead(listOf(AppSession("a", at(10, 9, 0), at(10, 9, 5))), emptyList(), listOf(at(10, 9, 0)), first)
        assertEquals(ScreenTime.records(read).map { it.id }, ScreenTime.records(read).map { it.id })
        val other = UsageRead(listOf(AppSession("b", at(10, 9, 0), at(10, 9, 5))), emptyList(), listOf(at(10, 9, 1)), first)
        assertNotEquals(ScreenTime.records(read).map { it.id }, ScreenTime.records(other).map { it.id })
        // Ids are UUIDs: the package is not spelled out in them.
        ScreenTime.records(read).forEach { java.util.UUID.fromString(it.id) }
    }

    @Test fun theFirstReadLooksBackAWeek() {
        val now = at(10, 12, 0)
        assertEquals(now - 7 * 24 * 60 * minute, ScreenTime.readFrom(null, now))
        assertEquals(at(10, 9, 0), ScreenTime.readFrom(UsageCursor(at(10, 9, 0)), now))
        // A cursor from the future (the clock moved back) starts again from a week ago, not later than now.
        assertTrue(ScreenTime.readFrom(UsageCursor(now + 60 * minute), now) <= now)
    }
}
