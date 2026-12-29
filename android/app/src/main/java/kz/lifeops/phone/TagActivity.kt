package kz.lifeops.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * Takes a LifeOps NFC tag (ticket 11). The manifest's NDEF filter for the
 * `lifeops` scheme sends every such tag here without a chooser. A known tag
 * is recorded and the screen closes at once; an unknown one asks what it is
 * (a place or an action) and then counts as the first tap. Draws nothing of
 * its own: a translucent window with, at most, a dialog.
 */
class TagActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Shown over the lock screen when Android delivers the tag there
        // (whether One UI reads tags while locked is checked by hand, ticket 12).
        setShowWhenLocked(true)
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        val id = TagUri.idFrom(uriOf(intent))
        if (id == null) {
            finish()
            return
        }
        thread {
            val result = Places.tap(this, id)
            runOnUiThread {
                when (result) {
                    is Places.TapResult.Unknown -> ask(id)
                    is Places.TapResult.Retired -> done("Метка «${result.tag.name}» списана")
                    is Places.TapResult.Recorded -> done(describe(result))
                }
            }
        }
    }

    /** The tag's URI: the intent's data, or the first record of its NDEF message. */
    @Suppress("DEPRECATION")
    private fun uriOf(intent: Intent?): String? {
        intent ?: return null
        intent.data?.toString()?.let { return it }
        val messages = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)
        } else {
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)?.filterIsInstance<NdefMessage>()?.toTypedArray()
        }
        return messages?.firstOrNull()?.records?.firstOrNull()?.toUri()?.toString()
    }

    private fun describe(result: Places.TapResult.Recorded): String {
        val tag = result.tag
        return when {
            tag.isEntrance && result.step.state.awaySinceMillis != null -> "Ушёл из дома"
            tag.isEntrance -> "Дома"
            tag.kind == TagKind.ACTION && result.step.meal -> "${tag.name}: записал. Что ели — можно дописать в «Еде»"
            tag.kind == TagKind.ACTION -> "${tag.name}: записал"
            result.step.records.isEmpty() && result.before.stayTagId == tag.id -> "${tag.name}: уже здесь"
            else -> "${tag.name}: на месте"
        }
    }

    /** The first tap of an unknown tag: what is it? */
    private fun ask(id: String) {
        val choices = TagRoles.PLACES.map { (role, name) -> Triple(TagKind.PLACE, role, name) } +
            Triple(TagKind.PLACE, "", "") +
            TagRoles.ACTIONS.map { (role, name) -> Triple(TagKind.ACTION, role, name) } +
            Triple(TagKind.ACTION, "", "")
        val labels = choices.map { (kind, _, name) ->
            when {
                kind == TagKind.PLACE && name.isEmpty() -> "Место: другое…"
                kind == TagKind.PLACE -> "Место: $name"
                name.isEmpty() -> "Действие: другое…"
                else -> "Действие: $name"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Новая метка. Что это?")
            .setItems(labels.toTypedArray()) { _, which ->
                val (kind, role, name) = choices[which]
                if (name.isEmpty()) askName(id, kind) else save(id, kind, role, name)
            }
            .setNegativeButton("Отмена") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun askName(id: String, kind: TagKind) {
        val field = EditText(this).apply {
            hint = if (kind == TagKind.PLACE) "Например, балкон" else "Например, полил цветы"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (kind == TagKind.PLACE) "Какое место?" else "Какое действие?")
            .setView(field)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim()
            if (name.isEmpty()) {
                field.error = "Название"
                return@setOnClickListener
            }
            dialog.dismiss()
            save(id, kind, "", name)
        }
    }

    /** Keeps what the tag is, then counts this tap as its first. */
    private fun save(id: String, kind: TagKind, role: String, name: String) {
        thread {
            Places.assign(this, id, kind, role, name)
            val result = Places.tap(this, id)
            SyncWorker.kickIfConfigured(this)
            runOnUiThread { done(if (result is Places.TapResult.Recorded) describe(result) else "Метка сохранена") }
        }
    }

    private fun done(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
        finish()
    }
}
