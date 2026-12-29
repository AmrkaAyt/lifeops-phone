package kz.lifeops.phone

/**
 * Re-sorts operations left in "Другое" when the categories change. A free-text
 * answer such as "Строй материалы" that matched nothing was kept as the note,
 * so once a category for it exists (or a keyword is added) the operation moves
 * there. A category the user chose explicitly, other than "Другое", is never
 * changed. Pure: no Android, no database.
 */
object Recategorize {

    /** The default for a transfer to a person; a note naming something else beats it. */
    private const val TRANSFERS = "transfers"

    fun plan(txs: List<Tx>, book: CategoryBook, now: Long): List<Tx> = txs.mapNotNull { tx ->
        if (tx.state == TxState.DELETED || tx.direction != Direction.OUTFLOW) return@mapNotNull null
        val byNote = tx.note.takeIf { it.isNotBlank() }?.let(book::fromAnswer)
        val found = if (tx.kind == Kind.TRANSFER) {
            // A person's name says nothing about what the money was for: only the note counts.
            if (tx.category != null && tx.category != Categories.OTHER && tx.category != TRANSFERS) return@mapNotNull null
            byNote
        } else {
            if (tx.category != null && tx.category != Categories.OTHER) return@mapNotNull null
            byNote ?: book.guess(tx.kind, tx.direction, tx.merchant)
        }
        if (found == null || found == Categories.OTHER || found == tx.category) return@mapNotNull null
        tx.copy(category = found, updatedAtMillis = now)
    }
}
