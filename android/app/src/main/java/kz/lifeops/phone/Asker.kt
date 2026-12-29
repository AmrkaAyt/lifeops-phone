package kz.lifeops.phone

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput

/**
 * Asks "на что потрачено?" as a notification right after a purchase: two
 * category buttons and an inline reply. Answering takes one tap and never
 * opens the app; tapping the notification itself opens the edit screen.
 */
object Asker {
    private const val CHANNEL = "ask-spending"
    const val ACTION_CATEGORY = "kz.lifeops.phone.ANSWER_CATEGORY"
    const val ACTION_REPLY = "kz.lifeops.phone.ANSWER_REPLY"
    const val EXTRA_TX = "tx_id"
    const val EXTRA_CATEGORY = "category"
    const val REPLY_KEY = "note"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Уточнить расход", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Вопрос «на что потрачено» после покупки"
                }
            )
        }
    }

    fun ask(context: Context, tx: Tx, suggestions: List<String>) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        ensureChannel(context)

        val labels = Store.get(context).categories()
        val amount = Report.money(tx.amountMinor, tx.currency)
        val who = tx.merchant.ifBlank { "без названия" }
        val title = if (tx.kind == Kind.TRANSFER) "Перевод $amount · $who" else "$amount · $who"
        val question = if (tx.kind == Kind.TRANSFER) "За что перевод?" else "На что потрачено?"

        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(title)
            .setContentText("$question Выбери категорию или ответь текстом")
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openApp(context, tx.id))

        suggestions.forEachIndexed { index, category ->
            val intent = Intent(context, AnswerReceiver::class.java)
                .setAction(ACTION_CATEGORY)
                .putExtra(EXTRA_TX, tx.id)
                .putExtra(EXTRA_CATEGORY, category)
            val pending = PendingIntent.getBroadcast(
                context, requestCode(tx.id, index), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, labels.label(category), pending)
        }

        val remoteInput = RemoteInput.Builder(REPLY_KEY).setLabel(question).build()
        val replyIntent = Intent(context, AnswerReceiver::class.java)
            .setAction(ACTION_REPLY)
            .putExtra(EXTRA_TX, tx.id)
        // RemoteInput fills the intent in, so this one must be mutable.
        val replyPending = PendingIntent.getBroadcast(
            context, requestCode(tx.id, 9), replyIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        builder.addAction(
            NotificationCompat.Action.Builder(0, "Ответить", replyPending)
                .addRemoteInput(remoteInput)
                .build()
        )

        runCatching { manager.notify(notificationId(tx.id), builder.build()) }
    }

    fun cancel(context: Context, txId: String) {
        NotificationManagerCompat.from(context).cancel(notificationId(txId))
    }

    private fun openApp(context: Context, txId: String): PendingIntent =
        PendingIntent.getActivity(
            context, requestCode(txId, 8),
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_TX, txId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notificationId(txId: String) = txId.hashCode()

    private fun requestCode(txId: String, slot: Int) = txId.hashCode() * 31 + slot
}
