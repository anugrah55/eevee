package io.github.anugrah55.agent

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The eyes and hands. Android runs it for as long as the user keeps the accessibility switch on. */
class AgentService : AccessibilityService() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val eyes by lazy { Eyes(this) }
    val hands by lazy { Hands(this) }
    val shortcuts by lazy { Shortcuts(this) }
    private val gadgets by lazy { Gadgets(this) }
    val quota by lazy { Quota({ store.plain("quota") }, { store.putPlain("quota", it) }) }
    val router by lazy { Router({ Catalog.merge(store.secret("providers")) }, quota, ChatClient(), log = DebugHooks::log) }
    val memory by lazy { Memory({ store.secret("tasks") }, { store.putSecret("tasks", it) }, { store.prefs.value.rememberTasks }) }
    val history by lazy { History(store) }
    val session by lazy { Session(this) }
    val voice by lazy { Voice(this) }
    val speaker by lazy { Speaker(this) }
    var overlay: Overlay? = null
        private set

    /** When another app last changed something on screen, on the uptime clock. */
    @Volatile var lastEventAt = 0L
        private set

    @Volatile var eventCount = 0L
        private set

    @Volatile var activity = ""
        private set

    private val activityNames = HashMap<String, Boolean>()

    fun look(): LiveScreen = eyes.look(activity)

    /** False when Android has dropped the connection, which leaves the service running but blind. */
    val connected: Boolean get() = serviceInfo != null

    /** Performs one action. Finishing, asking and highlighting belong to the run, not to the hands. */
    suspend fun perform(act: Act, live: LiveScreen): Outcome = when (act) {
        is Act.Tap -> hands.tap(live, act.id)
        is Act.Torch -> gadgets.torch(act.on)
        is Act.Volume -> gadgets.volume(act.percent)
        is Act.Louder -> gadgets.step(act.up)
        Act.Screenshot -> gadgets.screenshot()
        is Act.Media -> gadgets.media(act.what)
        is Act.Keys -> Outcome(false, "there is no such keypad")
        is Act.TapXY -> hands.tapXY(live, act.x, act.y)
        is Act.LongPress -> hands.longPress(live, act.id)
        is Act.TypeText -> hands.type(live, act.id, act.text)
        is Act.Submit -> hands.submit(live, act.id)
        is Act.SetValue -> hands.setValue(live, act.id, act.percent)
        is Act.Scroll -> hands.scroll(live, act.id, act.dir)
        is Act.Find -> hands.find(live, act.text)
        is Act.Swipe -> hands.swipe(live, act)
        Act.Back -> hands.global(GLOBAL_ACTION_BACK)
        Act.Home -> hands.global(GLOBAL_ACTION_HOME)
        Act.Recents -> hands.global(GLOBAL_ACTION_RECENTS)
        Act.Notifications -> hands.global(GLOBAL_ACTION_NOTIFICATIONS)
        Act.QuickSettings -> hands.global(GLOBAL_ACTION_QUICK_SETTINGS)
        is Act.Wait -> Outcome(true).also { delay(act.ms.toLong()) }
        is Act.OpenApp, is Act.OpenSettings, is Act.SetAlarm, is Act.SetTimer, is Act.Search,
        is Act.WhatsApp, is Act.Dial, is Act.Maps -> shortcuts.run(act)
        is Act.Highlight, is Act.Ask, is Act.Done, is Act.Note, Act.LookCloser -> Outcome(true)
    }

    override fun onServiceConnected() {
        overlay = Overlay(this).also { o ->
            o.show()
            hands.onTouch = o::touched
            hands.clearWay = o::clearWay
        }
        shortcuts.askForContacts = { ContactsActivity.ask(this) }
        speaker.prepare()
        voice.chooseLanguage()
        scope.launch(Dispatchers.Default) { shortcuts.refreshApps() }
        _live.value = this
        DebugHooks.connected(this)
    }

    // ---- starting and stopping

    /** The pill, the tile and the assistant gesture all end up here. */
    fun begin() {
        if (session.running) return session.resume()
        if (store.prefs.value.preferVoice && has(android.Manifest.permission.RECORD_AUDIO)) listen() else session.type()
    }

    /** Waits for the app underneath to be in front again before reading the screen. */
    fun beginSoon() { scope.launch { delay(150); begin() } }

    fun listen() {
        speaker.hush()
        session.listen()
    }

    /** Halts everything: the run, the request in flight, the microphone and the voice. */
    fun stopEverything(from: String) {
        val at = SystemClock.elapsedRealtimeNanos()
        val was = session.stop()
        voice.cancel()
        speaker.hush()
        DebugHooks.log("stop from $from, running=$was, took ${(SystemClock.elapsedRealtimeNanos() - at) / 1000}us")
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        DebugHooks.log("volume key action=${event.action} scan=${event.scanCode} device=${event.deviceId} flags=${event.flags} running=${session.running} swallow=$swallowUp")
        if (event.action == KeyEvent.ACTION_DOWN && (session.running || voice.active)) {
            swallowUp = true
            keepVolume()
            stopEverything("volume down")
            if (!session.running) session.dismissSoon()
            return true
        }
        // The matching release belongs to the same press, so the volume must not move either.
        return swallowUp.also { if (event.action == KeyEvent.ACTION_UP) swallowUp = false }
    }

    private var swallowUp = false

    /** Samsung phones send a second press of their own that no app can hold back, so undo what it did. */
    private fun keepVolume() {
        val audio = getSystemService(android.media.AudioManager::class.java)
        val before = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        scope.launch {
            repeat(4) {
                delay(200)
                if (audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) < before) audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, before, 0)
            }
        }
    }

    /** When a window or dialog last opened. While it slides in, its controls already report where they will end up. */
    var windowAt = 0L
        private set

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        // Our own pill and marks must not look like the app reacting.
        if (pkg == packageName) return
        lastEventAt = SystemClock.uptimeMillis()
        eventCount++
        DebugHooks.event(event)
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            windowAt = lastEventAt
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
        session.stop()
        voice.cancel()
        speaker.close()
        overlay?.close()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private val _live = MutableStateFlow<AgentService?>(null)

        /** The running service, or null while the accessibility switch is off. */
        val live: StateFlow<AgentService?> = _live.asStateFlow()
    }
}
