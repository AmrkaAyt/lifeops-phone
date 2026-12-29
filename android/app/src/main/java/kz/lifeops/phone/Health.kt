package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

/**
 * Health Connect records as the phone collects them (stage 6, ADR-0009
 * amended). Everything here is pure: [HealthConnectSource] is the Android
 * side, [Store] keeps the state, and the records go out as collected data.
 */
enum class HealthType(val wire: String) {
    SLEEP("sleep"),
    /** A raw steps record: never sent, summed into [STEPS_HOUR]. */
    STEPS("steps"),
    STEPS_HOUR("steps_hour"),
    WEIGHT("weight"),
    BODY_FAT("body_fat"),
    LEAN_BODY_MASS("lean_body_mass"),
    BONE_MASS("bone_mass"),
    BODY_WATER_MASS("body_water_mass"),
    HEART_RATE("heart_rate"),
    RESTING_HEART_RATE("resting_heart_rate"),
    EXERCISE("exercise");

    companion object {
        /** What is read from Health Connect, in this order. */
        val READ: List<HealthType> = listOf(
            SLEEP, STEPS, WEIGHT, BODY_FAT, LEAN_BODY_MASS, BONE_MASS, BODY_WATER_MASS,
            HEART_RATE, RESTING_HEART_RATE, EXERCISE,
        )
    }
}

data class SleepStage(val stage: String, val startMillis: Long, val endMillis: Long)

data class HeartSample(val atMillis: Long, val bpm: Long)

/**
 * One Health Connect record, kept with the app that wrote it ([writer], a
 * package name) and the device type its metadata names ([device]: "ring",
 * "watch", "phone", "scale", ... or null). [value] is the record's number:
 * kilograms, percent, steps, beats per minute.
 */
data class HealthItem(
    val type: HealthType,
    val hcId: String,
    val writer: String,
    val device: String?,
    val startMillis: Long,
    val endMillis: Long?,
    val value: Double?,
    val lastModifiedMillis: Long,
    val stages: List<SleepStage> = emptyList(),
    val samples: List<HeartSample> = emptyList(),
    val exerciseType: Int? = null,
)

/**
 * The owner's source priority and when it was set: a setting synced both
 * ways, last write wins by [updatedAtMillis] (ADR-0002), so a restored phone
 * gets it back from the full node.
 */
data class HealthPriorityVersion(val priority: Map<String, List<String>>, val updatedAtMillis: Long)

/** The collected kinds and their payloads, as the full node reads them (health/domain/connect_wire.go). */
object HealthWire {
    const val RECORD = "health_record"
    const val DELETION = "health_deletion"
    const val PRIORITY = "health_priority"

    private fun iso(millis: Long) = Instant.ofEpochMilli(millis).toString()

    /**
     * A record version. Its id comes from the Health Connect id and the
     * version, so reading the same version again stores nothing new.
     */
    fun record(item: HealthItem): CollectedRecord =
        CollectedRecord(stableId("hc", "${item.hcId}-${item.lastModifiedMillis}"), RECORD, item.startMillis, payload(item).toString())

    fun payload(item: HealthItem): JSONObject = JSONObject().apply {
        put("type", item.type.wire)
        put("hc_id", item.hcId)
        put("writer", item.writer)
        item.device?.let { put("device", it) }
        put("start", iso(item.startMillis))
        item.endMillis?.let { put("end", iso(it)) }
        item.value?.let { put("value", it) }
        put("last_modified", iso(item.lastModifiedMillis))
        if (item.stages.isNotEmpty()) put("stages", JSONArray().apply {
            item.stages.forEach { put(JSONObject().put("stage", it.stage).put("start", iso(it.startMillis)).put("end", iso(it.endMillis))) }
        })
        if (item.samples.isNotEmpty()) put("samples", JSONArray().apply {
            item.samples.forEach { put(JSONObject().put("time", iso(it.atMillis)).put("bpm", it.bpm)) }
        })
        item.exerciseType?.let { put("exercise_type", it) }
    }

    /**
     * One writer's hour of steps. A new total for an hour is a new version
     * (last_modified = [computedAtMillis]), so its id is new every time.
     */
    fun stepsHour(writer: String, hourMillis: Long, steps: Long, computedAtMillis: Long): CollectedRecord {
        val item = HealthItem(
            HealthType.STEPS_HOUR, "steps:$writer:$hourMillis", writer, null,
            hourMillis, hourMillis + StepsHours.HOUR, steps.toDouble(), computedAtMillis,
        )
        return CollectedRecord(UUID.randomUUID().toString(), RECORD, hourMillis, payload(item).toString())
    }

    /** Health Connect reported the record gone: kept as a deletion, once per id. */
    fun deletion(hcId: String, atMillis: Long): CollectedRecord =
        CollectedRecord(stableId("hcd", hcId), DELETION, atMillis, JSONObject().put("hc_id", hcId).toString())

