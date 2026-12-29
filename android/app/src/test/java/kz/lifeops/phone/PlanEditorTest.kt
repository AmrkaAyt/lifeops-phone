package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/** The programme as rows and the owner's edits of it. Invented exercises and numbers. */
class PlanEditorTest {
    private val monday = LocalDate.of(2026, 11, 23)
    private val bench = TrainingBench().apply { at("2026-11-23") }
    private val training get() = bench.training
    private val editor get() = bench.editor

    private fun draft(name: String, sets: Int = 3, min: Int = 11, max: Int = 14, timed: Boolean = false, perSide: String? = null, note: String? = null) =
        ExerciseDraft(name, sets, min, max, timed, perSide, note)

    private fun ids(day: PlanDay = PlanDay.A1) = training.programme.exercises(day).map { it.id }
    private fun rows() = bench.store.planRows()
    private fun done(refusal: String?) = assertNull(refusal, refusal)
    private fun refused(refusal: String?, words: String) {
        assertNotNull(words, refusal)
        assertTrue(refusal, refusal!!.contains(words))
    }

    private fun bot(bench: TrainingBench = this.bench) = TrainingBot(bench.training, MemoryTrainingState())
    private fun train(bench: TrainingBench = this.bench) = bot(bench).train(1).filterIsInstance<Outgoing.Text>().single()
    private fun TrainingBot.go() = press(TgCallback("c", 1, "tr:go:${training.today()}", 5), 1).filterIsInstance<Outgoing.Text>().last()

    /** What was logged: an edit of the plan changes none of it. */
    private fun logged() = Triple(bench.store.workoutRows.toMap(), bench.store.setRows.toMap(), bench.store.measurementRows.toMap())

    // --- after the upgrade ------------------------------------------------------------

    @Test fun theRowsAreTheBuiltInProgramme() {
        val rows = RowsProgramme(PlanRows.builtIn(1))
        assertEquals(TrainingPlan.week, rows.week)
        assertEquals(TrainingPlan.allExercises, rows.allExercises)
        assertEquals(TrainingPlan.ROUTINE to TrainingPlan.STRETCHES, rows.routine to rows.stretches)
        PlanDay.values().forEach { assertEquals(it.title to TrainingPlan.note(it), rows.title(it) to rows.note(it)) }
        val all = PlanRows.builtIn(1)
        assertEquals(all.exercises.size, all.exercises.map { it.id }.toSet().size)
        assertEquals(all.items.size, all.items.map { it.id }.toSet().size)
    }

    @Test fun trainTheDayAndTheWeekAreWhatTheyWereBefore() {
        val before = TrainingBench(programme = TrainingPlan)
        listOf(before, bench).forEach { it.at("2026-11-16"); it.workout(PlanDay.A1) { exercise -> exercise.min } }
        (0L..6L).map { monday.plusDays(it) }.forEach { date ->
            listOf(before, bench).forEach { it.at(date.toString()) }
            assertEquals(train(before), train())
            assertEquals(before.training.day().copy(exercises = emptyList()), training.day().copy(exercises = emptyList()))
            assertEquals(before.training.day().exercises.map { it.exercise }, training.day().exercises.map { it.exercise })
            assertEquals(before.training.week(), training.week())
            assertEquals(TrainingTexts.weekPlan(before.training.week(), date), TrainingTexts.weekPlan(training.week(), date))
        }
        assertEquals(before.training.plan().mapValues { (_, items) -> items.map { it.exercise } }, training.plan().mapValues { (_, items) -> items.map { it.exercise } })
    }

    // --- exercises ----------------------------------------------------------------------

    @Test fun anExerciseIsChanged() {
        done(editor.changeExercise(PlanDay.A1, "a1_lateral_raise", draft("  Махи  с лентой ", 2, 20, 25, timed = true, perSide = "на сторону", note = "спокойно")))
        val changed = training.day().exercises.last().exercise
        assertEquals(Exercise.of(PlanDay.A1, "a1_lateral_raise", "Махи с лентой", "2 × 20–25 с на сторону", note = "спокойно"), changed)
        assertTrue(train().text, train().text.contains("\n4. Махи с лентой — 2 × 20–25 с на сторону (спокойно)\n"))
        assertEquals(GoalBar(0, 16), training.day().workoutBar)
        done(editor.changeExercise(PlanDay.A1, "a1_lateral_raise", draft("Махи с лентой", note = " ")))
        assertNull(training.day().exercises.last().exercise.note)
    }

