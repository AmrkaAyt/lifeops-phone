package kz.lifeops.phone

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Every text about training: the bot's messages and the reports' lines. Pure; the figures come ready from [DayView], [WeekView] and [MeasurementTrends]. */
object TrainingTexts {
    private val ru = Locale("ru")
    private val shortDate = DateTimeFormatter.ofPattern("dd.MM", ru)
    private val fullDate = DateTimeFormatter.ofPattern("dd.MM.yyyy", ru)
    private val dayTitle = DateTimeFormatter.ofPattern("EEEE, d MMMM", ru)
    private val weekDay = DateTimeFormatter.ofPattern("EE dd.MM", ru)

    const val MEASURE_HINT = """Замеры одной строкой:
/m 82.4 — вес утром, если он не пришёл с весов (после полудня: /m утро 82.4)
/m обхваты талия 90 грудь 101 бедра 98 бицепс 34 бедро 56 — утром, раз в неделю, любые из них
По желанию:
/m до 72 4 — перед тренировкой: пульс, самочувствие от 1 до 5
/m после 118 4 — после; можно не всё: /m после пульс 118"""

    private const val PRE_LINE = "По желанию, пульс и самочувствие до тренировки: /m до 72 4"
    private const val POST_LINE = "По желанию, пульс и самочувствие, в течение часа: /m после 118 4"

    const val ROUTINE_MARKED = "Разминка записана"
    const val ROUTINE_ALREADY = "Разминка сегодня уже записана"
    const val STRETCH_MARKED = "Растяжка записана"
    const val STRETCH_ALREADY = "Растяжка сегодня уже записана"
    const val LIGHT_MARKED = "Лёгкий день записан"
    const val LIGHT_ALREADY = "Лёгкий день уже записан"
    const val WORKOUT_CLOSED = "Тренировка закрыта"
    const val WORKOUT_ALREADY = "Тренировка за сегодня уже записана"
    const val OTHER_DAY = "Это сообщение за другой день. Сегодня: /train"
    const val NOT_IN_PLAN = "Этого упражнения в плане дня больше нет. Дальше: /train"
    const val NO_SET = "Подходов ещё нет"
    const val RUNG_KEPT = "Оставили как есть"
    const val UNDONE = "Отменил, запись убрана"
    const val UNDONE_ALREADY = "Эта запись уже отменена"
    const val NOT_CONNECTED = "Health Connect не подключён (Настройки → «Здоровье»)"

    const val ROUTINE_BUTTON = "Разминка сделана"
    const val STRETCH_BUTTON = "Растяжка сделана"
    const val START_BUTTON = "Начать тренировку"
    const val CONTINUE_BUTTON = "Продолжить тренировку"
    const val LIGHT_BUTTON = "Лёгкий день сделан"
    const val WEEK_BUTTON = "План недели"
    const val NEXT_BUTTON = "Дальше"
    const val BACK_BUTTON = "Назад"
    const val REMOVE_BUTTON = "Убрать подход"
    const val FINISH_BUTTON = "Закончить"
    const val STEP_UP_BUTTON = "Усложнить"
    const val KEEP_BUTTON = "Оставить"
    const val UNDO_BUTTON = "Отменить"

    // --- numbers ---------------------------------------------------------------

    /** Thousands grouped as in the other reports. */
    fun group(value: Int): String = String.format(Locale.US, "%,d", value).replace(',', '\u00A0')

    /** A decimal comma, no trailing zeros. */
    fun number(value: Double, digits: Int = 2): String =
        BigDecimal(value).setScale(digits, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',')

    /** "+0,5", "−1", "без изменений". */
    fun change(value: Double): String {
        val text = number(kotlin.math.abs(value), 1)
        return when {
            text == "0" -> "без изменений"
            value > 0 -> "+$text"
            else -> "−$text"
        }
    }

    fun value(kind: MeasureKind, value: Double) = "${kind.label} ${number(value)} ${kind.unit}".trim()

    // --- today -----------------------------------------------------------------

    /** [title] is the programme's ([Programme.title]). */
    fun planDayName(day: PlanDay, title: String): String = if (day.hasSets) "$title (${day.name})" else title

