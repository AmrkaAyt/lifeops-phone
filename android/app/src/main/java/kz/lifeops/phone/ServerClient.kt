package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.OffsetDateTime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class ServerException(message: String, val retryable: Boolean, val needsPairing: Boolean = false) : Exception(message) {
    constructor(status: ServerStatus) : this(status.message, status.retryable, status.needsPairing)
}

/**
 * Minimal HTTP client for the LifeOps API, using only the platform. It
 * authenticates with the device key from pairing; the key is never logged,
 * and neither is any payload (amounts, merchants, notes).
 */
/** What a push tells the full node besides the rows (spec 10). */
data class PushContext(val listenerActive: Boolean, val banks: Set<String>)

class ServerClient(
    private val baseUrl: String,
    private val deviceKey: String?,
    private val deviceId: String,
    /** Sent as X-LifeOps-App-Version on push and pull; the full node refuses builds before 0.8.0. */
    private val appVersion: String = APP_VERSION,
    private val pushContext: () -> PushContext = { PushContext(listenerActive = false, banks = emptySet()) },
) : Remote {

    fun ping() {
        request("GET", "/v1/phone/ping", null)
    }

    fun sendNotifications(items: List<CapturedNotification>): String {
        val notifications = JSONArray()
        items.forEach { item ->
            notifications.put(
                JSONObject()
                    .put("key", item.key)
                    .put("package_name", item.packageName)
                    .put("title", item.title)
                    .put("body", item.body)
                    .put("posted_at", iso(item.postedAtMillis))
                    .put("captured_at", iso(item.capturedAtMillis))
            )
        }
        val payload = JSONObject().put("device_id", deviceId).put("notifications", notifications)
        val response = JSONObject(request("POST", "/v1/finance/notifications/batches", payload.toString()))
        return "уведомлений новых ${response.optInt("inserted")}"
    }

    /** Every entity the phone edits, in one request (ADR-0002). */
    override fun push(batch: PushBatch): PushReply {
        val context = pushContext()
        val payload = JSONObject()
            .put("device_id", deviceId)
            .put("listener_active", context.listenerActive)
            .put("banks", JSONArray().apply { context.banks.sorted().forEach { put(it) } })
            .put("sent_at", iso(System.currentTimeMillis()))
            .put("reconciliation_questions", JSONArray().apply {
                batch.questions.forEach {
                    put(
                        JSONObject()
                            .put("id", it.id)
                            .put("answer", it.answer ?: "")
                            .put("answered_at", it.answeredAtMillis?.let(::iso) ?: JSONObject.NULL)
                            .put("updated_at", iso(it.updatedAtMillis))
                    )
                }
            })
            .put("transactions", JSONArray().apply { batch.transactions.forEach { put(txJson(it)) } })
            .put("categories", JSONArray().apply {
                batch.categories.forEach {
                    put(
                        JSONObject()
                            .put("id", it.id)
                            .put("label", it.label)
                            .put("direction", it.direction.name)
                            .put("keywords", it.keywords.joinToString(", "))
                            .put("hidden", it.hidden)
                            .put("sort_order", it.sortOrder)
                            .put("updated_at", iso(it.updatedAtMillis))
                    )
                }
            })
            .put("budgets", JSONArray().apply {
                batch.budgets.forEach {
                    put(
                        JSONObject()
                            .put("category_id", it.categoryId)
                            .put("month", it.month)
                            .put("limit_minor", it.limitMinor)
                            .put("updated_at", iso(it.updatedAtMillis))
                    )
                }
            })
            .put("meals", JSONArray().apply {
                batch.meals.forEach {
                    put(mealJson(it))
                }
            })
            .put("merchant_rules", JSONArray().apply {
                batch.rules.forEach {
                    put(
                        JSONObject()
                            .put("merchant_key", it.merchantKey)
                            .put("category", it.category)
                            .put("deleted", it.deleted)
                            .put("updated_at", iso(it.updatedAtMillis))
                    )
                }
            })
            .put("app_groups", JSONArray().apply { batch.appGroups.forEach { put(appGroupJson(it, ::iso)) } })
            .put("app_assignments", JSONArray().apply { batch.appAssignments.forEach { put(appAssignmentJson(it, ::iso)) } })
            .put("tags", JSONArray().apply { batch.tags.forEach { put(TagWire.json(it, ::iso)) } })
            .put("collected", collectedJson(batch.collected, ::iso))
        val response = JSONObject(request("POST", "/v1/phone/sync/push", payload.toString(), versioned = true))
        return PushReply(
            skewMillis = if (response.has("clock_skew_ms")) response.optLong("clock_skew_ms") else null,
            collectedAcked = acknowledged(response),
        )
    }

    override fun pull(after: Long, withSummaries: Boolean, summariesSince: String?): PullPage {
        val query = buildString {
            append("?after=").append(after).append("&limit=").append(PULL_LIMIT)
            if (withSummaries) {
                append("&summaries=1")
                summariesSince?.let { append("&summaries_since=").append(URLEncoder.encode(it, "UTF-8")) }
            }
        }
        val response = JSONObject(request("GET", "/v1/phone/sync/pull$query", null, versioned = true))
        val changes = response.optJSONArray("changes") ?: JSONArray()
        val summaries = response.optJSONArray("daily_summaries")
        return PullPage(
            changes = (0 until changes.length()).mapNotNull { change(changes.getJSONObject(it)) },
            next = response.getLong("next"),
            hasMore = response.optBoolean("has_more"),
            summaries = summaries?.let { rows ->
                (0 until rows.length()).map { index ->
                    val row = rows.getJSONObject(index)
                    DailySummaryRow(row.getString("date"), row.getJSONObject("summary").toString())
                }
            },
            summariesAsOf = response.optString("summaries_as_of").takeIf { it.isNotEmpty() },
        )
    }

    /**
     * Uploads one raw statement (ADR-0007). The full node checks the sha256
     * against the bytes and stores it once; a repeat answers already_known.
     * Returns true when the full node already had it.
     */
    fun uploadStatement(item: StoredStatement, content: java.io.File): Boolean {
        val boundary = "lifeops-" + java.util.UUID.randomUUID()
        val head = buildString {
            fun field(name: String, value: String) {
                append("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
            }
            field("device_id", deviceId)
            field("sha256", item.sha256)
            field("received_at", iso(item.receivedAtMillis))
            val safeName = item.fileName.replace(Regex("[\"\\r\\n\\\\]"), "_")
            append("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$safeName\"\r\n")
            append("Content-Type: ${item.mimeType.ifBlank { "application/octet-stream" }}\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val response = request("POST", "/v1/phone/statements", null, write = { connection ->
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(head.size + content.length() + tail.size)
            connection.outputStream.use { out ->
                out.write(head)
                content.inputStream().use { it.copyTo(out) }
                out.write(tail)
            }
        })
        return JSONObject(response).optBoolean("already_known")
    }

    /** One pulled row. An entity this build does not know is skipped, not fatal. */
    private fun change(json: JSONObject): RemoteChange? {
        val seq = json.getLong("seq")
        val data = json.getJSONObject("data")
        return when (json.getString("entity")) {
            "notification" -> RemoteChange.Notification(
                seq,
                CapturedNotification(
                    key = data.getString("key"),
                    packageName = data.getString("package_name"),
                    title = data.optString("title"),
                    body = data.optString("body"),
                    postedAtMillis = millis(data.getString("posted_at")),
                    capturedAtMillis = millis(data.getString("captured_at")),
                ),
            )
            "transaction" -> RemoteChange.Transaction(
                seq,
                Tx(
                    id = data.getString("id"),
                    notificationKey = data.optString("notification_key").ifEmpty { null },
                    packageName = data.getString("package_name"),
                    occurredAtMillis = millis(data.getString("occurred_at")),
                    amountMinor = data.getLong("amount_minor"),
                    currency = data.getString("currency"),
                    direction = Direction.valueOf(data.getString("direction").uppercase()),
                    kind = runCatching { Kind.valueOf(data.getString("kind").uppercase()) }.getOrDefault(Kind.UNKNOWN),
                    merchant = data.optString("merchant"),
                    category = data.optString("category").ifEmpty { null },
                    note = data.optString("note"),
                    state = data.getString("state"),
                    updatedAtMillis = millis(data.getString("updated_at")),
                    transferPairId = data.optString("transfer_pair_id").ifEmpty { null },
                    source = data.optString("source").ifEmpty { TxSource.NOTIFICATION },
                    accountId = data.optString("account_id").ifEmpty { null },
                    statementConfirmed = data.optBoolean("statement_confirmed"),
                    timeKnown = data.optBoolean("time_known", true),
                    localDate = data.optString("local_date").ifEmpty { null },
                    categorySetBy = data.optString("category_set_by").ifEmpty { null },
                    accountHint = data.optString("account_hint").ifEmpty { null },
                    balanceAfterMinor = if (data.isNull("balance_after_minor")) null else data.optLong("balance_after_minor"),
                    extra = TxWire.extraOf(data),
                ),
            )
            "account" -> RemoteChange.AccountChange(seq, Account.fromJson(data, millis(data.getString("updated_at"))), data.toString())
            "reconciliation_question" -> RemoteChange.QuestionChange(seq, Question.fromJson(data, ::millis), data.toString())
            "category" -> RemoteChange.CategoryChange(
                seq,
                Category(
                    id = data.getString("id"),
                    label = data.getString("label"),
                    direction = runCatching { CategoryDirection.valueOf(data.getString("direction")) }.getOrDefault(CategoryDirection.OUTFLOW),
                    keywords = Categories.parseKeywords(data.optString("keywords")),
                    hidden = data.optBoolean("hidden"),
                    sortOrder = data.optInt("sort_order"),
                    updatedAtMillis = millis(data.getString("updated_at")),
                ),
            )
            "budget" -> RemoteChange.BudgetChange(
                seq,
                Budget(data.getString("category_id"), data.getString("month"), data.getLong("limit_minor"), millis(data.getString("updated_at"))),
            )
            "merchant_rule" -> RemoteChange.RuleChange(
                seq,
                MerchantRule(data.getString("merchant_key"), data.getString("category"), data.optBoolean("deleted"), millis(data.getString("updated_at"))),
            )
            "meal" -> RemoteChange.MealChange(seq, mealFrom(data, ::millis, java.time.ZoneId.systemDefault()))
            "app_group" -> RemoteChange.AppGroupChange(seq, appGroupFrom(data, ::millis))
            "app_assignment" -> RemoteChange.AppAssignmentChange(seq, appAssignmentFrom(data, ::millis))
            "tag" -> TagWire.from(data, ::millis)?.let { RemoteChange.TagChange(seq, it) }
            HealthWire.PRIORITY -> HealthWire.priorityFrom(data, ::millis)?.let { RemoteChange.HealthPriorityChange(seq, it) }
            else -> null
        }
    }

    private fun txJson(tx: Tx): JSONObject = Companion.txJson(tx, ::iso)

    private fun mealJson(meal: Meal): JSONObject = Companion.mealJson(meal, ::iso)

    private fun request(method: String, path: String, body: String?, versioned: Boolean = false, write: ((HttpURLConnection) -> Unit)? = null): String {
        if (deviceKey.isNullOrEmpty()) throw ServerException(ServerStatus.notPaired)
        if (baseUrl.isEmpty()) throw ServerException("не задан адрес сервера", retryable = false)
        val connection = try {
            URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        } catch (error: Exception) {
            throw ServerException("неверный адрес сервера", retryable = false)
        }
        connection.requestMethod = method
        connection.connectTimeout = 5_000
        connection.readTimeout = if (write != null) 120_000 else 20_000
        connection.setRequestProperty("Authorization", "Bearer $deviceKey")
        connection.setRequestProperty("Accept", "application/json")
        if (versioned) connection.setRequestProperty("X-LifeOps-App-Version", appVersion)
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            write?.invoke(connection)
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299) return text
            throw ServerException(ServerStatus.forHttp(code, text))
        } catch (error: ServerException) {
            throw error
        } catch (error: Exception) {
            // Connection refused, timeout, no route: the computer is off or
            // not reachable. That is the normal case, not a failure.
            throw ServerException("сервер недоступен (${error.javaClass.simpleName})", retryable = true)
        } finally {
            connection.disconnect()
        }
    }

    private fun millis(iso: String): Long = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private fun iso(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(millis))

    companion object {
        private const val PULL_LIMIT = 500
        /** This build; kept equal to versionName in app/build.gradle.kts (a test checks). */
        const val APP_VERSION = "0.13.0"

        /**
         * The push's collected part (ADR-0012): a section per kind, each record
         * with the phone's id, its time and its own fields under data. A
         * payload that is not a JSON object goes as an empty one.
         */
        fun collectedJson(records: List<CollectedRecord>, iso: (Long) -> String): JSONObject {
            val sections = JSONObject()
            records.groupBy { it.kind }.forEach { (kind, items) ->
                sections.put(kind, JSONArray().apply {
                    items.forEach {
                        put(
                            JSONObject()
                                .put("id", it.id)
                                .put("occurred_at", iso(it.occurredAtMillis))
                                .put("data", runCatching { JSONObject(it.payload) }.getOrDefault(JSONObject()))
                        )
                    }
                })
            }
            return sections
        }

        /** The collected record ids the full node holds; none from a full node before stage 6. */
        fun acknowledged(response: JSONObject): Set<String> {
            val ids = response.optJSONObject("collected")?.optJSONArray("acknowledged") ?: return emptySet()
            return (0 until ids.length()).map { ids.getString(it) }.toSet()
        }

        /**
         * The wire form of a meal (stage 6). logged_at stays for the full
         * node's older handling: before 0.10.0 it was the time eaten.
         */
        fun mealJson(meal: Meal, iso: (Long) -> String): JSONObject = JSONObject()
            .put("id", meal.id)
            .put("description", meal.description)
            .put("eaten_at", iso(meal.eatenAtMillis))
            .put("logged_at", iso(meal.loggedAtMillis))
            .put("kind", meal.kind.wire)
            .put("deleted", meal.deleted)
            .put("updated_at", iso(meal.updatedAtMillis))

        /** A pulled meal. An empty kind (logged before stage 6, or on the full node) follows the time eaten. */
        fun mealFrom(data: JSONObject, millis: (String) -> Long, zone: java.time.ZoneId): Meal {
            val eaten = millis(data.optString("eaten_at").ifEmpty { data.getString("logged_at") })
            return Meal(
                id = data.getString("id"),
                description = data.optString("description"),
                eatenAtMillis = eaten,
                kind = MealKind.fromWire(data.optString("kind")) ?: MealKind.at(eaten, zone),
                loggedAtMillis = data.optString("logged_at").takeIf { it.isNotEmpty() }?.let(millis) ?: eaten,
                updatedAtMillis = millis(data.getString("updated_at")),
                deleted = data.optBoolean("deleted"),
            )
        }

        /** The wire form of an app group (ticket 07): the owner's label and hidden state; the packages stay in the catalogue. */
        fun appGroupJson(group: AppGroup, iso: (Long) -> String): JSONObject = JSONObject()
            .put("id", group.id)
            .put("label", group.label)
            .put("hidden", group.hidden)
            .put("updated_at", iso(group.updatedAtMillis))

        /** The wire form of an app moved to a group (ticket 07). */
        fun appAssignmentJson(assignment: AppAssignment, iso: (Long) -> String): JSONObject = JSONObject()
            .put("package", assignment.packageName)
            .put("group_id", assignment.groupId)
            .put("updated_at", iso(assignment.updatedAtMillis))

        fun appGroupFrom(data: JSONObject, millis: (String) -> Long): AppGroup = AppGroup(
            id = data.getString("id"),
            label = data.getString("label"),
            hidden = data.optBoolean("hidden"),
            updatedAtMillis = millis(data.getString("updated_at")),
        )

        fun appAssignmentFrom(data: JSONObject, millis: (String) -> Long): AppAssignment =
            AppAssignment(data.getString("package"), data.getString("group_id"), millis(data.getString("updated_at")))

        /** The wire form of an operation: known fields, then the kept unknown ones. */
        fun txJson(tx: Tx, iso: (Long) -> String): JSONObject {
            val json = JSONObject()
                .put("id", tx.id)
                .put("notification_key", tx.notificationKey ?: JSONObject.NULL)
                .put("package_name", tx.packageName)
                .put("occurred_at", iso(tx.occurredAtMillis))
                .put("amount_minor", tx.amountMinor)
                .put("currency", tx.currency)
                .put("direction", tx.direction.name.lowercase())
                .put("kind", tx.kind.name.lowercase())
                .put("merchant", tx.merchant)
                .put("category", tx.category ?: JSONObject.NULL)
                .put("note", tx.note)
                .put("state", tx.state)
                .put("parser_version", Parser.VERSION)
                .put("updated_at", iso(tx.updatedAtMillis))
                .put("transfer_pair_id", tx.transferPairId ?: JSONObject.NULL)
                .put("source", tx.source)
                .put("account_id", tx.accountId ?: JSONObject.NULL)
                .put("statement_confirmed", tx.statementConfirmed)
                .put("time_known", tx.timeKnown)
                .put("local_date", tx.localDate ?: JSONObject.NULL)
                .put("category_set_by", tx.categorySetBy ?: JSONObject.NULL)
                .put("account_hint", tx.accountHint ?: JSONObject.NULL)
                .put("balance_after_minor", tx.balanceAfterMinor ?: JSONObject.NULL)
            // device_id and parser_version written by the full node come back as they were.
            TxWire.putExtra(json, tx.extra)
            return json
        }
    }
}
