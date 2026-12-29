package kz.lifeops.phone

/** What the fields of a measurement form hold. */
sealed interface FormResult {
    data class Values(val values: List<Pair<MeasureKind, Double>>) : FormResult
    /** Every field is empty. */
    object Empty : FormResult
    /** Not a number, or out of the kind's range. */
    data class Wrong(val kind: MeasureKind) : FormResult
}

/** The rules behind the tab's steppers and fields. Pure. */
object TrainingForm {
    private const val SECONDS_STEP = 5
    private val number = Regex("""\d+(?:[.,]\d+)?""")

    /** Where the next set's stepper starts: the set before it, else the last result on this rung, else the plan's lowest. A set in the other unit, logged before the plan changed, says nothing. */
    fun suggested(item: ExerciseView): Int {
        fun WorkoutSet.fits() = (seconds != null) == item.exercise.timed
        return item.sets.lastOrNull()?.takeIf { it.fits() }?.value
            ?: item.last.firstOrNull()?.takeIf { it.rung == item.rung.label && it.fits() }?.value
            ?: item.exercise.min
    }

    /** One press of the stepper: a repetition, or to the next five seconds. */
    fun step(value: Int, timed: Boolean, up: Boolean): Int {
        val next = when {
            !timed -> if (up) value + 1 else value - 1
            up -> (value / SECONDS_STEP + 1) * SECONDS_STEP
            else -> (value - 1) / SECONDS_STEP * SECONDS_STEP
        }
        return next.coerceIn(if (timed) SECONDS_STEP else 1, Training.MAX_VALUE)
    }

    /** One typed value; null when it can not be stored. */
    fun value(kind: MeasureKind, text: String): Double? =
        text.trim().takeIf(number::matches)?.replace(',', '.')?.toDouble()?.takeIf(kind::accepts)

    /** The fields left empty are not entered; one wrong value stores none, as with `/m`. */
    fun read(fields: List<Pair<MeasureKind, String>>): FormResult {
        val filled = fields.filter { it.second.isNotBlank() }
        if (filled.isEmpty()) return FormResult.Empty
        return FormResult.Values(filled.map { (kind, text) -> kind to (value(kind, text) ?: return FormResult.Wrong(kind)) })
    }

    /** The eight goals as typed, in the order of [TrainingGoals]; null when one is no number or makes no sense. */
    fun goals(texts: List<String>): TrainingGoals? {
        val n = texts.map { it.trim().toIntOrNull() ?: return null }
        if (n.size != 8) return null
        return TrainingGoals(n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7]).takeIf { it == it.sane() }
    }

    /** The glass, the glasses a day and the hours as typed; null when one is no number or out of its range. [now] keeps the switch. */
    fun water(texts: List<String>, now: WaterSettings): WaterSettings? {
        val n = texts.map { it.trim().toIntOrNull() ?: return null }
        if (n.size != 3) return null
        return now.copy(glassMl = n[0], glassesPerDay = n[1], longAgoHours = n[2]).takeIf { it == it.sane() }
    }
}
