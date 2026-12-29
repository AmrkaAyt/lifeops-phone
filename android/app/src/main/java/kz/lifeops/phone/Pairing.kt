package kz.lifeops.phone

import java.security.MessageDigest

/**
 * Own transfers (ADR-0004): money moved between two of the user's banks
 * arrives as an outflow in one and an inflow in the other. Two operations are
 * one own transfer when they match exactly; anything less stays an ordinary
 * operation and the user can mark it by hand. Pure: no Android, no database.
 */
object Pairing {
    const val WINDOW_MILLIS = 10 * 60_000L

    fun canPair(a: Tx, b: Tx, banks: Set<String>): Boolean =
        a.id != b.id &&
            eligible(a, banks) && eligible(b, banks) &&
            a.packageName != b.packageName &&
            a.direction != b.direction &&
            a.amountMinor == b.amountMinor &&
            a.currency == b.currency &&
            kotlin.math.abs(a.occurredAtMillis - b.occurredAtMillis) <= WINDOW_MILLIS

    /** One side on its own: from a selected bank, unpaired, live, and not given another category by the user. */
    private fun eligible(tx: Tx, banks: Set<String>): Boolean =
        tx.packageName in banks &&
            tx.transferPairId == null &&
            tx.state != TxState.DELETED &&
            !(tx.state == TxState.ANSWERED && tx.category != Categories.OWN_TRANSFER)

    /** The matching operation closest in time to [tx], or null. */
    fun partnerFor(tx: Tx, candidates: List<Tx>, banks: Set<String>): Tx? =
        candidates
            .filter { canPair(tx, it, banks) }
            .minWithOrNull(compareBy<Tx>({ kotlin.math.abs(it.occurredAtMillis - tx.occurredAtMillis) }, { it.id }))

    /**
     * Pairs stored history: closest matches first, each operation at most once.
     * Used after an upgrade and on every re-read.
     */
    fun pairAll(txs: List<Tx>, banks: Set<String>): List<Pair<Tx, Tx>> {
        val outflows = txs.filter { it.direction == Direction.OUTFLOW && eligible(it, banks) }
        val inflows = txs
            .filter { it.direction == Direction.INFLOW && eligible(it, banks) }
            .groupBy { it.currency to it.amountMinor }
        val candidates = outflows.flatMap { out ->
            inflows[out.currency to out.amountMinor].orEmpty()
                .filter { canPair(out, it, banks) }
                .map { out to it }
        }.sortedWith(compareBy({ kotlin.math.abs(it.first.occurredAtMillis - it.second.occurredAtMillis) }, { it.first.id }, { it.second.id }))

        val taken = mutableSetOf<String>()
        return candidates.filter { (out, into) ->
            if (out.id in taken || into.id in taken) return@filter false
            taken += out.id
            taken += into.id
            true
        }
    }

    /** Both sides marked as one own transfer. The pair id is the same whichever side came first. */
    fun link(a: Tx, b: Tx, now: Long): Pair<Tx, Tx> {
        val id = pairId(a, b)
        fun mark(tx: Tx) = tx.copy(
            category = Categories.OWN_TRANSFER,
            state = if (tx.state == TxState.ANSWERED) TxState.ANSWERED else TxState.AUTO,
            transferPairId = id,
            updatedAtMillis = now,
        )
        return mark(a) to mark(b)
    }

    /**
     * The other side of a pair the user broke. What pairing set is undone: the
     * category falls back to [guess] and an outflow is asked about again. A
     * category the user gave explicitly is kept.
     */
    fun release(tx: Tx, guess: String?, now: Long): Tx {
        if (tx.state == TxState.ANSWERED || tx.state == TxState.DELETED) {
            return tx.copy(transferPairId = null, updatedAtMillis = now)
        }
        return tx.copy(
            category = guess,
            state = if (tx.direction == Direction.INFLOW) TxState.AUTO else TxState.PENDING,
            transferPairId = null,
            updatedAtMillis = now,
        )
    }

    fun pairId(a: Tx, b: Tx): String {
        val joined = listOf(a.id, b.id).sorted().joinToString("\u001f")
        val digest = MessageDigest.getInstance("SHA-256").digest(joined.toByteArray(Charsets.UTF_8))
        return "pair-" + digest.take(12).joinToString("") { "%02x".format(it) }
    }
}
