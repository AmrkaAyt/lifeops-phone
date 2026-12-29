package kz.lifeops.phone

import java.util.UUID

/** An exercise as the form gives it; a number that was not typed as one is 0 and so out of its limit. */
data class ExerciseDraft(
    val name: String, val sets: Int, val min: Int, val max: Int, val timed: Boolean, val perSide: String? = null, val note: String? = null,
) {
    companion object {
        /** With [to] left empty the range is one number. */
        fun typed(name: String, sets: String, from: String, to: String, timed: Boolean, perSide: String?, note: String): ExerciseDraft {
            fun number(text: String) = text.trim().toIntOrNull() ?: 0
            return ExerciseDraft(name, number(sets), number(from), number(to.ifBlank { from }), timed, perSide, note)
        }
    }
}

/** What an edit of the plan may hold; a refusal names the limit. */
object PlanLimits {
    val SETS = 1..10
    val REPS = 1..200
    val SECONDS = 5..600
    const val NAME = 60
    const val NOTE = 120
    /** An item of the routine or the stretch block says how it is done, so it may be longer than a name. */
    const val ITEM = 120
    const val ITEM_AMOUNT = 60

    const val PER_SIDE = "на сторону"

    /** One line, no spaces around or doubled. */
    fun clean(text: String): String = text.trim().replace(Regex("""\s+"""), " ")
}

/**
 * The owner's edits of his programme, for the tab's «План» card only. Each
 * returns why it was refused, or null when it was stored; an edit is stored
 * whole and [StoredProgramme] shows it at once. No workout, set or measurement
 * is ever touched here. It writes the database: call it off the main thread.
 */
