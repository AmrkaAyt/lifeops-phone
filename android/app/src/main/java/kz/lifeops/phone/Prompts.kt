package kz.lifeops.phone

import org.json.JSONArray
import org.json.JSONObject

/** A prompt resource: its first line is "version: <id>", the rest is the text. */
data class Prompt(val version: String, val text: String)

/**
 * The model's frame lives in assets/prompts/ as versioned text, not inline
 * strings (D1). Replies record the version that produced them.
 */
object Prompts {
    const val SYSTEM = "prompts/system.md"
    const val REPORT_COMMENT = "prompts/report_comment.md"
    const val TOOLS = "prompts/tools.json"

    private val versionLine = Regex("""^version:\s*(\S+)\s*$""")

    fun parse(raw: String): Prompt {
        val lines = raw.replace("\r\n", "\n").lines()
        val version = lines.firstOrNull()?.let { versionLine.find(it.trim())?.groupValues?.get(1) }
            ?: throw IllegalArgumentException("prompt has no version line")
        return Prompt(version, lines.drop(1).joinToString("\n").trim())
    }

    /** tools.json: {"version": "...", "tools": [...]} in the Messages API tool format. */
    fun tools(raw: String): Pair<String, JSONArray> {
        val json = JSONObject(raw)
        return json.getString("version") to json.getJSONArray("tools")
    }

    fun load(read: (String) -> String): PromptSet {
        val (toolsVersion, tools) = tools(read(TOOLS))
        return PromptSet(parse(read(SYSTEM)), parse(read(REPORT_COMMENT)), tools, toolsVersion)
    }
}
