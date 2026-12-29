package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Glasses, their rules and every text about them. Invented numbers only. */
class WaterTest {
    private val bench = TrainingBench().apply { at("2026-11-25", "12:00") }
    private val water get() = bench.water
    private val rows get() = bench.glasses.rows.values

    private fun drink(date: String, count: Int) = repeat(count) { bench.at(date, "%02d:00".format(8 + it)); water.add(WaterSource.TAB) }

    // --- the record ---------------------------------------------------------------

    @Test fun aGlassIsAddedAndTakenBack() {
        val glass = water.add(WaterSource.TAB)!!
        assertEquals(LocalDate.parse("2026-11-25"), glass.localDate)
        assertEquals(bench.now.toInstant().toEpochMilli(), glass.drunkAtMillis)
        assertEquals(listOf(250, WaterSource.TAB), listOf(glass.amountMl, glass.source))
        assertEquals(1, water.day().count)
        assertEquals(glass.id, water.undoLast()?.id)
        assertEquals(0, water.day().count)
        assertNull(water.undoLast())
        // The row stays, as a deleted version newer than the one before.
        assertTrue(rows.single().deleted && rows.single().updatedAtMillis > glass.updatedAtMillis)
        // Told once for the glass and once for taking it back; nothing to tell the third time.
        assertEquals(2, bench.waterChanges)
    }

    @Test fun undoTakesTheLastOfTodayWhereverItWasPressedAndNeverYesterdays() {
        drink("2026-11-24", 2)
        assertEquals(2, water.day().count)
        bench.at("2026-11-25", "09:00"); water.add(WaterSource.BOT)
        bench.at("2026-11-25", "10:00"); water.add(WaterSource.WIDGET)
        assertEquals(WaterSource.WIDGET, water.undoLast()?.source)
        assertEquals(WaterSource.BOT, water.undoLast()?.source)
        assertNull(water.undoLast())
        assertEquals(2, rows.count { !it.deleted })
    }

    @Test fun theDayChangesAtMidnight() {
        bench.at("2026-11-25", "23:59"); water.add(WaterSource.TAB)
        assertEquals(1, water.day().count)
        bench.at("2026-11-26", "00:01")
        assertEquals(WaterDay(0, 8, null, false), water.day())
        water.add(WaterSource.TAB)
        assertEquals(1, water.day().count)
        assertEquals(listOf("2026-11-25", "2026-11-26"), rows.map { it.localDate.toString() })
    }

    @Test fun aChangedGlassSizeLeavesEarlierRowsAsTheyWere() {
        water.add(WaterSource.TAB)
        bench.waterSettings = WaterSettings(glassMl = 300)
        water.add(WaterSource.TAB)
        assertEquals(listOf(250, 300), rows.map { it.amountMl })
        assertEquals(2, water.day().count)
    }

    @Test fun theGoalIsReachedExactly() {
        drink("2026-11-25", 7)
        assertEquals(0, water.daysReached(LocalDate.parse("2026-11-23")))
        water.add(WaterSource.TAB)
        assertEquals(1f, water.day().bar.fraction)
        assertEquals(1, water.daysReached(LocalDate.parse("2026-11-23")))
        assertEquals("▓▓▓▓▓▓▓▓▓▓ 8 из 8", water.day().bar.text())
    }

    @Test fun aWeekCountsItsOwnDaysThatReachedTheGoal() {
        drink("2026-11-22", 8) // the Sunday before
        drink("2026-11-23", 8)
        drink("2026-11-25", 7)
        drink("2026-11-27", 9)
        drink("2026-11-30", 8) // the Monday after
        bench.at("2026-11-29")
        val week = bench.training.week()
        assertEquals(2, week.waterDays)
        assertEquals("▓▓░░░░░░░░ 2 из 7", week.waterBar.text())
    }

    // --- one press is one glass ------------------------------------------------------

    @Test fun aPressDeliveredTwiceIsOneGlass() {
        listOf(WaterSource.NOTIFICATION, WaterSource.WIDGET).forEach { source ->
            bench.at("2026-11-25", "12:00")
            val before = rows.size
            assertEquals(source, water.add(source)?.source)
            assertEquals(before + 1, rows.size)
            assertNull(water.add(source))
            bench.now = bench.now.plusNanos(1_000_000_000)
            assertNull(water.add(source))
            assertEquals(before + 1, rows.size)
            // The next press, over a second after the glass, is another one.
            bench.now = bench.now.plusNanos(1_000_000)
            assertNotNull(water.add(source))
            assertEquals(before + 2, rows.size)
        }
    }

    @Test fun aRepeatIsKnownAcrossMidnightAndOnlyWithinOnePlace() {
        bench.now = LocalDate.parse("2026-11-25").atTime(23, 59, 59, 800_000_000).atZone(EvalFixture.zone)
        water.add(WaterSource.WIDGET)
        bench.now = bench.now.plusNanos(500_000_000)
        assertNull(water.add(WaterSource.WIDGET))
        assertNotNull(water.add(WaterSource.NOTIFICATION))
        // The tab disables its button instead, and the bot knows its updates.
        assertNotNull(water.add(WaterSource.TAB))
        assertNotNull(water.add(WaterSource.TAB))
    }

