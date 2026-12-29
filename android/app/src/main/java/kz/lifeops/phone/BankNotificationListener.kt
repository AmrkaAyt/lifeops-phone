package kz.lifeops.phone

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Receives every posted notification from the system and keeps the ones from
 * whitelisted banking apps. Everything after capture is local (Ledger); the
 * network is only touched by sync, so capture works with no server at all.
 */
class BankNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        connected = this
        // Notifications posted while the listener was not bound (after a reboot
        // or after One UI killed the process) are still in the shade. Keys
        // already stored are skipped, so re-reading them is harmless.
        rescan()
        SyncWorker.kickIfConfigured(this)
    }

    override fun onListenerDisconnected() {
        if (connected === this) connected = null
    }

    /** Reads every notification still in the shade. Returns how many were from ticked banks. */
    private fun rescan(): Int =
        runCatching { activeNotifications?.count { capture(it) } ?: 0 }.getOrDefault(0)

    companion object {
        @Volatile private var connected: BankNotificationListener? = null

        /**
         * Notification access granted and the listener connected: a push says
         * so, and only then can a missing notification mean a missed one
         * (stage 5a, D8).
         */
        fun isActive(context: android.content.Context): Boolean =
            connected != null && androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

        /**
         * "Обновить": picks up bank notifications still in the shade, for
         * example ones that arrived before the bank was ticked. Android gives
         * apps no notification history, so swiped-away ones cannot be read.
         * Returns null when the listener is not running (access not granted).
         */
        fun refresh(context: android.content.Context): Int? {
            val listener = connected
            if (listener == null) {
                runCatching {
                    requestRebind(android.content.ComponentName(context, BankNotificationListener::class.java))
                }
                return null
            }
            return listener.rescan()
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (capture(sbn)) SyncWorker.kickIfConfigured(this)
    }

    private fun capture(sbn: StatusBarNotification): Boolean {
        val notification = sbn.notification ?: return false
        // A group summary repeats its children ("3 новых уведомления").
        if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (sbn.packageName == packageName) return false

        val store = Store.get(this)
        val now = System.currentTimeMillis()
        store.markSeen(sbn.packageName, now)

        val settings = Settings(this)
        if (sbn.packageName !in settings.packages) return false

        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (body.isEmpty()) {
            body = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                ?.joinToString("\n") { it.toString() }?.trim().orEmpty()
        }
        if (title.isEmpty() && body.isEmpty()) return false

        Ledger.onCaptured(
            this,
            CapturedNotification(
                key = NotificationKey.of(settings.deviceId, sbn.packageName, sbn.postTime, title, body),
                packageName = sbn.packageName,
                title = title,
                body = body,
                postedAtMillis = sbn.postTime,
                capturedAtMillis = now,
            ),
        )
        return true
    }
}
