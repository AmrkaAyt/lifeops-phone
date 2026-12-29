package kz.lifeops.phone

import java.time.LocalDate
import java.time.ZonedDateTime
import java.util.UUID

/** What can be measured, with the range accepted. [whole] kinds take no fraction. */
enum class MeasureKind(val wire: String, val label: String, val unit: String, val range: IntRange, val whole: Boolean = false) {
    WEIGHT("weight_kg", "вес", "кг", 30..250),
    WAIST("waist_cm", "талия", "см", 10..200),
    CHEST("chest_cm", "грудь", "см", 10..200),
    HIPS("hips_cm", "бедра", "см", 10..200),
    BICEPS("biceps_cm", "бицепс", "см", 10..200),
    THIGH("thigh_cm", "бедро", "см", 10..200),
    PULSE("pulse_bpm", "пульс", "уд/мин", 30..230, whole = true),
    FEELING("feeling", "самочувствие", "", 1..5, whole = true);

    /** The one rule for a value, for the bot's line and the app's form alike. */
    fun accepts(value: Double): Boolean =
        value >= range.first && value <= range.last && (!whole || value % 1.0 == 0.0)

    companion object {
        /** The tape, in the order it is shown. */
        val TAPE: List<MeasureKind> = listOf(WAIST, CHEST, HIPS, BICEPS, THIGH)
        /** Before and after a workout, in the order `/m до 72 4` gives them. */
        val WORKOUT: List<MeasureKind> = listOf(PULSE, FEELING)

        fun fromWire(value: String?): MeasureKind? = values().firstOrNull { it.wire == value }
    }
}

enum class MeasureMoment(val wire: String) {
    MORNING("morning"),
    PRE("pre"),
    POST("post"),
    /** The tape, and a scale's weight that is not the morning's. */
    OTHER("other");

    companion object {
        fun fromWire(value: String?): MeasureMoment? = values().firstOrNull { it.wire == value }
    }
}

/**
 * One body measurement, typed by the owner or a weight from Health Connect
 * ([WeightIntake]): a versioned entity like a meal ([updatedAtMillis],
 * [deleted]). Values entered together (one `/m` line, one form) share
 * [measuredAtMillis], which is how an entry is undone whole.
 */
data class BodyMeasurement(
    val id: String,
    val kind: MeasureKind,
    val value: Double,
    val moment: MeasureMoment,
    val measuredAtMillis: Long,
    val localDate: LocalDate,
    val workoutId: String?,
    val updatedAtMillis: Long,
    val deleted: Boolean = false,
    /** Who wrote it: [MANUAL], or the package of the app that wrote it to Health Connect (ADR-0009). */
    val source: String = MANUAL,
    /** The Health Connect record's id; null for a typed value. */
    val sourceKey: String? = null,
    /** The last-modified time of the record version applied; null once the record is gone, and for a typed value. */
    val sourceVersion: Long? = null,
) {
    val manual: Boolean get() = source == MANUAL

    companion object {
        const val MANUAL = "manual"

        fun new(kind: MeasureKind, value: Double, moment: MeasureMoment, at: ZonedDateTime, workoutId: String?): BodyMeasurement {
            val millis = at.toInstant().toEpochMilli()
            return BodyMeasurement(UUID.randomUUID().toString(), kind, value, moment, millis, at.toLocalDate(), workoutId, millis)
        }
    }
}

/** What a `/m` line was read as. */
sealed interface MeasureResult {
    data class Values(val moment: MeasureMoment, val values: List<Pair<MeasureKind, Double>>) : MeasureResult
    /** Nothing to store: an empty line, or a moment with no numbers. */
    object Empty : MeasureResult
    /** A bare number after noon: is it the morning's? */
    data class AskMoment(val number: String) : MeasureResult
    data class OutOfRange(val kind: MeasureKind) : MeasureResult
    /** A name with no number after it. */
    data class NoNumber(val kind: MeasureKind) : MeasureResult
    /** The word (or the number too many) that was not understood. */
    data class Unknown(val word: String) : MeasureResult
}

/**
 * Reads the text after `/m` (spec, "The bot"):
 * `82.4`, `утро 82.4`, `до 72 4`, `после пульс 118`,
 * `обхваты талия 90 грудь 101`. Three numbers before or after a workout are
 * weight, pulse and feeling, as in the first build. All or nothing: a line with one wrong value
 * stores none of it.
 */
object MeasureInput {
    private const val NOON = 12
    private val number = Regex("""\d+(?:[.,]\d+)?""")
    private val workoutNames = mapOf("вес" to MeasureKind.WEIGHT, "пульс" to MeasureKind.PULSE, "самочувствие" to MeasureKind.FEELING)
    private val tapeNames = MeasureKind.TAPE.associateBy { it.label }

    fun parse(input: String, now: ZonedDateTime): MeasureResult {
        val words = input.lowercase().replace('ё', 'е').split(Regex("""\s+""")).map { it.trimEnd(',', ';') }.filter { it.isNotEmpty() }
        val first = words.firstOrNull() ?: return MeasureResult.Empty
        val rest = words.drop(1)
        return when {
            number.matches(first) -> when {
                rest.isNotEmpty() -> MeasureResult.Unknown(rest.first())
                now.hour >= NOON -> MeasureResult.AskMoment(first)
                else -> values(MeasureMoment.MORNING, words, listOf(MeasureKind.WEIGHT), emptyMap())
            }
            first == "утро" -> values(MeasureMoment.MORNING, rest, listOf(MeasureKind.WEIGHT), mapOf("вес" to MeasureKind.WEIGHT))
            first == "до" -> values(MeasureMoment.PRE, rest, workoutPositions(rest), workoutNames)
            first == "после" -> values(MeasureMoment.POST, rest, workoutPositions(rest), workoutNames)
            first == "обхваты" -> values(MeasureMoment.OTHER, rest, emptyList(), tapeNames)
            else -> MeasureResult.Unknown(first)
        }
    }

    /** Pulse and feeling; the weight comes first when a line has a third number and does not name it. */
    private fun workoutPositions(words: List<String>): List<MeasureKind> =
        if (words.count(number::matches) >= 3 && MeasureKind.WEIGHT.label !in words) listOf(MeasureKind.WEIGHT) + MeasureKind.WORKOUT else MeasureKind.WORKOUT

    /** Numbers fill [positions] in order until the first name; a name takes the number after it. */
    private fun values(
        moment: MeasureMoment, words: List<String>, positions: List<MeasureKind>, names: Map<String, MeasureKind>,
    ): MeasureResult {
        val found = linkedMapOf<MeasureKind, Double>()
        var named = false
        var index = 0
        while (index < words.size) {
            val word = words[index++]
            val kind: MeasureKind
            val text: String
            if (number.matches(word)) {
                kind = positions.getOrNull(found.size).takeIf { !named } ?: return MeasureResult.Unknown(word)
                text = word
            } else {
                kind = names[word]?.takeIf { it !in found } ?: return MeasureResult.Unknown(word)
                text = words.getOrNull(index++)?.takeIf(number::matches) ?: return MeasureResult.NoNumber(kind)
                named = true
            }
            val value = text.replace(',', '.').toDouble()
            if (!kind.accepts(value)) return MeasureResult.OutOfRange(kind)
            found[kind] = value
        }
        return if (found.isEmpty()) MeasureResult.Empty else MeasureResult.Values(moment, found.toList())
    }
}
