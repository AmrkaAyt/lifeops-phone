package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class TrainingViewsTest {
    private val monday = LocalDate.of(2026, 11, 23)

    // --- the bar ----------------------------------------------------------------

    @Test fun theStepsBarFromNothingToAboveTheGoal() {
        fun bar(value: Int) = GoalBar(value, 10_000, listOf(5_000, 7_000)).text().plain()
        assertEquals("░░░░░░░░░░ 0 из 10 000 (5 000 — · 7 000 —)", bar(0))
        assertEquals("▓▓▓▓░░░░░░ 4 999 из 10 000 (5 000 — · 7 000 —)", bar(4_999))
        assertEquals("▓▓▓▓▓░░░░░ 5 000 из 10 000 (5 000 ✓ · 7 000 —)", bar(5_000))
        assertEquals("▓▓▓▓▓▓░░░░ 6 200 из 10 000 (5 000 ✓ · 7 000 —)", bar(6_200))
        assertEquals("▓▓▓▓▓▓▓░░░ 7 000 из 10 000 (5 000 ✓ · 7 000 ✓)", bar(7_000))
        assertEquals("▓▓▓▓▓▓▓▓▓▓ 10 000 из 10 000 (5 000 ✓ · 7 000 ✓)", bar(10_000))
        assertEquals("▓▓▓▓▓▓▓▓▓▓ 14 300 из 10 000 (5 000 ✓ · 7 000 ✓)", bar(14_300))
        assertEquals("▓▓▓▓▓░░░░░ 2 из 4", GoalBar(2, 4).text())
        assertEquals(1f, GoalBar(5, 4).fraction)
    }

    @Test fun goalsStayWithinSense() {
        assertEquals(TrainingGoals(), TrainingGoals().sane())
        assertEquals(TrainingGoals(8_000, 8_000, 8_000, 7, 1, 7, 7, 1), TrainingGoals(9_000, 7_000, 8_000, 40, 0, 7, 9, -2).sane())
        assertEquals(6_500, TrainingGoals(stepsLower = 6_500, stepsMiddle = 100).sane().stepsMiddle)
    }

    // --- steps --------------------------------------------------------------------

    @Test fun twoAppsCountingTheSameHourAreNotAddedUp() {
        assertNull(StepsDay.total(emptyList()))
        assertEquals(1_700, StepsDay.total(listOf(StepHour("a", 0, 1_000), StepHour("b", 0, 1_200), StepHour("a", 1, 500))))
        assertEquals(0, StepsDay.total(listOf(StepHour("a", 0, 0))))
    }

    @Test fun unknownStepsAreNeverZero() {
        val bench = TrainingBench()
        assertNull(bench.training.day().stepsBar)
        assertNull(bench.training.week().stepDays)
        assertTrue(TrainingTexts.day(bench.training.day()).contains("Шаги: нет данных"))
        bench.steps.otherwise = Steps.NotConnected
        assertFalse(bench.training.week().stepsConnected)
        listOf(TrainingTexts.day(bench.training.day()), TrainingTexts.weekBars(bench.training.week())).forEach {
            assertTrue(it, it.contains("Health Connect не подключён"))
        }
        bench.steps.otherwise = Steps.Known(0)
        assertEquals(GoalBar(0, 10_000, listOf(5_000, 7_000)), bench.training.day().stepsBar)
    }

    // --- the day --------------------------------------------------------------------

    @Test fun aStrengthDayCountsItsSetsAndWhatIsDue() {
        val bench = TrainingBench().apply { at("2026-11-23") }
        val empty = bench.training.day()
        assertEquals(PlanDay.A1, empty.planDay)
        assertEquals(GoalBar(0, 17), empty.workoutBar)
        assertEquals(GoalBar(0, 1), empty.routineBar)
        assertEquals(listOf(DueKind.MORNING_WEIGHT, DueKind.TAPE), empty.due.map { it.kind })
        assertTrue(empty.due.none { it.entered })

        val workout = bench.training.start(PlanDay.A1)
        repeat(6) { bench.training.addSet(workout.id, "a1_push_up", 9) }
        bench.training.markRoutine()
        bench.training.enter(MeasureMoment.PRE, listOf(MeasureKind.PULSE to 70.0))
        bench.training.enter(MeasureMoment.OTHER, listOf(MeasureKind.WAIST to 90.0))
        val view = bench.training.day()
        assertTrue(view.workoutOpen)
        assertTrue(view.routineDone)
        // Two sets more than planned do not stand for another exercise.
        assertEquals(GoalBar(4, 17), view.workoutBar)
        // Nothing before or after a workout is due, entered or not.
        assertEquals(listOf(DueKind.MORNING_WEIGHT to false, DueKind.TAPE to true), view.due.map { it.kind to it.entered })
        // The next day the tape is not due any more.
        bench.at("2026-11-24")
        assertFalse(bench.training.day().due.any { it.kind == DueKind.TAPE })
    }

    @Test fun lightAndRestDays() {
        val bench = TrainingBench().apply { at("2026-11-28") }
        assertEquals(GoalBar(0, 1), bench.training.day().workoutBar)
        assertTrue(bench.training.markLightDay())
        assertFalse(bench.training.markLightDay())
        assertEquals(GoalBar(1, 1), bench.training.day().workoutBar)
        bench.at("2026-11-29")
        assertNull(bench.training.day().workoutBar)
        assertFalse(bench.training.markLightDay())
    }

    @Test fun theStretchBlockIsMarkedOnceADay() {
        val bench = TrainingBench().apply { at("2026-11-29") }
        assertEquals(GoalBar(0, 1), bench.training.day().stretchBar)
        assertTrue(bench.training.markStretch())
        assertFalse(bench.training.markStretch())
        val day = bench.training.day()
        assertEquals(GoalBar(1, 1), day.stretchBar)
        assertFalse(day.routineDone || day.lightDone)
        assertNull(day.workout)
        val week = bench.training.week()
        assertEquals(GoalBar(1, 7), week.stretchesBar)
        assertEquals(listOf(0, 0, 0), listOf(week.strength, week.light, week.routines))
        bench.at("2026-11-30")
        assertFalse(bench.training.day().stretchDone)
        assertTrue(bench.training.markStretch())
        assertEquals(1, bench.training.week().stretches)
        // Marked by mistake: taken back.
        assertTrue(bench.training.deleteWorkout(bench.store.workoutRows.values.last().id))
        assertEquals(0, bench.training.week().stretches)
    }

    @Test fun aStoredRowOfAnUnknownPlanDayIsPassedOver() {
        val bench = TrainingBench().apply { at("2026-11-23") }
        val workout = bench.workout(PlanDay.A1)
        bench.store.storedPlanDays[workout.id] = "Z9"
        val day = bench.training.day()
        assertNull(day.workout)
        assertEquals(GoalBar(0, 17), day.workoutBar)
        assertEquals(0, bench.training.week().strength)
        assertTrue(bench.training.markStretch())
        assertEquals(PlanDay.A1, bench.training.start(PlanDay.A1).planDay)
    }

    // --- a workout ----------------------------------------------------------------------

    @Test fun thereIsOneOpenWorkoutAndAForgottenOneIsClosed() {
        val bench = TrainingBench(programme = LadderProgramme).apply { at("2026-11-23") }
        val first = bench.training.start(PlanDay.A1)
        assertEquals(first, bench.training.start(PlanDay.A1))
        bench.training.addSet(first.id, "a1_plank", 40)
        assertEquals(40, bench.store.workoutSets(first.id).single().seconds)
        bench.at("2026-11-24")
        assertNull(bench.training.open())
        assertNull(bench.training.addSet(first.id, "a1_plank", 40))
        assertEquals(1, bench.training.week().strength)
        val second = bench.training.start(PlanDay.B1)
        assertTrue(second.id != first.id)
        assertEquals(bench.store.workoutSets(first.id).single().updatedAtMillis, bench.store.workout(first.id)!!.finishedAtMillis)
        assertEquals(listOf(second), bench.store.openWorkouts())
    }

    @Test fun setsAreCorrectedAndRemoved() {
        val bench = TrainingBench().apply { at("2026-11-23") }
        val workout = bench.training.start(PlanDay.A1)
        val sets = listOf(8, 9, 10).map { bench.training.addSet(workout.id, "a1_push_up", it)!! }
        assertEquals(listOf(1, 2, 3), sets.map { it.setNo })
        assertNull(bench.training.addSet(workout.id, "b1_squat", 10))
        assertNull(bench.training.addSet(workout.id, "a1_push_up", 0))
        assertEquals(12, bench.training.editSet(sets[0].id, 12)!!.reps)
        assertEquals(sets[2].id, bench.training.removeLastSet(workout.id, "a1_push_up")!!.id)
        assertTrue(bench.training.deleteSet(sets[1].id))
        assertFalse(bench.training.deleteSet(sets[1].id))
        assertEquals(listOf(12), bench.store.workoutSets(workout.id).map { it.value })
        assertEquals(3, bench.store.setRows.size)
        assertTrue(bench.training.deleteWorkout(workout.id))
        assertNull(bench.training.day().workout)
    }

    @Test fun setsOutsideTheProgrammeAreShownByTheirStoredNameAndCounted() {
        val bench = TrainingBench().apply { at("2026-11-23") }
        val workout = bench.training.start(PlanDay.A1)
        // "a1_plank" is in the programme, on another day: it is outside this one.
        listOf("a1_gone" to "Прежнее упражнение", "a1_gone" to "Прежнее упражнение", "a1_plank" to "Планка на локтях").forEachIndexed { index, (id, name) ->
            bench.store.saveWorkoutSet(WorkoutSet("set$index", workout.id, id, name, "", index + 1, 11 + index, null, 1))
        }
        val open = bench.training.day()
        assertEquals(listOf("Прежнее упражнение" to 2, "Планка на локтях" to 1), open.outside.map { it.name to it.sets.size })
        assertEquals(GoalBar(0, 17), open.workoutBar)
        val text = TrainingTexts.day(open)
        assertTrue(text, text.indexOf("• Прежнее упражнение (нет в плане) · сделано: 11, 12") > text.indexOf("4. Махи руками"))
        assertNull(bench.training.addSet(workout.id, "a1_gone", 10))
        assertNull(bench.training.openExercise(workout.id, "a1_gone"))

        // They alone make the workout count for the week.
        bench.training.finish(workout.id)
        assertEquals(1, bench.training.week().strength)
        assertTrue(bench.training.deleteSet("set0"))
        assertEquals(listOf(12), bench.training.day().outside.first().sets.map { it.value })
    }

    // --- the week -------------------------------------------------------------------------

    @Test fun anEmptyWeek() {
        val week = TrainingViews.week(monday.plusDays(2), TrainingGoals(), emptyList(), emptyList(), emptyMap())
        assertEquals(monday to monday.plusDays(6), week.from to week.to)
        assertEquals(listOf(0, 0, 0, 0), listOf(week.strength, week.light, week.routines, week.stretches))
        assertNull(week.stepDaysBar)
        assertFalse(week.tapeUsed)
        assertTrue(week.days.none { it.done || it.routineDone || it.stretchDone })
    }

    private fun fullWeek(bench: TrainingBench, from: LocalDate) = (0L..6L).forEach { offset ->
        val date = from.plusDays(offset)
        bench.at(date.toString())
        bench.training.markRoutine()
        bench.training.markStretch()
        bench.steps.days[date] = Steps.Known(if (offset == 6L) 4_999 else 7_000)
        val planDay = TrainingPlan.planDay(date)
        when {
            planDay.hasSets -> bench.workout(planDay)
            planDay.isMarkedLight -> bench.training.markLightDay()
            else -> bench.training.enter(MeasureMoment.OTHER, listOf(MeasureKind.WAIST to 90.0))
        }
    }

    @Test fun aFullWeek() {
        val bench = TrainingBench()
        fullWeek(bench, monday)
        val week = bench.training.week()
        assertEquals(listOf(4, 2, 7, 7, 6), listOf(week.strength, week.light, week.routines, week.stretches, week.stepDays))
        assertTrue(week.tapeUsed)
        assertTrue(week.days.dropLast(1).all { it.done })
        assertTrue(week.days.all { it.routineDone && it.stretchDone })
        assertEquals(1f, week.strengthBar.fraction)
        assertEquals(1f, week.lightBar.fraction)
    }

    @Test fun aWeekThatCrossesAMonthTakesOnlyItsOwnDays() {
        val bench = TrainingBench()
        fullWeek(bench, monday)
        fullWeek(bench, LocalDate.of(2026, 11, 30))
        val week = bench.training.week(LocalDate.of(2026, 12, 2))
        assertEquals(LocalDate.of(2026, 11, 30) to LocalDate.of(2026, 12, 6), week.from to week.to)
        assertEquals(listOf(4, 2, 7, 7, 6), listOf(week.strength, week.light, week.routines, week.stretches, week.stepDays))
    }

    @Test fun theCoreDayIsLoggedInSetsAndCountsAsALightDay() {
        val bench = TrainingBench().apply { at("2026-11-25") }
        val planned = bench.training.day()
        assertEquals(PlanDay.C1, planned.planDay)
        assertEquals(GoalBar(0, 16), planned.workoutBar)
        assertEquals(listOf(DueKind.MORNING_WEIGHT, DueKind.TAPE), planned.due.map { it.kind })
        assertFalse(bench.training.markLightDay())
        // Nothing done in it: not a light day yet.
        bench.training.finish(bench.training.start(PlanDay.C1).id)
        assertEquals(0, bench.training.week().light)
        bench.workout(PlanDay.C1)
        val week = bench.training.week()
        assertEquals(listOf(0, 1), listOf(week.strength, week.light))
        assertTrue(week.days[2].done)
        assertEquals(GoalBar(16, 16), bench.training.day().workoutBar)
        assertTrue(bench.training.day().workoutDone)
    }

    @Test fun aLightDayStoredByTheFirstProgrammeStillReads() {
        val bench = TrainingBench().apply { at("2026-11-25") }
        bench.store.saveWorkout(Workout.new(PlanDay.L1, bench.now, finished = true))
        val day = bench.training.day()
        assertEquals(PlanDay.C1, day.workoutDay)
        assertNull(day.workout)
        assertTrue(TrainingTexts.day(day).contains("Мёртвый жук"))
        val week = bench.training.week()
        assertEquals(1, week.light)
        assertTrue(TrainingTexts.weekPlan(week, bench.training.today()).contains("(C1) ✓"))
    }

    @Test fun aWorkoutWithNoSetsOrStillOpenDoesNotCount() {
        val bench = TrainingBench().apply { at("2026-11-23") }
        bench.training.finish(bench.training.start(PlanDay.A1).id)
        assertEquals(0, bench.training.week().strength)
        val open = bench.training.start(PlanDay.A1)
        bench.training.addSet(open.id, "a1_push_up", 10)
        assertEquals(0, bench.training.week().strength)
        bench.training.finish(open.id)
        assertEquals(1, bench.training.week().strength)
    }

    // --- the measurements --------------------------------------------------------------------

    @Test fun theScalesWeightIsShownBeforeTheTypedOneAndBothStay() {
        val bench = TrainingBench().apply { at("2026-11-25", "07:30") }
        fun line() = TrainingTexts.weightToday(bench.training.day().morningWeight)
        assertTrue(line(), line().contains("ещё нет") && line().contains("/m 82.4"))
        bench.training.enter(MeasureMoment.MORNING, listOf(MeasureKind.WEIGHT to 82.4))
        assertEquals("Вес сегодня утром: 82,4 кг (вручную)", line())
        assertEquals(82.4, bench.training.trends().weightThisWeek!!, 1e-9)

        val at = bench.now.minusMinutes(20).toInstant().toEpochMilli()
        WeightIntake(bench.store, { EvalFixture.zone }) { at }
            .take(listOf(HealthItem(HealthType.WEIGHT, "w1", "com.example.scale", "scale", at, null, 81.9, at)))
        assertEquals("Вес сегодня утром: 81,9 кг (с весов)", line())
        assertEquals(81.9, bench.training.trends().weightThisWeek!!, 1e-9)
        assertTrue(bench.training.day().due.first().entered)
        assertEquals(listOf(81.9, 82.4), bench.store.measurements(bench.training.today(), bench.training.today(), MeasureKind.WEIGHT).map { it.value })
        val progress = TrainingTexts.progress(bench.training.week(), bench.training.trends())
        assertTrue(progress, progress.contains("Вес сегодня утром: 81,9 кг (с весов)\nВес утром: в среднем 81,9 кг"))
        // Undoing a typed entry never takes the scale's weight, even of the same moment.
        assertEquals(0, bench.training.undoEntry(at))
    }

    @Test fun aScaleThatCannotReachThePhoneIsNamedOnce() {
        val bench = TrainingBench()
        fun text() = TrainingTexts.day(bench.training.day())
        assertFalse(text().contains("не придёт"))
        mapOf(WeightAccess.NOT_CONNECTED to "не подключён", WeightAccess.NOT_ALLOWED to "нет доступа к весу").forEach { (access, words) ->
            bench.steps.access = access
            val line = text().lines().single { it.contains("не придёт") }
            assertTrue(line, line.contains(words) && line.contains("Настройки → «Здоровье»"))
        }
        bench.training.enter(MeasureMoment.MORNING, listOf(MeasureKind.WEIGHT to 82.4))
        assertTrue(text().contains("82,4 кг (вручную)"))
    }

    @Test fun theWeightIsAveragedByWeekAndADayCountsOnce() {
        val bench = TrainingBench()
        fun weigh(date: String, value: Double, time: String = "07:00") {
            bench.at(date, time)
            bench.training.enter(MeasureMoment.MORNING, listOf(MeasureKind.WEIGHT to value))
        }
        assertNull(bench.training.trends().weightThisWeek)
        weigh("2026-11-16", 83.0)
        weigh("2026-11-22", 82.0)
        weigh("2026-11-23", 99.0)
        weigh("2026-11-23", 82.0, "07:05") // entered again: a correction
        weigh("2026-11-25", 81.0)
        bench.training.enter(MeasureMoment.POST, listOf(MeasureKind.WEIGHT to 60.0))
        val trends = bench.training.trends()
        assertEquals(81.5, trends.weightThisWeek!!, 1e-9)
        assertEquals(82.5, trends.weightLastWeek!!, 1e-9)
    }

    @Test fun theTapeIsComparedWithTheValueNearestToFourWeeksAgo() {
        val bench = TrainingBench()
        fun waist(date: String, value: Double) {
            bench.at(date)
            bench.training.enter(MeasureMoment.OTHER, listOf(MeasureKind.WAIST to value))
        }
        waist("2026-10-10", 93.0)
        waist("2026-10-26", 92.0)
        waist("2026-11-15", 91.0)
        waist("2026-11-25", 90.0)
        bench.training.enter(MeasureMoment.OTHER, listOf(MeasureKind.CHEST to 101.0))
        val (waist, chest) = bench.training.trends().tape
        assertEquals(90.0, waist.latest.value, 0.0)
        assertEquals(92.0, waist.earlier!!.value, 0.0)
        assertEquals(-2.0, waist.change!!, 1e-9)
        assertNull(chest.earlier)
        val text = TrainingTexts.progress(bench.training.week(), bench.training.trends())
        assertTrue(text, text.contains("Талия: 90 см (26.10: 92, −2)"))
        assertTrue(text, text.contains("Грудь: 101 см (раньше значений нет)"))
    }
}
