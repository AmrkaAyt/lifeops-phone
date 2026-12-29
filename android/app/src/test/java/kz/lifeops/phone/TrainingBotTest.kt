package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** `/train`, `/m`, `/progress` and the reports' training lines, through [BotCore]. */
class TrainingBotTest {
    private val owner = 42L
    private var actions = FakeActions()
    private val bench get() = actions.bench
    private val store get() = bench.store
    private var bot = BotCore(FakeBotData(), actions, owner)
    private var nextId = 100L

    private fun say(text: String) = bot.handle(TgUpdate(nextId++, message = TgMessage(owner, text, null)))
    private fun press(data: String) = bot.handle(TgUpdate(nextId++, callback = TgCallback("cb", owner, data, messageId = 77)))
    private fun List<Outgoing>.message() = filterIsInstance<Outgoing.Text>().last()
    private fun List<Outgoing>.answer() = filterIsInstance<Outgoing.CallbackAnswer>().single().text
    private fun List<Outgoing>.redrawn() = filterIsInstance<Outgoing.EditButtons>().single().buttons
    private fun List<List<TgButton>>.data(label: String) = flatten().first { it.text == label }.data
    private fun List<List<TgButton>>.labels() = flatten().map { it.text }

    // --- /train ------------------------------------------------------------------

    @Test fun aFullStrengthWorkoutFromTrainToTheEnd() {
        bench.at("2026-11-23")
        bench.steps.days[bench.now.toLocalDate()] = Steps.Known(6_200)
        val today = say("/train").message()
        assertEquals(1, bench.steps.refreshes)
        val text = today.text.plain()
        assertTrue(text, text.startsWith("Понедельник, 23 ноября — Верх тела (A1)"))
        val note = TrainingPlan.note(PlanDay.A1)!!
        assertEquals(note, text.lines()[1])
        assertTrue(text, text.contains("\n1. Отжимания — 4 × 10 (плавно, без рывков)\n"))
        assertTrue(text, text.contains("\n3. Тяга резинки сидя — 5 × 10 (с прямой спиной)\n"))
        assertTrue(text, text.contains("Шаги: ▓▓▓▓▓▓░░░░ 6 200 из 10 000 (5 000 ✓ · 7 000 —)"))
        assertTrue(text, text.contains("Тренировка, подходы: ░░░░░░░░░░ 0 из 17"))
        assertEquals(listOf("Разминка сделана", "Начать тренировку", "Растяжка сделана", "План недели"), today.buttons.labels())

        var out = press(today.buttons.data("Начать тренировку"))
        assertTrue(out.filterIsInstance<Outgoing.Text>().first().text.startsWith("Начали: Верх тела (A1). Одно нажатие — один подход.\n$note\n"))
        assertTrue(out.filterIsInstance<Outgoing.Text>().first().text.contains("По желанию, пульс и самочувствие до тренировки: /m до 72 4"))
        val exercises = TrainingPlan.exercises(PlanDay.A1)
        exercises.forEachIndexed { index, exercise ->
            val message = out.message()
            assertTrue(message.text, message.text.startsWith("${index + 1} из 4. ${exercise.name}\nПлан: ${exercise.amount}"))
            assertEquals(exercise.note != null, message.text.contains("\nПримечание: ${exercise.note}"))
            message.buttons.flatten().forEach { assertTrue(it.data, it.data.toByteArray().size <= 64) }
            var redrawn = message.buttons
            repeat(exercise.sets) { done ->
                val pressed = press(message.buttons.data(exercise.max.toString()))
                redrawn = pressed.redrawn()
                assertTrue(redrawn.labels().first(), redrawn.labels().first().contains("${done + 1} из ${exercise.sets}"))
                assertTrue(pressed.answer(), pressed.answer().startsWith("Записал: ${exercise.max}"))
            }
            assertEquals(index > 0, "Назад" in redrawn.labels())
            assertEquals(index < 3, "Дальше" in redrawn.labels())
            out = press(redrawn.data(if (index < 3) "Дальше" else "Закончить"))
            assertEquals(emptyList<List<TgButton>>(), out.redrawn())
        }
        val finished = out.message().text
        assertTrue(finished, finished.startsWith("Тренировка закрыта: Верх тела (A1), подходов 17"))
        assertEquals(note, finished.lines()[1])
        assertTrue(finished, finished.contains("• Отжимания: 10, 10, 10, 10\n"))
        assertTrue(finished, finished.contains("По желанию, пульс и самочувствие, в течение часа: /m после 118 4"))
        assertEquals(17, store.setRows.size)
        assertNull(bench.training.open())
        assertEquals(1, bench.training.week().strength)
        // Done for today: no second start, from a new message or the old one.
        assertFalse(say("/train").message().buttons.labels().contains("Начать тренировку"))
        assertEquals(TrainingTexts.WORKOUT_ALREADY, press(today.buttons.data("Начать тренировку")).answer())
        assertEquals(1, store.workoutRows.size)
    }

