package kz.lifeops.phone

enum class Direction { OUTFLOW, INFLOW }

enum class Kind { PURCHASE, TRANSFER, WITHDRAWAL, REFUND, CASHBACK, FEE, INCOME, UNKNOWN }

data class ParsedOperation(
    val amountMinor: Long,
    val currency: String,
    val direction: Direction,
    val kind: Kind,
    val merchant: String,
    /** The product the bank named (Kaspi Gold, Kaspi Red), for reconciliation; null when none. */
    val accountHint: String? = null,
    /** The balance the bank printed after the operation («Доступно: 849,78 ₸»), in the operation's currency; null when none. */
    val balanceMinor: Long? = null,
)

/**
 * Reads an operation out of a bank push. Deliberately generic: it looks for an
 * amount with a currency and for operation words, not for one bank's exact
 * template, because the templates are not known yet and change without notice.
 *
 * It does not have to be perfect. Every outflow it finds is shown to the user
 * with the question "на что?", so a wrong merchant or kind is corrected there.
 * What it must not do is invent an amount, so text without a currency-marked
 * amount yields nothing.
 */
object Parser {
    const val VERSION = "phone-heuristic-5"

    private const val NUMBER = """(?<![\d*])([+\-−]?(?:\d{1,3}(?:[   ]\d{3})+|\d+))(?:[.,](\d{1,2}))?(?!\d)"""
    private const val CURRENCY = """(₸|тенге|тг|kzt|usd|\$|€|eur|₽|руб|rub)"""

    private val amountThenCurrency = Regex("$NUMBER\\s*$CURRENCY", RegexOption.IGNORE_CASE)
    private val currencyThenAmount = Regex("$CURRENCY\\s*$NUMBER", RegexOption.IGNORE_CASE)

    private val balanceWords = listOf("доступно", "остаток", "баланс", "лимит", "available", "balance")
    /** Words that introduce the account's balance; «лимит» alone may describe a limit, not what is left. */
    private val balanceLead = listOf("доступно", "остаток", "баланс", "available", "balance")

    // Freedom puts the merchant in the title: "Покупка Ip"saliev r.a."".
    private val titleOperation = Regex("""^(?:покупка|оплата|перевод|списание|пополнение|возврат)[:\s]+(.+)$""", RegexOption.IGNORE_CASE)

    private val legalPrefix = Regex("""^(?:ип|ip|тоо|too|llp|ао|ooo|ооо)(?:\s+|$)""")

    private val merchantLead = Regex("""^[\s.,:;—–\-]*(?:(?:в|во|у|на|от|для|to|at)\s+)?""", RegexOption.IGNORE_CASE)
    private val merchantEnd = Regex("""\n|\.\s|доступно|остаток|баланс|карта|\*\d{4}|кэшбэк|кешбэк|бонус""", RegexOption.IGNORE_CASE)

    fun parse(title: String, body: String): ParsedOperation? {
        val text = listOf(title, body).filter { it.isNotBlank() }.joinToString("\n")
        val lower = text.lowercase()

        val amount = findAmount(text) ?: return null
        if (isPromo(lower)) return null

        val kind = classify(lower)
        // An explicit sign ("-5 000 ₸", "+300 ₸") is the most reliable signal
        // of direction; words decide only when the bank does not sign amounts.
        val direction = when {
            amount.sign < 0 -> Direction.OUTFLOW
            amount.sign > 0 -> Direction.INFLOW
            kind == Kind.TRANSFER && incomingWords.any { it in lower } -> Direction.INFLOW
            else -> defaultDirection(kind)
        }
        val merchant = merchantFromTitle(title).ifEmpty { merchantAfter(body.ifBlank { text }, amount.endInBody(body, text)) }
        return ParsedOperation(
            amountMinor = amount.minor,
            currency = amount.currency,
            direction = direction,
            kind = kind,
            merchant = merchant,
            accountHint = accountHint(text),
            balanceMinor = findBalance(text)?.takeIf { it.currency == amount.currency }?.let { it.minor * if (it.sign < 0) -1 else 1 },
        )
    }

    /** The first amount introduced by a balance word: what is left on the account. */
    private fun findBalance(text: String): Amount? = candidates(text).firstOrNull { candidate ->
        val before = text.substring(maxOf(0, candidate.start - 25), candidate.start).lowercase()
        balanceLead.any { it in before }
    }

    private val productWord = Regex("""\bKaspi\s+(Gold|Red)\b""", RegexOption.IGNORE_CASE)

    /** The product word of a Kaspi notification ("Kaspi Gold", "Kaspi Red"), normalised. */
    fun accountHint(text: String): String? =
        productWord.find(text)?.groupValues?.get(1)?.lowercase()?.replaceFirstChar { it.uppercase() }

    private data class Amount(val minor: Long, val currency: String, val sign: Int, val start: Int, val end: Int, val raw: String) {
        /** Position just after the amount inside [body], or -1. */
        fun endInBody(body: String, text: String): Int {
            val index = body.indexOf(raw)
            return if (index >= 0) index + raw.length else if (body.isBlank()) end else -1
        }
    }

