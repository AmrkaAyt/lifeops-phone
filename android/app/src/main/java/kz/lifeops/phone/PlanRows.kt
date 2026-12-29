package kz.lifeops.phone

import java.time.DayOfWeek

/** A row of the owner's programme, a versioned entity like a meal; nothing syncs them yet. */
interface PlanRow<T> {
    val id: String
    val updatedAtMillis: Long
    fun stamped(atMillis: Long): T
}

/**
 * A day of the week's plan; its id is the plan day's name. What it counts for
 * and whether it has sets are [PlanDay]'s own: they are written with the row
 * and never edited.
 */
data class PlanDayRow(
    val day: PlanDay,
    val title: String,
    val note: String?,
    val weekday: DayOfWeek,
    override val updatedAtMillis: Long,
    val deleted: Boolean = false,
) : PlanRow<PlanDayRow> {
    override val id: String get() = day.name
    override fun stamped(atMillis: Long) = copy(updatedAtMillis = atMillis)
}

/**
 * An exercise of a plan day; the id is made of both, so a day has it once.
 * [takenOut] keeps the row, to be put back; [position] orders the day.
 */
data class PlanExerciseRow(
    val day: PlanDay,
    val exerciseId: String,
    val position: Int,
    val name: String,
    val sets: Int,
    val min: Int,
    val max: Int,
    val timed: Boolean,
    val perSide: String?,
    val note: String?,
    override val updatedAtMillis: Long,
    val takenOut: Boolean = false,
    val deleted: Boolean = false,
) : PlanRow<PlanExerciseRow> {
    override val id: String get() = "${day.name}:$exerciseId"
    override fun stamped(atMillis: Long) = copy(updatedAtMillis = atMillis)

    fun exercise() = Exercise(
        id = exerciseId, day = day, name = name, amount = SetPlan(sets, min, max, timed).amount + perSide?.let { " $it" }.orEmpty(),
        sets = sets, min = min, max = max, timed = timed, perSide = perSide, ladder = listOf(Rung("", start = true)), note = note,
    )
}

/** An item of the morning routine ([PlanDay.M]) or the stretch block ([PlanDay.S]). */
data class PlanItemRow(
    override val id: String,
    val block: PlanDay,
    val position: Int,
    val name: String,
    val amount: String,
    override val updatedAtMillis: Long,
    val deleted: Boolean = false,
) : PlanRow<PlanItemRow> {
    override fun stamped(atMillis: Long) = copy(updatedAtMillis = atMillis)
}

/** The whole programme as rows, deleted ones too; or the rows an edit changes. */
data class PlanRows(
    val days: List<PlanDayRow> = emptyList(),
    val exercises: List<PlanExerciseRow> = emptyList(),
    val items: List<PlanItemRow> = emptyList(),
) {
    val isEmpty: Boolean get() = days.isEmpty() && exercises.isEmpty() && items.isEmpty()

    /** The exercises of [day] in order, the ones taken out in their places. */
    fun exercisesOf(day: PlanDay): List<PlanExerciseRow> = exercises.filter { it.day == day && !it.deleted }.sortedBy { it.position }

    fun itemsOf(block: PlanDay): List<PlanItemRow> = items.filter { it.block == block && !it.deleted }.sortedBy { it.position }

    /** Only what differs from [old], each row stamped newer than the version it replaces (ADR-0002). */
    fun changedFrom(old: PlanRows, nowMillis: Long) = PlanRows(
        changed(days, old.days, nowMillis), changed(exercises, old.exercises, nowMillis), changed(items, old.items, nowMillis),
    )

    private fun <T : PlanRow<T>> changed(rows: List<T>, old: List<T>, nowMillis: Long): List<T> {
        val before = old.associateBy { it.id }
        return rows.mapNotNull { row ->
            val replaced = before[row.id] ?: return@mapNotNull row.stamped(nowMillis)
            if (row.stamped(replaced.updatedAtMillis) == replaced) null else row.stamped(maxOf(nowMillis, replaced.updatedAtMillis + 1))
        }
    }

    companion object {
        /** The built-in programme ([TrainingPlan]) as rows: what the tables start with, and what «Вернуть встроенную программу» puts back. */
        fun builtIn(nowMillis: Long): PlanRows {
            fun items(block: PlanDay, items: List<RoutineItem>) =
                items.mapIndexed { index, item -> PlanItemRow(item.id, block, index + 1, item.name, item.amount, nowMillis) }
            return PlanRows(
                days = TrainingPlan.week.map { (weekday, day) -> PlanDayRow(day, day.title, TrainingPlan.note(day), weekday, nowMillis) },
                exercises = TrainingPlan.week.values.flatMap { day ->
                    TrainingPlan.exercises(day).mapIndexed { index, it ->
                        PlanExerciseRow(day, it.id, index + 1, it.name, it.sets, it.min, it.max, it.timed, it.perSide, it.note, nowMillis)
                    }
                },
                items = items(PlanDay.M, TrainingPlan.ROUTINE) + items(PlanDay.S, TrainingPlan.STRETCHES),
            )
        }
    }
}

