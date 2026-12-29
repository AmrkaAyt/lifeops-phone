package kz.lifeops.phone

import java.security.MessageDigest

/**
 * Identifies a notification across re-deliveries from the outbox.
 * Must match NotificationKey in internal/modules/finance/application/commands
 * on the server; both sides pin the same test vector.
 */
object NotificationKey {
    private const val SEPARATOR = "\u001f"

    fun of(deviceId: String, packageName: String, postedAtMillis: Long, title: String, body: String): String {
        val joined = listOf(deviceId, packageName, postedAtMillis.toString(), title, body).joinToString(SEPARATOR)
        val digest = MessageDigest.getInstance("SHA-256").digest(joined.toByteArray(Charsets.UTF_8))
        return "notif-" + digest.take(16).joinToString("") { "%02x".format(it) }
    }
}
