package kz.lifeops.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate

/** Collected data on the phone (ADR-0012): the keep window, the push, the v9 schema. */
class CollectedTest {
    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_800_000_000_000L
    private val today = LocalDate.of(2026, 12, 10)

    private fun record(id: String, kind: String = "test_view", at: Long = now) =
        CollectedRecord(id = id, kind = kind, occurredAtMillis = at, payload = """{"n":1}""")

    // --- the phone keep window --------------------------------------------

    @Test fun aSyncedRecordOlderThanTheKeepWindowIsPruned() {
        assertTrue(KeepWindow.prunable(synced = true, syncedAtMillis = now - 15 * day, nowMillis = now))
        assertTrue(KeepWindow.prunable(synced = true, syncedAtMillis = now - 14 * day - 1, nowMillis = now))
    }

    @Test fun aSyncedRecordWithinTheKeepWindowIsKept() {
        assertFalse(KeepWindow.prunable(synced = true, syncedAtMillis = now - 14 * day, nowMillis = now))
        assertFalse(KeepWindow.prunable(synced = true, syncedAtMillis = now - 1 * day, nowMillis = now))
    }

    @Test fun anUnsyncedRecordIsKeptAtAnyAge() {
        assertFalse(KeepWindow.prunable(synced = false, syncedAtMillis = null, nowMillis = now))
        // Even with a stray stamp, unsynced means kept.
        assertFalse(KeepWindow.prunable(synced = false, syncedAtMillis = now - 400 * day, nowMillis = now))
    }

    @Test fun theCutoffIsFourteenDaysBeforeNow() {
        assertEquals(14L, KeepWindow.DAYS)
        assertEquals(now - 14 * day, KeepWindow.cutoff(now))
    }

    // --- push -------------------------------------------------------------

    @Test fun collectedRecordsArePushedAndMarkedSyncedWhenAcknowledged() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        replica.collect(record("v1"))
        replica.collect(record("v2"))
        val report = SyncSession(replica, remote) { now }.run(today)

