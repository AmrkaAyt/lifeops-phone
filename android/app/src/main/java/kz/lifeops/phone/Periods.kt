package kz.lifeops.phone

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

enum class PeriodKind(val code: String, val label: String, val previousLabel: String) {
    TODAY("today", "сегодня", "вчера"),
    YESTERDAY("yesterday", "вчера", "позавчера"),
    WEEK("week", "эта неделя", "прошлая неделя"),
    LAST_WEEK("last_week", "прошлая неделя", "позапрошлая неделя"),
    MONTH("month", "этот месяц", "прошлый месяц"),
    LAST_MONTH("last_month", "прошлый месяц", "позапрошлый месяц");

    companion object {
        fun parse(code: String): PeriodKind? = values().firstOrNull { it.code == code.trim().lowercase() }
    }
}

/** A period and the one it is compared with. Dates are local; the end is exclusive. */
data class PeriodRange(
    val kind: PeriodKind?,
    val from: LocalDate,
    val toExclusive: LocalDate,
    val previousFrom: LocalDate,
    val previousTo: LocalDate,
) {
    val isWholeMonth: Boolean get() = from.dayOfMonth == 1 && toExclusive == from.plusMonths(1)

    /** Days elapsed so far, for "в среднем в день": a running period counts up to today. */
    fun elapsedDays(today: LocalDate): Int {
        val end = if (today.isBefore(toExclusive)) today.plusDays(1) else toExclusive
        return (end.toEpochDay() - from.toEpochDay()).toInt().coerceAtLeast(1)
    }
}

/**
 * Periods shared by the Отчёт tab, the bot's commands, the model's tools and
 * the scheduled reports, so they all show the same numbers. Weeks start on
 * Monday; a running week is compared with the whole previous week, as the tab
 * always did.
 */
object Periods {
    fun of(kind: PeriodKind, today: LocalDate): PeriodRange = when (kind) {
        PeriodKind.TODAY -> days(today, today.plusDays(1), kind)
        PeriodKind.YESTERDAY -> days(today.minusDays(1), today, kind)
        PeriodKind.WEEK -> week(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), kind)
        PeriodKind.LAST_WEEK -> week(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusDays(7), kind)
        PeriodKind.MONTH -> month(today.withDayOfMonth(1), kind)
        PeriodKind.LAST_MONTH -> month(today.withDayOfMonth(1).minusMonths(1), kind)
    }

    /** Any range; compared with the same number of days just before it. */
    fun custom(from: LocalDate, toExclusive: LocalDate): PeriodRange {
        val length = (toExclusive.toEpochDay() - from.toEpochDay()).coerceAtLeast(1)
        return PeriodRange(null, from, toExclusive, from.minusDays(length), from)
    }

    private fun days(from: LocalDate, to: LocalDate, kind: PeriodKind) =
        PeriodRange(kind, from, to, from.minusDays(1), from)

    private fun week(monday: LocalDate, kind: PeriodKind) =
        PeriodRange(kind, monday, monday.plusDays(7), monday.minusDays(7), monday)

    private fun month(first: LocalDate, kind: PeriodKind) =
        PeriodRange(kind, first, first.plusMonths(1), first.minusMonths(1), first)
}
