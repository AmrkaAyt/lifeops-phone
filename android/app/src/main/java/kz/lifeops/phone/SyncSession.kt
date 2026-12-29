package kz.lifeops.phone

import java.time.LocalDate

/** The category the user gave a merchant. [deleted] is a state so removal can sync (no UI yet). */
data class MerchantRule(
    val merchantKey: String,
    val category: String,
    val deleted: Boolean = false,
    val updatedAtMillis: Long,
)

/** One day's summary from the full node, kept as the JSON it arrived in. */
data class DailySummaryRow(val date: String, val payload: String)

/** One row the full node changed, tagged with the server_seq it was written at. */
sealed interface RemoteChange {
    val seq: Long

    data class Notification(override val seq: Long, val item: CapturedNotification) : RemoteChange
    data class Transaction(override val seq: Long, val tx: Tx) : RemoteChange
    data class CategoryChange(override val seq: Long, val category: Category) : RemoteChange
    data class BudgetChange(override val seq: Long, val budget: Budget) : RemoteChange
    data class RuleChange(override val seq: Long, val rule: MerchantRule) : RemoteChange
    /** Accounts are read-only here: the full node's row always replaces ours. */
    data class AccountChange(override val seq: Long, val account: Account, val payload: String) : RemoteChange
    data class QuestionChange(override val seq: Long, val question: Question, val payload: String) : RemoteChange
    /** A meal logged or edited on either node (stage 6); last write wins like the rest. */
    data class MealChange(override val seq: Long, val meal: Meal) : RemoteChange
    /** An app group renamed or hidden on either node (ticket 07). Only label, hidden and the stamp travel. */
    data class AppGroupChange(override val seq: Long, val group: AppGroup) : RemoteChange
    /** An app moved to a group on either node (ticket 07). */
    data class AppAssignmentChange(override val seq: Long, val assignment: AppAssignment) : RemoteChange
    /** An NFC tag assigned, renamed or retired on either node (ticket 11). */
    data class TagChange(override val seq: Long, val tag: NfcTag) : RemoteChange
    /** The owner's source priority as the full node believes it (stage 6 review). */
    data class HealthPriorityChange(override val seq: Long, val version: HealthPriorityVersion) : RemoteChange
}

data class PullPage(
    val changes: List<RemoteChange>,
    val next: Long,
    val hasMore: Boolean,
    val summaries: List<DailySummaryRow>? = null,
    val summariesAsOf: String? = null,
)

data class PushBatch(
    val transactions: List<Tx> = emptyList(),
    val categories: List<Category> = emptyList(),
    val budgets: List<Budget> = emptyList(),
    val rules: List<MerchantRule> = emptyList(),
    val meals: List<Meal> = emptyList(),
    /** Answers to reconciliation questions. */
    val questions: List<Question> = emptyList(),
    /** Collected records (ADR-0012), acknowledged per id in [PushReply]. */
    val collected: List<CollectedRecord> = emptyList(),
    /** App groups renamed or hidden, and apps moved (ticket 07). */
    val appGroups: List<AppGroup> = emptyList(),
    val appAssignments: List<AppAssignment> = emptyList(),
    /** NFC tags (ticket 11), a versioned entity like meals. */
    val tags: List<NfcTag> = emptyList(),
) {
    val size: Int get() = transactions.size + categories.size + budgets.size + rules.size + meals.size + questions.size + collected.size +
        appGroups.size + appAssignments.size + tags.size
}

/**
 * What the full node answered to a push: its clock minus the phone's at
 * sending, when it says (D19), and the collected record ids it now holds.
 * A record not acknowledged (a kind it does not store yet) stays unsynced.
 */
data class PushReply(val skewMillis: Long? = null, val collectedAcked: Set<String> = emptySet())

/** The full node, as sync sees it. [ServerClient] is the real one. */
interface Remote {
    fun push(batch: PushBatch): PushReply
    fun pull(after: Long, withSummaries: Boolean, summariesSince: String?): PullPage
}

/**
 * The phone's copy, as sync sees it. [Store] is the real one. Rows written by
 * the put methods are already on the full node, so they are stored as synced.
 * Nothing here can ask a question or learn a merchant rule: a pull goes
 * through this interface only, never through [Ledger].
 */
