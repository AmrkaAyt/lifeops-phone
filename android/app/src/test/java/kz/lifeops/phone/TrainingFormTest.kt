package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules behind the tab. Invented numbers only. */
class TrainingFormTest {
    private val bench = TrainingBench(programme = LadderProgramme).apply { at("2026-11-23") }
    private fun pushUp() = bench.training.day().exercises.first()

    @Test fun theStepperStartsFromTheSetBeforeTheLastResultOrThePlan() {
        assertEquals(8, TrainingForm.suggested(pushUp()))
        bench.workout(PlanDay.A1) { it.min + 1 }
        bench.at("2026-11-30")
        assertEquals(9, TrainingForm.suggested(pushUp()))
        val workout = bench.training.start(PlanDay.A1)
        bench.training.addSet(workout.id, "a1_push_up", 11)
        assertEquals(11, TrainingForm.suggested(pushUp()))
    }

    @Test fun aNewRungStartsFromThePlan() {
        bench.workout(PlanDay.A1)
        bench.at("2026-11-30")
        bench.training.chooseRung("a1_push_up", "ноги на возвышении")
        assertEquals(8, TrainingForm.suggested(pushUp()))
    }

    @Test fun theStepperStaysWithinWhatASetMayHave() {
        assertEquals(9, TrainingForm.step(8, timed = false, up = true))
        assertEquals(1, TrainingForm.step(1, timed = false, up = false))
        assertEquals(Training.MAX_VALUE, TrainingForm.step(Training.MAX_VALUE, timed = false, up = true))
        assertEquals(35, TrainingForm.step(30, timed = true, up = true))
        assertEquals(35, TrainingForm.step(33, timed = true, up = true))
        assertEquals(30, TrainingForm.step(33, timed = true, up = false))
        assertEquals(25, TrainingForm.step(30, timed = true, up = false))
        assertEquals(5, TrainingForm.step(5, timed = true, up = false))
    }

    @Test fun aFormStoresWhatWasFilledOrNothing() {
        fun read(weight: String, pulse: String, feeling: String) =
            TrainingForm.read(listOf(MeasureKind.WEIGHT to weight, MeasureKind.PULSE to pulse, MeasureKind.FEELING to feeling))
        assertEquals(FormResult.Values(listOf(MeasureKind.WEIGHT to 77.5, MeasureKind.FEELING to 4.0)), read(" 77,5 ", "", "4"))
        assertEquals(FormResult.Empty, read("", " ", ""))
        assertEquals(FormResult.Wrong(MeasureKind.WEIGHT), read("7", "70", ""))
        assertEquals(FormResult.Wrong(MeasureKind.PULSE), read("77", "70.5", ""))
        assertEquals(FormResult.Wrong(MeasureKind.FEELING), read("", "", "6"))
        assertNull(TrainingForm.value(MeasureKind.WEIGHT, "7.7.5"))
    }

    @Test fun goalsAreTakenOnlyWhenTheyMakeSense() {
        assertEquals(TrainingGoals(6_000, 8_000, 9_000, 3, 1, 5, 4, 6), TrainingForm.goals(listOf("6000", "8000", "9000", "3", "1", "5", "4", "6")))
        assertNull(TrainingForm.goals(listOf("9000", "9000", "6000", "3", "1", "5", "4", "6")))
        assertNull(TrainingForm.goals(listOf("6000", "5000", "9000", "3", "1", "5", "4", "6")))
        assertNull(TrainingForm.goals(listOf("6000", "9500", "9000", "3", "1", "5", "4", "6")))
        assertNull(TrainingForm.goals(listOf("6000", "8000", "9000", "3", "1", "5", "8", "6")))
        assertNull(TrainingForm.goals(listOf("6000", "8000", "9000", "8", "1", "5", "4", "6")))
        assertNull(TrainingForm.goals(listOf("6000", "8000", "", "3", "1", "5", "4", "6")))
    }

    @Test fun thePlanShowsEveryStrengthDayWithTheChosenRungs() {
        bench.training.chooseRung("b1_squat", "до стула")
        repeat(2) { week -> bench.at("2026-12-0${3 + week * 6}"); bench.workout(PlanDay.A2) }
        val plan = bench.training.plan()
        assertEquals(listOf(PlanDay.A1, PlanDay.B1, PlanDay.A2, PlanDay.B2), plan.keys.toList())
        assertEquals(LadderProgramme.allExercises, plan.values.flatten().map { it.exercise })
        assertEquals("до стула", plan.getValue(PlanDay.B1).first().rung.label)
        plan.getValue(PlanDay.A2).forEach { assertEquals(it.exercise.id, it.nextRung != null, it.readyToStepUp) }
        assertTrue(plan.getValue(PlanDay.A1).none { it.readyToStepUp })
    }

    @Test fun theBuiltInPlanShowsEveryDayWithSetsAndNoStepUp() {
        val own = TrainingBench()
        listOf("2026-11-09", "2026-11-16").forEach { monday ->
            TrainingPlan.daysWithSets().forEach { own.at(monday); own.workout(it) }
        }
        val plan = own.training.plan()
        assertEquals(listOf(PlanDay.A1, PlanDay.B1, PlanDay.C1, PlanDay.A2, PlanDay.B2), plan.keys.toList())
        assertEquals(TrainingPlan.allExercises, plan.values.flatten().map { it.exercise })
        assertTrue(plan.values.flatten().none { it.readyToStepUp || it.nextRung != null })
        // The last result is that plan day's own, and the stepper starts from it.
        assertEquals(listOf(30, 20), listOf(PlanDay.B1, PlanDay.B2).map { TrainingForm.suggested(plan.getValue(it).first()) })
    }

    /** What the tab stores, the bot's messages show, and the other way round. */
    @Test fun aWorkoutGoesOnBetweenTheTabAndTheBot() {
        val bot = TrainingBot(bench.training, MemoryTrainingState())
        val date = bench.training.today()
        bot.press(TgCallback("1", 1, "tr:go:$date", 5), 1)
        val open = bench.training.day()
        assertTrue(open.workoutOpen)
        bench.training.addSet(open.workout!!.id, "a1_push_up", 13)
        val message = bot.press(TgCallback("2", 1, "tr:go:$date", 5), 1).filterIsInstance<Outgoing.Text>().single()
        assertTrue(message.buttons.flatten().any { "13" in it.text && "1 из 3" in it.text })
    }
}