    /** The weight record a collected record holds, as [record] wrote it; null for any other. */
    fun weight(record: CollectedRecord): HealthItem? = runCatching {
        if (record.kind != RECORD) return null
        val json = JSONObject(record.payload)
        if (json.getString("type") != HealthType.WEIGHT.wire) return null
        HealthItem(
            HealthType.WEIGHT, json.getString("hc_id"), json.getString("writer"), json.optString("device").takeIf { it.isNotEmpty() },
            Instant.parse(json.getString("start")).toEpochMilli(), null, json.getDouble("value"), Instant.parse(json.getString("last_modified")).toEpochMilli(),
        )
    }.getOrNull()

    /** The id a collected deletion names; null for any other record. */
    fun deletedId(record: CollectedRecord): String? =
        if (record.kind != DELETION) null else runCatching { JSONObject(record.payload).getString("hc_id") }.getOrNull()

    /** One version of the owner's source priority. */
    fun priority(priority: Map<String, List<String>>, updatedAtMillis: Long): CollectedRecord =
        CollectedRecord(
            UUID.randomUUID().toString(), PRIORITY, updatedAtMillis,
            JSONObject().put("priority", HealthPriority.toJson(priority)).put("updated_at", iso(updatedAtMillis)).toString(),
        )

    /**
     * The owner's priority as the full node sends it back on pull (entity
     * `health_priority`, the shape [priority] pushes). Null when it lacks the
     * priority or its time.
     */
    fun priorityFrom(data: JSONObject, millis: (String) -> Long): HealthPriorityVersion? {
        val priority = data.optJSONObject("priority") ?: return null
        val updatedAt = data.optString("updated_at").takeIf { it.isNotEmpty() } ?: return null
        val at = runCatching { millis(updatedAt) }.getOrNull() ?: return null
        return HealthPriorityVersion(HealthPriority.parse(priority.toString()), at)
    }

    /** Ids are at most 128 characters on the full node; a longer one is hashed. */
    private fun stableId(prefix: String, key: String): String {
        val plain = "$prefix-$key"
        if (plain.length <= 128) return plain
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return "$prefix-$digest"
    }
}

/**
 * Steps are stored per hour (spec §2): each raw record's count is spread over
 * the hours it spans by time share, rounded so the record's total is kept.
 * Hours are whole UTC hours, which are local hours in Kazakhstan.
 */
object StepsHours {
    const val HOUR = 60 * 60 * 1000L

    fun hourOf(millis: Long): Long = Math.floorDiv(millis, HOUR) * HOUR

    /** The hours a record touches. */
    fun hours(item: HealthItem): List<Long> {
        val end = item.endMillis ?: item.startMillis
        val last = if (end > item.startMillis) hourOf(end - 1) else hourOf(item.startMillis)
        return generateSequence(hourOf(item.startMillis)) { it + HOUR }.takeWhile { it <= last }.toList()
    }

    /** Adds the records' steps to [totals], keyed by writer and hour. */
    fun addTo(totals: MutableMap<Pair<String, Long>, Long>, items: List<HealthItem>) {
        items.forEach { item ->
            val count = item.value?.toLong() ?: return@forEach
            val start = item.startMillis
            val end = item.endMillis ?: start
            if (end <= start) {
                totals.merge(item.writer to hourOf(start), count, Long::plus)
                return@forEach
            }
            val length = (end - start).toDouble()
            var given = 0L
            hours(item).forEach { hour ->
                val upTo = minOf(end, hour + HOUR)
                val share = Math.round(count * ((upTo - start) / length)) - given
                given += share
                totals.merge(item.writer to hour, share, Long::plus)
            }
        }
    }

    fun bucket(items: List<HealthItem>): Map<Pair<String, Long>, Long> = mutableMapOf<Pair<String, Long>, Long>().also { addTo(it, items) }
}

/**
 * Source priority (ADR-0009 amended): which writer class a report believes
 * per kind. Kept on the phone, edited in Settings → «Здоровье», sent to the
 * full node as versions; the full node applies it and owns the lists of
 * which package is a ring or a watch (health/domain/connect.go).
 */
object HealthPriority {
    val KINDS: List<Pair<String, String>> = listOf(
        "sleep" to "Сон",
        "steps" to "Шаги",
        "weight" to "Вес и состав тела",
        "heart_rate" to "Пульс",
        "exercise" to "Тренировки",
    )
    val CLASSES: List<String> = listOf("ring", "watch", "phone")
    val CLASS_LABELS: List<String> = listOf("Кольцо", "Часы", "Телефон")

    fun default(): Map<String, List<String>> = KINDS.associate { it.first to CLASSES }

