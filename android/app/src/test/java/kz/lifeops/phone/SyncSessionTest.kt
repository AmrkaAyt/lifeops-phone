package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The phone's copy, in memory: the same contract as [Store], without Android. */
class MemoryReplica : Replica {
    val txs = linkedMapOf<String, Pair<Tx, Boolean>>()
    val categories = linkedMapOf<String, Pair<Category, Boolean>>()
    val budgets = linkedMapOf<String, Pair<Budget, Boolean>>()
    val rules = linkedMapOf<String, Pair<MerchantRule, Boolean>>()
    val notifications = linkedMapOf<String, CapturedNotification>()
    val meals = linkedMapOf<String, Pair<Meal, Boolean>>()
    val summaries = sortedMapOf<String, String>()
    val accounts = linkedMapOf<String, Account>()
    val questions = linkedMapOf<String, Pair<Question, Boolean>>()
    val state = mutableMapOf<String, String>()
    var transactionsOpened = 0
    /** Collected records by id, in the order collected; see [collect]. */
    val collected = linkedMapOf<String, CollectedRow>()

    fun edit(tx: Tx) { txs[tx.id] = tx to false }

    override fun unsyncedTransactions(limit: Int) = txs.values.filter { !it.second }.map { it.first }.take(limit)
    override fun unsyncedCategories(limit: Int) = categories.values.filter { !it.second }.map { it.first }.take(limit)
    override fun unsyncedBudgets(limit: Int) = budgets.values.filter { !it.second }.map { it.first }.take(limit)
    override fun unsyncedRules(limit: Int) = rules.values.filter { !it.second }.map { it.first }.take(limit)
    override fun unsyncedMeals(limit: Int) = meals.values.filter { !it.second }.map { it.first }.take(limit)
    override fun unsyncedQuestions(limit: Int) = questions.values.filter { !it.second }.map { it.first }.take(limit)
    val appGroups = linkedMapOf<String, Pair<AppGroup, Boolean>>()
    val appAssignments = linkedMapOf<String, Pair<AppAssignment, Boolean>>()
    override fun unsyncedAppGroups(limit: Int) = appGroups.values.filter { !it.second }.map { it.first }.take(limit)
    override fun unsyncedAppAssignments(limit: Int) = appAssignments.values.filter { !it.second }.map { it.first }.take(limit)
    override fun appGroupUpdatedAt(id: String) = appGroups[id]?.first?.updatedAtMillis
    override fun appAssignmentUpdatedAt(packageName: String) = appAssignments[packageName]?.first?.updatedAtMillis
    override fun putPulled(group: AppGroup) { appGroups[group.id] = group to true }
    override fun putPulled(assignment: AppAssignment) { appAssignments[assignment.packageName] = assignment to true }

