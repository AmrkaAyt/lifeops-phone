package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** `/water` and «Стакан» in the replies, through [BotCore]. */
class WaterBotTest {
    private val owner = 42L
    private val actions = FakeActions()
    private val bench get() = actions.bench
    private val bot = BotCore(FakeBotData(), actions, owner)
    private var nextId = 100L

    private fun say(text: String) = bot.handle(TgUpdate(nextId++, message = TgMessage(owner, text, null)))
    private fun press(data: String, id: String = "cb-${nextId++}") = bot.handle(TgUpdate(nextId++, callback = TgCallback(id, owner, data, messageId = 77)))
    private fun List<Outgoing>.message() = filterIsInstance<Outgoing.Text>().last()
    private fun List<Outgoing>.answer() = filterIsInstance<Outgoing.CallbackAnswer>().single().text
    private fun List<Outgoing>.redrawn() = filterIsInstance<Outgoing.EditButtons>().single().buttons
    private fun List<List<TgButton>>.data(label: String) = flatten().single { it.text == label }.data
    private fun List<List<TgButton>>.labels() = flatten().map { it.text }
    private val live get() = bench.glasses.rows.values.filter { !it.deleted }

    // --- /water ----------------------------------------------------------------------

    @Test fun waterAddsOneGlassAndUndoTakesItBack() {
        val reply = say("/water").message()
        assertEquals("Записал: 250 мл.\nВода: ▓░░░░░░░░░ 1 из 8", reply.text)
        assertEquals(listOf("Отменить"), reply.buttons.labels())
        assertEquals(listOf(WaterSource.BOT to 250), live.map { it.source to it.amountMl })
        // A later glass is not the one this button takes back.
        bench.now = bench.now.plusMinutes(5)
        val later = say("/water").message()
        val undone = press(reply.buttons.data("Отменить"))
        assertEquals("Отменил. Вода 1 из 8", undone.answer())
        assertEquals(emptyList<List<TgButton>>(), undone.redrawn())
        assertEquals(CallbackCodes.waterUndo(live.single().id), later.buttons.data("Отменить"))
        assertEquals(WaterTexts.UNDONE_ALREADY, press(reply.buttons.data("Отменить")).answer())
        assertEquals(1, live.size)
    }

    @Test fun anAmountIsOneRecord() {
        assertEquals("Записал: 500 мл.\nВода: ▓░░░░░░░░░ 1 из 8", say("/water 500").message().text)
        say("/water@LifeOpsBot 330 мл")
        assertEquals(listOf(500, 330), live.map { it.amountMl })
    }

    @Test fun aRefusedValueNamesTheRangeAndStoresNothing() {
        listOf("/water 49", "/water 2001", "/water 0", "/water -250", "/water много", "/water 2.5", "/water 99999999999").forEach {
            val reply = say(it).message()
            assertTrue(reply.text, reply.text.plain().contains("от 50 до 2 000 мл"))
            assertTrue(reply.buttons.isEmpty())
        }
        assertTrue(bench.glasses.rows.isEmpty())
    }

    @Test fun theSameUpdateAgainAddsNothing() {
        val update = TgUpdate(7, message = TgMessage(owner, "/water", null))
        assertEquals(bot.handle(update), bot.handle(update))
        assertEquals(1, live.size)
    }

    // --- «Стакан» in the three replies --------------------------------------------------

    /** One press adds one glass and draws the bar; the same press delivered again adds none; the next press is another glass. */
    private fun assertGlass(data: String, others: List<String>) {
        val before = live.size
        val first = press(data, "once")
        assertEquals("Стакан записан: ${before + 1} из 8", first.answer())
        val bar = "Вода: ${GoalBar(before + 1, 8).text()}"
        assertEquals(others + bar + "Стакан", first.redrawn().labels())
        assertEquals(first, press(data, "once"))
        assertEquals(before + 1, live.size)
        press(first.redrawn().data("Стакан"), "twice")
        assertEquals(before + 2, live.size)
        // The bar only says the count.
        assertTrue(press(first.redrawn().data(bar)).answer().startsWith("Вода: "))
        assertEquals(before + 2, live.size)
        assertTrue(first.none { it is Outgoing.Text })
    }

