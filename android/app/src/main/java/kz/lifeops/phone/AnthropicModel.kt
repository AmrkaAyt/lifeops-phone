package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Anthropic Messages API over HTTPS, with no SDK (no new dependencies).
 * The model id lives in [MODEL] only (D1): moving to Sonnet is one line.
 *
 * The key is sent only in the x-api-key header. Nothing here logs, and
 * errors carry a reason, never the request, the response or the key.
 */
class AnthropicModel(private val apiKey: String, private val endpoint: String = ENDPOINT) : Model {

    override fun send(request: ModelRequest): ModelResponse {
        val body = JSONObject()
            .put("model", MODEL)
            .put("max_tokens", request.maxTokens)
            // Static frame first and cached; the per-request date and categories after it.
            .put("system", JSONArray()
                .put(JSONObject().put("type", "text").put("text", request.system).put("cache_control", JSONObject().put("type", "ephemeral")))
                .put(JSONObject().put("type", "text").put("text", request.context)))
            .put("messages", request.messages)
            // Short factual answers over tool data: low effort is enough and cheapest.
            .put("output_config", JSONObject().put("effort", "low"))
        if (request.tools.length() > 0) body.put("tools", request.tools)

        val connection = try {
            URL(endpoint).openConnection() as HttpURLConnection
        } catch (error: Exception) {
            throw ModelException(ModelException.Reason.NETWORK)
        }
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 90_000
            connection.doOutput = true
            connection.setRequestProperty("content-type", "application/json")
            connection.setRequestProperty("x-api-key", apiKey)
            connection.setRequestProperty("anthropic-version", API_VERSION)
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.errorStream?.close()
                throw ModelException(
                    when (code) {
                        401, 403 -> ModelException.Reason.KEY_REJECTED
                        400, 404, 413, 422 -> ModelException.Reason.BAD_REQUEST
                        else -> ModelException.Reason.UNAVAILABLE // 429, 500, 529
                    }
                )
            }
            val json = JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
            return ModelResponse(json.optString("stop_reason"), json.optJSONArray("content") ?: JSONArray())
        } catch (error: ModelException) {
            throw error
        } catch (error: Exception) {
            throw ModelException(ModelException.Reason.NETWORK)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        /** D1: Claude Haiku 5.5 with prepared templates. */
        const val MODEL = "claude-haiku-5-5"
        const val API_VERSION = "2026-10-21"
        const val ENDPOINT = "https://api.anthropic.com/v1/messages"
    }
}