    override fun markPushed(batch: PushBatch) {
        batch.transactions.forEach { sent -> txs[sent.id]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) txs[sent.id] = it.first to true } }
        batch.categories.forEach { sent -> categories[sent.id]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) categories[sent.id] = it.first to true } }
        batch.budgets.forEach { sent -> budgets[sent.key]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) budgets[sent.key] = it.first to true } }
        batch.rules.forEach { sent -> rules[sent.merchantKey]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) rules[sent.merchantKey] = it.first to true } }
        batch.meals.forEach { sent -> meals[sent.id]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) meals[sent.id] = it.first to true } }
        batch.questions.forEach { sent -> questions[sent.id]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) questions[sent.id] = it.first to true } }
        batch.appGroups.forEach { sent -> appGroups[sent.id]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) appGroups[sent.id] = it.first to true } }
        batch.appAssignments.forEach { sent ->
            appAssignments[sent.packageName]?.let { if (it.first.updatedAtMillis == sent.updatedAtMillis) appAssignments[sent.packageName] = it.first to true }
        }
    }

    override fun syncState(key: String): String? = state[key]
    override fun setSyncState(key: String, value: String) { state[key] = value }
    override fun atomically(block: () -> Unit) { transactionsOpened++; block() }

    override fun transaction(id: String): Tx? = txs[id]?.first
    override fun categoryUpdatedAt(id: String) = categories[id]?.first?.updatedAtMillis
    override fun budgetUpdatedAt(categoryId: String, month: String) = budgets["$categoryId/$month"]?.first?.updatedAtMillis
    override fun ruleUpdatedAt(merchantKey: String) = rules[merchantKey]?.first?.updatedAtMillis
    override fun questionUpdatedAt(id: String) = questions[id]?.first?.updatedAtMillis
    override fun mealUpdatedAt(id: String) = meals[id]?.first?.updatedAtMillis
    override fun putPulled(meal: Meal) { meals[meal.id] = meal to true }

    override fun putPulled(tx: Tx) { txs[tx.id] = tx to true }
    override fun putPulled(category: Category) { categories[category.id] = category to true }
    override fun putPulled(budget: Budget) { budgets[budget.key] = budget to true }
    override fun putPulled(rule: MerchantRule) { rules[rule.merchantKey] = rule to true }
    override fun putPulled(account: Account, payload: String) { accounts[account.id] = account }
    override fun putPulled(question: Question, payload: String) { questions[question.id] = question to true }
    override fun putPulledNotification(item: CapturedNotification): Boolean = notifications.putIfAbsent(item.key, item) == null

    override fun saveSummaries(rows: List<DailySummaryRow>, receivedAtMillis: Long) { rows.forEach { summaries[it.date] = it.payload } }
    override fun pruneSummaries(beforeDate: String) { summaries.keys.removeIf { it < beforeDate } }

    data class CollectedRow(val record: CollectedRecord, val syncedAtMillis: Long?)

    /** Like [Store.collect]: a new local seq, an id already there ignored. */
    fun collect(record: CollectedRecord): Boolean {
        if (collected.containsKey(record.id)) return false
        collected[record.id] = CollectedRow(record.copy(seq = collected.size + 1L), syncedAtMillis = null)
        return true
    }

    override fun unsyncedCollected(afterSeq: Long, limit: Int) =
        collected.values.filter { it.syncedAtMillis == null && it.record.seq > afterSeq }.map { it.record }.take(limit)
    override fun markCollectedSynced(ids: Collection<String>, atMillis: Long) {
        ids.forEach { id -> collected[id]?.let { if (it.syncedAtMillis == null) collected[id] = it.copy(syncedAtMillis = atMillis) } }
    }

    private val Budget.key get() = "$categoryId/$month"
}

/** The full node, in memory: last write wins and a seq per applied change, like the Go store. */
class MemoryRemote(private val pageSize: Int = 500) : Remote {
    val calls = mutableListOf<String>()
    private val rows = linkedMapOf<String, Pair<Long, RemoteChange>>()
    private var seq = 0L
    var summaries: List<DailySummaryRow> = emptyList()
    var summariesAsOf = "2026-11-25T15:00:00Z"
    val sinceAsked = mutableListOf<String?>()

    private fun updatedAt(change: RemoteChange): Long = when (change) {
        is RemoteChange.Transaction -> change.tx.updatedAtMillis
        is RemoteChange.CategoryChange -> change.category.updatedAtMillis
        is RemoteChange.BudgetChange -> change.budget.updatedAtMillis
        is RemoteChange.RuleChange -> change.rule.updatedAtMillis
        is RemoteChange.Notification -> 0
        is RemoteChange.AccountChange -> change.account.updatedAtMillis
        is RemoteChange.QuestionChange -> change.question.updatedAtMillis
        is RemoteChange.MealChange -> change.meal.updatedAtMillis
        is RemoteChange.AppGroupChange -> change.group.updatedAtMillis
        is RemoteChange.AppAssignmentChange -> change.assignment.updatedAtMillis
        is RemoteChange.TagChange -> change.tag.updatedAtMillis
        is RemoteChange.HealthPriorityChange -> change.version.updatedAtMillis
    }

    /** Stores a version on the full node; it wins only when newer. */
    fun write(key: String, change: (Long) -> RemoteChange) {
        val candidate = change(0)
        val current = rows[key]
        if (current != null && updatedAt(current.second) >= updatedAt(candidate)) return
        seq++
        rows[key] = seq to change(seq)
    }

    var skewMillis: Long? = null
    val answers = mutableListOf<Question>()

