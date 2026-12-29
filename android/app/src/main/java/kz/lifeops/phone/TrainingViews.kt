package kz.lifeops.phone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs

/** The owner's goals (CONTEXT "goal"); a bar shows the value against one. */
data class TrainingGoals(
    val stepsLower: Int = 5_000,
    val stepsMiddle: Int = 7_000,
    val stepsUpper: Int = 10_000,
    val strengthPerWeek: Int = 4,
    val lightPerWeek: Int = 2,
    val routinesPerWeek: Int = 7,
    val stretchesPerWeek: Int = 7,
    /** Days a week with the lower step goal reached. */
    val stepDaysPerWeek: Int = 7,
) {
    /** Within what makes sense, so a typed goal can not break a bar. */
    fun sane(): TrainingGoals {
        val upper = stepsUpper.coerceIn(1, 100_000)
        val lower = stepsLower.coerceIn(1, upper)
        return TrainingGoals(
            lower, stepsMiddle.coerceIn(lower, upper), upper, strengthPerWeek.coerceIn(1, 7), lightPerWeek.coerceIn(1, 7),
            routinesPerWeek.coerceIn(1, 7), stretchesPerWeek.coerceIn(1, 7), stepDaysPerWeek.coerceIn(1, 7),
        )
    }
}

/** A day's steps. "Not connected" and "no data" are states of their own, never zero. */
sealed interface Steps {
    data class Known(val count: Int) : Steps
    /** Health Connect is not there, or reading steps is not allowed. */
    object NotConnected : Steps
    /** Connected, but nothing has been written for that day. */
    object Unknown : Steps
}

/** Whether a scale's weight can reach the phone. */
enum class WeightAccess { READY, NOT_CONNECTED, /** Connected, but reading the weight is not allowed. */ NOT_ALLOWED }

/** Where steps come from; [PhoneSteps] is the real one, over Health Connect. */
interface StepsSource {
    fun weightAccess(): WeightAccess
    /** Brings today's number, and the scale's weight, up to date; may take a few seconds, never throws. */
    fun refresh() {}
    /** The steps of each day in [from, toInclusive]. */
    fun steps(from: LocalDate, toInclusive: LocalDate): Map<LocalDate, Steps>
}

/** One writer's steps in one hour, as `health_step_hours` keeps them. */
data class StepHour(val writer: String, val hourMillis: Long, val steps: Long)

/**
 * A day's steps from its hours. Two apps counting the same walk are not added
 * up: each hour takes one writer, the one with the most steps. The full node
 * chooses by source priority; which writer is a ring or a watch is known only there.
 */
object StepsDay {
    fun total(hours: List<StepHour>): Int? =
        hours.groupBy { it.hourMillis }.values.sumOf { hour -> hour.maxOf { it.steps } }.toInt().takeIf { hours.isNotEmpty() }
}

/** A value against a goal, with the smaller goals on the way to it as [marks] (steps). */
data class GoalBar(val value: Int, val goal: Int, val marks: List<Int> = emptyList()) {
    val fraction: Float get() = if (goal <= 0) 1f else (value.toFloat() / goal).coerceIn(0f, 1f)

    /** `5 000 ✓ · 7 000 —`; empty without marks. */
    fun marksText(): String = marks.joinToString(" · ") { "${TrainingTexts.group(it)} ${if (value >= it) "✓" else "—"}" }

    /** `▓▓▓▓▓▓░░░░ 6 200 из 10 000 (5 000 ✓ · 7 000 —)`; a cell is filled only when it is reached whole. */
    fun text(): String {
        val filled = if (goal <= 0) CELLS else (value.toLong() * CELLS / goal).toInt().coerceIn(0, CELLS)
        val mark = if (marks.isEmpty()) "" else " (${marksText()})"
        return "▓".repeat(filled) + "░".repeat(CELLS - filled) + " ${TrainingTexts.group(value)} из ${TrainingTexts.group(goal)}$mark"
    }

    companion object {
        const val CELLS = 10
    }
}

/** An exercise with the sets of the workout shown and the last result before it. */
data class ExerciseView(
    val exercise: Exercise,
    val rung: Rung,
    val sets: List<WorkoutSet>,
    val last: List<WorkoutSet>,
    /** «пора усложнять»: there is a next rung and the last two workouts were full. */
    val readyToStepUp: Boolean,
) {
    val nextRung: Rung? get() = exercise.next(rung)
}

