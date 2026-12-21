package io.github.anugrah55.agent

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The eyes and hands. Android runs it for as long as the user keeps the accessibility switch on. */
class AgentService : AccessibilityService() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val eyes by lazy { Eyes(this) }
    val hands by lazy { Hands(this) }
    val shortcuts by lazy { Shortcuts(this) }

    /** When another app last changed something on screen, on the uptime clock. */
    @Volatile var lastEventAt = 0L
        private set

    @Volatile var eventCount = 0L
        private set

    @Volatile var activity = ""
        private set

    private val activityNames = HashMap<String, Boolean>()

    fun look(): LiveScreen = eyes.look(activity)

    /** Performs one action. Finishing, asking and highlighting belong to the run, not to the hands. */
    suspend fun perform(act: Act, live: LiveScreen): Outcome = when (act) {
        is Act.Tap -> hands.tap(live, act.id)
        is Act.TapXY -> hands.tapXY(live, act.x, act.y)
        is Act.LongPress -> hands.longPress(live, act.id)
        is Act.TypeText -> hands.type(live, act.id, act.text)
        is Act.Submit -> hands.submit(live, act.id)
        is Act.SetValue -> hands.setValue(live, act.id, act.percent)
        is Act.Scroll -> hands.scroll(live, act.id, act.dir)
        is Act.Swipe -> hands.swipe(live, act)
        Act.Back -> hands.global(GLOBAL_ACTION_BACK)
        Act.Home -> hands.global(GLOBAL_ACTION_HOME)
        Act.Recents -> hands.global(GLOBAL_ACTION_RECENTS)
        Act.Notifications -> hands.global(GLOBAL_ACTION_NOTIFICATIONS)
        Act.QuickSettings -> hands.global(GLOBAL_ACTION_QUICK_SETTINGS)
        is Act.Wait -> Outcome(true).also { delay(act.ms.toLong()) }
        is Act.OpenApp, is Act.OpenSettings, is Act.SetAlarm, is Act.SetTimer, is Act.Search,
        is Act.WhatsApp, is Act.Dial, is Act.Maps -> shortcuts.run(act)
        is Act.Highlight, is Act.Ask, is Act.Done, Act.LookCloser -> Outcome(true)
    }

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