    /** Collected records as the full node holds them: one per id (append-only). */
    val collectedReceived = linkedMapOf<String, CollectedRecord>()
    /** Kinds this full node stores; others are deferred, as by an older full node. */
    var collectedKinds: Set<String>? = null
    /** Fails the push with this number (1-based) after storing it, as a lost answer does. */
    var failPush: Int? = null
    private var pushes = 0

    override fun push(batch: PushBatch): PushReply {
        calls += "push"
        pushes++
        val acked = batch.collected.filter { collectedKinds?.contains(it.kind) ?: true }
        acked.forEach { collectedReceived.putIfAbsent(it.id, it) }
        if (pushes == failPush) throw ServerException("сервер недоступен", retryable = true)
        answers += batch.questions
        batch.transactions.forEach { tx -> write("tx:${tx.id}") { RemoteChange.Transaction(it, tx) } }
        batch.categories.forEach { c -> write("cat:${c.id}") { RemoteChange.CategoryChange(it, c) } }
        batch.budgets.forEach { b -> write("budget:${b.categoryId}/${b.month}") { RemoteChange.BudgetChange(it, b) } }
        batch.rules.forEach { r -> write("rule:${r.merchantKey}") { RemoteChange.RuleChange(it, r) } }
        // Meals are versioned like the rest since stage 6: last write wins.
        batch.meals.forEach { m -> mealsReceived += m.id; write("meal:${m.id}") { RemoteChange.MealChange(it, m) } }
        batch.appGroups.forEach { g -> write("group:${g.id}") { RemoteChange.AppGroupChange(it, g) } }
        batch.appAssignments.forEach { a -> write("app:${a.packageName}") { RemoteChange.AppAssignmentChange(it, a) } }
        batch.tags.forEach { t -> write("tag:${t.id}") { RemoteChange.TagChange(it, t) } }
        // The source priority goes out as a collected record and comes back on pull (stage 6 review).
        acked.filter { it.kind == HealthWire.PRIORITY }.forEach { record ->
            HealthWire.priorityFrom(org.json.JSONObject(record.payload)) { java.time.Instant.parse(it).toEpochMilli() }?.let { v ->
                write("health_priority") { RemoteChange.HealthPriorityChange(it, v) }
            }
        }
        return PushReply(skewMillis, acked.map { it.id }.toSet())
    }

    fun assignment(pkg: String): AppAssignment? = (rows["app:$pkg"]?.second as? RemoteChange.AppAssignmentChange)?.assignment
    fun group(id: String): AppGroup? = (rows["group:$id"]?.second as? RemoteChange.AppGroupChange)?.group

    /** Every meal version received, in order. */
    val mealsReceived = mutableListOf<String>()

    fun meal(id: String): Meal? = (rows["meal:$id"]?.second as? RemoteChange.MealChange)?.meal

    override fun pull(after: Long, withSummaries: Boolean, summariesSince: String?): PullPage {
        calls += "pull"
        if (withSummaries) sinceAsked += summariesSince
        val newer = rows.values.map { it.second }.filter { it.seq > after }.sortedBy { it.seq }
        val page = newer.take(pageSize)
        return PullPage(
            changes = page,
            next = page.lastOrNull()?.seq ?: after,
            hasMore = newer.size > pageSize,
            summaries = if (withSummaries) summaries else null,
            summariesAsOf = if (withSummaries) summariesAsOf else null,
        )
    }
}

class SyncSessionTest {
    private val today = LocalDate.of(2026, 11, 25)

    private fun tx(id: String, updated: Long, category: String?, state: String = TxState.ANSWERED, merchant: String = "MAGNUM") = Tx(
        id = id, notificationKey = id, packageName = "kz.kaspi.mobile", occurredAtMillis = 1_000,
        amountMinor = 250_000, currency = "KZT", direction = Direction.OUTFLOW, kind = Kind.PURCHASE,
        merchant = merchant, category = category, note = "", state = state, updatedAtMillis = updated,
    )

    // --- merge rule --------------------------------------------------------

    private fun meal(id: String, text: String, updated: Long, kind: MealKind = MealKind.LUNCH) =
        Meal(id, text, eatenAtMillis = 1_000, kind = kind, loggedAtMillis = 1_000, updatedAtMillis = updated)

    // --- app groups (ticket 07) ----------------------------------------------

