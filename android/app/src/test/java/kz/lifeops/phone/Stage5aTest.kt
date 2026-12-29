package kz.lifeops.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Stage 5a on the phone: wire format, statement state, questions. Synthetic data only. */
class Stage5aTest {
    private val zone: ZoneId = ZoneId.of("Asia/Almaty")
    private fun iso(millis: Long) = java.time.Instant.ofEpochMilli(millis).toString()

    private fun tx(id: String, amount: Long = 100_00, day: Int = 20, confirmed: Boolean = false, pkg: String = "kz.kaspi.mobile") = Tx(
        id = id, notificationKey = id, packageName = pkg,
        occurredAtMillis = LocalDate.of(2026, 11, day).atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        amountMinor = amount, currency = "KZT", direction = Direction.OUTFLOW, kind = Kind.PURCHASE, merchant = "SHOP",
        category = "groceries", note = "", state = TxState.AUTO, updatedAtMillis = 1_000, statementConfirmed = confirmed,
    )

    private fun account(covered: String?, tracked: String = "true", statements: Int = 1, stale: Int = 0) = Account(
        "acc-1", "Kaspi Gold *1111", "kaspi", "Kaspi Gold", "debit", true, tracked, null, covered, null, null, 0, 0, emptyList(), stale > 0, stale, statements, 0,
    )

    // --- wire format ---------------------------------------------------------

    @Test fun unknownFieldsAreKeptAndSentBackUnchanged() {
        val pulled = JSONObject("""{"id":"t1","amount_minor":5,"state_reason":"statement_vanished","device_id":"galaxy","parser_version":"kaspi/1","future":{"a":[1,2]}}""")
        val extra = TxWire.extraOf(pulled)
        val sent = ServerClient.txJson(tx("t1").copy(extra = extra), ::iso)
        assertEquals("statement_vanished", sent.getString("state_reason"))
        assertEquals("kaspi/1", sent.getString("parser_version"))
        assertEquals("galaxy", sent.getString("device_id"))
        assertEquals("""{"a":[1,2]}""", sent.getJSONObject("future").toString())
        // A known field is never overridden by a kept one.
        val sneaky = ServerClient.txJson(tx("t1").copy(extra = """{"amount_minor":999}"""), ::iso)
        assertEquals(100_00L, sneaky.getLong("amount_minor"))
    }

    @Test fun newFieldsTravel() {
        val sent = ServerClient.txJson(
            tx("t1").copy(source = TxSource.STATEMENT, accountId = "acc-1", statementConfirmed = true, timeKnown = false, localDate = "2026-11-24", categorySetBy = "reconcile", accountHint = "Gold"),
            ::iso,
        )
        assertEquals("statement", sent.getString("source"))
        assertEquals("acc-1", sent.getString("account_id"))
        assertTrue(sent.getBoolean("statement_confirmed"))
        assertFalse(sent.getBoolean("time_known"))
        assertEquals("2026-11-24", sent.getString("local_date"))
        assertEquals("reconcile", sent.getString("category_set_by"))
        assertEquals("Gold", sent.getString("account_hint"))
    }

