package kz.lifeops.phone

/** An exercise that can be asked about: the name to show, and whether the programme still has it. */
data class ExerciseRef(val id: String, val name: String, val inProgramme: Boolean)

/**
 * One workout's sets of an exercise. [plan] is what the programme asks for on
 * that plan day now, null when it no longer has the exercise there; [planThen]
 * is what it asked for when the sets were done.
 */
data class ExerciseWorkout(val workout: Workout, val sets: List<WorkoutSet>, val plan: Exercise?) {
    val open: Boolean get() = workout.finishedAtMillis == null
    val total: Int get() = sets.sumOf { it.value }
    /** Repetitions and seconds in one workout: the plan's unit was changed in the middle of it. */
    val mixed: Boolean get() = sets.map { it.seconds != null }.distinct().size > 1
    /** More than one when the plan was edited during the workout; empty for sets saved before 0.12.0. */
    val planThen: List<SetPlan> get() = sets.mapNotNull { it.plan }.distinct()
}

/** Every workout with sets of one exercise, latest first, on whichever plan day it was done. */
data class ExerciseHistory(val exercise: ExerciseRef, /** The programme's plan for it now, one for each day that has it. */ val plans: List<Exercise>, val workouts: List<ExerciseWorkout>) {
    /** What it is counted in now; workouts logged in the other unit are listed but not charted. */
    val timed: Boolean = workouts.firstOrNull()?.sets?.any { it.seconds != null } ?: plans.any { it.timed }

    private fun comparable(set: WorkoutSet) = (set.seconds != null) == timed

    /** The set with the most, the earliest of equals; the workout it was in comes with it. */
    val best: Pair<Workout, WorkoutSet>? = workouts.reversed()
        .flatMap { entry -> entry.sets.filter(::comparable).map { entry.workout to it } }
        .maxByOrNull { it.second.value }

    /** The total of each workout, oldest first. One still going on is left out: its total is not its own yet. */
    val totals: List<ChartPoint> = workouts.reversed()
        .filter { entry -> !entry.open && entry.sets.all(::comparable) }
        .map { ChartPoint(it.workout.localDate, it.total.toDouble()) }
}

/** Finds an exercise by a part of its name, for `/progress <часть названия>`. */
object ExerciseSearch {
    /**
     * The exercises whose name has [part] in it. A name given whole is that
     * exercise alone, though longer names contain it. Of several with one name
     * the first is taken: the programme's own come first in [among].
     */
    fun find(part: String, among: List<ExerciseRef>): List<ExerciseRef> {
        val wanted = normal(part)
        if (wanted.isEmpty()) return emptyList()
        val named = among.distinctBy { normal(it.name) }
        return named.filter { normal(it.name) == wanted }.ifEmpty { named.filter { wanted in normal(it.name) } }
    }

    internal fun normal(text: String) = text.lowercase().replace('ё', 'е').trim().replace(Regex("""\s+"""), " ")
}