    @Test fun anUpdateIsCountedOnceEvenAfterItsGlassWasTakenBack() {
        val glass = water.add(WaterSource.BOT, key = "cb-1")!!
        assertNull(water.add(WaterSource.BOT, key = "cb-1"))
        water.undo(glass.id)
        assertNull(water.undo(glass.id))
        assertNull(water.add(WaterSource.BOT, key = "cb-1"))
        assertEquals(0, water.day().count)
        assertNotNull(water.add(WaterSource.BOT, key = "cb-2"))
    }

    // --- long ago -----------------------------------------------------------------------

    private fun longAgoAt(time: String): Boolean { bench.at("2026-11-25", time); return water.day().longAgo }

    @Test fun withNoGlassTodayTheTimeRunsFromEight() {
        listOf("00:30" to false, "07:59" to false, "08:00" to false, "10:00" to false, "10:01" to true, "21:59" to true, "22:00" to false, "23:30" to false)
            .forEach { (time, expected) -> assertEquals(time, expected, longAgoAt(time)) }
        assertNull(water.day().hoursAgo)
    }

    @Test fun afterAGlassTheTimeRunsFromIt() {
        bench.at("2026-11-25", "13:00"); water.add(WaterSource.TAB)
        listOf("13:00" to false, "15:00" to false, "15:01" to true, "21:59" to true, "22:00" to false).forEach { (time, expected) -> assertEquals(time, expected, longAgoAt(time)) }
        bench.at("2026-11-25", "16:59")
        assertEquals(3, water.day().hoursAgo)
        bench.waterSettings = WaterSettings(longAgoHours = 4)
        assertFalse(water.day().longAgo)
        // Yesterday's glass is not today's last one.
        bench.at("2026-11-26", "09:00")
        assertNull(water.day().hoursAgo)
    }

    // --- Settings -------------------------------------------------------------------------

    @Test fun theSettingsStayWithinWhatMakesSense() {
        assertEquals(WaterSettings(250, 8, 2, true), WaterSettings())
        assertEquals(WaterSettings(50, 1, 1), WaterSettings(0, 0, 0).sane())
        assertEquals(WaterSettings(2_000, 30, 12), WaterSettings(9_999, 99, 99).sane())
        val off = WaterSettings(inNotification = false)
        assertEquals(WaterSettings(300, 6, 3, false), TrainingForm.water(listOf("300", " 6", "3"), off))
        listOf(listOf("40", "8", "2"), listOf("250", "0", "2"), listOf("250", "8", "13"), listOf("", "8", "2"), listOf("250", "8"))
            .forEach { assertNull(it.toString(), TrainingForm.water(it, off)) }
    }

    // --- the notification --------------------------------------------------------------------

    private fun line(on: Boolean = true) = WaterTexts.notificationLine(water.day(), on)

    @Test fun theNotificationsLine() {
        bench.at("2026-11-25", "09:00")
        assertEquals("Вода 0 из 8", line())
        bench.at("2026-11-25", "11:00")
        assertEquals("Вода 0 из 8 · сегодня ещё нет", line())
        drink("2026-11-25", 3) // the last at 10:00
        bench.at("2026-11-25", "11:30")
        assertEquals("Вода 3 из 8", line())
        bench.at("2026-11-25", "12:40")
        assertEquals("Вода 3 из 8 · 2 ч назад", line())
        drink("2026-11-25", 5)
        assertEquals("Вода 8 из 8", line())
        assertNull(line(on = false))
    }

    @Test fun switchedOffTheNotificationIsAsBefore() {
        assertEquals("работает", WaterTexts.folded("работает", null))
        assertEquals("работает", WaterTexts.opened("работает", null))
        assertEquals("Вода 3 из 8 · работает", WaterTexts.folded("работает", "Вода 3 из 8"))
        assertEquals("Вода 3 из 8\nработает", WaterTexts.opened("работает", "Вода 3 из 8"))
    }

    // --- the widget ------------------------------------------------------------------------------

    private fun face(count: Int, longAgo: Boolean = false, form: WaterForm = WaterForm.TWO_CELLS) = WaterFace.of(WaterDay(count, 8, null, longAgo), form)

    @Test fun theRingFillsWithTheDaysGlasses() {
        assertEquals(listOf(0f, 135f, 360f, 360f), listOf(0, 3, 8, 11).map { face(it).sweep })
        assertEquals(listOf("0", "3", "8", "11"), listOf(0, 3, 8, 11).map { face(it).inside })
        assertEquals(RingColour.USUAL, face(3).colour)
        assertEquals(RingColour.LONG_AGO, face(3, longAgo = true).colour)
        assertEquals(RingColour.LONG_AGO, face(0, longAgo = true).colour)
        // The second colour is the only thing that changes.
        assertEquals(face(3), face(3, longAgo = true).copy(colour = RingColour.USUAL))
    }

