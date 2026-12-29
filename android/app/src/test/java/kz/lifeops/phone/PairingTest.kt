package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingTest {
    private val kaspi = "kz.kaspi.mobile"
    private val freedom = "kz.freedom.bank"
    private val halyk = "kz.halyk.onlinebank"
    private val banks = setOf(kaspi, freedom, halyk)
    private val start = 1_764_000_000_000L
    private val minute = 60_000L

    private fun tx(
        id: String,
        packageName: String,
        direction: Direction,
        amount: Long = 5_000_000,
        atMinute: Long = 0,
        currency: String = "KZT",
        kind: Kind = Kind.TRANSFER,
        category: String? = if (direction == Direction.INFLOW) Categories.INCOMING else "transfers",
        state: String = if (direction == Direction.INFLOW) TxState.AUTO else TxState.PENDING,
        pairId: String? = null,
        atMillis: Long = start + atMinute * minute,
    ) = Tx(
        id = id, notificationKey = id, packageName = packageName, occurredAtMillis = atMillis,
        amountMinor = amount, currency = currency, direction = direction, kind = kind, merchant = "",
        category = category, note = "", state = state, updatedAtMillis = 0, transferPairId = pairId,
    )

    private val out = tx("out", kaspi, Direction.OUTFLOW)
    private val inflow = tx("in", freedom, Direction.INFLOW, atMinute = 2)

    @Test
    fun kaspiToFreedomTwoMinutesApartIsAPair() {
        assertTrue(Pairing.canPair(out, inflow, banks))
        assertTrue(Pairing.canPair(inflow, out, banks))
    }

    @Test
    fun amountOffByOneTengeIsNotAPair() {
        assertFalse(Pairing.canPair(out, inflow.copy(amountMinor = 4_999_900), banks))
    }

    @Test
    fun tenMinutesIsThePairingWindow() {
        assertTrue(Pairing.canPair(out, tx("in", freedom, Direction.INFLOW, atMillis = start + 10 * minute), banks))
        assertFalse(Pairing.canPair(out, tx("in", freedom, Direction.INFLOW, atMillis = start + 10 * minute + 1), banks))
        assertTrue(Pairing.canPair(out, tx("in", freedom, Direction.INFLOW, atMillis = start - 10 * minute), banks))
    }

    @Test
    fun sameBankIsNotAPair() {
        assertFalse(Pairing.canPair(out, inflow.copy(packageName = kaspi), banks))
    }

    @Test
    fun bankNotSelectedIsNotAPair() {
        assertFalse(Pairing.canPair(out, inflow, setOf(kaspi)))
        assertFalse(Pairing.canPair(out.copy(packageName = "manual"), inflow, banks))
    }

    @Test
    fun sameDirectionOrOtherCurrencyIsNotAPair() {
        assertFalse(Pairing.canPair(out, inflow.copy(direction = Direction.OUTFLOW), banks))
        assertFalse(Pairing.canPair(out, inflow.copy(currency = "USD"), banks))
    }

    @Test
    fun alreadyPairedIsNotPairedAgain() {
        assertFalse(Pairing.canPair(out, inflow.copy(transferPairId = "pair-x"), banks))
        assertFalse(Pairing.canPair(out.copy(transferPairId = "pair-x"), inflow, banks))
    }

    @Test
    fun answeredWithAnotherCategoryIsNotPaired() {
        assertFalse(Pairing.canPair(out.copy(state = TxState.ANSWERED, category = "transfers"), inflow, banks))
        assertFalse(Pairing.canPair(out, inflow.copy(state = TxState.ANSWERED, category = Categories.INCOME), banks))
    }

    @Test
    fun answeredAsOwnTransferIsStillPaired() {
        assertTrue(Pairing.canPair(out.copy(state = TxState.ANSWERED, category = Categories.OWN_TRANSFER), inflow, banks))
    }

    @Test
    fun deletedIsNotPaired() {
        assertFalse(Pairing.canPair(out.copy(state = TxState.DELETED), inflow, banks))
        assertFalse(Pairing.canPair(out, inflow.copy(state = TxState.DELETED), banks))
    }

    @Test
    fun partnerIsTheClosestInTime() {
        val far = tx("far", freedom, Direction.INFLOW, atMinute = 8)
        val near = tx("near", halyk, Direction.INFLOW, atMinute = -1)
        val other = tx("other", freedom, Direction.INFLOW, amount = 100, atMinute = 0)
        assertEquals("near", Pairing.partnerFor(out, listOf(far, out, other, near), banks)?.id)
        assertNull(Pairing.partnerFor(out, listOf(other), banks))
    }

    @Test
    fun linkMarksBothSidesAsOneOwnTransfer() {
        val (a, b) = Pairing.link(out, inflow, now = 42)
        assertEquals(Categories.OWN_TRANSFER, a.category)
        assertEquals(Categories.OWN_TRANSFER, b.category)
        assertEquals(TxState.AUTO, a.state)
        assertEquals(TxState.AUTO, b.state)
        assertNotNull(a.transferPairId)
        assertEquals(a.transferPairId, b.transferPairId)
        assertEquals(42L, a.updatedAtMillis)
        // Same pair, same id, whichever side arrived first.
        assertEquals(a.transferPairId, Pairing.link(inflow, out, now = 1).first.transferPairId)
    }

    @Test
    fun linkKeepsTheUsersOwnAnswer() {
        val answered = out.copy(state = TxState.ANSWERED, category = Categories.OWN_TRANSFER)
        assertEquals(TxState.ANSWERED, Pairing.link(answered, inflow, now = 1).first.state)
    }

    @Test
    fun pairAllPairsStoredHistoryOncePerOperation() {
        val second = tx("in2", halyk, Direction.INFLOW, atMinute = 3)
        val lonely = tx("lonely", kaspi, Direction.OUTFLOW, amount = 1_000, atMinute = 30)
        val laterOut = tx("out2", halyk, Direction.OUTFLOW, atMinute = 60)
        val laterIn = tx("in3", kaspi, Direction.INFLOW, atMinute = 61)
        val pairs = Pairing.pairAll(listOf(lonely, second, inflow, out, laterIn, laterOut), banks)
        assertEquals(setOf(setOf("out", "in"), setOf("out2", "in3")), pairs.map { setOf(it.first.id, it.second.id) }.toSet())
    }

    @Test
    fun releaseBreaksThePairAndAsksAgainAboutAnOutflow() {
        val (a, b) = Pairing.link(out, inflow, now = 1)
        val freedOut = Pairing.release(a, guess = "transfers", now = 2)
        assertNull(freedOut.transferPairId)
        assertEquals("transfers", freedOut.category)
        assertEquals(TxState.PENDING, freedOut.state)
        val freedIn = Pairing.release(b, guess = Categories.INCOMING, now = 2)
        assertEquals(TxState.AUTO, freedIn.state)
        assertEquals(2L, freedIn.updatedAtMillis)
    }

    @Test
    fun releaseKeepsAnExplicitAnswer() {
        val answered = out.copy(state = TxState.ANSWERED, category = Categories.OWN_TRANSFER, transferPairId = "p")
        val freed = Pairing.release(answered, guess = "transfers", now = 2)
        assertNull(freed.transferPairId)
        assertEquals(Categories.OWN_TRANSFER, freed.category)
        assertEquals(TxState.ANSWERED, freed.state)
    }
}
