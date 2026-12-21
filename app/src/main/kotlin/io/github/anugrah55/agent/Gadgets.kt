package io.github.anugrah55.agent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** Things that need no screen: the torch, the volume, a screenshot and the player's buttons. Each is checked afterwards. */
class Gadgets(private val service: AgentService) {
    private val audio get() = service.getSystemService(AudioManager::class.java)
    private val max get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
    private val percent get() = (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / max).roundToInt()

    suspend fun torch(on: Boolean): Outcome {
        val cameras = service.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return Outcome(false, "this phone has no torch")
        var state: Boolean? = null
        val watch = object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { if (cameraId == id) state = enabled }
        }
        cameras.registerTorchCallback(watch, Handler(Looper.getMainLooper()))
        try {
            val sent = runCatching { cameras.setTorchMode(id, on) }
            if (sent.isFailure) return Outcome(false, "the torch is busy, perhaps because the camera is open")
            repeat(20) { if (state == on) return Outcome(true, "the torch is ${if (on) "on" else "off"}", verified = true); delay(50) }
            return Outcome(false, "the torch did not turn ${if (on) "on" else "off"}")
        } finally { cameras.unregisterTorchCallback(watch) }
    }

    suspend fun step(up: Boolean) = volume((percent + if (up) 15 else -15).coerceIn(0, 100))

    suspend fun volume(to: Int): Outcome {
        // One step of the volume is several percent, so the nearest step counts.
        val near = (100f / max).roundToInt()
        fun there() = abs(percent - to) <= near && (to > 0 || percent == 0)
        fun done() = Outcome(true, "the media volume is at $percent%", verified = true)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, (to * max / 100f).roundToInt(), 0)
        repeat(6) { if (there()) return done(); delay(50) }
        // Android 17 ignores this from an app that is not in front, so the phone's own volume panel does it instead.
        val opened = service.shortcuts.start(android.content.Intent(android.provider.Settings.Panel.ACTION_VOLUME), "")
        if (!opened.ok) return Outcome(false, "Android did not let me change the volume")
        for (i in 0 until 25) {
            delay(80)
            val live = service.look()
            val slider = live.screen.elements.firstOrNull { it.role == "slider" && "media" in "${it.label} ${it.viewId}".lowercase() } ?: continue
            service.hands.setValue(live, slider.id, to)
            break
        }
        repeat(8) { if (there()) { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); return done() }; delay(60) }
        return Outcome(false, "the volume is still at $percent%. The volume panel may be open")
    }

    suspend fun screenshot(): Outcome {
        service.overlay?.hideForPhoto(true)
        try {
            delay(120)
            val ok = service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
            delay(900)
            return if (ok) Outcome(true, "screenshot taken", verified = true) else Outcome(false, "Android did not take the screenshot")
        } finally { service.overlay?.hideForPhoto(false) }
    }

    suspend fun media(what: String): Outcome {
        val playing = audio.isMusicActive
        if (what == "pause" && !playing) return Outcome(true, "nothing is playing", verified = true)
        if (what == "play" && playing) return Outcome(true, "it is already playing", verified = true)
        val key = when (what) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY; "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT; else -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) audio.dispatchMediaKeyEvent(KeyEvent(action, key))
        if (what == "next" || what == "previous") return if (playing) Outcome(true, "skipped to the $what track") else Outcome(false, "nothing is playing")
        repeat(20) { delay(100); if (audio.isMusicActive == (what == "play")) return Outcome(true, if (what == "play") "playing" else "paused", verified = true) }
        return Outcome(false, if (what == "play") "no app started playing. Open a music app first" else "it is still playing")
    }
}