    /** The exercise with its [rung], which is named only when there is a ladder. */
    private fun named(item: ExerciseView, rung: String) = item.exercise.name + if (item.exercise.hasLadder) ", $rung" else ""

    /** "10, 9, 8", with seconds named; each set with its unit when the plan's was changed between them. */
    fun sets(sets: List<WorkoutSet>): String =
        if (sets.map { it.seconds != null }.distinct().size > 1) sets.joinToString(", ") { "${it.value} ${if (it.seconds != null) "с" else "раз"}" }
        else sets.joinToString(", ") { it.value.toString() } + if (sets.any { it.seconds != null }) " с" else ""

    fun item(item: RoutineItem): String = if (item.amount.isEmpty()) item.name else "${item.name} — ${item.amount}"

    fun day(view: DayView): String = buildString {
        appendLine("${view.date.format(dayTitle).replaceFirstChar { it.uppercase() }} — ${planDayName(view.planDay, view.planTitle)}")
        if (view.workoutDay == view.planDay) view.note?.let { appendLine(it) }
        if (!view.routineDone) {
            appendLine()
            appendLine("Разминка, ${TrainingPlan.ROUTINE_LENGTH}, один круг:")
            view.routine.forEach { appendLine("• ${item(it)}") }
        }
        when {
            view.workoutDay.hasSets -> {
                appendLine()
                appendLine(if (view.workoutDay == view.planDay) "Упражнения:" else "Тренировка: ${planDayName(view.workoutDay, view.workoutTitle)}")
                if (view.workoutDay != view.planDay) view.note?.let { appendLine(it) }
                view.exercises.forEachIndexed { index, item ->
                    append("${index + 1}. ${named(item, item.rung.label)} — ${item.exercise.amount}")
                    item.exercise.note?.let { append(" ($it)") }
                    if (item.sets.isNotEmpty()) append(" · сделано: ${sets(item.sets)}")
                    if (item.last.isNotEmpty()) append(" · прошлый раз: ${sets(item.last)}")
                    if (item.readyToStepUp) append(" · пора усложнять")
                    appendLine()
                }
                view.outside.forEach { appendLine("• ${it.name} (нет в плане) · сделано: ${sets(it.sets)}") }
                appendLine("Отдых между подходами ${TrainingPlan.REST_BETWEEN_SETS}.")
            }
            view.workoutDay.isMarkedLight -> {
                appendLine()
                TrainingPlan.LIGHT_DAY.forEach { appendLine("• $it") }
            }
        }
        if (!view.stretchDone) {
            appendLine()
            appendLine("Растяжка, раз в день, ${TrainingPlan.STRETCH_WHEN}:")
            view.stretches.forEach { appendLine("• ${item(it)}") }
        }
        appendLine()
        appendLine("Разминка: ${view.routineBar.text()}")
        appendLine("Растяжка: ${view.stretchBar.text()}")
        append("Шаги: ${steps(view.steps, view.stepsBar)}")
        append("\n${WaterTexts.bar(view.water)}")
        view.workoutBar?.let {
            append(if (view.workoutDay.isMarkedLight) "\nЛёгкий день: ${it.text()}" else "\nТренировка, подходы: ${it.text()}")
        }
        append("\n${weightToday(view.morningWeight)}")
        weightAccess(view.weightAccess)?.let { append("\n$it") }
        // Beyond the weight a rest day asks for the routine, the stretches and the steps only.
        if (view.planDay.kind != PlanDayKind.REST) {
            append("\nЗамеры: " + view.due.joinToString(" · ") { it.kind.label + if (it.entered) " ✓" else " —" })
            if (view.due.any { it.kind == DueKind.TAPE && !it.entered }) append("\nЗаписать обхваты: /m обхваты талия 90")
        }
    }

    private fun steps(steps: Steps, bar: GoalBar?): String = when {
        bar != null -> bar.text()
        steps == Steps.NotConnected -> NOT_CONNECTED
        else -> BotTexts.NO_DATA
    }

    // --- a workout ---------------------------------------------------------------

    /** [title] and [note] are the plan day's ([Programme]). */
    fun started(day: PlanDay, title: String, note: String?): String =
        listOfNotNull("Начали: ${planDayName(day, title)}. Одно нажатие — один подход.", note, PRE_LINE).joinToString("\n")

