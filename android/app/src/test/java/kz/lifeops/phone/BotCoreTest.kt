package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BotCoreTest {
    private val owner = 42L
    private val data = FakeBotData()
    private val actions = FakeActions()
    private val bot = BotCore(data, actions, owner)
    private var nextId = 100L

    private fun say(text: String, chat: Long = owner) = bot.handle(TgUpdate(nextId++, message = TgMessage(chat, text, null)))
    private fun texts(out: List<Outgoing>) = out.filterIsInstance<Outgoing.Text>().map { it.text.plain() }
    private fun press(data: String, chat: Long = owner) = bot.handle(TgUpdate(nextId++, callback = TgCallback("cb-$nextId", chat, data)))

    // --- allowed chat --------------------------------------------------------

    @Test
    fun otherChatsAreIgnoredSilently() {
        assertTrue(say("/today", chat = 7).isEmpty())
        assertTrue(press("fb:x:helpful", chat = 7).isEmpty())
        assertTrue(bot.handle(TgUpdate(1, message = TgMessage(7, null, TgDocument("f", "a.pdf", "application/pdf", 10)))).isEmpty())
        assertTrue(actions.statements.isEmpty())
        assertTrue(actions.asked.isEmpty())
    }

    @Test
    fun updatesWithoutMessageOrCallbackAnswerNothing() {
        assertTrue(bot.handle(TgUpdate(5)).isEmpty())
    }

    // --- commands from Report -----------------------------------------------

    @Test
    fun todayMatchesTheReport() {
        val text = texts(say("/today")).single()
        assertTrue(text, text.startsWith("Сегодня, 25 ноября"))
        assertTrue(text, text.contains("Потрачено: 10 800 ₸ (вчера: 7 450 ₸, +44%)"))
        assertTrue(text, text.contains("• Продукты — 6 300 ₸ (58%)"))
        assertFalse(text, text.contains("/pending")) // the pending one is from yesterday
    }

    @Test
    fun weekExcludesOwnTransferAndShowsBudgets() {
        val text = texts(say("/week")).single()
        assertTrue(text, text.contains("Потрачено: 27 500 ₸ (прошлая неделя: 42 590 ₸, -35%)"))
        assertTrue(text, text.contains("В среднем в день: 9 166 ₸"))
        assertFalse(text, text.contains("50 000"))
        assertTrue(text, text.contains("Уточнить: 1 → /pending"))
        assertTrue(text, text.contains("Лимиты на месяц:"))
        assertTrue(text, text.contains("• Продукты: 36 850 ₸ из 30 000 ₸ (122%), сверх лимита 6 850 ₸"))
        assertTrue(text, text.contains("• Кафе и еда: 21 400 ₸ из 40 000 ₸ (53%), осталось 18 600 ₸ на 6 дн."))
    }

    @Test
    fun monthTotalsAndTopMerchants() {
        val text = texts(say("/month")).single()
        assertTrue(text, text.startsWith("Ноябрь 2026"))
        assertTrue(text, text.contains("Потрачено: 180 780 ₸ (прошлый месяц: 40 000 ₸, +351%)"))
        assertTrue(text, text.contains("Кешбэк: 1 200 ₸"))
        assertTrue(text, text.contains("Поступления: 600 000 ₸"))
        assertTrue(text, text.contains("• TECHNODOM — 89 990 ₸ (1×)"))
    }

    @Test
    fun commandWithBotNameSuffixWorks() {
        assertTrue(texts(say("/today@LifeOpsBot")).single().startsWith("Сегодня"))
    }

    @Test
    fun helpAndMenuShowButtons() {
        listOf("/start", "/help", "/menu", "/unknown").forEach {
            val out = say(it).single() as Outgoing.Text
            assertEquals(BotTexts.HELP, out.text)
            assertEquals(BotCore.MENU, out.buttons)
        }
    }

    @Test
    fun statusShowsHostSyncAndAiUse() {
        val text = texts(say("/status")).single()
        assertTrue(text, text.contains("Бот работает на: телефоне"))
        assertTrue(text, text.contains("Запросов к ИИ сегодня: 3 из 50"))
        assertTrue(text, text.contains("Последняя синхронизация: 25.11"))
    }

    // --- pending and answers -------------------------------------------------

    @Test
    fun pendingAsksWithButtonsAndAnswerGoesThroughActions() {
        val out = say("/pending")
        assertEquals("Уточнить: 1.", (out[0] as Outgoing.Text).text)
        val question = out[1] as Outgoing.Text
        assertTrue(question.text, question.text.plain().startsWith("650 ₸ · IP KAMAL · 24 нояб"))
        val buttons = question.buttons.flatten()
        assertEquals(listOf("Продукты", "Кафе и еда"), buttons.take(2).map { it.text })
        assertTrue(buttons.any { it.text == "Другое" })
        buttons.forEach { assertTrue(it.data, it.data.toByteArray().size <= 64) }

        val reply = press(buttons[0].data)
        assertEquals(listOf("notif-fixture-04" to "groceries"), actions.answered)
        assertEquals("Записал: Продукты", (reply[0] as Outgoing.CallbackAnswer).text)
    }

    @Test
    fun answerForAnOperationNoLongerPendingIsRefused() {
        val data = (say("/pending")[1] as Outgoing.Text).buttons.flatten().first().data
        this.data.txs = this.data.txs.map { if (it.state == TxState.PENDING) it.copy(state = TxState.ANSWERED) else it }
        assertEquals(BotTexts.ANSWER_GONE, (press(data).single() as Outgoing.CallbackAnswer).text)
        assertTrue(actions.answered.isEmpty())
    }

    @Test
    fun nothingPending() {
        data.txs = data.txs.filter { it.state != TxState.PENDING }
        assertEquals(listOf(BotTexts.NO_PENDING), texts(say("/pending")))
    }

    // --- interventions paused (D3) -------------------------------------------

    @Test
    fun interventionFeedbackIsAnsweredAsPausedAndRecordsNothing() {
        listOf("fb:abc:helpful", "iv:abc:done").forEach {
            val out = press(it)
            assertEquals(listOf(Outgoing.CallbackAnswer((out.single() as Outgoing.CallbackAnswer).callbackId, BotTexts.INTERVENTIONS_PAUSED)), out)
        }
        assertTrue(actions.answered.isEmpty())
    }

    // --- meals, weight, sleep (D2) -------------------------------------------

    @Test
    fun mealIsStoredOnThePhone() {
        // FakeBotData's now is 13:40.
        assertTrue(texts(say("/meal омлет, творог, чай")).single().startsWith("Записал: обед, 13:40 — омлет, творог, чай."))
        assertTrue(texts(say("еда: суп")).single().startsWith("Записал: обед, 13:40 — суп."))
        assertEquals(listOf("омлет, творог, чай", "суп"), actions.meals)
        assertEquals(listOf(BotTexts.MEAL_HINT), texts(say("/meal")))
    }

    @Test
    fun mealTakesTheTimeEatenAndItsKind() {
        assertTrue(texts(say("/meal 08:15 каша")).single().startsWith("Записал: завтрак, 08:15 — каша."))
        assertTrue(texts(say("/meal час назад плов")).single().startsWith("Записал: обед, 12:40 — плов."))
        val stored = actions.savedMeals.values.map { java.time.Instant.ofEpochMilli(it.eatenAtMillis).atZone(data.zone).toLocalTime().toString() }
        assertEquals(listOf("08:15", "12:40"), stored)
    }

    @Test
    fun mealAnHourAgoJustAfterMidnightIsLastNight() {
        data.nowValue = data.todayValue.atTime(0, 30).atZone(data.zone)
        val text = texts(say("/meal час назад плов")).single()
        assertTrue(text, text.startsWith("Записал: перекус, вчера 23:30 — плов."))
    }

    @Test
    fun mealWithOnlyATimeHasNoText() {
        assertTrue(texts(say("/meal 13:00")).single().startsWith("Записал: обед, 13:00 — без описания."))
        assertEquals(listOf(""), actions.meals)
    }

    @Test
    fun aButtonUnderTheConfirmationChangesTheKind() {
        val out = say("/meal 13:30 плов").single() as Outgoing.Text
        val buttons = out.buttons.flatten()
        assertEquals(listOf("завтрак", "✓ обед", "ужин", "перекус", "Стакан"), buttons.map { it.text })
        assertTrue(buttons.all { it.data.toByteArray().size <= 64 })
        val dinner = buttons.first { it.text == "ужин" }.data

        val pressed = press(dinner)
        assertEquals(BotTexts.mealKindSet(MealKind.DINNER), (pressed.first() as Outgoing.CallbackAnswer).text)
        val again = pressed.filterIsInstance<Outgoing.Text>().single()
        assertTrue(again.text, again.text.startsWith("Записал: ужин, 13:30 — плов."))
        assertEquals("✓ ужин", again.buttons.flatten().first { it.text.contains("ужин") }.text)
        assertEquals(MealKind.DINNER, actions.savedMeals.values.single().kind)
    }

    @Test
    fun aKindButtonForAMealThatIsGoneSaysSo() {
        assertEquals(BotTexts.ANSWER_GONE, (press("mk:meal-missing:dinner").single() as Outgoing.CallbackAnswer).text)
        assertEquals(BotTexts.ANSWER_GONE, (press("mk:meal-x:brunch").single() as Outgoing.CallbackAnswer).text)
    }

    @Test
    fun weightAndSleepAreDeferred() {
        val weight = texts(say("/weight 91.8")).single()
        assertTrue(weight, weight.startsWith(BotTexts.DEFERRED_HEALTH) && weight.contains("/m "))
        assertEquals(listOf(BotTexts.DEFERRED_HEALTH), texts(say("/sleep 23:30 07:00")))
    }

    // --- statements ----------------------------------------------------------

    @Test
    fun statementIsSavedRaw() {
        val doc = TgDocument("file-1", "kaspi_november.pdf", "application/pdf", 120_000)
        assertEquals(listOf(BotTexts.STATEMENT_SAVED), texts(bot.handle(TgUpdate(1, message = TgMessage(owner, null, doc)))))
        assertEquals(listOf(doc), actions.statements)
        actions.statementOutcome = StatementOutcome.KNOWN
        assertEquals(listOf(BotTexts.STATEMENT_KNOWN), texts(bot.handle(TgUpdate(2, message = TgMessage(owner, null, doc)))))
    }

    @Test
    fun statementLimits() {
        val big = TgDocument("f", "big.pdf", "application/pdf", 20L * 1024 * 1024 + 1)
        assertEquals(listOf(BotTexts.STATEMENT_TOO_BIG), texts(bot.handle(TgUpdate(1, message = TgMessage(owner, null, big)))))
        val photo = TgDocument("f", "photo.jpg", "image/jpeg", 1000)
        assertEquals(listOf(BotTexts.STATEMENT_WRONG_TYPE), texts(bot.handle(TgUpdate(2, message = TgMessage(owner, null, photo)))))
        val csv = TgDocument("f", "export", "text/csv", 1000)
        assertEquals(listOf(BotTexts.STATEMENT_SAVED), texts(bot.handle(TgUpdate(3, message = TgMessage(owner, null, csv)))))
        assertEquals(1, actions.statements.size)
    }

    // --- free text: fast path or model ---------------------------------------

    @Test
    fun periodQuestionIsAnsweredWithoutTheModel() {
        val text = texts(say("Сколько я потратил на этой неделе?")).single()
        assertTrue(text, text.contains("27 500 ₸"))
        assertTrue(actions.asked.isEmpty())
    }

    @Test
    fun otherQuestionsGoToTheModel() {
        assertEquals(listOf("ответ модели"), texts(say("сколько я потратил на еду на этой неделе?")))
        assertEquals(listOf("сколько я потратил на еду на этой неделе?"), actions.asked)
    }

    @Test
    fun newStartsOver() {
        assertEquals(listOf(BotTexts.NEW_CONVERSATION), texts(say("/new")))
        assertEquals(1, actions.resets)
    }

    // --- daily / weekly with summaries ---------------------------------------

    @Test
    fun dailyIncludesTheLatestSummary() {
        val text = texts(say("/daily")).single()
        assertTrue(text, text.contains("Сводка с компьютера за 24.11:"))
        assertTrue(text, text.contains("сон 6 ч 50 мин · шаги 8 450 · вес: нет данных"))
        assertTrue(text, text.contains("за компьютером 4 ч 50 мин · думскроллинг на ПК 25 мин · приёмов пищи 3"))
        assertFalse(text, text.contains("YouTube"))
    }

    @Test
    fun todayAndWeekCarryTheSummaryLines() {
        assertTrue(texts(say("/today")).single().contains("Сводка с компьютера за 24.11:"))
        assertTrue(texts(say("/week")).single().contains("Сводки с компьютера (6 дн., последняя за 24.11):"))
    }

    @Test
    fun staleSummariesAreLabelled() {
        data.summaryRows = EvalFixture.summaries.filter { it.date <= "2026-11-23" }
        val text = texts(say("/daily")).single()
        assertTrue(text, text.contains("Сводки с компьютера за 23.11 (новее нет):"))
    }

    @Test
    fun weeklyAveragesTheWeek() {
        val text = texts(say("/weekly")).single()
        assertTrue(text, text.contains("Неделя с 23 ноября"))
        assertTrue(text, text.contains("Сводки с компьютера (6 дн., последняя за 24.11):"))
        assertTrue(text, text.contains("сон в среднем 6 ч 41 мин"))
    }

    @Test
    fun oldFullNodeButtonsStillAnswer() {
        assertTrue(texts(press("report:daily:x")).single().startsWith("Сегодня"))
        assertEquals(BotTexts.DEFERRED_HEALTH, (press("weight:x:y").single() as Outgoing.CallbackAnswer).text)
        assertTrue(texts(press("cmd:week")).single().startsWith("Неделя"))
    }

    // --- views (stage 6 §4) ----------------------------------------------------

    @Test
    fun todayWeekAndReportButtonsAreViews() {
        say("/today")
        say("/week@LifeOpsBot")
        press("cmd:today")
        press("cmd:week")
        press("report:daily:x")
        press("report:weekly:x")
        assertEquals(
            listOf(ViewKind.BOT_TODAY, ViewKind.BOT_WEEK, ViewKind.BOT_TODAY, ViewKind.BOT_WEEK, ViewKind.BOT_REPORT_BUTTON, ViewKind.BOT_REPORT_BUTTON),
            actions.viewed,
        )
    }

    @Test
    fun otherCommandsAndOtherChatsAreNoViews() {
        say("/month")
        say("/pending")
        say("/today", chat = 7)
        press("report:daily:x", chat = 7)
        assertTrue(actions.viewed.isEmpty())
    }

    // --- check-ins (ADR-0013) ------------------------------------------------

    @Test
    fun pauseSurveyTakesDaysAndZeroResumes() {
        assertEquals("Опросы на паузе до 26.11 включительно, вернутся 27.11.", texts(say("/pause_survey 2")).single())
        assertEquals(listOf(2), actions.pauses)
        assertEquals(BotTexts.CHECK_INS_RESUMED, texts(say("/pause_survey 0")).single())
        assertEquals(listOf(2, 0), actions.pauses)
        listOf("/pause_survey", "/pause_survey x", "/pause_survey -1", "/pause_survey 400").forEach {
            assertEquals(BotTexts.PAUSE_SURVEY_HINT, texts(say(it)).single())
        }
        assertEquals(listOf(2, 0), actions.pauses)
        assertTrue(BotTexts.HELP.contains("/pause_survey"))
    }

    @Test
    fun checkInButtonsAnswerAndMarkTheChoice() {
        val buttons = listOf(listOf(TgButton("•4•", "ci:2611250:m:4")))
        actions.checkInReply = CheckInPress.Saved(CheckInScale.MOOD, 4, buttons)
        val out = bot.handle(TgUpdate(1, callback = TgCallback("cb", owner, "ci:2611250:m:4", messageId = 77)))
        assertEquals(listOf(Outgoing.CallbackAnswer("cb", "Настроение: 4"), Outgoing.EditButtons(owner, 77, buttons)), out)
        assertEquals(listOf("ci:2611250:m:4"), actions.checkInPresses)

        actions.checkInReply = CheckInPress.Completed
        val done = bot.handle(TgUpdate(2, callback = TgCallback("cb2", owner, "ci:2611250:s:1", messageId = 77)))
        assertEquals(listOf(Outgoing.CallbackAnswer("cb2", BotTexts.CHECK_IN_DONE), Outgoing.EditButtons(owner, 77, emptyList())), done)

        actions.checkInReply = CheckInPress.Closed
        assertEquals(listOf(Outgoing.CallbackAnswer("cb3", "Опрос закрыт")), bot.handle(TgUpdate(3, callback = TgCallback("cb3", owner, "ci:2611250:s:1"))))
    }

    @Test
    fun checkInPrefixDoesNotCollideWithOtherButtons() {
        // Answers, questions and menu buttons keep their own routes.
        val prefixes = listOf("a", "q", "cmd", "report", "meal", "mk", "weight", "sleep", "fb", "iv", "menu", TrainingBot.PREFIX, WaterBot.PREFIX)
        assertFalse(CheckIns.PREFIX in prefixes)
        assertEquals(prefixes.size, prefixes.toSet().size)
        press("q:none:0")
        press("cmd:today")
        assertTrue(actions.checkInPresses.isEmpty())
    }
}
