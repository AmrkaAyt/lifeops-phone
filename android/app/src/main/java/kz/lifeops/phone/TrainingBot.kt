package kz.lifeops.phone

import org.json.JSONObject

/** Where the bot keeps its place in a workout between restarts: bot_state on the phone. */
interface TrainingStateStore {
    fun load(): String?
    fun save(value: String)
}

/**
 * `/train`, `/m`, `/progress` and the buttons "tr:..." (spec, "The bot").
 *
 * A workout is one message per exercise. Every button names its workout and
 * exercise, so a press always writes where the message says, and a press on a
 * closed workout's message changes nothing. The state holds only which
 * exercise is on and which offers to step up were declined; what was done is
 * read from [Training] each time, so sets added in the app are seen here.
 */
class TrainingBot(private val training: Training, private val state: TrainingStateStore) {
    private val water = WaterBot(training.water)

    fun train(chat: Long): List<Outgoing> {
        training.refreshSteps()
        val view = training.day()
        return listOf(Outgoing.Text(chat, TrainingTexts.day(view), dayButtons(view)))
    }

    /** The week and the measurements; with a part of a name, the last workouts of that exercise. */
    fun progress(chat: Long, exercise: String = ""): List<Outgoing> {
        if (exercise.isNotBlank()) return listOf(Outgoing.Text(chat, exerciseProgress(exercise)))
        training.refreshSteps()
        return listOf(Outgoing.Text(chat, TrainingTexts.progress(training.week(), training.trends())))
    }

    private fun exerciseProgress(part: String): String {
        val found = ExerciseSearch.find(part, training.exerciseRefs())
        val history = found.singleOrNull()?.let { training.exerciseHistory(it.id) }
        return when {
            history != null -> TrainingTexts.exerciseHistory(history, training.today())
            found.isEmpty() -> TrainingTexts.exerciseNotFound(part)
            else -> TrainingTexts.exercisesFound(found)
        }
    }

    fun measure(chat: Long, line: String): List<Outgoing> {
        val result = MeasureInput.parse(line, training.now())
        if (result !is MeasureResult.Values) return listOf(Outgoing.Text(chat, TrainingTexts.refusal(result).orEmpty()))
        val items = training.enter(result.moment, result.values)
        val undo = TgButton(TrainingTexts.UNDO_BUTTON, "$PREFIX:$UNDO:${items.first().measuredAtMillis}")
        return listOf(Outgoing.Text(chat, TrainingTexts.saved(items), listOf(listOf(undo))))
    }

    fun press(callback: TgCallback, chat: Long): List<Outgoing> {
        val parts = callback.data.split(':')
        val argument = parts.getOrNull(2).orEmpty()
        fun answer(text: String) = Outgoing.CallbackAnswer(callback.id, text)
        fun redraw(buttons: List<List<TgButton>>) = listOfNotNull(callback.messageId?.let { Outgoing.EditButtons(chat, it, buttons) })

        when (parts.getOrNull(1)) {
            WEEK -> return listOf(answer("Ок"), Outgoing.Text(chat, TrainingTexts.weekPlan(training.week(), training.today())))
            UNDO -> {
                val removed = argument.toLongOrNull()?.let(training::undoEntry) ?: 0
                return listOf(answer(if (removed > 0) TrainingTexts.UNDONE else TrainingTexts.UNDONE_ALREADY)) + redraw(emptyList())
            }
            ROUTINE, STRETCH, LIGHT, START -> {
                // Yesterday's message must not mark today.
                if (argument != training.today().toString()) return listOf(answer(TrainingTexts.OTHER_DAY))
                return when (parts[1]) {
                    ROUTINE -> {
                        val text = if (training.markRoutine()) TrainingTexts.ROUTINE_MARKED else TrainingTexts.ROUTINE_ALREADY
                        listOf(answer(text)) + redraw(dayButtons(training.day()))
                    }
                    STRETCH -> {
                        val text = if (training.markStretch()) TrainingTexts.STRETCH_MARKED else TrainingTexts.STRETCH_ALREADY
                        listOf(answer(text)) + redraw(dayButtons(training.day()))
                    }
                    LIGHT -> {
                        val text = if (training.markLightDay()) TrainingTexts.LIGHT_MARKED else TrainingTexts.LIGHT_ALREADY
                        listOf(answer(text)) + redraw(dayButtons(training.day()))
                    }
                    else -> start(chat, ::answer)
                }
            }
        }

        // The rest belong to a workout: "tr:<action>:<workout>[:<exercise>[:<value>]]".
        val workout = training.open()?.takeIf { CallbackCodes.workout(it.id) == argument }
            ?: return listOf(answer(TrainingTexts.WORKOUT_CLOSED)) + redraw(emptyList())
        if (parts[1] == FINISH) {
            val finished = training.finish(workout.id) ?: return listOf(answer(TrainingTexts.WORKOUT_CLOSED)) + redraw(emptyList())
            return listOf(answer(TrainingTexts.WORKOUT_CLOSED)) + redraw(emptyList()) +
                Outgoing.Text(chat, TrainingTexts.finished(
                    finished, training.finishedExercises(finished), training.outsideProgramme(finished),
                    training.programme.title(finished.planDay), training.programme.note(finished.planDay),
                ), water.rows(CallbackCodes.WATER_WORKOUT))
        }
        val exerciseId = parts.getOrNull(3).orEmpty()
        // The plan may have been edited in the app after the message was sent.
        val item = training.openExercise(workout.id, exerciseId) ?: return listOf(answer(TrainingTexts.NOT_IN_PLAN))
        fun current() = redraw(training.openExercise(workout.id, exerciseId)?.let { exerciseButtons(workout, it) }.orEmpty())

        return when (parts[1]) {
            SET -> {
                val set = parts.getOrNull(4)?.toIntOrNull()?.let { training.addSet(workout.id, exerciseId, it) }
                    ?: return listOf(answer(TrainingTexts.WORKOUT_CLOSED))
                remember(workout, exerciseId)
                val after = training.openExercise(workout.id, exerciseId) ?: item
                listOf(answer(TrainingTexts.setSaved(set, after))) + current()
            }
            REMOVE -> {
                val removed = training.removeLastSet(workout.id, exerciseId)
                listOf(answer(removed?.let(TrainingTexts::setRemoved) ?: TrainingTexts.NO_SET)) + current()
            }
            SHOW -> listOf(answer("Ок")) + redraw(emptyList()) + exerciseMessage(chat, workout, item)
            STEP_UP -> {
                val next = item.nextRung.takeIf { item.readyToStepUp } ?: return listOf(answer(TrainingTexts.RUNG_KEPT)) + current()
                training.chooseRung(exerciseId, next.label)
                val after = training.openExercise(workout.id, exerciseId) ?: item
                listOf(answer(TrainingTexts.rungChosen(next))) + redraw(emptyList()) + exerciseMessage(chat, workout, after)
            }
            KEEP -> {
                decline(item)
                listOf(answer(TrainingTexts.RUNG_KEPT)) + current()
            }
            else -> listOf(answer(TrainingTexts.setsDone(item)))
        }
    }

