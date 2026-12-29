package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasurementsTest {
    private val morning = EvalFixture.today.atTime(8, 0).atZone(EvalFixture.zone)

    private fun parse(line: String) = MeasureInput.parse(line, morning)
    private fun values(moment: MeasureMoment, vararg values: Pair<MeasureKind, Double>) = MeasureResult.Values(moment, values.toList())

    @Test fun theMorningWeight() {
        val expected = values(MeasureMoment.MORNING, MeasureKind.WEIGHT to 82.4)
        listOf("82.4", "82,4", "утро 82.4", "Утро 82,4", "  утро   вес 82.4 ").forEach { assertEquals(it, expected, parse(it)) }
    }

    @Test fun aBareNumberIsTheMorningsOnlyBeforeNoon() {
        assertTrue(MeasureInput.parse("82.4", morning.withHour(11).withMinute(59)) is MeasureResult.Values)
        assertEquals(MeasureResult.AskMoment("82.4"), MeasureInput.parse("82.4", morning.withHour(12)))
        assertTrue(MeasureInput.parse("утро 82.4", morning.withHour(20)) is MeasureResult.Values)
    }

    @Test fun beforeAndAfterAWorkout() {
        assertEquals(
            values(MeasureMoment.PRE, MeasureKind.WEIGHT to 82.4, MeasureKind.PULSE to 72.0, MeasureKind.FEELING to 4.0), parse("до 82.4 72 4"),
        )
        assertEquals(values(MeasureMoment.PRE, MeasureKind.PULSE to 72.0, MeasureKind.FEELING to 4.0), parse("до 72 4"))
        assertEquals(values(MeasureMoment.POST, MeasureKind.PULSE to 118.0), parse("после 118"))
        assertEquals(MeasureResult.OutOfRange(MeasureKind.PULSE), parse("после 81,9"))
        assertEquals(values(MeasureMoment.POST, MeasureKind.PULSE to 118.0), parse("после пульс 118"))
        assertEquals(values(MeasureMoment.PRE, MeasureKind.FEELING to 3.0, MeasureKind.WEIGHT to 82.0), parse("до самочувствие 3 вес 82"))
        assertEquals(values(MeasureMoment.POST, MeasureKind.PULSE to 118.0, MeasureKind.FEELING to 5.0), parse("после 118 самочувствие 5"))
        assertEquals(
            values(MeasureMoment.POST, MeasureKind.WEIGHT to 81.9, MeasureKind.PULSE to 118.0, MeasureKind.FEELING to 5.0), parse("после 81.9 118 самочувствие 5"),
        )
        assertEquals(
            values(MeasureMoment.POST, MeasureKind.PULSE to 118.0, MeasureKind.FEELING to 5.0, MeasureKind.WEIGHT to 81.9), parse("после 118 5 вес 81.9"),
        )
    }

    @Test fun theTapeInAnySubset() {
        assertEquals(
            values(
                MeasureMoment.OTHER, MeasureKind.WAIST to 90.0, MeasureKind.CHEST to 101.0, MeasureKind.HIPS to 98.0,
                MeasureKind.BICEPS to 34.0, MeasureKind.THIGH to 56.0,
            ),
            parse("обхваты талия 90 грудь 101 бедра 98 бицепс 34 бедро 56"),
        )
        assertEquals(values(MeasureMoment.OTHER, MeasureKind.THIGH to 56.5, MeasureKind.HIPS to 98.0), parse("обхваты бедро 56,5, бёдра 98"))
    }

    @Test fun theEdgesOfEveryRange() {
        val lines = mapOf(
            MeasureKind.WEIGHT to "утро", MeasureKind.PULSE to "до пульс", MeasureKind.FEELING to "после самочувствие",
            MeasureKind.WAIST to "обхваты талия", MeasureKind.CHEST to "обхваты грудь", MeasureKind.HIPS to "обхваты бедра",
            MeasureKind.BICEPS to "обхваты бицепс", MeasureKind.THIGH to "обхваты бедро",
        )
        assertEquals(MeasureKind.values().toSet(), lines.keys)
        lines.forEach { (kind, line) ->
            listOf(kind.range.first, kind.range.last).forEach { assertTrue("$line $it", parse("$line $it") is MeasureResult.Values) }
            listOf(kind.range.first - 1, kind.range.last + 1).forEach { assertEquals("$line $it", MeasureResult.OutOfRange(kind), parse("$line $it")) }
        }
        assertEquals(MeasureResult.OutOfRange(MeasureKind.WEIGHT), parse("250.1"))
        assertEquals(MeasureResult.OutOfRange(MeasureKind.FEELING), parse("до самочувствие 4.5"))
    }

    @Test fun whatIsNotUnderstoodIsNamed() {
        assertEquals(MeasureResult.Empty, parse(""))
        assertEquals(MeasureResult.Empty, parse("   "))
        assertEquals(MeasureResult.Empty, parse("до"))
        assertEquals(MeasureResult.Unknown("вечер"), parse("вечер 82"))
        assertEquals(MeasureResult.Unknown("шея"), parse("обхваты талия 90 шея 40"))
        assertEquals(MeasureResult.Unknown("90"), parse("обхваты 90"))
        assertEquals(MeasureResult.Unknown("5"), parse("до 82 72 4 5"))
        assertEquals(MeasureResult.Unknown("72"), parse("82 72"))
        assertEquals(MeasureResult.Unknown("-5"), parse("-5"))
        assertEquals(MeasureResult.Unknown("пульс"), parse("до 82 72 пульс 80"))
        assertEquals(MeasureResult.NoNumber(MeasureKind.PULSE), parse("после пульс"))
        assertEquals(MeasureResult.NoNumber(MeasureKind.WAIST), parse("обхваты талия грудь 100"))
    }

    // --- the workout they belong to -----------------------------------------------

    private val pulse = listOf(MeasureKind.PULSE to 118.0)

    @Test fun afterWithNoWorkoutIsStoredWithoutOne() {
        val item = TrainingBench().training.enter(MeasureMoment.POST, pulse).single()
        assertNull(item.workoutId)
        assertEquals(MeasureMoment.POST, item.moment)
    }

    @Test fun beforeAndAfterBelongToTheOpenWorkoutOrOneJustFinished() {
        val bench = TrainingBench().apply { at("2026-11-23") }
        val workout = bench.training.start(PlanDay.A1)
        assertEquals(workout.id, bench.training.enter(MeasureMoment.PRE, pulse).single().workoutId)
        assertNull(bench.training.enter(MeasureMoment.OTHER, listOf(MeasureKind.WAIST to 90.0)).single().workoutId)
        bench.training.finish(workout.id)
        bench.now = bench.now.plusMinutes(60)
        assertEquals(workout.id, bench.training.enter(MeasureMoment.POST, pulse).single().workoutId)
        bench.now = bench.now.plusMinutes(1)
        assertNull(bench.training.enter(MeasureMoment.POST, pulse).single().workoutId)
    }

    @Test fun aMarkedRoutineIsNoWorkoutToAttachTo() {
        val bench = TrainingBench()
        bench.training.markRoutine()
        assertNull(bench.training.enter(MeasureMoment.POST, pulse).single().workoutId)
    }

    @Test fun anEntryIsUndoneWholeAndOnlyOnce() {
        val bench = TrainingBench()
        val first = bench.training.enter(MeasureMoment.PRE, listOf(MeasureKind.WEIGHT to 82.4, MeasureKind.PULSE to 72.0))
        val second = bench.training.enter(MeasureMoment.MORNING, listOf(MeasureKind.WEIGHT to 82.0))
        assertEquals(second, bench.store.lastMeasurements())
        assertEquals(2, bench.training.undoEntry(first.first().measuredAtMillis))
        assertEquals(0, bench.training.undoEntry(first.first().measuredAtMillis))
        assertEquals(second, bench.store.lastMeasurements())
        // A state, not a removal.
        assertEquals(3, bench.store.measurementRows.size)
    }
}
