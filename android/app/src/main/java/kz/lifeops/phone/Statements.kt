package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Where an operation was first known from (ADR-0003). */
object TxSource {
    const val NOTIFICATION = "notification"
    const val STATEMENT = "statement"
    const val MANUAL = "manual"
}

/**
 * An account from the full node (stage 5a). Read-only on the phone: it
 * carries the statement state the morning report and the feed show (D17).
 */
data class Account(
    val id: String,
    val label: String,
    val bank: String,
    val product: String,
    val kind: String,
    val isOwn: Boolean,
    val tracked: String,
    val trackedSince: String?,
    val coveredThrough: String?,
    val lastBatchId: String?,
    val lastBatchStatus: String?,
    val lastBatchNew: Int,
    val lastBatchPending: Int,
    val exactKinds: List<String>,
    val parserStale: Boolean,
    val staleBatches: Int,
    val statementCount: Int,
    val updatedAtMillis: Long,
    /** The newest end-of-day balance the full node knows (stage 5a2); null when none. */
    val balanceMinor: Long? = null,
    val balanceDate: String? = null,
    /** False when estimated from operations after the last printed balance. */
    val balanceExact: Boolean = false,
    /** own, or available_limit: a credit card's «Доступно», not the owner's money. */
    val balanceMeaning: String = "",
    val balanceCurrency: String = "KZT",
    /** The last days of balance, oldest first, for charts. */
    val balanceDays: List<BalanceDay> = emptyList(),
) {
    val isCredit: Boolean get() = kind == "credit" || balanceMeaning == "available_limit"
    val coveredDate: LocalDate? get() = coveredThrough?.takeIf { it.isNotEmpty() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    companion object {
        fun fromJson(json: JSONObject, updatedAtMillis: Long): Account = Account(
            id = json.getString("id"),
            label = json.optString("label"),
            bank = json.optString("bank"),
            product = json.optString("product"),
            kind = json.optString("kind"),
            isOwn = json.optBoolean("is_own", true),
            tracked = json.optString("tracked"),
            trackedSince = json.optString("tracked_since").ifEmpty { null },
            coveredThrough = json.optString("covered_through").ifEmpty { null },
            lastBatchId = json.optString("last_batch_id").ifEmpty { null },
            lastBatchStatus = json.optString("last_batch_status").ifEmpty { null },
            lastBatchNew = json.optInt("last_batch_new"),
            lastBatchPending = json.optInt("last_batch_pending"),
            exactKinds = json.optJSONArray("exact_kinds")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(),
            parserStale = json.optBoolean("parser_stale"),
            staleBatches = json.optInt("stale_batches"),
            statementCount = json.optInt("statement_count"),
            updatedAtMillis = updatedAtMillis,
            balanceMinor = if (json.isNull("balance_minor")) null else json.optLong("balance_minor"),
            balanceDate = json.optString("balance_date").ifEmpty { null },
            balanceExact = json.optBoolean("balance_exact"),
            balanceMeaning = json.optString("balance_meaning"),
            balanceCurrency = json.optString("balance_currency").ifEmpty { "KZT" },
            balanceDays = json.optJSONArray("balance_days")?.let { a ->
                (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { BalanceDay(it.optString("d"), it.optLong("m"), it.optBoolean("e")) } }
            }.orEmpty(),
        )
    }
}

/** One end-of-day balance of an account. */
data class BalanceDay(val date: String, val minor: Long, val exact: Boolean)

/** The statement line a question is about, as the full node describes it. */
data class QuestionLine(val date: String, val amountMinor: Long, val currency: String, val merchant: String, val account: String)

/**
 * A reconciliation question (stage 5a, D4): created on the full node,
 * answered here with bot buttons, applied there at the next push.
 */
data class Question(
    val id: String,
    val kind: String,
    val operationIds: List<String>,
    val line: QuestionLine?,
    val options: List<String>,
    val createdAtMillis: Long,
    val answer: String?,
    val answeredAtMillis: Long?,
    val updatedAtMillis: Long,
) {
    val open: Boolean get() = answer.isNullOrEmpty()

    companion object {
        const val AMBIGUOUS = "ambiguous"
        const val VANISHED = "vanished"
        const val OWN_TRANSFER = "own_transfer"
        const val PAIR_CONFLICT = "pair_conflict"
        const val CATEGORY_CONFLICT = "category_conflict"
        const val ACCOUNT_CHOICE = "account_choice"

        fun fromJson(json: JSONObject, millis: (String) -> Long): Question {
            val line = json.optJSONObject("line")?.let {
                QuestionLine(it.optString("date"), it.optLong("amount_minor"), it.optString("currency"), it.optString("merchant"), it.optString("account"))
            }
            fun strings(name: String): List<String> = json.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            return Question(
                id = json.getString("id"),
                kind = json.optString("kind"),
                operationIds = strings("operation_ids"),
                line = line,
                options = strings("options"),
                createdAtMillis = millis(json.getString("created_at")),
                answer = json.optString("answer").ifEmpty { null },
                answeredAtMillis = json.optString("answered_at").takeIf { it.isNotEmpty() && it != "null" }?.let(millis),
                updatedAtMillis = millis(json.getString("updated_at")),
            )
        }
    }
}

/**
 * The operation fields of the sync wire format this build knows (spec 10).
 * Everything else is kept in Tx.extra and sent back unchanged; device_id
 * and parser_version travel there too, so what the full node wrote survives.
 */
object TxWire {
    val KNOWN = setOf(
        "id", "notification_key", "package_name", "occurred_at", "amount_minor", "currency", "direction", "kind",
        "merchant", "category", "note", "state", "updated_at", "transfer_pair_id", "source", "account_id",
        "statement_confirmed", "time_known", "local_date", "category_set_by", "account_hint", "balance_after_minor",
    )

    /** The unknown fields of a pulled operation, as a JSON object text; null when none. */
    fun extraOf(data: JSONObject): String? {
        val extra = JSONObject()
        data.keys().forEach { key -> if (key !in KNOWN) extra.put(key, data.get(key)) }
        return if (extra.length() == 0) null else extra.toString()
    }

    /** Writes the kept unknown fields back; a known field is never overridden. */
    fun putExtra(target: JSONObject, extra: String?) {
        if (extra.isNullOrEmpty()) return
        val kept = runCatching { JSONObject(extra) }.getOrNull() ?: return
        kept.keys().forEach { key -> if (key !in KNOWN) target.put(key, kept.get(key)) }
    }
}

/** The day an operation belongs to: its local date from a statement, else its time. */
fun Tx.day(zone: ZoneId): LocalDate =
    localDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: Instant.ofEpochMilli(occurredAtMillis).atZone(zone).toLocalDate()

/**
 * The morning report's statement lines, counted only on the phone (D17).
 * Pure: the bot and tests call it with the phone's rows.
 */
object StatementLines {
    const val STALE_COVERAGE_DAYS = 35L
    const val SKEW_LIMIT_MILLIS = 2 * 60_000L
    private val shortDate = DateTimeFormatter.ofPattern("dd.MM")

    /** The bank of a package, as the full node names it. */
    fun bankOf(packageName: String): String? = when (packageName) {
        "kz.kaspi.mobile" -> "kaspi"
        "kz.halyk.onlinebank" -> "halyk"
        "ffinbank.MyFreedom" -> "freedom"
        "kz.forte.bank" -> "forte"
        else -> null
    }

    /** The last day statements cover for an operation's account or bank; null when none. */
    fun coveredFor(tx: Tx, accounts: List<Account>): LocalDate? {
        val tracked = accounts.filter { it.tracked == "true" }
        tx.accountId?.let { id -> return tracked.firstOrNull { it.id == id }?.coveredDate }
        val bank = bankOf(tx.packageName) ?: return null
        return tracked.filter { it.bank == bank }.mapNotNull { it.coveredDate }.maxOrNull()
    }

    /** Confirmed X of Y: last week's spending whose window a statement closed. */
    fun confirmed(lastWeek: List<Tx>, accounts: List<Account>, zone: ZoneId): Pair<Int, Int> {
        val eligible = lastWeek.filter { tx ->
            if (tx.state == TxState.DELETED || !Report.isSpending(tx)) return@filter false
            val covered = coveredFor(tx, accounts) ?: return@filter false
            !tx.day(zone).plusDays(3).isAfter(covered)
        }
        return eligible.count { it.statementConfirmed } to eligible.size
    }

    fun build(
        lastWeek: List<Tx>,
        accounts: List<Account>,
        openQuestions: Int,
        skewMillis: Long?,
        today: LocalDate,
        zone: ZoneId,
    ): List<String> {
        val lines = mutableListOf<String>()
        val (x, y) = confirmed(lastWeek, accounts, zone)
        if (y > 0) lines += "Подтверждено выпиской $x из $y"
        if (openQuestions > 0) lines += "Вопросов по выпискам: $openQuestions (/pending)"
        accounts.filter { it.tracked == "true" && it.statementCount > 0 }.forEach { account ->
            val covered = account.coveredDate ?: return@forEach
            if (covered.plusDays(STALE_COVERAGE_DAYS).isBefore(today)) {
                lines += "Выписка ${account.label} покрывает до ${covered.format(shortDate)}"
            }
        }
        val stale = accounts.sumOf { it.staleBatches }
        if (stale > 0) lines += "$stale ${plural(stale, "выписка разобрана", "выписки разобраны", "выписок разобраны")} старой версией парсера"
        accounts.filter { it.tracked == "undecided" }.forEach { lines += "Счёт ${it.label}: отслеживать выписки? (lifeops-admin accounts decide)" }
        if (skewMillis != null && kotlin.math.abs(skewMillis) > SKEW_LIMIT_MILLIS) {
            lines += "Часы телефона расходятся с компьютером на ${kotlin.math.abs(skewMillis) / 60_000} мин"
        }
        return lines
    }

    fun plural(n: Int, one: String, few: String, many: String): String {
        val mod10 = n % 10
        val mod100 = n % 100
        return when {
            mod10 == 1 && mod100 != 11 -> one
            mod10 in 2..4 && mod100 !in 12..14 -> few
            else -> many
        }
    }
}

/** One processed batch, announced once in the bot (spec 6). */
fun batchMessage(account: Account): String? {
    val id = account.lastBatchId ?: return null
    if (id.isEmpty()) return null
    return when (account.lastBatchStatus) {
        "parsed" -> "Выписка ${account.label}: из выписки ${account.lastBatchNew} " +
            StatementLines.plural(account.lastBatchNew, "новая операция", "новые операции", "новых операций") +
            ", ${account.lastBatchPending} ждут категорию."
        "failed" -> "Выписку ${account.label} не удалось проверить: строки не тронуты. Подробности: lifeops-admin statements list."
        else -> null
    }
}

/** JSON helpers shared by the client and tests. */
internal fun jsonStrings(values: List<String>): JSONArray = JSONArray().apply { values.forEach { put(it) } }
