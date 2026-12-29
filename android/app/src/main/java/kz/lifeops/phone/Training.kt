package kz.lifeops.phone

import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

/**
 * One workout, a versioned entity like a meal. The morning routine, the
 * stretch block and a light day without exercises are workouts with no sets,
 * finished when marked. Open while
 * [finishedAtMillis] is null.
 */
data class Workout(
    val id: String,
    val localDate: LocalDate,
    val planDay: PlanDay,
    val place: String,
    val startedAtMillis: Long,
    val finishedAtMillis: Long?,
    val note: String,
    val updatedAtMillis: Long,
    val deleted: Boolean = false,
) {
    companion object {
        const val HOME = "home"
        const val GYM = "gym"

        fun new(planDay: PlanDay, at: ZonedDateTime, finished: Boolean, place: String = HOME): Workout {
            val millis = at.toInstant().toEpochMilli()
            return Workout(UUID.randomUUID().toString(), at.toLocalDate(), planDay, place, millis, millis.takeIf { finished }, "", millis)
        }
    }
}

/** One set. [exerciseName] and [rung] are as shown when it was done; exactly one of [reps] and [seconds] is set. */
data class WorkoutSet(
    val id: String,
    val workoutId: String,
    val exerciseId: String,
    val exerciseName: String,
    val rung: String,
    val setNo: Int,
    val reps: Int?,
    val seconds: Int?,
    val updatedAtMillis: Long,
    val deleted: Boolean = false,
    /** Null for a set saved before 0.12.0. */
    val plan: SetPlan? = null,
) {
    val value: Int get() = reps ?: seconds ?: 0
}

/** What the programme asked for when a set was done; [min]..[max] are seconds when [timed]. */
data class SetPlan(val sets: Int, val min: Int, val max: Int, val timed: Boolean) {
    /** "3 × 8–12", as the plan is written. */
    val amount: String get() = "$sets × $min" + (if (max == min) "" else "–$max") + if (timed) " с" else ""
}

data class WorkoutLog(val workout: Workout, val sets: List<WorkoutSet>)

/**
 * Where training data lives; [Store] is the real one. Lists leave out deleted
 * rows and the sets of deleted workouts. An edit is stamped newer than the
 * version it replaces; a delete is an edit to the deleted state (ADR-0002).
 */
interface TrainingStore {
    fun saveWorkout(workout: Workout)
    fun editWorkout(workout: Workout, nowMillis: Long): Workout
    fun workout(id: String): Workout?
    /** Workouts not finished, latest first. */
    fun openWorkouts(): List<Workout>
    /** Workouts with a local date in [from, toInclusive], oldest first. */
    fun workouts(from: LocalDate, toInclusive: LocalDate): List<Workout>
    /** The latest [limit] workouts of a plan day, latest first. */
    fun recentWorkouts(planDay: PlanDay, limit: Int): List<Workout>

    fun saveWorkoutSet(set: WorkoutSet)
    fun editWorkoutSet(set: WorkoutSet, nowMillis: Long): WorkoutSet
    fun workoutSet(id: String): WorkoutSet?
    /** One workout's sets; each exercise's in the order of its set numbers. */
    fun workoutSets(workoutId: String): List<WorkoutSet>
    /** The sets of all workouts with a local date in [from, toInclusive]. */
    fun workoutSets(from: LocalDate, toInclusive: LocalDate): List<WorkoutSet>
    /** The sets of [exerciseId] in the latest workout of [planDay] that has any, [exceptWorkoutId] aside. */
    fun lastSets(exerciseId: String, planDay: PlanDay, exceptWorkoutId: String?): List<WorkoutSet>

    /** Stores one entry whole or not at all. */
    fun saveMeasurements(items: List<BodyMeasurement>)
    fun editMeasurement(item: BodyMeasurement, nowMillis: Long): BodyMeasurement
    fun measurement(id: String): BodyMeasurement?
    /** The measurement made of that Health Connect record, also when deleted. */
    fun measurementFrom(sourceKey: String): BodyMeasurement?
    /** Measurements with a local date in [from, toInclusive], oldest first; of one [kind] when given. */
    fun measurements(from: LocalDate, toInclusive: LocalDate, kind: MeasureKind? = null): List<BodyMeasurement>
    /** The values entered together at that moment. */
    fun measurementsAt(measuredAtMillis: Long): List<BodyMeasurement>
    /** The entry made last; empty when there is none. */
    fun lastMeasurements(): List<BodyMeasurement>

