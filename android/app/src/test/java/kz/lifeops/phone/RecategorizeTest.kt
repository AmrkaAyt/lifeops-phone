package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecategorizeTest {
    private val repair = Category("c-repair", "Ремонт", CategoryDirection.OUTFLOW, listOf("строй", "stroy", "ремонт"), sortOrder = 135)
    private val book = CategoryBook(Categories.SEED + repair)

    private fun tx(id: String, merchant: String, category: String?, note: String = "", state: String = TxState.ANSWERED, kind: Kind = Kind.PURCHASE, direction: Direction = Direction.OUTFLOW) = Tx(
        id = id, notificationKey = id, packageName = "kz.freedom", occurredAtMillis = 0, amountMinor = 100,
        currency = "KZT", direction = direction, kind = kind, merchant = merchant, category = category,
        note = note, state = state, updatedAtMillis = 0,
    )

    @Test
    fun otherWithANoteNamingACategoryMovesThere() {
        val moved = Recategorize.plan(
            listOf(
                tx("a", "Ip\"saliev r.a.\"", Categories.OTHER, note = "Строй материалы"),
                tx("b", "Too \"medical assistance", Categories.OTHER, note = "Медицина"),
                tx("c", "Magazin stroymaterialov", Categories.OTHER),
            ),
            book, now = 9,
        )
        assertEquals(mapOf("a" to "c-repair", "b" to "healthcare", "c" to "c-repair"), moved.associate { it.id to it.category })
        assertTrue(moved.all { it.updatedAtMillis == 9L && it.state == TxState.ANSWERED })
    }

    @Test
    fun nothingMatchingStaysInOther() {
        assertTrue(Recategorize.plan(listOf(tx("a", "TOO ZHANNA", Categories.OTHER, note = "подарок маме")), book, now = 1).isEmpty())
    }

    @Test
    fun chosenCategoriesTransfersInflowsAndDeletedAreLeftAlone() {
        val untouched = listOf(
            tx("a", "Magazin stroymaterialov", "shopping"),
            tx("b", "Ерлан", "transfers", note = "долг", kind = Kind.TRANSFER),
            tx("e", "Ерлан", "transfers", kind = Kind.TRANSFER),
            tx("f", "Сауле", "food", note = "такси", kind = Kind.TRANSFER),
            tx("c", "Magazin stroymaterialov", Categories.OTHER, direction = Direction.INFLOW),
            tx("d", "Magazin stroymaterialov", Categories.OTHER, state = TxState.DELETED),
        )
        assertTrue(Recategorize.plan(untouched, book, now = 1).isEmpty())
    }

    @Test
    fun pendingWithoutCategoryGetsAGuessButIsStillAsked() {
        val moved = Recategorize.plan(listOf(tx("a", "Magazin stroymaterialov", null, state = TxState.PENDING)), book, now = 1)
        assertEquals("c-repair", moved.single().category)
        assertEquals(TxState.PENDING, moved.single().state)
    }

    @Test
    fun seedHealthcareKnowsMedicalWords() {
        assertEquals("healthcare", CategoryBook(Categories.SEED).fromAnswer("Медицина"))
        assertEquals("healthcare", CategoryBook(Categories.SEED).guess(Kind.PURCHASE, Direction.OUTFLOW, "TOO MEDICAL ASSISTANCE"))
    }

    @Test
    fun transferToAPersonMovesOnlyByItsNote() {
        val moved = Recategorize.plan(
            listOf(
                tx("a", "Әдільхан У.", "transfers", note = "Такси", kind = Kind.TRANSFER),
                tx("b", "Stroy Ерлан", "transfers", kind = Kind.TRANSFER),
            ),
            book, now = 1,
        )
        assertEquals(listOf("a" to "transport"), moved.map { it.id to it.category })
    }
}
