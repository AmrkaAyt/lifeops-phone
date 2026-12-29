package kz.lifeops.phone

import java.time.DayOfWeek
import java.time.LocalDate

/** What a plan day counts for in the week's goals. */
enum class PlanDayKind { STRENGTH, LIGHT, REST, ROUTINE, STRETCH }

/**
 * A day of a programme; [name] is what the tables store, so no name is ever
 * removed: [L1] is in no week now and stays for the rows that have it. [M] is
 * the morning routine and [S] the stretch block, both done on every day.
 * [title] is the built-in one; the one to show is [Programme.title].
 */
enum class PlanDay(val title: String, val kind: PlanDayKind, /** Logged set by set. */ val hasSets: Boolean = false) {
    A1("Верх тела", PlanDayKind.STRENGTH, hasSets = true),
    B1("Ноги и ягодицы", PlanDayKind.STRENGTH, hasSets = true),
    C1("Кор и стабилизация позвоночника", PlanDayKind.LIGHT, hasSets = true),
    L1("Лёгкий день", PlanDayKind.LIGHT),
    A2("Верх тела", PlanDayKind.STRENGTH, hasSets = true),
    B2("Ноги и выносливость", PlanDayKind.STRENGTH, hasSets = true),
    L2("Лёгкий день", PlanDayKind.LIGHT),
    R("Отдых", PlanDayKind.REST),
    M("Утренняя разминка", PlanDayKind.ROUTINE),
    S("Растяжка", PlanDayKind.STRETCH);

    /** A light day with nothing to log: one press marks it done. */
    val isMarkedLight: Boolean get() = kind == PlanDayKind.LIGHT && !hasSets

    companion object {
        fun fromWire(value: String?): PlanDay? = values().firstOrNull { it.name == value }
    }
}

/** One variant of an exercise; a ladder has exactly one [start]. The label is empty when it is the only one. */
data class Rung(val label: String, val start: Boolean)

/**
 * One exercise of a plan day. The same exercise on two days has one [id], so
 * its history is one line and its rung is shared; the amount is each day's own.
 * [amount] is the plan as written, "3 × 8–12"; a set is [min]..[max]
 * repetitions, or seconds when [timed]. [ladder] runs from easier to harder.
 */
data class Exercise(
    val id: String,
    val day: PlanDay,
    val name: String,
    val amount: String,
    val sets: Int,
    val min: Int,
    val max: Int,
    val timed: Boolean,
    /** "на ногу", "на сторону"; null when the amount is for the whole set. */
    val perSide: String?,
    val ladder: List<Rung>,
    /** A few words shown with the exercise. */
    val note: String? = null,
) {
    /** With a single rung there is nothing to choose, name or step up to. */
    val hasLadder: Boolean get() = ladder.size > 1

    val startRung: Rung get() = ladder.first { it.start }

    /** The rung to show: the owner's [chosen] label when the ladder has it, else the starting one. */
    fun rung(chosen: String?): Rung = ladder.firstOrNull { it.label == chosen } ?: startRung

    /** The next harder rung; null at the top. */
    fun next(rung: Rung): Rung? = ladder.getOrNull(ladder.indexOf(rung) + 1)

    companion object {
        /** "3 × 30–45 с на сторону" */
        private val AMOUNT = Regex("""(\d+) × (\d+)(?:–(\d+))?( с)?(?: (на \S+))?""")
        private const val START = " (старт)"

        /** Reads the spec's notation: the amount, and a ladder as "с колен → классические (старт) → с паузой". */
        fun of(day: PlanDay, id: String, name: String, amount: String, note: String? = null, ladder: String? = null): Exercise {
            val match = requireNotNull(AMOUNT.matchEntire(amount)) { amount }
            val min = match.groupValues[2].toInt()
            return Exercise(
                id = id, day = day, name = name, amount = amount,
                sets = match.groupValues[1].toInt(),
                min = min,
                max = match.groupValues[3].toIntOrNull() ?: min,
                timed = match.groupValues[4].isNotEmpty(),
                perSide = match.groupValues[5].takeIf { it.isNotEmpty() },
                ladder = ladder?.split(" → ")?.map { Rung(it.removeSuffix(START), it.endsWith(START)) } ?: listOf(Rung("", start = true)),
                note = note,
            )
        }
    }
}

/** One line of the morning routine or the stretch block; each is logged only as a whole. */
data class RoutineItem(val id: String, val name: String, val amount: String)

