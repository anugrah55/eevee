package io.github.anugrah55.agent

import org.json.JSONArray
import org.json.JSONObject

/** Where the time went in one run, in milliseconds. Kept with the run history. */
class Timing(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    val started = clock()

    /** End of speech, or the moment a typed task was sent. */
    var asked = started

    /** One model call or one action. */
    data class Entry(val kind: String, val what: String, val at: Long, val ms: Long, val first: Long = -1, val settle: Long = -1)

    val entries = ArrayList<Entry>()
    var firstAction = -1L
        private set
    var total = -1L
        private set
    var calls = 0
        private set

    /** Time the owner spent on a question or a confirmation, which is not the app's to answer for. */
    var waited = 0L

    fun now() = clock() - asked

    fun model(name: String, at: Long, ms: Long, first: Long) { calls++; entries += Entry("model", name, at, ms, first = first) }

    fun action(what: String, at: Long, ms: Long, settle: Long) { entries += Entry("action", what, at, ms, settle = settle) }

    fun touched() { if (firstAction < 0) firstAction = now() }

    fun finish() { total = now() - waited }

    fun json(): JSONObject = JSONObject()
        .put("first", firstAction).put("total", total).put("calls", calls).put("waited", waited)
        .put("entries", JSONArray(entries.map { e ->
            JSONObject().put("kind", e.kind).put("what", e.what).put("at", e.at).put("ms", e.ms)
                .apply { if (e.first >= 0) put("first", e.first); if (e.settle >= 0) put("settle", e.settle) }
        }))
}