/** Where the programme's rows live; [Store] is the real one. */
interface PlanStore {
    /** Every row; the same object until something is saved, so it is cheap to ask again. */
    fun planRows(): PlanRows
    /** Writes the given rows over the ones with their ids, all or none. */
    fun savePlanRows(rows: PlanRows)
}

/** A programme read from rows once; it does not change. */
class RowsProgramme(rows: PlanRows) : Programme {
    private val days = rows.days.filter { !it.deleted }.sortedBy { it.weekday }
    private val byDay = days.associateBy { it.day }

    override val week: Map<DayOfWeek, PlanDay> = days.associate { it.weekday to it.day }
    override val allExercises: List<Exercise> = days.flatMap { day -> rows.exercisesOf(day.day).filter { !it.takenOut }.map { it.exercise() } }
    override val routine: List<RoutineItem> = rows.itemsOf(PlanDay.M).map { RoutineItem(it.id, it.name, it.amount) }
    override val stretches: List<RoutineItem> = rows.itemsOf(PlanDay.S).map { RoutineItem(it.id, it.name, it.amount) }

    override fun title(day: PlanDay): String = byDay[day]?.title ?: day.title
    override fun note(day: PlanDay): String? = byDay[day]?.note
}

/** The owner's programme as it is now: an edit is seen by the next question. */
class StoredProgramme(private val store: PlanStore) : Programme {
    @Volatile private var read: Pair<PlanRows, RowsProgramme>? = null

    private val current: RowsProgramme get() {
        val rows = store.planRows()
        read?.let { (from, programme) -> if (from === rows) return programme }
        return RowsProgramme(rows).also { read = rows to it }
    }

    override val week get() = current.week
    override val allExercises get() = current.allExercises
    override val routine get() = current.routine
    override val stretches get() = current.stretches
    override fun title(day: PlanDay) = current.title(day)
    override fun note(day: PlanDay) = current.note(day)
}

/** The statements of the programme's tables ([TrainingSchema.V19]). The upgrade fills them with [IGNORE], an edit writes with [REPLACE]. */
object PlanSql {
    const val IGNORE = "INSERT OR IGNORE"
    const val REPLACE = "INSERT OR REPLACE"
    const val REPS = "reps"
    const val SECONDS = "seconds"

    const val DAYS = "SELECT id, title, note, weekday, updated_at, deleted FROM plan_days"
    const val EXERCISES =
        "SELECT plan_day, exercise_id, position, name, sets, range_min, range_max, unit, per_side, note, updated_at, taken_out, deleted FROM plan_exercises"
    const val ITEMS = "SELECT id, block, position, name, amount, updated_at, deleted FROM plan_items"

    class Statement(val sql: String, val args: List<Any?>)

    fun write(verb: String, rows: PlanRows): List<Statement> =
        rows.days.map {
            insert(
                verb, "plan_days", "id" to it.id, "title" to it.title, "note" to it.note, "weekday" to it.weekday.value,
                "has_sets" to flag(it.day.hasSets), "counts_for" to it.day.kind.name.lowercase(),
                "updated_at" to it.updatedAtMillis, "deleted" to flag(it.deleted), "synced" to 0,
            )
        } + rows.exercises.map {
            insert(
                verb, "plan_exercises", "id" to it.id, "plan_day" to it.day.name, "position" to it.position, "exercise_id" to it.exerciseId,
                "name" to it.name, "sets" to it.sets, "range_min" to it.min, "range_max" to it.max, "unit" to unit(it.timed),
                "per_side" to it.perSide, "note" to it.note, "taken_out" to flag(it.takenOut),
                "updated_at" to it.updatedAtMillis, "deleted" to flag(it.deleted), "synced" to 0,
            )
        } + rows.items.map {
            insert(
                verb, "plan_items", "id" to it.id, "block" to it.block.name, "position" to it.position, "name" to it.name, "amount" to it.amount,
                "updated_at" to it.updatedAtMillis, "deleted" to flag(it.deleted), "synced" to 0,
            )
        }

    fun unit(timed: Boolean) = if (timed) SECONDS else REPS

    private fun flag(value: Boolean) = if (value) 1 else 0

    private fun insert(verb: String, table: String, vararg values: Pair<String, Any?>) = Statement(
        "$verb INTO $table (${values.joinToString(", ") { it.first }}) VALUES (${values.joinToString(", ") { "?" }})", values.map { it.second },
    )
}
