package kz.lifeops.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/** Receives taps on the "на что потрачено?" notification. Not exported. */
class AnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val txId = intent.getStringExtra(Asker.EXTRA_TX) ?: return
        when (intent.action) {
            Asker.ACTION_CATEGORY ->
                Ledger.answer(context, txId, intent.getStringExtra(Asker.EXTRA_CATEGORY), null)
            Asker.ACTION_REPLY -> {
                val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Asker.REPLY_KEY)?.toString()
                if (!reply.isNullOrBlank()) Ledger.answer(context, txId, null, reply)
            }
        }
    }
}
