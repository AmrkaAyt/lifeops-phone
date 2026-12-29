package kz.lifeops.phone

import android.content.Context

/**
 * What happens to a captured notification: stored, read into an operation,
 * paired with its other side when it is an own transfer, categorised from what
 * the user taught earlier, and asked about when not. Everything here is
 * local; the full node is not involved.
 */
object Ledger {

    /** Only recent operations are asked about; older ones wait in the "Уточнить" list. */
    private const val ASK_WINDOW_MILLIS = 24 * 60 * 60_000L

    fun onCaptured(context: Context, notification: CapturedNotification) {
        val store = Store.get(context)
        if (!store.saveNotification(notification)) return
        if (store.isRepost(notification)) return
        record(context, store, notification, ask = true)
    }

    /**
     * Reads stored notifications that have no operation yet. After a parser
     * change it also re-reads operations the user has not confirmed, so a
     * misreading (cashback taken for a purchase) is corrected. Anything the
     * user answered or edited is left as it is. Finally pairs own transfers
     * in stored history, so operations captured before pairing existed are
     * paired too.
     */
    fun reparse(context: Context): Int {
        val store = Store.get(context)
        val settings = Settings(context)
        if (settings.parserVersion != Parser.VERSION) {
            store.recentNotifications(Int.MAX_VALUE).forEach { notification ->
                val existing = store.transaction(notification.key) ?: return@forEach
                if (existing.state == TxState.DELETED) return@forEach
                if (existing.state == TxState.ANSWERED) {
                    // The user's answer stands; only the printed balance is added.
                    val balance = Parser.parse(notification.title, notification.body)?.balanceMinor
                    if (balance != null && existing.balanceAfterMinor == null) {
                        store.updateTransaction(existing.copy(balanceAfterMinor = balance, updatedAtMillis = System.currentTimeMillis()))
                    }
                    return@forEach
                }
                val built = build(store, notification) ?: run {
                    val now = System.currentTimeMillis()
                    store.updateTransactions(listOfNotNull(
                        existing.copy(state = TxState.DELETED, transferPairId = null, updatedAtMillis = now),
                        store.pairPartner(existing)?.let { Pairing.release(it, guessFor(store, it), now) },
                    ))
                    Asker.cancel(context, existing.id)
                    return@forEach
                }
                // A pair survives a re-read; pairing decided the category, not the parser.
                val reread = if (existing.transferPairId == null) built else built.copy(
                    category = existing.category,
                    state = existing.state,
                    transferPairId = existing.transferPairId,
                )
                // What the full node decided survives too: account, statement
                // evidence, its category mark, unknown wire fields (stage 5a).
                val fresh = reread.copy(
                    source = existing.source,
                    accountId = existing.accountId,
                    statementConfirmed = existing.statementConfirmed,
                    timeKnown = existing.timeKnown,
                    localDate = existing.localDate,
                    amountMinor = if (existing.statementConfirmed) existing.amountMinor else reread.amountMinor,
                    category = if (existing.categorySetBy != null) existing.category else reread.category,
                    state = if (existing.categorySetBy != null) existing.state else reread.state,
                    categorySetBy = existing.categorySetBy,
                    extra = existing.extra,
                )
                if (fresh.copy(updatedAtMillis = 0) != existing.copy(updatedAtMillis = 0)) {
                    store.updateTransaction(fresh)
                    if (fresh.state != TxState.PENDING) Asker.cancel(context, fresh.id)
                }
            }
            settings.parserVersion = Parser.VERSION
        }
        var created = 0
        store.notificationsWithoutTransaction().forEach { notification ->
            if (store.isRepost(notification)) return@forEach
            if (record(context, store, notification, ask = false)) created++
        }
        pairHistory(context, store, settings.packages)
        recategorize(context)
        return created
    }

