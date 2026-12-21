package io.github.anugrah55.agent

/** Release builds log nothing about the screen. */
object DebugHooks {
    fun event(e: android.view.accessibility.AccessibilityEvent) = Unit
    fun log(line: String) = Unit
    fun connected(service: AgentService) = Unit
    fun screenChanged(service: AgentService) = Unit
}
