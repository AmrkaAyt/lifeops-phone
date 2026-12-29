package kz.lifeops.phone

import org.json.JSONObject
import java.security.SecureRandom
import java.time.Instant

/** What an NFC tag is (CONTEXT "Place tag", "Action tag"). */
enum class TagKind(val wire: String) {
    PLACE("place"),
    ACTION("action");

    companion object {
        fun fromWire(value: String?): TagKind? = values().firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

/**
 * The standard meanings offered at a tag's first tap. A role is kept when
 * the owner renames the tag; a place or action the owner named has none ("").
 */
object TagRoles {
    const val KITCHEN = "kitchen"
    const val DESK = "desk"
    /** Evening phone and check-in quiet use it: [Places.isOnBedPlace]. */
    const val BED = "bed"
    /** Toggles home; starts no stay. */
    const val ENTRANCE = "entrance"
    const val AIRED = "aired"
    /** Also a meal without text (stage 6 §3). */
    const val ATE = "ate"

    val PLACES = listOf(KITCHEN to "кухня", DESK to "рабочий стол", BED to "кровать", ENTRANCE to "прихожая")
    val ACTIONS = listOf(AIRED to "проветрил", ATE to "поел")
}

/**
 * What one NFC tag means: assigned at its first tap and kept as data. A
 * versioned entity synced both ways (ADR-0002): renamed or retired on either
 * node, last write wins by [updatedAtMillis]. The tag itself holds only [id].
 */
data class NfcTag(
    val id: String,
    val kind: TagKind,
    val role: String,
    val name: String,
    val retired: Boolean = false,
    val updatedAtMillis: Long,
) {
    val isEntrance: Boolean get() = kind == TagKind.PLACE && role == TagRoles.ENTRANCE

    companion object {
        const val MAX_NAME = 100
    }
}

/**
 * The URI a tag holds, as its one NDEF record: `lifeops:tag/<random id>`.
 * The app's intent filter takes the `lifeops` scheme, so no chooser opens.
 */
object TagUri {
    const val SCHEME = "lifeops"
    private const val PREFIX = "$SCHEME:tag/"
    private val idPattern = Regex("[a-z0-9]{8,64}")
    private val random = SecureRandom()
    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"

    fun of(id: String) = PREFIX + id

    /** A new random id: 24 characters, about 124 bits. Nothing about the place is in it. */
    fun newId(): String = buildString { repeat(24) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    /** The id in a tag's URI; null for anything that is not a LifeOps tag. */
    fun idFrom(uri: String?): String? {
        val value = uri?.trim() ?: return null
        if (!value.startsWith(PREFIX, ignoreCase = true)) return null
        return value.substring(PREFIX.length).takeIf { idPattern.matches(it) }
    }
}

/** The wire form of a tag (push section `tags`, pull entity `tag`). */
object TagWire {
    fun json(tag: NfcTag, iso: (Long) -> String): JSONObject = JSONObject()
        .put("id", tag.id)
        .put("kind", tag.kind.wire)
        .put("role", tag.role)
        .put("name", tag.name)
        .put("retired", tag.retired)
        .put("updated_at", iso(tag.updatedAtMillis))

    /** A pulled tag; null when its kind is one this build does not know. */
    fun from(data: JSONObject, millis: (String) -> Long): NfcTag? {
        val kind = TagKind.fromWire(data.optString("kind")) ?: return null
        return NfcTag(
            id = data.getString("id"),
            kind = kind,
            role = data.optString("role"),
            name = data.optString("name"),
            retired = data.optBoolean("retired"),
            updatedAtMillis = millis(data.getString("updated_at")),
        )
    }
}

/**
 * Where the phone is now: the open stay (a place tag tapped, not ended yet)
 * and, once the owner has left through the entrance, since when away. Kept
 * in [Store] so it outlives the process.
 */
data class PresenceState(
    val stayTagId: String? = null,
    val staySinceMillis: Long? = null,
    val awaySinceMillis: Long? = null,
)

/** What a tap or a lift records: collected data (ADR-0012). */
sealed interface PresenceRecord {
    data class Stay(val tagId: String, val startMillis: Long, val endMillis: Long, val estimated: Boolean) : PresenceRecord
    data class Away(val startMillis: Long, val endMillis: Long) : PresenceRecord
    data class Action(val tagId: String, val atMillis: Long) : PresenceRecord
    /**
     * Leaving through the entrance, recorded at once: [Away] is written only
     * on return, so without this an absence still going on would count as
     * home on the full node.
     */
    data class AwayStarted(val atMillis: Long) : PresenceRecord
}

/**
 * One step of stay building: the new state, what to record, whether to arm
 * the significant-motion sensor (a stay has started) and whether to log a
 * meal without text («поел»).
 */
data class PresenceStep(
    val state: PresenceState,
    val records: List<PresenceRecord> = emptyList(),
    val armMotion: Boolean = false,
    val meal: Boolean = false,
)

/**
 * Stay building (stage 6 §6, CONTEXT "Stay"), pure: no Android types.
 *
 * - A place tap starts a stay; the open one ends at that moment.
 * - Lifting the phone (the significant-motion sensor) ends the open stay;
 *   such an end is estimated.
 * - The entrance tap ends the open stay and toggles home: tapped at home it
 *   means leaving (recorded at once as away_started), tapped while away it
 *   means returning (recorded as the away period). Any other tap while
 *   away means the owner is back (the tags are at home) and the entrance tap
 *   was forgotten.
 * - An action tap is an event with no duration. The phone was in the hand,
 *   so it ends the open stay too.
 * - The same place tag again keeps its stay open.
 * - A stay longer than [MAX_STAY_MILLIS] lost its end: it is clipped to that
 *   and marked estimated.
 */
object Stays {
    const val KIND_STAY = "stay"
    const val KIND_AWAY = "away_period"
    const val KIND_ACTION = "tag_action"
    const val KIND_AWAY_STARTED = "away_started"

    /** As the full node's presence MaxStay. */
    const val MAX_STAY_MILLIS = 24 * 60 * 60 * 1000L

    fun tap(state: PresenceState, tag: NfcTag, atMillis: Long): PresenceStep {
        if (tag.retired) return PresenceStep(state)
        val records = mutableListOf<PresenceRecord>()
        var next = state

        val sameStay = tag.kind == TagKind.PLACE && !tag.isEntrance && state.stayTagId == tag.id &&
            state.staySinceMillis != null && atMillis - state.staySinceMillis <= MAX_STAY_MILLIS
        if (sameStay) return PresenceStep(state, armMotion = true)

        closeStay(state, atMillis, estimated = false)?.let(records::add)
        next = next.copy(stayTagId = null, staySinceMillis = null)

        val away = state.awaySinceMillis
        if (tag.isEntrance) {
            next = if (away == null) {
                records += PresenceRecord.AwayStarted(atMillis)
                next.copy(awaySinceMillis = atMillis)
            } else {
                if (atMillis > away) records += PresenceRecord.Away(away, atMillis)
                next.copy(awaySinceMillis = null)
            }
            return PresenceStep(next, records)
        }
        if (away != null) {
            if (atMillis > away) records += PresenceRecord.Away(away, atMillis)
            next = next.copy(awaySinceMillis = null)
        }
        return when (tag.kind) {
            TagKind.ACTION -> {
                records += PresenceRecord.Action(tag.id, atMillis)
                PresenceStep(next, records, meal = tag.role == TagRoles.ATE)
            }
            TagKind.PLACE -> PresenceStep(next.copy(stayTagId = tag.id, staySinceMillis = atMillis), records, armMotion = true)
        }
    }

    /** The phone was lifted: the open stay ends, estimated. Nothing open, nothing to do. */
    fun lifted(state: PresenceState, atMillis: Long): PresenceStep {
        if (state.stayTagId == null) return PresenceStep(state)
        return PresenceStep(
            state.copy(stayTagId = null, staySinceMillis = null),
            listOfNotNull(closeStay(state, atMillis, estimated = true)),
        )
    }

    private fun closeStay(state: PresenceState, atMillis: Long, estimated: Boolean): PresenceRecord.Stay? {
        val tagId = state.stayTagId ?: return null
        val since = state.staySinceMillis ?: return null
        if (atMillis <= since) return null
        return if (atMillis - since > MAX_STAY_MILLIS) {
            PresenceRecord.Stay(tagId, since, since + MAX_STAY_MILLIS, estimated = true)
        } else {
            PresenceRecord.Stay(tagId, since, atMillis, estimated)
        }
    }

    /** Whether the phone lies on the bed place now: a bed stay is open and not older than a stay can last. */
    fun isOnBed(state: PresenceState, tagOf: (String) -> NfcTag?, nowMillis: Long): Boolean {
        val tagId = state.stayTagId ?: return false
        val since = state.staySinceMillis ?: return false
        val tag = tagOf(tagId) ?: return false
        return tag.kind == TagKind.PLACE && tag.role == TagRoles.BED && !tag.retired &&
            nowMillis >= since && nowMillis - since <= MAX_STAY_MILLIS
    }

    /** The collected records of a step: only the tag id and times leave the phone, never a name. */
    fun collected(records: List<PresenceRecord>): List<CollectedRecord> = records.map { record ->
        when (record) {
            is PresenceRecord.Stay -> CollectedRecord.new(
                KIND_STAY, record.startMillis,
                JSONObject().put("tag_id", record.tagId).put("ended_at", iso(record.endMillis)).put("estimated", record.estimated).toString(),
            )
            is PresenceRecord.Away -> CollectedRecord.new(
                KIND_AWAY, record.startMillis, JSONObject().put("ended_at", iso(record.endMillis)).toString(),
            )
            is PresenceRecord.Action -> CollectedRecord.new(
                KIND_ACTION, record.atMillis, JSONObject().put("tag_id", record.tagId).toString(),
            )
            is PresenceRecord.AwayStarted -> CollectedRecord.new(KIND_AWAY_STARTED, record.atMillis, JSONObject().toString())
        }
    }

    private fun iso(millis: Long): String = Instant.ofEpochMilli(millis).toString()
}

/**
 * The v16 schema: NFC tags and the presence state. Additive only and
 * self-contained, so it runs on any earlier version.
 */
object PresenceSchema {
    val V16: List<String> = listOf(
        """
        CREATE TABLE IF NOT EXISTS nfc_tags (
            id TEXT PRIMARY KEY,
            kind TEXT NOT NULL,
            role TEXT NOT NULL DEFAULT '',
            name TEXT NOT NULL,
            retired INTEGER NOT NULL DEFAULT 0,
            updated_at INTEGER NOT NULL,
            synced INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),
        "CREATE INDEX IF NOT EXISTS nfc_tags_unsynced_idx ON nfc_tags (synced, updated_at)",
        "CREATE TABLE IF NOT EXISTS presence_state (key TEXT PRIMARY KEY, value TEXT)",
    )
}
