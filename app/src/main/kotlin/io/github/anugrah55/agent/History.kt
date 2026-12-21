package io.github.anugrah55.agent

import org.json.JSONArray
import org.json.JSONObject

/** Finished runs, as text only and encrypted on this phone. */
class History(private val store: Store) {
    data class Item(val at: Long, val task: String, val ok: Boolean, val text: String, val source: String, val steps: List<String>, val timing: JSONObject)

    fun all(): List<Item> = runCatching {
        val rows = JSONArray(store.secret(NAME))
        (0 until rows.length()).map { rows.getJSONObject(it) }.map { o ->
            Item(
                o.getLong("at"), o.getString("task"), o.getBoolean("ok"), o.getString("text"), o.optString("source"),
                o.getJSONArray("steps").let { s -> (0 until s.length()).map(s::getString) }, o.getJSONObject("timing"),
            )
        }
    }.getOrDefault(emptyList())

    fun add(task: String, result: RunResult, timing: Timing) {
        val item = JSONObject().put("at", System.currentTimeMillis()).put("task", task).put("ok", result.ok).put("text", result.text)
            .put("source", result.source).put("timing", timing.json())
            .put("steps", JSONArray(result.steps.map { if (it.result.isBlank()) it.what else "${it.what}: ${it.result}" }))
        val old = runCatching { JSONArray(store.secret(NAME)) }.getOrDefault(JSONArray())
        val rows = JSONArray().put(item)
        for (i in 0 until minOf(old.length(), MAX - 1)) rows.put(old.getJSONObject(i))
        store.putSecret(NAME, rows.toString())
    }

    fun clear() = store.putSecret(NAME, "")

    private companion object { const val NAME = "history"; const val MAX = 50 }
}