/** Sets of a workout whose exercise is not in the programme (any more), under the [name] they were logged with. */
data class LoggedExercise(val name: String, val sets: List<WorkoutSet>)

enum class DueKind(val label: String) {
    MORNING_WEIGHT("вес утром"),
    TAPE("обхваты утром"),
}

data class DueMeasurement(val kind: DueKind, val entered: Boolean)

/**
 * Today as `/train` and the tab show it. [workoutDay] is [planDay] unless a
 * workout of another day is open or done; [workout] is the open
 * workout, or today's last one with sets.
 */
data class DayView(
    val date: LocalDate,
    val planDay: PlanDay,
    val planTitle: String,
    val goals: TrainingGoals,
    val routineDone: Boolean,
    val stretchDone: Boolean,
    val lightDone: Boolean,
    val steps: Steps,
    val workoutDay: PlanDay,
    val workoutTitle: String,
    /** The programme's words for [workoutDay], shown under its title. */
    val note: String?,
    val workout: Workout?,
    val exercises: List<ExerciseView>,
    /** Shown after [exercises]; nothing can be added to them. */
    val outside: List<LoggedExercise>,
    val due: List<DueMeasurement>,
    /** Today's, as [ScaleWeights.morning] chooses it. */
    val morningWeight: BodyMeasurement?,
    val weightAccess: WeightAccess,
    val routine: List<RoutineItem>,
    val stretches: List<RoutineItem>,
    val water: WaterDay,
) {
    val workoutOpen: Boolean get() = workout != null && workout.finishedAtMillis == null
    val workoutDone: Boolean get() = workout?.finishedAtMillis != null

    val routineBar: GoalBar get() = GoalBar(if (routineDone) 1 else 0, 1)
    val stretchBar: GoalBar get() = GoalBar(if (stretchDone) 1 else 0, 1)
    /** Null while the steps are not known: say why instead ([steps]). */
    val stepsBar: GoalBar? get() = (steps as? Steps.Known)?.let { GoalBar(it.count, goals.stepsUpper, listOf(goals.stepsLower, goals.stepsMiddle).distinct()) }
    /** Sets done of sets planned (one more than planned, or one outside the programme, is not another's), the mark of a light day without any, or null on a rest day. */
    val workoutBar: GoalBar? get() = when {
        workoutDay.hasSets -> GoalBar(exercises.sumOf { minOf(it.sets.size, it.exercise.sets) }, exercises.sumOf { it.exercise.sets })
        workoutDay.isMarkedLight -> GoalBar(if (lightDone) 1 else 0, 1)
        else -> null
    }
}

data class WeekDay(val date: LocalDate, val planDay: PlanDay, val title: String, val done: Boolean, val routineDone: Boolean, val stretchDone: Boolean, val steps: Steps)

/** A week, Monday to Sunday, against its goals. */
data class WeekView(
    val from: LocalDate,
    val to: LocalDate,
    val goals: TrainingGoals,
    val strength: Int,
    val light: Int,
    val routines: Int,
    val stretches: Int,
    /** Days with the lower step goal reached; null when no day's steps are known. */
    val stepDays: Int?,
    val stepsConnected: Boolean,
    val tapeUsed: Boolean,
    val days: List<WeekDay>,
    /** Days with the goal of glasses reached. */
    val waterDays: Int,
) {
    val strengthBar: GoalBar get() = GoalBar(strength, goals.strengthPerWeek)
    val lightBar: GoalBar get() = GoalBar(light, goals.lightPerWeek)
    val routinesBar: GoalBar get() = GoalBar(routines, goals.routinesPerWeek)
    val stretchesBar: GoalBar get() = GoalBar(stretches, goals.stretchesPerWeek)
    val stepDaysBar: GoalBar? get() = stepDays?.let { GoalBar(it, goals.stepDaysPerWeek) }
    val waterBar: GoalBar get() = GoalBar(waterDays, days.size)
}

/** The latest value of a tape kind and the one nearest to four weeks ago; [earlier] is null when there is none. */
data class TapeTrend(val kind: MeasureKind, val latest: BodyMeasurement, val earlier: BodyMeasurement?) {
    val change: Double? get() = earlier?.let { latest.value - it.value }
}

