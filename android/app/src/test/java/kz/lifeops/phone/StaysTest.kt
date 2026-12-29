package kz.lifeops.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** Stay building (stage 6 §6): taps, lifting, the entrance toggle. Pure, no Android types. */
class StaysTest {
    private val zone = ZoneOffset.ofHours(5)
    private fun at(hour: Int, minute: Int = 0, day: Int = 10): Long =
        LocalDate.of(2026, 12, day).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private val kitchen = NfcTag("k", TagKind.PLACE, TagRoles.KITCHEN, "кухня", updatedAtMillis = 1)
    private val desk = NfcTag("d", TagKind.PLACE, TagRoles.DESK, "рабочий стол", updatedAtMillis = 1)
    private val bed = NfcTag("b", TagKind.PLACE, TagRoles.BED, "кровать", updatedAtMillis = 1)
    private val entrance = NfcTag("e", TagKind.PLACE, TagRoles.ENTRANCE, "прихожая", updatedAtMillis = 1)
    private val aired = NfcTag("a", TagKind.ACTION, TagRoles.AIRED, "проветрил", updatedAtMillis = 1)
    private val ate = NfcTag("m", TagKind.ACTION, TagRoles.ATE, "поел", updatedAtMillis = 1)

    private fun tags(vararg all: NfcTag): (String) -> NfcTag? = { id -> all.firstOrNull { it.id == id } }

    @Test
    fun aTapWithNoOpenStayStartsOneAndArmsTheMotionSensor() {
        val step = Stays.tap(PresenceState(), kitchen, at(8))
        assertEquals(PresenceState(stayTagId = "k", staySinceMillis = at(8)), step.state)
        assertTrue(step.records.isEmpty())
        assertTrue(step.armMotion)
        assertFalse(step.meal)
    }

    @Test
    fun tapThenTapEndsTheFirstStayAtTheSecondTap() {
        val first = Stays.tap(PresenceState(), kitchen, at(8))
        val second = Stays.tap(first.state, desk, at(8, 40))
        assertEquals(listOf(PresenceRecord.Stay("k", at(8), at(8, 40), estimated = false)), second.records)
        assertEquals("d", second.state.stayTagId)
        assertEquals(at(8, 40), second.state.staySinceMillis)
        assertTrue(second.armMotion)
    }

    @Test
    fun tapThenLiftEndsTheStayAsEstimated() {
        val tap = Stays.tap(PresenceState(), desk, at(9))
        val lift = Stays.lifted(tap.state, at(12, 15))
        assertEquals(listOf(PresenceRecord.Stay("d", at(9), at(12, 15), estimated = true)), lift.records)
        assertEquals(PresenceState(), lift.state)
        assertFalse(lift.armMotion)
    }

    @Test
    fun liftWithNoStayDoesNothing() {
        val lift = Stays.lifted(PresenceState(), at(12))
        assertTrue(lift.records.isEmpty())
        assertEquals(PresenceState(), lift.state)
        // Away stays away: lifting says nothing about the door.
        val away = PresenceState(awaySinceMillis = at(7))
        assertEquals(away, Stays.lifted(away, at(12)).state)
    }

    @Test
    fun theSameTagTwiceKeepsTheStayOpen() {
        val first = Stays.tap(PresenceState(), bed, at(23))
        val again = Stays.tap(first.state, bed, at(23, 5))
        assertTrue(again.records.isEmpty())
        assertEquals(first.state, again.state)
        assertTrue(again.armMotion)
    }

    @Test
    fun aStayAcrossMidnightIsOneRecordEndingTheNextDay() {
        val night = Stays.tap(PresenceState(), bed, at(23, 30))
        val morning = Stays.lifted(night.state, at(7, 10, day = 11))
        val stay = morning.records.single() as PresenceRecord.Stay
        assertEquals(at(23, 30), stay.startMillis)
        assertEquals(at(7, 10, day = 11), stay.endMillis)
        val record = Stays.collected(morning.records).single()
        assertEquals(Stays.KIND_STAY, record.kind)
        assertEquals(at(23, 30), record.occurredAtMillis)
        assertEquals(Instant.ofEpochMilli(at(7, 10, day = 11)).toString(), JSONObject(record.payload).getString("ended_at"))
    }