    /** [cls] first for [kind], the others in the default order. */
    fun withFirst(priority: Map<String, List<String>>, kind: String, cls: String): Map<String, List<String>> =
        priority + (kind to (listOf(cls) + CLASSES.filter { it != cls }))

    fun first(priority: Map<String, List<String>>, kind: String): String = priority[kind]?.firstOrNull() ?: CLASSES.first()

    fun toJson(priority: Map<String, List<String>>): JSONObject = JSONObject().apply {
        KINDS.forEach { (kind, _) -> put(kind, JSONArray(priority[kind] ?: CLASSES)) }
    }

    /** Reads what [toJson] wrote; anything unknown or missing is the default. */
    fun parse(text: String?): Map<String, List<String>> {
        val json = text?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return default()
        return KINDS.associate { (kind, _) ->
            val given = json.optJSONArray(kind)?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
            val order = given.filter { it in CLASSES }.distinct()
            kind to (order + CLASSES.filter { it !in order })
        }
    }
}

/** A writing app seen on the phone, for Settings → «Здоровье». */
data class HealthWriter(val writer: String, val device: String?, val count: Int)

/**
 * The v11 schema: what the phone keeps between Health Connect reads. The
 * changes token lives in sync_state. Additive only.
 */
object HealthSchema {
    val V11: List<String> = listOf(
        // Raw steps records seen, so a deletion knows which hours to recount.
        """
        CREATE TABLE IF NOT EXISTS health_step_records (
            hc_id TEXT PRIMARY KEY,
            writer TEXT NOT NULL,
            start_at INTEGER NOT NULL,
            end_at INTEGER NOT NULL
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS health_step_records_end_idx ON health_step_records (end_at)",
        // The last total sent for each writer's hour.
        """
        CREATE TABLE IF NOT EXISTS health_step_hours (
            writer TEXT NOT NULL,
            hour_start INTEGER NOT NULL,
            steps INTEGER NOT NULL,
            PRIMARY KEY (writer, hour_start)
        )
        """.trimIndent(),
    )
}

/** One page of a full read. */
data class HealthPage(val items: List<HealthItem>, val nextPageToken: String?)

/** One page of changes since a token. */
data class HealthChanges(
    val upserts: List<HealthItem>,
    val deletedIds: List<String>,
    val nextToken: String,
    val hasMore: Boolean,
    /** The token is too old: Health Connect keeps changes for 30 days. */
    val expired: Boolean = false,
)

/** Health Connect, as [HealthSync] sees it. [HealthConnectSource] is the real one. */
interface HealthSource {
    /** The types the owner allowed reading. */
    suspend fun grantedTypes(): Set<HealthType>
    suspend fun changesToken(types: Set<HealthType>): String
    /** All history Health Connect allows, page by page. */
    suspend fun read(type: HealthType, pageToken: String?): HealthPage
    suspend fun changes(token: String): HealthChanges
    /** One writer's raw steps records in [fromMillis, toMillis). */
    suspend fun steps(writer: String, fromMillis: Long, toMillis: Long): List<HealthItem>
}

/** What the phone keeps between reads. [Store] is the real one. */
interface HealthState {
    fun healthToken(): String?
    fun setHealthToken(value: String?)
    /** Raw steps records seen, so a deletion knows which hours to recount. */
    fun stepRecord(hcId: String): HealthItem?
    fun putStepRecords(items: List<HealthItem>)
    fun removeStepRecord(hcId: String)
    /** The last total sent for a writer's hour; null when none was. */
    fun stepHour(writer: String, hourMillis: Long): Long?
    fun putStepHour(writer: String, hourMillis: Long, steps: Long)
    /** Forgets raw steps records that ended before [beforeMillis]. */
    fun pruneStepRecords(beforeMillis: Long)
}

data class HealthRun(val full: Boolean, val records: Int, val deletions: Int, val stepHours: Int, val types: Set<HealthType>)

/**
 * Reads Health Connect into collected records: all allowed history on the
 * first run (and whenever the allowed types change or the token expires),
 * then only the changes since the last token. The token is taken before a
 * full read, so nothing written during it is missed; repeats are harmless,
 * since a record version always gets the same id. Weight records also go to
 * [weights], which makes the owner's body measurements of them.
 */
class HealthSync(
    private val source: HealthSource,
    private val state: HealthState,
    private val log: CollectedLog,
    private val weights: WeightLog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(): HealthRun {
        val types = source.grantedTypes()
        if (types.isEmpty()) return HealthRun(full = false, records = 0, deletions = 0, stepHours = 0, types = types)
        val saved = state.healthToken()?.let(::decode)
        val run = if (saved == null || saved.first != types) fullRead(types) else incremental(types, saved.second)
        state.pruneStepRecords(clock() - STEP_INDEX_DAYS * DAY)
        return run
    }

    /** Forget the token: the next run reads all history again. */
    fun restart() = state.setHealthToken(null)

    private suspend fun fullRead(types: Set<HealthType>): HealthRun {
        val token = source.changesToken(types)
        var records = 0
        val totals = mutableMapOf<Pair<String, Long>, Long>()
        HealthType.READ.filter { it in types }.forEach { type ->
            var page: String? = null
            val weighed = mutableListOf<HealthItem>()
            do {
                val result = source.read(type, page)
                if (type == HealthType.STEPS) {
                    state.putStepRecords(result.items)
                    StepsHours.addTo(totals, result.items)
                } else {
                    result.items.forEach { if (log.collect(HealthWire.record(it))) records++ }
                    if (type == HealthType.WEIGHT) weighed += result.items
                }
                page = result.nextPageToken
            } while (page != null)
            // The body measurements are a second use of these records: a failure there must not stop the collection.
            if (weighed.isNotEmpty()) runCatching {
                weights.take(weighed)
                weights.complete(weighed)
            }
        }
        val hours = sendHours(totals.keys, totals)
        state.setHealthToken(encode(types, token))
        return HealthRun(full = true, records = records, deletions = 0, stepHours = hours, types = types)
    }

    private suspend fun incremental(types: Set<HealthType>, start: String): HealthRun {
        var token = start
        var records = 0
        var deletions = 0
        val touched = mutableSetOf<Pair<String, Long>>()
        while (true) {
            val changes = source.changes(token)
            if (changes.expired) return fullRead(types)
            changes.upserts.forEach { item ->
                if (item.type == HealthType.STEPS) {
                    state.stepRecord(item.hcId)?.let { old -> StepsHours.hours(old).forEach { touched += old.writer to it } }
                    state.putStepRecords(listOf(item))
                    StepsHours.hours(item).forEach { touched += item.writer to it }
                } else if (log.collect(HealthWire.record(item))) {
                    records++
                }
            }
            runCatching {
                weights.take(changes.upserts.filter { it.type == HealthType.WEIGHT })
                // A record given as it is now exists, whatever happened to its id before.
                weights.deleted(changes.deletedIds - changes.upserts.map { it.hcId }.toSet())
            }
            changes.deletedIds.forEach { id ->
                if (log.collect(HealthWire.deletion(id, clock()))) deletions++
                state.stepRecord(id)?.let { old ->
                    StepsHours.hours(old).forEach { touched += old.writer to it }
                    state.removeStepRecord(id)
                }
            }
            token = changes.nextToken
            if (!changes.hasMore) break
        }
        val hours = recount(touched)
        // Saved last: a run cut off midway reads the same changes again.
        state.setHealthToken(encode(types, token))
        return HealthRun(full = false, records = records, deletions = deletions, stepHours = hours, types = types)
    }

    /** Recounts the touched hours from Health Connect, a writer's day at a time. */
    private suspend fun recount(touched: Set<Pair<String, Long>>): Int {
        var sent = 0
        touched.groupBy { (writer, hour) -> writer to Math.floorDiv(hour, DAY) }.forEach { (key, hours) ->
            val (writer, day) = key
            val from = day * DAY
            // An hour around the day, for records that cross midnight.
            val items = source.steps(writer, from - StepsHours.HOUR, from + DAY + StepsHours.HOUR)
            sent += sendHours(hours.toSet(), StepsHours.bucket(items))
        }
        return sent
    }

    /** Sends each hour whose total differs from the last one sent. No steps and none sent before is no data. */
    private fun sendHours(hours: Set<Pair<String, Long>>, totals: Map<Pair<String, Long>, Long>): Int {
        var sent = 0
        val now = clock()
        hours.sortedWith(compareBy({ it.first }, { it.second })).forEach { key ->
            val (writer, hour) = key
            val total = totals[key] ?: 0L
            val previous = state.stepHour(writer, hour)
            if (previous == total || (previous == null && total == 0L)) return@forEach
            log.collect(HealthWire.stepsHour(writer, hour, total, now))
            state.putStepHour(writer, hour, total)
            sent++
        }
        return sent
    }

    private fun encode(types: Set<HealthType>, token: String) = types.map { it.wire }.sorted().joinToString(",") + ";" + token

    private fun decode(value: String): Pair<Set<HealthType>, String>? {
        val split = value.indexOf(';').takeIf { it > 0 } ?: return null
        val types = value.substring(0, split).split(',').mapNotNull { wire -> HealthType.values().firstOrNull { it.wire == wire } }.toSet()
        return types to value.substring(split + 1)
    }

    companion object {
        private const val DAY = 24 * 60 * 60 * 1000L
        /** Raw steps records are remembered this long for deletions; older ones are only kept as hours. */
        const val STEP_INDEX_DAYS = 60L
    }
}
