package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TrainingPlanTest {
    private val monday = LocalDate.of(2026, 11, 23)

    /** The built-in programme, and the rows the upgrade makes of it. */
    private val programmes = listOf(TrainingPlan, RowsProgramme(PlanRows.builtIn(1)))
    private val pushUp = LadderProgramme.exercise(PlanDay.A1, "a1_push_up")!!

    @Test fun everyDayOfAWeekHasItsPlanDay() = programmes.forEach { programme ->
        assertEquals(
            listOf(PlanDay.A1, PlanDay.B1, PlanDay.C1, PlanDay.A2, PlanDay.B2, PlanDay.L2, PlanDay.R),
            (0L..6L).map { programme.planDay(monday.plusDays(it)) },
        )
        assertEquals(PlanDay.A1, programme.planDay(monday.plusWeeks(6)))
        assertEquals(listOf(PlanDay.A1, PlanDay.B1, PlanDay.C1, PlanDay.A2, PlanDay.B2), programme.daysWithSets())
    }

    @Test fun anExerciseHasOneIdAcrossTheDaysAndOneStartingRung() {
        val all = TrainingPlan.allExercises + LadderProgramme.allExercises
        all.forEach { exercise ->
            assertEquals(exercise.id, 1, exercise.ladder.count { it.start })
            assertEquals(exercise.id, exercise.ladder.size, exercise.ladder.map { it.label }.toSet().size)
            assertTrue(exercise.id, exercise.min in 1..exercise.max)
        }
        listOf(TrainingPlan, LadderProgramme).forEach { programme ->
            val keys = programme.allExercises.map { it.day to it.id }
            assertEquals(keys.size, keys.toSet().size)
        }
        // One name, one id, and the other way round; none is an item of the routine or the stretch block.
        val pairs = TrainingPlan.allExercises.map { it.id to it.name }.toSet()
        assertEquals(pairs.size, pairs.map { it.first }.toSet().size)
        assertEquals(pairs.size, pairs.map { it.second }.toSet().size)
        val routine = (TrainingPlan.ROUTINE + TrainingPlan.STRETCHES).map { it.id }
        assertEquals(routine.size, routine.toSet().size)
        assertTrue(pairs.none { it.first in routine })
        val twice = TrainingPlan.allExercises.groupBy { it.id }.filterValues { it.size > 1 }.keys
        assertEquals(setOf("a1_push_up", "a1_band_row", "b1_squat", "b1_glute_bridge", "b1_side_leg_raise", "b1_band_leg_curl", "b1_calf_raise"), twice)
    }

    /** The five tables of the spec: name, sets, range, seconds, per side, note. */
    @Test fun theDaysHoldTheSpecsExercises() {
        data class Row(val name: String, val sets: Int, val range: IntRange, val timed: Boolean = false, val perSide: String? = null, val note: String? = null)
        val side = "на сторону"
        val smooth = "плавно, без рывков"
        val squats = "объём специально не наращивать"
        val spec = mapOf(
            PlanDay.A1 to listOf(
                Row("Отжимания", 4, 10..10, note = smooth),
                Row("Разгибание рук на трицепс сидя с опорой", 5, 10..10),
                Row("Тяга резинки сидя", 5, 10..10, note = "с прямой спиной"),
                Row("Махи руками в стороны", 3, 12..12),
            ),
            PlanDay.B1 to listOf(
                Row("Приседания без веса", 5, 20..30, note = squats),
                Row("Ягодичный мостик", 5, 10..10),
                Row("Отведение ног лёжа на боку", 2, 15..15),
                Row("Разгибание ног с резинкой", 5, 10..10),
                Row("Сгибание ног с резинкой", 3, 15..15),
                Row("Подъём на носки", 3, 20..20),
            ),
            PlanDay.C1 to listOf(
                Row("Боковая планка с колен", 3, 15..30, timed = true, perSide = side),
                Row("Птица-собака", 3, 8..8, perSide = side),
                Row("Мёртвый жук", 3, 8..10, perSide = side),
                Row("Планка", 4, 30..30, timed = true),
                Row("Статическое напряжение мышц живота лёжа", 3, 20..20, timed = true, note = "без задержки дыхания"),
            ),
            PlanDay.A2 to listOf(
                Row("Отжимания", 4, 10..10, note = smooth),
                Row("Тяга резинки сидя", 5, 10..10, note = "с прямой спиной"),
                Row("Сгибание рук на бицепс", 4, 15..15),
                Row("Махи руками в стороны сидя", 3, 15..15),
                Row("Разведение резинки перед собой", 3, 15..15),
            ),
            PlanDay.B2 to listOf(
                Row("Приседания без веса", 4, 20..20, note = squats),
                Row("Ягодичный мостик", 4, 15..15),
                Row("Отведение ног лёжа на боку", 3, 15..15),
                Row("Сгибание ног с резинкой", 3, 15..15),
                Row("Подъём на носки", 4, 20..20),
            ),
        )
        for (programme in programmes) PlanDay.values().forEach { day ->
            val rows = programme.exercises(day).map { Row(it.name, it.sets, it.min..it.max, it.timed, it.perSide, it.note) }
            assertEquals(day.name, spec[day].orEmpty(), rows)
            assertEquals(day.name, day in spec, day.hasSets)
        }
    }

    @Test fun theRoutineIsTheSpecsSevenItems() = programmes.forEach { programme ->
        assertEquals(
            listOf(
                "Повороты и наклоны головы: медленно, в удобной амплитуде, без кругов — 30 с",
                "Круги плечами — 10 вперёд, 10 назад",
                "Кошка-корова, малая амплитуда — 10",
                "Повороты грудного отдела на четвереньках — 8 на сторону",
                "Круги тазом — 10 в каждую сторону",
                "Выпад назад без поворота корпуса, неглубокий — 5 на сторону",
                "Круги голеностопом в удобной амплитуде — 10 на ногу",
            ),
            programme.routine.map { "${it.name} — ${it.amount}" },
        )
    }

    @Test fun theStretchBlockIsTheSpecsThreeItems() = programmes.forEach { programme ->
        assertEquals(
            listOf(
                "Растяжка сгибателей бедра в выпаде — 2 × 30 с на сторону",
                "Растяжка икр у стены, в удобной амплитуде — 2 × 30 с на ногу",
                "Растяжка груди в дверном проёме — 2 × 30 с",
            ),
            programme.stretches.map { "${it.name} — ${it.amount}" },
        )
        assertFalse(PlanDay.S in programme.week.values)
    }

    @Test fun onlyTheUpperBodyDaysCarryTheDayNote() {
        val note = "Резинку подбирать так, чтобы в конце подхода оставалось 2–3 повторения в запасе"
        for (programme in programmes) PlanDay.values().forEach { day ->
            assertEquals(day.name, note.takeIf { day == PlanDay.A1 || day == PlanDay.A2 }, programme.note(day))
        }
    }

    @Test fun theProgrammeHasNoLadders() = programmes.flatMap { it.allExercises }.forEach { exercise ->
        assertFalse(exercise.id, exercise.hasLadder)
        assertNull(exercise.id, exercise.next(exercise.startRung))
        // A rung chosen in the first build is passed over.
        assertEquals(exercise.id, exercise.startRung, exercise.rung("ноги на возвышении"))
    }

    @Test fun aStoredPlanDayIsAlwaysRead() {
        PlanDay.values().forEach { assertEquals(it, PlanDay.fromWire(it.name)) }
        assertEquals(PlanDay.L1, PlanDay.fromWire("L1"))
        assertFalse(PlanDay.L1 in TrainingPlan.week.values)
        assertNull(PlanDay.fromWire("Z9"))
        assertNull(PlanDay.fromWire(null))
    }

    // --- rungs, on a programme that has them -----------------------------------

    @Test fun theSpecsNotationIsReadIntoNumbers() {
        assertEquals(listOf(3, 8, 12), listOf(pushUp.sets, pushUp.min, pushUp.max))
        assertEquals("классические", pushUp.startRung.label)
        assertFalse(pushUp.timed)
        assertNull(pushUp.perSide)
        val sidePlank = LadderProgramme.exercise(PlanDay.B1, "b1_side_plank")!!
        assertEquals(listOf(2, 20, 30), listOf(sidePlank.sets, sidePlank.min, sidePlank.max))
        assertTrue(sidePlank.timed)
        assertEquals("на сторону", sidePlank.perSide)
        val climber = LadderProgramme.exercise(PlanDay.B2, "b2_mountain_climber")!!
        assertEquals(20 to 20, climber.min to climber.max)
    }

    @Test fun theChosenRungIsShownElseTheStartingOne() {
        assertEquals("классические", pushUp.rung(null).label)
        assertEquals("с колен", pushUp.rung("с колен").label)
        assertEquals("классические", pushUp.rung("нет такого").label)
        assertEquals("ноги на возвышении", pushUp.next(pushUp.startRung)!!.label)
        assertNull(pushUp.next(pushUp.ladder.last()))
    }

    // --- progression -----------------------------------------------------------

    private fun ready(bench: TrainingBench, rung: Rung? = null) = LadderProgramme.progression(
        bench.store.recentWorkouts(PlanDay.A1, 10).map { WorkoutLog(it, bench.store.workoutSets(it.id)) } +
            bench.store.recentWorkouts(PlanDay.B1, 10).map { WorkoutLog(it, bench.store.workoutSets(it.id)) },
        pushUp, rung,
    )

    @Test fun twoFullWorkoutsInARowAreReady() {
        val bench = TrainingBench(programme = LadderProgramme)
        assertFalse(ready(bench))
        bench.at("2026-11-09"); bench.workout(PlanDay.A1)
        assertFalse(ready(bench))
        bench.at("2026-11-16"); bench.workout(PlanDay.A1)
        assertTrue(ready(bench))
    }

    @Test fun anotherPlanDayInBetweenDoesNotReset() {
        val bench = TrainingBench(programme = LadderProgramme)
        bench.at("2026-11-09"); bench.workout(PlanDay.A1)
        bench.at("2026-11-10"); bench.workout(PlanDay.B1) { it.min }
        bench.at("2026-11-16"); bench.workout(PlanDay.A1)
        assertTrue(ready(bench))
    }

    @Test fun oneSetShortOrOneRepetitionShortIsNotReady() {
        val short = TrainingBench(programme = LadderProgramme)
        short.at("2026-11-09"); short.workout(PlanDay.A1)
        short.at("2026-11-16"); short.workout(PlanDay.A1, short = pushUp.id)
        assertFalse(ready(short))
        val fewer = TrainingBench(programme = LadderProgramme)
        fewer.at("2026-11-09"); fewer.workout(PlanDay.A1) { it.max - 1 }
        fewer.at("2026-11-16"); fewer.workout(PlanDay.A1)
        assertFalse(ready(fewer))
    }

    @Test fun setsOnAnotherRungDoNotCount() {
        val bench = TrainingBench(programme = LadderProgramme)
        bench.at("2026-11-09"); bench.workout(PlanDay.A1)
        bench.at("2026-11-16"); bench.workout(PlanDay.A1)
        assertTrue(ready(bench, pushUp.startRung))
        assertFalse(ready(bench, pushUp.next(pushUp.startRung)))
    }
}