/** A week of plan days and the exercises of those with sets. [StoredProgramme] is the one in use; [TrainingPlan] is built in and fills its rows. */
interface Programme {
    val week: Map<DayOfWeek, PlanDay>

    /** Every exercise of every day, in order; one done on two days is there twice, with one id. */
    val allExercises: List<Exercise>

    /** The morning routine and the stretch block, in order. */
    val routine: List<RoutineItem> get() = TrainingPlan.ROUTINE
    val stretches: List<RoutineItem> get() = TrainingPlan.STRETCHES

    /** What the day is called; the owner may rename it. */
    fun title(day: PlanDay): String = day.title

    /** A few words shown under the day's title; null for most days. */
    fun note(day: PlanDay): String? = null

    fun planDay(date: LocalDate): PlanDay = week.getValue(date.dayOfWeek)

    /** The week's days with sets to log, in order. */
    fun daysWithSets(): List<PlanDay> = week.toSortedMap().values.filter { it.hasSets }.distinct()

    /** A day's exercises in order; empty for a day without sets. */
    fun exercises(day: PlanDay): List<Exercise> = allExercises.filter { it.day == day }

    fun exercise(day: PlanDay, id: String): Exercise? = allExercises.firstOrNull { it.day == day && it.id == id }

    /**
     * "Пора усложнять": every planned set of [exercise] reached the top of its
     * range in the last two finished workouts of its plan day. Workouts of
     * other days, open ones and ones with no sets at all are passed over; a
     * workout that skipped the exercise is not. With [rung] given, only sets
     * done on that rung count, so a step up starts the count again. It only
     * reports: the owner chooses the rung.
     */
    fun progression(history: List<WorkoutLog>, exercise: Exercise, rung: Rung? = null): Boolean {
        val lastTwo = history
            .filter { it.workout.planDay == exercise.day && it.workout.finishedAtMillis != null && it.sets.isNotEmpty() }
            .sortedByDescending { it.workout.startedAtMillis }
            .take(2)
        return lastTwo.size == 2 && lastTwo.all { log ->
            val sets = log.sets.filter { it.exerciseId == exercise.id }
            sets.size >= exercise.sets && sets.all { it.value >= exercise.max && (rung == null || it.rung == rung.label) }
        }
    }
}

/**
 * The owner's programme `home-v3` (.scratch/training/spec.md, "The plan"):
 * body weight and a resistance band, at home. Built in, and it has no ladders.
 * The owner's rows are filled from it once and restored from it at his word
 * ([PlanRows.builtIn]); a change here never reaches rows that exist. An id's
 * prefix is the day the exercise first came with, no more.
 */
object TrainingPlan : Programme {
    const val PROGRAMME = "home-v3"
    const val REST_BETWEEN_SETS = "60–90 с"
    const val ROUTINE_LENGTH = "около 6 минут"
    const val STRETCH_WHEN = "днём или вечером, не сразу после пробуждения"
    private const val UPPER_BODY_NOTE = "Резинку подбирать так, чтобы в конце подхода оставалось 2–3 повторения в запасе"

    /** What a light day without sets is made of. */
    val LIGHT_DAY: List<String> = listOf(
        "прогулка до верхней цели по шагам, часть пути быстрым шагом",
        "блок растяжки",
    )

    override val week: Map<DayOfWeek, PlanDay> = mapOf(
        DayOfWeek.MONDAY to PlanDay.A1,
        DayOfWeek.TUESDAY to PlanDay.B1,
        DayOfWeek.WEDNESDAY to PlanDay.C1,
        DayOfWeek.THURSDAY to PlanDay.A2,
        DayOfWeek.FRIDAY to PlanDay.B2,
        DayOfWeek.SATURDAY to PlanDay.L2,
        DayOfWeek.SUNDAY to PlanDay.R,
    )

    override fun note(day: PlanDay): String? = UPPER_BODY_NOTE.takeIf { day == PlanDay.A1 || day == PlanDay.A2 }