    /** Opens today's workout, or goes on with the open one at the exercise it stopped on. */
    private fun start(chat: Long, answer: (String) -> Outgoing): List<Outgoing> {
        val open = training.open()
        if (open == null) {
            val view = training.day()
            if (!view.planDay.hasSets) return listOf(answer(TrainingTexts.OTHER_DAY))
            if (view.workoutDone && view.workoutDay == view.planDay) return listOf(answer(TrainingTexts.WORKOUT_ALREADY))
        }
        val workout = open ?: training.start(training.programme.planDay(training.today()))
        val exercises = training.programme.exercises(workout.planDay)
        val saved = load()
        val on = saved.optString(KEY_EXERCISE).takeIf { saved.optString(KEY_WORKOUT) == workout.id }
        val exercise = exercises.firstOrNull { it.id == on } ?: exercises.firstOrNull() ?: return listOf(answer(TrainingTexts.NOT_IN_PLAN))
        val item = training.openExercise(workout.id, exercise.id) ?: return listOf(answer(TrainingTexts.WORKOUT_CLOSED))
        return listOf(answer("Ок")) +
            listOfNotNull(Outgoing.Text(chat, TrainingTexts.started(workout.planDay, training.programme.title(workout.planDay), training.programme.note(workout.planDay))).takeIf { open == null }) +
            exerciseMessage(chat, workout, item)
    }

    private fun exerciseMessage(chat: Long, workout: Workout, item: ExerciseView): Outgoing.Text {
        remember(workout, item.exercise.id)
        val all = training.programme.exercises(workout.planDay)
        return Outgoing.Text(chat, TrainingTexts.exercise(item, all.indexOf(item.exercise) + 1, all.size), exerciseButtons(workout, item))
    }

    // --- buttons -----------------------------------------------------------------

    /** The day's buttons as they are now, for a glass pressed under them. */
    fun todayButtons(): List<List<TgButton>> = dayButtons(training.day())

