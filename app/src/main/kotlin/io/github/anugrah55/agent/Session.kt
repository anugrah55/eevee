package io.github.anugrah55.agent

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the pill is showing. */
sealed interface Ui {
    data object Idle : Ui
    data object Typing : Ui
    data class Listening(val heard: String = "", val level: Float = 0f) : Ui
    data class Working(val task: String, val caption: String, val thinking: Boolean) : Ui
    data class Confirm(val gated: Gated) : Ui
    data class Offer(val text: String, val button: String) : Ui
    data class Question(val text: String) : Ui
    data class Pick(val text: String, val options: List<String>) : Ui

    /** The owner took over by touching the screen. */
    data object Paused : Ui

    /** The owner is typing a change while the task waits. */
    data object Steering : Ui
    data class Pointing(val spots: List<Spot>, val note: String) : Ui
    data class Result(val ok: Boolean, val text: String, val listening: Boolean = false) : Ui
}

/** A mark on the screen. [box] is null while its control is out of sight. */
data class Spot(val box: Box?, val note: String)

/** One conversation with the owner: takes a task, runs it, and carries every question back and forth. */
class Session(private val service: AgentService) : Owner {
    private val _ui = MutableStateFlow<Ui>(Ui.Idle)
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    private val store = service.store
    private val router get() = service.router
    private var job: Job? = null
    private var task = ""
    private var answer: CompletableDeferred<Any?>? = null

    private var agent: Agent? = null
    private var tracking: Job? = null
    private var last: Exchange? = null
    private var lastAt = 0L

    /** What is being heard while a task runs, or null when nobody is being listened to. */
    private val _hearing = MutableStateFlow<String?>(null)
    val hearing: StateFlow<String?> = _hearing.asStateFlow()

    val running get() = job?.isActive == true

    // ---- stepping in while a task runs

    /** Gives a new instruction to the running task. */
    fun tell(text: String) {
        val said = text.trim()
        if (said.isNotEmpty()) agent?.tell(said)
        resume()
    }

    /** Opens the keyboard for a change, and holds the task until it is sent. */
    fun typeChange() {
        if (!running || _ui.value !is Ui.Working) return
        agent?.hold(true)
        _ui.value = Ui.Steering
    }

    fun speakChange() {
        if (!running) return
        _hearing.value = ""
        service.voice.listen(object : Voice.Listener {
            override fun heard(text: String, level: Float) { _hearing.value = text }
            override fun finished(text: String, quietAt: Long) { _hearing.value = null; if (Yes.isStop(text)) service.stopEverything("voice") else tell(text) }
            override fun failed(message: String) { _hearing.value = null }
        })
    }

    /** The owner touched the screen, so Eevee takes its hands off until told to go on. */
    fun pause() {
        if (!running || _ui.value !is Ui.Working || !store.prefs.value.pauseOnTouch) return
        agent?.hold(true)
        _ui.value = Ui.Paused
        DebugHooks.log("paused by touch")
    }

    fun resume() {
        if (running && (_ui.value is Ui.Paused || _ui.value is Ui.Steering)) _ui.value = Ui.Working(task, "Carrying on", thinking = true)
        agent?.hold(false)
    }

    fun type() { if (!running) _ui.value = Ui.Typing }

    fun dismiss() {
        if (_ui.value is Ui.Steering) return resume()
        if (running) return
        service.voice.cancel()
        tracking?.cancel()
        _ui.value = Ui.Idle
    }

    fun dismissSoon() { if (_ui.value is Ui.Listening) _ui.value = Ui.Idle }

    private var spoken = false

    /** Hears a task and starts it the moment the words are final. */
    /** True while Eevee's own app is in front, where the pill would only cover its buttons. */
    val inOwnApp = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun listen(audio: android.content.Intent.() -> Unit = {}) {
        if (running) return
        _ui.value = Ui.Listening()
        service.scope.launch(Dispatchers.IO) { router.warm() }
        service.voice.listen(object : Voice.Listener {
            private var opened = false
            override fun heard(text: String, level: Float) {
                if (_ui.value !is Ui.Listening) return
                _ui.value = Ui.Listening(text, level)
                // "Open YouTube and …" names its app long before the sentence ends.
                val app = if (opened) null else LocalPlanner.early(text)?.takeIf(service.shortcuts::isApp)
                if (app != null) { opened = true; DebugHooks.log("early start: $app at “$text”"); service.scope.launch(Dispatchers.Default) { service.perform(Act.OpenApp(app), service.look()) } }
            }
            override fun ended(soFar: String, quietAt: Long) { DebugHooks.log("speech ended “$soFar”, quiet for ${SystemClock.uptimeMillis() - quietAt}ms") }
            override fun finished(text: String, quietAt: Long) { DebugHooks.log("heard “$text”, ${SystemClock.uptimeMillis() - quietAt}ms after the last sound"); spoken = true; submit(text, quietAt) }
            override fun failed(message: String) { _ui.value = Ui.Result(false, message) }
        }, audio)
    }

