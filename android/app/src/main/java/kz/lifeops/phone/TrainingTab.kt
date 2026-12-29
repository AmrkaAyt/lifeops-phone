package kz.lifeops.phone

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.drawable.InsetDrawable
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The «Тренировки» tab: today, the workout, the measurements, the week and the
 * plan. Everything goes through [Training], as the bot does, and is read again
 * each time the tab is shown, so a workout opened in one goes on in the other.
 *
 * What was typed or dialled but not saved yet lives here and survives a
 * redraw. All fields are touched on the main thread only; the database is read
 * and written off it.
 */
class TrainingTab(
    private val activity: Activity,
    private val ui: Ui,
    private val settings: Settings,
    private val store: Store,
    private val content: LinearLayout,
    /** Empties the screen before a redraw, keeping the scroll position. */
    private val clear: () -> Unit,
    private val visible: () -> Boolean,
) {
    private val training = PhoneSteps.training(activity)
    private val editor = PhoneSteps.planEditor(activity, training)
    private val russian = Locale("ru")
    private val dayTitle = DateTimeFormatter.ofPattern("EEEE, d MMMM", russian)
    private val dateTime = DateTimeFormatter.ofPattern("d MMM, HH:mm", russian)

    /** What the screen was last drawn from. */
    private class Data(
        val day: DayView,
        val week: WeekView,
        val trends: MeasurementTrends,
        /** The last days' entries, latest first. */
        val entries: List<BodyMeasurement>,
        val plan: Map<PlanDay, List<ExerciseView>>,
        /** Today's routine, stretch block and light day, to take back one marked by mistake. */
        val marked: List<Workout>,
        /** What was done once and is in no day of the programme now. */
        val earlier: List<ExerciseRef>,
        /** The programme's rows, for editing, and the programme they make. */
        val rows: PlanRows,
    ) {
        val programme = RowsProgramme(rows)
    }

    private var data: Data? = null
    /** Counts the reads, so an older one never draws over a newer. */
    @Volatile private var turn = 0
    private val refreshing = AtomicBoolean(false)
    private val onWater: () -> Unit = { if (visible()) waterChanged() }
    private var todayCard: LinearLayout? = null
    private var weekCard: LinearLayout? = null
    private var measurementsCard: LinearLayout? = null

    // Not saved yet.
    private val steppers = mutableMapOf<String, Int>()
    private val drafts = mutableMapOf<String, String>()
    /** The set's number that came from counting, by exercise id. */
    private var counted: Pair<String, Int>? = null

    // What is opened up.
    private var openedExercise: String? = null
    private val openedDays = mutableSetOf<PlanDay>()
    private val openedForms = mutableSetOf<MeasureMoment>()
    private var allEntries = false
    private var earlierOpened = false
    /** The «План» card shows what can be changed. */
    private var editingPlan = false

    // --- reading -----------------------------------------------------------------

    /** Reads everything and draws it; then brings today's steps and the scale's weight up to date, which may take seconds. */
    fun show() {
        load()
        if (!refreshing.compareAndSet(false, true)) return
        thread {
            try {
                training.refreshSteps()
            } finally {
                refreshing.set(false)
            }
            // Only the cards with what is read there are redrawn: a field may be in use by now.
            val before = turn
            val day = training.day()
            val week = training.week()
            val trends = training.trends()
            val entries = entries()
            activity.runOnUiThread {
                val shown = data
                if (!visible() || before != turn || shown == null) return@runOnUiThread
                val fresh = Data(day, week, trends, entries, shown.plan, shown.marked, shown.earlier, shown.rows)
                data = fresh
                todayCard?.let { fillToday(it, fresh) }
                weekCard?.let { fillWeek(it, fresh) }
                val weighed = entries != shown.entries || day.weightAccess != shown.day.weightAccess
                measurementsCard?.takeIf { weighed && !it.hasFocus() }?.let { fillMeasurements(it, fresh) }
            }
        }
    }

    private fun entries(): List<BodyMeasurement> = training.today().let { training.measurements(it.minusDays(ENTRY_DAYS), it) }

    private fun load() {
        val mine = ++turn
        thread {
            val today = training.today()
            val read = Data(
                training.day(), training.week(), training.trends(),
                entries(), training.plan(), store.workouts(today, today), training.earlierExercises(), store.planRows(),
            )
            activity.runOnUiThread {
                if (mine != turn) return@runOnUiThread
                data = read
                // The workout may have been closed in the bot while a set was being counted.
                if (listening != null && !read.day.workoutOpen) stopListening()
                redraw()
            }
        }
    }

    /** Does [work] off the main thread, says what it returns, and reads everything again. */
    private fun act(work: () -> String?) {
        thread {
            val message = work()
            activity.runOnUiThread {
                message?.let(::say)
                if (visible()) load()
            }
        }
    }

    private fun redraw() {
        val shown = data ?: return
        if (!visible()) return
        clear()
        content.addView(ui.screenTitle("Тренировки", shown.day.date.format(dayTitle).replaceFirstChar { it.uppercase(russian) }))
        todayCard = ui.card().also { fillToday(it, shown); content.addView(it) }
        content.addView(workoutCard(shown))
        measurementsCard = ui.card().also { fillMeasurements(it, shown); content.addView(it) }
        weekCard = ui.card().also { fillWeek(it, shown); content.addView(it) }
        content.addView(planCard(shown))
    }

    // --- today ---------------------------------------------------------------------

    private fun fillToday(card: LinearLayout, shown: Data) {
        val day = shown.day
        card.removeAllViews()
        card.addView(ui.cardTitle("Сегодня"))
        card.addView(ui.muted("По плану: ${TrainingTexts.planDayName(day.planDay, day.planTitle)}", 14f))
        card.addView(ui.goalBar("Утренняя разминка", day.routineBar))
        card.addView(ui.goalBar("Растяжка", day.stretchBar))
        val steps = day.stepsBar
        card.addView(if (steps != null) ui.goalBar("Шаги", steps) else noValue("Шаги", if (day.steps == Steps.NotConnected) TrainingTexts.NOT_CONNECTED else BotTexts.NO_DATA))
        water(card, day.water)
        day.workoutBar?.let { card.addView(ui.goalBar(if (day.workoutDay.isMarkedLight) "Лёгкий день" else "Тренировка, подходы", it)) }
        // As in the bot, a rest day asks for the routine, the stretches and the steps only.
        if (day.planDay.kind != PlanDayKind.REST) {
            card.addView(noValue("Замеры", day.due.joinToString(" · ") { it.kind.label + if (it.entered) " ✓" else " —" }))
        }
        markButton(card, shown, PlanDay.M, day.routineDone, TrainingTexts.ROUTINE_BUTTON, "Отменить отметку о разминке") {
            if (training.markRoutine()) TrainingTexts.ROUTINE_MARKED else TrainingTexts.ROUTINE_ALREADY
        }
        markButton(card, shown, PlanDay.S, day.stretchDone, TrainingTexts.STRETCH_BUTTON, "Отменить отметку о растяжке") {
            if (training.markStretch()) TrainingTexts.STRETCH_MARKED else TrainingTexts.STRETCH_ALREADY
        }
    }

    /** The bar of glasses, «Стакан» and, with a glass today, «Отменить» for the last one wherever it was pressed. */
    private fun water(card: LinearLayout, water: WaterDay) {
        card.addView(ui.goalBar(WaterTexts.TITLE, water.bar))
        card.addView(row().apply {
            addView(ui.tonalButton(WaterTexts.GLASS_BUTTON) { button ->
                button.isEnabled = false
                act { training.water.add(WaterSource.TAB); null }
            }, ui.weighted(end = 8))
            if (water.count > 0) addView(ui.textButton(WaterTexts.UNDO_BUTTON) { button ->
                button.isEnabled = false
                act { if (training.water.undoLast() == null) WaterTexts.NO_GLASS else null }
            }, ui.weighted())
        })
    }

    /** A glass came from the notification, the widget or the bot while the tab is open: only the two cards without fields are drawn again. */
    private fun waterChanged() {
        val before = turn
        val day = training.day()
        val week = training.week()
        activity.runOnUiThread {
            val shown = data
            if (!visible() || before != turn || shown == null) return@runOnUiThread
            val fresh = Data(day, week, shown.trends, shown.entries, shown.plan, shown.marked, shown.earlier, shown.rows)
            data = fresh
            todayCard?.let { fillToday(it, fresh) }
            weekCard?.let { fillWeek(it, fresh) }
        }
    }

    /** Marks something done every day with one press, or takes the mark back. */
    private fun markButton(card: LinearLayout, shown: Data, planDay: PlanDay, done: Boolean, label: String, undo: String, mark: () -> String) {
        val marked = shown.marked.firstOrNull { it.planDay == planDay }
        if (done) {
            if (marked != null) card.addView(ui.textButton(undo) { act { training.deleteWorkout(marked.id); null } })
        } else {
            card.addView(ui.primaryButton(label) { button ->
                button.isEnabled = false
                act(mark)
            })
        }
    }

    private fun noValue(title: String, text: String) = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, ui.dp(6), 0, ui.dp(6))
        addView(ui.text(title, 14f))
        addView(ui.muted(text, 13f).apply { setPadding(0, ui.dp(2), 0, 0) })
    }

    // --- the workout -----------------------------------------------------------------

    private fun workoutCard(shown: Data): View {
        val day = shown.day
        val card = ui.card()
        when {
            day.workoutDay.hasSets -> fillSets(card, shown)
            day.workoutDay.isMarkedLight -> {
                card.addView(ui.cardTitle(day.workoutTitle))
                day.note?.let { card.addView(dayNote(it)) }
                TrainingPlan.LIGHT_DAY.forEach { card.addView(ui.text("• $it", 14f).apply { setPadding(0, ui.dp(3), 0, ui.dp(3)) }) }
                val light = shown.marked.firstOrNull { it.planDay.isMarkedLight }
                if (light != null) {
                    card.addView(ui.textButton("Отменить отметку о лёгком дне") { act { training.deleteWorkout(light.id); null } })
                } else {
                    card.addView(ui.primaryButton(TrainingTexts.LIGHT_BUTTON) { button ->
                        button.isEnabled = false
                        act { if (training.markLightDay()) TrainingTexts.LIGHT_MARKED else TrainingTexts.LIGHT_ALREADY }
                    })
                }
            }
            else -> {
                card.addView(ui.cardTitle("Тренировка"))
                day.note?.let { card.addView(dayNote(it)) }
                card.addView(ui.muted("Сегодня отдых: только разминка, растяжка и шаги.", 14f).apply { setPadding(0, 0, 0, ui.dp(4)) })
            }
        }
        return card
    }

    private fun fillSets(card: LinearLayout, shown: Data) {
        val day = shown.day
        val workout = day.workout
        card.addView(ui.cardTitle(TrainingTexts.planDayName(day.workoutDay, day.workoutTitle)))
        day.note?.let { card.addView(dayNote(it)) }
        card.addView(ui.muted(
            when {
                workout == null -> "Отдых между подходами ${TrainingPlan.REST_BETWEEN_SETS}"
                day.workoutOpen -> "Идёт с ${clock(workout.startedAtMillis)} · отдых между подходами ${TrainingPlan.REST_BETWEEN_SETS}"
                else -> "Закончена в ${clock(workout.finishedAtMillis ?: workout.startedAtMillis)}. Подход можно исправить: нажмите на него"
            },
            13f,
        ).apply { setPadding(0, 0, 0, ui.dp(6)) })

        if (workout == null) {
            card.addView(ui.primaryButton(TrainingTexts.START_BUTTON) { button ->
                button.isEnabled = false
                act { training.start(day.workoutDay); null }
            })
        } else {
            workoutMeasurements(card, shown, workout, MeasureMoment.PRE, "До тренировки", offered = day.workoutOpen)
        }

        val current = if (day.workoutOpen) currentExercise(day) else null
        day.exercises.forEachIndexed { index, item ->
            card.addView(ui.divider())
            card.addView(exerciseBlock(index + 1, item, workout, open = item.exercise.id == current, running = day.workoutOpen))
        }
        day.outside.forEach {
            card.addView(ui.divider())
            card.addView(outsideBlock(it))
        }

        if (workout == null) return
        card.addView(ui.divider())
        workoutMeasurements(card, shown, workout, MeasureMoment.POST, "После тренировки", offered = true)
        if (day.workoutOpen) card.addView(ui.primaryButton("Закончить тренировку") { finishDialog(day, workout) })
        else card.addView(ui.textButton("Удалить тренировку") { deleteWorkoutDialog(workout) })
    }

    /** The exercise opened up: the one being counted, the owner's choice, else the first with sets left. */
    private fun currentExercise(day: DayView): String? =
        listening?.exerciseId
            ?: openedExercise?.takeIf { id -> day.exercises.any { it.exercise.id == id } }
            ?: day.exercises.firstOrNull { it.sets.size < it.exercise.sets }?.exercise?.id

    private fun exerciseBlock(number: Int, item: ExerciseView, workout: Workout?, open: Boolean, running: Boolean): View {
        val exercise = item.exercise
        val done = item.sets.size >= exercise.sets
        val block = column().apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) }
        block.addView(line(
            "$number. ${exercise.name}",
            listOfNotNull(
                listOfNotNull(item.rung.label.takeIf { exercise.hasLadder }, exercise.amount, exercise.note).joinToString(" · "),
                item.last.takeIf { it.isNotEmpty() }?.let { "Прошлый раз: ${TrainingTexts.sets(it)}" },
            ).joinToString("\n"),
            if (workout == null) null else "${item.sets.size} из ${exercise.sets}",
            if (done) ui.p.positive else ui.p.muted,
        ).apply {
            background = ui.ripple(null, 12f)
            setOnClickListener {
                when {
                    // The mark that the microphone is on must stay in sight.
                    listening != null -> Unit
                    // While a workout goes on the first tap opens the exercise up to log a set.
                    running && !open -> { openedExercise = exercise.id; redraw() }
                    else -> showHistory(exercise.id)
                }
            }
        })
        if (item.readyToStepUp) block.addView(stepUp(item))
        if (item.sets.isNotEmpty()) block.addView(ui.chipFlow(item.sets.map { set ->
            ui.chip(TrainingTexts.sets(listOf(set)), outlined = true) { setDialog(set) }
        }))
        if (open && workout != null) {
            nextSet(block, item, workout)
            if (listening == null) block.addView(ui.textButton("История упражнения") { showHistory(exercise.id) })
        }
        return block
    }

    /** Sets of an exercise the programme has no more: seen and deleted, not added to. */
    private fun outsideBlock(item: LoggedExercise) = column().apply {
        setPadding(0, ui.dp(8), 0, ui.dp(8))
        addView(line(item.name, "Нет в плане", item.sets.size.toString(), ui.p.muted).apply {
            background = ui.ripple(null, 12f)
            setOnClickListener { if (listening == null) showHistory(item.sets.first().exerciseId) }
        })
        addView(ui.chipFlow(item.sets.map { set -> ui.chip(TrainingTexts.sets(listOf(set)), outlined = true) { deleteSetDialog(set) } }))
    }

    private fun dayNote(text: String) = ui.muted(text, 13f).apply { setPadding(0, 0, 0, ui.dp(6)) }

    private fun stepUp(item: ExerciseView) = column().apply {
        val next = item.nextRung ?: return@apply
        background = ui.rounded(ui.p.warningSoft, 12f)
        setPadding(ui.dp(12), ui.dp(8), ui.dp(12), ui.dp(4))
        layoutParams = ui.matchWrap(top = 6, bottom = 6)
        addView(ui.text("Пора усложнять", 14f, ui.p.warning, Weight.MEDIUM))
        addView(ui.muted("Две тренировки подряд все подходы на максимум. Дальше: ${next.label}.", 13f))
        addView(ui.textButton("${TrainingTexts.STEP_UP_BUTTON}: ${next.label}") { choose(item.exercise, next) })
    }

    /** The next set: its stepper, counting by exhale, and saving. Nothing is stored before «Записать». */
    private fun nextSet(block: LinearLayout, item: ExerciseView, workout: Workout) {
        val exercise = item.exercise
        listening?.let { return listeningBlock(block, it) }
        val unit = (if (exercise.timed) "секунды" else "повторения") + exercise.perSide?.let { " $it" }.orEmpty()
        block.addView(ui.muted("Подход ${item.sets.size + 1}, $unit", 13f).apply { setPadding(0, ui.dp(8), 0, ui.dp(2)) })
        val value = ui.amount("", 28f).apply { gravity = Gravity.CENTER }
        fun current() = steppers[exercise.id] ?: TrainingForm.suggested(item)
        fun draw() { value.text = if (exercise.timed) "${current()} с" else current().toString() }
        fun press(up: Boolean) {
            steppers[exercise.id] = TrainingForm.step(current(), exercise.timed, up)
            draw()
        }
        draw()
        block.addView(row().apply {
            addView(stepperButton("−", "Меньше") { press(up = false) })
            addView(value, ui.weighted())
            addView(stepperButton("+", "Больше") { press(up = true) })
        })
        counted?.takeIf { it.first == exercise.id }?.let {
            block.addView(ui.muted("По выдоху насчитано ${it.second}. Проверьте и запишите.", 13f).apply { setPadding(0, ui.dp(6), 0, 0) })
        }
        block.addView(ui.primaryButton("Записать подход") { button ->
            button.isEnabled = false
            val reps = current()
            thread {
                val saved = training.addSet(workout.id, exercise.id, reps)
                activity.runOnUiThread {
                    if (saved == null) {
                        say(TrainingTexts.WORKOUT_CLOSED)
                    } else {
                        steppers.remove(exercise.id)
                        if (counted?.first == exercise.id) counted = null
                        // The last planned set moves on to the next exercise.
                        if (item.sets.size + 1 >= exercise.sets) openedExercise = null
                    }
                    if (visible()) load()
                }
            }
        })
        if (!exercise.timed) {
            block.addView(ui.tonalButton("Считать по выдоху") { requestListening(exercise.id, calibrate = settings.breathThreshold == null) })
            if (settings.breathThreshold != null) block.addView(ui.textButton("Откалибровать заново") { requestListening(exercise.id, calibrate = true) })
        }
    }

    private fun stepperButton(label: String, description: String, onClick: () -> Unit) = ui.iconButton(label, onClick).apply {
        textSize = 22f
        contentDescription = description
        setTextColor(ui.p.primary)
        layoutParams = LinearLayout.LayoutParams(ui.dp(56), ui.dp(48))
    }

    private fun setDialog(set: WorkoutSet) = valueDialog(
        title = "${set.exerciseName}, подход ${set.setNo}",
        hint = if (set.seconds != null) "Секунды" else "Повторения",
        current = set.value.toString(),
        whole = true,
        error = "Число от 1 до ${Training.MAX_VALUE}",
        read = { it.trim().toIntOrNull()?.takeIf { value -> value in 1..Training.MAX_VALUE } },
        save = { training.editSet(set.id, it) },
        delete = { training.deleteSet(set.id) },
    )

    private fun deleteSetDialog(set: WorkoutSet) {
        AlertDialog.Builder(activity)
            .setTitle("${set.exerciseName}, подход ${set.setNo}")
            .setMessage("Удалить подход: ${TrainingTexts.sets(listOf(set))}?")
            .setPositiveButton("Удалить") { _, _ -> act { training.deleteSet(set.id); null } }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun finishDialog(day: DayView, workout: Workout) {
        val bar = day.workoutBar
        fun finish() {
            stopListening()
            openedExercise = null
            act { training.finish(workout.id); TrainingTexts.WORKOUT_CLOSED }
        }
        if (bar == null || bar.value >= bar.goal) return finish()
        AlertDialog.Builder(activity)
            .setTitle("Закончить тренировку?")
            .setMessage(
                if (day.exercises.all { it.sets.isEmpty() } && day.outside.isEmpty()) "Подходов нет, поэтому в неделю она не засчитается."
                else "Сделано подходов по плану: ${bar.value} из ${bar.goal}. Открыть её снова будет нельзя."
            )
            .setPositiveButton(TrainingTexts.FINISH_BUTTON) { _, _ -> finish() }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun deleteWorkoutDialog(workout: Workout) {
        AlertDialog.Builder(activity)
            .setTitle("Удалить тренировку?")
            .setMessage("Вместе с её подходами. Замеры останутся.")
            .setPositiveButton("Удалить") { _, _ -> act { training.deleteWorkout(workout.id); null } }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** The pulse and the feeling before or after [workout]: what is entered, and the form once opened. Nothing asks for them; [offered] is whether they can be added. */
    private fun workoutMeasurements(card: LinearLayout, shown: Data, workout: Workout, moment: MeasureMoment, title: String, offered: Boolean) {
        val entered = shown.entries.filter {
            it.moment == moment && (it.workoutId == workout.id || it.workoutId == null && it.localDate == workout.localDate)
        }
        val opened = moment in openedForms
        if (entered.isEmpty() && !opened) {
            if (offered) card.addView(ui.textButton("$title: пульс и самочувствие, по желанию") { openedForms += moment; redraw() })
            return
        }
        card.addView(ui.cardTitle(title, if (entered.isNotEmpty() && !opened) "Дополнить" else null) { openedForms += moment; redraw() })
        if (entered.isNotEmpty()) {
            card.addView(ui.muted(entered.reversed().joinToString(", ") { TrainingTexts.value(it.kind, it.value) }, 14f).apply { setPadding(0, 0, 0, ui.dp(8)) })
        }
        if (opened) form(card, moment, MeasureKind.WORKOUT, perRow = 2)
    }

    // --- counting by exhale -------------------------------------------------------------

    /** One use of the microphone: a set being counted, or a calibration when [detector] is null. */
    private class Listening(val exerciseId: String, val detector: BreathDetector?) {
        val capture = BreathCapture()
        /** Loudness numbers of a calibration, dropped with this object. */
        val envelope = mutableListOf<Float>()
        var frames = 0
        var mark: ((Int) -> Unit)? = null
    }

    private var listening: Listening? = null
    /** What to start once the permission dialog is gone. */
    private var wanted: Pair<String, Boolean>? = null
    private var resumed = false

    /** The permission is asked here, at the first press, and nowhere else. */
    private fun requestListening(exerciseId: String, calibrate: Boolean) {
        if (listening != null) return
        wanted = exerciseId to calibrate
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startWanted()
        else activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MICROPHONE)
    }

    fun permissionResult(granted: Boolean) {
        if (!granted) {
            wanted = null
            say("Без микрофона подходы записываются кнопками. Доступ можно дать в настройках телефона")
        } else if (resumed) {
            startWanted()
        }
    }

    private fun startWanted() {
        val (exerciseId, calibrate) = wanted ?: return
        wanted = null
        if (listening != null || !visible()) return
        val threshold = settings.breathThreshold
        val session = Listening(exerciseId, if (calibrate || threshold == null) null else BreathDetector(threshold))
        listening = session
        openedExercise = exerciseId
        counted = null
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        redraw()
        session.capture.start(
            onLevel = { level -> activity.runOnUiThread { heard(session, level) } },
            onFailed = {
                activity.runOnUiThread {
                    if (listening === session) {
                        endListening()
                        say("Микрофон не отвечает: возможно, он занят другим приложением")
                        redraw()
                    }
                }
            },
        )
    }

    private fun heard(session: Listening, level: Float) {
        if (listening !== session) return
        if (session.detector == null) session.envelope += level
        else if (session.detector.push(level)) session.mark?.invoke(session.detector.count)
        // Forgotten: the microphone does not stay on.
        if (++session.frames >= MAX_FRAMES) {
            stopListening(tell = true)
            redraw()
        }
    }

    /** Turns the microphone off; true when it was on. */
    private fun endListening(): Boolean {
        val session = listening ?: return false
        listening = null
        session.capture.stop()
        activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return true
    }

    /** Ends the listening. A count goes into the set's stepper, never further; a calibration is dropped. [tell]: say when nothing was heard. */
    private fun stopListening(tell: Boolean = false) {
        val session = listening ?: return
        endListening()
        val detector = session.detector ?: return
        if (detector.count > 0) {
            steppers[session.exerciseId] = detector.count
            counted = session.exerciseId to detector.count
        } else if (tell) {
            say("Выдохов не слышно: введите число сами или откалибруйте заново")
        }
    }

    private fun finishCalibration() {
        val session = listening ?: return
        endListening()
        when (val result = BreathCalibration.of(session.envelope)) {
            is Calibration.Done -> {
                settings.breathThreshold = result.threshold
                say("Готово. Теперь нажмите «Считать по выдоху» и делайте подход")
            }
            is Calibration.Heard -> say("Выдохов слышно: ${result.exhales}, а нужно ${BreathCalibration.EXHALES}. Попробуйте ещё раз")
            Calibration.TooQuiet -> say("Выдохи почти не слышны. Положите телефон ближе и попробуйте ещё раз")
        }
        redraw()
    }

    private fun listeningBlock(block: LinearLayout, session: Listening) {
        block.addView(ui.text("● Микрофон слушает", 14f, ui.p.negative, Weight.BOLD).apply { setPadding(0, ui.dp(8), 0, ui.dp(2)) })
        if (session.detector == null) {
            block.addView(ui.muted(
                "Калибровка. Положите телефон туда, где он будет лежать. Помолчите две секунды, затем громко выдохните " +
                    "${BreathCalibration.EXHALES} раза, как в подходе, с паузой в пару секунд, и нажмите «Готово».",
                14f,
            ))
            block.addView(ui.primaryButton("Готово") { finishCalibration() })
            block.addView(ui.textButton("Отмена") { stopListening(); redraw() })
        } else {
            val count = ui.amount(session.detector.count.toString(), 44f).apply { gravity = Gravity.CENTER }
            session.mark = { count.text = it.toString() }
            block.addView(count, ui.matchWrap(top = 4, bottom = 4))
            block.addView(ui.muted("Звук не записывается, считается только громкость.", 13f))
            block.addView(ui.primaryButton("Стоп") { stopListening(tell = true); redraw() })
        }
    }

    // --- the activity's life ---------------------------------------------------------------

    fun resume() {
        resumed = true
        PhoneWater.onScreen = onWater
        startWanted()
    }

    /** The app leaves the foreground: the microphone goes off. */
    fun pause() {
        resumed = false
        if (PhoneWater.onScreen === onWater) PhoneWater.onScreen = null
        stopListening()
    }

    /** Another tab was opened. */
    fun hide() {
        wanted = null
        stopListening()
    }

    // --- measurements ------------------------------------------------------------------------

    private fun fillMeasurements(card: LinearLayout, shown: Data) {
        card.removeAllViews()
        card.addView(ui.cardTitle("Замеры"))
        card.addView(ui.text(TrainingTexts.weightToday(shown.day.morningWeight), 15f, weight = Weight.MEDIUM))
        TrainingTexts.weightAccess(shown.day.weightAccess)?.let { card.addView(ui.muted(it, 13f).apply { setPadding(0, ui.dp(4), 0, 0) }) }
        if (shown.day.morningWeight == null) form(card, MeasureMoment.MORNING, listOf(MeasureKind.WEIGHT), perRow = 1, label = "Вес утром, кг")
        card.addView(ui.muted(TrainingTexts.weight(shown.trends), 13f).apply { setPadding(0, ui.dp(4), 0, ui.dp(8)) })

        card.addView(ui.divider())
        val opened = MeasureMoment.OTHER in openedForms
        card.addView(ui.cardTitle("Обхваты утром, раз в неделю", if (opened) "Свернуть" else null) { openedForms -= MeasureMoment.OTHER; redraw() })
        if (shown.trends.tape.isEmpty()) card.addView(ui.muted("Пока нет значений.", 13f))
        shown.trends.tape.forEach { card.addView(ui.text(TrainingTexts.tape(it), 14f).apply { setPadding(0, ui.dp(2), 0, ui.dp(2)) }) }
        when {
            opened -> form(card, MeasureMoment.OTHER, MeasureKind.TAPE, perRow = 2)
            shown.week.tapeUsed -> card.addView(ui.textButton("На этой неделе измерены. Измерить ещё") { openedForms += MeasureMoment.OTHER; redraw() })
            else -> card.addView(ui.tonalButton("Записать обхваты") { openedForms += MeasureMoment.OTHER; redraw() })
        }

        card.addView(ui.divider())
        card.addView(ui.cardTitle("Графики"))
        card.addView(ui.chipFlow(MeasurementCharts.KINDS.map { kind -> ui.chip(kind.label.replaceFirstChar { it.uppercase(russian) }) { showChart(kind) } }))

        if (shown.entries.isEmpty()) return
        card.addView(ui.divider())
        card.addView(ui.cardTitle("Последние записи", if (shown.entries.size > ENTRIES_SHOWN) (if (allEntries) "Свернуть" else "Все за $ENTRY_DAYS дней") else null) {
            allEntries = !allEntries
            redraw()
        })
        shown.entries.take(if (allEntries) Int.MAX_VALUE else ENTRIES_SHOWN).forEach { item ->
            card.addView(ui.row(
                null,
                item.kind.label.replaceFirstChar { it.uppercase(russian) },
                listOfNotNull(
                    TrainingTexts.momentName(item.moment).takeIf { item.moment != MeasureMoment.OTHER },
                    TrainingTexts.source(item).takeIf { item.kind == MeasureKind.WEIGHT },
                    Instant.ofEpochMilli(item.measuredAtMillis).atZone(ZoneId.systemDefault()).format(dateTime),
                ).joinToString(" · "),
                trailing = "${TrainingTexts.number(item.value)} ${item.kind.unit}".trim(),
            ) { measurementDialog(item) })
        }
    }

    private fun measurementDialog(item: BodyMeasurement) = valueDialog(
        title = item.kind.label.replaceFirstChar { it.uppercase(russian) },
        hint = item.kind.unit,
        current = TrainingTexts.number(item.value),
        whole = item.kind.whole,
        error = TrainingTexts.outOfRange(item.kind),
        read = { TrainingForm.value(item.kind, it) },
        save = { training.editMeasurement(item.id, it) },
        delete = { training.deleteMeasurement(item.id) },
    )

    /** Fields for values entered together at [moment]; any may stay empty. */
    private fun form(card: LinearLayout, moment: MeasureMoment, kinds: List<MeasureKind>, perRow: Int, label: String? = null) {
        val fields = kinds.map { kind ->
            val key = "${moment.wire}:${kind.wire}"
            kind to numberField(if (kind == MeasureKind.FEELING) "1–5" else "", drafts[key].orEmpty(), kind.whole).apply {
                doAfterTextChanged { drafts[key] = it?.toString().orEmpty() }
            }
        }
        fields.chunked(perRow).forEach { some ->
            card.addView(row().apply {
                gravity = Gravity.BOTTOM
                some.forEach { (kind, field) ->
                    val name = label ?: listOf(kind.label.replaceFirstChar { it.uppercase(russian) }, kind.unit).filter { it.isNotEmpty() }.joinToString(", ")
                    addView(ui.labeled(name, field), ui.weighted(end = 6))
                }
                repeat(perRow - some.size) { addView(View(activity), LinearLayout.LayoutParams(0, 1, 1f).apply { marginEnd = ui.dp(6) }) }
            })
        }
        card.addView(ui.tonalButton("Записать") { button ->
            when (val result = TrainingForm.read(fields.map { (kind, field) -> kind to field.text.toString() })) {
                FormResult.Empty -> say("Впишите хотя бы одно число")
                is FormResult.Wrong -> {
                    fields.first { it.first == result.kind }.second.apply { error = TrainingTexts.outOfRange(result.kind); requestFocus() }
                }
                is FormResult.Values -> {
                    button.isEnabled = false
                    kinds.forEach { drafts.remove("${moment.wire}:${it.wire}") }
                    openedForms -= moment
                    act { TrainingTexts.saved(training.enter(moment, result.values)) }
                }
            }
        })
    }

    // --- the week and the plan ------------------------------------------------------------------

    private fun fillWeek(card: LinearLayout, shown: Data) {
        val week = shown.week
        card.removeAllViews()
        card.addView(ui.cardTitle("Неделя"))
        card.addView(ui.goalBar("Силовые", week.strengthBar))
        card.addView(ui.goalBar("Лёгкие дни", week.lightBar))
        card.addView(ui.goalBar("Разминки", week.routinesBar))
        card.addView(ui.goalBar("Растяжка", week.stretchesBar))
        val steps = "Дни от ${TrainingTexts.group(week.goals.stepsLower)} шагов"
        val bar = week.stepDaysBar
        card.addView(if (bar != null) ui.goalBar(steps, bar) else noValue(steps, if (week.stepsConnected) BotTexts.NO_DATA else TrainingTexts.NOT_CONNECTED))
        card.addView(ui.goalBar(WaterTexts.WEEK_TITLE, week.waterBar))
        card.addView(noValue("Обхваты", if (week.tapeUsed) "измерены ✓" else "на этой неделе ещё нет"))
    }

    private fun planCard(shown: Data): View {
        val card = ui.card()
        card.addView(ui.cardTitle("План", if (editingPlan) "Готово" else "Изменить") { if (listening == null) { editingPlan = !editingPlan; redraw() } })
        if (editingPlan) {
            fillPlanEditor(card, shown)
            return card
        }
        card.addView(ui.muted("Нажмите на день, чтобы увидеть упражнения, и на упражнение, чтобы увидеть его историю." + if (shown.plan.values.flatten().any { it.exercise.hasLadder }) " Нажмите на вариант, чтобы выбрать его." else "", 13f).apply { setPadding(0, 0, 0, ui.dp(4)) })
        card.addView(planDay(PlanDay.M, PlanDay.M.title, "Каждое утро", shown.day.routineDone))
        if (PlanDay.M in openedDays) shown.programme.routine.forEach { card.addView(planLine(TrainingTexts.item(it))) }
        card.addView(ui.divider())
        card.addView(planDay(PlanDay.S, PlanDay.S.title, "Каждый день, ${TrainingPlan.STRETCH_WHEN}", shown.day.stretchDone))
        if (PlanDay.S in openedDays) shown.programme.stretches.forEach { card.addView(planLine(TrainingTexts.item(it))) }
        shown.week.days.forEach { day ->
            card.addView(ui.divider())
            val name = weekdayName(day.date.dayOfWeek)
            card.addView(planDay(day.planDay, day.title, if (day.date == shown.day.date) "$name, сегодня" else name, day.done))
            if (day.planDay !in openedDays) return@forEach
            shown.programme.note(day.planDay)?.let { card.addView(dayNote(it)) }
            when {
                day.planDay.isMarkedLight -> TrainingPlan.LIGHT_DAY.forEach { card.addView(planLine(it)) }
                day.planDay.hasSets -> shown.plan[day.planDay].orEmpty().forEach { card.addView(planExercise(it)) }
                else -> card.addView(planLine("Только разминка, растяжка и шаги"))
            }
        }
        if (shown.earlier.isNotEmpty()) {
            card.addView(ui.divider())
            card.addView(line("Раньше в программе", "Упражнения, которых в плане больше нет", if (earlierOpened) "▴" else "▾", ui.p.muted).apply {
                setPadding(0, ui.dp(10), 0, ui.dp(10))
                background = ui.ripple(null, 12f)
                setOnClickListener { earlierOpened = !earlierOpened; redraw() }
            })
            if (earlierOpened) shown.earlier.forEach { exercise ->
                card.addView(planLine(exercise.name).apply {
                    layoutParams = ui.matchWrap()
                    setPadding(ui.dp(4), ui.dp(9), 0, ui.dp(9))
                    background = ui.ripple(null, 12f)
                    setOnClickListener { showHistory(exercise.id) }
                })
            }
        }
        return card
    }

    private fun weekdayName(day: DayOfWeek) = day.getDisplayName(TextStyle.FULL_STANDALONE, russian).replaceFirstChar { it.uppercase(russian) }

    private fun planDay(day: PlanDay, title: String, whenText: String, done: Boolean) = line(
        TrainingTexts.planDayName(day, title), whenText,
        if (done && day.kind != PlanDayKind.REST) "✓" else if (day in openedDays) "▴" else "▾",
        if (done && day.kind != PlanDayKind.REST) ui.p.positive else ui.p.muted,
    ).apply {
        setPadding(0, ui.dp(10), 0, ui.dp(10))
        background = ui.ripple(null, 12f)
        setOnClickListener {
            if (!openedDays.add(day)) openedDays -= day
            redraw()
        }
    }

    private fun planLine(text: String) = ui.text("• $text", 14f).apply { setPadding(ui.dp(4), ui.dp(3), 0, ui.dp(3)) }

    /** An exercise with its note and, when it has one, its ladder from easier to harder; the chosen rung is filled. */
    private fun planExercise(item: ExerciseView) = column().apply {
        setPadding(ui.dp(4), ui.dp(6), 0, ui.dp(6))
        addView(ui.text(item.exercise.name, 14f, weight = Weight.MEDIUM))
        addView(ui.muted(listOfNotNull(item.exercise.amount, item.exercise.note).joinToString(" · "), 13f))
        background = ui.ripple(null, 12f)
        setOnClickListener { showHistory(item.exercise.id) }
        if (item.exercise.hasLadder) addView(ui.chipFlow(item.exercise.ladder.map { rung ->
            val chosen = rung == item.rung
            ui.chip((if (chosen) "✓ " else "") + rung.label, outlined = !chosen) { if (!chosen) choose(item.exercise, rung) }
        }))
        if (item.readyToStepUp) addView(stepUp(item))
    }

    private fun choose(exercise: Exercise, rung: Rung) {
        steppers.remove(exercise.id)
        act { if (training.chooseRung(exercise.id, rung.label)) TrainingTexts.rungChosen(rung) else null }
    }

    // --- editing the plan ---------------------------------------------------------------------------

    /** The same days as the card, each opened up to its edits. */
    private fun fillPlanEditor(card: LinearLayout, shown: Data) {
        card.addView(ui.muted("Правка действует сразу, и в боте тоже. Записанные тренировки не меняются.", 13f).apply { setPadding(0, 0, 0, ui.dp(4)) })
        listOf(PlanDay.M to "Каждое утро", PlanDay.S to "Каждый день").forEach { (block, whenText) ->
            card.addView(planDay(block, block.title, whenText, done = false))
            if (block in openedDays) editItems(card, block, shown.rows.itemsOf(block))
            card.addView(ui.divider())
        }
        shown.week.days.forEach { day ->
            card.addView(planDay(day.planDay, day.title, weekdayName(day.date.dayOfWeek), done = false))
            if (day.planDay in openedDays) editDay(card, shown, day.planDay)
            card.addView(ui.divider())
        }
        card.addView(ui.textButton("Вернуть встроенную программу") { restoreDialog() })
    }

    private fun editItems(card: LinearLayout, block: PlanDay, items: List<PlanItemRow>) {
        items.forEachIndexed { index, item ->
            card.addView(editRow(TrainingTexts.item(RoutineItem(item.id, item.name, item.amount)), null, listOfNotNull(
                editChip("Изменить") { itemDialog(block, item) },
                if (index > 0) moveChip(up = true) { editor.moveItem(item.id, up = true) } else null,
                if (index < items.lastIndex) moveChip(up = false) { editor.moveItem(item.id, up = false) } else null,
                editChip("Удалить") { deleteItemDialog(item) },
            )))
        }
        card.addView(ui.tonalButton("Добавить пункт") { if (listening == null) itemDialog(block, null) })
    }

    private fun editDay(card: LinearLayout, shown: Data, day: PlanDay) {
        shown.programme.note(day)?.let { card.addView(dayNote(it)) }
        card.addView(ui.chipFlow(listOf(
            editChip("Название и примечание") { dayDialog(shown, day) },
            editChip("День недели") { weekdayDialog(shown, day) },
        )))
        if (!day.hasSets) return
        val all = shown.rows.exercisesOf(day)
        val inDay = all.filter { !it.takenOut }
        inDay.forEachIndexed { index, row ->
            val exercise = row.exercise()
            card.addView(editRow(exercise.name, listOfNotNull(exercise.amount, exercise.note).joinToString(" · "), listOfNotNull(
                editChip("Изменить") { exerciseDialog(day, row) },
                if (index > 0) moveChip(up = true) { editor.moveExercise(day, row.exerciseId, up = true) } else null,
                if (index < inDay.lastIndex) moveChip(up = false) { editor.moveExercise(day, row.exerciseId, up = false) } else null,
                editChip("Убрать") { act { editor.takeOut(day, row.exerciseId) } },
            )))
        }
        all.filter { it.takenOut }.forEach { row ->
            card.addView(editRow(row.name, "Убрано из этого дня", listOf(editChip("Вернуть") { act { editor.putBack(day, row.exerciseId) } }), muted = true))
        }
        card.addView(ui.tonalButton("Добавить упражнение") { if (listening == null) exerciseDialog(day, null) })
    }

    private fun editRow(title: String, subtitle: String?, chips: List<View>, muted: Boolean = false) = column().apply {
        setPadding(ui.dp(4), ui.dp(6), 0, ui.dp(6))
        addView(ui.text(title, 14f, if (muted) ui.p.muted else ui.p.text, Weight.MEDIUM))
        subtitle?.let { addView(ui.muted(it, 13f)) }
        addView(ui.chipFlow(chips))
    }

    /** Nothing is edited while the microphone is on: its mark must stay in sight. */
    private fun editChip(label: String, onClick: () -> Unit) = ui.chip(label, outlined = true) { if (listening == null) onClick() }

    private fun moveChip(up: Boolean, move: () -> String?) = editChip(if (up) "↑" else "↓") { act(move) }.apply { contentDescription = if (up) "Выше" else "Ниже" }

    private fun exerciseDialog(day: PlanDay, existing: PlanExerciseRow?) {
        val name = textField("Название", existing?.name.orEmpty())
        val sets = numberField("1–10", existing?.sets?.toString().orEmpty(), whole = true)
        val from = numberField("", existing?.min?.toString().orEmpty(), whole = true)
        val to = numberField("", existing?.takeIf { it.max != it.min }?.max?.toString().orEmpty(), whole = true)
        val note = textField("По желанию", existing?.note.orEmpty())
        val side = CheckBox(activity).apply {
            text = existing?.perSide?.replaceFirstChar { it.uppercase(russian) } ?: "На сторону"
            setTextColor(ui.p.text)
            isChecked = existing?.perSide != null
        }
        var timed = existing?.timed ?: false
        val unit = column()
        fun drawUnit() {
            unit.removeAllViews()
            unit.addView(ui.segmented(listOf("Повторения", "Секунды"), if (timed) 1 else 0) { timed = it == 1; drawUnit() })
        }
        drawUnit()
        editDialog(if (existing == null) "Новое упражнение" else "Упражнение", listOf(
            ui.labeled("Название", name),
            unit,
            row().apply {
                gravity = Gravity.BOTTOM
                addView(ui.labeled("Подходов", sets), ui.weighted(end = 6))
                addView(ui.labeled("В подходе от", from), ui.weighted(end = 6))
                addView(ui.labeled("до, если есть", to), ui.weighted())
            },
            side,
            ui.labeled("Примечание", note),
        )) {
            val draft = ExerciseDraft.typed(
                name.text.toString(), sets.text.toString(), from.text.toString(), to.text.toString(), timed,
                if (side.isChecked) existing?.perSide ?: PlanLimits.PER_SIDE else null, note.text.toString(),
            )
            existing?.let { steppers.remove(it.exerciseId) }
            return@editDialog { if (existing == null) editor.addExercise(day, draft) else editor.changeExercise(day, existing.exerciseId, draft) }
        }
    }

    private fun dayDialog(shown: Data, day: PlanDay) {
        val title = textField("Название", shown.programme.title(day))
        val note = textField("По желанию", shown.programme.note(day).orEmpty())
        editDialog("День плана", listOf(ui.labeled("Название", title), ui.labeled("Примечание", note))) {
            val typed = title.text.toString() to note.text.toString()
            return@editDialog { editor.changeDay(day, typed.first, typed.second) }
        }
    }

    /** The chosen weekday's plan day comes to this one's weekday. */
    private fun weekdayDialog(shown: Data, day: PlanDay) {
        val week = shown.programme.week.toSortedMap().toList()
        AlertDialog.Builder(activity)
            .setTitle("Поменять местами с днём")
            .setSingleChoiceItems(
                week.map { (weekday, other) -> "${weekdayName(weekday)} · ${TrainingTexts.planDayName(other, shown.programme.title(other))}" }.toTypedArray(),
                week.indexOfFirst { it.second == day },
            ) { dialog, index ->
                dialog.dismiss()
                act { editor.swapDays(day, week[index].second) }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun itemDialog(block: PlanDay, item: PlanItemRow?) {
        val name = textField("Что делать", item?.name.orEmpty())
        val amount = textField("Например, 10 на сторону", item?.amount.orEmpty())
        editDialog(block.title, listOf(ui.labeled("Пункт", name), ui.labeled("Сколько", amount))) {
            val typed = name.text.toString() to amount.text.toString()
            return@editDialog { if (item == null) editor.addItem(block, typed.first, typed.second) else editor.changeItem(item.id, typed.first, typed.second) }
        }
    }

    private fun deleteItemDialog(item: PlanItemRow) {
        AlertDialog.Builder(activity)
            .setTitle("Удалить пункт?")
            .setMessage(item.name)
            .setPositiveButton("Удалить") { _, _ -> act { editor.removeItem(item.id) } }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun restoreDialog() {
        if (listening != null) return
        AlertDialog.Builder(activity)
            .setTitle("Вернуть встроенную программу?")
            .setMessage("Все ваши правки плана пропадут, добавленные упражнения уйдут из него. Тренировки, подходы и замеры останутся.")
            .setPositiveButton("Вернуть") { _, _ ->
                steppers.clear()
                act { editor.restoreBuiltIn() ?: "Встроенная программа возвращена" }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    /** Fields saved together. [read] takes them on the main thread and gives the edit to do off it; a refusal is said and the dialog stays. */
    private fun editDialog(title: String, views: List<View>, read: () -> (() -> String?)) {
        val shown = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(ScrollView(activity).apply {
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
                    views.forEach(::addView)
                })
            })
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
            val edit = read()
            button.isEnabled = false
            thread {
                val refusal = edit()
                activity.runOnUiThread {
                    if (refusal != null) {
                        say(refusal)
                        button.isEnabled = true
                    } else {
                        if (shown.isShowing && !activity.isFinishing) shown.dismiss()
                        if (visible()) load()
                    }
                }
            }
        }
    }

    // --- the result: one exercise, one measurement ------------------------------------------------

    /** Reads off the main thread, then shows it if the tab is still there. */
    private fun <T : Any> readThen(read: () -> T?, show: (T) -> Unit) {
        thread {
            val result = read() ?: return@thread
            activity.runOnUiThread { if (visible() && listening == null && !activity.isFinishing) show(result) }
        }
    }

    private fun showHistory(exerciseId: String) = readThen({ training.exerciseHistory(exerciseId) }) { history ->
        val today = training.today()
        resultDialog(history.exercise.name) { body ->
            body.addView(ui.muted(TrainingTexts.exercisePlan(history), 13f))
            if (history.workouts.isEmpty()) {
                body.addView(ui.text(TrainingTexts.noWorkouts(history), 14f).apply { setPadding(0, ui.dp(10), 0, 0) })
                return@resultDialog
            }
            TrainingTexts.exerciseBest(history, today)?.let { body.addView(ui.text(it, 15f, weight = Weight.MEDIUM).apply { setPadding(0, ui.dp(6), 0, 0) }) }
            if (history.totals.isNotEmpty()) {
                body.addView(ui.cardTitle(if (history.timed) "Секунд за тренировку" else "Повторений за тренировку"))
                body.addView(ui.lineChart(LineChart(listOf(ChartSeries("Всего", history.totals)), if (history.timed) "с" else "", whole = true)))
            }
            body.addView(ui.cardTitle("Тренировки"))
            history.workouts.forEachIndexed { index, entry ->
                if (index > 0) body.addView(ui.divider())
                body.addView(column().apply {
                    setPadding(0, ui.dp(6), 0, ui.dp(6))
                    addView(ui.text(TrainingTexts.exerciseWorkout(entry, today), 14f))
                    addView(ui.muted(TrainingTexts.workoutPlan(entry), 13f))
                })
            }
        }
    }

    private fun showChart(kind: MeasureKind) = readThen({ training.measurementsOf(kind) }) { items ->
        val today = training.today()
        var period = ChartPeriod.MONTH
        resultDialog(kind.label.replaceFirstChar { it.uppercase(russian) }) { body ->
            fun fill() {
                body.removeAllViews()
                val periods = ChartPeriod.values()
                body.addView(ui.segmented(periods.map { it.label }, period.ordinal) { period = periods[it]; fill() })
                val result = MeasurementCharts.of(kind, items, period, today)
                result.chart?.let { body.addView(ui.lineChart(it)) }
                result.empty?.let { body.addView(ui.text(it, 14f).apply { setPadding(0, ui.dp(12), 0, ui.dp(12)) }) }
                if (kind == MeasureKind.WEIGHT && items.isNotEmpty()) MeasurementCharts.changes(items, today).forEach {
                    body.addView(ui.text(TrainingTexts.weightChange(it), 14f).apply { setPadding(0, ui.dp(6), 0, 0) })
                }
            }
            fill()
        }
    }

    /** A dialog as wide as the screen, on the cards' own colour, so a chart has its room and its contrast. */
    private fun resultDialog(title: String, fill: (LinearLayout) -> Unit) {
        val body = column()
        fill(body)
        val shown = AlertDialog.Builder(activity)
            .setView(ScrollView(activity).apply {
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ui.dp(16), ui.dp(16), ui.dp(16), 0)
                    addView(ui.text(title, 18f, weight = Weight.BOLD).apply { setPadding(0, 0, 0, ui.dp(8)) })
                    addView(body)
                })
            })
            .setPositiveButton("Закрыть", null)
            .show()
        shown.window?.apply {
            setBackgroundDrawable(InsetDrawable(ui.rounded(ui.p.surface, 20f), ui.dp(12)))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        shown.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(ui.p.primary)
    }

    // --- the goals, on Settings -------------------------------------------------------------------

    fun goalsCard(): View {
        val goals = settings.trainingGoals
        val card = ui.card()
        val fields = listOf(
            "Шагов в день, минимум" to goals.stepsLower,
            "Шагов в день, середина" to goals.stepsMiddle,
            "Шагов в день, цель" to goals.stepsUpper,
            "Силовых в неделю" to goals.strengthPerWeek,
            "Лёгких дней в неделю" to goals.lightPerWeek,
            "Разминок в неделю" to goals.routinesPerWeek,
            "Растяжек в неделю" to goals.stretchesPerWeek,
            "Дней с минимумом шагов" to goals.stepDaysPerWeek,
        ).map { (name, value) -> name to numberField("", value.toString(), whole = true) }
        fields.chunked(2).forEach { pair ->
            card.addView(row().apply {
                gravity = Gravity.BOTTOM
                pair.forEach { (name, field) -> addView(ui.labeled(name, field), ui.weighted(end = 6)) }
            })
        }
        card.addView(ui.tonalButton("Сохранить цели") {
            val typed = TrainingForm.goals(fields.map { it.second.text.toString() })
            if (typed == null) {
                say("Шаги: минимум не больше середины, середина не больше цели. Остальное — от 1 до 7")
            } else {
                settings.trainingGoals = typed
                say("Сохранено")
            }
        })
        return card
    }

    /** The glass, the goal of glasses, the hours to "long ago" and the notification's switch. */
    fun waterCard(): View {
        val water = settings.water
        val card = ui.card()
        val fields = listOf(
            WaterTexts.GLASS_FIELD to water.glassMl, WaterTexts.GOAL_FIELD to water.glassesPerDay, WaterTexts.HOURS_FIELD to water.longAgoHours,
        ).map { (name, value) -> name to numberField("", value.toString(), whole = true) }
        fun save(changed: WaterSettings) {
            settings.water = changed
            thread { PhoneWater.changed(activity.applicationContext) }
        }
        card.addView(row().apply {
            gravity = Gravity.BOTTOM
            fields.take(2).forEach { (name, field) -> addView(ui.labeled(name, field), ui.weighted(end = 6)) }
        })
        fields.drop(2).forEach { (name, field) -> card.addView(ui.labeled(name, field)) }
        card.addView(ui.muted(WaterTexts.SETTINGS_NOTE, 13f))
        card.addView(ui.tonalButton("Сохранить") {
            val typed = TrainingForm.water(fields.map { it.second.text.toString() }, settings.water)
            if (typed == null) {
                say(WaterTexts.settingsRefused())
            } else {
                save(typed)
                say("Сохранено")
            }
        })
        card.addView(ui.switchRow(WaterTexts.SWITCH, water.inNotification) { save(settings.water.copy(inNotification = it)) })
        return card
    }

    // --- view helpers ---------------------------------------------------------------------------------

    private fun say(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    private fun clock(millis: Long): String = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm", russian))

    private fun column() = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ui.matchWrap()
    }

    private fun row() = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = ui.matchWrap()
    }

    /** A name that may take two lines (exercise names are long), what is under it, and a word on the right. */
    private fun line(title: String, subtitle: String, trailing: String?, trailingColor: Int) = row().apply {
        addView(column().apply {
            addView(ui.text(title, 15f, weight = Weight.MEDIUM))
            addView(ui.muted(subtitle, 13f))
        }, ui.weighted())
        if (trailing != null) addView(ui.amount(trailing, 14f, trailingColor, Weight.MEDIUM).apply { setPadding(ui.dp(12), 0, 0, 0) })
    }

    private fun textField(hint: String, value: String): EditText = ui.field(hint, value, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)

    /** A field for a number; a comma or a point for the fraction, whatever the keyboard gives. */
    private fun numberField(hint: String, value: String, whole: Boolean): EditText = ui.field(hint, value, InputType.TYPE_CLASS_NUMBER).also { asNumber(it, whole) }

    private fun asNumber(field: EditText, whole: Boolean) {
        field.keyListener = DigitsKeyListener.getInstance(if (whole) "0123456789" else "0123456789.,")
        field.setRawInputType(if (whole) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
    }

    /** Corrects one number or deletes its row. [read] gives null for what can not be stored. */
    private fun <T : Any> valueDialog(
        title: String, hint: String, current: String, whole: Boolean, error: String, read: (String) -> T?, save: (T) -> Any?, delete: () -> Unit,
    ) {
        val field = EditText(activity).apply {
            this.hint = hint
            isSingleLine = true
            asNumber(this, whole)
            setText(current)
            setSelection(text.length)
        }
        val shown = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
                addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            })
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .setNeutralButton("Удалить") { _, _ -> act { delete(); null } }
            .show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = read(field.text.toString())
            if (value == null) {
                field.error = error
                return@setOnClickListener
            }
            act { save(value); null }
            shown.dismiss()
        }
    }

    companion object {
        /** The microphone permission dialog; the activity passes its answer to [permissionResult]. */
        const val REQUEST_MICROPHONE = 3
        private const val ENTRY_DAYS = 30L
        private const val ENTRIES_SHOWN = 6
        /** Five minutes: a set is shorter, so the microphone was forgotten. */
        private const val MAX_FRAMES = 5 * 60 * 1000 / Loudness.FRAME_MILLIS
    }
}