    private fun candidates(text: String): List<Amount> {
        val candidates = mutableListOf<Amount>()
        amountThenCurrency.findAll(text).forEach { match ->
            toAmount(match.groupValues[1], match.groupValues[2], match.groupValues[3], match.range, match.value)?.let(candidates::add)
        }
        currencyThenAmount.findAll(text).forEach { match ->
            toAmount(match.groupValues[2], match.groupValues[3], match.groupValues[1], match.range, match.value)?.let(candidates::add)
        }
        return candidates.sortedBy { it.start }
    }

    private fun findAmount(text: String): Amount? {
        val candidates = candidates(text)
        // An amount introduced by "Доступно"/"Остаток" is the balance, not the
        // operation. Only the words between the previous amount and this one
        // count, so a balance earlier in the text does not disqualify the next.
        var previousEnd = 0
        for (candidate in candidates) {
            val from = maxOf(previousEnd, candidate.start - 25)
            val before = text.substring(minOf(from, candidate.start), candidate.start).lowercase()
            // "до 5 000 ₸" / "от 1 000 ₸" is an advertised range, not an operation.
            val range = before.trimEnd().endsWith(" до") || before.trimEnd().endsWith(" от") ||
                before.trimEnd() == "до" || before.trimEnd() == "от"
            if (balanceWords.none { it in before } && !range) return candidate
            previousEnd = candidate.end
        }
        return null
    }

    private fun toAmount(whole: String, fraction: String, currency: String, range: IntRange, raw: String): Amount? {
        val sign = when (whole.firstOrNull()) {
            '+' -> 1
            '-', '−' -> -1
            else -> 0
        }
        val digits = whole.filter { it.isDigit() }
        if (digits.isEmpty() || digits.length > 12) return null
        val cents = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 10
            else -> fraction.toLong()
        }
        val minor = digits.toLong() * 100 + cents
        if (minor == 0L) return null
        return Amount(minor, currencyCode(currency), sign, range.first, range.last + 1, raw)
    }

    private fun currencyCode(raw: String): String = when (raw.lowercase()) {
        "₸", "тг", "тенге", "kzt" -> "KZT"
        "$", "usd" -> "USD"
        "€", "eur" -> "EUR"
        "₽", "руб", "rub" -> "RUB"
        else -> raw.uppercase()
    }

    private val operationWords = listOf(
        "покупк", "оплат", "списан", "перевод", "пополн", "зачисл", "поступ", "снят", "возврат", "платеж", "платёж",
    )

    private fun isPromo(lower: String): Boolean {
        val promo = listOf("акци", "скидк", "розыгрыш", "кэшбэк до", "предлагаем", "успейте", "одобрен", "кредит до", "рассрочк до")
        return promo.any { it in lower } && operationWords.none { it in lower }
    }

    private fun classify(lower: String): Kind {
        fun has(vararg words: String) = words.any { it in lower }
        return when {
            // Before purchase: "Кешбэк за покупку" mentions a purchase but is money in.
            has("кешбэк", "кэшбэк", "кешбек", "cashback") -> Kind.CASHBACK
            has("возврат", "отмена покупки", "refund") -> Kind.REFUND
            has("снятие", "банкомат", "atm", "обналич") -> Kind.WITHDRAWAL
            has("зарплат", "заработн", "salary") -> Kind.INCOME
            has("перевод", "переведено", "отправлен", "пополнен", "зачислен", "поступлен", "получен", "вам перевели", "входящий") ->
                Kind.TRANSFER
            has("покупк", "оплат", "списан", "платеж", "платёж", "purchase", "payment") -> Kind.PURCHASE
            has("комисси") -> Kind.FEE
            else -> Kind.UNKNOWN
        }
    }

    private fun defaultDirection(kind: Kind): Direction = when (kind) {
        Kind.CASHBACK, Kind.REFUND, Kind.INCOME -> Direction.INFLOW
        else -> Direction.OUTFLOW
    }

    /** Transfers without a sign: incoming wordings mean money in. */
    private val incomingWords = listOf("перевод от", "пополнен", "зачислен", "поступлен", "получен", "вам перевели", "входящий")

    private fun merchantFromTitle(title: String): String {
        val match = titleOperation.find(title.trim()) ?: return ""
        val candidate = match.groupValues[1].trim()
        return if (amountThenCurrency.containsMatchIn(candidate)) "" else candidate.take(60)
    }

    private fun merchantAfter(source: String, end: Int): String {
        if (end < 0 || end > source.length) return ""
        var tail = source.substring(end)
        tail = tail.replaceFirst(merchantLead, "")
        merchantEnd.find(tail)?.let { tail = tail.substring(0, it.range.first) }
        return tail.trim().trimEnd('.', ',', ';', ':', '!', '-', '—').trim().take(60)
    }

    /**
     * Normalised merchant used to remember the user's answers. Freedom writes
     * the same shop as `Ip"saliev r.a."` and `IP "SALIEV R.A."`; both become
     * "saliev r.a.". Branch numbers and legal forms (ИП, ТОО) are dropped.
     */
    fun merchantKey(merchant: String): String =
        merchant.lowercase()
            .replace(Regex("""[\d#№*]+"""), " ")
            .replace(Regex("""[^\p{L}\s.&]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .replace(legalPrefix, "")
            .trim()
}