    /** After an answer to a spoken task, listens a little longer for the next one. */
    private fun listenOn() {
        val shown = _ui.value
        if (running || !store.prefs.value.keepListening || (shown !is Ui.Result && shown !is Ui.Pointing)) return
        if (shown is Ui.Result) _ui.value = shown.copy(listening = true)
        service.voice.listen(object : Voice.Listener {
            override fun heard(text: String, level: Float) { if (text.isNotBlank() && !running) _ui.value = Ui.Listening(text, level) }
            override fun finished(text: String, quietAt: Long) { if (Yes.isStop(text)) dismiss() else { spoken = true; submit(text, quietAt) } }
            override fun failed(message: String) { (_ui.value as? Ui.Result)?.let { _ui.value = it.copy(listening = false) } ?: run { if (_ui.value is Ui.Listening) _ui.value = Ui.Idle } }
        })
    }

    /** [askedAt] is when the owner stopped speaking, on the uptime clock. */
    fun submit(text: String, askedAt: Long = SystemClock.uptimeMillis(), owner: Owner = this, onEnd: (RunResult, Timing) -> Unit = { _, _ -> }) {
        val wanted = text.trim()
        if (wanted.isEmpty()) return dismiss()
        stop()
        val aloud = spoken
        spoken = false
        voiceReplies = aloud
        task = wanted
        service.voice.cancel()
        val earlier = last?.takeIf { SystemClock.uptimeMillis() - lastAt < CONTEXT_MS }
        _ui.value = Ui.Working(wanted, "Starting", thinking = true)
        Notices.running(service, wanted)
        job = service.scope.launch {
            val timing = Timing().apply { asked -= SystemClock.uptimeMillis() - askedAt }
            var result = RunResult(false, "Stopped.", emptyList())
            try {
                result = withContext(Dispatchers.Default) {
                    Agent(
                        Phone(service), owner, router, service.memory,
                        { store.prefs.value.let { AgentSettings(it.stepByStep, it.alwaysScreenshot, store.secret(INSTRUCTIONS), it.pace.pauseMs) } },
                        timing, { DebugHooks.log(it) }, earlier,
                    ).also { agent = it }.run(wanted)
                }
                if (_ui.value !is Ui.Pointing) _ui.value = Ui.Result(result.ok, result.text)
                last = Exchange(wanted, result.text)
                lastAt = SystemClock.uptimeMillis()
                if (aloud) service.speaker.say(result.text) { listenOn() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugHooks.log("crashed: $e")
                result = RunResult(false, "Something went wrong inside Eevee, so I stopped.", emptyList())
                _ui.value = Ui.Result(false, result.text)
            } finally {
                timing.finish()
                Notices.finished(service)
                service.history.add(wanted, result, timing)
                onEnd(result, timing)
            }
        }
    }

    /** Ends the run at once. Cancelling cuts the network request and blocks every later action. */
    fun stop(): Boolean {
        val was = running
        answer?.cancel()
        answer = null
        job?.cancel()
        job = null
        agent = null
        tracking?.cancel()
        _hearing.value = null
        if (was) {
            Notices.finished(service)
            _ui.value = Ui.Result(false, "Stopped.")
        }
        return was
    }

    fun answer(value: Any?) { service.voice.cancel(); service.speaker.hush(); answer?.complete(value) }

    /** True when the task was spoken, so questions are read out and may be answered aloud. */
    private var voiceReplies = false

    private fun readOut(words: String, hear: (String) -> Unit) {
        if (!voiceReplies) return
        val asked = answer
        service.speaker.say(words) {
            if (answer !== asked || asked == null) return@say
            service.voice.listen(object : Voice.Listener {
                override fun heard(text: String, level: Float) = Unit
                override fun finished(text: String, quietAt: Long) { if (answer === asked) hear(text) }
                override fun failed(message: String) = Unit
            })
        }
    }

    /** Only a plain yes or no counts. Anything else leaves the buttons to decide. */
    private fun decide(text: String) {
        when (Yes.read(text)) { true -> answer(true); false -> answer(false)
            // "Make it fifteen minutes" is a change of plan: refuse this one and carry on with the change.
            null -> if (text.trim().count { it == ' ' } >= 2 && running) { agent?.tell(text.trim()); answer(false) }
        }
    }

    private suspend fun <T> wait(show: Ui, words: String, hear: (String) -> Unit): T? = withContext(Dispatchers.Main.immediate) {
        val pending = CompletableDeferred<Any?>()
        answer = pending
        _ui.value = show
        readOut(words, hear)
        @Suppress("UNCHECKED_CAST")
        (pending.await() as T?).also { answer = null; _ui.value = Ui.Working(task, "Thinking", thinking = true) }
    }

    override fun working(caption: String, thinking: Boolean) {
        if (running && (_ui.value is Ui.Working || _ui.value is Ui.Idle)) _ui.value = Ui.Working(task, caption, thinking)
    }

    override suspend fun confirm(gated: Gated): Boolean = wait<Boolean>(Ui.Confirm(gated), "${gated.title}. ${gated.details.filter { it.startsWith("Text") }.joinToString(". ")}. Yes or no?", ::decide) == true

    override suspend fun offer(text: String, button: String): Boolean = wait<Boolean>(Ui.Offer(text, button), text, ::decide) == true

    override suspend fun ask(question: String): String? = wait(Ui.Question(question), question) { answer(it) }

    override suspend fun choose(question: String, options: List<String>): Int? = wait(Ui.Pick(question, options), "$question ${options.joinToString(", or ")}?") { heard ->
        options.indices.filter { i -> Match.score(heard, options[i]) > 0 || heard.filter(Char::isDigit).let { it.isNotEmpty() && options[i].endsWith(it) } }.singleOrNull()?.let(::answer)
    }

    override suspend fun highlight(marks: List<Pointer>, text: String) {
        _ui.value = Ui.Pointing(marks.map { Spot(it.element.box, it.note) }, text)
        tracking?.cancel()
        tracking = service.scope.launch(Dispatchers.Default) {
            // Marks stay on their controls while the owner scrolls, and go once a switch has been flipped.
            while (true) {
                delay(350)
                if (_ui.value !is Ui.Pointing) return@launch
                val now = service.look().screen.elements
                val found = marks.map { m -> now.filter { it.role == m.element.role && it.label.substringBefore(" · ") == m.element.label.substringBefore(" · ") && it.viewId == m.element.viewId }.minByOrNull { kotlin.math.abs(it.box.top - m.element.box.top) } }
                val only = marks.singleOrNull()?.element
                if (only != null && only.checkable && found[0]?.checkable == true && found[0]!!.checked != only.checked) {
                    delay(500)
                    _ui.compareAndSet(_ui.value.takeIf { it is Ui.Pointing } ?: return@launch, Ui.Result(true, "That's it. “${only.label.substringBefore(" · ")}” is ${if (only.checked) "off" else "on"} now."))
                    return@launch
                }
                val shown = _ui.value as? Ui.Pointing ?: return@launch
                val moved = shown.copy(spots = shown.spots.mapIndexed { i, s -> s.copy(box = found[i]?.box) })
                if (moved != shown) _ui.compareAndSet(shown, moved)
            }
        }
    }

    companion object {
        const val INSTRUCTIONS = "instructions"
        private const val CONTEXT_MS = 300_000L
    }
}

/** Understands a spoken yes or no, and nothing in between. */
object Yes {
    private val yes = setOf("yes", "yeah", "yep", "yes please", "yes do it", "do it", "go ahead", "confirm", "sure", "ok", "okay", "send it", "yes send it", "haan", "ha", "ji haan")
    private val no = setOf("no", "nope", "no thanks", "don't", "do not", "stop", "cancel", "don't do it", "don't send it", "no don't", "wait", "nahi", "nahin", "mat karo")

    fun isStop(text: String) = text.lowercase().replace(Regex("[.,!?]"), "").trim() in setOf("stop", "stop it", "cancel", "never mind", "nevermind", "bas", "ruko", "that's all", "thats all", "no thanks", "nothing", "thank you", "thanks", "no")

    fun read(text: String): Boolean? = text.lowercase().replace('’', '\'').replace(Regex("[.,!?]"), "").trim().let { if (it in no) false else if (it in yes) true else null }
}
