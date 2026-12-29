package kz.lifeops.phone

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class CapturedNotification(
    val key: String,
    val packageName: String,
    val title: String,
    val body: String,
    val postedAtMillis: Long,
    val capturedAtMillis: Long,
)

object TxState {
    /** Waiting for the user to say what it was. */
    const val PENDING = "pending"
    /** Categorised without asking: a remembered merchant, or an inflow. */
    const val AUTO = "auto"
    /** The user answered or edited it. */
    const val ANSWERED = "answered"
    /** Not a real operation (a misread push). Kept so sync can propagate it. */
    const val DELETED = "deleted"
}

data class Tx(
    val id: String,
    val notificationKey: String?,
    val packageName: String,
    val occurredAtMillis: Long,
    val amountMinor: Long,
    val currency: String,
    val direction: Direction,
    val kind: Kind,
    val merchant: String,
    val category: String?,
    val note: String,
    val state: String,
    val updatedAtMillis: Long,
    /** Shared by the two sides of an own transfer (ADR-0004); null otherwise. */
    val transferPairId: String? = null,
    /** notification, statement or manual (stage 5a). */
    val source: String = if (packageName == "manual") TxSource.MANUAL else TxSource.NOTIFICATION,
    /** The account, set by reconciliation or chosen for a manual entry; null is cash or unknown. */
    val accountId: String? = null,
    /** A statement line confirms it («✓ выписка»). */
    val statementConfirmed: Boolean = false,
    /** False for operations made from a statement: [occurredAtMillis] is local noon of [localDate]. */
    val timeKnown: Boolean = true,
    val localDate: String? = null,
    /** "reconcile" when the full node set the category; cleared when the phone changes it. */
    val categorySetBy: String? = null,
    /** The product the notification named (Kaspi Gold, Red). */
    val accountHint: String? = null,
    /** The balance the notification printed after the operation (stage 5a2); null when none. */
    val balanceAfterMinor: Long? = null,
    /** Wire fields this build does not know, as a JSON object text, sent back unchanged. */
    val extra: String? = null,
)

data class SeenPackage(val packageName: String, val count: Int, val lastSeenMillis: Long)

/** A statement shared to the bot, kept raw until sync uploads it (ADR-0007). The phone never parses it. */
data class StoredStatement(
    val sha256: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val path: String,
    val receivedAtMillis: Long,
)

/**
 * The phone's own database. It is the primary copy of everything the phone
 * captures: the app works with no server at all. Sync copies rows marked
 * unsynced to the full node and applies what the full node changed
 * ([Replica], ADR-0002).
 */