    /**
     * Moves operations out of "Другое" once a category fits their note or
     * merchant, and remembers the merchant so the next purchase there is
     * sorted without asking. Returns how many moved. [learn] is false after a
     * pull: what the full node sent must not teach rules on its own.
     */
    fun recategorize(context: Context, learn: Boolean = true): Int {
        val store = Store.get(context)
        val moved = Recategorize.plan(store.uncategorizedTransactions(), store.categories(), System.currentTimeMillis())
        if (moved.isEmpty()) return 0
        store.updateTransactions(moved)
        if (learn) {
            moved.filter { it.state == TxState.ANSWERED && it.kind != Kind.TRANSFER }
                .forEach { tx -> tx.category?.let { learn(store, tx.merchant, it) } }
        }
        SyncWorker.kickIfConfigured(context)
        return moved.size
    }

    /**
     * After a pull: pair own transfers and re-sort "Другое" against the
     * categories that arrived, and withdraw questions the full node settled.
     * The parser re-read is not run, nothing is asked and no merchant is
     * learned: a pulled change went into [Store] directly, past [answer] and
     * [edit].
     */
    fun afterPull(context: Context, report: SyncReport) {
        val store = Store.get(context)
        report.settledTxIds.forEach { Asker.cancel(context, it) }
        pairHistory(context, store, Settings(context).packages)
        recategorize(context, learn = false)
    }

    private fun record(context: Context, store: Store, notification: CapturedNotification, ask: Boolean): Boolean {
        val tx = build(store, notification) ?: return false
        if (!store.insertTransaction(tx)) return false
        if (pairNew(context, store, tx)) return true

        val recent = System.currentTimeMillis() - tx.occurredAtMillis < ASK_WINDOW_MILLIS
        if (ask && recent && tx.state == TxState.PENDING && Settings(context).askEnabled) {
            Asker.ask(context, tx, suggestions(store, tx))
        }
        return true
    }

    /** Links [tx] with its other side if there is one. Returns true when paired. */
    private fun pairNew(context: Context, store: Store, tx: Tx): Boolean {
        val partner = Pairing.partnerFor(tx, store.pairCandidates(tx), Settings(context).packages) ?: return false
        val (a, b) = Pairing.link(tx, partner, System.currentTimeMillis())
        store.updateTransactions(listOf(a, b))
        Asker.cancel(context, a.id)
        Asker.cancel(context, b.id)
        return true
    }

    private fun pairHistory(context: Context, store: Store, banks: Set<String>) {
        val now = System.currentTimeMillis()
        val linked = Pairing.pairAll(store.unpairedTransactions(), banks).map { (a, b) -> Pairing.link(a, b, now) }
        if (linked.isEmpty()) return
        store.updateTransactions(linked.flatMap { listOf(it.first, it.second) })
        linked.forEach { (a, b) -> Asker.cancel(context, a.id); Asker.cancel(context, b.id) }
    }

    private fun build(store: Store, notification: CapturedNotification): Tx? {
        val operation = Parser.parse(notification.title, notification.body) ?: return null
        val learned = if (operation.kind == Kind.TRANSFER || operation.direction == Direction.INFLOW) null else store.ruleFor(operation.merchant)
        val guess = learned ?: store.categories().guess(operation.kind, operation.direction, operation.merchant + " " + notification.body)
        val state = if (operation.direction == Direction.INFLOW || learned != null) TxState.AUTO else TxState.PENDING

        return Tx(
            id = notification.key,
            notificationKey = notification.key,
            packageName = notification.packageName,
            occurredAtMillis = notification.postedAtMillis,
            amountMinor = operation.amountMinor,
            currency = operation.currency,
            direction = operation.direction,
            kind = operation.kind,
            merchant = operation.merchant,
            category = guess,
            note = "",
            state = state,
            updatedAtMillis = System.currentTimeMillis(),
            accountHint = operation.accountHint,
            balanceAfterMinor = operation.balanceMinor,
        )
    }

