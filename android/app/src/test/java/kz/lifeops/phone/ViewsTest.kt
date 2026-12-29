package kz.lifeops.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Views (stage 6 §4): only the kind and the time, never what was on the screen. */
class ViewsTest {
    private class Log : CollectedLog {
        val records = mutableListOf<CollectedRecord>()
        override fun collect(record: CollectedRecord): Boolean { records += record; return true }
    }

    @Test fun aViewIsACollectedRecordOfKindView() {
        val log = Log()
        assertTrue(Views.record(log, ViewKind.APP_REPORT, atMillis = 1_800_000_000_000L))
        val record = log.records.single()
        assertEquals("view", record.kind)
        assertEquals(1_800_000_000_000L, record.occurredAtMillis)
        assertTrue(record.id.isNotBlank())
    }

    @Test fun thePayloadCarriesOnlyTheViewKind() {
        ViewKind.values().forEach { kind ->
            val payload = JSONObject(Views.payload(kind))
            assertEquals(setOf("view"), payload.keySet())
            assertEquals(kind.wire, payload.getString("view"))
            // A fixed vocabulary: lower-case words, no room for an amount, a name or a merchant.
            assertTrue(kind.wire, Regex("^[a-z_]+$").matches(kind.wire))
        }
    }

    @Test fun aSliceIsViewedWithoutItsContent() {
        val log = Log()
        Views.record(log, Views.of(Report.Slice.OfCategory("food")), 1L)
        Views.record(log, Views.of(Report.Slice.OfCategory(null)), 1L)
        Views.record(log, Views.of(Report.Slice.OfMerchant("MAGNUM 1 234 ₸")), 1L)
        Views.record(log, Views.of(Report.Slice.OfDay(LocalDate.of(2026, 12, 10))), 1L)
        assertEquals(
            listOf("app_category", "app_category", "app_merchant", "app_day"),
            log.records.map { JSONObject(it.payload).getString("view") },
        )
        log.records.forEach { record ->
            assertFalse(record.payload, record.payload.contains("food"))
            assertFalse(record.payload, record.payload.contains("MAGNUM"))
            assertFalse(record.payload, record.payload.contains("2026"))
        }
    }

    @Test fun aFailingLogNeverBreaksTheScreen() {
        val broken = object : CollectedLog { override fun collect(record: CollectedRecord): Boolean = error("disk full") }
        assertFalse(Views.record(broken, ViewKind.APP_ACCOUNT, 1L))
    }

    @Test fun theWireNamesAreTheFullNodesKinds() {
        assertEquals(
            listOf("app_report", "app_account", "app_category", "app_merchant", "app_day", "bot_today", "bot_week", "bot_report_button", "report_delivered"),
            ViewKind.values().map { it.wire },
        )
    }
}
