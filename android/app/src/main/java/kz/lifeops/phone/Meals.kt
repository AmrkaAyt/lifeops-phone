package kz.lifeops.phone

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * A meal's kind (CONTEXT "Meal"): set from the time eaten, changeable by the
 * owner. [wire] is what sync sends; the full node's empty kind means "from
 * the time" and is read with [at].
 */
enum class MealKind(val wire: String, val label: String) {
    BREAKFAST("breakfast", "завтрак"),
    LUNCH("lunch", "обед"),
    DINNER("dinner", "ужин"),
    SNACK("snack", "перекус");

    companion object {
        /**
         * The kind for a local time: 04:00–10:59 завтрак, 11:00–15:59 обед,
         * 18:00–21:59 ужин; between them and at night перекус.
         */
        fun at(time: LocalTime): MealKind = when (time.hour) {
            in 4..10 -> BREAKFAST
            in 11..15 -> LUNCH
            in 18..21 -> DINNER
            else -> SNACK
        }

        fun at(millis: Long, zone: ZoneId): MealKind = at(Instant.ofEpochMilli(millis).atZone(zone).toLocalTime())

        fun fromWire(value: String?): MealKind? = values().firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

/**
 * A meal (stage 6): text (may be empty: «Поел», added later), the time eaten
 * and its kind. A versioned entity synced both ways (ADR-0002): an edit on
 * either node wins by [updatedAtMillis]. [deleted] is a state so removal syncs.
 */
data class Meal(
    val id: String,
    val description: String,
    val eatenAtMillis: Long,
    val kind: MealKind,
    val loggedAtMillis: Long,
    val updatedAtMillis: Long,
    val deleted: Boolean = false,
) {
    companion object {
        const val MAX_TEXT = 2000

        /** A new meal eaten at [eatenAtMillis]; the kind follows the time unless given. */
        fun new(text: String, eatenAtMillis: Long, zone: ZoneId, nowMillis: Long, kind: MealKind? = null) = Meal(
            id = "meal-" + UUID.randomUUID(),
            description = text.trim().take(MAX_TEXT),
            eatenAtMillis = eatenAtMillis,
            kind = kind ?: MealKind.at(eatenAtMillis, zone),
            loggedAtMillis = nowMillis,
            updatedAtMillis = nowMillis,
        )
    }
}

/** What `/meal` was given: the text and when it was eaten. */
data class MealEntry(val text: String, val eatenAt: ZonedDateTime)

/**
 * Reads the time a meal was eaten from the start of `/meal`'s text:
 * `13:30 плов` (today, or yesterday when that time has not come yet),
 * `час назад плов`, `2 часа назад`, `полчаса назад`, `20 минут назад`;
 * anything else is now. Only the time words are removed from the text.
 */
object MealInput {
    /** A clock time this far ahead is still today (a clock a little behind). */
    private const val AHEAD_MINUTES = 15L

    private val clock = Regex("""^(\d{1,2})[:.](\d{2})(?:\s+|$)""")
    private val halfHour = Regex("""^полчаса\s+назад(?:\s+|$)""")
    private val hours = Regex("""^(?:(\S+)\s+)?(?:час|часа|часов|ч)\s+назад(?:\s+|$)""")
    private val minutes = Regex("""^(\S+)\s+(?:минуту|минуты|минут|мин)\s+назад(?:\s+|$)""")

    private val words = mapOf(
        "один" to 1.0, "одну" to 1.0, "полтора" to 1.5, "два" to 2.0, "две" to 2.0, "три" to 3.0,
        "четыре" to 4.0, "пять" to 5.0, "десять" to 10.0, "пятнадцать" to 15.0, "двадцать" to 20.0,
        "тридцать" to 30.0, "сорок" to 40.0,
    )

    private fun number(word: String?): Double? = when {
        word == null -> 1.0
        word.all { it.isDigit() } -> word.toDoubleOrNull()
        else -> words[word]
    }

    fun parse(input: String, now: ZonedDateTime): MealEntry {
        val text = input.trim()
        val lower = text.lowercase()
        fun rest(match: MatchResult) = text.substring(match.range.last + 1).trim()

        clock.find(lower)?.let { match ->
            val hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].toInt()
            if (hour < 24 && minute < 60) {
                var at = now.toLocalDate().atTime(hour, minute).atZone(now.zone)
                if (at.isAfter(now.plusMinutes(AHEAD_MINUTES))) at = at.minusDays(1)
                return MealEntry(rest(match), at)
            }
        }
        halfHour.find(lower)?.let { return MealEntry(rest(it), now.minusMinutes(30)) }
        hours.find(lower)?.let { match ->
            val count = number(match.groups[1]?.value)
            if (count != null && count in 0.0..48.0) return MealEntry(rest(match), now.minusMinutes((count * 60).toLong()))
        }
        minutes.find(lower)?.let { match ->
            val count = number(match.groupValues[1])
            if (count != null && count in 0.0..(48.0 * 60)) return MealEntry(rest(match), now.minusMinutes(count.toLong()))
        }
        return MealEntry(text, now)
    }
}