/** The morning weight today and its average this week and last (null without a value), and the tape kinds that were measured. */
data class MeasurementTrends(val weightToday: BodyMeasurement?, val weightThisWeek: Double?, val weightLastWeek: Double?, val tape: List<TapeTrend>)

/** The figures behind the bot's bars and the tab's, from rows already read. Pure. */
object TrainingViews {
    /** How far back a tape value is looked for. */
    const val TREND_DAYS = 365L
    private const val TAPE_WEEKS = 4L

    fun monday(date: LocalDate): LocalDate = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /**
     * What to measure today: the morning weight, and the tape until it was used
     * once this week. [week] is the week's measurements so far.
     */
    fun due(date: LocalDate, week: List<BodyMeasurement>): List<DueMeasurement> {
        val tape = week.filter { it.kind in MeasureKind.TAPE }
        return buildList {
            add(DueMeasurement(DueKind.MORNING_WEIGHT, ScaleWeights.morning(week.filter { it.localDate == date }) != null))
            if (tape.all { it.localDate == date }) add(DueMeasurement(DueKind.TAPE, tape.isNotEmpty()))
        }
    }

    /**
     * The week that holds [date]. A workout of a day with sets counts when it is
     * finished and has a set; two of one plan day on one date count once.
     * Rows outside the week are left out.
     */
    fun week(
        date: LocalDate, goals: TrainingGoals, logs: List<WorkoutLog>, measurements: List<BodyMeasurement>, steps: Map<LocalDate, Steps>,
        programme: Programme = TrainingPlan, waterDays: Int = 0,
    ): WeekView {
        val from = monday(date)
        val to = from.plusDays(6)
        val done = logs.filter { log ->
            log.workout.localDate in from..to && log.workout.finishedAtMillis != null &&
                (!log.workout.planDay.hasSets || log.sets.isNotEmpty())
        }.map { it.workout.localDate to it.workout.planDay }.distinct()
        fun count(kind: PlanDayKind) = done.count { it.second.kind == kind }
        val days = (0L..6L).map { from.plusDays(it) }.map { day ->
            val planDay = programme.planDay(day)
            WeekDay(
                date = day,
                planDay = planDay,
                title = programme.title(planDay),
                done = done.any { it.first == day && it.second.kind == planDay.kind },
                routineDone = (day to PlanDay.M) in done,
                stretchDone = (day to PlanDay.S) in done,
                steps = steps[day] ?: Steps.Unknown,
            )
        }
        val known = days.mapNotNull { (it.steps as? Steps.Known)?.count }
        return WeekView(
            from = from, to = to, goals = goals,
            strength = count(PlanDayKind.STRENGTH),
            light = count(PlanDayKind.LIGHT),
            routines = count(PlanDayKind.ROUTINE),
            stretches = count(PlanDayKind.STRETCH),
            stepDays = known.takeIf { it.isNotEmpty() }?.count { it >= goals.stepsLower },
            stepsConnected = days.none { it.steps == Steps.NotConnected },
            tapeUsed = measurements.any { it.kind in MeasureKind.TAPE && it.localDate in from..to },
            days = days,
            waterDays = waterDays,
        )
    }

    /** One value a day counts: the scale's for a morning weight, else the latest entered, so entering it again corrects it. */
    fun trends(date: LocalDate, measurements: List<BodyMeasurement>): MeasurementTrends {
        val monday = monday(date)
        val mornings = measurements.groupBy { it.localDate }.values.mapNotNull(ScaleWeights::morning)
        fun average(from: LocalDate) = mornings.filter { it.localDate in from..from.plusDays(6) }.map { it.value }.takeIf { it.isNotEmpty() }?.average()
        val target = date.minusWeeks(TAPE_WEEKS)
        val tape = MeasureKind.TAPE.mapNotNull { kind ->
            val values = daily(measurements.filter { it.kind == kind })
            val latest = values.lastOrNull() ?: return@mapNotNull null
            TapeTrend(kind, latest, values.dropLast(1).minByOrNull { abs(ChronoUnit.DAYS.between(target, it.localDate)) })
        }
        return MeasurementTrends(mornings.firstOrNull { it.localDate == date }, average(monday), average(monday.minusWeeks(1)), tape)
    }

    private fun daily(items: List<BodyMeasurement>): List<BodyMeasurement> =
        items.groupBy { it.localDate }.values.map { day -> day.maxByOrNull { it.measuredAtMillis }!! }.sortedBy { it.localDate }
}