    @Test fun aSetIsTakenBackAndTheWorkoutGoesOnWhereItStopped() {
        bench.at("2026-11-23")
        val first = press(say("/train").message().buttons.data("Начать тренировку")).message()
        assertFalse("Убрать подход" in first.buttons.labels())
        val after = press(first.buttons.data("9")).redrawn()
        assertEquals("Подходы: 9 (1 из 4)", after.labels().first())
        val removed = press(after.data("Убрать подход"))
        assertEquals("Убрал: 9", removed.answer())
        assertEquals("Подходов: 0 из 4", removed.redrawn().labels().first())

        val second = press(after.data("Дальше")).message()
        // A set added in the app shows in the bot's next message.
        bench.training.addSet(bench.training.open()!!.id, "a1_triceps_extension", 14)
        val resumed = press(say("/train").message().buttons.data("Продолжить тренировку"))
        assertEquals(1, resumed.filterIsInstance<Outgoing.Text>().size)
        assertEquals(second.text, resumed.message().text)
        assertEquals("Подходы: 14 (1 из 5)", resumed.message().buttons.labels().first())
        assertEquals(1, store.workoutRows.size)
    }

    @Test fun aPressOnAClosedWorkoutChangesNothing() {
        bench.at("2026-11-23")
        val message = press(say("/train").message().buttons.data("Начать тренировку")).message()
        press(message.buttons.data("10"))
        press(message.buttons.data("Закончить"))
        val rows = store.setRows.toMap() to store.workoutRows.toMap()
        message.buttons.flatten().forEach { assertEquals(it.text, TrainingTexts.WORKOUT_CLOSED, press(it.data).answer()) }
        assertEquals(rows, store.setRows.toMap() to store.workoutRows.toMap())
        // Nor does it write into the next workout.
        bench.at("2026-11-24")
        bench.training.start(PlanDay.B1)
        assertEquals(TrainingTexts.WORKOUT_CLOSED, press(message.buttons.data("10")).answer())
        assertEquals(rows.first, store.setRows.toMap())
    }

    @Test fun theRoutineMarkedTwiceIsOne() {
        val button = say("/train").message().buttons.data("Разминка сделана")
        val first = press(button)
        assertEquals(TrainingTexts.ROUTINE_MARKED, first.answer())
        assertTrue("✓ Разминка сделана" in first.redrawn().labels())
        assertEquals(TrainingTexts.ROUTINE_ALREADY, press(button).answer())
        assertEquals(listOf(PlanDay.M), store.workoutRows.values.map { it.planDay })
    }