    @Test fun aNameIsTheExercisesOnEveryDayTheRestIsTheDaysOwn() {
        done(editor.changeExercise(PlanDay.A1, "a1_push_up", draft("Отжимания от скамьи", 2, 6, 7)))
        assertEquals("Отжимания от скамьи" to "2 × 6–7", training.programme.exercise(PlanDay.A1, "a1_push_up")!!.let { it.name to it.amount })
        assertEquals("Отжимания от скамьи" to "4 × 10", training.programme.exercise(PlanDay.A2, "a1_push_up")!!.let { it.name to it.amount })
        // A second exercise of one name would split what the owner sees as one history.
        refused(editor.changeExercise(PlanDay.A1, "a1_push_up", draft("ПЛАНКА")), "«Планка» в плане уже есть")
    }

    @Test fun exercisesMoveWithinTheirDay() {
        val before = ids()
        done(editor.moveExercise(PlanDay.A1, before[2], up = true))
        assertEquals(listOf(before[0], before[2], before[1], before[3]), ids())
        assertTrue(train().text.contains("\n2. Тяга резинки сидя — "))
        done(editor.moveExercise(PlanDay.A1, before[2], up = false))
        assertEquals(before, ids())
        // Nothing beyond the edges, and nothing written.
        val rows = rows()
        done(editor.moveExercise(PlanDay.A1, before.first(), up = true))
        done(editor.moveExercise(PlanDay.A1, before.last(), up = false))
        assertTrue(rows === rows())
        // One taken out is stepped over.
        done(editor.takeOut(PlanDay.A1, before[1]))
        done(editor.moveExercise(PlanDay.A1, before[2], up = true))
        assertEquals(listOf(before[2], before[0], before[3]), ids())
    }

    @Test fun anExerciseIsTakenOutAndPutBackInItsPlace() {
        val before = ids()
        done(editor.takeOut(PlanDay.A1, "a1_band_row"))
        assertEquals(before - "a1_band_row", ids())
        assertFalse(train().text.contains("Тяга резинки сидя"))
        assertEquals(GoalBar(0, 12), training.day().workoutBar)
        assertTrue("a1_band_row" in ids(PlanDay.A2))
        done(editor.putBack(PlanDay.A1, "a1_band_row"))
        assertEquals(before, ids())
        before.drop(1).forEach { done(editor.takeOut(PlanDay.A1, it)) }
        refused(editor.takeOut(PlanDay.A1, before.first()), "хотя бы одно")
        assertEquals(1, ids().size)
    }

    @Test fun aNewExerciseIsAddedAndLogged() {
        done(editor.addExercise(PlanDay.A1, draft("Тяга гири", note = "без спешки")))
        val added = training.programme.exercises(PlanDay.A1).last()
        assertEquals("Тяга гири" to "3 × 11–14", added.name to added.amount)
        assertTrue(added.id, Regex("n_[0-9a-f]{8}").matches(added.id))
        assertTrue(train().text.contains("\n5. Тяга гири — 3 × 11–14 (без спешки)\n"))
        val workout = training.start(PlanDay.A1)
        assertEquals("Тяга гири", training.addSet(workout.id, added.id, 12)!!.exerciseName)
        refused(editor.addExercise(PlanDay.A1, draft("тяга  ГИРИ")), "уже есть")
        refused(editor.addExercise(PlanDay.L2, draft("Наклоны")), "нет упражнений")
    }

    @Test fun anExerciseNamedLikeAnotherIsThatExercise() {
        done(editor.addExercise(PlanDay.B1, draft("ОТЖИМАНИЯ", 2)))
        val added = training.programme.exercises(PlanDay.B1).last()
        assertEquals("a1_push_up" to "Отжимания", added.id to added.name)
        bench.workout(PlanDay.A1); bench.at("2026-11-24"); bench.workout(PlanDay.B1)
        assertEquals(listOf(PlanDay.B1, PlanDay.A1), training.exerciseHistory("a1_push_up")!!.workouts.map { it.workout.planDay })
        // Added again where it was taken out: back with the new numbers, one row still.
        done(editor.takeOut(PlanDay.B1, "a1_push_up"))
        done(editor.addExercise(PlanDay.B1, draft("отжимания", 5)))
        assertEquals(5, training.programme.exercise(PlanDay.B1, "a1_push_up")!!.sets)
        assertEquals(1, rows().exercises.count { it.day == PlanDay.B1 && it.exerciseId == "a1_push_up" })
        // One only logged long ago is found by the name it was logged with.
        val old = Workout.new(PlanDay.A1, bench.now, finished = true).also(bench.store::saveWorkout)
        bench.store.saveWorkoutSet(WorkoutSet("s", old.id, "a0_old", "Прыжки на месте", "", 1, 9, null, 1))
        done(editor.addExercise(PlanDay.B2, draft("прыжки на месте")))
        assertEquals("a0_old", ids(PlanDay.B2).last())
    }

