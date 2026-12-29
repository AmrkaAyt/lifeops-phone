package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParserTest {

    // --- Captured from the phone, November 2026 -----------------------------

    @Test
    fun kaspiPurchase() {
        val op = Parser.parse("Kaspi Gold", "Покупка: 650 ₸\nIP KAMAL\nДоступно: 849,78 ₸")!!
        assertEquals(65_000L, op.amountMinor)
        assertEquals("KZT", op.currency)
        assertEquals(Kind.PURCHASE, op.kind)
        assertEquals(Direction.OUTFLOW, op.direction)
        assertEquals("IP KAMAL", op.merchant)
    }

    @Test
    fun freedomPurchaseTakesMerchantFromTitle() {
        val op = Parser.parse("Покупка Ip\"saliev r.a.\"", "-5 000 ₸\nДоступно 11 587,45 ₸")!!
        assertEquals(500_000L, op.amountMinor)
        assertEquals(Kind.PURCHASE, op.kind)
        assertEquals(Direction.OUTFLOW, op.direction)
        assertEquals("Ip\"saliev r.a.\"", op.merchant)
    }

    @Test
    fun freedomLargePurchase() {
        val op = Parser.parse("Покупка Magazin stroymaterialov", "-50 400 ₸\nДоступно 17 187,45 ₸")!!
        assertEquals(5_040_000L, op.amountMinor)
        assertEquals("Magazin stroymaterialov", op.merchant)
    }

    @Test
    fun freedomCashbackIsInflowNotPurchase() {
        // "за покупку" must not turn cashback into spending.
        val op = Parser.parse("Кешбэк за покупку", "+300 ₸\nIP \"SALIEV R.A.\"")!!
        assertEquals(Kind.CASHBACK, op.kind)
        assertEquals(Direction.INFLOW, op.direction)
        assertEquals(30_000L, op.amountMinor)
        assertEquals("IP \"SALIEV R.A.\"", op.merchant)
    }

    @Test
    fun freedomFractionalCashback() {
        val op = Parser.parse("Кешбэк за покупку", "+199,6 ₸\nAPPLE.COM")!!
        assertEquals(19_960L, op.amountMinor)
        assertEquals("APPLE.COM", op.merchant)
    }

    @Test
    fun purchaseAndCashbackShareMerchantKey() {
        assertEquals("saliev r.a.", Parser.merchantKey("Ip\"saliev r.a.\""))
        assertEquals(Parser.merchantKey("Ip\"saliev r.a.\""), Parser.merchantKey("IP \"SALIEV R.A.\""))
        assertEquals("kamal", Parser.merchantKey("IP KAMAL"))
    }

    @Test
    fun kaspiPromoWithoutAmountIsIgnored() {
        assertNull(Parser.parse("Задуем свечи вместе🎂", "Скоро День рождения Kaspi Магазина"))
    }

    // --- Representative wordings, not yet captured ---------------------------

    @Test
    fun balanceBeforeAmountIsSkipped() {
        val op = Parser.parse("Halyk", "Остаток 50 000 KZT. Оплата 1 200 KZT Yandex.Go")!!
        assertEquals(120_000L, op.amountMinor)
        assertEquals("Yandex.Go", op.merchant)
    }

    @Test
    fun incomingTransfer() {
        val op = Parser.parse("Kaspi.kz", "Перевод от Айгерим С. +15 000 ₸")!!
        assertEquals(Direction.INFLOW, op.direction)
        assertEquals(Kind.TRANSFER, op.kind)
        assertEquals(1_500_000L, op.amountMinor)
    }

    @Test
    fun unsignedIncomingTransferIsInflow() {
        val op = Parser.parse("Kaspi Gold", "Пополнение: 10 000 ₸\nАйгерим С.")!!
        assertEquals(Direction.INFLOW, op.direction)
    }

    @Test
    fun outgoingTransferNamesRecipient() {
        val op = Parser.parse("Kaspi.kz", "Перевод 5 000 ₸ Ерлан Б.")!!
        assertEquals(Direction.OUTFLOW, op.direction)
        assertEquals(Kind.TRANSFER, op.kind)
        assertEquals("Ерлан Б", op.merchant)
    }

    @Test
    fun cardSuffixIsNotPartOfAmount() {
        val op = Parser.parse("", "Карта *1234 500 ₸ покупка SMALL")!!
        assertEquals(50_000L, op.amountMinor)
    }

    @Test
    fun withdrawal() {
        assertEquals(Kind.WITHDRAWAL, Parser.parse("", "Снятие наличных 20 000 ₸ банкомат Halyk")!!.kind)
    }

    @Test
    fun refundIsInflow() {
        val op = Parser.parse("", "Возврат 3 990 ₸ WILDBERRIES")!!
        assertEquals(Direction.INFLOW, op.direction)
        assertEquals(Kind.REFUND, op.kind)
    }

    @Test
    fun currencyBeforeAmount() {
        val op = Parser.parse("", "Оплата USD 12.99 NETFLIX.COM")!!
        assertEquals(1_299L, op.amountMinor)
        assertEquals("USD", op.currency)
    }

    @Test
    fun advertisedRangeIsNotAnAmount() {
        assertNull(Parser.parse("Freedom", "Кешбэк до 5 000 ₸ за покупки в декабре!"))
        assertNull(Parser.parse("Kaspi Red", "Скидки до 5 000 ₸ только сегодня!"))
    }

    @Test
    fun textWithoutAmountIsIgnored() {
        assertNull(Parser.parse("Kaspi.kz", "Вход в приложение с нового устройства"))
    }

    @Test
    fun merchantKeyDropsBranchNumbers() {
        assertEquals("magnum aksay", Parser.merchantKey("MAGNUM AKSAY 12"))
        assertEquals(Parser.merchantKey("Magnum Aksay №7"), Parser.merchantKey("MAGNUM AKSAY 12"))
    }

    @Test
    fun legalFormIsOnlyStrippedAsAWord() {
        assertEquals("ipsum shop", Parser.merchantKey("IPSUM SHOP"))
    }
}
