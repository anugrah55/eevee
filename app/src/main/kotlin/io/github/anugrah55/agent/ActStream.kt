package io.github.anugrah55.agent

import org.json.JSONArray
import org.json.JSONObject

/** Pulls each action out of the model's reply the moment its closing brace arrives. */
class ActStream {
    private val text = StringBuilder()
    private var at = 0
    private var start = -1
    private var depth = 0
    private var inString = false
    private var escaped = false

    /** Objects that were complete but were not a known action. */
    var rejected = 0
        private set

    val raw get() = text.toString()

    fun add(piece: String): List<Act> {
        text.append(piece)
        val out = ArrayList<Act>()
        while (at < text.length) {
            val c = text[at]
            when {
                inString -> when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
                c == '"' && depth > 0 -> inString = true
                c == '{' -> { if (depth == 0) start = at; depth++ }
                c == '}' && depth > 0 -> if (--depth == 0) out += read(text.substring(start, at + 1))
            }
            at++
        }
        return out
    }

    private fun read(json: String): List<Act> {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList<Act>().also { rejected++ }
        // Some models wrap the lines in one object however firmly they are asked not to.
        val list = listOf("steps", "actions").firstNotNullOfOrNull { o.opt(it) as? JSONArray }
        if (list != null) return (0 until list.length()).mapNotNull { i -> list.optJSONObject(i)?.let(::one) }
        return listOfNotNull(one(o))
    }

    private fun one(o: JSONObject): Act? = Act.parse(o).also { if (it == null) rejected++ }
}
