package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Data minimisation (ADR-0008): what leaves the phone for the model. The
 * notifications are the real wordings captured on the phone in November 2026
 * (see ParserTest), read into operations the way Ledger does it.
 */
class MinimiseTest {
    private val zone: ZoneId = ZoneOffset.ofHours(5)
    private val book = CategoryBook(Categories.SEED)
    private val at = LocalDate.of(2026, 11, 24).atTime(13, 5).atZone(zone).toInstant().toEpochMilli()

    private val kaspi = CapturedNotification(
        key = "nk-kaspi-1",
        packageName = "kz.kaspi.mobile",
        title = "Kaspi Gold",
        body = "Покупка: 650 ₸\nIP KAMAL\nДоступно: 849,78 ₸",
        postedAtMillis = at,
        capturedAtMillis = at,
    )
    private val freedom = CapturedNotification(
        key = "nk-freedom-1",
        packageName = "kz.freedom.bank",
        title = "Покупка Ip\"saliev r.a.\"",
        body = "-5 000 ₸\nДоступно 11 587,45 ₸",
        postedAtMillis = at + 60_000,
        capturedAtMillis = at + 60_000,
    )
    private val transfer = CapturedNotification(
        key = "nk-kaspi-2",
        packageName = "kz.kaspi.mobile",
        title = "Kaspi.kz",
        body = "Перевод 5 000 ₸ Ерлан Б.",
        postedAtMillis = at + 120_000,
        capturedAtMillis = at + 120_000,
    )
    private val card = CapturedNotification(
        key = "nk-halyk-1",
        packageName = "kz.halyk.onlinebank",
        title = "",
        body = "Карта *1234 500 ₸ покупка SMALL",
        postedAtMillis = at + 180_000,
        capturedAtMillis = at + 180_000,
    )

    /** What Ledger.build does, without the database. */
    private fun read(n: CapturedNotification, note: String = ""): Tx {
        val op = Parser.parse(n.title, n.body)!!
        return Tx(
            id = n.key, notificationKey = n.key, packageName = n.packageName, occurredAtMillis = n.postedAtMillis,
            amountMinor = op.amountMinor, currency = op.currency, direction = op.direction, kind = op.kind,
            merchant = op.merchant, category = book.guess(op.kind, op.direction, op.merchant + " " + n.body),
            note = note, state = TxState.AUTO, updatedAtMillis = at,
        )
    }

    private fun context(pseudonyms: Pseudonyms = MemoryPseudonyms()) = MinimiseContext(book, pseudonyms, zone)

    private fun operations(vararg txs: Tx, pseudonyms: Pseudonyms = MemoryPseudonyms()): String =
        Minimise.apply(ToolData.Operations(txs.toList(), truncated = false), context(pseudonyms))

    @Test
    fun kaspiBalanceDoesNotLeak() {
        val out = operations(read(kaspi))
        assertFalse(out, out.contains("Доступно", ignoreCase = true))
        assertFalse(out, out.contains("849"))
        val op = JSONObject(out).getJSONArray("operations").getJSONObject(0)
        assertEquals(650, op.getInt("amount"))
        assertEquals("KZT", op.getString("currency"))
        assertEquals("IP KAMAL", op.getString("merchant"))
        assertEquals("2026-11-24T13:05", op.getString("time"))
    }

    @Test
    fun freedomBalanceDoesNotLeak() {
        val out = operations(read(freedom))
        assertFalse(out, out.contains("Доступно", ignoreCase = true))
        assertFalse(out, out.contains("11 587") || out.contains("11587"))
        assertEquals(5000, JSONObject(out).getJSONArray("operations").getJSONObject(0).getInt("amount"))
    }

    @Test
    fun noNotificationTextKeysDeviceOrPackageLeaves() {
        val txs = arrayOf(read(kaspi), read(freedom), read(transfer), read(card))
        val out = operations(*txs)
        listOf(kaspi, freedom, transfer, card).forEach { n ->
            assertFalse(out, out.contains(n.key))
            assertFalse(out, out.contains(n.packageName))
            if (n.body.isNotBlank()) assertFalse(out, out.contains(n.body))
        }
        assertFalse(out, out.contains("kz.", ignoreCase = false))
    }

