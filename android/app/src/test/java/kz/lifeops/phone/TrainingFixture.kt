package kz.lifeops.phone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** [TrainingStore] in memory, with [Store]'s rules: rows by id, deleted ones left out of lists, an edit stamped newer. */
class MemoryTrainingStore : TrainingStore, PlanStore {
    val workoutRows = linkedMapOf<String, Workout>()
    val setRows = linkedMapOf<String, WorkoutSet>()
    val measurementRows = linkedMapOf<String, BodyMeasurement>()
    private val rungs = linkedMapOf<String, String>()

    /** The `plan_day` text of a row when it is not its plan day's name: one this build may not know. */
    val storedPlanDays = mutableMapOf<String, String>()

    private fun live() = workoutRows.values.filter { !it.deleted && PlanDay.fromWire(storedPlanDays[it.id] ?: it.planDay.name) != null }

    override fun saveWorkout(workout: Workout) { workoutRows.putIfAbsent(workout.id, workout) }
    override fun editWorkout(workout: Workout, nowMillis: Long) =
        workout.copy(updatedAtMillis = maxOf(nowMillis, workout.updatedAtMillis + 1)).also { workoutRows[it.id] = it }
    override fun workout(id: String) = workoutRows[id]
    override fun openWorkouts() = live().filter { it.finishedAtMillis == null }.sortedByDescending { it.startedAtMillis }
    override fun workouts(from: LocalDate, toInclusive: LocalDate) = live().filter { it.localDate in from..toInclusive }.sortedBy { it.startedAtMillis }
    override fun recentWorkouts(planDay: PlanDay, limit: Int) = live().filter { it.planDay == planDay }.sortedByDescending { it.startedAtMillis }.take(limit)

    override fun saveWorkoutSet(set: WorkoutSet) { setRows.putIfAbsent(set.id, set) }
    override fun editWorkoutSet(set: WorkoutSet, nowMillis: Long) =
        set.copy(updatedAtMillis = maxOf(nowMillis, set.updatedAtMillis + 1)).also { setRows[it.id] = it }
    override fun workoutSet(id: String) = setRows[id]
    override fun workoutSets(workoutId: String) = setRows.values.filter { !it.deleted && it.workoutId == workoutId && workoutRows[workoutId]?.deleted == false }
    override fun workoutSets(from: LocalDate, toInclusive: LocalDate) =
        workoutRows.values.filter { !it.deleted && it.localDate in from..toInclusive }.sortedBy { it.startedAtMillis }.flatMap { workoutSets(it.id) }
    override fun lastSets(exerciseId: String, planDay: PlanDay, exceptWorkoutId: String?) =
        recentWorkouts(planDay, Int.MAX_VALUE).filter { it.id != exceptWorkoutId }
            .map { workout -> workoutSets(workout.id).filter { it.exerciseId == exerciseId } }.firstOrNull { it.isNotEmpty() }.orEmpty()

    override fun saveMeasurements(items: List<BodyMeasurement>) = items.forEach { item ->
        if (item.sourceKey?.let(::measurementFrom) == null) measurementRows.putIfAbsent(item.id, item)
    }
    override fun editMeasurement(item: BodyMeasurement, nowMillis: Long) =
        item.copy(updatedAtMillis = maxOf(nowMillis, item.updatedAtMillis + 1)).also { measurementRows[it.id] = it }
    override fun measurement(id: String) = measurementRows[id]
    override fun measurementFrom(sourceKey: String) = measurementRows.values.firstOrNull { it.sourceKey == sourceKey }
    override fun measurements(from: LocalDate, toInclusive: LocalDate, kind: MeasureKind?) =
        measurementRows.values.filter { !it.deleted && it.localDate in from..toInclusive && (kind == null || it.kind == kind) }.sortedBy { it.measuredAtMillis }
    override fun measurementsAt(measuredAtMillis: Long) = measurementRows.values.filter { !it.deleted && it.measuredAtMillis == measuredAtMillis }
    override fun lastMeasurements() =
        measurementRows.values.filter { !it.deleted }.maxOfOrNull { it.measuredAtMillis }?.let(::measurementsAt).orEmpty()

    /** Filled as the upgrade fills the tables. */
    private var plan = PlanRows.builtIn(1)
    override fun planRows() = plan
    override fun savePlanRows(rows: PlanRows) {
        fun <T : PlanRow<T>> merged(old: List<T>, new: List<T>) = (old.associateBy { it.id } + new.associateBy { it.id }).values.toList()
        plan = PlanRows(merged(plan.days, rows.days), merged(plan.exercises, rows.exercises), merged(plan.items, rows.items))
    }

    override fun chosenRungs(): Map<String, String> = rungs.toMap()
    override fun saveRung(exerciseId: String, rung: String, nowMillis: Long) { rungs[exerciseId] = rung }
}