    fun exercise(item: ExerciseView, position: Int, total: Int): String = buildString {
        appendLine("$position из $total. ${item.exercise.name}")
        if (item.exercise.hasLadder) appendLine("Вариант: ${item.rung.label}")
        append("План: ${item.exercise.amount}, отдых ${TrainingPlan.REST_BETWEEN_SETS}")
        item.exercise.note?.let { append("\nПримечание: $it") }
        if (item.last.isNotEmpty()) append("\nВ прошлый раз: ${sets(item.last)}")
        if (item.readyToStepUp) append("\nПора усложнять: дальше «${item.nextRung?.label}»")
    }

    /** The line of the buttons that shows what is done; redrawn after every press. */
    fun setsDone(item: ExerciseView): String {
        val count = "${item.sets.size} из ${item.exercise.sets}"
        return if (item.sets.isEmpty()) "Подходов: $count" else "Подходы: ${sets(item.sets)} ($count)"
    }

    fun setSaved(set: WorkoutSet, item: ExerciseView): String =
        "Записал: ${sets(listOf(set))}" + if (item.sets.size == item.exercise.sets) ". Все подходы сделаны" else ""

    fun setRemoved(set: WorkoutSet): String = "Убрал: ${sets(listOf(set))}"

    fun rungChosen(rung: Rung): String = "Теперь: ${rung.label}"

    /** The summary; the sets [outside] the programme come after the planned ones and count with them. */
    fun finished(workout: Workout, exercises: List<ExerciseView>, outside: List<LoggedExercise>, title: String, note: String?): String = buildString {
        val sets = exercises.sumOf { it.sets.size } + outside.sumOf { it.sets.size }
        val minutes = ((workout.finishedAtMillis ?: workout.startedAtMillis) - workout.startedAtMillis) / 60_000
        append("$WORKOUT_CLOSED: ${planDayName(workout.planDay, title)}, ")
        append(if (sets == 0) "без подходов, в неделю не засчитана." else "подходов $sets, ${BotTexts.duration(minutes.toInt())}.")
        note?.let { append("\n$it") }
        exercises.filter { it.sets.isNotEmpty() }.forEach { append("\n• ${named(it, it.sets.first().rung)}: ${sets(it.sets)}") }
        outside.forEach { append("\n• ${it.name}: ${sets(it.sets)}") }
        val ready = exercises.filter { it.readyToStepUp }
        if (ready.isNotEmpty()) append("\nПора усложнять: " + ready.joinToString(", ") { it.exercise.name })
        append("\n$POST_LINE")
    }

    // --- the week and the measurements ---------------------------------------------

    fun weekPlan(week: WeekView, today: LocalDate): String = buildString {
        append("План недели ${week.from.format(shortDate)}–${week.to.format(shortDate)}")
        week.days.forEach { day ->
            append("\n${if (day.date == today) "→ " else ""}${day.date.format(weekDay)} · ${planDayName(day.planDay, day.title)}")
            if (day.planDay.kind != PlanDayKind.REST && day.done) append(" ✓")
            if (day.routineDone) append(" · разминка ✓")
            if (day.stretchDone) append(" · растяжка ✓")
        }
    }

    /** The week's five counts and the days with the water goal, for `/progress` and the weekly report. */
    fun weekBars(week: WeekView): String = listOf(
        "Силовые: ${week.strengthBar.text()}",
        "Лёгкие дни: ${week.lightBar.text()}",
        "Разминки: ${week.routinesBar.text()}",
        "Растяжка: ${week.stretchesBar.text()}",
        "Дни от ${group(week.goals.stepsLower)} шагов: " +
            (week.stepDaysBar?.text() ?: if (week.stepsConnected) BotTexts.NO_DATA else NOT_CONNECTED),
        WaterTexts.week(week.waterBar),
    ).joinToString("\n")