    @Test
    fun cardFragmentsAreRemovedFromMerchantAndNote() {
        val tx = read(card).copy(merchant = "SMALL *1234", note = "оплатил картой 4400 43** **** 9876, *5521")
        val out = operations(tx)
        listOf("1234", "4400", "9876", "5521", "**").forEach { assertFalse("$it in $out", out.contains(it)) }
        val op = JSONObject(out).getJSONArray("operations").getJSONObject(0)
        assertEquals("SMALL", op.getString("merchant"))
        assertTrue(op.getString("note").startsWith("оплатил картой"))
    }

    @Test
    fun balanceWordingInANoteIsCut() {
        val out = operations(read(kaspi, note = "обед. Доступно: 12 000 ₸"))
        assertFalse(out, out.contains("12 000"))
        assertEquals("обед.", JSONObject(out).getJSONArray("operations").getJSONObject(0).getString("note"))
    }

    @Test
    fun transferToAPersonGetsAPseudonymTheSameEachTime() {
        val pseudonyms = MemoryPseudonyms()
        val first = JSONObject(operations(read(transfer), pseudonyms = pseudonyms)).getJSONArray("operations").getJSONObject(0)
        val again = read(transfer).copy(id = "nk-kaspi-3", occurredAtMillis = at + 86_400_000)
        val second = JSONObject(operations(again, pseudonyms = pseudonyms)).getJSONArray("operations").getJSONObject(0)
        assertEquals("Человек 1", first.getString("merchant"))
        assertEquals(first.getString("merchant"), second.getString("merchant"))
        assertFalse(operations(read(transfer), pseudonyms = pseudonyms).contains("Ерлан"))
    }

    @Test
    fun differentPeopleGetDifferentPseudonyms() {
        val pseudonyms = MemoryPseudonyms()
        val other = read(transfer).copy(id = "x", merchant = "Айгерим С.")
        val out = JSONObject(operations(read(transfer), other, pseudonyms = pseudonyms)).getJSONArray("operations")
        assertNotEquals(out.getJSONObject(0).getString("merchant"), out.getJSONObject(1).getString("merchant"))
        assertFalse(out.toString().contains("Айгерим"))
    }

    @Test
    fun pseudonymsSurviveAcrossConversations() {
        // The mapping is kept on the phone, not per conversation: a second
        // context over the same store gives the same name.
        val store = MemoryPseudonyms()
        val a = operations(read(transfer), pseudonyms = store)
        val b = operations(read(transfer), pseudonyms = store)
        assertEquals(JSONObject(a).getJSONArray("operations").getJSONObject(0).getString("merchant"),
            JSONObject(b).getJSONArray("operations").getJSONObject(0).getString("merchant"))
    }

    @Test
    fun incomingTransferFromAPersonIsPseudonymised() {
        val incoming = CapturedNotification("nk-in", "kz.kaspi.mobile", "Kaspi Gold", "Пополнение: 10 000 ₸\nАйгерим С.", at, at)
        val out = operations(read(incoming))
        assertFalse(out, out.contains("Айгерим"))
        assertTrue(out, out.contains("Человек 1"))
    }

    @Test
    fun ownTransferNamesNoAccount() {
        val own = read(transfer).copy(category = Categories.OWN_TRANSFER, merchant = "Freedom Bank *7788")
        val op = JSONObject(operations(own)).getJSONArray("operations").getJSONObject(0)
        assertEquals("свой счёт", op.getString("merchant"))
        assertFalse(op.toString().contains("7788"))
    }

    @Test
    fun spendingSummaryCarriesNoTransferNames() {
        val txs = listOf(read(kaspi), read(transfer))
        val report = Report.build(txs, emptyList(), LocalDate.of(2026, 11, 24), LocalDate.of(2026, 11, 25), zone)
        val out = Minimise.apply(ToolData.Spending("сегодня", report, emptyList()), context())
        assertFalse(out, out.contains("Ерлан"))
        val json = JSONObject(out)
        assertEquals(5650, json.getInt("spent"))
        assertEquals("Переводы людям", json.getJSONArray("by_category").getJSONObject(0).getString("category"))
        assertEquals(5000, json.getJSONArray("by_category").getJSONObject(0).getInt("amount"))
    }

