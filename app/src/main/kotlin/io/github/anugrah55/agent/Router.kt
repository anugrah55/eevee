package io.github.anugrah55.agent

/** What a request needs from a model. */
data class Need(val vision: Boolean = false, val careful: Boolean = false)

class Route(val provider: Provider, val model: Model)

/** Picks the fastest free model that still has room, and moves on when one refuses. */
class Router(private val providers: () -> List<Provider>, val quota: Quota, private val client: ChatClient) {

    /** Models worth trying, best first. */
    fun routes(need: Need, tokens: Int): List<Route> {
        val all = providers().filter { it.usable }.flatMap { p -> p.models.filter { !need.vision || it.vision }.map { Route(p, it) } }
        val ordered = if (need.careful) all.sortedByDescending { it.model.careful } else all
        return ordered.filter { quota.canSend(it.provider, it.model, tokens) }
    }

    val hasKey get() = providers().any { it.usable }
    val hasVision get() = providers().any { p -> p.usable && p.models.any { it.vision } }

    /**
     * Streams a reply, trying the next model if one fails before saying anything. Once [onText] has
     * been called the actions may already be running, so a later failure is passed on instead.
     */
    suspend fun ask(ask: Ask, need: Need, onText: suspend (String) -> Unit): Reply {
        val tokens = estimate(ask)
        val routes = routes(need, tokens)
        if (routes.isEmpty()) throw ChatError(429, if (hasKey) "Your free limits are used up for now. They refill over time" else "Add a free AI key first")
        var last: ChatError? = null
        for (route in routes) {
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
                if (e.rateLimited) quota.refused(route.provider, route.model, e.retryAfter)
                if (spoke) throw e
                last = e
            }
        }
        throw last!!
    }

    suspend fun warm() {
        providers().firstOrNull { it.usable }?.let { client.warm(it) }
    }

    companion object {
        /** Groq counts the reply allowance up front, so it is part of the estimate. */
        fun estimate(ask: Ask): Int = ((ask.system.length + ask.user.length) / 3.4).toInt() + (if (ask.jpeg != null) 2048 else 0) + ask.maxTokens
    }
}