        assertEquals(listOf("v1", "v2"), remote.collectedReceived.keys.toList())
        assertEquals(2, report.collected)
        assertTrue(replica.collected.values.all { it.syncedAtMillis == now })
        assertTrue(replica.unsyncedCollected(0, 10).isEmpty())
    }

    @Test fun anIdCollectedTwiceIsStoredOnce() {
        val replica = MemoryReplica()
        assertTrue(replica.collect(record("v1")))
        assertFalse(replica.collect(record("v1")))
        assertEquals(1, replica.collected.size)
    }

    @Test fun aPageWhoseAnswerWasLostIsSentAgainAndStoredOnce() {
        val replica = MemoryReplica()
        val remote = MemoryRemote().apply { failPush = 1 }
        replica.collect(record("v1"))
        try {
            SyncSession(replica, remote) { now }.run(today)
            fail("the push should fail")
        } catch (expected: ServerException) {
        }
        // The full node stored it, but the phone never heard: still unsynced.
        assertEquals(listOf("v1"), replica.unsyncedCollected(0, 10).map { it.id })

        SyncSession(replica, remote) { now + 1 }.run(today)
        assertEquals(1, remote.collectedReceived.size)
        assertEquals(now + 1, replica.collected.getValue("v1").syncedAtMillis)
    }

    @Test fun aSyncCutOffMidwayResumesWithThePagesNotYetAcknowledged() {
        val replica = MemoryReplica()
        val total = SyncSession.PAGE_SIZE * 2 + 50
        (1..total).forEach { replica.collect(record("r$it")) }
        val remote = MemoryRemote().apply { failPush = 2 }
        try {
            SyncSession(replica, remote) { now }.run(today)
            fail("the second push should fail")
        } catch (expected: ServerException) {
        }
        // The first page is acknowledged and synced; the rest waits.
        assertEquals(total - SyncSession.PAGE_SIZE, replica.collected.values.count { it.syncedAtMillis == null })

        remote.failPush = null
        SyncSession(replica, remote) { now }.run(today)
        assertEquals(total, remote.collectedReceived.size)
        assertTrue(replica.collected.values.all { it.syncedAtMillis != null })
    }

    @Test fun aKindTheFullNodeDoesNotStoreStaysUnsyncedAndDoesNotLoop() {
        val replica = MemoryReplica()
        (1..SyncSession.PAGE_SIZE + 10).forEach { replica.collect(record("s$it", kind = "stay")) }
        replica.collect(record("v1"))
        val remote = MemoryRemote().apply { collectedKinds = setOf("test_view") }
        SyncSession(replica, remote) { now }.run(today)

        assertEquals(setOf("v1"), remote.collectedReceived.keys)
        assertEquals(SyncSession.PAGE_SIZE + 10, replica.unsyncedCollected(0, 1000).size)
        // Two pages of collected records, each sent once, then the pull.
        assertEquals(listOf("push", "push", "pull"), remote.calls)
    }

    @Test fun recordsCollectedWithNewIdsAreDistinct() {
        val first = CollectedRecord.new("test_view", now, "{}")
        val second = CollectedRecord.new("test_view", now, "{}")
        assertNotEquals(first.id, second.id)
        assertEquals(0L, first.seq)
    }

    // --- wire ---------------------------------------------------------------

    @Test fun thePushCarriesASectionPerKindWithTheDataAsAnObject() {
        val json = ServerClient.collectedJson(
            listOf(record("v1"), record("s1", kind = "stay"), record("v2", at = 0)),
        ) { "t$it" }
        assertEquals(setOf("test_view", "stay"), json.keySet())
        val views = json.getJSONArray("test_view")
        assertEquals(2, views.length())
        assertEquals("v1", views.getJSONObject(0).getString("id"))
        assertEquals("t$now", views.getJSONObject(0).getString("occurred_at"))
        assertEquals(1, views.getJSONObject(0).getJSONObject("data").getInt("n"))
    }

    @Test fun aMalformedPayloadIsSentAsAnEmptyObject() {
        val json = ServerClient.collectedJson(listOf(CollectedRecord("x", "test_view", now, "not json"))) { "t" }
        assertEquals(0, json.getJSONArray("test_view").getJSONObject(0).getJSONObject("data").length())
    }

    @Test fun theAnswerNamesTheAcknowledgedIdsAndAnOlderFullNodeNone() {
        val answer = JSONObject("""{"collected":{"received":2,"acknowledged":["v1"],"rejected":[],"deferred":["stay"]}}""")
        assertEquals(setOf("v1"), ServerClient.acknowledged(answer))
        assertEquals(emptySet<String>(), ServerClient.acknowledged(JSONObject("""{"meals":{"received":0}}""")))
    }

    // --- the v8 -> v9 upgrade ---------------------------------------------

    @Test fun theDatabaseIsAtLeastVersionNine() {
        assertTrue(Store.VERSION >= 9)
    }

    @Test fun theV9UpgradeOnlyAddsSoEveryV8RowIsKept() {
        val v8Tables = listOf(
            "notifications", "transactions", "merchant_rules", "category_usage", "seen_packages", "categories", "budgets",
            "sync_state", "daily_summaries", "statements", "meals", "pseudonyms", "chat_messages", "bot_state", "accounts", "questions",
        )
        assertTrue(CollectedSchema.V9.isNotEmpty())
        CollectedSchema.V9.forEach { statement ->
            val sql = statement.trim().replace(Regex("\\s+"), " ").uppercase()
            assertTrue(sql, sql.startsWith("CREATE TABLE IF NOT EXISTS COLLECTED_RECORDS ") || sql.startsWith("CREATE INDEX IF NOT EXISTS "))
            listOf("DROP ", "DELETE ", "UPDATE ", "ALTER ", "INSERT ", "REPLACE ").forEach { assertFalse(sql, sql.contains(it)) }
            // No statement touches a table v8 already has.
            v8Tables.forEach { table -> assertFalse("$table in $sql", Regex("\\b${table.uppercase()}\\b").containsMatchIn(sql)) }
        }
    }

    @Test fun theV9TableHasThePhoneIdTheKindAndTheSyncState() {
        val table = CollectedSchema.V9.first().replace(Regex("\\s+"), " ")
        listOf("id TEXT NOT NULL UNIQUE", "kind TEXT NOT NULL", "occurred_at INTEGER NOT NULL", "payload TEXT NOT NULL",
            "synced INTEGER NOT NULL DEFAULT 0", "synced_at INTEGER").forEach { assertTrue(it, table.contains(it)) }
    }
}
