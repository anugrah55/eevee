package io.github.anugrah55.agent

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    data class Pointing(val box: Box, val note: String) : Ui
    data class Result(val ok: Boolean, val text: String) : Ui
}

/** One conversation with the owner: takes a task, runs it, and carries every question back and forth. */
class Session(private val service: AgentService) : Owner {
    private val _ui = MutableStateFlow<Ui>(Ui.Idle)
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    private val store = service.store
    private val router get() = service.router
    private var job: Job? = null
    private var task = ""
    private var answer: CompletableDeferred<Any?>? = null

    val running get() = job?.isActive == true

    fun type() { if (!running) _ui.value = Ui.Typing }

    fun dismiss() { if (!running) _ui.value = Ui.Idle }

    fun dismissSoon() { if (_ui.value is Ui.Listening) _ui.value = Ui.Idle }

    private var spoken = false

    /** Hears a task and starts it the moment the words are final. */
    fun listen() {
        if (running) return
        _ui.value = Ui.Listening()
        service.scope.launch(Dispatchers.IO) { router.warm() }
        service.voice.listen(object : Voice.Listener {
            override fun heard(text: String, level: Float) { if (_ui.value is Ui.Listening) _ui.value = Ui.Listening(text, level) }
            override fun finished(text: String, quietAt: Long) { spoken = true; submit(text, quietAt) }
            override fun failed(message: String) { _ui.value = Ui.Result(false, message) }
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
        _ui.value = Ui.Working(wanted, "Starting", thinking = true)
        Notices.running(service, wanted)
        job = service.scope.launch {
            val timing = Timing().apply { asked -= SystemClock.uptimeMillis() - askedAt }
            var result = RunResult(false, "Stopped.", emptyList())
            try {
                result = withContext(Dispatchers.Default) {
                    Agent(
                        Phone(service), owner, router, service.memory,
                        { store.prefs.value.let { AgentSettings(it.stepByStep, it.alwaysScreenshot, store.secret(INSTRUCTIONS)) } },
                        timing, { DebugHooks.log(it) },
                    ).run(wanted)
                }
                if (_ui.value !is Ui.Pointing) _ui.value = Ui.Result(result.ok, result.text)
                if (aloud) service.speaker.say(result.text)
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
        when (Yes.read(text)) { true -> answer(true); false -> answer(false); null -> Unit }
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
        if (running) _ui.value = Ui.Working(task, caption, thinking)
    }

    override suspend fun confirm(gated: Gated): Boolean = wait<Boolean>(Ui.Confirm(gated), "${gated.title}. ${gated.details.filter { it.startsWith("Text") }.joinToString(". ")}. Yes or no?", ::decide) == true

    override suspend fun offer(text: String, button: String): Boolean = wait<Boolean>(Ui.Offer(text, button), text, ::decide) == true

    override suspend fun ask(question: String): String? = wait(Ui.Question(question), question) { answer(it) }

    override suspend fun choose(question: String, options: List<String>): Int? = wait(Ui.Pick(question, options), "$question ${options.joinToString(", or ")}?") { heard ->
        options.indices.filter { i -> Match.score(heard, options[i]) > 0 || heard.filter(Char::isDigit).let { it.isNotEmpty() && options[i].endsWith(it) } }.singleOrNull()?.let(::answer)
    }

    override suspend fun highlight(element: Element, note: String) { _ui.value = Ui.Pointing(element.box, note) }

    companion object { const val INSTRUCTIONS = "instructions" }
}

/** Understands a spoken yes or no, and nothing in between. */
object Yes {
    private val yes = setOf("yes", "yeah", "yep", "yes please", "yes do it", "do it", "go ahead", "confirm", "sure", "ok", "okay", "send it", "yes send it", "haan", "ha", "ji haan")
    private val no = setOf("no", "nope", "no thanks", "don't", "do not", "stop", "cancel", "don't do it", "don't send it", "no don't", "wait", "nahi", "nahin", "mat karo")

    fun read(text: String): Boolean? = text.lowercase().replace('’', '\'').replace(Regex("[.,!?]"), "").trim().let { if (it in no) false else if (it in yes) true else null }
}