    /** «Стакан» comes with the routine or the light day marked, and stays. */
    private fun dayButtons(view: DayView): List<List<TgButton>> {
        val date = view.date
        fun button(done: Boolean, label: String, action: String) = TgButton((if (done) "✓ " else "") + label, "$PREFIX:$action:$date")
        val work = when {
            view.workoutOpen -> button(false, TrainingTexts.CONTINUE_BUTTON, START)
            view.planDay.hasSets && !(view.workoutDone && view.workoutDay == view.planDay) ->
                button(false, TrainingTexts.START_BUTTON, START)
            view.planDay.isMarkedLight -> button(view.lightDone, TrainingTexts.LIGHT_BUTTON, LIGHT)
            else -> null
        }
        return listOf(
            listOf(button(view.routineDone, TrainingTexts.ROUTINE_BUTTON, ROUTINE)),
            listOfNotNull(work),
            listOf(button(view.stretchDone, TrainingTexts.STRETCH_BUTTON, STRETCH)),
            listOf(TgButton(TrainingTexts.WEEK_BUTTON, "$PREFIX:$WEEK")),
        ).filter { it.isNotEmpty() } + if (view.routineDone || view.lightDone) water.rows(CallbackCodes.waterOnDay(date)) else emptyList()
    }

    private fun exerciseButtons(workout: Workout, item: ExerciseView): List<List<TgButton>> {
        val all = training.programme.exercises(workout.planDay)
        val index = all.indexOf(item.exercise)
        fun button(label: String, action: String, exercise: Exercise = item.exercise, value: Int? = null) =
            TgButton(label, CallbackCodes.training(action, workout.id, exercise.id, value))
        val offer = item.readyToStepUp && !declined(item)
        return listOf(listOf(button(TrainingTexts.setsDone(item), INFO))) +
            choices(item.exercise).map { button(it.toString(), SET, value = it) }.chunked(PER_ROW) +
            listOf(
                if (offer) listOf(button("${TrainingTexts.STEP_UP_BUTTON}: ${item.nextRung?.label}", STEP_UP), button(TrainingTexts.KEEP_BUTTON, KEEP)) else emptyList(),
                listOfNotNull(
                    all.getOrNull(index - 1)?.let { button(TrainingTexts.BACK_BUTTON, SHOW, it) },
                    all.getOrNull(index + 1)?.let { button(TrainingTexts.NEXT_BUTTON, SHOW, it) },
                ),
                listOfNotNull(
                    button(TrainingTexts.REMOVE_BUTTON, REMOVE).takeIf { item.sets.isNotEmpty() },
                    TgButton(TrainingTexts.FINISH_BUTTON, "$PREFIX:$FINISH:${CallbackCodes.workout(workout.id)}"),
                ),
            ).filter { it.isNotEmpty() }
    }

    // --- state ---------------------------------------------------------------------

    private fun load(): JSONObject = state.load()?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()

    private fun remember(workout: Workout, exerciseId: String) =
        state.save(load().put(KEY_WORKOUT, workout.id).put(KEY_EXERCISE, exerciseId).toString())

    /** «Оставить» stands until the next full workout: the offer is known by the last workout it rests on. */
    private fun decline(item: ExerciseView) {
        val evidence = item.last.firstOrNull()?.workoutId ?: return
        val doc = load()
        val kept = doc.optJSONObject(KEY_KEPT) ?: JSONObject()
        state.save(doc.put(KEY_KEPT, kept.put(item.exercise.id, evidence)).toString())
    }

    private fun declined(item: ExerciseView): Boolean {
        val evidence = item.last.firstOrNull()?.workoutId ?: return false
        return load().optJSONObject(KEY_KEPT)?.optString(item.exercise.id) == evidence
    }

    companion object {
        /** Callback prefix, listed with the others in [CheckIns.PREFIX]. */
        const val PREFIX = "tr"
        /** The bot_state key the phone keeps the state under. */
        const val STATE_KEY = "training"

        private const val ROUTINE = "rt"
        private const val STRETCH = "st"
        private const val LIGHT = "lt"
        private const val START = "go"
        private const val WEEK = "wk"
        private const val UNDO = "u"
        private const val FINISH = "f"
        private const val SET = "s"
        private const val REMOVE = "d"
        private const val SHOW = "e"
        private const val STEP_UP = "up"
        private const val KEEP = "kp"
        private const val INFO = "i"

        private const val KEY_WORKOUT = "workout"
        private const val KEY_EXERCISE = "exercise"
        private const val KEY_KEPT = "kept"
        private const val PER_ROW = 6

        /** Telegram refuses a message with 100 buttons or more, and a wide range would have them. */
        private const val MAX_CHOICES = 30

        /**
         * The counts offered around the plan's range, its ends always among them:
         * every repetition, or every 5 seconds; fewer, evenly spread, for a wide range.
         */
        fun choices(exercise: Exercise): List<Int> {
            val ends = listOf(exercise.min, exercise.max)
            val all = if (exercise.timed) (maxOf(5, exercise.min - 10)..exercise.max + 15 step 5) else (maxOf(1, exercise.min - 3)..exercise.max + 3)
            if (all.count() <= MAX_CHOICES) return (all + ends).distinct().sorted()
            val step = (exercise.max - exercise.min) / (MAX_CHOICES - 2) + 1
            return ((exercise.min..exercise.max step step) + ends).distinct()
        }
    }
}
