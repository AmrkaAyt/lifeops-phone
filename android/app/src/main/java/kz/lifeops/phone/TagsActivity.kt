package kz.lifeops.phone

import android.app.Activity
import android.app.AlertDialog
import android.graphics.drawable.ColorDrawable
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * Settings → «Метки» (ticket 11): the tags the phone knows, renamed or
 * retired here, and «Записать метку», which writes a blank tag with a new
 * random id. What the tag is gets asked at its first tap ([TagActivity]).
 */
class TagsActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var content: LinearLayout
    private var writing: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        actionBar?.hide()
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(4), ui.dp(16), ui.dp(24))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(ui.p.bg)
            addView(content)
        }
        if (Build.VERSION.SDK_INT >= 30) {
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                WindowInsets.CONSUMED
            }
        }
        window.setBackgroundDrawable(ColorDrawable(ui.p.bg))
        setContentView(scroll, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        super.onPause()
        stopWriting()
    }

    private fun render() {
        thread {
            val tags = Store.get(this).tags()
            val state = Store.get(this).presenceState()
            runOnUiThread { draw(tags, state) }
        }
    }

    private fun draw(tags: List<NfcTag>, state: PresenceState) {
        content.removeAllViews()
        content.addView(ui.screenTitle("Метки", "NFC-метки дома: места и действия"))
        val adapter = NfcAdapter.getDefaultAdapter(this)
        val status = ui.card()
        status.addView(ui.statusRow(adapter != null && adapter.isEnabled, when {
            adapter == null -> "В телефоне нет NFC"
            adapter.isEnabled -> "NFC включён"
            else -> "NFC выключен: включите в настройках телефона"
        }))
        status.addView(ui.statusRow(Places.hasMotionSensor(this), if (Places.hasMotionSensor(this)) {
            "Замечаю, когда телефон подняли с места"
        } else {
            "Нет датчика движения: место кончается только следующим касанием"
        }))
        status.addView(ui.muted(
            "Метка хранит только случайный номер. Положите телефон на метку места — начнётся пребывание; " +
                "поднимете — оно кончится. Метка в прихожей отмечает уход и возвращение. " +
                "При первом касании новой метки телефон спросит, что это.",
            13f,
        ).apply { setPadding(0, ui.dp(8), 0, ui.dp(8)) })
        status.addView(ui.primaryButton("Записать метку") { startWriting(adapter) })
        content.addView(status)

        content.addView(ui.sectionLabel("Места"))
        content.addView(list(tags.filter { it.kind == TagKind.PLACE }, state, "Пока нет. Запишите метку и коснитесь её."))
        content.addView(ui.sectionLabel("Действия"))
        content.addView(list(tags.filter { it.kind == TagKind.ACTION }, state, "Пока нет."))
    }

    private fun list(tags: List<NfcTag>, state: PresenceState, empty: String) = ui.card().apply {
        if (tags.isEmpty()) addView(ui.text(empty, 14f))
        tags.forEachIndexed { index, tag ->
            if (index > 0) addView(ui.divider())
            val note = when {
                tag.retired -> "списана"
                tag.isEntrance && state.awaySinceMillis != null -> "сейчас не дома"
                state.stayTagId == tag.id -> "телефон здесь"
                tag.role.isEmpty() -> "своё название"
                else -> null
            }
            addView(ui.row(ui.letter(tag.name.take(1).uppercase()), tag.name, note) { edit(tag) })
        }
    }

    /** Rename or retire a tag; stamped now, so it wins on both nodes (ADR-0002). */
    private fun edit(tag: NfcTag) {
        val field = EditText(this).apply {
            setText(tag.name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), 0)
            addView(field)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (tag.kind == TagKind.PLACE) "Место" else "Действие")
            .setView(form)
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
            .setNeutralButton(if (tag.retired) "Вернуть" else "Списать") { _, _ -> save(tag.copy(retired = !tag.retired)) }
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = field.text.toString().trim()
            if (name.isEmpty()) {
                field.error = "Название"
                return@setOnClickListener
            }
            dialog.dismiss()
            if (name != tag.name) save(tag.copy(name = name))
        }
    }

    private fun save(tag: NfcTag) {
        thread {
            Store.get(this).saveTag(tag)
            SyncWorker.kickIfConfigured(this)
            runOnUiThread { render() }
        }
    }

    // --- writing a blank tag ------------------------------------------------

    /** Waits for a tag in reader mode (no other app gets it meanwhile) and writes a new id to it. */
    private fun startWriting(adapter: NfcAdapter?) {
        if (adapter == null || !adapter.isEnabled) {
            Toast.makeText(this, "Включите NFC", Toast.LENGTH_SHORT).show()
            return
        }
        val id = TagUri.newId()
        val flags = NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS
        adapter.enableReaderMode(this, { tag -> onTagToWrite(tag, id) }, flags, null)
        writing = AlertDialog.Builder(this)
            .setTitle("Записать метку")
            .setMessage("Поднесите пустую метку к задней стороне телефона.")
            .setNegativeButton("Отмена") { _, _ -> stopWriting() }
            .setOnCancelListener { stopWriting() }
            .show()
    }

    private fun stopWriting() {
        NfcAdapter.getDefaultAdapter(this)?.let { runCatching { it.disableReaderMode(this) } }
        writing?.dismiss()
        writing = null
    }

    /** On the NFC thread. */
    private fun onTagToWrite(tag: Tag, id: String) {
        val outcome = runCatching { write(tag, TagUri.of(id)) }.getOrElse { "Не записалось: держите метку дольше" }
        runOnUiThread {
            stopWriting()
            Toast.makeText(this, outcome, Toast.LENGTH_LONG).show()
        }
    }

    /** Writes one NDEF URI record. A tag that already holds a LifeOps id is left as it is. */
    private fun write(tag: Tag, uri: String): String {
        val message = NdefMessage(arrayOf(NdefRecord.createUri(uri)))
        Ndef.get(tag)?.let { ndef ->
            ndef.connect()
            try {
                val existing = ndef.cachedNdefMessage?.records?.firstOrNull()?.toUri()?.toString()
                if (TagUri.idFrom(existing) != null) return "Это уже метка LifeOps. Коснитесь её, чтобы задать, что это"
                if (!ndef.isWritable) return "Метка защищена от записи"
                if (ndef.maxSize < message.toByteArray().size) return "Метка слишком маленькая"
                ndef.writeNdefMessage(message)
            } finally {
                runCatching { ndef.close() }
            }
            return "Метка записана. Положите её на место и коснитесь телефоном"
        }
        NdefFormatable.get(tag)?.let { formatable ->
            formatable.connect()
            try {
                formatable.format(message)
            } finally {
                runCatching { formatable.close() }
            }
            return "Метка записана. Положите её на место и коснитесь телефоном"
        }
        return "Эта метка не поддерживает NDEF"
    }
}
