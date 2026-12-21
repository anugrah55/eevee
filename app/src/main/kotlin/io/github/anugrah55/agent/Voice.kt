package io.github.anugrah55.agent

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/** Listens on the phone itself wherever Android allows it, and says so when it cannot. */
class Voice(private val service: AgentService) {
    /** Times are on the uptime clock. [quietAt] is the last moment the owner was heard speaking. */
    interface Listener {
        fun heard(text: String, level: Float)

        /** The recogniser has decided the owner is done, a little before the final words arrive. */
        fun ended(soFar: String, quietAt: Long) = Unit
        fun finished(text: String, quietAt: Long)
        fun failed(message: String)
    }

    private var recognizer: SpeechRecognizer? = null
    private var language: String? = null
    val active get() = recognizer != null

    /** True when speech never leaves the phone. */
    val onDevice: Boolean get() = SpeechRecognizer.isOnDeviceRecognitionAvailable(service)

    fun listen(listener: Listener, audio: Intent.() -> Unit = {}) {
        val closing = recognizer != null || SystemClock.uptimeMillis() - releasedAt < SETTLE_MS
        cancel()
        val mine = ++turn
        // The recogniser drops a new listener that arrives while the last one is still closing.
        if (closing) service.scope.launch { delay(SETTLE_MS); if (turn == mine) begin(listener, audio, retry = true) } else begin(listener, audio, retry = true)
    }

    private var turn = 0
    private var releasedAt = 0L

    private fun begin(listener: Listener, audio: Intent.() -> Unit, retry: Boolean) {
        val mine = turn
        if (!service.has(Manifest.permission.RECORD_AUDIO)) return listener.failed("Allow the microphone in Eevee to speak tasks.")
        val local = onDevice
        if (!local && !service.store.prefs.value.allowOnlineSpeech) {
            return listener.failed("This phone has no offline speech. Type instead, or allow online speech in Eevee's settings.")
        }
        val r = if (local) SpeechRecognizer.createOnDeviceSpeechRecognizer(service) else SpeechRecognizer.createSpeechRecognizer(service)
        recognizer = r
        var words = ""
        var level = 0f
        var quietAt = SystemClock.uptimeMillis()
        r.setRecognitionListener(object : RecognitionListener {
            private fun live() = recognizer === r
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() { quietAt = SystemClock.uptimeMillis() }
            override fun onRmsChanged(rms: Float) {
                if (!live()) return
                level = ((rms + 2f) / 12f).coerceIn(0f, 1f)
                if (rms > 3f) quietAt = SystemClock.uptimeMillis()
                listener.heard(words, level)
            }
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                if (!live()) return
                listener.ended(words, quietAt)
                // The words are nearly always complete here, while the final result can take seconds more.
                service.scope.launch {
                    delay(FINAL_WAIT_MS)
                    if (!live() || words.isBlank()) return@launch
                    val text = words
                    release()
                    listener.finished(text, quietAt)
                }
            }
            override fun onPartialResults(results: Bundle) {
                val text = results.best()
                if (!live() || text.isBlank()) return
                words = text
                listener.heard(words, level)
            }
            override fun onResults(results: Bundle) {
                if (!live()) return
                val text = results.best().ifBlank { words }
                release()
                if (text.isBlank()) listener.failed("I didn't hear anything.") else listener.finished(text, quietAt)
            }
            override fun onError(error: Int) {
                if (!live()) return
                release()
                DebugHooks.log("speech error $error")
                when {
                    retry && words.isBlank() && error in setOf(SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_SERVER_DISCONNECTED, SpeechRecognizer.ERROR_RECOGNIZER_BUSY) ->
                        service.scope.launch { delay(SETTLE_MS); if (turn == mine) begin(listener, audio, retry = false) }
                    // The words often arrive even when the recogniser gives up at the end.
                    words.isNotBlank() && error in setOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT) -> listener.finished(words, quietAt)
                    error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listener.failed("I didn't hear anything.")
                    error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> listener.failed("Offline speech for your language is not downloaded yet. Get it in your phone's voice input settings.")
                    error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> listener.failed("Allow the microphone in Eevee to speak tasks.")
                    else -> listener.failed("Speech stopped working (error $error). Try again or type.")
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        r.startListening(request().apply { if (local && Build.VERSION.SDK_INT >= 33) putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, hints()) }.apply(audio))
    }

    /** Words this owner is likely to say. They only go to the recogniser on this phone. */
    private fun hints() = ArrayList((COMMON + service.shortcuts.appNames()).distinct().take(120))

    private fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language ?: Locale.getDefault().toLanguageTag())
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 600L)

    private fun Bundle.best() = getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    /** Picks an installed language, preferring the phone's region, for example Indian English. */
    fun chooseLanguage() {
        DebugHooks.log("offline speech available=$onDevice")
        if (!onDevice) return
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(service)
        r.checkRecognitionSupport(request(), service.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) {
                val installed = support.installedOnDeviceLanguages
                val home = Locale.getDefault()
                val region = service.getSystemService(android.telephony.TelephonyManager::class.java).networkCountryIso.uppercase()
                language = installed.firstOrNull { it.equals("${home.language}-$region", true) }
                    ?: installed.firstOrNull { it.equals(home.toLanguageTag(), true) }
                    ?: installed.firstOrNull { it.startsWith(home.language, true) }
                DebugHooks.log("speech languages installed=$installed chosen=$language")
                r.destroy()
            }
            override fun onError(error: Int) { DebugHooks.log("speech support error $error"); r.destroy() }
        })
    }

    fun cancel() { turn++; recognizer?.cancel(); release() }

    private companion object {
        const val FINAL_WAIT_MS = 180L
        const val SETTLE_MS = 300L
        val COMMON = listOf("lo-fi", "lo-fi study music", "WhatsApp", "Mummy", "Papa", "dark mode", "brightness", "Wi-Fi", "Bluetooth", "do not disturb", "screenshot", "hotspot", "alarm", "timer")
    }

    private fun release() { if (recognizer != null) releasedAt = SystemClock.uptimeMillis(); recognizer?.destroy(); recognizer = null }
}

/** Reads replies aloud with a voice that is installed on the phone. */
class Speaker(private val service: AgentService) {
    private var engine: TextToSpeech? = null
    private var ready = false
    private var after: (() -> Unit)? = null

    fun prepare() {
        if (engine != null) return
        engine = TextToSpeech(service) { status ->
            ready = status == TextToSpeech.SUCCESS
            val e = engine ?: return@TextToSpeech
            if (!ready) return@TextToSpeech
            e.language = Locale.getDefault()
            runCatching {
                if (e.voice?.isNetworkConnectionRequired == true) {
                    e.voices.firstOrNull { it.locale.language == Locale.getDefault().language && !it.isNetworkConnectionRequired }?.let { e.voice = it }
                }
            }
            e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) = end()
                @Deprecated("Deprecated in Java") override fun onError(id: String?) = end()
                private fun end() { service.mainExecutor.execute { after?.invoke(); after = null } }
            })
        }
    }

    /** [then] runs once the words have been spoken, or at once when speech is off. */
    fun say(text: String, then: () -> Unit = {}) {
        val e = engine
        if (!service.store.prefs.value.speakReplies || !ready || e == null || text.isBlank()) return then()
        after = then
        e.speak(text.take(600), TextToSpeech.QUEUE_FLUSH, null, "eevee")
    }

    fun hush() { after = null; engine?.stop() }

    fun close() { engine?.shutdown(); engine = null; ready = false }
}