    // --- days, the routine and the stretch block -------------------------------------------

    @Test fun aDayIsRenamedAndNoted() {
        done(editor.changeDay(PlanDay.A1, "Верх и спина", "не торопиться"))
        done(editor.changeDay(PlanDay.R, "Тихий день", ""))
        val text = train().text
        assertTrue(text, text.startsWith("Понедельник, 23 ноября — Верх и спина (A1)\nне торопиться\n"))
        val week = TrainingTexts.weekPlan(training.week(), monday)
        assertTrue(week, week.contains("Верх и спина (A1)") && week.contains("Тихий день"))
        assertTrue(bot().go().let { training.open() != null })
        assertEquals("Верх и спина", training.day().workoutTitle)
        assertEquals("Сегодня по плану: Верх и спина (A1). Подробно: /train", TrainingTexts.morningLine(PlanDay.A1, training.programme.title(PlanDay.A1)))
    }

    @Test fun twoDaysSwapWeekdaysAndEveryWeekdayKeepsOne() {
        done(editor.swapDays(PlanDay.A1, PlanDay.R))
        assertEquals(PlanDay.R, training.day().planDay)
        assertTrue(train().text.contains("— Отдых"))
        assertEquals(PlanDay.A1, training.programme.week[DayOfWeek.SUNDAY])
        assertEquals(PlanDay.A1, training.week().days.last().planDay)
        done(editor.swapDays(PlanDay.C1, PlanDay.L2))
        done(editor.swapDays(PlanDay.C1, PlanDay.C1))
        assertEquals(DayOfWeek.values().toSet(), training.programme.week.keys)
        assertEquals(TrainingPlan.week.values.toSet(), training.programme.week.values.toSet())
        // What a day counts for goes with it.
        bench.at("2026-11-29"); bench.workout(PlanDay.A1)
        assertEquals(1, training.week().strength)
        assertTrue(training.week().days.last().done)
    }

    @Test fun theItemsAreRewordedAddedRemovedAndReordered() {
        done(editor.changeItem("m_cat_cow", "Волна спиной", "7"))
        done(editor.addItem(PlanDay.M, "Махи руками", ""))
        done(editor.removeItem("m_neck"))
        done(editor.moveItem("m_cat_cow", up = true))
        done(editor.addItem(PlanDay.S, "Растяжка плеч", "2 × 25 с"))
        done(editor.moveItem("s_chest", up = true))
        val text = train().text
        assertTrue(text, text.contains("один круг:\n• Волна спиной — 7\n• Круги плечами — 10 вперёд, 10 назад\n"))
        assertTrue(text, text.contains("\n• Махи руками\n\nУпражнения:"))
        assertFalse(text, text.contains("Повороты и наклоны головы"))
        assertEquals(listOf("Растяжка сгибателей бедра в выпаде", "Растяжка груди в дверном проёме", "Растяжка икр у стены, в удобной амплитуде", "Растяжка плеч"), training.day().stretches.map { it.name })
        training.programme.stretches.drop(1).forEach { done(editor.removeItem(it.id)) }
        refused(editor.removeItem("s_hip_flexor"), "хотя бы один")
        refused(editor.changeItem("m_neck", "Другое", ""), "больше нет")
    }

    // --- limits -----------------------------------------------------------------------------