interface Replica {
    fun unsyncedTransactions(limit: Int): List<Tx>
    fun unsyncedCategories(limit: Int): List<Category>
    fun unsyncedBudgets(limit: Int): List<Budget>
    fun unsyncedRules(limit: Int): List<MerchantRule>
    fun unsyncedMeals(limit: Int): List<Meal>
    fun unsyncedQuestions(limit: Int): List<Question>
    fun unsyncedAppGroups(limit: Int): List<AppGroup>
    fun unsyncedAppAssignments(limit: Int): List<AppAssignment>
    /** Marks sent rows synced, unless they were edited while the request was in flight. */
    fun markPushed(batch: PushBatch)
    /** Unsynced collected records after a local seq, oldest first: a sync pages through them once. */
    fun unsyncedCollected(afterSeq: Long, limit: Int): List<CollectedRecord>
    /** The acknowledged records reached the full node at [atMillis]; the keep window counts from it. */
    fun markCollectedSynced(ids: Collection<String>, atMillis: Long)

    fun syncState(key: String): String?
    fun setSyncState(key: String, value: String)
    fun atomically(block: () -> Unit)

    fun transaction(id: String): Tx?
    fun categoryUpdatedAt(id: String): Long?
    fun budgetUpdatedAt(categoryId: String, month: String): Long?
    fun ruleUpdatedAt(merchantKey: String): Long?
    fun questionUpdatedAt(id: String): Long?
    fun mealUpdatedAt(id: String): Long?
    fun appGroupUpdatedAt(id: String): Long?
    fun appAssignmentUpdatedAt(packageName: String): Long?

    fun putPulled(tx: Tx)
    fun putPulled(category: Category)
    fun putPulled(budget: Budget)
    fun putPulled(rule: MerchantRule)
    fun putPulled(account: Account, payload: String)
    fun putPulled(question: Question, payload: String)
    fun putPulled(meal: Meal)
    fun putPulled(group: AppGroup)
    fun putPulled(assignment: AppAssignment)
    /** Notifications never change: stored once, ignored if already there. */
    fun putPulledNotification(item: CapturedNotification): Boolean

    // NFC tags (ticket 11). Defaults keep replicas without tags working.
    fun unsyncedTags(limit: Int): List<NfcTag> = emptyList()
    fun tagUpdatedAt(id: String): Long? = null
    fun putPulled(tag: NfcTag) {}

    // The owner's source priority (stage 6 review), a setting kept outside
    // the database. Defaults keep replicas without it working.
    fun healthPriority(): HealthPriorityVersion? = null
    fun putPulled(priority: HealthPriorityVersion) {}

    fun saveSummaries(rows: List<DailySummaryRow>, receivedAtMillis: Long)
    fun pruneSummaries(beforeDate: String)
}

object SyncKeys {
    /** The last server_seq this phone has applied. */
    const val REMOTE_SEQ = "remote_seq"
    /** The full node's time of the last summaries received; sent back as since. */
    const val SUMMARIES_AS_OF = "summaries_as_of"
    /** The last clock skew the full node measured, in milliseconds (D19). */
    const val CLOCK_SKEW_MS = "clock_skew_ms"
}

/**
 * Last write wins per row (ADR-0002), by updated_at as stamped by the device
 * that made the change. Equal is the same version: nothing to do.
 */
object PhoneMerge {
    fun remoteWins(local: Long?, remote: Long): Boolean = local == null || remote > local
}

data class PulledCounts(
    val notifications: Int = 0,
    val transactions: Int = 0,
    val categories: Int = 0,
    val budgets: Int = 0,
    val rules: Int = 0,
    val accounts: Int = 0,
    val questions: Int = 0,
    val meals: Int = 0,
    /** App groups and moved apps together (ticket 07). */
    val appGroups: Int = 0,
    val tags: Int = 0,
    val healthPriority: Int = 0,
) {
    val total: Int get() = notifications + transactions + categories + budgets + rules + accounts + questions + meals + appGroups + tags +
        healthPriority

    operator fun plus(other: PulledCounts) = PulledCounts(
        notifications + other.notifications, transactions + other.transactions,
        categories + other.categories, budgets + other.budgets, rules + other.rules,
        accounts + other.accounts, questions + other.questions, meals + other.meals,
        appGroups + other.appGroups, tags + other.tags, healthPriority + other.healthPriority,
    )
}