    @Test fun onlyTheCountIsOnTheWidget() {
        assertEquals(WaterFace(135f, RingColour.USUAL, "3", emptyList(), "Вода 3 из 8, + стакан"), face(3, form = WaterForm.ONE_CELL))
        assertEquals(listOf("Вода", "11 из 8"), face(11).beside)
        val source = File("src/main/java/kz/lifeops/phone/WaterWidget.kt").readText()
        listOf("training", "measurement", "weight", "amountMl").forEach { assertFalse(it, source.contains(it, ignoreCase = true)) }
        assertEquals(listOf("face.inside", "line"), Regex("""drawText\(([\w.]+),""").findAll(source).map { it.groupValues[1] }.toList())
    }

    @Test fun theFormFollowsTheWidth() {
        listOf(0 to WaterForm.ONE_CELL, 57 to WaterForm.ONE_CELL, 109 to WaterForm.ONE_CELL, 110 to WaterForm.TWO_CELLS, 200 to WaterForm.TWO_CELLS)
            .forEach { (width, form) -> assertEquals("$width", form, WaterForm.of(width)) }
    }

    @Test fun theRingAndTheTextStayWithinThePicture() {
        listOf(64f, 168f, 256f).forEach { height ->
            WaterForm.values().forEach { form ->
                val at = RingGeometry(form, height)
                assertEquals(height * form.widthDp / form.heightDp, at.width, 0.01f)
                assertTrue(at.centre - at.radius - at.stroke / 2 > 0)
                assertTrue(at.centre + at.radius + at.stroke / 2 < minOf(at.width, height))
                // Digits are about 0.6 of their size wide.
                listOf("8", "30", "100").forEach { assertTrue(it, it.length * 0.6f * at.insideSize(it) < 2 * (at.radius - at.stroke / 2)) }
            }
            val two = RingGeometry(WaterForm.TWO_CELLS, height)
            assertTrue(two.besideLeft > two.centre + two.radius + two.stroke / 2)
            assertTrue(two.besideLeft + two.besideWidth < two.width)
            assertTrue("30 из 30".length * 0.6f * two.besideSize < two.besideWidth + 0.01f)
        }
    }

    // --- no judgement, no streak, no leak -----------------------------------------------------------

    @Test fun noWaterTextJudgesTheAmountOrCountsAStreak() {
        val days = listOf(0, 1, 3, 8, 12).flatMap { count -> listOf(true, false).map { WaterDay(count, 8, if (count == 0) null else 5, it) } }
        val texts = days.flatMap {
            listOf(
                WaterTexts.count(it), WaterTexts.bar(it), WaterTexts.week(it.bar), WaterTexts.added(it), WaterTexts.saved(250, it), WaterTexts.undone(it),
                WaterTexts.notificationLine(it, true).orEmpty(), WaterFace.of(it, WaterForm.TWO_CELLS).let { face -> face.inside + face.beside + face.spoken },
            )
        } + WaterTexts.refused() + WaterTexts.settingsRefused() + File("src/main/java/kz/lifeops/phone/WaterTexts.kt").readText().let { source ->
            Regex("\"[^\"]*\"").findAll(source).map { it.value }
        }
        val forbidden = listOf(
            "подряд", "серия", "стрик", "рекорд", "мало", "много", "недостаточно", "норм", "нужно", "надо", "пора", "осталось", "не хватает",
            "молодец", "отлично", "хорошо", "плохо", "забы", "пропус", "выпейте", "пейте", "!",
        )
        texts.forEach { text -> forbidden.forEach { assertFalse("$it in $text", text.contains(it, ignoreCase = true)) } }
    }

    @Test fun glassesReachNeitherTheModelNorTheComment() {
        listOf("Minimise.kt", "Assistant.kt", "AnthropicModel.kt", "Prompts.kt", "Reports.kt", "Syncer.kt", "SyncSession.kt", "ServerClient.kt").forEach { file ->
            val text = File("src/main/java/kz/lifeops/phone/$file").readText()
            listOf("Glass", "WaterDay", "WaterStore", "WaterTexts", "water_glasses", "waterDays").forEach { assertFalse("$it in $file", text.contains(it)) }
        }
        drink("2026-11-25", 8)
        val data = FakeBotData()
        val weekly = Reports.weekly("Числа.", "Сводка.", TrainingTexts.weeklyBlock(bench.training.week()))
        assertTrue(weekly, weekly.contains("\nДни с целью по воде: ▓░░░░░░░░░ 1 из 7"))
        val spending = ToolData.Spending("Неделя", Figures(data).report(Periods.of(PeriodKind.WEEK, EvalFixture.today)), emptyList())
        var sent = ""
        Reports.withComment(weekly, spending, data.summaryRows, MinimiseContext(data.categories(), MemoryPseudonyms(), data.zone)) { sent = it; null }
        assertTrue(sent.startsWith("{\"report\":"))
        listOf("вода", "воде", "стакан", "water", "glass", "▓").forEach { assertFalse("$it in $sent", sent.contains(it, ignoreCase = true)) }
    }
}