    @Test fun everyLimitIsRefusedByNameAndNothingIsStored() {
        val rows = rows()
        listOf(
            draft("Новое", sets = 0) to "от 1 до 10", draft("Новое", sets = 11) to "от 1 до 10",
            draft("Новое", min = 0) to "Повторений в подходе может быть от 1 до 200", draft("Новое", max = 201) to "от 1 до 200",
            draft("Новое", min = 4, max = 30, timed = true) to "Секунд в подходе может быть от 5 до 600", draft("Новое", min = 30, max = 601, timed = true) to "от 5 до 600",
            draft("Новое", min = 9, max = 8) to "больше",
            draft("  ") to "от 1 до 60", draft("н".repeat(61)) to "от 1 до 60", draft("Новое", note = "н".repeat(121)) to "до 120",
        ).forEach { (draft, words) ->
            refused(editor.addExercise(PlanDay.A1, draft), words)
            refused(editor.changeExercise(PlanDay.A1, "a1_push_up", draft), words)
        }
        refused(editor.changeDay(PlanDay.A1, "", ""), "от 1 до 60")
        refused(editor.changeDay(PlanDay.A1, "н".repeat(61), ""), "от 1 до 60")
        refused(editor.changeDay(PlanDay.A1, "День", "н".repeat(121)), "до 120")
        refused(editor.changeItem("m_neck", " ", "1"), "от 1 до 120")
        refused(editor.addItem(PlanDay.S, "н".repeat(121), "1"), "от 1 до 120")
        refused(editor.addItem(PlanDay.S, "Пункт", "1".repeat(61)), "до 60")
        refused(editor.takeOut(PlanDay.B1, "a1_plank"), "больше нет")
        assertTrue(rows === rows())
        // The ends themselves are allowed.
        done(editor.addExercise(PlanDay.A1, draft("н".repeat(60), 10, 1, 200, note = "н".repeat(120))))
        done(editor.addExercise(PlanDay.A1, draft("Ещё одно", 1, 5, 600, timed = true)))
        // The built-in items can be saved as they are.
        TrainingPlan.ROUTINE.forEach { done(editor.changeItem(it.id, it.name, it.amount)) }
    }

    @Test fun whatIsTypedBecomesADraft() {
        assertEquals(draft("Имя", 3, 12, 12, note = ""), ExerciseDraft.typed("Имя", " 3 ", "12", " ", false, null, ""))
        assertEquals(draft("Имя", 0, 0, 20, true, "на сторону", "x"), ExerciseDraft.typed("Имя", "", "99999999999", "20", true, "на сторону", "x"))
    }

    // --- what was logged ------------------------------------------------------------------------

    @Test fun anEditAppliesToAnOpenWorkoutAndItsSetsStay() {
        val bot = bot()
        val first = bot.go()
        val workout = training.open()!!
        training.addSet(workout.id, "a1_push_up", 9)
        done(editor.changeExercise(PlanDay.A1, "a1_push_up", draft("Отжимания от стены", 2)))
        done(editor.takeOut(PlanDay.A1, "a1_push_up"))
        assertEquals(listOf("Отжимания" to listOf(9)), training.day().outside.map { it.name to it.sets.map { set -> set.value } })
        assertTrue(train().text.contains("• Отжимания (нет в плане) · сделано: 9"))
        // The old message's button writes nothing and says why.
        val pressed = bot.press(TgCallback("c", 1, first.buttons.flatten().first { it.text == "10" }.data, 5), 1)
        assertEquals(TrainingTexts.NOT_IN_PLAN, (pressed.single() as Outgoing.CallbackAnswer).text)
        assertEquals(1, bench.store.setRows.size)
        assertTrue(bot.go().text.startsWith("1 из 3. Разгибание рук"))
        done(editor.addExercise(PlanDay.A1, draft("Тяга гири")))
        assertNotNull(training.addSet(workout.id, ids().last(), 12))
    }

    @Test fun aSetKeepsThePlanItWasDoneAgainst() {
        bench.workout(PlanDay.A1)
        val old = Workout.new(PlanDay.A1, bench.now.minusDays(7), finished = true).also(bench.store::saveWorkout)
        bench.store.saveWorkoutSet(WorkoutSet("s", old.id, "a1_push_up", "Отжимания", "", 1, 9, null, 1))
        done(editor.changeExercise(PlanDay.A1, "a1_push_up", draft("Отжимания", 2, 15, 18)))
        val history = training.exerciseHistory("a1_push_up")!!
        assertEquals(listOf("план тогда: 4 × 10", "план сейчас: 2 × 15–18"), history.workouts.map(TrainingTexts::workoutPlan))
        assertEquals(SetPlan(4, 10, 10, timed = false), history.workouts.first().sets.first().plan)
        // Correcting the number does not change what was asked for.
        val set = history.workouts.first().sets.first()
        assertEquals(set.plan, training.editSet(set.id, 8)!!.plan)
    }

    @Test fun aUnitChangedDuringAWorkoutKeepsBothApart() {
        val workout = training.start(PlanDay.A1)
        training.addSet(workout.id, "a1_push_up", 10)
        done(editor.changeExercise(PlanDay.A1, "a1_push_up", draft("Отжимания", 3, 30, 40, timed = true)))
        assertEquals(30, TrainingForm.suggested(training.day().exercises.first()))
        training.addSet(workout.id, "a1_push_up", 35)
        val entry = training.exerciseHistory("a1_push_up")!!.workouts.single()
        assertEquals("23.11 · A1 · 10 раз, 35 с · ещё идёт", TrainingTexts.exerciseWorkout(entry, training.today()))
        assertEquals("план тогда: 4 × 10, затем 3 × 30–40 с", TrainingTexts.workoutPlan(entry))
    }