    @Test fun anAppMovedOnThePhoneReachesTheFullNodeAndAMoveThereComesBack() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        // The phone moves Instagram to work and renames a group.
        replica.appAssignments["com.instagram.android"] = AppAssignment("com.instagram.android", "work", 1_000) to false
        replica.appGroups["social"] = AppGroup("social", "Соцсетки", updatedAtMillis = 1_000) to false
        SyncSession(replica, remote).run(today)
        assertEquals("work", remote.assignment("com.instagram.android")!!.groupId)
        assertEquals("Соцсетки", remote.group("social")!!.label)
        assertTrue(replica.appAssignments.getValue("com.instagram.android").second)
        assertTrue(replica.unsyncedAppGroups(10).isEmpty())

        // A newer move made on the full node comes back and wins.
        remote.write("app:com.instagram.android") { RemoteChange.AppAssignmentChange(it, AppAssignment("com.instagram.android", "video", 3_000)) }
        val report = SyncSession(replica, remote).run(today)
        assertEquals(AppAssignment("com.instagram.android", "video", 3_000), replica.appAssignments.getValue("com.instagram.android").first)
        assertEquals(1, report.pulled.appGroups)
        assertEquals("video", AppGroupBook(replica.appGroups.values.map { it.first }, replica.appAssignments.values.map { it.first }).groupOf("com.instagram.android"))
    }

    @Test fun anUnsentAppMoveSurvivesAPullOfAnOlderOne() {
        val replica = MemoryReplica()
        replica.appAssignments["com.whatsapp"] = AppAssignment("com.whatsapp", "work", 200) to false
        val page = PullPage(listOf(
            RemoteChange.AppAssignmentChange(7, AppAssignment("com.whatsapp", "social", 100)),
            RemoteChange.AppGroupChange(8, AppGroup("games", "Игрушки", hidden = true, updatedAtMillis = 100)),
        ), 8, false)
        val result = PullApplier.apply(replica, page, today)
        assertEquals(1, result.counts.appGroups)
        assertEquals("work", replica.appAssignments.getValue("com.whatsapp").first.groupId)
        assertEquals(listOf("com.whatsapp"), replica.unsyncedAppAssignments(10).map { it.packageName })
        assertTrue(replica.appGroups.getValue("games").first.hidden)
    }

    @Test fun mealsArePushedOnceAndMarkedSynced() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        replica.meals["meal-1"] = meal("meal-1", "омлет, творог", 1_000) to false
        SyncSession(replica, remote).run(LocalDate.of(2026, 11, 25))
        assertEquals(listOf("meal-1"), remote.mealsReceived)
        assertTrue(replica.meals.getValue("meal-1").second)
        remote.calls.clear()
        SyncSession(replica, remote).run(LocalDate.of(2026, 11, 25))
        // One empty push still goes: it carries the listener state (stage 5a, D8).
        assertEquals(listOf("push", "pull"), remote.calls)
        assertEquals(1, remote.mealsReceived.size)
    }

    @Test fun aMealEditedOnBothSidesEndsAsTheLastWriteOnBoth() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        replica.meals["meal-1"] = meal("meal-1", "", 1_000) to false
        SyncSession(replica, remote).run(today)
        // The full node edits it at 3 000, the phone at 2 000 (offline).
        remote.write("meal:meal-1") { RemoteChange.MealChange(it, meal("meal-1", "плов", 3_000, MealKind.DINNER)) }
        replica.meals["meal-1"] = meal("meal-1", "лагман", 2_000) to false

        val report = SyncSession(replica, remote).run(today)
        // The phone's older edit was sent (kept as a version there) but lost.
        assertEquals(listOf("meal-1", "meal-1"), remote.mealsReceived)
        assertEquals("плов", remote.meal("meal-1")!!.description)
        assertEquals("плов", replica.meals.getValue("meal-1").first.description)
        assertEquals(MealKind.DINNER, replica.meals.getValue("meal-1").first.kind)
        assertTrue(replica.meals.getValue("meal-1").second)
        assertEquals(1, report.pulled.meals)
    }

    @Test fun aNewerPhoneEditOfAMealWinsOnTheFullNode() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        remote.write("meal:meal-1") { RemoteChange.MealChange(it, meal("meal-1", "плов", 1_000)) }
        SyncSession(replica, remote).run(today)
        assertEquals("плов", replica.meals.getValue("meal-1").first.description)
        replica.meals["meal-1"] = meal("meal-1", "плов с салатом", 5_000).copy(deleted = true) to false
        SyncSession(replica, remote).run(today)
        assertEquals("плов с салатом", remote.meal("meal-1")!!.description)
        assertTrue(remote.meal("meal-1")!!.deleted)
        assertTrue(replica.meals.getValue("meal-1").first.deleted)
    }

    @Test fun anUnsentMealEditSurvivesAPullOfAnOlderVersion() {
        val replica = MemoryReplica()
        replica.meals["meal-1"] = meal("meal-1", "свежее", 200) to false
        val result = PullApplier.apply(replica, PullPage(listOf(RemoteChange.MealChange(7, meal("meal-1", "старое", 100))), 7, false), today)
        assertEquals(0, result.counts.meals)
        assertEquals("свежее", replica.meals.getValue("meal-1").first.description)
        assertEquals(listOf("meal-1"), replica.unsyncedMeals(10).map { it.id })
    }

    @Test fun newerRemoteWinsEqualIsANoOpOlderLoses() {
        assertTrue(PhoneMerge.remoteWins(local = null, remote = 1))
        assertTrue(PhoneMerge.remoteWins(local = 1, remote = 2))
        assertFalse(PhoneMerge.remoteWins(local = 2, remote = 2))
        assertFalse(PhoneMerge.remoteWins(local = 3, remote = 2))
    }

    @Test fun anUnsentLocalEditSurvivesAPullOfAnOlderVersion() {
        val replica = MemoryReplica().apply { edit(tx("t1", updated = 200, category = "food")) }
        val result = PullApplier.apply(replica, PullPage(listOf(RemoteChange.Transaction(5, tx("t1", 100, "groceries"))), 5, false), today)

        assertEquals("food", replica.transaction("t1")!!.category)
        // Still unsent: it goes out on the next push.
        assertEquals(listOf("t1"), replica.unsyncedTransactions(10).map { it.id })
        assertEquals(0, result.transactions)
        assertEquals("5", replica.syncState(SyncKeys.REMOTE_SEQ))
    }

    @Test fun aNewerPulledVersionReplacesTheLocalRowAndIsNotPushedBack() {
        val replica = MemoryReplica().apply { edit(tx("t1", updated = 100, category = "groceries")) }
        PullApplier.apply(replica, PullPage(listOf(RemoteChange.Transaction(5, tx("t1", 300, "food"))), 5, false), today)

        assertEquals("food", replica.transaction("t1")!!.category)
        assertTrue(replica.unsyncedTransactions(10).isEmpty())
    }

    @Test fun aPageIsAppliedInOneLocalTransactionWithItsCursor() {
        val replica = MemoryReplica()
        PullApplier.apply(replica, PullPage(listOf(RemoteChange.RuleChange(9, MerchantRule("magnum", "groceries", updatedAtMillis = 1))), 9, false), today)
        assertEquals(1, replica.transactionsOpened)
        assertEquals("9", replica.syncState(SyncKeys.REMOTE_SEQ))
    }

    // --- no asking, no learning -------------------------------------------

    @Test fun aPullNeitherAsksNorLearns() {
        val replica = MemoryReplica()
        val result = PullApplier.apply(replica, PullPage(listOf(
            RemoteChange.Transaction(1, tx("answered", 10, "food", TxState.ANSWERED, merchant = "BURGER")),
            RemoteChange.Transaction(2, tx("pending", 10, null, TxState.PENDING, merchant = "NEW SHOP")),
        ), 2, false), today)

        // An answered operation does not teach its merchant: rules come only as rules.
        assertTrue(replica.rules.isEmpty())
        // Only operations that no longer need a question are reported, so their
        // notifications can be withdrawn; a pending one is not asked about.
        assertEquals(listOf("answered"), result.settledTxIds)
        assertEquals(TxState.PENDING, replica.transaction("pending")!!.state)
    }

    // --- ordering ----------------------------------------------------------

    @Test fun aSyncPushesBeforeItPulls() {
        val replica = MemoryReplica().apply { edit(tx("t1", 200, "food")) }
        val remote = MemoryRemote()
        SyncSession(replica, remote).run(today)
        assertEquals(listOf("push", "pull"), remote.calls)
    }

    @Test fun anEditMadeOfflineIsNotOverwrittenByTheServersOlderCopy() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        // The full node has the operation as it was first sent.
        remote.write("tx:t1") { RemoteChange.Transaction(it, tx("t1", 100, "groceries")) }
        // Offline, the user corrected it; the cursor is behind.
        replica.edit(tx("t1", 200, "food"))

        SyncSession(replica, remote).run(today)

        assertEquals("food", replica.transaction("t1")!!.category)
        assertTrue(replica.unsyncedTransactions(10).isEmpty())
    }

    @Test fun aNewerEditOnTheFullNodeWinsOverAnOlderUnsentOne() {
        val replica = MemoryReplica().apply { edit(tx("t1", 100, "groceries")) }
        val remote = MemoryRemote()
        remote.write("tx:t1") { RemoteChange.Transaction(it, tx("t1", 300, "food")) }

        SyncSession(replica, remote).run(today)

        assertEquals("food", replica.transaction("t1")!!.category)
    }

    @Test fun pullFollowsTheCursorUntilThereIsNoMore() {
        val replica = MemoryReplica()
        val remote = MemoryRemote(pageSize = 2)
        (1..5).forEach { n -> remote.write("rule:m$n") { RemoteChange.RuleChange(it, MerchantRule("m$n", "food", updatedAtMillis = n.toLong())) } }

        val report = SyncSession(replica, remote).run(today)

        assertEquals(5, replica.rules.size)
        assertEquals("5", replica.syncState(SyncKeys.REMOTE_SEQ))
        assertEquals(listOf("push", "pull", "pull", "pull"), remote.calls)
        assertEquals(5, report.pulled.rules)
        // A second sync starts from the cursor and gets nothing.
        remote.calls.clear()
        assertEquals(0, SyncSession(replica, remote).run(today).pulled.total)
    }

    // --- restore -----------------------------------------------------------

    @Test fun restoreIntoAnEmptyDatabaseBringsEverythingBack() {
        val remote = MemoryRemote(pageSize = 2)
        val notification = CapturedNotification("n1", "kz.kaspi.mobile", "Kaspi Gold", "Покупка: 650 ₸", 1_000, 1_000)
        remote.write("n:n1") { RemoteChange.Notification(it, notification) }
        remote.write("tx:n1") { RemoteChange.Transaction(it, tx("n1", 10, "c-build")) }
        remote.write("cat:c-build") { RemoteChange.CategoryChange(it, Category("c-build", "Строй материалы", CategoryDirection.OUTFLOW, updatedAtMillis = 5)) }
        remote.write("budget:c-build/*") { RemoteChange.BudgetChange(it, Budget("c-build", "*", 5_000_000, 6)) }
        remote.write("rule:magazin stroymaterialov") { RemoteChange.RuleChange(it, MerchantRule("magazin stroymaterialov", "c-build", updatedAtMillis = 7)) }
        val replica = MemoryReplica()

        val report = SyncSession(replica, remote).run(today)

        assertEquals("Покупка: 650 ₸", replica.notifications["n1"]!!.body)
        assertEquals("c-build", replica.transaction("n1")!!.category)
        assertEquals("Строй материалы", replica.categories["c-build"]!!.first.label)
        assertEquals(5_000_000L, replica.budgets["c-build/*"]!!.first.limitMinor)
        assertEquals("c-build", replica.rules["magazin stroymaterialov"]!!.first.category)
        // Restored rows are already on the full node: nothing to send back.
        assertTrue(replica.unsyncedTransactions(10).isEmpty() && replica.unsyncedRules(10).isEmpty())
        assertEquals(5, report.pulled.total)
        assertEquals(1, report.pulled.notifications)
    }

    @Test fun aFreshInstallsSeedCategoriesDoNotOverwriteTheRestoredOnes() {
        // A new install seeds built-in categories with updated_at 0 and sends them first.
        val replica = MemoryReplica().apply { categories["groceries"] = Category("groceries", "Продукты", CategoryDirection.OUTFLOW, updatedAtMillis = 0) to false }
        val remote = MemoryRemote()
        remote.write("cat:groceries") { RemoteChange.CategoryChange(it, Category("groceries", "Еда домой", CategoryDirection.OUTFLOW, updatedAtMillis = 50)) }

        SyncSession(replica, remote).run(today)

        assertEquals("Еда домой", replica.categories["groceries"]!!.first.label)
    }

    // --- daily summaries ---------------------------------------------------

    @Test fun firstSyncAsksForSummariesWithoutASinceAndKeepsNinetyDays() {
        val replica = MemoryReplica().apply { summaries["2026-08-01"] = "{}" }
        val remote = MemoryRemote().apply { summaries = listOf(DailySummaryRow("2026-11-25", "{\"date\":\"2026-11-25\"}"), DailySummaryRow("2026-08-28", "{}")) }

        val report = SyncSession(replica, remote).run(today)

        assertEquals(listOf<String?>(null), remote.sinceAsked)
        assertEquals(listOf("2026-08-28", "2026-11-25"), replica.summaries.keys.toList())
        assertEquals("2026-11-25T15:00:00Z", replica.syncState(SyncKeys.SUMMARIES_AS_OF))
        assertEquals(2, report.summaries)

        // The next sync sends back the full node's own time, not the phone's.
        remote.summariesAsOf = "2026-11-26T08:00:00Z"
        SyncSession(replica, remote).run(today)
        assertEquals("2026-11-25T15:00:00Z", remote.sinceAsked[1])
    }

    @Test fun summariesAreOverwrittenAsAWhole() {
        val replica = MemoryReplica().apply { summaries["2026-11-25"] = "{\"old\":true}" }
        val remote = MemoryRemote().apply { summaries = listOf(DailySummaryRow("2026-11-25", "{\"new\":true}")) }
        SyncSession(replica, remote).run(today)
        assertEquals("{\"new\":true}", replica.summaries["2026-11-25"])
        assertNull(replica.summaries["2026-11-24"])
    }
}