data class PullResult(
    val counts: PulledCounts,
    /** Pulled operations that need no question any more; their notification can be withdrawn. */
    val settledTxIds: List<String>,
    val summaries: Int,
) {
    val transactions: Int get() = counts.transactions
}

/** Applies one pulled page to the phone's copy. Pure apart from [Replica]. */
object PullApplier {
    /** The phone keeps this many days of daily summaries (stage 3, D4). */
    const val SUMMARY_DAYS = 90L

    fun apply(replica: Replica, page: PullPage, today: LocalDate, nowMillis: Long = System.currentTimeMillis()): PullResult {
        var counts = PulledCounts()
        val settled = mutableListOf<String>()
        var summaries = 0
        replica.atomically {
            page.changes.forEach { change ->
                when (change) {
                    is RemoteChange.Notification ->
                        if (replica.putPulledNotification(change.item)) counts = counts.copy(notifications = counts.notifications + 1)
                    is RemoteChange.Transaction ->
                        if (PhoneMerge.remoteWins(replica.transaction(change.tx.id)?.updatedAtMillis, change.tx.updatedAtMillis)) {
                            replica.putPulled(change.tx)
                            counts = counts.copy(transactions = counts.transactions + 1)
                            if (change.tx.state != TxState.PENDING) settled += change.tx.id
                        }
                    is RemoteChange.CategoryChange ->
                        if (PhoneMerge.remoteWins(replica.categoryUpdatedAt(change.category.id), change.category.updatedAtMillis)) {
                            replica.putPulled(change.category)
                            counts = counts.copy(categories = counts.categories + 1)
                        }
                    is RemoteChange.BudgetChange ->
                        if (PhoneMerge.remoteWins(replica.budgetUpdatedAt(change.budget.categoryId, change.budget.month), change.budget.updatedAtMillis)) {
                            replica.putPulled(change.budget)
                            counts = counts.copy(budgets = counts.budgets + 1)
                        }
                    is RemoteChange.RuleChange ->
                        if (PhoneMerge.remoteWins(replica.ruleUpdatedAt(change.rule.merchantKey), change.rule.updatedAtMillis)) {
                            replica.putPulled(change.rule)
                            counts = counts.copy(rules = counts.rules + 1)
                        }
                    is RemoteChange.AccountChange -> {
                        replica.putPulled(change.account, change.payload)
                        counts = counts.copy(accounts = counts.accounts + 1)
                    }
                    is RemoteChange.QuestionChange ->
                        if (PhoneMerge.remoteWins(replica.questionUpdatedAt(change.question.id), change.question.updatedAtMillis)) {
                            replica.putPulled(change.question, change.payload)
                            counts = counts.copy(questions = counts.questions + 1)
                        }
                    is RemoteChange.MealChange ->
                        if (PhoneMerge.remoteWins(replica.mealUpdatedAt(change.meal.id), change.meal.updatedAtMillis)) {
                            replica.putPulled(change.meal)
                            counts = counts.copy(meals = counts.meals + 1)
                        }
                    is RemoteChange.AppGroupChange ->
                        if (PhoneMerge.remoteWins(replica.appGroupUpdatedAt(change.group.id), change.group.updatedAtMillis)) {
                            replica.putPulled(change.group)
                            counts = counts.copy(appGroups = counts.appGroups + 1)
                        }
                    is RemoteChange.AppAssignmentChange ->
                        if (PhoneMerge.remoteWins(replica.appAssignmentUpdatedAt(change.assignment.packageName), change.assignment.updatedAtMillis)) {
                            replica.putPulled(change.assignment)
                            counts = counts.copy(appGroups = counts.appGroups + 1)
                        }
                    is RemoteChange.TagChange ->
                        if (PhoneMerge.remoteWins(replica.tagUpdatedAt(change.tag.id), change.tag.updatedAtMillis)) {
                            replica.putPulled(change.tag)
                            counts = counts.copy(tags = counts.tags + 1)
                        }
                    is RemoteChange.HealthPriorityChange ->
                        if (PhoneMerge.remoteWins(replica.healthPriority()?.updatedAtMillis, change.version.updatedAtMillis)) {
                            replica.putPulled(change.version)
                            counts = counts.copy(healthPriority = counts.healthPriority + 1)
                        }
                }
            }
            page.summaries?.let { rows ->
                // The full node is the only source of a summary: overwritten as a whole.
                replica.saveSummaries(rows, nowMillis)
                summaries = rows.size
                page.summariesAsOf?.let { replica.setSyncState(SyncKeys.SUMMARIES_AS_OF, it) }
            }
            replica.pruneSummaries(today.minusDays(SUMMARY_DAYS - 1).toString())
            // The cursor moves with the rows it covers, in the same transaction.
            replica.setSyncState(SyncKeys.REMOTE_SEQ, page.next.toString())
        }
        return PullResult(counts, settled, summaries)
    }
}