    @Test fun restoringTouchesNoWorkoutSetOrMeasurement() {
        done(editor.addExercise(PlanDay.A1, draft("Тяга гири")))
        val own = ids().last()
        bench.workout(PlanDay.A1)
        training.markRoutine()
        training.enter(MeasureMoment.OTHER, listOf(MeasureKind.WAIST to 91.0))
        val logged = logged()
        done(editor.changeExercise(PlanDay.A1, "a1_push_up", draft("Другое имя", 1)))
        done(editor.moveExercise(PlanDay.A1, "a1_band_row", up = true))
        done(editor.takeOut(PlanDay.C1, "a1_plank"))
        done(editor.changeDay(PlanDay.L2, "Прогулка", "далеко"))
        done(editor.swapDays(PlanDay.A1, PlanDay.B2))
        done(editor.removeItem("m_neck"))
        done(editor.addItem(PlanDay.S, "Растяжка плеч", "1"))
        val edited = rows()
        done(editor.restoreBuiltIn())
        val programme = training.programme
        assertEquals(TrainingPlan.week, programme.week)
        assertEquals(TrainingPlan.allExercises, programme.allExercises)
        assertEquals(TrainingPlan.ROUTINE to TrainingPlan.STRETCHES, programme.routine to programme.stretches)
        assertEquals("Лёгкий день" to null, programme.title(PlanDay.L2) to programme.note(PlanDay.L2))
        assertEquals(logged, logged())
        // The owner's exercise left the plan, not the history, and comes back to it under its name.
        assertEquals("Тяга гири", training.day().outside.single().name)
        assertEquals(listOf(own), training.earlierExercises().map { it.id })
        done(editor.addExercise(PlanDay.B1, draft("тяга гири")))
        assertEquals(own, ids(PlanDay.B1).last())
        // A row is never lost, and each change is newer than what it replaced.
        val old = edited.exercises.associateBy { it.id }
        assertTrue(rows().exercises.map { it.id }.containsAll(old.keys))
        rows().exercises.filter { it != old[it.id] && it.id in old }.forEach { assertTrue(it.id, it.updatedAtMillis > old.getValue(it.id).updatedAtMillis) }
    }

    @Test fun onlyWhatChangedIsWritten() {
        val before = rows()
        done(editor.changeItem("m_cat_cow", "Волна", "7"))
        assertEquals(before.days to before.exercises, rows().days to rows().exercises)
        assertEquals(listOf("m_cat_cow"), rows().items.filter { it !in before.items }.map { it.id })
        val rows = rows()
        done(editor.changeItem("m_cat_cow", "Волна", "7"))
        assertTrue(rows === rows())
    }

    // --- the bot's buttons ---------------------------------------------------------------------------

    @Test fun everyButtonOfANewExerciseFitsAndTheyAreNotTooMany() {
        done(editor.addExercise(PlanDay.A1, draft("Широкий диапазон", 10, 1, 200)))
        done(editor.addExercise(PlanDay.A1, draft("Долгое", 10, 7, 600, timed = true)))
        val bot = bot()
        bot.go()
        val workout = training.open()!!
        training.programme.exercises(PlanDay.A1).takeLast(2).forEach { exercise ->
            val shown = bot.press(TgCallback("c", 1, CallbackCodes.training("e", workout.id, exercise.id), 5), 1).filterIsInstance<Outgoing.Text>().single()
            val buttons = shown.buttons.flatten()
            assertTrue(buttons.size.toString(), buttons.size < 50)
            assertTrue(listOf(exercise.min, exercise.max).all { end -> buttons.any { it.text == end.toString() } })
            (buttons.map { it.data } + CallbackCodes.training("up", workout.id, exercise.id, Training.MAX_VALUE))
                .forEach { assertTrue(it, it.toByteArray(Charsets.UTF_8).size < 64) }
        }
        assertEquals((17..33).toList(), TrainingBot.choices(TrainingPlan.exercise(PlanDay.B1, "b1_squat")!!))
        assertEquals((20..45 step 5).toList(), TrainingBot.choices(TrainingPlan.exercise(PlanDay.C1, "a1_plank")!!))
    }
}
