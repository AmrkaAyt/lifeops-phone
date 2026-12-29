package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoriesTest {
    private val book = CategoryBook(Categories.SEED)

    @Test
    fun guessesFromMerchantKeywords() {
        assertEquals("groceries", book.guess(Kind.PURCHASE, Direction.OUTFLOW, "MAGNUM AKSAY"))
        assertEquals("transport", book.guess(Kind.PURCHASE, Direction.OUTFLOW, "Yandex.Go"))
    }

    @Test
    fun unknownMerchantHasNoGuess() {
        assertNull(book.guess(Kind.PURCHASE, Direction.OUTFLOW, "TOO ZHANNA"))
    }

    @Test
    fun kindDecidesForTransfersAndCash() {
        assertEquals("transfers", book.guess(Kind.TRANSFER, Direction.OUTFLOW, "Ерлан Б"))
        assertEquals(Categories.OWN_TRANSFER, book.guess(Kind.TRANSFER, Direction.OUTFLOW, "Перевод между своими счетами"))
        assertEquals("cash", book.guess(Kind.WITHDRAWAL, Direction.OUTFLOW, ""))
        assertEquals(Categories.INCOMING, book.guess(Kind.TRANSFER, Direction.INFLOW, ""))
    }

    @Test
    fun ownTransferWordsWinForInflowsEvenWithoutAPair() {
        // "Поступления" showed 100 000 ₸ moved from another own bank whose side was never captured.
        assertEquals(Categories.OWN_TRANSFER, book.guess(Kind.TRANSFER, Direction.INFLOW, "Пополнение между своими счетами +100 000 ₸"))
        assertEquals(Categories.OWN_TRANSFER, book.guess(Kind.INCOME, Direction.INFLOW, "Зачисление с своего счёта Kaspi"))
        assertEquals(Categories.OWN_TRANSFER, book.guess(Kind.UNKNOWN, Direction.INFLOW, "Перевод на свой счет"))
        // Cashback and refunds keep their own category whatever the wording.
        assertEquals(Categories.CASHBACK, book.guess(Kind.CASHBACK, Direction.INFLOW, "Кешбэк между своими"))
        assertEquals(Categories.INCOMING, book.guess(Kind.TRANSFER, Direction.INFLOW, "Перевод от Ерлан Б"))
    }

    @Test
    fun freeTextAnswerMapsToCategory() {
        assertEquals("food", book.fromAnswer("обед с коллегами"))
        assertEquals("groceries", book.fromAnswer("Продукты"))
        assertEquals("transport", book.fromAnswer("такси домой"))
        assertNull(book.fromAnswer("подарок маме"))
    }

    @Test
    fun seedKeepsEveryIdTheServerCategoriserUses() {
        val ids = Categories.SEED.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        listOf(
            "groceries", "food", "transport", "shopping", "subscriptions", "utilities", "healthcare",
            "entertainment", "travel", "transfers", "own_transfer", "fees", "cash", "other",
            "income", "incoming", "refund", "cashback",
        ).forEach { assertTrue("missing $it", it in ids) }
        assertEquals("Кафе и еда", book.label("food"))
    }

    @Test
    fun ownTransferBelongsToBothDirectionsButIsNotOfferedAsACategory() {
        assertEquals(CategoryDirection.BOTH, book.byId(Categories.OWN_TRANSFER)?.direction)
        assertFalse(book.offered(Direction.OUTFLOW).any { it.id == Categories.OWN_TRANSFER })
        assertFalse(book.offered(Direction.INFLOW).any { it.id == Categories.OWN_TRANSFER })
    }

    @Test
    fun offeredListFollowsDirectionAndOrder() {
        val outflow = book.offered(Direction.OUTFLOW).map { it.id }
        assertEquals("groceries", outflow.first())
        assertEquals(Categories.OTHER, outflow.last())
        assertFalse(Categories.INCOME in outflow)
        assertEquals(listOf("income", "incoming", "refund", "cashback"), book.offered(Direction.INFLOW).map { it.id })
    }

    @Test
    fun hiddenCategoryIsNotOfferedButStillLabelsOldOperations() {
        val hidden = CategoryBook(Categories.SEED.map { if (it.id == "travel") it.copy(hidden = true) else it })
        assertFalse(hidden.offered(Direction.OUTFLOW).any { it.id == "travel" })
        assertEquals("Путешествия", hidden.label("travel"))
        assertNull(hidden.guess(Kind.PURCHASE, Direction.OUTFLOW, "AIR ASTANA"))
        assertNull(hidden.fromAnswer("путешествия"))
    }

    @Test
    fun userCategoryIsOfferedGuessedAndAnswered() {
        val pets = Category("c-pets", "Питомцы", CategoryDirection.OUTFLOW, listOf("zoo", "зоомагазин"), sortOrder = 115)
        val withPets = CategoryBook(Categories.SEED + pets)
        val offered = withPets.offered(Direction.OUTFLOW).map { it.id }
        assertEquals(offered.indexOf("fees") + 1, offered.indexOf("c-pets"))
        assertEquals("c-pets", withPets.guess(Kind.PURCHASE, Direction.OUTFLOW, "ZOO PLANET ALMATY"))
        assertEquals("c-pets", withPets.fromAnswer("питомцы"))
        assertEquals("c-pets", withPets.fromAnswer("корм в зоомагазин"))
    }

    @Test
    fun renameKeepsTheId() {
        val renamed = CategoryBook(Categories.SEED.map { if (it.id == "food") it.copy(label = "Еда вне дома") else it })
        assertEquals("Еда вне дома", renamed.label("food"))
        assertEquals("food", renamed.fromAnswer("еда вне дома"))
    }

    @Test
    fun unknownIdHasAPlaceholderLabel() {
        assertEquals("Не уточнено", book.label(null))
        assertEquals("gone", book.label("gone"))
    }

    @Test
    fun moveSwapsOrderWithTheNeighbourInTheSameDirection() {
        val changed = Categories.move(Categories.SEED, "food", up = true, now = 7)
        assertEquals(setOf("food", "groceries"), changed.map { it.id }.toSet())
        val moved = CategoryBook(Categories.SEED.map { c -> changed.firstOrNull { it.id == c.id } ?: c })
        assertEquals(listOf("food", "groceries"), moved.offered(Direction.OUTFLOW).take(2).map { it.id })
        assertTrue(changed.all { it.updatedAtMillis == 7L })
        // The first one cannot go higher; inflow categories are not neighbours of outflow ones.
        assertTrue(Categories.move(Categories.SEED, "groceries", up = true, now = 7).isEmpty())
        assertTrue(Categories.move(Categories.SEED, "income", up = true, now = 7).isEmpty())
    }

    @Test
    fun keywordsAreParsedFromCommaSeparatedText() {
        assertEquals(listOf("zoo", "корм кошке"), Categories.parseKeywords(" Zoo, корм кошке ,, "))
    }
}
