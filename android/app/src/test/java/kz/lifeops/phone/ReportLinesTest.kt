package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The stage 6 lines of the morning and weekly reports (ticket 08), from the summaries the phone receives. */
class ReportLinesTest {
    private val today = LocalDate.of(2026, 12, 10)
    private val NBSP = ' ' // the thousands separator in reports

    private fun day(date: String, collected: String = "", extra: String = "") = DaySummary.parse(
        DailySummaryRow(
            date,
            """{"date":"$date","sleep":{"session_count":1,"total_min":430},"health":{"steps":6200},
               "weight":{"latest_kg":82.4},"activity":{"active_min":180,"doomscrolling_min":20},
               "nutrition":{"meal_count":3}$extra${if (collected.isEmpty()) "" else ",\"collected\":{$collected}"}}""",
        ),
    )!!

    private val screen = """"screen_time":{"phone_min":220,"screen_on_min":260,"unlocks":85,"longest_session_min":45,
        "evening_phone_min":40,"group_min":{"social":70,"video":50,"messengers":30,"system":12,"com.instagram.android":70}}"""
    private val places = """"places":{"minutes_by_place":{"кухня":65,"рабочий стол":240,"кровать":0},"home_min":840}"""
    private val checkIns = """"check_ins":{"answered":2,"skipped":1,"mood_avg":3.5,"energy_avg":3,"hunger_avg":2,"stress_avg":2.25,"sleep_avg":4}"""

    @Test fun theMorningLinesShowEverythingTheDayHas() {
        val text = BotTexts.summaryLines(day("2026-12-09", "$screen,$places,$checkIns"), today)
        assertEquals(
            """
            Сводка с компьютера за 09.12:
            сон 7 ч 10 мин · шаги 6${NBSP}200 · вес 82,4 кг
            за компьютером 3 ч · думскроллинг на ПК 20 мин · приёмов пищи 3
            телефон 3 ч 40 мин · соцсети 1 ч 10 мин · видео 50 мин · мессенджеры 30 мин
            разблокировок 85 · самая долгая сессия 45 мин · вечерний телефон 40 мин
            места: рабочий стол 4 ч · кухня 1 ч 5 мин · дома 14 ч
            опросы: ответов 2, пропущено 1 · настроение 3,5 · энергия 3 · стресс 2,3 · голод 2 · сон 4
            """.trimIndent(),
            text,
        )
    }

    @Test fun aDayWithoutPhoneDataShowsNoPhoneLines() {
        val text = BotTexts.summaryLines(day("2026-12-09"), today)
        listOf("телефон", "разблокировок", "места", "опросы").forEach { assertFalse(text, text.contains(it)) }
        assertTrue(text, text.contains("сон 7 ч 10 мин · шаги 6${NBSP}200 · вес 82,4 кг"))
    }

    @Test fun noPackageOrSystemGroupReachesAReport() {
        val text = BotTexts.summaryLines(day("2026-12-09", screen), today)
        listOf("instagram", "com.", "система", "system").forEach { assertFalse(text, text.contains(it)) }
    }

    @Test fun groupsAreNamedAsTheOwnerRenamedThem() {
        val text = BotTexts.summaryLines(day("2026-12-09", screen), today) { if (it == "social") "Ленты" else AppGroups.seedLabel(it) }
        assertTrue(text, text.contains("телефон 3 ч 40 мин · ленты 1 ч 10 мин · видео 50 мин"))
    }

    @Test fun placesWithoutHomeAndCheckInsWithoutAnswers() {
        val text = BotTexts.summaryLines(
            day("2026-12-09", """"places":{"minutes_by_place":{"кухня":30}},"check_ins":{"answered":0,"skipped":3}"""),
            today,
        )
        assertTrue(text, text.contains("\nместа: кухня 30 мин\n"))
        assertTrue(text, text.endsWith("\nопросы: ответов 0, пропущено 3"))
    }

    @Test fun theMorningTakesYesterdayAndLastNightsSleep() {
        val yesterday = day("2026-12-09", screen)
        val thisMorning = day("2026-12-10").copy(sleepMin = 395, screen = null)
        val shown = BotTexts.morningDay(listOf(yesterday, thisMorning), thisMorning, today)!!
        assertEquals(LocalDate.of(2026, 12, 9), shown.date)
        assertEquals(395, shown.sleepMin)
        assertEquals(220, shown.screen!!.phoneMin)
        // This morning's summary without sleep says «нет данных», not the night before.
        val noSleep = BotTexts.morningDay(listOf(yesterday, thisMorning.copy(sleepMin = null)), null, today)!!
        assertNull(noSleep.sleepMin)
        // Nothing for yesterday: the newest there is.
        assertEquals(thisMorning, BotTexts.morningDay(listOf(thisMorning), thisMorning, today))
        val old = day("2026-12-01")
        assertEquals(old, BotTexts.morningDay(emptyList(), old, today))
    }

    @Test fun theWeekAveragesPhoneTimeAndCountsPhoneDoomscrollingBothWays() {
        val second = """"screen_time":{"phone_min":100,"unlocks":45,"longest_session_min":80,"evening_phone_min":20,"group_min":{"social":30,"video":10}}"""
        val days = listOf(
            day("2026-12-08", "$screen,$checkIns"),
            day("2026-12-09", "$second,$places,\"check_ins\":{\"answered\":1,\"skipped\":0,\"mood_avg\":5}"),
            day("2026-12-10"),
        )
        val text = BotTexts.weekSummaryLines(days, today)
        assertEquals(
            """
            Сводки с компьютера (3 дн., последняя за 10.12):
            сон в среднем 7 ч 10 мин · шагов в среднем 6${NBSP}200 · вес 82,4 кг
            за компьютером в среднем 3 ч · приёмов пищи всего 9
            телефон в среднем 2 ч 40 мин в день · соцсети 50 мин · видео 30 мин · мессенджеры 15 мин
            разблокировок в среднем 65 · самая долгая сессия 1 ч 20 мин
            думскроллинг (телефон вечером + ПК) всего 2 ч: вечерний телефон 1 ч, ПК 1 ч
            места за неделю: рабочий стол 4 ч · кухня 1 ч 5 мин · дома в среднем 14 ч
            опросы: ответов 3, пропущено 1 · настроение 4 · энергия 3 · стресс 2,3 · голод 2 · сон 4
            """.trimIndent(),
            text,
        )
    }

    @Test fun aWeekWithoutThePhoneNamesThePCsDoomscrolling() {
        val text = BotTexts.weekSummaryLines(listOf(day("2026-12-09")), today)
        assertTrue(text, text.contains("думскроллинг на ПК всего 20 мин"))
        assertFalse(text, text.contains("телефон"))
    }

    @Test fun theWeekWithoutWeightSaysNoData() {
        val row = DailySummaryRow("2026-12-09", """{"sleep":{"session_count":0,"total_min":0}}""")
        val text = BotTexts.weekSummaryLines(listOfNotNull(DaySummary.parse(row)), today)
        assertTrue(text, text.contains("вес: нет данных"))
    }
}
