package io.github.anugrah55.agent

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The eyes and hands. Android runs it for as long as the user keeps the accessibility switch on. */
class AgentService : AccessibilityService() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val eyes by lazy { Eyes(this) }

    /** When another app last changed something on screen, on the uptime clock. */
    @Volatile var lastEventAt = 0L
        private set

    @Volatile var eventCount = 0L
        private set

    @Volatile var activity = ""
        private set

    private val activityNames = HashMap<String, Boolean>()

    fun look(): LiveScreen = eyes.look(activity)

    override fun onServiceConnected() {
        _live.value = this
        DebugHooks.connected(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        // Our own pill and marks must not look like the app reacting.
        if (pkg == packageName) return
        lastEventAt = SystemClock.uptimeMillis()
        eventCount++
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val name = event.className?.toString().orEmpty()
            if (isActivity(pkg, name)) activity = name
        }
        DebugHooks.screenChanged(this)
    }

    private fun isActivity(pkg: String, name: String): Boolean = activityNames.getOrPut("$pkg/$name") {
        name.isNotEmpty() && runCatching { packageManager.getActivityInfo(ComponentName(pkg, name), 0) }.isSuccess
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        _live.value = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _live.value = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private val _live = MutableStateFlow<AgentService?>(null)

        /** The running service, or null while the accessibility switch is off. */
        val live: StateFlow<AgentService?> = _live.asStateFlow()
    }
}
