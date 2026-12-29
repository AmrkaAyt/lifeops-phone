package kz.lifeops.phone

import java.util.UUID

/**
 * One collected record (ADR-0012): a health record, an app session, a stay, a
 * check-in, a view. The phone is its only writer and nobody edits it, so it
 * is not versioned: it is written once, pushed until the full node
 * acknowledges its [id], then kept for the phone keep window and pruned.
 *
 * [payload] is the kind's own fields as JSON object text; each source owns
 * its shape. [seq] is the local order, assigned by the store (0 before).
 */
data class CollectedRecord(
    val id: String,
    val kind: String,
    val occurredAtMillis: Long,
    val payload: String,
    val seq: Long = 0,
) {
    companion object {
        /** A new record with an id generated here, which makes every repeat of its push harmless. */
        fun new(kind: String, occurredAtMillis: Long, payload: String) =
            CollectedRecord(UUID.randomUUID().toString(), kind, occurredAtMillis, payload)
    }
}

/**
 * Where a source puts what it collects: [Store] is the real one. Health
 * Connect, usage stats, check-ins, NFC stays and views each call [collect]
 * with their own kind; sync, acknowledgement and pruning are the same for all.
 */
interface CollectedLog {
    /** Stores a new record; false when its id is already there (stored once). */
    fun collect(record: CollectedRecord): Boolean
}

/**
 * The phone keep window (ADR-0012): a raw record stays until the full node
 * has it, and 14 days more. An unsynced record is never pruned, whatever its
 * age. [Store.pruneCollected] deletes exactly the rows [prunable] names.
 */
object KeepWindow {
    const val DAYS = 14L
    private const val DAY_MILLIS = 24 * 60 * 60 * 1000L

    /** Records synced before this moment are pruned. */
    fun cutoff(nowMillis: Long): Long = nowMillis - DAYS * DAY_MILLIS

    fun prunable(synced: Boolean, syncedAtMillis: Long?, nowMillis: Long): Boolean =
        synced && syncedAtMillis != null && syncedAtMillis < cutoff(nowMillis)
}

/**
 * The v9 schema: one local table for every collected kind. Additive only, so
 * a v8 database keeps every row (the upgrade runs these and nothing else).
 */
object CollectedSchema {
    val V9: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS collected_records (
            seq INTEGER PRIMARY KEY AUTOINCREMENT,
            id TEXT NOT NULL UNIQUE,
            kind TEXT NOT NULL,
            occurred_at INTEGER NOT NULL,
            payload TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            synced INTEGER NOT NULL DEFAULT 0,
            synced_at INTEGER
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS collected_records_unsynced_idx ON collected_records (synced, seq)",
        "CREATE INDEX IF NOT EXISTS collected_records_kind_idx ON collected_records (kind, occurred_at)",
    )
}