    @Test fun theStretchBlockIsListedAndMarkedOnce() {
        bench.at("2026-11-25")
        val message = say("/train").message()
        assertTrue(message.text, message.text.contains("Растяжка, раз в день, днём или вечером, не сразу после пробуждения:\n"))
        TrainingPlan.STRETCHES.forEach { assertTrue(it.id, message.text.contains("• ${it.name} — ${it.amount}\n")) }
        assertTrue(message.text, message.text.contains("\nРастяжка: ░░░░░░░░░░ 0 из 1\n"))
        // The day note is the upper-body days' own.
        assertFalse(message.text, message.text.contains(TrainingPlan.note(PlanDay.A1)!!))
        val button = message.buttons.data("Растяжка сделана")
        val first = press(button)
        assertEquals(TrainingTexts.STRETCH_MARKED, first.answer())
        assertTrue("✓ Растяжка сделана" in first.redrawn().labels())
        assertEquals(TrainingTexts.STRETCH_ALREADY, press(button).answer())
        assertEquals(listOf(PlanDay.S), store.workoutRows.values.map { it.planDay })
        assertTrue(say("/train").message().text.contains("\nРастяжка: ▓▓▓▓▓▓▓▓▓▓ 1 из 1\n"))
        assertTrue(say("/progress").message().text.contains("Растяжка: ▓░░░░░░░░░ 1 из 7"))
        bench.at("2026-11-26")
        assertEquals(TrainingTexts.OTHER_DAY, press(button).answer())
    }

    @Test fun theSummaryListsSetsOutsideTheProgramme() {
        bench.at("2026-11-23")
        val message = press(say("/train").message().buttons.data("Начать тренировку")).message()
        press(message.buttons.data("10"))
        val workout = bench.training.open()!!
        (1..2).forEach { store.saveWorkoutSet(WorkoutSet("old$it", workout.id, "a1_gone", "Прежняя планка", "", it, null, 40, 1)) }
        val finished = press(message.buttons.data("Закончить")).message().text
        assertTrue(finished, finished.startsWith("Тренировка закрыта: Верх тела (A1), подходов 3"))
        assertTrue(finished, finished.contains("\n• Отжимания: 10\n• Прежняя планка: 40, 40 с\n"))
    }

    @Test fun aLightDayIsOnePress() {
        bench.at("2026-11-28") // Saturday
        val message = say("/train").message()
        assertTrue(message.text, message.text.contains("— Лёгкий день"))
        assertTrue(message.text, message.text.contains("• прогулка до верхней цели по шагам, часть пути быстрым шагом\n• блок растяжки\n"))
        val button = message.buttons.data("Лёгкий день сделан")
        assertEquals(TrainingTexts.LIGHT_MARKED, press(button).answer())
        assertEquals(TrainingTexts.LIGHT_ALREADY, press(button).answer())
        assertEquals(1, bench.training.week().light)
    }

    @Test fun theCoreDayIsLoggedSetBySetAndCountsAsALightDay() {
        bench.at("2026-11-25")
        val today = say("/train").message()
        assertTrue(today.text, today.text.startsWith("Среда, 25 ноября — Кор и стабилизация позвоночника (C1)"))
        assertTrue(today.text, today.text.contains("5. Статическое напряжение мышц живота лёжа — 3 × 20 с (без задержки дыхания)"))
        assertEquals(listOf("Разминка сделана", "Начать тренировку", "Растяжка сделана", "План недели"), today.buttons.labels())
        val first = press(today.buttons.data("Начать тренировку")).message()
        assertTrue(first.text, first.text.startsWith("1 из 5. Боковая планка с колен\nПлан: 3 × 15–30 с на сторону"))
        press(first.buttons.data("10"))
        press(first.buttons.data("Закончить"))
        assertEquals(listOf(0, 1), bench.training.week().let { listOf(it.strength, it.light) })
        assertFalse(say("/train").message().buttons.labels().contains("Начать тренировку"))
    }

    @Test fun aRestDayHasTheRoutineAndTheStepsOnly() {
        bench.at("2026-11-29")
        val message = say("/train").message()
        assertTrue(message.text, message.text.startsWith("Воскресенье, 29 ноября — Отдых"))
        assertTrue(message.text, message.text.contains("• Кошка-корова, малая амплитуда — 10"))
        assertTrue(message.text, message.text.contains("Шаги: "))
        listOf("Упражнения", "Тренировка", "Замеры").forEach { assertFalse(it, message.text.contains(it)) }
        assertEquals(listOf("Разминка сделана", "Растяжка сделана", "План недели"), message.buttons.labels())
    }