class SyncSession5aTest {
    private val today = LocalDate.of(2026, 11, 26)

    private fun question(id: String, answer: String? = null, updated: Long = 1_000) = Question(
        id = id, kind = Question.VANISHED, operationIds = listOf("stmt-1"), line = null, options = listOf("restore", "ok"),
        createdAtMillis = 1_000, answer = answer, answeredAtMillis = if (answer != null) updated else null, updatedAtMillis = updated,
    )

    @Test fun answersArePushedAndMarkedSynced() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        replica.questions["q-1"] = question("q-1", "restore", updated = 2_000) to false
        SyncSession(replica, remote).run(today)
        assertEquals(listOf("q-1"), remote.answers.map { it.id })
        assertTrue(replica.questions.getValue("q-1").second)
    }

    @Test fun pulledQuestionsFollowLastWriteWinsAndAccountsAlwaysReplace() {
        val replica = MemoryReplica()
        val remote = MemoryRemote()
        replica.questions["q-1"] = question("q-1", "ok", updated = 5_000) to false
        remote.write("q:q-1") { RemoteChange.QuestionChange(it, question("q-1", updated = 3_000), "{}") }
        val account = Account("acc-1", "Kaspi Gold *1111", "kaspi", "Kaspi Gold", "debit", true, "true", "2026-01-01", "2026-11-24",
            "statement-1", "parsed", 3, 1, listOf("Покупка"), false, 0, 1, 4_000)
        remote.write("acc:acc-1") { RemoteChange.AccountChange(it, account, "{}") }
        val report = SyncSession(replica, remote).run(today)
        assertEquals("the newer local answer stays", "ok", replica.questions.getValue("q-1").first.answer)
        assertEquals(1, report.pulled.accounts)
        assertEquals("Kaspi Gold *1111", replica.accounts.getValue("acc-1").label)
    }

    @Test fun clockSkewFromThePushIsKept() {
        val replica = MemoryReplica()
        val remote = MemoryRemote().apply { skewMillis = 180_000 }
        SyncSession(replica, remote).run(today)
        assertEquals("180000", replica.syncState(SyncKeys.CLOCK_SKEW_MS))
    }
}