    @Test
    fun dailySummariesKeepOnlyAggregates() {
        val payload = """
            {"date":"2026-11-23","event_count":412,"report":{"title":"День","summary":"Сидел в YouTube до 2 ночи",
             "lines":["Окно: Telegram — переписка с Ерланом"]},"signals":{"late_screen":"youtube.com"},
             "sleep":{"session_count":1,"total_min":412},"activity":{"active_min":300,"afk_min":60,"coding_min":120,
             "work_min":200,"browser_min":90,"doomscrolling_min":25,"window_event_count":5000,
             "category_minutes":{"work":200}},"health":{"steps":8450,"sleep_minutes":405,"resting_heart_rate_bpm":58.0},
             "nutrition":{"meal_count":3},"weight":{"latest_kg":91.8,"latest_at":"2026-11-23T07:00:00Z"}}
        """.trimIndent()
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-11-23", payload))), context())
        listOf("YouTube", "youtube", "Telegram", "Ерлан", "late_screen", "event_count", "window_event_count").forEach {
            assertFalse("$it in $out", out.contains(it))
        }
        val day = JSONObject(out).getJSONArray("days").getJSONObject(0)
        assertEquals("2026-11-23", day.getString("date"))
        assertEquals(412, day.getInt("sleep_min"))
        assertEquals(8450, day.getInt("steps"))
        assertEquals(25, day.getInt("doomscrolling_min"))
        assertEquals(3, day.getInt("meals"))
        assertEquals(91.8, day.getDouble("weight_kg"), 0.001)
    }

    /**
     * Health Connect (stage 6): only the day's totals reach the model, even if
     * a summary ever carried per-sample data, writers or packages.
     */
    @Test
    fun healthTotalsPassButNoSamplesWritersOrPackages() {
        val payload = """
            {"date":"2026-12-09","sleep":{"session_count":1,"total_min":431},
             "health":{"steps":9120,"sleep_minutes":431,"resting_heart_rate_bpm":56.5,"workout_minutes":40,"weight_kg":80.9,
               "writer":"com.ringconn.app","samples":[{"time":"2026-12-09T03:00:00Z","bpm":51}],
               "stages":[{"stage":"deep","start":"2026-12-08T19:00:00Z","end":"2026-12-08T20:00:00Z"}],
               "sources":{"sleep":"com.ringconn.app","steps":"com.sec.android.app.shealth"}},
             "collected":{"health_records":[{"hc_id":"abc","writer":"com.huawei.health","value":80.9}]}}
        """.trimIndent()
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-12-09", payload))), context())

        listOf("ringconn", "shealth", "huawei", "com.", "samples", "bpm", "stages", "deep", "hc_id", "writer", "sources", "health_records")
            .forEach { assertFalse("$it in $out", out.contains(it)) }
        val day = JSONObject(out).getJSONArray("days").getJSONObject(0)
        assertEquals(431, day.getInt("sleep_min"))
        assertEquals(9120, day.getInt("steps"))
        assertEquals(56.5, day.getDouble("resting_hr"), 0.001)
        assertEquals(40, day.getInt("workout_min"))
        assertEquals(80.9, day.getDouble("weight_kg"), 0.001)
    }

    @Test
    fun screenTimeReachesTheModelAsTotalsWithoutPackages() {
        // A full node that one day adds per-package detail to the summary
        // still sends the model only the named totals.
        val payload = """
            {"date":"2026-12-10","collected":{"screen_time":{"phone_min":185,"screen_on_min":210,"unlocks":64,
             "longest_session_min":48,"by_package":{"org.telegram.messenger":95,"com.instagram.android":40},
             "longest_package":"com.instagram.android"}},"report":{"lines":["Instagram 40 мин"]}}
        """.trimIndent()
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-12-10", payload))), context())
        listOf("telegram", "instagram", "Instagram", "by_package", "longest_package", "org.", "com.").forEach {
            assertFalse("$it in $out", out.contains(it))
        }
        val day = JSONObject(out).getJSONArray("days").getJSONObject(0)
        assertEquals(185, day.getInt("phone_min"))
        assertEquals(210, day.getInt("phone_screen_on_min"))
        assertEquals(64, day.getInt("phone_unlocks"))
        assertEquals(48, day.getInt("phone_longest_session_min"))
    }