    @Test fun yesterdaysMessageDoesNotMarkToday() {
        bench.at("2026-11-23")
        val buttons = say("/train").message().buttons
        bench.at("2026-11-24")
        listOf("Разминка сделана", "Растяжка сделана", "Начать тренировку").forEach { assertEquals(TrainingTexts.OTHER_DAY, press(buttons.data(it)).answer()) }
        assertTrue(store.workoutRows.isEmpty())
    }

    @Test fun theWeekShowsWhatWasDone() {
        bench.at("2026-11-23"); bench.workout(PlanDay.A1); bench.training.markRoutine()
        bench.at("2026-11-24")
        val text = press(say("/train").message().buttons.data("План недели")).message().text
        assertTrue(text, text.startsWith("План недели 23.11–29.11"))
        assertTrue(text, text.lines()[1].endsWith("23.11 · Верх тела (A1) ✓ · разминка ✓"))
        assertTrue(text, text.lines()[2].startsWith("→ ") && text.lines()[2].endsWith("24.11 · Ноги и ягодицы (B1)"))
    }

    // --- пора усложнять ------------------------------------------------------------

    /** The built-in programme has no ladders, so these run on the test-only one. */
    private fun useLadders() {
        actions = FakeActions(TrainingBench(programme = LadderProgramme))
        bot = BotCore(FakeBotData(), actions, owner)
    }

    @Test fun theBuiltInProgrammeNeverOffersToStepUpAndShowsItsNotes() {
        listOf("2026-11-09", "2026-11-16").map(LocalDate::parse).forEach { monday ->
            (0L..4L).forEach { bench.at(monday.plusDays(it).toString()); bench.workout(TrainingPlan.planDay(monday.plusDays(it))) }
        }
        (0L..4L).map { LocalDate.parse("2026-11-23").plusDays(it) }.forEach { date ->
            bench.at(date.toString())
            val today = say("/train").message()
            val texts = mutableListOf(today.text)
            var message = press(today.buttons.data("Начать тренировку")).message()
            val exercises = TrainingPlan.exercises(TrainingPlan.planDay(date))
            exercises.forEachIndexed { index, exercise ->
                texts += message.text + message.buttons.labels()
                exercise.note?.let {
                    assertTrue(message.text, message.text.contains(it))
                    assertTrue(today.text, today.text.contains("${exercise.amount} ($it)"))
                }
                if (index < exercises.lastIndex) message = press(message.buttons.data("Дальше")).message()
            }
            press(message.buttons.data(exercises.last().max.toString()))
            texts += press(message.buttons.data("Закончить")).message().text
            texts.forEach { text ->
                assertFalse(text, text.contains("сложн", ignoreCase = true))
                assertFalse(text, text.contains("Вариант"))
            }
        }
    }

    private fun readyToStepUp(): Outgoing.Text {
        useLadders()
        bench.at("2026-11-09"); bench.workout(PlanDay.A1)
        bench.at("2026-11-16"); bench.workout(PlanDay.A1)
        bench.at("2026-11-23")
        val today = say("/train").message()
        assertTrue(today.text, today.text.contains("прошлый раз: 12, 12, 12 · пора усложнять"))
        return press(today.buttons.data("Начать тренировку")).message()
    }

    @Test fun theNextRungIsTakenOnlyByThePress() {
        val message = readyToStepUp()
        assertTrue(message.text, message.text.contains("Пора усложнять: дальше «ноги на возвышении»"))
        assertTrue(store.chosenRungs().isEmpty())
        val out = press(message.buttons.data("Усложнить: ноги на возвышении"))
        assertEquals(mapOf("a1_push_up" to "ноги на возвышении"), store.chosenRungs())
        assertTrue(out.message().text, out.message().text.contains("Вариант: ноги на возвышении"))
        assertFalse(out.message().text.contains("Пора усложнять"))
        // A second press on the old message does not climb again.
        press(message.buttons.data("Усложнить: ноги на возвышении"))
        assertEquals("ноги на возвышении", store.chosenRungs()["a1_push_up"])
        press(out.message().buttons.data("8"))
        assertEquals("ноги на возвышении", store.setRows.values.last().rung)
    }