    @Test
    fun theEntranceTogglesHome() {
        val atDesk = Stays.tap(PresenceState(), desk, at(8))
        // Leaving: the stay ends at the door, home closes, and the leaving is
        // recorded at once, so an absence still going on is not home.
        val leave = Stays.tap(atDesk.state, entrance, at(9))
        assertEquals(
            listOf(PresenceRecord.Stay("d", at(8), at(9), estimated = false), PresenceRecord.AwayStarted(at(9))),
            leave.records,
        )
        assertEquals(PresenceState(awaySinceMillis = at(9)), leave.state)
        assertFalse(leave.armMotion)
        // Returning: the time away is recorded, home opens.
        val back = Stays.tap(leave.state, entrance, at(18, 30))
        assertEquals(listOf(PresenceRecord.Away(at(9), at(18, 30))), back.records)
        assertEquals(PresenceState(), back.state)
        // And leaving again.
        val again = Stays.tap(back.state, entrance, at(20))
        assertEquals(PresenceState(awaySinceMillis = at(20)), again.state)
        assertEquals(listOf(PresenceRecord.AwayStarted(at(20))), again.records)
    }

    @Test
    fun aPlaceTapWhileAwayMeansTheEntranceWasForgotten() {
        val step = Stays.tap(PresenceState(awaySinceMillis = at(9)), kitchen, at(19))
        assertEquals(listOf(PresenceRecord.Away(at(9), at(19))), step.records)
        assertEquals(PresenceState(stayTagId = "k", staySinceMillis = at(19)), step.state)
    }

    @Test
    fun anActionIsAnEventWithNoDurationThatEndsTheStay() {
        val atDesk = Stays.tap(PresenceState(), desk, at(10))
        val step = Stays.tap(atDesk.state, aired, at(11))
        assertEquals(
            listOf(PresenceRecord.Stay("d", at(10), at(11), estimated = false), PresenceRecord.Action("a", at(11))),
            step.records,
        )
        assertEquals(PresenceState(), step.state)
        assertFalse(step.meal)
        assertFalse(step.armMotion)
    }

    @Test
    fun ateAlsoMakesAMeal() {
        val step = Stays.tap(PresenceState(), ate, at(13))
        assertEquals(listOf(PresenceRecord.Action("m", at(13))), step.records)
        assertTrue(step.meal)
        // A custom action called «поел» is just an action: the role decides.
        val custom = NfcTag("x", TagKind.ACTION, "", "поел", updatedAtMillis = 1)
        assertFalse(Stays.tap(PresenceState(), custom, at(13)).meal)
    }

    @Test
    fun aRetiredTagDoesNothing() {
        val open = Stays.tap(PresenceState(), kitchen, at(8)).state
        val step = Stays.tap(open, desk.copy(retired = true), at(9))
        assertEquals(open, step.state)
        assertTrue(step.records.isEmpty())
        assertFalse(step.armMotion)
    }

    @Test
    fun aStayLeftOpenTooLongIsClippedAndEstimated() {
        val open = Stays.tap(PresenceState(), kitchen, at(8)).state
        val step = Stays.tap(open, desk, at(10, day = 12))
        assertEquals(PresenceRecord.Stay("k", at(8), at(8, day = 11), estimated = true), step.records.first())
        // The same tag after that long starts a new stay rather than keeping the old one.
        val same = Stays.tap(open, kitchen, at(10, day = 12))
        assertEquals(PresenceRecord.Stay("k", at(8), at(8, day = 11), estimated = true), same.records.single())
        assertEquals(at(10, day = 12), same.state.staySinceMillis)
    }