    @Test fun afterTheRoutine() {
        val today = say("/train").message()
        assertTrue(today.text, today.text.contains("\nВода: ░░░░░░░░░░ 0 из 8\n"))
        assertFalse("Стакан" in today.buttons.labels())
        val marked = press(today.buttons.data("Разминка сделана")).redrawn()
        assertEquals(listOf("✓ Разминка сделана", "Начать тренировку", "Растяжка сделана", "План недели", "Стакан"), marked.labels())
        assertGlass(marked.data("Стакан"), marked.labels() - "Стакан")
        assertTrue(say("/train").message().text.contains("\nВода: ▓▓░░░░░░░░ 2 из 8\n"))
        // Another mark on the same message keeps it.
        assertTrue("Стакан" in press(today.buttons.data("Растяжка сделана")).redrawn().labels())
        // The message's other buttons are for its own day, so it is not redrawn on the next.
        bench.at("2026-11-26")
        val old = press(marked.data("Стакан"))
        assertEquals(listOf(TrainingTexts.OTHER_DAY), old.map { (it as Outgoing.CallbackAnswer).text })
        assertEquals(2, live.size)
    }

    @Test fun afterALightDay() {
        bench.at("2026-11-28")
        val marked = press(say("/train").message().buttons.data("Лёгкий день сделан")).redrawn()
        assertGlass(marked.data("Стакан"), marked.labels() - "Стакан")
    }

    @Test fun afterAFinishedWorkout() {
        val exercise = press(say("/train").message().buttons.data("Начать тренировку")).message()
        press(exercise.buttons.data("20"))
        val finished = press(exercise.buttons.data("Закончить")).message()
        assertEquals(listOf("Стакан"), finished.buttons.labels())
        assertGlass(finished.buttons.data("Стакан"), emptyList())
    }

    @Test fun afterAMeal() {
        val meal = say("/meal 13:30 плов").message()
        val kinds = listOf("завтрак", "✓ обед", "ужин", "перекус")
        assertEquals(kinds + "Стакан", meal.buttons.labels())
        assertGlass(meal.buttons.data("Стакан"), kinds)
        // The meal's own button sends the reply again, with the glass.
        val again = press(meal.buttons.data("ужин")).message().buttons
        assertEquals("Стакан", again.labels().last())
        assertTrue("✓ ужин" in press(again.data("Стакан")).redrawn().labels())
        assertEquals(1, actions.savedMeals.size)
    }

    @Test fun theLongestButtonFits() {
        val meal = Meal.new("суп", 1, EvalFixture.zone, 1)
        val longest = MealKind.values().map { checkNotNull(CallbackCodes.waterOnMeal(meal.id, it)) } +
            CallbackCodes.waterUndo(Glass.idFor("x")) + CallbackCodes.waterOnDay(LocalDate.parse("2026-11-25")) + CallbackCodes.WATER_WORKOUT + CallbackCodes.WATER_BAR
        longest.forEach { assertTrue(it, it.toByteArray(Charsets.UTF_8).size < 64) }
        assertEquals(WaterPress.OnMeal(meal.id, MealKind.BREAKFAST), CallbackCodes.resolveWater(longest[0]))
        listOf("wt", "wt:", "wt:m:x", "wt:m:x:brunch", "wt:d:soon", "wt:z:1", "wt:u:").forEach {
            assertEquals(it, listOf(WaterTexts.GONE), press(it).map { out -> (out as Outgoing.CallbackAnswer).text })
        }
        assertTrue(live.isEmpty())
    }

    // --- the bot does not speak first ---------------------------------------------------------

    @Test fun nothingIsSentForWaterWithoutTheOwnersAction() {
        // Hours without a glass, and glasses from the other places: no update, no message.
        bench.at("2026-11-25", "20:00")
        bench.water.add(WaterSource.WIDGET); bench.water.add(WaterSource.NOTIFICATION); bench.water.add(WaterSource.TAB)
        assertTrue(bot.handle(TgUpdate(5)).isEmpty())
        // Whatever the bot sends by itself is made in these files, and none of them knows of water.
        listOf("PhoneBot.kt", "CheckIns.kt", "ReportSchedule.kt", "Reports.kt", "Assistant.kt").forEach { file ->
            assertFalse(file, File("src/main/java/kz/lifeops/phone/$file").readText().contains("water", ignoreCase = true))
        }
        // The service's sendMessage calls carry what those made; the water code has no way to send.
        val service = File("src/main/java/kz/lifeops/phone/BotService.kt").readLines()
        assertTrue(service.none { "sendMessage" in it && it.contains("water", ignoreCase = true) })
        File("src/main/java/kz/lifeops/phone").listFiles { file -> file.name.contains("Water") }!!.forEach {
            listOf("TelegramApi", "sendMessage").forEach { word -> assertFalse("$word in ${it.name}", it.readText().contains(word)) }
        }
    }

    @Test fun helpHasTheCommand() = assertTrue(BotTexts.HELP.contains("\n/water "))
}
