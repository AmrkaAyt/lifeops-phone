package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Why a Telegram call failed. Carries no URL, token, request or response text. */
class TelegramException(val reason: Reason, val retryAfterSeconds: Int = 0) : Exception(reason.name) {
    enum class Reason {
        /** Another getUpdates consumer (the full-node bot) is polling: 409. */
        CONFLICT,
        /** Token not accepted: 401, or 404 for a malformed token. */
        UNAUTHORIZED,
        TOO_MANY_REQUESTS,
        NETWORK,
        REJECTED,
        TOO_LARGE,
    }
}

/**
 * The Telegram Bot API over HttpURLConnection and org.json (no new
 * dependencies). The token is part of every URL, so URLs and exception
 * messages from the platform are never passed on: failures become a
 * [TelegramException] with a reason only.
 */
class TelegramApi(private val token: String) {

    fun getUpdates(offset: Long, timeoutSeconds: Int): List<TgUpdate> {
        val body = JSONObject()
            .put("offset", offset)
            .put("timeout", timeoutSeconds)
            .put("allowed_updates", JSONArray().put("message").put("callback_query"))
        return TelegramJson.updates(call("getUpdates", body, readTimeoutMillis = (timeoutSeconds + 15) * 1000))
    }

    /** Sends [text] (split at Telegram's limit); returns the id of the last part, which holds the buttons. */
    fun sendMessage(chatId: Long, text: String, buttons: List<List<TgButton>>): Long? {
        // Telegram caps a message at 4096 characters.
        val parts = text.chunked(MAX_TEXT)
        var lastId: Long? = null
        parts.forEachIndexed { index, part ->
            val body = JSONObject().put("chat_id", chatId).put("text", part)
            if (index == parts.lastIndex && buttons.isNotEmpty()) body.put("reply_markup", TelegramJson.keyboard(buttons))
            lastId = TelegramJson.messageId(call("sendMessage", body))
        }
        return lastId
    }

    /** Replaces the buttons under a sent message; empty [buttons] removes them. */
    fun editButtons(chatId: Long, messageId: Long, buttons: List<List<TgButton>>) {
        call(
            "editMessageReplyMarkup",
            JSONObject().put("chat_id", chatId).put("message_id", messageId).put("reply_markup", TelegramJson.keyboard(buttons)),
        )
    }

    fun answerCallback(callbackId: String, text: String) {
        call("answerCallbackQuery", JSONObject().put("callback_query_id", callbackId).put("text", text.take(200)))
    }

    fun typing(chatId: Long) {
        runCatching { call("sendChatAction", JSONObject().put("chat_id", chatId).put("action", "typing")) }
    }

    /** Downloads a document into [target] (at most [maxBytes]) and returns its sha256 in hex. */
    fun download(fileId: String, target: File, maxBytes: Long): String {
        val path = JSONObject(call("getFile", JSONObject().put("file_id", fileId)))
            .getJSONObject("result").optString("file_path").ifEmpty { throw TelegramException(TelegramException.Reason.REJECTED) }
        val connection = open("$FILE_BASE$token/$path", readTimeoutMillis = 120_000)
        try {
            val code = connection.responseCode
            if (code != 200) throw failure(code, null)
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) throw TelegramException(TelegramException.Reason.TOO_LARGE)
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        } catch (error: TelegramException) {
            target.delete()
            throw error
        } catch (error: Exception) {
            target.delete()
            throw TelegramException(TelegramException.Reason.NETWORK)
        } finally {
            connection.disconnect()
        }
    }

    private fun call(method: String, body: JSONObject, readTimeoutMillis: Int = 30_000): String {
        val connection = open("$API_BASE$token/$method", readTimeoutMillis)
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw failure(code, text)
            return text
        } catch (error: TelegramException) {
            throw error
        } catch (error: Exception) {
            throw TelegramException(TelegramException.Reason.NETWORK)
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, readTimeoutMillis: Int): HttpURLConnection = try {
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = readTimeoutMillis
        }
    } catch (error: Exception) {
        throw TelegramException(TelegramException.Reason.NETWORK)
    }

    private fun failure(code: Int, body: String?): TelegramException = when (code) {
        409 -> TelegramException(TelegramException.Reason.CONFLICT)
        401, 404 -> TelegramException(TelegramException.Reason.UNAUTHORIZED)
        429 -> TelegramException(
            TelegramException.Reason.TOO_MANY_REQUESTS,
            runCatching { JSONObject(body.orEmpty()).getJSONObject("parameters").getInt("retry_after") }.getOrDefault(5),
        )
        in 500..599 -> TelegramException(TelegramException.Reason.NETWORK)
        else -> TelegramException(TelegramException.Reason.REJECTED)
    }

    companion object {
        private const val API_BASE = "https://api.telegram.org/bot"
        private const val FILE_BASE = "https://api.telegram.org/file/bot"
        private const val MAX_TEXT = 4000
    }
}