/** [WaterStore] in memory, with [Store]'s rules. */
class MemoryWaterStore : WaterStore {
    val rows = linkedMapOf<String, Glass>()
    override fun saveGlass(glass: Glass) { rows.putIfAbsent(glass.id, glass) }
    override fun editGlass(glass: Glass, nowMillis: Long) =
        glass.copy(updatedAtMillis = maxOf(nowMillis, glass.updatedAtMillis + 1)).also { rows[it.id] = it }
    override fun glass(id: String) = rows[id]
    override fun glasses(from: LocalDate, toInclusive: LocalDate) =
        rows.values.filter { !it.deleted && it.localDate in from..toInclusive }.sortedBy { it.drunkAtMillis }
}

class FakeSteps : StepsSource {
    val days = mutableMapOf<LocalDate, Steps>()
    /** For days not in [days]. */
    var otherwise: Steps = Steps.Unknown
    var refreshes = 0
    var access = WeightAccess.READY
    override fun weightAccess() = access
    override fun refresh() { refreshes++ }
    override fun steps(from: LocalDate, toInclusive: LocalDate) =
        generateSequence(from) { it.plusDays(1) }.takeWhile { it <= toInclusive }.associateWith { days[it] ?: otherwise }
}

class MemoryTrainingState : TrainingStateStore {
    var value: String? = null
    override fun load() = value
    override fun save(value: String) { this.value = value }
}

/** A programme with ladders, for the tests of the rungs: the built-in one has none. */
object LadderProgramme : Programme {
    override val week = DayOfWeek.values()
        .zip(listOf(PlanDay.A1, PlanDay.B1, PlanDay.L1, PlanDay.A2, PlanDay.B2, PlanDay.L2, PlanDay.R)).toMap()

    override val allExercises = listOf(
        Exercise.of(PlanDay.A1, "a1_push_up", "Отжимания", "3 × 8–12", ladder = "с колен → классические (старт) → ноги на возвышении → с паузой внизу"),
        Exercise.of(PlanDay.A1, "a1_band_row", "Тяга резинки к поясу", "3 × 12–15", ladder = "лёгкая резинка → средняя (старт) → тугая → одной рукой"),
        Exercise.of(PlanDay.A1, "a1_plank", "Планка", "3 × 30–45 с", ladder = "с колен → классическая (старт) → с подъёмом ноги"),
        Exercise.of(PlanDay.B1, "b1_squat", "Приседания", "3 × 12–15", ladder = "до стула → свободные (старт) → с паузой внизу → с резинкой"),
        Exercise.of(PlanDay.B1, "b1_side_plank", "Боковая планка", "2 × 20–30 с на сторону", ladder = "с колен → классическая (старт) → с подъёмом ноги"),
        Exercise.of(PlanDay.A2, "a2_close_push_up", "Отжимания узкие", "3 × 6–10", ladder = "с колен (старт) → классические → с паузой"),
        Exercise.of(PlanDay.A2, "a2_plank_shoulder_tap", "Планка с касанием плеч", "3 × 10 на сторону", ladder = "с колен → классическая (старт)"),
        Exercise.of(PlanDay.B2, "b2_mountain_climber", "«Альпинист»", "3 × 20", ladder = "медленно (старт) → быстро"),
    )
}

/** [Training] over memory with a clock to set, on the programme's rows unless another [programme] is given. Invented numbers only. */
class TrainingBench(
    var now: ZonedDateTime = EvalFixture.today.atTime(13, 40).atZone(EvalFixture.zone),
    programme: Programme? = null,
) {
    val store = MemoryTrainingStore()
    val steps = FakeSteps()
    var goals = TrainingGoals()
    val glasses = MemoryWaterStore()
    var waterSettings = WaterSettings()
    /** How many times the other places were told to draw the count again. */
    var waterChanges = 0
    val water = Water(glasses, { waterSettings }, { now }) { waterChanges++ }
    val training = Training(store, steps, { goals }, { now }, programme ?: StoredProgramme(store), water)
    val editor = PlanEditor(store, training::earlierExercises) { now.toInstant().toEpochMilli() }

    fun at(date: String, time: String = "10:00") {
        now = LocalDate.parse(date).atTime(LocalTime.parse(time)).atZone(EvalFixture.zone)
    }

    /** A finished workout of [day] at the current moment, each exercise with [value] of its range; [short] is one set less for that exercise. */
    fun workout(day: PlanDay, short: String? = null, value: (Exercise) -> Int = { it.max }): Workout {
        val workout = training.start(day)
        training.programme.exercises(day).forEach { exercise ->
            repeat(exercise.sets - if (exercise.id == short) 1 else 0) { checkNotNull(training.addSet(workout.id, exercise.id, value(exercise))) }
        }
        now = now.plusMinutes(35)
        return checkNotNull(training.finish(workout.id))
    }
}