    /** The morning routine, in order, one pass. */
    val ROUTINE: List<RoutineItem> = listOf(
        RoutineItem("m_neck", "Повороты и наклоны головы: медленно, в удобной амплитуде, без кругов", "30 с"),
        RoutineItem("m_shoulder_circles", "Круги плечами", "10 вперёд, 10 назад"),
        RoutineItem("m_cat_cow", "Кошка-корова, малая амплитуда", "10"),
        RoutineItem("m_thoracic_turn", "Повороты грудного отдела на четвереньках", "8 на сторону"),
        RoutineItem("m_hip_circles", "Круги тазом", "10 в каждую сторону"),
        RoutineItem("m_back_lunge", "Выпад назад без поворота корпуса, неглубокий", "5 на сторону"),
        RoutineItem("m_ankle_circles", "Круги голеностопом в удобной амплитуде", "10 на ногу"),
    )

    /** The stretch block, once a day ([STRETCH_WHEN]). */
    val STRETCHES: List<RoutineItem> = listOf(
        RoutineItem("s_hip_flexor", "Растяжка сгибателей бедра в выпаде", "2 × 30 с на сторону"),
        RoutineItem("s_calf", "Растяжка икр у стены, в удобной амплитуде", "2 × 30 с на ногу"),
        RoutineItem("s_chest", "Растяжка груди в дверном проёме", "2 × 30 с"),
    )

    override val allExercises: List<Exercise> = listOf(
        Exercise.of(PlanDay.A1, "a1_push_up", "Отжимания", "4 × 10", note = "плавно, без рывков"),
        Exercise.of(PlanDay.A1, "a1_triceps_extension", "Разгибание рук на трицепс сидя с опорой", "5 × 10"),
        Exercise.of(PlanDay.A1, "a1_band_row", "Тяга резинки сидя", "5 × 10", note = "с прямой спиной"),
        Exercise.of(PlanDay.A1, "a1_lateral_raise", "Махи руками в стороны", "3 × 12"),

        Exercise.of(PlanDay.B1, "b1_squat", "Приседания без веса", "5 × 20–30", note = "объём специально не наращивать"),
        Exercise.of(PlanDay.B1, "b1_glute_bridge", "Ягодичный мостик", "5 × 10"),
        Exercise.of(PlanDay.B1, "b1_side_leg_raise", "Отведение ног лёжа на боку", "2 × 15"),
        Exercise.of(PlanDay.B1, "b1_band_leg_extension", "Разгибание ног с резинкой", "5 × 10"),
        Exercise.of(PlanDay.B1, "b1_band_leg_curl", "Сгибание ног с резинкой", "3 × 15"),
        Exercise.of(PlanDay.B1, "b1_calf_raise", "Подъём на носки", "3 × 20"),

        Exercise.of(PlanDay.C1, "b1_side_plank", "Боковая планка с колен", "3 × 15–30 с на сторону"),
        Exercise.of(PlanDay.C1, "c1_bird_dog", "Птица-собака", "3 × 8 на сторону"),
        Exercise.of(PlanDay.C1, "b1_dead_bug", "Мёртвый жук", "3 × 8–10 на сторону"),
        Exercise.of(PlanDay.C1, "a1_plank", "Планка", "4 × 30 с"),
        Exercise.of(PlanDay.C1, "c1_abs_hold", "Статическое напряжение мышц живота лёжа", "3 × 20 с", note = "без задержки дыхания"),

        Exercise.of(PlanDay.A2, "a1_push_up", "Отжимания", "4 × 10", note = "плавно, без рывков"),
        Exercise.of(PlanDay.A2, "a1_band_row", "Тяга резинки сидя", "5 × 10", note = "с прямой спиной"),
        Exercise.of(PlanDay.A2, "a1_band_curl", "Сгибание рук на бицепс", "4 × 15"),
        Exercise.of(PlanDay.A2, "a2_seated_lateral_raise", "Махи руками в стороны сидя", "3 × 15"),
        Exercise.of(PlanDay.A2, "a1_band_pull_apart", "Разведение резинки перед собой", "3 × 15"),

        Exercise.of(PlanDay.B2, "b1_squat", "Приседания без веса", "4 × 20", note = "объём специально не наращивать"),
        Exercise.of(PlanDay.B2, "b1_glute_bridge", "Ягодичный мостик", "4 × 15"),
        Exercise.of(PlanDay.B2, "b1_side_leg_raise", "Отведение ног лёжа на боку", "3 × 15"),
        Exercise.of(PlanDay.B2, "b1_band_leg_curl", "Сгибание ног с резинкой", "3 × 15"),
        Exercise.of(PlanDay.B2, "b1_calf_raise", "Подъём на носки", "4 × 20"),
    )
}