    fun progress(week: WeekView, trends: MeasurementTrends): String = buildString {
        appendLine("Неделя ${week.from.format(shortDate)}–${week.to.format(shortDate)}")
        appendLine(weekBars(week))
        appendLine("Обхваты на этой неделе: ${if (week.tapeUsed) "измерены" else "ещё нет"}")
        appendLine()
        appendLine("Замеры")
        appendLine(weightToday(trends.weightToday))
        append(weight(trends))
        if (trends.tape.isEmpty()) append("\nОбхваты: ${BotTexts.NO_DATA}. Записать: /m обхваты талия 90")
        trends.tape.forEach { append("\n" + tape(it)) }
    }

    /** Where a value came from. */
    fun source(item: BodyMeasurement): String = if (item.manual) "вручную" else "с весов"

    fun weightToday(item: BodyMeasurement?): String = "Вес сегодня утром: " +
        if (item != null) "${number(item.value)} кг (${source(item)})" else "ещё нет. Записать вручную: /m 82.4 (после полудня /m утро 82.4)"

    /** Why the scale's weight does not come; null when it can. */
    fun weightAccess(access: WeightAccess): String? = when (access) {
        WeightAccess.READY -> null
        WeightAccess.NOT_CONNECTED -> "Вес с весов не придёт: $NOT_CONNECTED"
        WeightAccess.NOT_ALLOWED -> "Вес с весов не придёт: нет доступа к весу в Health Connect (Настройки → «Здоровье»)"
    }

    fun weight(trends: MeasurementTrends): String {
        val now = trends.weightThisWeek
        val before = trends.weightLastWeek
        return "Вес утром: " + when {
            now != null && before != null ->
                "в среднем ${number(now, 1)} кг (прошлая неделя ${number(before, 1)}, ${change(rounded(now) - rounded(before))})"
            now != null -> "в среднем ${number(now, 1)} кг, за прошлую неделю значений нет"
            before != null -> "на этой неделе ещё нет, на прошлой в среднем ${number(before, 1)} кг"
            else -> BotTexts.NO_DATA
        }
    }

    /** The change shown is that of the figures shown. */
    private fun rounded(value: Double) = BigDecimal(value).setScale(1, RoundingMode.HALF_UP).toDouble()

    fun tape(trend: TapeTrend): String {
        val earlier = trend.earlier?.let { "${it.localDate.format(shortDate)}: ${number(it.value)}, ${change(trend.change!!)}" } ?: "раньше значений нет"
        return "${trend.kind.label.replaceFirstChar { it.uppercase() }}: ${number(trend.latest.value)} см ($earlier)"
    }

    // --- one exercise ------------------------------------------------------------------

    /** How many workouts `/progress <часть названия>` answers with. */
    private const val HISTORY_SHOWN = 5

    /** "23.11", with the year when it is not this one. */
    fun date(date: LocalDate, today: LocalDate): String = date.format(if (date.year == today.year) shortDate else fullDate)

    /** "23.11 · A1 · 10, 10, 9, 8 · всего 37". */
    fun exerciseWorkout(entry: ExerciseWorkout, today: LocalDate): String = listOfNotNull(
        date(entry.workout.localDate, today),
        entry.workout.planDay.name,
        entry.sets.map { it.rung }.distinct().singleOrNull()?.takeIf { it.isNotEmpty() },
        sets(entry.sets),
        "всего ${group(entry.total)}".takeIf { !entry.mixed },
        "ещё идёт".takeIf { entry.open },
    ).joinToString(" · ")

    /** The plan one workout was done against; for sets that did not keep it, the plan of that day now. */
    fun workoutPlan(entry: ExerciseWorkout): String = when {
        entry.planThen.isNotEmpty() -> "план тогда: " + entry.planThen.joinToString(", затем ") { it.amount }
        entry.plan != null -> "план сейчас: ${entry.plan.amount}"
        else -> "сейчас в этом дне нет"
    }

    /** The plan as it is now, on every day that has the exercise. */
    fun exercisePlan(history: ExerciseHistory): String =
        if (history.plans.isEmpty()) "В программе этого упражнения больше нет"
        else "План сейчас: " + history.plans.joinToString("; ") { "${it.day.name} — ${it.amount}" }

    fun exerciseBest(history: ExerciseHistory, today: LocalDate): String? =
        history.best?.let { (workout, set) -> "Лучший подход: ${sets(listOf(set))} (${date(workout.localDate, today)})" }