class Store private constructor(context: Context) :
    SQLiteOpenHelper(context, "outbox.db", null, VERSION), Replica, CollectedLog, HealthState, ChatMemory, AiUsage, TrainingStore, PlanStore, WaterStore {

    private val appContext: Context = context

    override fun onCreate(db: SQLiteDatabase) {
        createSchemaV2(db)
        upgradeToV3(db)
        upgradeToV5(db)
        upgradeToV6(db)
        upgradeToV7(db)
        upgradeToV8(db)
        upgradeToV9(db)
        upgradeToV10(db)
        upgradeToV11(db)
        upgradeToV15(db)
        upgradeToV16(db)
        upgradeToV17(db)
        upgradeToV18(db)
        upgradeToV19(db)
        upgradeToV20(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v1 was a send-and-delete outbox. Its rows are notifications not
            // yet delivered; keep them as unsynced history.
            createSchemaV2(db)
            db.execSQL(
                """
                INSERT OR IGNORE INTO notifications (key, package_name, title, body, posted_at, captured_at, synced)
                SELECT key, package_name, title, body, posted_at, captured_at, 0 FROM outbox
                """.trimIndent()
            )
            db.execSQL("DROP TABLE IF EXISTS outbox")
        }
        if (oldVersion < 3) upgradeToV3(db)
        if (oldVersion < 4) refreshSeedKeywords(db)
        if (oldVersion < 5) upgradeToV5(db)
        if (oldVersion < 6) upgradeToV6(db)
        if (oldVersion < 7) upgradeToV7(db)
        if (oldVersion < 8) upgradeToV8(db)
        if (oldVersion < 9) upgradeToV9(db)
        if (oldVersion < 10) upgradeToV10(db)
        if (oldVersion < 11) upgradeToV11(db)
        if (oldVersion < 15) upgradeToV15(db)
        if (oldVersion < 16) upgradeToV16(db)
        if (oldVersion < 17) upgradeToV17(db)
        if (oldVersion < 18) upgradeToV18(db)
        if (oldVersion < 19) upgradeToV19(db)
        if (oldVersion < 20) upgradeToV20(db)
    }

    /** v11: Health Connect state (stage 6, ADR-0009). Additive only: two new tables. */
    private fun upgradeToV11(db: SQLiteDatabase) {
        HealthSchema.V11.forEach(db::execSQL)
    }

    /**
     * v15: app groups (ticket 07). Additive and self-contained: two new
     * tables holding only what the owner changed (a group's label and hidden
     * state, apps moved to another group); the catalogue is generated code.
     * Synced both ways (ADR-0002).
     */
    private fun upgradeToV15(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS app_groups (
                id TEXT PRIMARY KEY,
                label TEXT NOT NULL,
                hidden INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS app_assignments (
                package TEXT PRIMARY KEY,
                group_id TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    /**
     * v16: NFC tags and where the phone is (ticket 11). Additive and
     * self-contained: it needs nothing from v11–v15, so it runs on any
     * earlier version and keeps every row.
     */
    private fun upgradeToV16(db: SQLiteDatabase) {
        PresenceSchema.V16.forEach(db::execSQL)
    }

    /** v17: workouts, their sets, body measurements and chosen rungs. Additive only: four new tables; nothing syncs them yet. */
    private fun upgradeToV17(db: SQLiteDatabase) {
        TrainingSchema.V17.forEach(db::execSQL)
    }

    /**
     * v18: a body measurement's source. Additive only: three columns and an
     * index. The weight records still in the keep window are taken in here,
     * once; later ones come through [WeightIntake].
     */
    private fun upgradeToV18(db: SQLiteDatabase) {
        TrainingSchema.V18.forEach(db::execSQL)
        val held = db.rawQuery(
            "SELECT id, kind, occurred_at, payload, seq FROM collected_records WHERE kind = ? OR (kind = ? AND payload LIKE ?) ORDER BY seq",
            arrayOf(HealthWire.DELETION, HealthWire.RECORD, "%\"type\":\"${HealthType.WEIGHT.wire}\"%"),
        ).use { cursor -> cursor.map { CollectedRecord(it.getString(0), it.getString(1), it.getLong(2), it.getString(3), it.getLong(4)) } }
        ScaleWeights.held(held, java.time.ZoneId.systemDefault(), System.currentTimeMillis())
            .forEach { db.insertWithOnConflict("body_measurements", null, measurementValues(it), SQLiteDatabase.CONFLICT_IGNORE) }
    }

    /**
     * v19: the owner's programme as rows and the plan a set was done against.
     * Additive only: three tables and four columns. The tables are filled from
     * the built-in programme here and nowhere else, so a newer built-in one
     * never comes over the owner's rows. The helper runs a create or an upgrade
     * in one transaction with the version number: cut off, it starts anew.
     */
    private fun upgradeToV19(db: SQLiteDatabase) {
        TrainingSchema.V19.forEach(db::execSQL)
        PlanSql.write(PlanSql.IGNORE, PlanRows.builtIn(System.currentTimeMillis())).forEach { db.execSQL(it.sql, it.args.toTypedArray()) }
    }

    /** v20: glasses of water. Additive only: one new table; nothing syncs it. */
    private fun upgradeToV20(db: SQLiteDatabase) {
        TrainingSchema.V20.forEach(db::execSQL)
    }

    /** v9: collected data (stage 6, ADR-0012). Additive only: one new table, every v8 row kept. */
    private fun upgradeToV9(db: SQLiteDatabase) {
        CollectedSchema.V9.forEach(db::execSQL)
    }

    /**
     * v10: meals with the time eaten, kind and deleted state, edited on either
     * node (stage 6, ADR-0002). Additive only: every meal is kept. A meal so
     * far was eaten when logged; its kind is set from that time.
     */
    private fun upgradeToV10(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE meals ADD COLUMN eaten_at INTEGER")
        db.execSQL("ALTER TABLE meals ADD COLUMN kind TEXT")
        db.execSQL("ALTER TABLE meals ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE meals SET eaten_at = logged_at WHERE eaten_at IS NULL")
        val zone = java.time.ZoneId.systemDefault()
        val kinds = db.rawQuery("SELECT id, eaten_at FROM meals WHERE kind IS NULL", null).use { cursor ->
            cursor.map { it.getString(0) to MealKind.at(it.getLong(1), zone) }
        }
        kinds.forEach { (id, kind) -> db.execSQL("UPDATE meals SET kind = ? WHERE id = ?", arrayOf<Any>(kind.wire, id)) }
        db.execSQL("CREATE INDEX IF NOT EXISTS meals_eaten_idx ON meals (eaten_at DESC)")
    }

    /** v8: the balance a notification printed after the operation (stage 5a2). */
    private fun upgradeToV8(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN balance_after_minor INTEGER")
    }

    /**
     * v7: statements and reconciliation (stage 5a). Additive only. Operations
     * learn their source, account and statement state, and keep the wire
     * fields this build does not know. Accounts and questions come from the
     * full node; only a question's answer is written here. New standard
     * categories (Кредиты и рассрочки) are added; edited ones are untouched.
     */
    private fun upgradeToV7(db: SQLiteDatabase) {
        listOf(
            "source TEXT NOT NULL DEFAULT 'notification'",
            "account_id TEXT",
            "statement_confirmed INTEGER NOT NULL DEFAULT 0",
            "time_known INTEGER NOT NULL DEFAULT 1",
            "local_date TEXT",
            "category_set_by TEXT",
            "account_hint TEXT",
            "extra TEXT",
        ).forEach { db.execSQL("ALTER TABLE transactions ADD COLUMN $it") }
        db.execSQL("UPDATE transactions SET source = 'manual' WHERE package_name = 'manual'")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS accounts (
                id TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS questions (
                id TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                answer TEXT,
                answered_at INTEGER,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()
        )
        Categories.SEED.forEach { db.insertWithOnConflict("categories", null, it.toValues(), SQLiteDatabase.CONFLICT_IGNORE) }
    }

    /**
     * v6: the bot on the phone (stage 4). Additive only. Statements and meals
     * carry updated_at and synced like every synced entity; meals are
     * append-only. Pseudonyms, conversation and bot state never leave the
     * phone: they are in no sync payload.
     */
    private fun upgradeToV6(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS statements (
                sha256 TEXT PRIMARY KEY,
                file_name TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                path TEXT NOT NULL,
                received_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS meals (
                id TEXT PRIMARY KEY,
                description TEXT NOT NULL,
                logged_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pseudonyms (
                counterparty_key TEXT PRIMARY KEY,
                label TEXT NOT NULL UNIQUE,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS chat_messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                role TEXT NOT NULL,
                text TEXT NOT NULL,
                kind TEXT NOT NULL,
                prompt_version TEXT,
                cleared INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS bot_state (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    /**
     * v5: two-way sync. Additive only. Existing merchant rules start unsynced,
     * so the first sync sends them. `deleted` is for later (no UI). The pull
     * cursor lives in this database, not in preferences, so it is committed
     * together with the rows it covers and is wiped with them.
     */
    private fun upgradeToV5(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE merchant_rules ADD COLUMN synced INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE merchant_rules ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE TABLE IF NOT EXISTS sync_state (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        // From the full node only, overwritten as a whole. The morning report (stage 4) reads it.
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_summaries (
                date TEXT PRIMARY KEY,
                payload TEXT NOT NULL,
                received_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    /**
     * v4: new keywords in the seed reach existing databases. Only built-in
     * categories the user has not edited (updated_at still 0) are changed.
     */
    private fun refreshSeedKeywords(db: SQLiteDatabase) {
        Categories.SEED.forEach { seed ->
            db.execSQL(
                "UPDATE categories SET keywords = ? WHERE id = ? AND updated_at = 0",
                arrayOf<Any>(seed.keywords.joinToString(", "), seed.id),
            )
        }
    }

    /** The schema as version 2 shipped it. Later versions only add to it, in [upgradeToV3] and after. */
    private fun createSchemaV2(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS notifications (
                key TEXT PRIMARY KEY,
                package_name TEXT NOT NULL,
                title TEXT NOT NULL,
                body TEXT NOT NULL,
                posted_at INTEGER NOT NULL,
                captured_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transactions (
                id TEXT PRIMARY KEY,
                notification_key TEXT,
                package_name TEXT NOT NULL,
                occurred_at INTEGER NOT NULL,
                amount_minor INTEGER NOT NULL,
                currency TEXT NOT NULL,
                direction TEXT NOT NULL,
                kind TEXT NOT NULL,
                merchant TEXT NOT NULL,
                category TEXT,
                note TEXT NOT NULL DEFAULT '',
                state TEXT NOT NULL,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS transactions_occurred_idx ON transactions (occurred_at DESC)")
        // The user's answers, so a merchant is asked about once.
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS merchant_rules (
                merchant_key TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE TABLE IF NOT EXISTS category_usage (category TEXT PRIMARY KEY, count INTEGER NOT NULL)")
        // Package names and counts only, never content, for every app that
        // posts. Lets the user pick which apps are banks.
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS seen_packages (
                package_name TEXT PRIMARY KEY,
                count INTEGER NOT NULL,
                last_seen INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    /**
     * v3: own-transfer pairs, categories as data, budgets. Additive only:
     * every operation, merchant rule and answer is kept. A category already
     * referenced but missing from the seed (none is expected) is added as a
     * visible user category, so no operation points at a missing id.
     */
    private fun upgradeToV3(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE transactions ADD COLUMN transfer_pair_id TEXT")
        db.execSQL("CREATE INDEX IF NOT EXISTS transactions_pair_idx ON transactions (transfer_pair_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS transactions_amount_idx ON transactions (amount_minor, occurred_at)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS categories (
                id TEXT PRIMARY KEY,
                label TEXT NOT NULL,
                direction TEXT NOT NULL,
                keywords TEXT NOT NULL DEFAULT '',
                hidden INTEGER NOT NULL DEFAULT 0,
                sort_order INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        // month is "YYYY-MM" or "*" for every month; limit 0 means no budget.
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS budgets (
                category_id TEXT NOT NULL,
                month TEXT NOT NULL,
                limit_minor INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                synced INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (category_id, month)
            )
            """.trimIndent()
        )
        Categories.SEED.forEach { db.insertWithOnConflict("categories", null, it.toValues(), SQLiteDatabase.CONFLICT_IGNORE) }
        val now = System.currentTimeMillis()
        db.execSQL(
            """
            INSERT OR IGNORE INTO categories (id, label, direction, keywords, hidden, sort_order, updated_at, synced)
            SELECT category, category, MIN(CASE direction WHEN 'INFLOW' THEN 'INFLOW' ELSE 'OUTFLOW' END), '', 0, 1000, ?, 0
            FROM transactions WHERE category IS NOT NULL GROUP BY category
            """.trimIndent(),
            arrayOf<Any>(now),
        )
        listOf("merchant_rules", "category_usage").forEach { table ->
            db.execSQL(
                """
                INSERT OR IGNORE INTO categories (id, label, direction, keywords, hidden, sort_order, updated_at, synced)
                SELECT DISTINCT category, category, 'OUTFLOW', '', 0, 1000, ?, 0 FROM $table
                """.trimIndent(),
                arrayOf<Any>(now),
            )
        }
    }

    // --- notifications -----------------------------------------------------

    /** Returns false when the notification was already stored. */
    fun saveNotification(item: CapturedNotification): Boolean {
        val values = ContentValues().apply {
            put("key", item.key)
            put("package_name", item.packageName)
            put("title", item.title)
            put("body", item.body)
            put("posted_at", item.postedAtMillis)
            put("captured_at", item.capturedAtMillis)
        }
        return writableDatabase.insertWithOnConflict("notifications", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    /** True when the same text from the same app was stored shortly before: a re-posted notification. */
    fun isRepost(item: CapturedNotification, windowMillis: Long = 10 * 60_000L): Boolean =
        DatabaseUtils.longForQuery(
            readableDatabase,
            """
            SELECT COUNT(*) FROM notifications
            WHERE package_name = ? AND title = ? AND body = ? AND key <> ?
              AND posted_at BETWEEN ? AND ?
            """.trimIndent(),
            arrayOf(
                item.packageName, item.title, item.body, item.key,
                (item.postedAtMillis - windowMillis).toString(), (item.postedAtMillis + windowMillis).toString(),
            ),
        ) > 0

    fun unsyncedNotifications(limit: Int): List<CapturedNotification> =
        readableDatabase.rawQuery(
            "SELECT key, package_name, title, body, posted_at, captured_at FROM notifications WHERE synced = 0 ORDER BY posted_at LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map(::readNotification) }

    fun recentNotifications(limit: Int): List<CapturedNotification> =
        readableDatabase.rawQuery(
            "SELECT key, package_name, title, body, posted_at, captured_at FROM notifications ORDER BY posted_at DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map(::readNotification) }

    fun notificationsWithoutTransaction(): List<CapturedNotification> =
        readableDatabase.rawQuery(
            """
            SELECT n.key, n.package_name, n.title, n.body, n.posted_at, n.captured_at
            FROM notifications n
            WHERE NOT EXISTS (SELECT 1 FROM transactions t WHERE t.notification_key = n.key)
            ORDER BY n.posted_at
            """.trimIndent(),
            null,
        ).use { cursor -> cursor.map(::readNotification) }

    fun markNotificationsSynced(keys: Collection<String>) = inTransaction { db ->
        keys.forEach { db.execSQL("UPDATE notifications SET synced = 1 WHERE key = ?", arrayOf(it)) }
    }

    fun unsyncedNotificationCount(): Long =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM notifications WHERE synced = 0", null)

    private fun readNotification(cursor: Cursor) = CapturedNotification(
        key = cursor.getString(0),
        packageName = cursor.getString(1),
        title = cursor.getString(2),
        body = cursor.getString(3),
        postedAtMillis = cursor.getLong(4),
        capturedAtMillis = cursor.getLong(5),
    )

    // --- transactions ------------------------------------------------------

    /** Inserts a new transaction; an existing id is left untouched so user edits survive re-parsing. */
    fun insertTransaction(tx: Tx): Boolean =
        writableDatabase.insertWithOnConflict("transactions", null, tx.toValues(), SQLiteDatabase.CONFLICT_IGNORE) != -1L

    /** Replaces a transaction with the user's edit and marks it for sync. */
    fun updateTransaction(tx: Tx) {
        writableDatabase.insertWithOnConflict("transactions", null, ownChange(tx).toValues(), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * A category the phone changes itself (the user, Pairing, Recategorize)
     * is no longer the full node's: category_set_by is cleared (spec 10).
     */
    private fun ownChange(tx: Tx): Tx {
        if (tx.categorySetBy == null) return tx
        val before = transaction(tx.id) ?: return tx
        return if (before.category != tx.category) tx.copy(categorySetBy = null) else tx
    }

    override fun transaction(id: String): Tx? =
        readableDatabase.rawQuery("SELECT $TX_COLUMNS FROM transactions WHERE id = ?", arrayOf(id))
            .use { cursor -> cursor.map(::readTx).firstOrNull() }

    fun transactions(fromMillis: Long, toMillis: Long): List<Tx> =
        readableDatabase.rawQuery(
            "SELECT $TX_COLUMNS FROM transactions WHERE occurred_at >= ? AND occurred_at < ? AND state <> ? ORDER BY occurred_at DESC",
            arrayOf(fromMillis.toString(), toMillis.toString(), TxState.DELETED),
        ).use { cursor -> cursor.map(::readTx) }

    fun recentTransactions(limit: Int): List<Tx> =
        readableDatabase.rawQuery(
            "SELECT $TX_COLUMNS FROM transactions WHERE state <> ? ORDER BY occurred_at DESC LIMIT ?",
            arrayOf(TxState.DELETED, limit.toString()),
        ).use { cursor -> cursor.map(::readTx) }

    fun pendingTransactions(): List<Tx> =
        readableDatabase.rawQuery(
            "SELECT $TX_COLUMNS FROM transactions WHERE state = ? ORDER BY occurred_at DESC",
            arrayOf(TxState.PENDING),
        ).use { cursor -> cursor.map(::readTx) }

    override fun unsyncedTransactions(limit: Int): List<Tx> =
        readableDatabase.rawQuery(
            "SELECT $TX_COLUMNS FROM transactions WHERE synced = 0 ORDER BY occurred_at LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map(::readTx) }

    /** Several edits that belong together, such as both sides of an own transfer. */
    fun updateTransactions(items: Collection<Tx>) {
        val changed = items.map(::ownChange)
        inTransaction { db ->
            changed.forEach { db.insertWithOnConflict("transactions", null, it.toValues(), SQLiteDatabase.CONFLICT_REPLACE) }
        }
    }

    /** Unpaired live operations that could be the other side of [tx]; [Pairing] decides. */
    fun pairCandidates(tx: Tx): List<Tx> =
        readableDatabase.rawQuery(
            """
            SELECT $TX_COLUMNS FROM transactions
            WHERE amount_minor = ? AND currency = ? AND direction <> ? AND id <> ?
              AND occurred_at BETWEEN ? AND ? AND transfer_pair_id IS NULL AND state <> ?
            """.trimIndent(),
            arrayOf(
                tx.amountMinor.toString(), tx.currency, tx.direction.name, tx.id,
                (tx.occurredAtMillis - Pairing.WINDOW_MILLIS).toString(),
                (tx.occurredAtMillis + Pairing.WINDOW_MILLIS).toString(),
                TxState.DELETED,
            ),
        ).use { cursor -> cursor.map(::readTx) }

    /** Every live operation not in a pair yet, for pairing stored history. */
    fun unpairedTransactions(): List<Tx> =
        readableDatabase.rawQuery(
            "SELECT $TX_COLUMNS FROM transactions WHERE transfer_pair_id IS NULL AND state <> ?",
            arrayOf(TxState.DELETED),
        ).use { cursor -> cursor.map(::readTx) }

    /** Live outflows in "Другое", "Переводы людям" or without a category: candidates for [Recategorize]. */
    fun uncategorizedTransactions(): List<Tx> =
        readableDatabase.rawQuery(
            "SELECT $TX_COLUMNS FROM transactions WHERE (category IS NULL OR category IN (?, 'transfers')) AND direction = ? AND state <> ?",
            arrayOf(Categories.OTHER, Direction.OUTFLOW.name, TxState.DELETED),
        ).use { cursor -> cursor.map(::readTx) }

    fun pairPartner(tx: Tx): Tx? {
        val pair = tx.transferPairId ?: return null
        return readableDatabase.rawQuery(
            "SELECT $TX_COLUMNS FROM transactions WHERE transfer_pair_id = ? AND id <> ?",
            arrayOf(pair, tx.id),
        ).use { cursor -> cursor.map(::readTx).firstOrNull() }
    }

    fun transactionCount(): Long =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM transactions", null)

    fun notificationCount(): Long =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM notifications", null)

    /** A new install, or a cleared app: nothing captured yet. Restore is allowed only then. */
    fun isEmpty(): Boolean = transactionCount() == 0L && notificationCount() == 0L

    fun unsyncedTransactionCount(): Long =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM transactions WHERE synced = 0", null)

    private fun Tx.toValues(synced: Boolean = false) = ContentValues().apply {
        put("id", id)
        put("notification_key", notificationKey)
        put("package_name", packageName)
        put("occurred_at", occurredAtMillis)
        put("amount_minor", amountMinor)
        put("currency", currency)
        put("direction", direction.name)
        put("kind", kind.name)
        put("merchant", merchant)
        put("category", category)
        put("note", note)
        put("state", state)
        put("updated_at", updatedAtMillis)
        put("transfer_pair_id", transferPairId)
        put("source", source)
        put("account_id", accountId)
        put("statement_confirmed", if (statementConfirmed) 1 else 0)
        put("time_known", if (timeKnown) 1 else 0)
        put("local_date", localDate)
        put("category_set_by", categorySetBy)
        put("account_hint", accountHint)
        put("extra", extra)
        put("balance_after_minor", balanceAfterMinor)
        put("synced", if (synced) 1 else 0)
    }

    private fun readTx(cursor: Cursor) = Tx(
        id = cursor.getString(0),
        notificationKey = cursor.getString(1),
        packageName = cursor.getString(2),
        occurredAtMillis = cursor.getLong(3),
        amountMinor = cursor.getLong(4),
        currency = cursor.getString(5),
        direction = Direction.valueOf(cursor.getString(6)),
        kind = runCatching { Kind.valueOf(cursor.getString(7)) }.getOrDefault(Kind.UNKNOWN),
        merchant = cursor.getString(8),
        category = cursor.getString(9),
        note = cursor.getString(10),
        state = cursor.getString(11),
        updatedAtMillis = cursor.getLong(12),
        transferPairId = cursor.getString(13),
        source = cursor.getString(14),
        accountId = cursor.getString(15),
        statementConfirmed = cursor.getInt(16) != 0,
        timeKnown = cursor.getInt(17) != 0,
        localDate = cursor.getString(18),
        categorySetBy = cursor.getString(19),
        accountHint = cursor.getString(20),
        extra = cursor.getString(21),
        balanceAfterMinor = if (cursor.isNull(22)) null else cursor.getLong(22),
    )

    // --- categories and budgets --------------------------------------------

    @Volatile private var book: CategoryBook? = null

    /** All categories, hidden ones included. Cached; [saveCategories] refreshes it. */
    fun categories(): CategoryBook =
        book ?: CategoryBook(
            readableDatabase.rawQuery(
                "SELECT id, label, direction, keywords, hidden, sort_order, updated_at FROM categories",
                null,
            ).use { cursor -> cursor.map(::readCategory) }
        ).also { book = it }

    private fun readCategory(cursor: Cursor) = Category(
        id = cursor.getString(0),
        label = cursor.getString(1),
        direction = runCatching { CategoryDirection.valueOf(cursor.getString(2)) }.getOrDefault(CategoryDirection.OUTFLOW),
        keywords = Categories.parseKeywords(cursor.getString(3)),
        hidden = cursor.getInt(4) != 0,
        sortOrder = cursor.getInt(5),
        updatedAtMillis = cursor.getLong(6),
    )

    fun saveCategories(items: Collection<Category>) {
        inTransaction { db ->
            items.forEach { db.insertWithOnConflict("categories", null, it.toValues(), SQLiteDatabase.CONFLICT_REPLACE) }
        }
        book = null
    }

    private fun Category.toValues(synced: Boolean = false) = ContentValues().apply {
        put("id", id)
        put("label", label)
        put("direction", direction.name)
        put("keywords", keywords.joinToString(", "))
        put("hidden", if (hidden) 1 else 0)
        put("sort_order", sortOrder)
        put("updated_at", updatedAtMillis)
        put("synced", if (synced) 1 else 0)
    }

    fun budgets(): List<Budget> =
        readableDatabase.rawQuery("SELECT category_id, month, limit_minor, updated_at FROM budgets", null)
            .use { cursor -> cursor.map { Budget(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3)) } }

    fun saveBudget(budget: Budget) {
        writableDatabase.insertWithOnConflict("budgets", null, budget.toValues(synced = false), SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun Budget.toValues(synced: Boolean) = ContentValues().apply {
        put("category_id", categoryId)
        put("month", month)
        put("limit_minor", limitMinor)
        put("updated_at", updatedAtMillis)
        put("synced", if (synced) 1 else 0)
    }

    // --- learning ----------------------------------------------------------

    fun ruleFor(merchant: String): String? {
        val key = Parser.merchantKey(merchant)
        if (key.isEmpty()) return null
        return readableDatabase.rawQuery("SELECT category FROM merchant_rules WHERE merchant_key = ? AND deleted = 0", arrayOf(key))
            .use { if (it.moveToFirst()) it.getString(0) else null }
    }

    /** Learned silently from an answer; marked unsynced so the full node gets it. */
    fun remember(merchant: String, category: String) {
        val key = Parser.merchantKey(merchant)
        val db = writableDatabase
        if (key.isNotEmpty()) {
            db.execSQL(
                "INSERT OR REPLACE INTO merchant_rules (merchant_key, category, updated_at, synced, deleted) VALUES (?, ?, ?, 0, 0)",
                arrayOf<Any>(key, category, System.currentTimeMillis()),
            )
        }
        db.execSQL(
            "INSERT INTO category_usage (category, count) VALUES (?, 1) ON CONFLICT(category) DO UPDATE SET count = count + 1",
            arrayOf(category),
        )
    }

    fun mostUsedCategories(limit: Int): List<String> =
        readableDatabase.rawQuery("SELECT category FROM category_usage ORDER BY count DESC LIMIT ?", arrayOf(limit.toString()))
            .use { cursor -> cursor.map { it.getString(0) } }

    // --- sync (Replica) -----------------------------------------------------

    override fun unsyncedCategories(limit: Int): List<Category> =
        readableDatabase.rawQuery(
            "SELECT id, label, direction, keywords, hidden, sort_order, updated_at FROM categories WHERE synced = 0 LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map(::readCategory) }

    override fun unsyncedBudgets(limit: Int): List<Budget> =
        readableDatabase.rawQuery(
            "SELECT category_id, month, limit_minor, updated_at FROM budgets WHERE synced = 0 LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map { Budget(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3)) } }

    override fun unsyncedRules(limit: Int): List<MerchantRule> =
        readableDatabase.rawQuery(
            "SELECT merchant_key, category, deleted, updated_at FROM merchant_rules WHERE synced = 0 LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map { MerchantRule(it.getString(0), it.getString(1), it.getInt(2) != 0, it.getLong(3)) } }

    override fun markPushed(batch: PushBatch) = inTransaction { db ->
        batch.transactions.forEach {
            db.execSQL("UPDATE transactions SET synced = 1 WHERE id = ? AND updated_at = ?", arrayOf<Any>(it.id, it.updatedAtMillis))
        }
        batch.categories.forEach {
            db.execSQL("UPDATE categories SET synced = 1 WHERE id = ? AND updated_at = ?", arrayOf<Any>(it.id, it.updatedAtMillis))
        }
        batch.budgets.forEach {
            db.execSQL(
                "UPDATE budgets SET synced = 1 WHERE category_id = ? AND month = ? AND updated_at = ?",
                arrayOf<Any>(it.categoryId, it.month, it.updatedAtMillis),
            )
        }
        batch.rules.forEach {
            db.execSQL("UPDATE merchant_rules SET synced = 1 WHERE merchant_key = ? AND updated_at = ?", arrayOf<Any>(it.merchantKey, it.updatedAtMillis))
        }
        batch.meals.forEach {
            db.execSQL("UPDATE meals SET synced = 1 WHERE id = ? AND updated_at = ?", arrayOf<Any>(it.id, it.updatedAtMillis))
        }
        batch.questions.forEach {
            db.execSQL("UPDATE questions SET synced = 1 WHERE id = ? AND updated_at = ?", arrayOf<Any>(it.id, it.updatedAtMillis))
        }
        batch.appGroups.forEach {
            db.execSQL("UPDATE app_groups SET synced = 1 WHERE id = ? AND updated_at = ?", arrayOf<Any>(it.id, it.updatedAtMillis))
        }
        batch.appAssignments.forEach {
            db.execSQL("UPDATE app_assignments SET synced = 1 WHERE package = ? AND updated_at = ?", arrayOf<Any>(it.packageName, it.updatedAtMillis))
        }
        batch.tags.forEach {
            db.execSQL("UPDATE nfc_tags SET synced = 1 WHERE id = ? AND updated_at = ?", arrayOf<Any>(it.id, it.updatedAtMillis))
        }
    }

    // --- accounts and questions (stage 5a) ----------------------------------

    override fun putPulled(account: Account, payload: String) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO accounts (id, payload, updated_at) VALUES (?, ?, ?)",
            arrayOf<Any>(account.id, payload, account.updatedAtMillis),
        )
    }

    fun accounts(): List<Account> =
        readableDatabase.rawQuery("SELECT payload, updated_at FROM accounts", null).use { cursor ->
            cursor.map { row -> runCatching { Account.fromJson(org.json.JSONObject(row.getString(0)), row.getLong(1)) }.getOrNull() }
        }.filterNotNull().sortedBy { it.label }

    override fun questionUpdatedAt(id: String): Long? = longOrNull("SELECT updated_at FROM questions WHERE id = ?", id)

    override fun putPulled(question: Question, payload: String) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO questions (id, payload, answer, answered_at, updated_at, synced) VALUES (?, ?, ?, ?, ?, 1)",
            arrayOf<Any?>(question.id, payload, question.answer, question.answeredAtMillis, question.updatedAtMillis),
        )
    }

    private fun readQuestion(cursor: Cursor): Question? = runCatching {
        val parsed = Question.fromJson(org.json.JSONObject(cursor.getString(0))) { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }
        parsed.copy(
            answer = cursor.getString(1),
            answeredAtMillis = if (cursor.isNull(2)) null else cursor.getLong(2),
            updatedAtMillis = cursor.getLong(3),
        )
    }.getOrNull()

    fun questions(): List<Question> =
        readableDatabase.rawQuery("SELECT payload, answer, answered_at, updated_at FROM questions ORDER BY updated_at", null)
            .use { cursor -> cursor.map(::readQuestion).filterNotNull() }

    fun openQuestions(): List<Question> = questions().filter { it.open }

    override fun unsyncedQuestions(limit: Int): List<Question> =
        readableDatabase.rawQuery(
            "SELECT payload, answer, answered_at, updated_at FROM questions WHERE synced = 0 LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map(::readQuestion).filterNotNull() }

    /** The user's answer from a bot button; goes to the full node at the next push. */
    fun answerQuestion(id: String, answer: String, now: Long = System.currentTimeMillis()) {
        writableDatabase.execSQL(
            "UPDATE questions SET answer = ?, answered_at = ?, updated_at = ?, synced = 0 WHERE id = ?",
            arrayOf<Any>(answer, now, now, id),
        )
    }

    override fun syncState(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM sync_state WHERE key = ?", arrayOf(key))
            .use { if (it.moveToFirst()) it.getString(0) else null }

    override fun setSyncState(key: String, value: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO sync_state (key, value) VALUES (?, ?)", arrayOf(key, value))
    }

    override fun atomically(block: () -> Unit) {
        try {
            inTransaction { block() }
        } finally {
            book = null
        }
    }

    override fun categoryUpdatedAt(id: String): Long? = longOrNull("SELECT updated_at FROM categories WHERE id = ?", id)

    override fun budgetUpdatedAt(categoryId: String, month: String): Long? =
        longOrNull("SELECT updated_at FROM budgets WHERE category_id = ? AND month = ?", categoryId, month)

    override fun ruleUpdatedAt(merchantKey: String): Long? = longOrNull("SELECT updated_at FROM merchant_rules WHERE merchant_key = ?", merchantKey)

    override fun putPulled(tx: Tx) {
        writableDatabase.insertWithOnConflict("transactions", null, tx.toValues(synced = true), SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun putPulled(category: Category) {
        writableDatabase.insertWithOnConflict("categories", null, category.toValues(synced = true), SQLiteDatabase.CONFLICT_REPLACE)
        book = null
    }

    override fun putPulled(budget: Budget) {
        writableDatabase.insertWithOnConflict("budgets", null, budget.toValues(synced = true), SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun putPulled(rule: MerchantRule) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO merchant_rules (merchant_key, category, updated_at, synced, deleted) VALUES (?, ?, ?, 1, ?)",
            arrayOf<Any>(rule.merchantKey, rule.category, rule.updatedAtMillis, if (rule.deleted) 1 else 0),
        )
    }

    override fun putPulledNotification(item: CapturedNotification): Boolean {
        val values = ContentValues().apply {
            put("key", item.key)
            put("package_name", item.packageName)
            put("title", item.title)
            put("body", item.body)
            put("posted_at", item.postedAtMillis)
            put("captured_at", item.capturedAtMillis)
            put("synced", 1)
        }
        return writableDatabase.insertWithOnConflict("notifications", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    override fun saveSummaries(rows: List<DailySummaryRow>, receivedAtMillis: Long) {
        rows.forEach {
            writableDatabase.execSQL(
                "INSERT OR REPLACE INTO daily_summaries (date, payload, received_at) VALUES (?, ?, ?)",
                arrayOf<Any>(it.date, it.payload, receivedAtMillis),
            )
        }
    }

    override fun pruneSummaries(beforeDate: String) {
        writableDatabase.execSQL("DELETE FROM daily_summaries WHERE date < ?", arrayOf(beforeDate))
    }

    /** How many days of summaries the phone holds, and the latest date; null when none. */
    fun summaryStats(): Pair<Long, String?> =
        readableDatabase.rawQuery("SELECT COUNT(*), MAX(date) FROM daily_summaries", null).use {
            it.moveToFirst()
            it.getLong(0) to it.getString(1)
        }

    fun unsyncedOtherCount(): Long = DatabaseUtils.longForQuery(
        readableDatabase,
        "SELECT (SELECT COUNT(*) FROM categories WHERE synced = 0) + (SELECT COUNT(*) FROM budgets WHERE synced = 0) + " +
            "(SELECT COUNT(*) FROM merchant_rules WHERE synced = 0) + " +
            "(SELECT COUNT(*) FROM app_groups WHERE synced = 0) + (SELECT COUNT(*) FROM app_assignments WHERE synced = 0)",
        null,
    )

    private fun longOrNull(sql: String, vararg args: String): Long? =
        readableDatabase.rawQuery(sql, args).use { if (it.moveToFirst()) it.getLong(0) else null }

    // --- bot (stage 4) -------------------------------------------------------

    fun summaries(from: String, toInclusive: String): List<DailySummaryRow> =
        readableDatabase.rawQuery(
            "SELECT date, payload FROM daily_summaries WHERE date >= ? AND date <= ? ORDER BY date",
            arrayOf(from, toInclusive),
        ).use { cursor -> cursor.map { DailySummaryRow(it.getString(0), it.getString(1)) } }

    fun latestSummary(): DailySummaryRow? =
        readableDatabase.rawQuery("SELECT date, payload FROM daily_summaries ORDER BY date DESC LIMIT 1", null)
            .use { cursor -> cursor.map { DailySummaryRow(it.getString(0), it.getString(1)) }.firstOrNull() }

    /** Returns false when the same bytes were stored before. */
    fun saveStatement(item: StoredStatement): Boolean {
        val values = ContentValues().apply {
            put("sha256", item.sha256)
            put("file_name", item.fileName)
            put("mime_type", item.mimeType)
            put("size_bytes", item.sizeBytes)
            put("path", item.path)
            put("received_at", item.receivedAtMillis)
            put("updated_at", item.receivedAtMillis)
            put("synced", 0)
        }
        return writableDatabase.insertWithOnConflict("statements", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    fun hasStatement(sha256: String): Boolean =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM statements WHERE sha256 = ?", arrayOf(sha256)) > 0

    fun unsyncedStatements(): List<StoredStatement> =
        readableDatabase.rawQuery(
            "SELECT sha256, file_name, mime_type, size_bytes, path, received_at FROM statements WHERE synced = 0 ORDER BY received_at",
            null,
        ).use { cursor ->
            cursor.map { StoredStatement(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getString(4), it.getLong(5)) }
        }

    fun markStatementSynced(sha256: String) {
        writableDatabase.execSQL(
            "UPDATE statements SET synced = 1, updated_at = ? WHERE sha256 = ?",
            arrayOf<Any>(System.currentTimeMillis(), sha256),
        )
    }

    fun unsyncedStatementCount(): Long =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM statements WHERE synced = 0", null)

    // --- meals (stage 6): a versioned entity, edited here or on the full node ---

    private fun mealValues(meal: Meal, synced: Boolean) = ContentValues().apply {
        put("id", meal.id)
        put("description", meal.description)
        put("eaten_at", meal.eatenAtMillis)
        put("kind", meal.kind.wire)
        put("deleted", if (meal.deleted) 1 else 0)
        put("logged_at", meal.loggedAtMillis)
        put("updated_at", meal.updatedAtMillis)
        put("synced", if (synced) 1 else 0)
    }

    private val mealColumns = "id, description, eaten_at, kind, deleted, logged_at, updated_at"

    private fun readMeal(cursor: Cursor): Meal {
        val eaten = cursor.getLong(2)
        return Meal(
            id = cursor.getString(0),
            description = cursor.getString(1),
            eatenAtMillis = eaten,
            kind = MealKind.fromWire(cursor.getString(3)) ?: MealKind.at(eaten, java.time.ZoneId.systemDefault()),
            deleted = cursor.getInt(4) != 0,
            loggedAtMillis = cursor.getLong(5),
            updatedAtMillis = cursor.getLong(6),
        )
    }

    /** A new meal from the bot or the «Поел» button; sent at the next sync. */
    fun saveMeal(meal: Meal) {
        writableDatabase.insertWithOnConflict("meals", null, mealValues(meal, synced = false), SQLiteDatabase.CONFLICT_IGNORE)
    }

    /** An edit here: stamped now, so it wins over older versions (ADR-0002), and sent at the next sync. */
    fun editMeal(meal: Meal, nowMillis: Long = System.currentTimeMillis()): Meal {
        val stamped = meal.copy(description = meal.description.trim().take(Meal.MAX_TEXT), updatedAtMillis = maxOf(nowMillis, meal.updatedAtMillis + 1))
        writableDatabase.insertWithOnConflict("meals", null, mealValues(stamped, synced = false), SQLiteDatabase.CONFLICT_REPLACE)
        return stamped
    }

    fun meal(id: String): Meal? =
        readableDatabase.rawQuery("SELECT $mealColumns FROM meals WHERE id = ?", arrayOf(id))
            .use { cursor -> if (cursor.moveToFirst()) readMeal(cursor) else null }

    /** Meals not deleted, eaten in [fromMillis, toMillis), latest first. */
    fun meals(fromMillis: Long, toMillis: Long): List<Meal> =
        readableDatabase.rawQuery(
            "SELECT $mealColumns FROM meals WHERE deleted = 0 AND eaten_at >= ? AND eaten_at < ? ORDER BY eaten_at DESC",
            arrayOf(fromMillis.toString(), toMillis.toString()),
        ).use { cursor -> cursor.map(::readMeal) }

    override fun mealUpdatedAt(id: String): Long? = longOrNull("SELECT updated_at FROM meals WHERE id = ?", id)

    override fun putPulled(meal: Meal) {
        writableDatabase.insertWithOnConflict("meals", null, mealValues(meal, synced = true), SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun unsyncedMeals(limit: Int): List<Meal> =
        readableDatabase.rawQuery(
            "SELECT $mealColumns FROM meals WHERE synced = 0 ORDER BY updated_at LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map(::readMeal) }

    fun unsyncedMealCount(): Long =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM meals WHERE synced = 0", null)

    // --- training: versioned like meals, kept on the phone only so far ----------

    private val workoutColumns = "id, local_date, plan_day, place, started_at, finished_at, note, updated_at, deleted"

    private fun workoutValues(workout: Workout) = ContentValues().apply {
        put("id", workout.id)
        put("local_date", workout.localDate.toString())
        put("plan_day", workout.planDay.name)
        put("place", workout.place)
        put("started_at", workout.startedAtMillis)
        put("finished_at", workout.finishedAtMillis)
        put("note", workout.note)
        put("updated_at", workout.updatedAtMillis)
        put("deleted", if (workout.deleted) 1 else 0)
        put("synced", 0)
    }

    /** Null for a plan day this build does not know. */
    private fun readWorkout(cursor: Cursor): Workout? {
        return Workout(
            id = cursor.getString(0),
            localDate = java.time.LocalDate.parse(cursor.getString(1)),
            planDay = PlanDay.fromWire(cursor.getString(2)) ?: return null,
            place = cursor.getString(3),
            startedAtMillis = cursor.getLong(4),
            finishedAtMillis = if (cursor.isNull(5)) null else cursor.getLong(5),
            note = cursor.getString(6),
            updatedAtMillis = cursor.getLong(7),
            deleted = cursor.getInt(8) != 0,
        )
    }

    private fun queryWorkouts(where: String, vararg args: String): List<Workout> =
        readableDatabase.rawQuery("SELECT $workoutColumns FROM workouts WHERE $where", args)
            .use { cursor -> cursor.map(::readWorkout).filterNotNull() }

    override fun saveWorkout(workout: Workout) {
        writableDatabase.insertWithOnConflict("workouts", null, workoutValues(workout), SQLiteDatabase.CONFLICT_IGNORE)
    }

    override fun editWorkout(workout: Workout, nowMillis: Long): Workout {
        val stamped = workout.copy(updatedAtMillis = maxOf(nowMillis, workout.updatedAtMillis + 1))
        writableDatabase.insertWithOnConflict("workouts", null, workoutValues(stamped), SQLiteDatabase.CONFLICT_REPLACE)
        return stamped
    }

    override fun workout(id: String): Workout? = queryWorkouts("id = ?", id).firstOrNull()

    override fun openWorkouts(): List<Workout> = queryWorkouts("deleted = 0 AND finished_at IS NULL ORDER BY started_at DESC")

    override fun workouts(from: java.time.LocalDate, toInclusive: java.time.LocalDate): List<Workout> =
        queryWorkouts("deleted = 0 AND local_date >= ? AND local_date <= ? ORDER BY started_at", from.toString(), toInclusive.toString())

    override fun recentWorkouts(planDay: PlanDay, limit: Int): List<Workout> =
        queryWorkouts("deleted = 0 AND plan_day = ? ORDER BY started_at DESC LIMIT ?", planDay.name, limit.toString())

    private val workoutSetColumns =
        "s.id, s.workout_id, s.exercise_id, s.exercise_name, s.rung, s.set_no, s.reps, s.seconds, s.updated_at, s.deleted, " +
            "s.plan_sets, s.plan_min, s.plan_max, s.plan_unit"

    private fun workoutSetValues(set: WorkoutSet) = ContentValues().apply {
        put("id", set.id)
        put("workout_id", set.workoutId)
        put("exercise_id", set.exerciseId)
        put("exercise_name", set.exerciseName)
        put("rung", set.rung)
        put("set_no", set.setNo)
        put("reps", set.reps)
        put("seconds", set.seconds)
        put("updated_at", set.updatedAtMillis)
        put("deleted", if (set.deleted) 1 else 0)
        put("plan_sets", set.plan?.sets)
        put("plan_min", set.plan?.min)
        put("plan_max", set.plan?.max)
        put("plan_unit", set.plan?.let { PlanSql.unit(it.timed) })
        put("synced", 0)
    }

    private fun readWorkoutSet(cursor: Cursor) = WorkoutSet(
        id = cursor.getString(0),
        workoutId = cursor.getString(1),
        exerciseId = cursor.getString(2),
        exerciseName = cursor.getString(3),
        rung = cursor.getString(4),
        setNo = cursor.getInt(5),
        reps = if (cursor.isNull(6)) null else cursor.getInt(6),
        seconds = if (cursor.isNull(7)) null else cursor.getInt(7),
        updatedAtMillis = cursor.getLong(8),
        deleted = cursor.getInt(9) != 0,
        plan = if (cursor.isNull(10)) null else SetPlan(cursor.getInt(10), cursor.getInt(11), cursor.getInt(12), cursor.getString(13) == PlanSql.SECONDS),
    )

    /** Sets as `s` with their workout as `w`; [where] says whether deleted ones count. */
    private fun queryWorkoutSets(where: String, vararg args: String): List<WorkoutSet> =
        readableDatabase.rawQuery("SELECT $workoutSetColumns FROM workout_sets s JOIN workouts w ON w.id = s.workout_id WHERE $where", args)
            .use { cursor -> cursor.map(::readWorkoutSet) }

    override fun saveWorkoutSet(set: WorkoutSet) {
        writableDatabase.insertWithOnConflict("workout_sets", null, workoutSetValues(set), SQLiteDatabase.CONFLICT_IGNORE)
    }

    override fun editWorkoutSet(set: WorkoutSet, nowMillis: Long): WorkoutSet {
        val stamped = set.copy(updatedAtMillis = maxOf(nowMillis, set.updatedAtMillis + 1))
        writableDatabase.insertWithOnConflict("workout_sets", null, workoutSetValues(stamped), SQLiteDatabase.CONFLICT_REPLACE)
        return stamped
    }

    override fun workoutSet(id: String): WorkoutSet? = queryWorkoutSets("s.id = ?", id).firstOrNull()

    override fun workoutSets(workoutId: String): List<WorkoutSet> =
        queryWorkoutSets("s.deleted = 0 AND w.deleted = 0 AND s.workout_id = ? ORDER BY s.set_no", workoutId)

    override fun workoutSets(from: java.time.LocalDate, toInclusive: java.time.LocalDate): List<WorkoutSet> =
        queryWorkoutSets(
            "s.deleted = 0 AND w.deleted = 0 AND w.local_date >= ? AND w.local_date <= ? ORDER BY w.started_at, s.set_no",
            from.toString(), toInclusive.toString(),
        )

    override fun lastSets(exerciseId: String, planDay: PlanDay, exceptWorkoutId: String?): List<WorkoutSet> =
        queryWorkoutSets(
            """
            s.deleted = 0 AND s.exercise_id = ? AND s.workout_id = (
                SELECT w2.id FROM workouts w2 JOIN workout_sets s2 ON s2.workout_id = w2.id
                WHERE w2.deleted = 0 AND s2.deleted = 0 AND s2.exercise_id = ? AND w2.plan_day = ? AND w2.id <> ?
                ORDER BY w2.started_at DESC LIMIT 1
            ) ORDER BY s.set_no
            """.trimIndent(),
            exerciseId, exerciseId, planDay.name, exceptWorkoutId.orEmpty(),
        )

    private val measurementColumns = "id, kind, value, moment, measured_at, local_date, workout_id, updated_at, deleted, source, source_key, source_version"

    private fun measurementValues(item: BodyMeasurement) = ContentValues().apply {
        put("id", item.id)
        put("kind", item.kind.wire)
        put("value", item.value)
        put("moment", item.moment.wire)
        put("measured_at", item.measuredAtMillis)
        put("local_date", item.localDate.toString())
        put("workout_id", item.workoutId)
        put("updated_at", item.updatedAtMillis)
        put("deleted", if (item.deleted) 1 else 0)
        put("source", item.source)
        put("source_key", item.sourceKey)
        put("source_version", item.sourceVersion)
        put("synced", 0)
    }

    /** Null for a kind or moment this build does not know. */
    private fun readMeasurement(cursor: Cursor): BodyMeasurement? {
        return BodyMeasurement(
            id = cursor.getString(0),
            kind = MeasureKind.fromWire(cursor.getString(1)) ?: return null,
            value = cursor.getDouble(2),
            moment = MeasureMoment.fromWire(cursor.getString(3)) ?: return null,
            measuredAtMillis = cursor.getLong(4),
            localDate = java.time.LocalDate.parse(cursor.getString(5)),
            workoutId = cursor.getString(6),
            updatedAtMillis = cursor.getLong(7),
            deleted = cursor.getInt(8) != 0,
            source = cursor.getString(9),
            sourceKey = cursor.getString(10),
            sourceVersion = if (cursor.isNull(11)) null else cursor.getLong(11),
        )
    }

    private fun queryMeasurements(where: String, vararg args: String): List<BodyMeasurement> =
        readableDatabase.rawQuery("SELECT $measurementColumns FROM body_measurements WHERE $where", args)
            .use { cursor -> cursor.map(::readMeasurement).filterNotNull() }

    override fun saveMeasurements(items: List<BodyMeasurement>) = inTransaction { db ->
        items.forEach { db.insertWithOnConflict("body_measurements", null, measurementValues(it), SQLiteDatabase.CONFLICT_IGNORE) }
    }

    override fun editMeasurement(item: BodyMeasurement, nowMillis: Long): BodyMeasurement {
        val stamped = item.copy(updatedAtMillis = maxOf(nowMillis, item.updatedAtMillis + 1))
        writableDatabase.insertWithOnConflict("body_measurements", null, measurementValues(stamped), SQLiteDatabase.CONFLICT_REPLACE)
        return stamped
    }

    override fun measurement(id: String): BodyMeasurement? = queryMeasurements("id = ?", id).firstOrNull()

    override fun measurementFrom(sourceKey: String): BodyMeasurement? = queryMeasurements("source_key = ?", sourceKey).firstOrNull()

    override fun measurements(from: java.time.LocalDate, toInclusive: java.time.LocalDate, kind: MeasureKind?): List<BodyMeasurement> {
        val dates = arrayOf(from.toString(), toInclusive.toString())
        return if (kind == null) queryMeasurements("deleted = 0 AND local_date >= ? AND local_date <= ? ORDER BY measured_at", *dates)
        else queryMeasurements("deleted = 0 AND local_date >= ? AND local_date <= ? AND kind = ? ORDER BY measured_at", *dates, kind.wire)
    }

    override fun measurementsAt(measuredAtMillis: Long): List<BodyMeasurement> =
        queryMeasurements("deleted = 0 AND measured_at = ? ORDER BY rowid", measuredAtMillis.toString())

    override fun lastMeasurements(): List<BodyMeasurement> =
        longOrNull("SELECT measured_at FROM body_measurements WHERE deleted = 0 ORDER BY measured_at DESC LIMIT 1")
            ?.let(::measurementsAt).orEmpty()

    override fun chosenRungs(): Map<String, String> =
        readableDatabase.rawQuery("SELECT exercise_id, rung FROM exercise_rungs", null)
            .use { cursor -> cursor.map { it.getString(0) to it.getString(1) }.toMap() }

    override fun saveRung(exerciseId: String, rung: String, nowMillis: Long) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO exercise_rungs (exercise_id, rung, updated_at) VALUES (?, ?, ?)",
            arrayOf<Any>(exerciseId, rung, nowMillis),
        )
    }

    // --- water: glasses, versioned like workouts, never sent ---------------------

    private val glassColumns = "id, local_date, drunk_at, amount_ml, source, updated_at, deleted"

    private fun glassValues(glass: Glass) = ContentValues().apply {
        put("id", glass.id)
        put("local_date", glass.localDate.toString())
        put("drunk_at", glass.drunkAtMillis)
        put("amount_ml", glass.amountMl)
        put("source", glass.source.wire)
        put("updated_at", glass.updatedAtMillis)
        put("deleted", if (glass.deleted) 1 else 0)
        put("synced", 0)
    }

    /** Null for a source this build does not know. */
    private fun readGlass(cursor: Cursor): Glass? {
        return Glass(
            id = cursor.getString(0),
            localDate = java.time.LocalDate.parse(cursor.getString(1)),
            drunkAtMillis = cursor.getLong(2),
            amountMl = cursor.getInt(3),
            source = WaterSource.fromWire(cursor.getString(4)) ?: return null,
            updatedAtMillis = cursor.getLong(5),
            deleted = cursor.getInt(6) != 0,
        )
    }

    private fun queryGlasses(where: String, vararg args: String): List<Glass> =
        readableDatabase.rawQuery("SELECT $glassColumns FROM water_glasses WHERE $where", args)
            .use { cursor -> cursor.map(::readGlass).filterNotNull() }

    override fun saveGlass(glass: Glass) {
        writableDatabase.insertWithOnConflict("water_glasses", null, glassValues(glass), SQLiteDatabase.CONFLICT_IGNORE)
    }

    override fun editGlass(glass: Glass, nowMillis: Long): Glass {
        val stamped = glass.copy(updatedAtMillis = maxOf(nowMillis, glass.updatedAtMillis + 1))
        writableDatabase.insertWithOnConflict("water_glasses", null, glassValues(stamped), SQLiteDatabase.CONFLICT_REPLACE)
        return stamped
    }

    override fun glass(id: String): Glass? = queryGlasses("id = ?", id).firstOrNull()

    override fun glasses(from: java.time.LocalDate, toInclusive: java.time.LocalDate): List<Glass> =
        queryGlasses("deleted = 0 AND local_date >= ? AND local_date <= ? ORDER BY drunk_at", from.toString(), toInclusive.toString())

    // --- the training programme: rows the owner edits, kept on the phone only so far ---

    /** What the tables hold, read once and again after each edit; the bot and the app share this [Store]. */
    @Volatile private var planRead: PlanRows? = null
    private val planLock = Any()

    override fun planRows(): PlanRows = planRead ?: synchronized(planLock) { planRead ?: readPlan().also { planRead = it } }

    /** Rows of a plan day this build does not know are left out. */
    private fun readPlan(): PlanRows {
        val db = readableDatabase
        fun day(name: String?) = PlanDay.fromWire(name)
        return PlanRows(
            days = db.rawQuery(PlanSql.DAYS, null).use { cursor ->
                cursor.map {
                    PlanDayRow(
                        day = day(it.getString(0)) ?: return@map null,
                        title = it.getString(1), note = it.getString(2), weekday = java.time.DayOfWeek.of(it.getInt(3)),
                        updatedAtMillis = it.getLong(4), deleted = it.getInt(5) != 0,
                    )
                }.filterNotNull()
            },
            exercises = db.rawQuery(PlanSql.EXERCISES, null).use { cursor ->
                cursor.map {
                    PlanExerciseRow(
                        day = day(it.getString(0)) ?: return@map null,
                        exerciseId = it.getString(1), position = it.getInt(2), name = it.getString(3),
                        sets = it.getInt(4), min = it.getInt(5), max = it.getInt(6), timed = it.getString(7) == PlanSql.SECONDS,
                        perSide = it.getString(8), note = it.getString(9),
                        updatedAtMillis = it.getLong(10), takenOut = it.getInt(11) != 0, deleted = it.getInt(12) != 0,
                    )
                }.filterNotNull()
            },
            items = db.rawQuery(PlanSql.ITEMS, null).use { cursor ->
                cursor.map {
                    PlanItemRow(
                        id = it.getString(0), block = day(it.getString(1)) ?: return@map null, position = it.getInt(2),
                        name = it.getString(3), amount = it.getString(4), updatedAtMillis = it.getLong(5), deleted = it.getInt(6) != 0,
                    )
                }.filterNotNull()
            },
        )
    }

    override fun savePlanRows(rows: PlanRows) = synchronized(planLock) {
        try {
            inTransaction { db -> PlanSql.write(PlanSql.REPLACE, rows).forEach { db.execSQL(it.sql, it.args.toTypedArray()) } }
        } finally {
            planRead = null
        }
    }

    // --- app groups (ticket 07): versioned, edited here or on the full node ---

    private fun storedAppGroups(where: String = "", args: Array<String>? = null): List<AppGroup> =
        readableDatabase.rawQuery("SELECT id, label, hidden, updated_at FROM app_groups $where", args)
            .use { cursor -> cursor.map { AppGroup(it.getString(0), it.getString(1), hidden = it.getInt(2) != 0, updatedAtMillis = it.getLong(3)) } }

    private fun storedAppAssignments(where: String = "", args: Array<String>? = null): List<AppAssignment> =
        readableDatabase.rawQuery("SELECT package, group_id, updated_at FROM app_assignments $where", args)
            .use { cursor -> cursor.map { AppAssignment(it.getString(0), it.getString(1), it.getLong(2)) } }

    /** The app groups as they are now: the catalogue, the owner's renames and moves. */
    fun appGroups(): AppGroupBook = AppGroupBook(storedAppGroups(), storedAppAssignments())

    private fun writeAppGroup(group: AppGroup, synced: Boolean) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO app_groups (id, label, hidden, updated_at, synced) VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(group.id, group.label, if (group.hidden) 1 else 0, group.updatedAtMillis, if (synced) 1 else 0),
        )
    }

    private fun writeAppAssignment(assignment: AppAssignment, synced: Boolean) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO app_assignments (package, group_id, updated_at, synced) VALUES (?, ?, ?, ?)",
            arrayOf<Any>(assignment.packageName, assignment.groupId, assignment.updatedAtMillis, if (synced) 1 else 0),
        )
    }

    /** A rename or hide here ([AppGroups.edit] stamps it); sent at the next sync. */
    fun saveAppGroup(group: AppGroup) = writeAppGroup(group, synced = false)

    /** An app moved here ([AppGroups.move] stamps it); sent at the next sync. */
    fun saveAppAssignment(assignment: AppAssignment) = writeAppAssignment(assignment, synced = false)

    override fun unsyncedAppGroups(limit: Int): List<AppGroup> = storedAppGroups("WHERE synced = 0 ORDER BY updated_at LIMIT ?", arrayOf(limit.toString()))

    override fun unsyncedAppAssignments(limit: Int): List<AppAssignment> =
        storedAppAssignments("WHERE synced = 0 ORDER BY updated_at LIMIT ?", arrayOf(limit.toString()))

    override fun appGroupUpdatedAt(id: String): Long? = longOrNull("SELECT updated_at FROM app_groups WHERE id = ?", id)

    override fun appAssignmentUpdatedAt(packageName: String): Long? =
        longOrNull("SELECT updated_at FROM app_assignments WHERE package = ?", packageName)

    override fun putPulled(group: AppGroup) = writeAppGroup(group, synced = true)

    override fun putPulled(assignment: AppAssignment) = writeAppAssignment(assignment, synced = true)

    /** The phone's own app session records from [fromMillis] on: the week's apps for the groups screen. */
    fun appSessionRecords(fromMillis: Long): List<CollectedRecord> =
        readableDatabase.rawQuery(
            // A session starts at most 48 hours before it ends (ScreenTime.MAX_PERIOD_MILLIS).
            "SELECT id, kind, occurred_at, payload, seq FROM collected_records WHERE kind = ? AND occurred_at >= ? ORDER BY occurred_at",
            arrayOf(ScreenTime.KIND_APP_SESSION, (fromMillis - ScreenTime.MAX_PERIOD_MILLIS).toString()),
        ).use { cursor -> cursor.map { CollectedRecord(it.getString(0), it.getString(1), it.getLong(2), it.getString(3), it.getLong(4)) } }

    // --- collected data (stage 6, ADR-0012) --------------------------------

    override fun collect(record: CollectedRecord): Boolean {
        val values = ContentValues().apply {
            put("id", record.id)
            put("kind", record.kind)
            put("occurred_at", record.occurredAtMillis)
            put("payload", record.payload)
            put("created_at", System.currentTimeMillis())
            put("synced", 0)
        }
        return writableDatabase.insertWithOnConflict("collected_records", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }

    override fun unsyncedCollected(afterSeq: Long, limit: Int): List<CollectedRecord> =
        readableDatabase.rawQuery(
            "SELECT id, kind, occurred_at, payload, seq FROM collected_records WHERE synced = 0 AND seq > ? ORDER BY seq LIMIT ?",
            arrayOf(afterSeq.toString(), limit.toString()),
        ).use { cursor -> cursor.map { CollectedRecord(it.getString(0), it.getString(1), it.getLong(2), it.getString(3), it.getLong(4)) } }

    override fun markCollectedSynced(ids: Collection<String>, atMillis: Long) = inTransaction { db ->
        ids.forEach { db.execSQL("UPDATE collected_records SET synced = 1, synced_at = ? WHERE id = ? AND synced = 0", arrayOf<Any>(atMillis, it)) }
    }

    /**
     * The phone keep window: deletes the records [KeepWindow.prunable] names,
     * synced before [KeepWindow.cutoff]. Unsynced records are never deleted.
     * Returns how many went.
     */
    fun pruneCollected(nowMillis: Long = System.currentTimeMillis()): Int =
        writableDatabase.delete("collected_records", "synced = 1 AND synced_at < ?", arrayOf(KeepWindow.cutoff(nowMillis).toString()))

    fun unsyncedCollectedCount(): Long =
        DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM collected_records WHERE synced = 0", null)

    // --- Health Connect (stage 6, ADR-0009) ------------------------------------

    override fun healthToken(): String? = syncState(HEALTH_TOKEN)?.takeIf { it.isNotEmpty() }

    override fun setHealthToken(value: String?) = setSyncState(HEALTH_TOKEN, value ?: "")

    override fun stepRecord(hcId: String): HealthItem? =
        readableDatabase.rawQuery("SELECT writer, start_at, end_at FROM health_step_records WHERE hc_id = ?", arrayOf(hcId)).use {
            if (!it.moveToFirst()) null
            else HealthItem(HealthType.STEPS, hcId, it.getString(0), null, it.getLong(1), it.getLong(2), null, 0L)
        }

    override fun putStepRecords(items: List<HealthItem>) = inTransaction { db ->
        items.forEach {
            db.execSQL(
                "INSERT OR REPLACE INTO health_step_records (hc_id, writer, start_at, end_at) VALUES (?, ?, ?, ?)",
                arrayOf<Any>(it.hcId, it.writer, it.startMillis, it.endMillis ?: it.startMillis),
            )
        }
    }

    override fun removeStepRecord(hcId: String) {
        writableDatabase.delete("health_step_records", "hc_id = ?", arrayOf(hcId))
    }

    override fun stepHour(writer: String, hourMillis: Long): Long? =
        readableDatabase.rawQuery("SELECT steps FROM health_step_hours WHERE writer = ? AND hour_start = ?", arrayOf(writer, hourMillis.toString()))
            .use { if (it.moveToFirst()) it.getLong(0) else null }

    override fun putStepHour(writer: String, hourMillis: Long, steps: Long) {
        writableDatabase.execSQL(
            "INSERT OR REPLACE INTO health_step_hours (writer, hour_start, steps) VALUES (?, ?, ?)",
            arrayOf<Any>(writer, hourMillis, steps),
        )
    }

    /** Every writer's hours of steps that start in [fromMillis, toMillis). */
    fun stepHours(fromMillis: Long, toMillis: Long): List<StepHour> =
        readableDatabase.rawQuery(
            "SELECT writer, hour_start, steps FROM health_step_hours WHERE hour_start >= ? AND hour_start < ?",
            arrayOf(fromMillis.toString(), toMillis.toString()),
        ).use { cursor -> cursor.map { StepHour(it.getString(0), it.getLong(1), it.getLong(2)) } }

    override fun pruneStepRecords(beforeMillis: Long) {
        writableDatabase.delete("health_step_records", "end_at < ?", arrayOf(beforeMillis.toString()))
    }

    /**
     * The apps that wrote the health records still on the phone (the keep
     * window), with the device type and how many records: for Settings →
     * «Здоровье», so the owner sees which writer is which.
     */
    fun healthWriters(): List<HealthWriter> {
        val counts = linkedMapOf<Pair<String, String?>, Int>()
        readableDatabase.rawQuery(
            "SELECT payload FROM collected_records WHERE kind = ? ORDER BY seq DESC LIMIT 5000",
            arrayOf(HealthWire.RECORD),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val json = runCatching { org.json.JSONObject(cursor.getString(0)) }.getOrNull() ?: continue
                val key = json.optString("writer") to json.optString("device").takeIf { it.isNotEmpty() }
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        return counts.map { (key, count) -> HealthWriter(key.first, key.second, count) }.sortedByDescending { it.count }
    }

    // --- NFC tags and stays (ticket 11) ---------------------------------------

    private fun tagValues(tag: NfcTag, synced: Boolean) = ContentValues().apply {
        put("id", tag.id)
        put("kind", tag.kind.wire)
        put("role", tag.role)
        put("name", tag.name)
        put("retired", if (tag.retired) 1 else 0)
        put("updated_at", tag.updatedAtMillis)
        put("synced", if (synced) 1 else 0)
    }

    private val tagColumns = "id, kind, role, name, retired, updated_at"

    private fun readTag(cursor: Cursor): NfcTag? {
        val kind = TagKind.fromWire(cursor.getString(1)) ?: return null
        return NfcTag(cursor.getString(0), kind, cursor.getString(2), cursor.getString(3), cursor.getInt(4) != 0, cursor.getLong(5))
    }

    fun tag(id: String): NfcTag? =
        readableDatabase.rawQuery("SELECT $tagColumns FROM nfc_tags WHERE id = ?", arrayOf(id))
            .use { cursor -> if (cursor.moveToFirst()) readTag(cursor) else null }

    /** Every tag, retired ones last. */
    fun tags(): List<NfcTag> =
        readableDatabase.rawQuery("SELECT $tagColumns FROM nfc_tags ORDER BY retired, kind DESC, name", null)
            .use { cursor -> cursor.map(::readTag).filterNotNull() }

    /** A new or edited tag, stamped now so it wins (ADR-0002); sent at the next sync. */
    fun saveTag(tag: NfcTag, nowMillis: Long = System.currentTimeMillis()): NfcTag {
        val previous = tag(tag.id)?.updatedAtMillis ?: 0L
        val stamped = tag.copy(name = tag.name.trim().take(NfcTag.MAX_NAME), updatedAtMillis = maxOf(nowMillis, previous + 1))
        writableDatabase.insertWithOnConflict("nfc_tags", null, tagValues(stamped, synced = false), SQLiteDatabase.CONFLICT_REPLACE)
        return stamped
    }

    override fun unsyncedTags(limit: Int): List<NfcTag> =
        readableDatabase.rawQuery("SELECT $tagColumns FROM nfc_tags WHERE synced = 0 ORDER BY updated_at LIMIT ?", arrayOf(limit.toString()))
            .use { cursor -> cursor.map(::readTag).filterNotNull() }

    override fun tagUpdatedAt(id: String): Long? = longOrNull("SELECT updated_at FROM nfc_tags WHERE id = ?", id)

    override fun putPulled(tag: NfcTag) {
        writableDatabase.insertWithOnConflict("nfc_tags", null, tagValues(tag, synced = true), SQLiteDatabase.CONFLICT_REPLACE)
    }

    // The owner's source priority lives in the settings, not in this
    // database: a pull reads and writes it there (stage 6 review).
    private val settings by lazy { Settings(appContext) }

    override fun healthPriority(): HealthPriorityVersion? = settings.healthPriorityVersion

    override fun putPulled(priority: HealthPriorityVersion) = settings.putPulledHealthPriority(priority)

    fun presenceState(): PresenceState {
        val values = readableDatabase.rawQuery("SELECT key, value FROM presence_state", null)
            .use { cursor -> cursor.map { it.getString(0) to it.getString(1) }.toMap() }
        return PresenceState(
            stayTagId = values["stay_tag_id"],
            staySinceMillis = values["stay_since"]?.toLongOrNull(),
            awaySinceMillis = values["away_since"]?.toLongOrNull(),
        )
    }

    /**
     * Applies one step of stay building: the new state, its collected records
     * and the meal of «поел», all in one transaction, so a tap is recorded
     * once or not at all.
     */
    fun applyPresence(step: PresenceStep, meal: Meal?) = inTransaction { db ->
        mapOf(
            "stay_tag_id" to step.state.stayTagId,
            "stay_since" to step.state.staySinceMillis?.toString(),
            "away_since" to step.state.awaySinceMillis?.toString(),
        ).forEach { (key, value) ->
            if (value == null) db.delete("presence_state", "key = ?", arrayOf(key))
            else db.insertWithOnConflict("presence_state", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        Stays.collected(step.records).forEach(::collect)
        meal?.let(::saveMeal)
    }

    /** Pseudonyms (ADR-0008): created once per counterparty, kept forever, never synced. */
    val pseudonyms: Pseudonyms = object : Pseudonyms {
        override fun pseudonym(counterpartyKey: String): String = synchronized(this) {
            val known = readableDatabase.rawQuery("SELECT label FROM pseudonyms WHERE counterparty_key = ?", arrayOf(counterpartyKey))
                .use { if (it.moveToFirst()) it.getString(0) else null }
            if (known != null) return known
            val next = DatabaseUtils.longForQuery(readableDatabase, "SELECT COUNT(*) FROM pseudonyms", null).toInt() + 1
            val label = Minimise.pseudonymLabel(next)
            writableDatabase.execSQL(
                "INSERT INTO pseudonyms (counterparty_key, label, created_at) VALUES (?, ?, ?)",
                arrayOf<Any>(counterpartyKey, label, System.currentTimeMillis()),
            )
            label
        }

        override fun keyOf(pseudonym: String): String? =
            readableDatabase.rawQuery("SELECT counterparty_key FROM pseudonyms WHERE label = ?", arrayOf(pseudonym.trim()))
                .use { if (it.moveToFirst()) it.getString(0) else null }
    }

    override fun recent(limit: Int): List<ChatTurn> =
        readableDatabase.rawQuery(
            "SELECT role, text FROM chat_messages WHERE kind = 'chat' AND cleared = 0 ORDER BY id DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { cursor -> cursor.map { ChatTurn(it.getString(0), it.getString(1)) } }.reversed()

    override fun append(turn: ChatTurn, promptVersion: String?, kind: String) {
        writableDatabase.insert("chat_messages", null, ContentValues().apply {
            put("role", turn.role)
            put("text", turn.text)
            put("kind", kind)
            put("prompt_version", promptVersion)
            put("created_at", System.currentTimeMillis())
        })
        // Only recent conversation is ever read; keep the table small.
        writableDatabase.execSQL("DELETE FROM chat_messages WHERE id <= (SELECT MAX(id) FROM chat_messages) - 500")
    }

    /** /new: the conversation starts over. */
    override fun clear() {
        writableDatabase.execSQL("UPDATE chat_messages SET cleared = 1 WHERE kind = 'chat'")
    }

    override fun used(day: java.time.LocalDate): Int =
        if (botState("ai_day") == day.toString()) botState("ai_count")?.toIntOrNull() ?: 0 else 0

    @Synchronized
    override fun increment(day: java.time.LocalDate) {
        val count = used(day) + 1
        setBotState("ai_day", day.toString())
        setBotState("ai_count", count.toString())
    }

    fun botState(key: String): String? =
        readableDatabase.rawQuery("SELECT value FROM bot_state WHERE key = ?", arrayOf(key))
            .use { if (it.moveToFirst()) it.getString(0) else null }

    fun setBotState(key: String, value: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO bot_state (key, value) VALUES (?, ?)", arrayOf(key, value))
    }

    // --- seen packages -----------------------------------------------------

    fun markSeen(packageName: String, atMillis: Long) {
        writableDatabase.execSQL(
            """
            INSERT INTO seen_packages (package_name, count, last_seen) VALUES (?, 1, ?)
            ON CONFLICT(package_name) DO UPDATE SET count = count + 1, last_seen = excluded.last_seen
            """.trimIndent(),
            arrayOf<Any>(packageName, atMillis),
        )
    }

    fun seenPackages(): List<SeenPackage> =
        readableDatabase.rawQuery(
            "SELECT package_name, count, last_seen FROM seen_packages ORDER BY last_seen DESC LIMIT 60",
            null,
        ).use { cursor -> cursor.map { SeenPackage(it.getString(0), it.getInt(1), it.getLong(2)) } }

    // --- helpers -----------------------------------------------------------

    private fun inTransaction(block: (SQLiteDatabase) -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            block(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun <T> Cursor.map(read: (Cursor) -> T): List<T> {
        val result = mutableListOf<T>()
        while (moveToNext()) result += read(this)
        return result
    }

    companion object {
        /** The schema version; each step in [onUpgrade] only adds (v9: collected data, v10: meals, v11: Health Connect, v15: app groups, v16: NFC tags, v17: training, v18: a measurement's source, v19: the programme as rows, v20: glasses of water). */
        const val VERSION = 20

        /** sync_state key of the Health Connect changes token, with the types it covers. */
        private const val HEALTH_TOKEN = "health_changes_token"


        private const val TX_COLUMNS =
            "id, notification_key, package_name, occurred_at, amount_minor, currency, direction, kind, merchant, category, note, state, updated_at, transfer_pair_id, " +
                "source, account_id, statement_confirmed, time_known, local_date, category_set_by, account_hint, extra, balance_after_minor"

        @Volatile private var instance: Store? = null

        fun get(context: Context): Store =
            instance ?: synchronized(this) {
                instance ?: Store(context.applicationContext).also { instance = it }
            }
    }
}