    @Test
    fun theClockMovingBackNeverMakesANegativeStay() {
        val open = Stays.tap(PresenceState(), kitchen, at(8)).state
        assertTrue(Stays.lifted(open, at(7)).records.isEmpty())
    }

    @Test
    fun onTheBedOnlyWhileABedStayIsOpen() {
        val lookup = tags(kitchen, bed)
        val onBed = Stays.tap(PresenceState(), bed, at(22)).state
        assertTrue(Stays.isOnBed(onBed, lookup, at(23)))
        assertFalse(Stays.isOnBed(Stays.lifted(onBed, at(23)).state, lookup, at(23, 30)))
        assertFalse(Stays.isOnBed(Stays.tap(PresenceState(), kitchen, at(22)).state, lookup, at(23)))
        assertFalse(Stays.isOnBed(PresenceState(), lookup, at(23)))
        // A stay open longer than a stay can last is not believed.
        assertFalse(Stays.isOnBed(onBed, lookup, at(23, day = 11)))
        // The bed tag retired since.
        assertFalse(Stays.isOnBed(onBed, tags(bed.copy(retired = true)), at(23)))
    }

    @Test
    fun collectedRecordsCarryOnlyTheTagIdAndTimes() {
        val records = Stays.collected(listOf(
            PresenceRecord.Stay("b", at(23), at(7, day = 11), estimated = true),
            PresenceRecord.Away(at(9), at(18)),
            PresenceRecord.Action("a", at(11)),
            PresenceRecord.AwayStarted(at(9)),
        ))
        assertEquals(listOf(Stays.KIND_STAY, Stays.KIND_AWAY, Stays.KIND_ACTION, Stays.KIND_AWAY_STARTED), records.map { it.kind })
        assertEquals("away_started", Stays.KIND_AWAY_STARTED)
        // The leaving is only a time: the full node reads it as away until the return.
        assertEquals(0, JSONObject(records[3].payload).length())
        assertEquals(at(9), records[3].occurredAtMillis)
        val stay = JSONObject(records[0].payload)
        assertEquals("b", stay.getString("tag_id"))
        assertTrue(stay.getBoolean("estimated"))
        assertEquals(setOf("tag_id", "ended_at", "estimated"), stay.keys().asSequence().toSet())
        assertEquals(setOf("ended_at"), JSONObject(records[1].payload).keys().asSequence().toSet())
        assertEquals(at(9), records[1].occurredAtMillis)
        assertEquals(setOf("tag_id"), JSONObject(records[2].payload).keys().asSequence().toSet())
        assertEquals(at(11), records[2].occurredAtMillis)
    }

    @Test
    fun tagUrisHoldOnlyTheRandomId() {
        val id = TagUri.newId()
        assertTrue(id.matches(Regex("[a-z0-9]{20,}")))
        assertFalse(id == TagUri.newId())
        assertEquals("lifeops:tag/$id", TagUri.of(id))
        assertEquals(id, TagUri.idFrom("lifeops:tag/$id"))
        assertEquals(id, TagUri.idFrom("LIFEOPS:tag/$id"))
        assertNull(TagUri.idFrom("https://example.com/tag/$id"))
        assertNull(TagUri.idFrom("lifeops:tag/"))
        assertNull(TagUri.idFrom("lifeops:tag/a b"))
        assertNull(TagUri.idFrom("lifeops:other/$id"))
    }

    @Test
    fun tagsGoOverTheWireAndBack() {
        val tag = NfcTag("b", TagKind.PLACE, TagRoles.BED, "спальня", retired = true, updatedAtMillis = 1_765_000_000_123)
        val json = TagWire.json(tag) { Instant.ofEpochMilli(it).toString() }
        assertEquals(tag, TagWire.from(json) { Instant.parse(it).toEpochMilli() })
        // A kind this build does not know is read as nothing, not as a place.
        assertNull(TagWire.from(JSONObject(json.toString()).put("kind", "sensor")) { Instant.parse(it).toEpochMilli() })
    }
}
