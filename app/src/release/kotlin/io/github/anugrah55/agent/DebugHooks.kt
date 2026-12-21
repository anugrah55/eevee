package io.github.anugrah55.agent

/** Release builds log nothing about the screen. */
object DebugHooks {
    fun connected(service: AgentService) = Unit
    fun screenChanged(service: AgentService) = Unit
}