    @Test
    fun appGroupMinutesReachTheModelByGroupIdOnlyNeverAPackage() {
        // group_min as the full node sends it (ticket 07), plus what must not
        // pass: a package used as a key, the system group, a broken value.
        val payload = """
            {"date":"2026-12-10","collected":{"screen_time":{"phone_min":185,
             "group_min":{"social":40,"video":25,"messengers":95,"system":6,
              "com.instagram.android":40,"org.telegram.messenger":95,"games":"много"}}}}
        """.trimIndent()
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-12-10", payload))), context())
        listOf("instagram", "telegram", "com.", "org.", "system", "много").forEach {
            assertFalse("$it in $out", out.contains(it))
        }
        val groups = JSONObject(out).getJSONArray("days").getJSONObject(0).getJSONObject("phone_group_min")
        assertEquals(setOf("social", "video", "messengers"), groups.keys().asSequence().toSet())
        assertEquals(40, groups.getInt("social"))
        assertEquals(95, groups.getInt("messengers"))
    }

    @Test
    fun placesReachTheModelAsMinutesPerPlaceOnly() {
        // A full node that one day adds a timeline or tag ids to the summary
        // still sends the model only minutes per place and home time.
        val payload = """
            {"date":"2026-12-10","collected":{"places":{"minutes_by_place":{"кровать":465,"кухня":50,"рабочий стол":180},
             "home_min":840,"stays":[{"tag_id":"q7k2m9x4","place":"кухня","started_at":"2026-12-10T08:00:00Z"}],
             "tag_ids":["q7k2m9x4"]}},"report":{"lines":["кухня 08:00–08:30"]}}
        """.trimIndent()
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-12-10", payload))), context())
        listOf("q7k2m9x4", "tag_id", "stays", "started_at", "08:00", "T08").forEach {
            assertFalse("$it in $out", out.contains(it))
        }
        val day = JSONObject(out).getJSONArray("days").getJSONObject(0)
        val places = day.getJSONObject("place_minutes")
        assertEquals(setOf("кровать", "кухня", "рабочий стол"), places.keys().asSequence().toSet())
        assertEquals(465, places.getInt("кровать"))
        assertEquals(50, places.getInt("кухня"))
        assertEquals(180, places.getInt("рабочий стол"))
        // The agreed rule for places is minutes per place only: home time stays
        // in the summary and the reports, not in what the model gets.
        assertFalse(out, out.contains("home"))
        assertFalse(out, out.contains("840"))
    }

    @Test
    fun aDayWithoutPlacesSendsNoPlaceFields() {
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-12-10", """{"date":"2026-12-10","collected":{}}"""))), context())
        assertFalse(out.contains("place_minutes"))
        assertFalse(out.contains("home_min"))
    }

    @Test
    fun eveningPhoneReachesTheModelAsATotalOnly() {
        val payload = """
            {"date":"2026-12-10","collected":{"screen_time":{"phone_min":185,"evening_phone_min":42,
             "evening_sessions":[{"package":"com.instagram.android","started_at":"2026-12-10T22:05:00+05:00"}]}}}
        """.trimIndent()
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-12-10", payload))), context())
        listOf("instagram", "com.", "evening_sessions", "22:05", "started_at").forEach {
            assertFalse("$it in $out", out.contains(it))
        }
        assertEquals(42, JSONObject(out).getJSONArray("days").getJSONObject(0).getInt("phone_evening_min"))
    }

    @Test
    fun aDayWithoutScreenTimeSendsNoPhoneFields() {
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-12-10", """{"date":"2026-12-10"}"""))), context())
        assertFalse(out.contains("phone_"))
    }

    @Test
    fun brokenSummaryPayloadYieldsADateOnly() {
        val out = Minimise.apply(ToolData.Summaries(listOf(DailySummaryRow("2026-11-23", "not json Доступно 5 000"))), context())
        val days = JSONObject(out).getJSONArray("days")
        assertEquals(1, days.length())
        assertFalse(out.contains("Доступно"))
    }

    @Test
    fun categoriesListIsLabelsOnly() {
        val out = Minimise.apply(ToolData.CategoryList(book), context())
        val arr: JSONArray = JSONObject(out).getJSONArray("categories")
        assertTrue(arr.length() >= 10)
        assertTrue(out.contains("Продукты"))
        assertFalse(out.contains("magnum"))
    }
}
