package io.github.anugrah55.agent

import org.json.JSONObject

/**
 * Keeps count of requests on this phone and remembers what providers last said was left, so a
 * request can be sent elsewhere before a limit is hit.
 */
class Quota(private val load: () -> String, private val save: (String) -> Unit, private val now: () -> Long = System::currentTimeMillis) {
    /** One request, with the tokens it used. */
    private class Use(val at: Long, var tokens: Int)

    /** What a provider reported in its reply headers. Groq refills these steadily, not at midnight. */
    private class Reported(val at: Long, val requests: Double?, val tokens: Double?)

    private val uses = HashMap<String, ArrayList<Use>>()
    private val reported = HashMap<String, Reported>()
    private val blockedUntil = HashMap<String, Long>()

    init {
        runCatching {
            val saved = JSONObject(load())
            for (key in saved.keys()) {
                val row = saved.getJSONArray(key)
                uses[key] = ArrayList((0 until row.length() step 2).map { Use(row.getLong(it), row.getInt(it + 1)) })
            }
        }
    }

    private fun key(p: Provider, m: Model) = "${p.id}|${m.id}"

    /** [inMs] asks about a moment from now, to tell a short wait from a used-up day. */
    @Synchronized fun canSend(p: Provider, m: Model, tokens: Int, inMs: Long = 0): Boolean {
        val t = now() + inMs
        val k = key(p, m)
        if ((blockedUntil[k] ?: 0) > t || (blockedUntil[p.id] ?: 0) > t) return false
        val mine = recent(k, t)
        // What the provider itself says is left beats this phone's own estimate of the last minute.
        val known = reported[k]?.tokens != null && t - reported.getValue(k).at < MINUTE + inMs
        if (!fits(if (known) m.limits.copy(tokensPerMinute = null) else m.limits, mine, tokens, t)) return false
        if (!fits(p.limits, p.models.flatMap { recent(key(p, it), t) }, tokens, t)) return false
        val r = reported[k] ?: return true
        val gone = (t - r.at) / 1000.0
        val requestsLeft = r.requests?.let { it + gone * (m.limits.perDay ?: 0) / 86_400 }
        val tokensLeft = r.tokens?.let { minOf(it + gone * (m.limits.tokensPerMinute ?: 0) / 60, (m.limits.tokensPerMinute ?: Int.MAX_VALUE).toDouble()) }
        return (requestsLeft == null || requestsLeft >= 1) && (tokensLeft == null || tokensLeft >= tokens)
    }

    private fun fits(l: Limits, uses: List<Use>, tokens: Int, t: Long): Boolean {
        val minute = uses.filter { t - it.at < MINUTE }
        return (l.perMinute == null || minute.size < l.perMinute) &&
            (l.perDay == null || uses.size < l.perDay) &&
            (l.tokensPerMinute == null || minute.sumOf { it.tokens } + tokens <= l.tokensPerMinute) &&
            (l.tokensPerDay == null || uses.sumOf { it.tokens } + tokens <= l.tokensPerDay)
    }

    private fun recent(k: String, t: Long): List<Use> = uses[k]?.also { list -> list.removeAll { now() - it.at >= DAY } }?.filter { t - it.at < DAY }.orEmpty()

    /** Counts a request as it leaves. Failed ones count too, because providers count them. */
    @Synchronized fun sent(p: Provider, m: Model, tokens: Int) {
        uses.getOrPut(key(p, m)) { ArrayList() } += Use(now(), tokens)
        persist()
    }

    /** Corrects the estimate and stores what the provider says is left. */
    @Synchronized fun answered(p: Provider, m: Model, tokens: Int?, header: (String) -> String?) {
        val k = key(p, m)
        if (tokens != null) uses[k]?.lastOrNull()?.tokens = tokens
        val requests = header("x-ratelimit-remaining-requests")?.toDoubleOrNull()
        val left = header("x-ratelimit-remaining-tokens")?.toDoubleOrNull()
        if (requests != null || left != null) reported[k] = Reported(now(), requests, left)
        persist()
    }

    /** After a 429: leave this model alone until the provider says so. */
    @Synchronized fun refused(p: Provider, m: Model, retryAfterSeconds: Double?) {
        val wait = ((retryAfterSeconds ?: 30.0) * 1000).toLong().coerceIn(1000, DAY)
        blockedUntil[if (m.limits == Limits()) p.id else key(p, m)] = now() + wait
    }

    /** Requests made from this phone in the last 24 hours. */
    @Synchronized fun usedToday(p: Provider): Int = now().let { t -> p.models.sumOf { recent(key(p, it), t).size } }

    /** What the provider last reported as left, or null when it has not said. */
    @Synchronized fun left(p: Provider, m: Model): Int? = reported[key(p, m)]?.requests?.let { r ->
        val gone = (now() - reported.getValue(key(p, m)).at) / 1000.0
        minOf(r + gone * (m.limits.perDay ?: 0) / 86_400, (m.limits.perDay ?: Int.MAX_VALUE).toDouble()).toInt()
    }

    private fun persist() = save(
        JSONObject().apply { uses.forEach { (k, v) -> put(k, org.json.JSONArray(v.flatMap { listOf(it.at, it.tokens) })) } }.toString(),
    )

    companion object {
        private const val MINUTE = 60_000L
        private const val DAY = 86_400_000L
    }
}