    @Test fun appVersionMatchesTheBuild() {
        val gradle = File("build.gradle.kts").readText()
        val versionName = Regex("""versionName\s*=\s*"([^"]+)"""").find(gradle)!!.groupValues[1]
        assertEquals(versionName, ServerClient.APP_VERSION)
    }

    @Test fun conflictFromTheFullNodeReadsAsUpdateTheApp() {
        val status = ServerStatus.forHttp(409, """{"error":{"code":"app_too_old","message":"обновите приложение до 0.8.0"}}""")
        assertTrue(status.message.contains("обновить приложение"))
        assertFalse(status.retryable)
    }

    // --- days and morning lines --------------------------------------------------

    @Test fun statementOperationsGroupByLocalDate() {
        val fromStatement = tx("s1").copy(timeKnown = false, localDate = "2026-11-18")
        assertEquals(LocalDate.of(2026, 11, 18), fromStatement.day(zone))
        assertEquals(LocalDate.of(2026, 11, 20), tx("n1").day(zone))
    }

    @Test fun confirmedXOfYCountsOnlyClosedWindows() {
        val accounts = listOf(account(covered = "2026-11-24"))
        val week = listOf(tx("a", day = 20, confirmed = true), tx("b", day = 21), tx("c", day = 23), tx("d", day = 20, pkg = "manual"))
        // Day 23 + 3 is after the coverage; the manual one has no bank.
        assertEquals(1 to 2, StatementLines.confirmed(week, accounts, zone))
        val lines = StatementLines.build(week, accounts, openQuestions = 2, skewMillis = 3 * 60_000, today = LocalDate.of(2026, 11, 26), zone = zone)
        assertTrue(lines.contains("Подтверждено выпиской 1 из 2"))
        assertTrue(lines.any { it.startsWith("Вопросов по выпискам: 2") })
        assertTrue(lines.any { it.startsWith("Часы телефона расходятся") })
    }

    @Test fun morningLinesHideWhatDoesNotApply() {
        assertTrue(StatementLines.build(emptyList(), emptyList(), 0, 60_000, LocalDate.of(2026, 11, 26), zone).isEmpty())
        val old = StatementLines.build(emptyList(), listOf(account(covered = "2026-10-01", stale = 2), account(covered = null, tracked = "undecided", statements = 0)), 0, null, LocalDate.of(2026, 11, 26), zone)
        assertTrue(old.any { it.startsWith("Выписка Kaspi Gold *1111 покрывает до 01.10") })
        assertTrue(old.any { it.startsWith("2 выписки разобраны старой версией") })
        assertTrue(old.any { it.contains("отслеживать выписки") })
    }

    @Test fun oneMessagePerBatch() {
        val processed = account(covered = "2026-11-24").copy(lastBatchId = "statement-1", lastBatchStatus = "parsed", lastBatchNew = 5, lastBatchPending = 2)
        assertEquals("Выписка Kaspi Gold *1111: из выписки 5 новых операций, 2 ждут категорию.", batchMessage(processed))
        assertNull(batchMessage(processed.copy(lastBatchId = null)))
    }

    // --- categories ---------------------------------------------------------------

    @Test fun seedComesFromTheSharedCatalogue() {
        assertTrue(Categories.SEED.any { it.id == Categories.LOANS && it.label == "Кредиты и рассрочки" })
        assertEquals(Categories.SEED.map { it.sortOrder }, Categories.SEED.indices.map { it * 10 })
    }

    @Test fun sharedExamplesWithoutMcc() {
        val examples = JSONObject(File("../../categories/examples.json").readText()).getJSONArray("examples")
        val book = CategoryBook(Categories.SEED)
        for (i in 0 until examples.length()) {
            val example = examples.getJSONObject(i)
            val kind = Kind.valueOf(example.getString("kind").uppercase())
            val direction = Direction.valueOf(example.getString("direction").uppercase())
            val expected = example.getString("kotlin_category").ifEmpty { null }
            assertEquals(example.getString("merchant"), expected, book.guess(kind, direction, example.getString("merchant")))
        }
    }

    // --- parser -------------------------------------------------------------------

    @Test fun kaspiProductWordBecomesTheAccountHint() {
        assertEquals("Gold", Parser.parse("Kaspi Gold", "Покупка 1 500 ₸ SHOP")!!.accountHint)
        assertEquals("Red", Parser.parse("Покупка", "1 500 ₸ SHOP, Kaspi Red")!!.accountHint)
        assertNull(Parser.parse("Покупка", "1 500 ₸ SHOP")!!.accountHint)
    }

    // --- questions in the bot ---------------------------------------------------------

    @Test fun questionButtonsResolveToTheAnswer() {
        val question = Question("q-1", Question.VANISHED, listOf("stmt-1"), null, listOf("restore", "ok"), 1_000, null, null, 1_000)
        val data = CallbackCodes.question("q-1", 0)
        assertTrue(data.length < 64)
        assertEquals(question to "restore", CallbackCodes.resolveQuestion(data, listOf(question)))
        assertNull(CallbackCodes.resolveQuestion(CallbackCodes.question("q-2", 0), listOf(question)))
        assertNull(CallbackCodes.resolveQuestion(CallbackCodes.question("q-1", 5), listOf(question)))
    }

    @Test fun questionTextAndLabels() {
        val op = tx("stmt-1").copy(timeKnown = false, localDate = "2026-11-24", accountId = "acc-1")
        val question = Question("q-1", Question.VANISHED, listOf("stmt-1"), null, listOf("restore", "ok"), 1_000, null, null, 1_000)
        val text = BotTexts.question(question, { if (it == "stmt-1") op else null }, listOf(account("2026-11-24")), zone)
        assertTrue(text.startsWith("Этой операции нет в новой выписке"))
        assertTrue(text.contains("24.11") && text.contains("(Kaspi Gold *1111)"))
        assertEquals("Вернуть", BotTexts.optionLabel(question, "restore", { null }, emptyList(), zone))
        val ambiguous = question.copy(kind = Question.AMBIGUOUS, options = listOf("op:stmt-1", "none"), line = QuestionLine("2026-11-24", -100_00, "KZT", "SHOP", "Kaspi Gold"))
        val asked = BotTexts.question(ambiguous, { op }, emptyList(), zone)
        assertTrue(asked, asked.startsWith("В выписке: 24.11 · −") && asked.contains("SHOP (Kaspi Gold)") && asked.endsWith("Это одна из этих операций?"))
        assertEquals("Нет, другая", BotTexts.optionLabel(ambiguous, "none", { null }, emptyList(), zone))
        val own = question.copy(kind = Question.OWN_TRANSFER, options = listOf("yes", "yes_always", "no"))
        assertEquals(listOf("Да", "Да, и всегда так", "Нет"), own.options.map { BotTexts.optionLabel(own, it, { null }, emptyList(), zone) })
    }
}
