package io.github.anugrah55.agent

import kotlinx.coroutines.delay

/** What a request needs from a model. */
data class Need(val vision: Boolean = false, val careful: Boolean = false)

class Route(val provider: Provider, val model: Model)

/** Picks the fastest free model that still has room, and moves on when one refuses. */
class Router(
    private val providers: () -> List<Provider>,
    val quota: Quota,
    private val client: ChatClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
) {

    /** Models worth trying, best first. */
    fun routes(need: Need, tokens: Int, inMs: Long = 0): List<Route> {
        val all = providers().filter { it.usable }.flatMap { p -> p.models.filter { !need.vision || it.vision }.map { Route(p, it) } }
        val ordered = if (need.careful) all.sortedByDescending { it.model.careful } else all
        return ordered.filter { quota.canSend(it.provider, it.model, tokens, inMs) }
    }

    val hasKey get() = providers().any { it.usable }

    /** Whether a picture could be sent now. The model that reads pictures may have used up its day. */
    fun canSee() = routes(Need(vision = true), PICTURE_TOKENS + 1500, inMs = 5_000).isNotEmpty()

    /**
     * Streams a reply, trying the next model if one fails before saying anything. Once [onText] has
     * been called the actions may already be running, so a later failure is passed on instead.
     */
    suspend fun ask(ask: Ask, need: Need, onWait: (Int) -> Unit = {}, onText: suspend (String) -> Unit): Reply {
        val tokens = estimate(ask)
        val end = clock() + PATIENCE_MS
        val broken = HashSet<Pair<String, String>>()
        var last: ChatError? = null
        while (true) {
            for (route in routes(need, tokens)) {
                val name = route.provider.id to route.model.id
                if (name in broken) continue
                var spoke = false
                quota.sent(route.provider, route.model, tokens)
                try {
                    val reply = client.stream(route.provider, route.model, ask, onHeaders = { quota.answered(route.provider, route.model, null, it) }) {
                        spoke = true
                        onText(it)
                    }
                    reply.tokens?.let { quota.answered(route.provider, route.model, it) { null } }
                    return reply
                } catch (e: ChatError) {
                    log("${route.model.id} refused: ${e.message}")
                    // A full model is worth another try in a moment. A broken one is not.
                    if (e.rateLimited) quota.refused(route.provider, route.model, e.retryAfter) else broken += name
                    if (spoke) throw e
                    last = e
                }
            }
            // Free limits refill by the second, so a short wait is better than giving up.
            val left = end - clock()
            if (left <= 0 || routes(need, tokens, inMs = left).none { (it.provider.id to it.model.id) !in broken }) break
            onWait(((left + 999) / 1000).toInt())
            delay(500)
        }
        providers().filter { it.usable }.forEach { p -> p.models.forEach { m -> log("${m.id}: ${quota.obstacle(p, m, tokens) ?: "free"}, in 25 s ${quota.obstacle(p, m, tokens, PATIENCE_MS) ?: "free"}") } }
        throw last?.takeIf { !it.rateLimited } ?: ChatError(429, if (hasKey) "Your free limits are used up for now. They refill over time" else "Add a free AI key first")
    }

    suspend fun warm() {
        providers().firstOrNull { it.usable }?.let { client.warm(it) }
    }

    companion object {
        private const val PATIENCE_MS = 25_000L
        private const val PICTURE_TOKENS = 2048

        /** Groq counts the reply allowance up front, so it is part of the estimate. */
        fun estimate(ask: Ask): Int = ((ask.system.length + ask.user.length) / 3.4).toInt() + (if (ask.jpeg != null) PICTURE_TOKENS else 0) + ask.maxTokens
    }
}