    @Test fun keepingTheRungHidesTheOfferUntilTheNextWorkout() {
        val message = readyToStepUp()
        val kept = press(message.buttons.data("Оставить")).redrawn()
        assertFalse(kept.labels().any { it.startsWith("Усложнить") })
        assertTrue(store.chosenRungs().isEmpty())
        repeat(3) { press(message.buttons.data("12")) }
        press(message.buttons.data("Закончить"))
        bench.at("2026-11-30")
        val next = press(say("/train").message().buttons.data("Начать тренировку")).message()
        assertTrue(next.buttons.labels().any { it.startsWith("Усложнить") })
    }

    @Test fun callbackDataFitsForEveryExercise() {
        (TrainingPlan.allExercises + LadderProgramme.allExercises).forEach { exercise ->
            val data = CallbackCodes.training("up", "workout-id", exercise.id, Training.MAX_VALUE)
            assertTrue(data, data.toByteArray(Charsets.UTF_8).size <= 64)
            val choices = TrainingBot.choices(exercise)
            assertTrue(exercise.id, exercise.min in choices && exercise.max in choices && choices.first() > 0)
        }
    }

    // --- /m --------------------------------------------------------------------------

    @Test fun eachFormOfTheLineIsStoredAndRepeated() {
        bench.at("2026-11-25", "07:30")
        listOf(
            "/m 82.4" to "Записал, утро: вес 82,4 кг.",
            "/m утро 82,4" to "Записал, утро: вес 82,4 кг.",
            "/m до 72 4" to "Записал, до тренировки: пульс 72 уд/мин, самочувствие 4.",
            "/m после 118 4" to "Записал, после тренировки: пульс 118 уд/мин, самочувствие 4.",
            // Three numbers read as in the first build.
            "/m до 82.4 72 4" to "Записал, до тренировки: вес 82,4 кг, пульс 72 уд/мин, самочувствие 4.",
            "/m после 81.9 118 4" to "Записал, после тренировки: вес 81,9 кг, пульс 118 уд/мин, самочувствие 4.",
            "/m после пульс 118" to "Записал, после тренировки: пульс 118 уд/мин.",
            "/m обхваты талия 90 грудь 101 бедра 98 бицепс 34 бедро 56" to
                "Записал, обхваты: талия 90 см, грудь 101 см, бедра 98 см, бицепс 34 см, бедро 56 см.",
        ).forEach { (line, reply) ->
            val out = say(line).message()
            assertEquals(reply, out.text)
            assertEquals(listOf("Отменить"), out.buttons.labels())
        }
        assertEquals(18, store.measurementRows.size)
    }

    @Test fun aRefusedValueNamesItsRangeAndStoresNothing() {
        assertEquals("Не записал: вес — от 30 до 250 кг.", say("/m утро 20").message().text)
        assertEquals("Не записал: пульс — целое число от 30 до 230 уд/мин.", say("/m до 300 4").message().text)
        assertEquals("Не записал: самочувствие — целое число от 1 до 5.", say("/m после самочувствие 6").message().text)
        assertTrue(say("/m 82.4").message().text.contains("/m утро 82.4")) // 13:40
        assertTrue(say("/m шея 40").message().text.contains("не понял «шея»"))
        assertEquals(TrainingTexts.MEASURE_HINT, say("/m").message().text)
        assertEquals(TrainingTexts.MEASURE_HINT, press("cmd:m").message().text)
        assertTrue(store.measurementRows.isEmpty())
    }

