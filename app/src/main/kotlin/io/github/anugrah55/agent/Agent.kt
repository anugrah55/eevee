package io.github.anugrah55.agent

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The phone, as the loop sees it. The real one is [Phone]; tests use a fake. */
interface Device {
    /** Reads the screen and remembers it, so that element numbers mean this reading. */
    fun look(): Screen

    /** Performs one action against the last screen read. */
    suspend fun perform(act: Act): Outcome

    /** A counter of changes on screen, taken before an action and given to [settle] after it. */
    val changes: Long
    suspend fun settle(act: Act, changesBefore: Long)

    /** A numbered picture as base64 JPEG, or null when the screen may not be captured. */
    suspend fun photo(screen: Screen): String?

    /** What the phone knows about itself, such as its battery level. */
    val facts: String get() = ""
}

/** The person holding the phone. */
interface Owner {
    fun working(caption: String, thinking: Boolean)

    /** Shows exactly what is about to happen. Only an explicit yes returns true. */
    suspend fun confirm(gated: Gated): Boolean

    /** A harmless suggestion, such as opening a settings page to point at something. */
    suspend fun offer(text: String, button: String): Boolean

    /** Null when the owner closes the question. */
    suspend fun ask(question: String): String?

    /** The place of the chosen option, or null when the owner closes the question. */
    suspend fun choose(question: String, options: List<String>): Int?

    /** Draws a mark on each control. [text] is what to say about them. */
    suspend fun highlight(marks: List<Pointer>, text: String)
}

/** A control to point at, with a few words about it. */
data class Pointer(val element: Element, val note: String)

/** What was asked and answered just before, so that "turn it on for me" makes sense. */
data class Exchange(val task: String, val answer: String)

/** [pauseMs] is how long to wait before each action, for owners who want to follow along. */
data class AgentSettings(val stepByStep: Boolean = false, val alwaysScreenshot: Boolean = false, val instructions: String = "", val pauseMs: Long = 0)

/** [gated] is true when the run ended at a confirmation the owner turned down. */
data class RunResult(val ok: Boolean, val text: String, val steps: List<Step>, val gated: Boolean = false, val source: String = "model")