data class SyncReport(
    val pushed: Int,
    val pulled: PulledCounts,
    val settledTxIds: List<String>,
    val summaries: Int,
    /** Collected records the full node acknowledged in this sync. */
    val collected: Int = 0,
)

/**
 * One sync: push everything unsent, then pull until the full node has no
 * more. Pushing first means a pull never meets an edit the full node has not
 * seen; an edit made during the sync is newer than anything pulled, so it
 * survives and goes out next time.
 */
class SyncSession(
    private val replica: Replica,
    private val remote: Remote,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    fun run(today: LocalDate): SyncReport {
        var pushed = 0
        var collected = 0
        // Collected records are paged by local seq, so a record the full node
        // does not acknowledge is not picked again in this sync. Each page is
        // marked as soon as it is acknowledged: a sync cut off midway resumes
        // with the records not acknowledged yet.
        var collectedAfter = 0L
        while (true) {
            val batch = PushBatch(
                replica.unsyncedTransactions(PAGE_SIZE),
                replica.unsyncedCategories(PAGE_SIZE),
                replica.unsyncedBudgets(PAGE_SIZE),
                replica.unsyncedRules(PAGE_SIZE),
                replica.unsyncedMeals(PAGE_SIZE),
                replica.unsyncedQuestions(PAGE_SIZE),
                replica.unsyncedCollected(collectedAfter, PAGE_SIZE),
                appGroups = replica.unsyncedAppGroups(PAGE_SIZE),
                appAssignments = replica.unsyncedAppAssignments(PAGE_SIZE),
                tags = replica.unsyncedTags(PAGE_SIZE),
            )
            if (batch.size == 0 && pushed > 0) break
            // An empty push still goes once: it tells the full node the
            // listener is running, which closes statement windows (D8).
            val reply = remote.push(batch)
            reply.skewMillis?.let { replica.setSyncState(SyncKeys.CLOCK_SKEW_MS, it.toString()) }
            replica.markPushed(batch)
            if (batch.collected.isNotEmpty()) {
                val acked = batch.collected.map { it.id }.filter { it in reply.collectedAcked }
                replica.markCollectedSynced(acked, clock())
                collected += acked.size
                collectedAfter = batch.collected.last().seq
            }
            if (batch.size == 0) break
            pushed += batch.size
            // A row edited during the request stays unsynced and would be
            // picked again forever here; the next sync takes it.
            if (listOf(batch.transactions, batch.categories, batch.budgets, batch.rules, batch.meals, batch.questions, batch.collected,
                    batch.appGroups, batch.appAssignments, batch.tags).all { it.size < PAGE_SIZE }) break
        }

        var pulled = PulledCounts()
        val settled = mutableListOf<String>()
        var summaries = 0
        var first = true
        for (round in 0 until MAX_PAGES) {
            val after = replica.syncState(SyncKeys.REMOTE_SEQ)?.toLongOrNull() ?: 0L
            val page = remote.pull(after, withSummaries = first, summariesSince = if (first) replica.syncState(SyncKeys.SUMMARIES_AS_OF) else null)
            val result = PullApplier.apply(replica, page, today)
            pulled += result.counts
            settled += result.settledTxIds
            summaries += result.summaries
            first = false
            if (!page.hasMore || page.next <= after) break
        }
        return SyncReport(pushed, pulled, settled, summaries, collected)
    }

    companion object {
        const val PAGE_SIZE = 200
        /** 500 rows a page: far more than a phone will ever hold, and no endless loop. */
        private const val MAX_PAGES = 10_000
    }
}