    @Test fun cancelTakesBackThatEntryOnly() {
        val first = say("/m до 82.4 72 4").message()
        say("/m утро 82.0")
        val out = press(first.buttons.data("Отменить"))
        assertEquals(TrainingTexts.UNDONE, out.answer())
        assertEquals(emptyList<List<TgButton>>(), out.redrawn())
        assertEquals(listOf(82.0), store.measurementRows.values.filter { !it.deleted }.map { it.value })
        assertEquals(TrainingTexts.UNDONE_ALREADY, press(first.buttons.data("Отменить")).answer())
    }

    // --- /progress ----------------------------------------------------------------------

    @Test fun progressOnAnEmptyWeek() {
        val text = say("/progress").message().text
        assertEquals(
            """
            Неделя 23.11–29.11
            Силовые: ░░░░░░░░░░ 0 из 4
            Лёгкие дни: ░░░░░░░░░░ 0 из 2
            Разминки: ░░░░░░░░░░ 0 из 7
            Растяжка: ░░░░░░░░░░ 0 из 7
            Дни от 5 000 шагов: нет данных
            Дни с целью по воде: ░░░░░░░░░░ 0 из 7
            Обхваты на этой неделе: ещё нет

            Замеры
            Вес сегодня утром: ещё нет. Записать вручную: /m 82.4 (после полудня /m утро 82.4)
            Вес утром: нет данных
            Обхваты: нет данных. Записать: /m обхваты талия 90
            """.trimIndent(),
            text.plain(),
        )
    }

    @Test fun progressOnAFilledWeek() {
        fillTheWeek()
        val text = say("/progress").message().text.plain()
        listOf(
            "Силовые: ▓▓▓▓▓░░░░░ 2 из 4", "Лёгкие дни: ▓▓▓▓▓░░░░░ 1 из 2", "Разминки: ▓░░░░░░░░░ 1 из 7",
            "Дни от 5 000 шагов: ▓▓░░░░░░░░ 2 из 7", "Обхваты на этой неделе: измерены",
            "Вес утром: в среднем 87,3 кг (прошлая неделя 88,1, −0,8)", "Талия: 93,7 см (раньше значений нет)",
        ).forEach { assertTrue("$it\n$text", text.contains(it)) }
    }

    @Test fun progressOfOneExerciseIsItsLastFiveWorkouts() {
        listOf("2026-10-19", "2026-10-26", "2026-11-02", "2026-11-09", "2026-11-16").forEachIndexed { week, monday -> bench.at(monday); bench.workout(PlanDay.A1) { 6 + week } }
        bench.at("2026-11-19"); bench.workout(PlanDay.A2) { 9 }
        assertEquals(
            """
            Отжимания, последние тренировки
            • 19.11 · A2 · 9, 9, 9, 9 · всего 36
            • 16.11 · A1 · 10, 10, 10, 10 · всего 40
            • 09.11 · A1 · 9, 9, 9, 9 · всего 36
            • 02.11 · A1 · 8, 8, 8, 8 · всего 32
            • 26.10 · A1 · 7, 7, 7, 7 · всего 28
            Лучший подход: 10 (16.11)
            План сейчас: A1 — 4 × 10; A2 — 4 × 10
            """.trimIndent(),
            say("/progress отжим").message().text,
        )
        assertEquals(0, bench.steps.refreshes)
    }

    @Test fun progressOfSeveralNoneOrAnExerciseNotDoneYet() {
        val several = say("/progress махи").message().text
        assertTrue(several, several.startsWith("Подходит несколько упражнений:\n• Махи руками в стороны\n• Махи руками в стороны сидя\n"))
        assertEquals("Не нашёл упражнения «жим лёжа». Названия есть в /train и в приложении, «Тренировки» → «План».", say("/progress жим лёжа").message().text)
        assertEquals("«Планка»: записанных подходов ещё нет.\nПлан сейчас: C1 — 4 × 30 с", say("/progress планка").message().text)
        assertTrue(say("/progress  ").message().text.startsWith("Неделя "))
    }

