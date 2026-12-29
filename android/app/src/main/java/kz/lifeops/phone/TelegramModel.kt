package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject

data class TgDocument(val fileId: String, val fileName: String, val mimeType: String, val size: Long)

data class TgMessage(val chatId: Long, val text: String?, val document: TgDocument?)

/** [messageId] is the message the button sits on, when Telegram gives it. */
data class TgCallback(val id: String, val chatId: Long?, val data: String, val messageId: Long? = null)

data class TgUpdate(val updateId: Long, val message: TgMessage? = null, val callback: TgCallback? = null)

data class TgButton(val text: String, val data: String)

/** What the bot sends back; [BotService] turns these into Telegram calls. */
sealed interface Outgoing {
    data class Text(val chatId: Long, val text: String, val buttons: List<List<TgButton>> = emptyList()) : Outgoing
    data class CallbackAnswer(val callbackId: String, val text: String) : Outgoing
    /** Replaces a sent message's buttons; empty [buttons] removes them. */
    data class EditButtons(val chatId: Long, val messageId: Long, val buttons: List<List<TgButton>>) : Outgoing
}

/** Telegram's JSON, read with org.json only. Unknown update kinds are kept (their offset still counts) with no content. */
object TelegramJson {
    fun updates(body: String): List<TgUpdate> {
        val result = JSONObject(body).optJSONArray("result") ?: JSONArray()
        return (0 until result.length()).map { update(result.getJSONObject(it)) }
    }

    fun update(json: JSONObject): TgUpdate {
        val id = json.getLong("update_id")
        val message = json.optJSONObject("message")?.let { m ->
            val chat = m.optJSONObject("chat")?.optLong("id") ?: return@let null
            val document = m.optJSONObject("document")?.let { d ->
                TgDocument(
                    fileId = d.getString("file_id"),
                    fileName = d.optString("file_name").ifBlank { "statement" },
                    mimeType = d.optString("mime_type"),
                    size = d.optLong("file_size", 0),
                )
            }
            TgMessage(chat, m.optString("text").takeIf { m.has("text") }, document)
        }
        val callback = json.optJSONObject("callback_query")?.let { c ->
            TgCallback(
                id = c.getString("id"),
                chatId = c.optJSONObject("message")?.optJSONObject("chat")?.optLong("id"),
                data = c.optString("data"),
                messageId = c.optJSONObject("message")?.takeIf { it.has("message_id") }?.optLong("message_id"),
            )
        }
        return TgUpdate(id, message, callback)
    }

    fun keyboard(rows: List<List<TgButton>>): JSONObject = JSONObject().put(
        "inline_keyboard",
        JSONArray().apply {
            rows.forEach { row -> put(JSONArray().apply { row.forEach { put(JSONObject().put("text", it.text).put("callback_data", it.data)) } }) }
        },
    )

    /** The message id in a sendMessage answer, if any. */
    fun messageId(body: String): Long? = runCatching {
        JSONObject(body).optJSONObject("result")?.takeIf { it.has("message_id") }?.getLong("message_id")
    }.getOrNull()

    /** The offset to ask for next: one past the highest update handled. */
    fun nextOffset(current: Long, updates: List<TgUpdate>): Long =
        maxOf(current, (updates.maxOfOrNull { it.updateId } ?: (current - 1)) + 1)
}
