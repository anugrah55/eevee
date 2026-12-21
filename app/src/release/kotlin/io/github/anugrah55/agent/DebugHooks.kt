package io.github.anugrah55.agent

/** Release builds log nothing about the screen. */
object DebugHooks {
    fun log(line: String) = Unit
    fun connected(service: AgentService) = Unit
    fun screenChanged(service: AgentService) = Unit
}
