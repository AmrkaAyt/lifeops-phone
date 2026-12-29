package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The history of one exercise. Invented numbers only. */
class ExerciseHistoryTest {
    private val bench = TrainingBench()
    private fun history(id: String) = bench.training.exerciseHistory(id)!!

    private fun line(history: ExerciseHistory) = LineGeometry(
        listOf(history.totals), ChartFrame(0f, 0f, 100f, 100f), ValueScale.of(history.totals.map { it.value }, whole = true),
    ).plotted.single()

    /** A set as another programme logged it. */
    private fun oldSet(date: String, id: String, name: String, reps: Int) {
        bench.at(date)
        val workout = Workout.new(PlanDay.A1, bench.now, finished = true).also(bench.store::saveWorkout)
        bench.store.saveWorkoutSet(WorkoutSet("$date-$id", workout.id, id, name, "", 1, reps, null, 0))
    }

    @Test fun anExerciseDoneOnTwoDaysIsOneHistory() {
        bench.at("2026-11-16"); bench.workout(PlanDay.A1) { 10 }
        bench.at("2026-11-17"); bench.workout(PlanDay.B1)
        bench.at("2026-11-19"); bench.workout(PlanDay.A2, short = "a1_push_up") { 12 }
        val push = history("a1_push_up")
        assertEquals(listOf(PlanDay.A2, PlanDay.A1), push.workouts.map { it.workout.planDay })
        assertEquals(listOf(40.0, 36.0), push.totals.map { it.value })
        assertEquals(2, line(push).size)
        assertEquals("Лучший подход: 12 (19.11)", TrainingTexts.exerciseBest(push, bench.training.today()))
        assertEquals("План сейчас: A1 — 4 × 10; A2 — 4 × 10", TrainingTexts.exercisePlan(push))
        assertEquals(TrainingPlan.exercise(PlanDay.A2, "a1_push_up"), push.workouts.first().plan)
        assertEquals("19.11 · A2 · 12, 12, 12 · всего 36", TrainingTexts.exerciseWorkout(push.workouts.first(), bench.training.today()))
    }

    @Test fun timedExercisesCountSeconds() {
        bench.at("2026-11-18"); bench.workout(PlanDay.C1)
        val plank = history("a1_plank")
        assertTrue(plank.timed)
        assertEquals(listOf(120.0), plank.totals.map { it.value })
        assertEquals("Лучший подход: 30 с (18.11)", TrainingTexts.exerciseBest(plank, bench.training.today()))
        assertFalse(history("c1_bird_dog").timed)
        assertTrue(history("c1_abs_hold").timed)
    }

    @Test fun oneWorkoutIsAPointWithoutALine() {
        bench.at("2026-11-16"); bench.workout(PlanDay.A1)
        assertEquals(1, line(history("a1_push_up")).size)
        val none = history("b1_squat")
        assertTrue(none.workouts.isEmpty() && none.totals.isEmpty())
        assertNull(none.best)
        assertNull(bench.training.exerciseHistory("no_such"))
    }

    @Test fun aWorkoutStillGoingOnIsListedButNotCharted() {
        bench.at("2026-11-16"); bench.workout(PlanDay.A1) { 10 }
        bench.at("2026-11-23")
        val open = bench.training.start(PlanDay.A1)
        bench.training.addSet(open.id, "a1_push_up", 14)
        val push = history("a1_push_up")
        assertEquals(listOf(14, 40), push.workouts.map { it.total })
        assertEquals(listOf(40.0), push.totals.map { it.value })
        assertEquals(14, push.best!!.second.value)
        assertTrue(TrainingTexts.exerciseWorkout(push.workouts.first(), bench.training.today()).endsWith("ещё идёт"))
        // Deleted sets and workouts are gone from it.
        bench.training.deleteWorkout(open.id)
        assertEquals(1, history("a1_push_up").workouts.size)
    }

    @Test fun whatTheProgrammeNoLongerHasIsStillReachable() {
        oldSet("2026-10-05", "old_burpee", "Старое упражнение", 7)
        oldSet("2026-10-12", "old_lunge", "Другое старое", 8)
        oldSet("2026-10-19", "old_burpee", "Старое упражнение, новое имя", 9)
        bench.at("2026-11-16"); bench.workout(PlanDay.A1)
        assertEquals(
            listOf(ExerciseRef("old_burpee", "Старое упражнение, новое имя", false), ExerciseRef("old_lunge", "Другое старое", false)),
            bench.training.earlierExercises(),
        )
        val old = history("old_burpee")
        assertEquals(listOf(9, 7), old.workouts.map { it.total })
        assertNull(old.workouts.first().plan)
        assertEquals("В программе этого упражнения больше нет", TrainingTexts.exercisePlan(old))
        assertEquals(TrainingPlan.allExercises.map { it.id }.distinct().size + 2, bench.training.exerciseRefs().size)
    }

    @Test fun aNameGivenWholeIsThatExerciseAlone() {
        fun find(part: String) = ExerciseSearch.find(part, bench.training.exerciseRefs()).map { it.id }
        assertEquals(listOf("a1_plank"), find("планка"))
        assertEquals(listOf("b1_side_plank", "a1_plank"), find("ПЛАНК"))
        assertEquals(listOf("a1_lateral_raise"), find(" махи  руками в стороны "))
        assertEquals(listOf("b1_dead_bug"), find("мертвый"))
        assertEquals(emptyList<String>(), find("гантели"))
        assertEquals(emptyList<String>(), find("  "))
    }
}