    fun noWorkouts(history: ExerciseHistory): String = "«${history.exercise.name}»: записанных подходов ещё нет."

    fun exerciseHistory(history: ExerciseHistory, today: LocalDate): String {
        if (history.workouts.isEmpty()) return "${noWorkouts(history)}\n${exercisePlan(history)}"
        return (
            listOf("${history.exercise.name}, последние тренировки") +
                history.workouts.take(HISTORY_SHOWN).map { "• ${exerciseWorkout(it, today)}" } +
                listOfNotNull(exerciseBest(history, today), exercisePlan(history))
            ).joinToString("\n")
    }

    fun exercisesFound(found: List<ExerciseRef>): String =
        "Подходит несколько упражнений:" + found.joinToString("") { "\n• ${it.name}" + if (it.inProgramme) "" else " (раньше в программе)" } +
            "\nНапишите название точнее, например: /progress ${found.first().name.lowercase()}"

    fun exerciseNotFound(part: String): String =
        "Не нашёл упражнения «${part.take(30)}». Названия есть в /train и в приложении, «Тренировки» → «План»."

    // --- the measurements' charts -----------------------------------------------------------

    fun noMeasurements(kind: MeasureKind): String = when (kind) {
        MeasureKind.WEIGHT -> "Утреннего веса пока нет: графика не из чего строить."
        in MeasureKind.TAPE -> "Этот обхват ещё не измеряли."
        else -> "Записей до и после тренировки пока нет."
    }

    fun noMeasurementsIn(period: ChartPeriod): String = "За ${period.label} записей нет. Выберите период длиннее."

    /** "За 4 недели: −0,8 кг (среднее за 7 дней: было 82,4, стало 81,6)". */
    fun weightChange(change: WeightChange): String {
        val before = change.before
        val now = change.now
        val period = "За ${change.weeks} ${StatementLines.plural(change.weeks.toInt(), "неделю", "недели", "недель")}: "
        return period + when {
            now == null -> "нет веса за последние 7 дней"
            before == null -> "сравнить не с чем, тогда веса не было"
            else -> {
                val difference = rounded(now) - rounded(before)
                val words = change(difference)
                "$words${if (words.first() in "+−") " кг" else ""} (среднее за 7 дней: было ${number(before, 1)}, стало ${number(now, 1)})"
            }
        }
    }

    // --- /m ----------------------------------------------------------------------

    fun momentName(moment: MeasureMoment): String = when (moment) {
        MeasureMoment.MORNING -> "утро"
        MeasureMoment.PRE -> "до тренировки"
        MeasureMoment.POST -> "после тренировки"
        MeasureMoment.OTHER -> "обхваты"
    }

    fun saved(items: List<BodyMeasurement>): String =
        "Записал, ${momentName(items.first().moment)}: ${items.joinToString(", ") { value(it.kind, it.value) }}."

    /** Why a line was not stored; null when it can be. */
    fun refusal(result: MeasureResult): String? = when (result) {
        is MeasureResult.Values -> null
        MeasureResult.Empty -> MEASURE_HINT
        is MeasureResult.AskMoment ->
            "Уже не утро, поэтому не угадываю. Если это утренний вес: /m утро ${result.number}"
        is MeasureResult.OutOfRange -> "Не записал: ${outOfRange(result.kind)}."
        is MeasureResult.NoNumber -> "Не записал: после слова «${result.kind.label}» нужно число."
        is MeasureResult.Unknown -> "Не записал: не понял «${result.word.take(30)}».\n\n$MEASURE_HINT"
    }

    /** "вес — от 30 до 250 кг", for the bot's refusal and the app's form. */
    fun outOfRange(kind: MeasureKind): String =
        "${kind.label} — ${if (kind.whole) "целое число " else ""}от ${kind.range.first} до ${kind.range.last} ${kind.unit}".trim()

    // --- reports -------------------------------------------------------------------

    /** The morning report's one line. */
    fun morningLine(day: PlanDay, title: String = day.title): String = "Сегодня по плану: ${planDayName(day, title)}. Подробно: /train"

    /** The weekly report's block. */
    fun weeklyBlock(week: WeekView): String = "Тренировки за неделю:\n${weekBars(week)}"
}