    /** Invented values that appear nowhere else, so a leak would be seen. */
    private fun fillTheWeek() {
        bench.at("2026-11-20", "07:00"); say("/m 88.1")
        bench.at("2026-11-23"); say("/m до 87.9 77 4"); bench.workout(PlanDay.A1)
        bench.at("2026-11-24"); bench.workout(PlanDay.B1)
        bench.at("2026-11-25", "07:00"); say("/m 87.3"); say("/m обхваты талия 93.7")
        bench.training.markRoutine(); bench.workout(PlanDay.C1)
        bench.steps.days[EvalFixture.today] = Steps.Known(7_777)
        bench.steps.days[EvalFixture.today.minusDays(1)] = Steps.Known(5_555)
    }

    // --- the reports and the AI -------------------------------------------------------------

    @Test fun theReportsHaveTheLineAndTheBlockAndTheCommentSeesNeither() {
        fillTheWeek()
        val data = FakeBotData()
        val context = MinimiseContext(data.categories(), MemoryPseudonyms(), data.zone)
        val range = Periods.of(PeriodKind.WEEK, EvalFixture.today)
        val spending = ToolData.Spending("Неделя", Figures(data).report(range), emptyList())
        val line = TrainingTexts.morningLine(TrainingPlan.planDay(EvalFixture.today))
        val block = TrainingTexts.weeklyBlock(bench.training.week())
        assertEquals("Сегодня по плану: Кор и стабилизация позвоночника (C1). Подробно: /train", line)
        assertEquals(7, block.lines().size)
        assertTrue(block, block.contains("\nРастяжка: "))

        val morning = Reports.morning("Числа.", listOf("Баланс."), "Сводка.", line)
        assertEquals("Доброе утро. Итоги вчерашнего дня.\n\nЧисла.\n\nБаланс.\n\nСводка.\n\n$line", morning)
        assertEquals("Доброе утро. Итоги вчерашнего дня.\n\nЧисла.\n\nСводка.", Reports.morning("Числа.", emptyList(), "Сводка.", null))
        val weekly = Reports.weekly("Числа.", "Сводка.", block)
        assertTrue(weekly.plain(), weekly.plain().contains("Тренировки за неделю:\nСиловые: ▓▓▓▓▓░░░░░ 2 из 4"))

        listOf(morning, weekly).forEach { text ->
            var sent = ""
            val out = Reports.withComment(text, spending, data.summaryRows, context) { sent = it; "Комментарий." }
            assertEquals("$text\n\nКомментарий.", out)
            assertTrue(sent, sent.startsWith("{\"report\":"))
            val said = listOf("87.9", "87,9", "87.3", "87,3", "88.1", "93.7", "93,7", "7777", "5555", "▓", "/train")
            val words = listOf("тренир", "силов", "разминк", "растяж", "замер", "обхват", "талия", "workout", "waist", "feeling", "pulse")
            (said + words).forEach { assertFalse("$it in $sent", sent.lowercase().contains(it)) }
        }
        // No comment, or a model that fails: the text goes out as it is.
        assertEquals(weekly, Reports.withComment(weekly, spending, emptyList(), context) { null })
        assertEquals(weekly, Reports.withComment(weekly, spending, emptyList(), context) { error("x") })
    }

    @Test fun theModelsSideOfTheCodeKnowsNothingOfTraining() {
        listOf("Minimise.kt", "Assistant.kt", "AnthropicModel.kt", "Prompts.kt").forEach { file ->
            val text = File("src/main/java/kz/lifeops/phone/$file").readText()
            listOf("Training", "BodyMeasurement", "WorkoutSet", "MeasureKind", "body_measurements", "PlanRows", "PlanEditor", "PlanStore", "plan_exercises").forEach { assertFalse("$it in $file", text.contains(it)) }
        }
    }

    @Test fun helpAndTheMenuHaveTheCommands() {
        listOf("/train", "/m ", "/progress").forEach { assertTrue(it, BotTexts.HELP.contains("\n$it")) }
        assertTrue(BotCore.MENU.flatten().map { it.data }.containsAll(listOf("cmd:train", "cmd:progress", "cmd:m")))
    }
}
