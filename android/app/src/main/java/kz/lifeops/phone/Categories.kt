package kz.lifeops.phone

import java.util.UUID

/** Which operations a category applies to. Only [BOTH] is own transfer, which is both sides of one move. */
enum class CategoryDirection { OUTFLOW, INFLOW, BOTH }

/**
 * A user-editable label with a stable id (ADR-0010). Renaming changes only
 * the label; hiding stops it being offered but keeps old operations valid.
 * There is no hard delete.
 */
data class Category(
    val id: String,
    val label: String,
    val direction: CategoryDirection,
    val keywords: List<String> = emptyList(),
    val hidden: Boolean = false,
    val sortOrder: Int = 0,
    val updatedAtMillis: Long = 0,
)

/**
 * The categories as they are now, read from the `categories` table. Every
 * question, list and report asks this book, never a fixed list.
 */
class CategoryBook(categories: List<Category>) {
    val all: List<Category> = categories.sortedWith(compareBy({ it.sortOrder }, { it.id }))
    private val byId = all.associateBy { it.id }

    fun byId(id: String?): Category? = id?.let { byId[it] }

    /** Hidden categories still label the operations that have them. */
    fun label(id: String?): String = when (id) {
        null -> "Не уточнено"
        else -> byId[id]?.label ?: id
    }

    /**
     * What the user can pick for an operation in [direction]. Own transfer is
     * not in this list: it is a mark of its own, not a kind of spending.
     */
    fun offered(direction: Direction): List<Category> {
        val wanted = if (direction == Direction.OUTFLOW) CategoryDirection.OUTFLOW else CategoryDirection.INFLOW
        return all.filter { !it.hidden && it.direction == wanted }
    }

    /** Category inferred from merchant and text, or null when nothing matches. */
    fun guess(kind: Kind, direction: Direction, text: String): String? {
        val lower = text.lowercase()
        // The bank's own words mark a move between own accounts, paired or not:
        // the other bank's notification may never have been captured.
        val ownWords = kind != Kind.PURCHASE && kind != Kind.CASHBACK && kind != Kind.REFUND && kind != Kind.FEE &&
            OWN_TRANSFER_WORDS.containsMatchIn(lower)
        if (direction == Direction.INFLOW) {
            return when {
                kind == Kind.CASHBACK -> Categories.CASHBACK
                kind == Kind.REFUND -> Categories.REFUND
                ownWords -> Categories.OWN_TRANSFER
                kind == Kind.INCOME -> Categories.INCOME
                else -> Categories.INCOMING
            }
        }
        when (kind) {
            Kind.WITHDRAWAL -> return "cash"
            Kind.FEE -> return "fees"
            Kind.TRANSFER -> return if (ownWords) Categories.OWN_TRANSFER else "transfers"
            else -> Unit
        }
        return byKeyword(lower)
    }

    /** Matches a free-text answer like "продукты" or "кафе" to a category id. */
    fun fromAnswer(answer: String): String? {
        val lower = answer.trim().lowercase()
        if (lower.isEmpty()) return null
        val outflow = offered(Direction.OUTFLOW)
        outflow.firstOrNull { it.label.lowercase() == lower || it.label.lowercase().startsWith(lower) }?.let { return it.id }
        return byKeyword(lower)
    }

    private companion object {
        val OWN_TRANSFER_WORDS = Regex("между своими|(?:на|с|со) сво(?:й|его) сч[её]т")
    }

    private fun byKeyword(lower: String): String? =
        offered(Direction.OUTFLOW).firstOrNull { category -> category.keywords.any { it in lower } }?.id
}

/**
 * Seed data and the rules around categories. The seed is the standard
 * catalogue shared with the full node (categories/standard_keywords.json),
 * so both sides speak the same ids and keywords.
 */
object Categories {
    const val OWN_TRANSFER = "own_transfer"
    const val INCOME = "income"
    const val INCOMING = "incoming"
    const val REFUND = "refund"
    const val CASHBACK = "cashback"
    const val OTHER = "other"
    const val LOANS = "loans"

    private val outflow = CategoryDirection.OUTFLOW
    private val inflow = CategoryDirection.INFLOW

    /** The standard catalogue, generated at build from categories/standard_keywords.json. */
    val SEED: List<Category> = StandardCategories.ALL.mapIndexed { index, category -> category.copy(sortOrder = index * 10) }

    /** Categories that do not count as spending or income in reports. */
    fun isExcludedFromSpending(id: String?): Boolean = id == OWN_TRANSFER

    /** Own transfer is a mechanism, not a label: it can be renamed but not hidden. */
    fun canHide(id: String): Boolean = id != OWN_TRANSFER

    fun newId(): String = "c-" + UUID.randomUUID()

    fun parseKeywords(text: String): List<String> =
        text.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

    /**
     * Moves [id] one place up or down among categories of its direction.
     * Returns the rows that changed (the two swapped), or nothing at an edge.
     */
    fun move(all: List<Category>, id: String, up: Boolean, now: Long): List<Category> {
        val target = all.firstOrNull { it.id == id } ?: return emptyList()
        val siblings = CategoryBook(all).all.filter { it.direction == target.direction }
        val index = siblings.indexOfFirst { it.id == id }
        val other = siblings.getOrNull(if (up) index - 1 else index + 1) ?: return emptyList()
        val (a, b) = if (target.sortOrder == other.sortOrder) {
            // Equal orders cannot be swapped; spread them apart first.
            target.sortOrder + (if (up) -1 else 1) to other.sortOrder
        } else {
            other.sortOrder to target.sortOrder
        }
        return listOf(target.copy(sortOrder = a, updatedAtMillis = now), other.copy(sortOrder = b, updatedAtMillis = now))
    }
}
