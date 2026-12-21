package io.github.anugrah55.agent

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Debug builds print the element list to logcat (tag EeveeScreen) whenever the screen settles. */
object DebugHooks {
    /** Turned on around single actions, to see what keeps the screen from settling. */
    @Volatile var watch = false
    fun event(e: android.view.accessibility.AccessibilityEvent) {
        if (watch) Log.i("EeveeEvent", "${android.view.accessibility.AccessibilityEvent.eventTypeToString(e.eventType).removePrefix("TYPE_")} ${e.packageName} ${e.className?.toString()?.substringAfterLast('.')} changes=${e.contentChangeTypes} windows=${e.windowChanges}")
    }
    /** A recording to use in place of the microphone, once. */
    @Volatile var queued: String? = null

    /** Plays the queued recording into the recogniser at the speed it was spoken, so speech can be timed without a voice. */
    fun sound(service: AgentService, intent: android.content.Intent) {
        val file = java.io.File(service.filesDir, queued ?: return)
        queued = null
        val pipe = android.os.ParcelFileDescriptor.createPipe()
        intent.putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
            .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
            .putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
        Thread {
            runCatching {
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    val sound = file.readBytes()
                    var at = 0
                    while (at < sound.size) { val n = minOf(3200, sound.size - at); out.write(sound, at, n); at += n; Thread.sleep(100) }
                    log("recording ended")
                    val silence = ByteArray(3200)
                    repeat(40) { out.write(silence); Thread.sleep(100) }
                }
            }
        }.start()
    }

    fun log(line: String) { Log.i("EeveeRun", line) }
    private var pending: Job? = null
    private var last = 0

    fun connected(service: AgentService) {
        Log.i("Eevee", "service connected")
    }

    fun screenChanged(service: AgentService) {
        pending?.cancel()
        pending = service.scope.launch {
            delay(350)
            dump(service, onlyIfChanged = true)
        }
    }

    fun dump(service: AgentService, onlyIfChanged: Boolean = false) {
        val start = SystemClock.elapsedRealtimeNanos()
        val screen = service.look().screen
        val ms = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
        if (onlyIfChanged && screen.fingerprint == last) return
        last = screen.fingerprint
        Log.i("EeveeScreen", "---- ${screen.elements.size} elements, read in $ms ms")
        screen.describe().lines().forEach { Log.i("EeveeScreen", it) }
    }
}