    /** The rungs the owner chose, by exercise id. */
    fun chosenRungs(): Map<String, String>
    fun saveRung(exerciseId: String, rung: String, nowMillis: Long)

    fun deleteWorkout(workout: Workout, nowMillis: Long): Workout = editWorkout(workout.copy(deleted = true), nowMillis)
    fun deleteWorkoutSet(set: WorkoutSet, nowMillis: Long): WorkoutSet = editWorkoutSet(set.copy(deleted = true), nowMillis)
    fun deleteMeasurement(item: BodyMeasurement, nowMillis: Long): BodyMeasurement = editMeasurement(item.copy(deleted = true), nowMillis)
}

/**
 * The v17 schema: what the owner enters about training. Additive only. The
 * first three are versioned entities as meals are; nothing syncs them yet, so
 * `synced` stays 0. A chosen rung is kept by its label.
 */
object TrainingSchema {
    val V17: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS workouts (
            id TEXT PRIMARY KEY,
            local_date TEXT NOT NULL,
            plan_day TEXT NOT NULL,
            place TEXT NOT NULL,
            started_at INTEGER NOT NULL,
            finished_at INTEGER,
            note TEXT NOT NULL DEFAULT '',
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS workouts_date_idx ON workouts (local_date)",
        """
        CREATE TABLE IF NOT EXISTS workout_sets (
            id TEXT PRIMARY KEY,
            workout_id TEXT NOT NULL,
            exercise_id TEXT NOT NULL,
            exercise_name TEXT NOT NULL,
            rung TEXT NOT NULL,
            set_no INTEGER NOT NULL,
            reps INTEGER,
            seconds INTEGER,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS workout_sets_workout_idx ON workout_sets (workout_id)",
        "CREATE INDEX IF NOT EXISTS workout_sets_exercise_idx ON workout_sets (exercise_id)",
        """
        CREATE TABLE IF NOT EXISTS body_measurements (
            id TEXT PRIMARY KEY,
            kind TEXT NOT NULL,
            value REAL NOT NULL,
            moment TEXT NOT NULL,
            measured_at INTEGER NOT NULL,
            local_date TEXT NOT NULL,
            workout_id TEXT,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS body_measurements_kind_idx ON body_measurements (kind, local_date)",
        "CREATE INDEX IF NOT EXISTS body_measurements_measured_idx ON body_measurements (measured_at)",
        """
        CREATE TABLE IF NOT EXISTS exercise_rungs (
            exercise_id TEXT PRIMARY KEY,
            rung TEXT NOT NULL,
            updated_at INTEGER NOT NULL
        )
        """.trimIndent(),
    )

    /**
     * v18: who wrote a measurement (every one so far was typed), and for a
     * weight from Health Connect its record's id and the version applied. The
     * index lets a record in once; typed values have no key and are free of it.
     */
    val V18: List<String> = listOf(
        "ALTER TABLE body_measurements ADD COLUMN source TEXT NOT NULL DEFAULT 'manual'",
        "ALTER TABLE body_measurements ADD COLUMN source_key TEXT",
        "ALTER TABLE body_measurements ADD COLUMN source_version INTEGER",
        "CREATE UNIQUE INDEX IF NOT EXISTS body_measurements_source_idx ON body_measurements (source_key)",
    )

    /**
     * v19: the owner's programme as rows ([PlanRows]), and the plan a set was
     * done against, null for the sets saved before. The upgrade fills the new
     * tables from the built-in programme.
     */
    val V19: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS plan_days (
            id TEXT PRIMARY KEY,
            title TEXT NOT NULL,
            note TEXT,
            weekday INTEGER NOT NULL,
            has_sets INTEGER NOT NULL,
            counts_for TEXT NOT NULL,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS plan_exercises (
            id TEXT PRIMARY KEY,
            plan_day TEXT NOT NULL,
            position INTEGER NOT NULL,
            exercise_id TEXT NOT NULL,
            name TEXT NOT NULL,
            sets INTEGER NOT NULL,
            range_min INTEGER NOT NULL,
            range_max INTEGER NOT NULL,
            unit TEXT NOT NULL,
            per_side TEXT,
            note TEXT,
            taken_out INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        """
        CREATE TABLE IF NOT EXISTS plan_items (
            id TEXT PRIMARY KEY,
            block TEXT NOT NULL,
            position INTEGER NOT NULL,
            name TEXT NOT NULL,
            amount TEXT NOT NULL,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "ALTER TABLE workout_sets ADD COLUMN plan_sets INTEGER",
        "ALTER TABLE workout_sets ADD COLUMN plan_min INTEGER",
        "ALTER TABLE workout_sets ADD COLUMN plan_max INTEGER",
        "ALTER TABLE workout_sets ADD COLUMN plan_unit TEXT",
    )

    /** v20: glasses of water ([Glass]), with the shape of the tables above. */
    val V20: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS water_glasses (
            id TEXT PRIMARY KEY,
            local_date TEXT NOT NULL,
            drunk_at INTEGER NOT NULL,
            amount_ml INTEGER NOT NULL,
            source TEXT NOT NULL,
            updated_at INTEGER NOT NULL,
            deleted INTEGER NOT NULL DEFAULT 0,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS water_glasses_date_idx ON water_glasses (local_date)",
    )
}

/**
 * Everything the bot and the app's tab do with training, over a
 * [TrainingStore]: both go through here, so a workout opened in one goes on in
 * the other. No Android in it. The views are [DayView], [WeekView] and
 * [MeasurementTrends]; their figures come from [TrainingViews].
 *
 * It reads the database: call it off the main thread.
 */
class Training(
    private val store: TrainingStore,
    private val steps: StepsSource,
    private val goals: () -> TrainingGoals,
    val now: () -> ZonedDateTime,
    val programme: Programme = TrainingPlan,
    /** Glasses are shown beside the day's and the week's goals. */
    val water: Water,
) {
    fun today(): LocalDate = now().toLocalDate()

    /** Reads Health Connect again, today's steps and the scale's weight; the views show what the phone has. */
    fun refreshSteps() = steps.refresh()

    // --- views ---------------------------------------------------------------

    /** Today: the plan day, its exercises, the goals and what is due. */
    fun day(): DayView {
        val date = today()
        val open = open()
        val today = logs(date, date)
        val logged = today.filter { it.workout.planDay.hasSets && it.sets.isNotEmpty() }
        // An open workout is shown even when it is not the one planned, or was begun before midnight.
        val current = open?.let { WorkoutLog(it, store.workoutSets(it.id)) } ?: logged.lastOrNull()
        val planned = programme.planDay(date)
        val chosen = store.chosenRungs()
        val shownDay = current?.workout?.planDay ?: planned
        val history = history(shownDay)
        val measured = store.measurements(TrainingViews.monday(date), date)
        return DayView(
            date = date,
            planDay = planned,
            planTitle = programme.title(planned),
            goals = goals(),
            routineDone = today.any { it.workout.planDay == PlanDay.M },
            stretchDone = today.any { it.workout.planDay == PlanDay.S },
            lightDone = today.any { it.workout.planDay.isMarkedLight },
            steps = steps.steps(date, date)[date] ?: Steps.Unknown,
            workoutDay = shownDay,
            workoutTitle = programme.title(shownDay),
            note = programme.note(shownDay),
            workout = current?.workout,
            exercises = programme.exercises(shownDay).map { exercise(it, current, chosen, history) },
            outside = current?.let(::outside).orEmpty(),
            due = TrainingViews.due(date, measured),
            morningWeight = ScaleWeights.morning(measured.filter { it.localDate == date }),
            weightAccess = steps.weightAccess(),
            routine = programme.routine,
            stretches = programme.stretches,
            water = water.day(),
        )
    }

    /** The week that holds [date], Monday to Sunday. */
    fun week(date: LocalDate = today()): WeekView {
        val monday = TrainingViews.monday(date)
        val sunday = monday.plusDays(6)
        return TrainingViews.week(
            date, goals(), logs(monday, sunday), store.measurements(monday, sunday), steps.steps(monday, minOf(sunday, today())), programme,
            waterDays = water.daysReached(monday),
        )
    }

    /** The measurements against earlier weeks. */
    fun trends(): MeasurementTrends {
        val date = today()
        return TrainingViews.trends(date, store.measurements(date.minusDays(TrainingViews.TREND_DAYS), date))
    }

    /** Entries for the tab's list, latest first. */
    fun measurements(from: LocalDate, toInclusive: LocalDate): List<BodyMeasurement> = store.measurements(from, toInclusive).reversed()

    /** Every measurement of [kind], oldest first, for its chart ([MeasurementCharts]). */
    fun measurementsOf(kind: MeasureKind): List<BodyMeasurement> = store.measurements(BEGINNING, today(), kind)

    /** The exercises of the programme in its order, then the ones it no longer has, last done first. */
    fun exerciseRefs(): List<ExerciseRef> = programme.allExercises.distinctBy { it.id }.map { ExerciseRef(it.id, it.name, inProgramme = true) } + earlierExercises()

    /** Exercises with sets that no day of the programme has any more, last done first, under the name they were last logged with. */
    fun earlierExercises(): List<ExerciseRef> {
        val current = programme.allExercises.mapTo(mutableSetOf()) { it.id }
        return store.workoutSets(BEGINNING, today()).asReversed().filter { it.exerciseId !in current }
            .distinctBy { it.exerciseId }.map { ExerciseRef(it.exerciseId, it.exerciseName, inProgramme = false) }
    }

    /** Everything done of one exercise, on all its plan days together; null for an id that is neither in the programme nor logged. */
    fun exerciseHistory(exerciseId: String): ExerciseHistory? {
        val plans = programme.allExercises.filter { it.id == exerciseId }
        val done = logs(BEGINNING, today()).asReversed().mapNotNull { log ->
            val sets = log.sets.filter { it.exerciseId == exerciseId }
            if (sets.isEmpty()) null else ExerciseWorkout(log.workout, sets, programme.exercise(log.workout.planDay, exerciseId))
        }
        val name = plans.firstOrNull()?.name ?: done.firstOrNull()?.sets?.last()?.exerciseName ?: return null
        return ExerciseHistory(ExerciseRef(exerciseId, name, inProgramme = plans.isNotEmpty()), plans, done)
    }

    /** One exercise of an open workout, as [day] shows it; null when the workout is closed or has no such exercise. */
    fun openExercise(workoutId: String, exerciseId: String): ExerciseView? {
        val open = open()?.takeIf { it.id == workoutId } ?: return null
        val exercise = programme.exercise(open.planDay, exerciseId) ?: return null
        return exercise(exercise, WorkoutLog(open, store.workoutSets(open.id)), store.chosenRungs(), history(open.planDay))
    }

    /** The exercises of every day with sets, with their rungs, whatever today is; no workout is shown in them. */
    fun plan(): Map<PlanDay, List<ExerciseView>> {
        val chosen = store.chosenRungs()
        return programme.daysWithSets().associateWith { day ->
            val history = history(day)
            programme.exercises(day).map { exercise(it, null, chosen, history) }
        }
    }

    /** A finished workout's exercises, for the message that closes it. */
    fun finishedExercises(workout: Workout): List<ExerciseView> {
        val log = WorkoutLog(workout, store.workoutSets(workout.id))
        val chosen = store.chosenRungs()
        val history = history(workout.planDay)
        return programme.exercises(workout.planDay).map { exercise(it, log, chosen, history) }
    }

    /** A workout's sets that its plan day has no exercise for, logged before the programme changed. */
    fun outsideProgramme(workout: Workout): List<LoggedExercise> = outside(WorkoutLog(workout, store.workoutSets(workout.id)))

    private fun outside(log: WorkoutLog): List<LoggedExercise> = log.sets
        .filter { programme.exercise(log.workout.planDay, it.exerciseId) == null }
        .groupBy { it.exerciseId to it.exerciseName }
        .map { (exercise, sets) -> LoggedExercise(exercise.second, sets) }

    private fun exercise(exercise: Exercise, current: WorkoutLog?, chosen: Map<String, String>, history: List<WorkoutLog>): ExerciseView {
        val rung = exercise.rung(chosen[exercise.id])
        return ExerciseView(
            exercise = exercise,
            rung = rung,
            sets = current?.sets.orEmpty().filter { it.exerciseId == exercise.id },
            last = store.lastSets(exercise.id, exercise.day, current?.workout?.id),
            readyToStepUp = exercise.next(rung) != null && programme.progression(history, exercise, rung),
        )
    }

    private fun history(planDay: PlanDay): List<WorkoutLog> {
        if (!planDay.hasSets) return emptyList()
        return store.recentWorkouts(planDay, HISTORY).map { WorkoutLog(settled(it), store.workoutSets(it.id)) }
    }

    private fun logs(from: LocalDate, toInclusive: LocalDate): List<WorkoutLog> {
        val sets = store.workoutSets(from, toInclusive).groupBy { it.workoutId }
        return store.workouts(from, toInclusive).map { WorkoutLog(settled(it), sets[it.id].orEmpty()) }
    }

    // --- the workout -----------------------------------------------------------

    /** The workout going on now. One left open longer than [MAX_OPEN_MILLIS] was forgotten and counts as finished. */
    fun open(): Workout? = store.openWorkouts().firstOrNull { !stale(it) }

    /** Opens a workout of a day with sets, or returns the one already open: there is never a second. */
    fun start(planDay: PlanDay, place: String = Workout.HOME): Workout = synchronized(LOCK) {
        require(planDay.hasSets) { "no sets to log on ${planDay.name}" }
        open()?.let { return@synchronized it }
        store.openWorkouts().forEach { forgotten ->
            store.editWorkout(forgotten.copy(finishedAtMillis = lastActivity(forgotten)), millis())
        }
        Workout.new(planDay, now(), finished = false, place = place).also(store::saveWorkout)
    }

    /** Closes the open workout; null when it is closed already. */
    fun finish(workoutId: String): Workout? = synchronized(LOCK) {
        val open = open()?.takeIf { it.id == workoutId } ?: return@synchronized null
        store.editWorkout(open.copy(finishedAtMillis = millis()), millis())
    }

    /** Stores one set of repetitions (seconds for a timed exercise) in the open workout; null when it is closed. */
    fun addSet(workoutId: String, exerciseId: String, value: Int): WorkoutSet? = synchronized(LOCK) {
        val open = open()?.takeIf { it.id == workoutId } ?: return@synchronized null
        val exercise = programme.exercise(open.planDay, exerciseId) ?: return@synchronized null
        if (value !in 1..MAX_VALUE) return@synchronized null
        val number = (store.workoutSets(open.id).filter { it.exerciseId == exerciseId }.maxOfOrNull { it.setNo } ?: 0) + 1
        WorkoutSet(
            id = UUID.randomUUID().toString(),
            workoutId = open.id,
            exerciseId = exercise.id,
            exerciseName = exercise.name,
            rung = exercise.rung(store.chosenRungs()[exercise.id]).label,
            setNo = number,
            reps = value.takeIf { !exercise.timed },
            seconds = value.takeIf { exercise.timed },
            updatedAtMillis = millis(),
            plan = SetPlan(exercise.sets, exercise.min, exercise.max, exercise.timed),
        ).also(store::saveWorkoutSet)
    }

    /** Takes back the last set of an exercise in the open workout; null when there is none or it is closed. */
    fun removeLastSet(workoutId: String, exerciseId: String): WorkoutSet? = synchronized(LOCK) {
        val open = open()?.takeIf { it.id == workoutId } ?: return@synchronized null
        store.workoutSets(open.id).filter { it.exerciseId == exerciseId }.maxByOrNull { it.setNo }?.let { store.deleteWorkoutSet(it, millis()) }
    }

    /** Corrects one set, also of a finished workout; null when it is gone or the value is not possible. */
    fun editSet(setId: String, value: Int): WorkoutSet? = synchronized(LOCK) {
        val set = store.workoutSet(setId)?.takeIf { !it.deleted && value in 1..MAX_VALUE } ?: return@synchronized null
        store.editWorkoutSet(if (set.seconds != null) set.copy(seconds = value) else set.copy(reps = value), millis())
    }

    /** Deletes one set, also of a finished workout. */
    fun deleteSet(setId: String): Boolean = synchronized(LOCK) {
        val set = store.workoutSet(setId)?.takeIf { !it.deleted } ?: return@synchronized false
        store.deleteWorkoutSet(set, millis())
        true
    }

    /** Deletes a workout with its sets; also takes back a routine, stretch block or light day marked by mistake. */
    fun deleteWorkout(workoutId: String): Boolean = synchronized(LOCK) {
        val workout = store.workout(workoutId)?.takeIf { !it.deleted } ?: return@synchronized false
        store.deleteWorkout(workout, millis())
        true
    }

    /** The morning routine is done today; false when it was marked already. */
    fun markRoutine(): Boolean = mark(PlanDay.M)

    /** The stretch block is done today; false when it was marked already. */
    fun markStretch(): Boolean = mark(PlanDay.S)

    /** Today's light day is done; false when it was marked already or today is not a light day without sets. */
    fun markLightDay(): Boolean {
        val planned = programme.planDay(today())
        return planned.isMarkedLight && mark(planned)
    }

    private fun mark(planDay: PlanDay): Boolean = synchronized(LOCK) {
        val date = today()
        if (store.workouts(date, date).any { it.planDay == planDay }) return@synchronized false
        store.saveWorkout(Workout.new(planDay, now(), finished = true))
        true
    }

    /** The owner's choice of a rung, by its label; false when the ladder has no such rung. */
    fun chooseRung(exerciseId: String, rung: String): Boolean {
        if (programme.allExercises.none { exercise -> exercise.id == exerciseId && exercise.ladder.any { it.label == rung } }) return false
        store.saveRung(exerciseId, rung, millis())
        return true
    }

    // --- measurements ------------------------------------------------------------

    /**
     * Stores values entered together. Those before and after a workout belong
     * to the open one, or to one finished within [ATTACH_MILLIS]; to none when
     * there is no such workout. Values are checked with [MeasureKind.accepts].
     */
    fun enter(moment: MeasureMoment, values: List<Pair<MeasureKind, Double>>): List<BodyMeasurement> = synchronized(LOCK) {
        require(values.all { (kind, value) -> kind.accepts(value) }) { "a value is out of range" }
        val workout = if (moment == MeasureMoment.PRE || moment == MeasureMoment.POST) attachTo() else null
        // An entry is known by its moment, so two never share one.
        var at = now()
        while (store.measurementsAt(at.toInstant().toEpochMilli()).isNotEmpty()) at = at.plusNanos(1_000_000)
        values.map { (kind, value) -> BodyMeasurement.new(kind, value, moment, at, workout?.id) }.also(store::saveMeasurements)
    }

    private fun attachTo(): Workout? {
        open()?.let { return it }
        val date = today()
        return store.workouts(date.minusDays(1), date)
            .filter { it.planDay.hasSets && it.finishedAtMillis != null && millis() - it.finishedAtMillis in 0..ATTACH_MILLIS }
            .maxByOrNull { it.finishedAtMillis!! }
    }

    /** Takes back a whole entry by its moment; how many values that was, 0 when it is gone. */
    fun undoEntry(measuredAtMillis: Long): Int = synchronized(LOCK) {
        store.measurementsAt(measuredAtMillis).filter { it.manual }.onEach { store.deleteMeasurement(it, millis()) }.size
    }

    /** Corrects one value; null when it is gone or out of range. */
    fun editMeasurement(id: String, value: Double): BodyMeasurement? = synchronized(LOCK) {
        val item = store.measurement(id)?.takeIf { !it.deleted && it.kind.accepts(value) } ?: return@synchronized null
        store.editMeasurement(item.copy(value = value), millis())
    }

    fun deleteMeasurement(id: String): Boolean = synchronized(LOCK) {
        val item = store.measurement(id)?.takeIf { !it.deleted } ?: return@synchronized false
        store.deleteMeasurement(item, millis())
        // The scale's next weight of that morning takes its place.
        if (!item.manual) ScaleWeights.settle(store, item.localDate, now().zone, millis())
        true
    }

    // --- helpers -------------------------------------------------------------------

    private fun millis(): Long = now().toInstant().toEpochMilli()

    private fun stale(workout: Workout) = workout.finishedAtMillis == null && millis() - workout.startedAtMillis > MAX_OPEN_MILLIS

    /** A forgotten workout as finished, for counting; the row itself is closed by the next [start]. */
    private fun settled(workout: Workout) = if (stale(workout)) workout.copy(finishedAtMillis = workout.startedAtMillis) else workout

    private fun lastActivity(workout: Workout): Long =
        store.workoutSets(workout.id).maxOfOrNull { it.updatedAtMillis } ?: workout.startedAtMillis

    companion object {
        /** After this a workout nobody finished is taken for forgotten. */
        const val MAX_OPEN_MILLIS = 6 * 60 * 60 * 1000L
        /** How long after its end a workout still takes the values "after". */
        const val ATTACH_MILLIS = 60 * 60 * 1000L
        /** The most repetitions or seconds one set may have. */
        const val MAX_VALUE = 999
        /** Workouts of a plan day looked at for the progression; two with sets decide. */
        private const val HISTORY = 6
        /** Before anything was logged. */
        private val BEGINNING: LocalDate = LocalDate.of(2000, 1, 1)
        /** The bot, the app and [WeightIntake] write from different threads. */
        internal val LOCK = Any()
    }
}
