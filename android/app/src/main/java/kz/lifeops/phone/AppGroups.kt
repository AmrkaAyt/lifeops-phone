package kz.lifeops.phone

import org.json.JSONObject
import java.time.OffsetDateTime

/**
 * An app group (CONTEXT "App group"): a user-editable label for apps with a
 * stable id. The groups and the packages they hold come from the catalogue
 * shared with the full node (categories/app_groups.json, generated into
 * [StandardAppGroups]); the owner renames and hides them (no add, no delete)
 * and moves apps between them. [counted] is false for the group reports leave
 * out (launchers, system UI). Hidden groups are not offered for a move but
 * keep their apps and minutes.
 */
data class AppGroup(
    val id: String,
    val label: String,
    val counted: Boolean = true,
    val packages: Set<String> = emptySet(),
    val hidden: Boolean = false,
    val updatedAtMillis: Long = 0,
)

/** The owner moved [packageName] to [groupId]: overrides the catalogue. Synced, last write wins. */
data class AppAssignment(val packageName: String, val groupId: String, val updatedAtMillis: Long)

/** An app used in a stretch of time: its foreground minutes and its group now. */
data class UsedApp(val packageName: String, val minutes: Int, val groupId: String)

/**
 * The groups as they are now: the catalogue with the owner's renames and
 * hiding on top, and the owner's moves. Grouping is the same rule as the full
 * node's (categories.AppGroupOf): the move, else the catalogue, else «другое».
 */
class AppGroupBook(stored: List<AppGroup>, assignments: List<AppAssignment>) {
    private val storedById = stored.associateBy { it.id }
    val all: List<AppGroup> = AppGroups.SEED.map { seed ->
        storedById[seed.id]?.let { seed.copy(label = it.label, hidden = it.hidden, updatedAtMillis = it.updatedAtMillis) } ?: seed
    }
    private val byId = all.associateBy { it.id }
    private val moved = assignments.associateBy { it.packageName }
    private val catalogue = all.flatMap { group -> group.packages.map { it to group.id } }.toMap()

    fun byId(id: String): AppGroup? = byId[id]

    fun label(id: String): String = byId[id]?.label ?: id

    fun groupOf(packageName: String): String =
        moved[packageName]?.groupId?.takeIf { it in byId } ?: catalogue[packageName] ?: AppGroups.OTHER

    /** The owner's move of [packageName], if any. */
    fun assignment(packageName: String): AppAssignment? = moved[packageName]

    /** The groups an app can be moved to. */
    fun offered(): List<AppGroup> = all.filter { !it.hidden }
}

object AppGroups {
    const val OTHER = "other"
    const val SYSTEM = "system"

    /** The standard catalogue, generated at build from categories/app_groups.json. */
    val SEED: List<AppGroup> = StandardAppGroups.ALL

    /** The standard group ids: what a summary may name, and nothing else. */
    val IDS: Set<String> = SEED.map { it.id }.toSet()

    /** A group's catalogue label, for reports without the owner's renames at hand. */
    fun seedLabel(id: String): String = SEED.firstOrNull { it.id == id }?.label ?: id

    /** «Другое» takes every unknown app, so it is always offered. */
    fun canHide(id: String): Boolean = id != OTHER

    /** Moving an app: stamped now, and after the move it replaces, so it wins (ADR-0002). */
    fun move(book: AppGroupBook, packageName: String, groupId: String, nowMillis: Long): AppAssignment =
        AppAssignment(packageName, groupId, maxOf(nowMillis, (book.assignment(packageName)?.updatedAtMillis ?: 0) + 1))

    /** Renaming or hiding a group: stamped the same way. «Другое» stays shown. */
    fun edit(group: AppGroup, label: String, hidden: Boolean, nowMillis: Long): AppGroup =
        group.copy(label = label.trim().take(MAX_LABEL), hidden = canHide(group.id) && hidden, updatedAtMillis = maxOf(nowMillis, group.updatedAtMillis + 1))

    /** As the full node's limit (activity domain MaxAppGroupLabel). */
    const val MAX_LABEL = 60

    /**
     * Apps used in [fromMillis, toMillis), from the phone's own app session
     * records: foreground minutes per package (a session counts only its part
     * inside), longest first, each with its group. A record that cannot be
     * read is skipped.
     */
    fun usedApps(records: List<CollectedRecord>, fromMillis: Long, toMillis: Long, book: AppGroupBook): List<UsedApp> {
        val millis = mutableMapOf<String, Long>()
        records.filter { it.kind == ScreenTime.KIND_APP_SESSION }.forEach { record ->
            val payload = runCatching { JSONObject(record.payload) }.getOrNull() ?: return@forEach
            val pkg = payload.optString("package").takeIf { it.isNotEmpty() } ?: return@forEach
            val end = runCatching { OffsetDateTime.parse(payload.getString("ended_at")).toInstant().toEpochMilli() }.getOrNull() ?: return@forEach
            val inside = minOf(end, toMillis) - maxOf(record.occurredAtMillis, fromMillis)
            if (inside > 0) millis[pkg] = (millis[pkg] ?: 0) + inside
        }
        return millis.map { (pkg, total) -> UsedApp(pkg, (total / 60_000).toInt(), book.groupOf(pkg)) }
            .sortedWith(compareByDescending<UsedApp> { it.minutes }.thenBy { it.packageName })
    }
}