    /** What a released side of a pair falls back to, without the notification text. */
    private fun guessFor(store: Store, tx: Tx): String? =
        store.categories().guess(tx.kind, tx.direction, tx.merchant).takeIf { it != Categories.OWN_TRANSFER }

    /**
     * Applies the user's answer. [category] comes from a button or the edit
     * screen; [note] is free text ("обед с коллегами"), which also picks a
     * category when it names one.
     */
    fun answer(context: Context, id: String, category: String?, note: String?) {
        val store = Store.get(context)
        val tx = store.transaction(id) ?: return
        val cleanNote = note?.trim().orEmpty()
        val explicit = category ?: store.categories().fromAnswer(cleanNote)
        val updated = tx.copy(
            category = explicit ?: tx.category ?: Categories.OTHER,
            note = cleanNote.ifEmpty { tx.note },
            state = TxState.ANSWERED,
            updatedAtMillis = System.currentTimeMillis(),
        )
        save(context, store, tx, updated)
        if (explicit != null) {
            // Transfers to a person are asked every time: the same person can
            // be paid back for lunch one day and for rent the next.
            learn(store, if (tx.kind == Kind.TRANSFER) "" else tx.merchant, explicit)
        }
        Asker.cancel(context, id)
        SyncWorker.kickIfConfigured(context)
    }

    /** The user's own edit from the app. Teaches the merchant rule like an answer does. */
    fun edit(context: Context, updated: Tx) {
        val store = Store.get(context)
        val before = store.transaction(updated.id)
        save(context, store, before, updated.copy(updatedAtMillis = System.currentTimeMillis()))
        val category = updated.category
        if (updated.state == TxState.ANSWERED && category != null && updated.kind != Kind.TRANSFER) {
            learn(store, updated.merchant, category)
        }
        // "Переводы людям" left as preselected with a note like "такси": the note wins.
        recategorize(context)
        Asker.cancel(context, updated.id)
        SyncWorker.kickIfConfigured(context)
    }

    /**
     * Stores the user's change and keeps the pair consistent: leaving own
     * transfer (another category, or "Это не операция") breaks the pair on
     * both sides; marking an operation as own transfer looks for its other
     * side. A hand-marked transfer without a match stays unpaired.
     */
    private fun save(context: Context, store: Store, before: Tx?, after: Tx) {
        val isOwn = after.category == Categories.OWN_TRANSFER && after.state != TxState.DELETED
        val pairId = before?.transferPairId
        when {
            pairId != null && !isOwn -> {
                val partner = store.pairPartner(before)
                store.updateTransactions(listOfNotNull(
                    after.copy(transferPairId = null),
                    partner?.let { Pairing.release(it, guessFor(store, it), after.updatedAtMillis) },
                ))
            }
            pairId != null -> store.updateTransaction(after.copy(transferPairId = pairId))
            else -> {
                val unpaired = after.copy(transferPairId = null)
                store.updateTransaction(unpaired)
                if (isOwn) pairNew(context, store, unpaired)
            }
        }
    }

    /** Own transfers are found by pairing, never by merchant: a rule would hide spending silently. */
    private fun learn(store: Store, merchant: String, category: String) {
        if (category == Categories.OWN_TRANSFER) return
        store.remember(merchant, category)
    }

    fun suggestions(store: Store, tx: Tx): List<String> {
        val book = store.categories()
        val allowed = book.offered(tx.direction).map { it.id }.toSet() +
            (if (tx.kind == Kind.TRANSFER) setOf(Categories.OWN_TRANSFER) else emptySet())
        val defaults = if (tx.kind == Kind.TRANSFER) {
            listOf("transfers", Categories.OWN_TRANSFER)
        } else {
            listOf("food", "groceries", "transport")
        }
        return (listOfNotNull(tx.category) + store.mostUsedCategories(4) + defaults)
            .filter { it in allowed && it != Categories.OTHER }
            .distinct()
            .take(2)
    }
}