class Agent(
    private val device: Device,
    private val owner: Owner,
    private val router: Router,
    private val memory: Memory?,
    private val settings: () -> AgentSettings,
    private val timing: Timing,
    private val log: (String) -> Unit = {},
    private val earlier: Exchange? = null,
) {
    private val inbox = java.util.concurrent.ConcurrentLinkedQueue<String>()
    private val held = MutableStateFlow(false)
    @Volatile private var reader: Job? = null

    /** A new instruction while the task is running. It drops what was planned and takes effect at once. */
    fun tell(text: String) {
        inbox += text
        reader?.cancel()
    }

    /** Freezes the run between two actions while the owner types or uses the phone. */
    fun hold(on: Boolean) { held.value = on }

    private val steps = ArrayList<Step>()
    private val done = ArrayList<Memory.Done>()
    private val seen = HashMap<Pair<Int, Act>, Int>()
    private var careful = false
    private var note = ""
    private var wantsPhoto = false

    /** Everything the owner has said in this run. */
    private var words = ""
    private val strangers = HashSet<String>()

    /** The last thing the owner said yes to, once it has been done. */
    private var granted: Gated? = null

    /** An answer with numbers that were never on the screen is sent back once. */
    private var challenged = false

    /** Set while the owner has only asked something, so nothing may be changed to find the answer. */
    private var onlyAsked = false

    /** The last action, if the phone has seen it take effect. */
    private var confirmed: Act? = null

    /** A task that was changed on the way must not be repeated under its old name. */
    private var steered = false

    private sealed interface Next {
        /** Carry on with the batch. */
        data object Go : Next

        /** Drop the rest of the batch and read the screen again. */
        data object Look : Next

        /** The owner stepped in, so the action was not done and the plan behind it is out of date. */
        data object Changed : Next
        data class End(val result: RunResult) : Next
    }

    suspend fun run(task: String): RunResult {
        onlyAsked = LocalPlanner.asks(task)
        words = listOfNotNull(task, earlier?.task, earlier?.answer).joinToString("\n")
        if (see() == null) return blind()
        val mode = LocalPlanner.mode(task)
        if (mode == Mode.Guide) heading(task)?.let { return it }
        var result = (if (mode == Mode.Act) remembered(task) ?: planned(task) else null) ?: think(task, mode)
        while (inbox.isNotEmpty()) result = think(task, mode)
        timing.finish()
        if (result.ok && mode == Mode.Act && result.source == "model" && steered.not() && !LocalPlanner.leansOnContext(task) && !LocalPlanner.leansOnTime(task) && !LocalPlanner.wantsAnswer(task)) memory?.save(task, done)
        return result
    }

    /** Offers the exact page a question is about, unless it is already open. The model then points at the control. */
    private suspend fun heading(task: String): RunResult? {
        val screen = device.look()
        val page = LocalPlanner.pageFor(task) ?: return null
        // The answer may already be here, in which case leaving would only confuse.
        fun says(word: String) = word.lowercase().let { w -> w in screen.appName.lowercase() || screen.elements.any { w in it.label.lowercase() } }
        if ("launcher" !in screen.pkg && says(page.page) && (page.app.isBlank() || says(page.app))) return null
        return (guide(page, screen, Mode.Guide) as? Next.End)?.result
    }

    /** Waits a moment for the screen to come back. Null means Eevee cannot see, and must not act. */
    private suspend fun see(): Screen? {
        repeat(20) {
            device.look().let { if (!it.isBlind) return it }
            delay(100)
        }
        return null
    }

    private fun blind() = RunResult(false, "I can't see the screen, so I stopped. If this keeps happening, turn Eevee's accessibility access off and on again.", steps)

    // ---- without a model

    /** Repeats a task that worked before. Any mismatch hands over to the model. */
    private suspend fun remembered(task: String): RunResult? {
        if (LocalPlanner.wantsAnswer(task)) return null
        val recipe = memory?.recall(task) ?: return null
        log("replaying ${recipe.moves.size} remembered steps")
        for (move in recipe.moves) {
            var screen = device.look()
            var act = move.bind(screen)
            var tries = 0
            while (act == null && tries++ < 12) {
                delay(120)
                screen = device.look()
                act = move.bind(screen)
            }
            if (act == null) {
                memory.missed(task)
                note = "The screen differs from last time, so carry on from here."
                return null
            }
            when (val next = step(act, screen)) {
                Next.Go -> Unit
                Next.Changed -> return null
                Next.Look -> if (steps.lastOrNull()?.result?.startsWith(FAILED) == true) return null
                is Next.End -> return next.result.copy(source = "memory")
            }
        }
        val screen = device.look()
        if (!recipe.reached(screen)) {
            note = "These steps finished before, but the screen now looks different. Check the result."
            return null
        }
        return RunResult(true, recipe.summary, steps, source = "memory")
    }

    /** Runs what the phone can work out by itself. Null means the model should continue. */
    private suspend fun planned(task: String): RunResult? {
        if (earlier != null && LocalPlanner.leansOnContext(task)) return null
        val plan = LocalPlanner.plan(task) ?: return null
        var last = ""
        for (act in plan.acts) {
            when (val next = step(act, null)) {
                is Next.End -> return next.result.copy(source = "local")
                Next.Changed -> return null
                else -> if (steps.last().result.startsWith(FAILED)) return null else last = steps.last().result
            }
            if (act is Act.WhatsApp) return sendMessage()
            if (!appeared(act)) {
                note = "The phone accepted this, but the screen does not show the result. An offer or a dialog may be covering it. Close that, then check, and repeat the step if needed."
                return null
            }
        }
        if (plan.goals.isNotEmpty()) return reach(plan.goals)
        return if (plan.complete && !last.contains("not confirmed")) RunResult(true, last.sentence(), steps, source = "local") else null
    }

    /** Brings each setting about and checks it on the screen. Null hands over to the model with what is known. */
    private suspend fun reach(goals: List<Goal>): RunResult? {
        val said = ArrayList<String>()
        var page = goals[0].page
        for (goal in goals) {
            if (goal.page != page) {
                page = goal.page
                val open = Act.OpenSettings(page)
                if (step(open, null) != Next.Go || !appeared(open)) return null
            }
            var screen = see() ?: return blind()
            var row = goal.row(screen)
            if (row == null) {
                if (step(Act.Find(goal.name), screen) == Next.Changed) return null
                screen = see() ?: return blind()
                row = goal.row(screen)
            }
            if (row == null) {
                val before = if (said.isEmpty()) "" else said.joinToString(". ") + ". "
                return RunResult(false, "$before“${goal.name}” is not in the list I can read. Android hides some controls from apps like me. Look for it on this page and change it yourself.", steps, source = "local")
            }
            if (!goal.met(row)) {
                if (!row.enabled) { note = "“${goal.name}” is [disabled] on this page. Find out why and tell the owner."; return null }
                val act = if (goal.percent != null) Act.SetValue(row.id, goal.percent) else Act.Tap(row.id)
                when (val next = step(act, screen)) {
                    is Next.End -> return next.result.copy(source = "local")
                    Next.Changed -> return null
                    else -> if (steps.last().result.startsWith(FAILED)) return null
                }
            }
            // A radio such as Wi-Fi takes a moment to follow its switch.
            var now: Element? = null
            for (i in 0 until 15) {
                now = goal.row(device.look())
                if (now != null && goal.met(now)) break
                delay(120)
            }
            if (now == null || !goal.met(now)) { note = "“${goal.name}” was changed, but the screen does not show it yet. Check it."; return null }
            said += if (goal.percent != null) "${goal.name} is at ${now.percent}%" else if (goal.name in setOf("Dark", "Light")) "${goal.name} mode is on" else "${goal.name} is ${if (goal.on == true) "on" else "off"}"
        }
        return RunResult(true, said.joinToString(". ").sentence(), steps, source = "local")
    }

    /** Opening something is not the same as seeing it, because an offer or a dialog can be in the way. */
    private suspend fun appeared(act: Act): Boolean {
        repeat(16) {
            if (shows(act, device.look())) {
                if (act !is Act.Search && act !is Act.OpenApp && act !is Act.Maps) return true
                // Apps like to slide an offer over the page a second after they open.
                delay(LINGER_MS)
                return shows(act, device.look())
            }
            delay(150)
        }
        return false
    }

    /** The chat is open with the message filled in, so only the send button is left. */
    private suspend fun sendMessage(): RunResult? {
        repeat(25) {
            val screen = device.look()
            val send = screen.elements.firstOrNull { it.pkg.startsWith("com.whatsapp") && it.viewId == "send" && it.enabled }
            if (send != null && screen.elements.any { it.editable && it.value.isNotBlank() }) {
                return when (val next = step(Act.Tap(send.id), screen)) {
                    is Next.End -> next.result.copy(source = "local")
                    Next.Changed -> null
                    else -> if (steps.last().result.startsWith(FAILED)) null else RunResult(true, "Sent.", steps, source = "local")
                }
            }
            delay(120)
        }
        return null
    }

    // ---- with a model

    private suspend fun think(first: String, firstMode: Mode): RunResult {
        var task = first
        var mode = firstMode
        var empty = 0
        for (turn in 1..MAX_TURNS) {
            if (steps.size >= MAX_STEPS) break
            val screen = see() ?: return blind()
            while (true) {
                val said = inbox.poll() ?: break
                task += "\nThe owner added while you worked: $said"
                steps += Step("The owner said: $said", "")
                steered = true
                words += "\n$said"
                if (!LocalPlanner.asks(said)) onlyAsked = false
                if (LocalPlanner.mode(said) == Mode.Act) mode = Mode.Act
                seen.clear()
            }
            var jpeg: String? = null
            if (settings().alwaysScreenshot || wantsPhoto || screen.isPoor) {
                // Without a model that can look, carrying on with the list beats giving up.
                jpeg = if (router.canSee()) device.photo(screen) else null
                if (jpeg == null && wantsPhoto) note = "No picture of this screen is available. Use the list."
                wantsPhoto = false
            }
            owner.working(if (mode == Mode.Read) "Reading the screen" else "Thinking", thinking = true)
            val ask = Prompt.build(mode, task, steps, screen, settings().instructions, jpeg, note = note, earlier = earlier, facts = if (onlyAsked) device.facts else "")
            note = ""
            var next: Next = Next.Go
            var acted = 0
            var failure: ChatError? = null
            coroutineScope {
                val acts = Channel<Act>(Channel.UNLIMITED)
                val stream = ActStream()
                val at = timing.now()
                val reading = launch {
                    var firstAt = -1L
                    var counted = false
                    try {
                        val reply = router.ask(ask, Need(vision = jpeg != null, careful = careful), onWait = { owner.working("Free limit reached, waiting ${it}s", thinking = true) }) { piece ->
                            if (firstAt < 0) firstAt = timing.now() - at
                            stream.add(piece).forEach { acts.send(it) }
                        }
                        counted = true
                        timing.model("${reply.provider} ${reply.model}", at, reply.totalMs, reply.firstMs)
                        log("${reply.provider} ${reply.model} first=${reply.firstMs}ms total=${reply.totalMs}ms tokens=${reply.tokens} photo=${jpeg != null}: ${reply.text.replace('\n', ' ')}")
                    } catch (e: ChatError) {
                        failure = e
                    } finally {
                        // The last answer is cut off once it says done, but it was still a request.
                        if (!counted && firstAt >= 0) timing.model("answer cut short", at, timing.now() - at, firstAt)
                        acts.close()
                    }
                }
                reader = reading
                if (inbox.isNotEmpty()) reading.cancel()
                var here: Screen? = screen
                val pointers = ArrayList<Pointer>()
                val batch = ArrayList<Outcome>()
                loop@ for (given in acts) for (act in spelled(given, screen) ?: run {
                    acted++
                    note = "There is no keypad with those keys on this screen."
                    next = Next.Look
                    break@loop
                }) {
                    acted++
                    if (inbox.isNotEmpty()) { next = Next.Changed; break@loop }
                    if (act is Act.Highlight) {
                        // Several marks can belong to one explanation, so they are drawn together at the end.
                        screen.find(act.id)?.let { pointers += Pointer(it, act.note) }
                        continue
                    }
                    if (act is Act.Done) {
                        if (pointers.isEmpty()) next = finish(act, batch, mode)
                        else next = point(pointers, act.summary)
                        break@loop
                    }
                    // Numbers belong to the screen the model saw, so follow each control to where it is now.
                    val now = here ?: device.look()
                    val meant = Names.settle(act, screen) ?: act.takeIf { !strangers.add("$act") }?.let { if (it is Act.Tap) Act.Tap(it.id) else it }
                    if (meant == null) {
                        note = "“${(act as? Act.Tap)?.name ?: (act as? Act.LongPress)?.name}” is not control number ${(act as? Act.Tap)?.id ?: (act as? Act.LongPress)?.id}. Copy the number and the name from the same line of the list."
                        log("$act does not match the list")
                        next = Next.Look
                        break@loop
                    }
                    val moved = follow(meant, screen, now)
                    if (moved == null) { next = Next.Look; break@loop }
                    next = if (mode == Mode.Act) step(moved, now, batch) else guide(moved, now, mode)
                    here = null
                    if (next != Next.Go) break@loop
                }
                if (next == Next.Go && pointers.isNotEmpty() && inbox.isEmpty()) next = point(pointers, "")
                reading.cancelAndJoin()
                reader = null
            }
            if (inbox.isNotEmpty()) continue
            (next as? Next.End)?.let { return it.result }
            failure?.let { if (acted == 0) return RunResult(false, it.message.orEmpty().sentence(), steps) }
            if (acted == 0) {
                if (++empty >= 2) return RunResult(false, "The AI gave no usable answer. Try saying it another way.", steps)
                careful = true
                note = "Your last reply held no valid action. Reply with the JSON actions only."
            }
        }
        return RunResult(false, "This took too many steps, so I stopped. The screen is as I left it.", steps)
    }

    /** A keypad entry becomes one tap for each key, so every one passes the gate by itself. */
    private suspend fun spelled(act: Act, screen: Screen): List<Act>? {
        if (act !is Act.Keys) return listOf(act)
        return if (Gate.handOver(act, screen) != null) listOf(act) else Names.keys(act.text, screen)
    }

    /** A claim to be finished only counts when the phone has seen the last actions take effect. */
    private fun finish(act: Act.Done, batch: List<Outcome>, mode: Mode): Next {
        if (mode == Mode.Act && steps.isNotEmpty() && !challenged) {
            val shown = device.look().elements.joinToString("\n") { "${it.label} ${it.value} ${it.percent ?: ""}" }
            val unseen = Names.unseen(act.summary, shown + words + (if (onlyAsked) device.facts else "") + steps.joinToString { "${it.what} ${it.result}" })
            if (unseen.isNotEmpty()) {
                challenged = true
                log("answer has ${unseen.size} numbers that are not on the screen")
                note = "Your answer says ${unseen.take(3).joinToString()}, which the screen does not show. Look again. Put right what went wrong, or answer with what the screen really shows."
                return Next.Look
            }
        }
        if (mode != Mode.Act || batch.all { it.ok && it.verified }) return Next.End(RunResult(true, act.summary.sentence(), steps))
        note = "Check that the screen really shows the task is finished. If it does, reply with done."
        return Next.Look
    }

    private suspend fun point(pointers: List<Pointer>, summary: String): Next {
        timing.touched()
        val said = summary.ifBlank { if (pointers.size == 1) pointers[0].note else pointers.mapIndexed { i, p -> "${i + 1}. ${p.note.sentence()}" }.joinToString("\n") }
        // The phone knows the state of a switch better than any model describes it.
        val only = pointers.singleOrNull()?.element?.takeIf { it.checkable }
        val told = if (only != null && LocalPlanner.wantedState(words.lines().first()) == only.checked) "“${only.label.substringBefore(" · ")}” is already ${if (only.checked) "on" else "off"}, so there is nothing to change." else said.sentence()
        owner.highlight(pointers, told)
        return Next.End(RunResult(true, told, steps))
    }

    private suspend fun guide(act: Act, screen: Screen, mode: Mode): Next = when {
        act is Act.LookCloser -> Next.Look.also { wantsPhoto = true }
        mode == Mode.Read -> Next.Look.also { note = "Only answer the question. Do not operate the phone." }
        act is Act.Scroll || act is Act.Find -> perform(act, screen).let { Next.Look }
        act is Act.OpenSettings || act is Act.OpenApp -> {
            val what = Prompt.describe(act, screen)
            val from = timing.now()
            val yes = owner.offer("$what to show you?", "Take me there")
            timing.waited += timing.now() - from
            if (yes) perform(act, screen).let { Next.Look } else Next.End(RunResult(false, "Okay, I left everything as it was.", steps))
        }
        else -> Next.Look.also { note = "Do not change anything. Only highlight, offer a page, or explain." }
    }

    // ---- one action

    /** Runs one action, after the gate. Every path to the phone's controls goes through here. */
    private suspend fun step(act: Act, screen: Screen?, batch: MutableList<Outcome>? = null): Next {
        currentCoroutineContext().ensureActive()
        when (act) {
            is Act.Done -> return Next.End(RunResult(true, act.summary.sentence(), steps))
            is Act.Ask -> return question(act.question)
            is Act.Highlight -> return Next.Look
            is Act.Note -> return Next.Go.also { steps += Step("Noted: ${act.text.take(400)}", "") }
            Act.LookCloser -> return Next.Look.also { wantsPhoto = true }
            else -> Unit
        }
        if (held.value) {
            val from = timing.now()
            held.first { !it }
            timing.waited += timing.now() - from
            return Next.Changed
        }
        if (inbox.isNotEmpty()) return Next.Changed
        val here = screen ?: device.look()
        settings().pauseMs.takeIf { it > 0 }?.let { owner.working(Prompt.describe(act, here), thinking = false); delay(it) }
        // A spot on a screen that cannot be seen could be anything.
        if (here.isBlind && (act is Act.TapXY || act is Act.Swipe)) return Next.Look
        // Doing again what the phone has just confirmed means the model did not notice that it is finished.
        if (act == confirmed) return Next.End(RunResult(true, "Done. ${steps.last().what.sentence()}", steps))
        val tries = seen.merge(here.fingerprint to act, 1, Int::plus)!!
        if (tries == 2) { careful = true; note = "You already tried \"${Prompt.describe(act, here)}\" on this same screen. Try something else." }
        if (tries >= 3) return question("I keep trying “${Prompt.describe(act, here)}” and it is not helping. What should I do instead?")

        Gate.handOver(act, here)?.let { return question(it) }
        if (onlyAsked && changesSetting(act, here)) {
            note = "The owner only asked a question, so no switch or slider may be changed. Answer with done from what the screen shows now."
            log("${Prompt.describe(act, here)} was blocked, because the owner only asked a question")
            return Next.Look
        }
        val other = otherSwitch(act, here)
        if (other != null && strangers.add(other)) {
            note = "“$other” is not what the owner asked for, so it was not touched. If the right control is not here, use find, or tell the owner."
            return Next.Look
        }
        val gated = Gate.check(act, here) ?: other?.let { Gated("Change “$it”?", listOf("You asked: ${words.lines().first().take(120)}", "This switch has another name, so please check."), "Change it") }
        var gatedAct = act
        if (gated != null) {
            // The owner has just agreed to exactly this and it was done. Asking again invites sending twice.
            if (gated == granted) return Next.End(RunResult(true, "Done. ${steps.last().what.sentence()}", steps))
            val from = timing.now()
            val yes = owner.confirm(gated)
            timing.waited += timing.now() - from
            if (!yes && inbox.isNotEmpty()) return Next.Changed
            if (!yes) return Next.End(RunResult(false, "Stopped before “${gated.button}”. Nothing was done.", steps, gated = true))
            // The screen may have changed while the question was open. A yes only covers what was shown.
            val after = device.look()
            gatedAct = follow(act, here, after)?.takeIf { other != null || Gate.check(it, after) == gated } ?: return Next.Look.also { note = "The screen changed before it could be confirmed. Look again." }
            if (perform(gatedAct, after, batch).ok) granted = gated
            return Next.Look
        }
        if (settings().stepByStep) {
            val from = timing.now()
            val yes = owner.offer("Next: ${Prompt.describe(act, here)}", "Do it")
            timing.waited += timing.now() - from
            if (!yes) return Next.End(RunResult(false, "Stopped at your request.", steps))
            device.look()
        }
        val outcome = perform(gatedAct, here, batch)
        return if (outcome.ok) Next.Go else Next.Look
    }

    private fun changesSetting(act: Act, screen: Screen): Boolean {
        if (act is Act.SetValue || act is Act.Torch || act is Act.Volume || act is Act.Louder) return true
        val e = (act as? Act.Tap)?.let { screen.find(it.id) } ?: return false
        return e.role in setOf("switch", "checkbox", "radio") || e.checkable && (screen.pkg.endsWith(".settings") || screen.pkg == "com.samsung.android.lool" || screen.pkg == "com.android.systemui")
    }

    /** Names a settings switch that shares no word with anything the owner said. Models reach for a similar one when the right one is missing. */
    private fun otherSwitch(act: Act, screen: Screen): String? {
        val e = (act as? Act.Tap)?.let { screen.find(it.id) } ?: return null
        if (!e.checkable || !(screen.pkg.endsWith(".settings") || screen.pkg == "com.samsung.android.lool")) return null
        return e.label.substringBefore(" · ").takeIf { LocalPlanner.unrelated(it, words) }
    }

    private suspend fun perform(act: Act, screen: Screen, batch: MutableList<Outcome>? = null): Outcome {
        currentCoroutineContext().ensureActive()
        val what = Prompt.describe(act, screen)
        owner.working(what, thinking = false)
        val before = device.changes
        val at = timing.now()
        timing.touched()
        var outcome = device.perform(act)
        outcome.choice?.let { c ->
            val from = timing.now()
            val picked = owner.choose(c.question, c.options)
            timing.waited += timing.now() - from
            if (picked == null) { outcome = Outcome(false, "the owner did not choose. Stop here"); return@let }
            c.pick(picked)
            owner.working(what, thinking = false)
            outcome = device.perform(act)
        }
        val acted = timing.now()
        // These change nothing on the screen, and have already been checked.
        if (act !is Act.Torch && act !is Act.Volume && act !is Act.Louder && act !is Act.Media && act != Act.Screenshot) device.settle(act, before)
        timing.action(what, at, acted - at, timing.now() - acted)
        steps += Step(what, if (outcome.ok) outcome.note else "$FAILED${outcome.note}")
        batch?.add(outcome)
        if (outcome.ok) done += Memory.Done(act, screen) else careful = true
        confirmed = act.takeIf { outcome.ok && outcome.verified }
        log("$what -> ${if (outcome.ok) "ok" else "failed"} ${outcome.note} (${acted - at}ms, settled ${timing.now() - acted}ms)")
        return outcome
    }

    private suspend fun question(text: String): Next {
        val from = timing.now()
        val answer = owner.ask(text)
        timing.waited += timing.now() - from
        if (answer.isNullOrBlank()) return Next.End(RunResult(false, "Stopped while waiting for your answer.", steps))
        steps += Step("Asked the owner: $text", "The owner said: $answer")
        words += "\n$answer"
        seen.clear()
        return Next.Look
    }

    companion object {
        const val MAX_STEPS = 25
        private const val MAX_TURNS = 25
        private const val LINGER_MS = 1100L
        private const val FAILED = "FAILED: "

        private fun String.sentence() = trim().replaceFirstChar(Char::uppercase).let { if (it.isEmpty() || it.last() in ".!?…”\"") it else "$it." }

        /** Whether [screen] is what [act] was meant to bring up. True for actions that report on themselves. */
        fun shows(act: Act, screen: Screen): Boolean {
            fun plain(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
            fun written(q: String) = plain(q).let { want -> screen.elements.any { want in plain(it.label + it.value) } }
            return when (act) {
                is Act.Search -> written(act.query)
                is Act.Maps -> written(act.query)
                is Act.OpenSettings -> "launcher" !in screen.pkg && screen.elements.size > 1
                is Act.OpenApp -> screen.elements.size > 1 && (Match.score(act.name, screen.appName) > 0 || "launcher" !in screen.pkg)
                else -> true
            }
        }

        /** Finds the same control on a newer reading of the screen. Null when it is gone. */
        fun follow(act: Act, from: Screen, to: Screen): Act? {
            fun move(id: Int): Int? {
                val e = from.find(id) ?: return id
                val same = to.elements.filter { it.role == e.role && it.label == e.label && it.viewId == e.viewId && it.pkg == e.pkg }
                return same.minByOrNull { kotlin.math.abs(it.box.centerX - e.box.centerX) + kotlin.math.abs(it.box.centerY - e.box.centerY) }?.id
                    // A slider or field may have changed its own text since.
                    ?: to.elements.singleOrNull { it.role == e.role && it.box == e.box }?.id
            }
            return when (act) {
                is Act.Tap -> move(act.id)?.let { act.copy(id = it) }
                is Act.LongPress -> move(act.id)?.let { act.copy(id = it) }
                is Act.TypeText -> move(act.id)?.let { act.copy(id = it) }
                is Act.Submit -> move(act.id)?.let { act.copy(id = it) }
                is Act.SetValue -> move(act.id)?.let { act.copy(id = it) }
                is Act.Scroll -> act.copy(id = act.id?.let(::move))
                // Positions only make sense on the screen the model saw.
                is Act.TapXY, is Act.Swipe -> act.takeIf { from.fingerprint == to.fingerprint }
                else -> act
            }
        }
    }
}