class PlanEditor(
    private val store: PlanStore,
    /** Exercises done once that no day has now ([Training.earlierExercises]): one added again keeps its history. */
    private val earlier: () -> List<ExerciseRef>,
    private val nowMillis: () -> Long,
) {
    private class Refusal(message: String) : Exception(message)

    private fun refuse(why: String): Nothing = throw Refusal(why)

    /** [change] gives the rows it changes; the ones that come out as they were are not written. */
    private fun edit(change: (PlanRows) -> PlanRows): String? = synchronized(Training.LOCK) {
        val rows = store.planRows()
        try {
            val changed = change(rows).changedFrom(rows, nowMillis())
            if (!changed.isEmpty) store.savePlanRows(changed)
            null
        } catch (refusal: Refusal) {
            refusal.message
        }
    }

    // --- exercises ---------------------------------------------------------------

    /** The name is the exercise's own, so it changes on every day that has it; the rest is this day's. */
    fun changeExercise(day: PlanDay, exerciseId: String, draft: ExerciseDraft): String? = edit { rows ->
        val row = rows.exercise(day, exerciseId)
        val changed = checked(row, draft)
        rows.live().firstOrNull { it.exerciseId != exerciseId && same(it.name, changed.name) }?.let {
            refuse("Упражнение «${it.name}» в плане уже есть. Чтобы делать его в этот день, добавьте его, а это уберите")
        }
        val elsewhere = rows.live().filter { it.exerciseId == exerciseId && it.day != day }.map { it.copy(name = changed.name) }
        PlanRows(exercises = elsewhere + changed)
    }

    /**
     * Adds an exercise at the end of a day. One named like an exercise the plan
     * has, or once had with sets logged, is that exercise: the same id and one history.
     */
    fun addExercise(day: PlanDay, draft: ExerciseDraft): String? = edit { rows ->
        if (!day.hasSets) refuse("В этом дне нет упражнений с подходами")
        val inPlan = rows.live()
        val known = inPlan.firstOrNull { same(it.name, draft.name) }?.let { it.exerciseId to it.name }
            ?: earlier().firstOrNull { ref -> same(ref.name, draft.name) && inPlan.none { it.exerciseId == ref.id } }?.let { it.id to it.name }
        val here = known?.let { (id, _) -> inPlan.firstOrNull { it.day == day && it.exerciseId == id } }
        if (here != null && !here.takenOut) refuse("«${here.name}» в этом дне уже есть")
        val position = (rows.exercisesOf(day).maxOfOrNull { it.position } ?: 0) + 1
        val blank = PlanExerciseRow(day, known?.first ?: newId("n", rows), position, "", 1, 1, 1, timed = false, perSide = null, note = null, updatedAtMillis = 0)
        PlanRows(exercises = listOf(checked(blank, draft).let { if (known == null) it else it.copy(name = known.second) }))
    }

    /** One place up or down among the exercises that are in the day; nothing at the edge. */
    fun moveExercise(day: PlanDay, exerciseId: String, up: Boolean): String? = edit { rows ->
        val row = rows.exercise(day, exerciseId)
        val other = neighbour(rows.exercisesOf(day).filter { !it.takenOut || it == row }, row, up) ?: return@edit PlanRows()
        PlanRows(exercises = listOf(row.copy(position = other.position), other.copy(position = row.position)))
    }

    fun takeOut(day: PlanDay, exerciseId: String): String? = edit { rows ->
        val row = rows.exercise(day, exerciseId)
        if (rows.exercisesOf(day).none { !it.takenOut && it != row }) refuse("В дне должно остаться хотя бы одно упражнение")
        PlanRows(exercises = listOf(row.copy(takenOut = true)))
    }

    fun putBack(day: PlanDay, exerciseId: String): String? = edit { rows -> PlanRows(exercises = listOf(rows.exercise(day, exerciseId).copy(takenOut = false))) }

    // --- days --------------------------------------------------------------------

    fun changeDay(day: PlanDay, title: String, note: String): String? = edit { rows ->
        PlanRows(days = listOf(rows.day(day).copy(title = name(title), note = note(note))))
    }

    /** The two days take each other's weekday, so every weekday keeps exactly one. */
    fun swapDays(day: PlanDay, other: PlanDay): String? = edit { rows ->
        val one = rows.day(day)
        val two = rows.day(other)
        if (day == other) PlanRows() else PlanRows(days = listOf(one.copy(weekday = two.weekday), two.copy(weekday = one.weekday)))
    }

    // --- the routine and the stretch block -------------------------------------------

    fun changeItem(id: String, name: String, amount: String): String? = edit { rows ->
        PlanRows(items = listOf(rows.item(id).copy(name = itemName(name), amount = itemAmount(amount))))
    }

    fun addItem(block: PlanDay, name: String, amount: String): String? = edit { rows ->
        require(block == PlanDay.M || block == PlanDay.S) { "no items in ${block.name}" }
        val position = (rows.itemsOf(block).maxOfOrNull { it.position } ?: 0) + 1
        PlanRows(items = listOf(PlanItemRow(newId("i", rows), block, position, itemName(name), itemAmount(amount), 0)))
    }

    fun moveItem(id: String, up: Boolean): String? = edit { rows ->
        val item = rows.item(id)
        val other = neighbour(rows.itemsOf(item.block), item, up) ?: return@edit PlanRows()
        PlanRows(items = listOf(item.copy(position = other.position), other.copy(position = item.position)))
    }

    fun removeItem(id: String): String? = edit { rows ->
        val item = rows.item(id)
        if (rows.itemsOf(item.block).size == 1) refuse("Должен остаться хотя бы один пункт")
        PlanRows(items = listOf(item.copy(deleted = true)))
    }

    // --- the built-in programme --------------------------------------------------------

    /** The rows are again the built-in programme of this build; what the owner added is deleted from the plan. */
    fun restoreBuiltIn(): String? = edit { rows ->
        val own = PlanRows.builtIn(0)
        val exercises = own.exercises.mapTo(mutableSetOf()) { it.id }
        val items = own.items.mapTo(mutableSetOf()) { it.id }
        PlanRows(
            own.days,
            own.exercises + rows.exercises.filter { it.id !in exercises }.map { it.copy(deleted = true) },
            own.items + rows.items.filter { it.id !in items }.map { it.copy(deleted = true) },
        )
    }

    // --- checks and helpers ---------------------------------------------------------------

    private fun checked(row: PlanExerciseRow, draft: ExerciseDraft): PlanExerciseRow {
        val name = name(draft.name)
        if (draft.sets !in PlanLimits.SETS) refuse("Подходов может быть от ${PlanLimits.SETS.first} до ${PlanLimits.SETS.last}")
        val limit = if (draft.timed) PlanLimits.SECONDS else PlanLimits.REPS
        if (draft.min !in limit || draft.max !in limit) {
            refuse("${if (draft.timed) "Секунд" else "Повторений"} в подходе может быть от ${limit.first} до ${limit.last}")
        }
        if (draft.min > draft.max) refuse("«От» не может быть больше, чем «до»")
        return row.copy(name = name, sets = draft.sets, min = draft.min, max = draft.max, timed = draft.timed, perSide = draft.perSide, note = note(draft.note.orEmpty()))
    }

    private fun name(text: String): String = PlanLimits.clean(text).also {
        if (it.length !in 1..PlanLimits.NAME) refuse("Название — от 1 до ${PlanLimits.NAME} символов")
    }

    private fun note(text: String): String? = PlanLimits.clean(text).also {
        if (it.length > PlanLimits.NOTE) refuse("Примечание — до ${PlanLimits.NOTE} символов")
    }.ifEmpty { null }

    private fun itemName(text: String): String = PlanLimits.clean(text).also {
        if (it.length !in 1..PlanLimits.ITEM) refuse("Пункт — от 1 до ${PlanLimits.ITEM} символов")
    }

    private fun itemAmount(text: String): String = PlanLimits.clean(text).also {
        if (it.length > PlanLimits.ITEM_AMOUNT) refuse("Сколько — до ${PlanLimits.ITEM_AMOUNT} символов")
    }

    private fun PlanRows.live() = exercises.filter { !it.deleted }

    private fun PlanRows.day(day: PlanDay) = days.firstOrNull { it.day == day && !it.deleted } ?: refuse(GONE)

    private fun PlanRows.exercise(day: PlanDay, id: String) = live().firstOrNull { it.day == day && it.exerciseId == id } ?: refuse(GONE)

    private fun PlanRows.item(id: String) = items.firstOrNull { it.id == id && !it.deleted } ?: refuse(GONE)

    private fun same(one: String, two: String) = ExerciseSearch.normal(one) == ExerciseSearch.normal(two)

    private fun <T> neighbour(ordered: List<T>, item: T, up: Boolean): T? = ordered.getOrNull(ordered.indexOf(item) + if (up) -1 else 1)

    /** Short, because an exercise's id goes into the bot's buttons. */
    private fun newId(prefix: String, rows: PlanRows): String =
        generateSequence { "${prefix}_${UUID.randomUUID().toString().take(8)}" }
            .first { id -> rows.exercises.none { it.exerciseId == id } && rows.items.none { it.id == id } }

    private companion object {
        const val GONE = "Этого в плане больше нет"
    }
}
