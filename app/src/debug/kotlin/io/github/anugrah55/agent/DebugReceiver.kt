package io.github.anugrah55.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.launch
import org.json.JSONObject

/** In a test run nobody is asked: every confirmation is refused, which is what makes the suite safe. */
private class TestOwner(private val session: Session, private val choice: Int) : Owner {
    val gates = ArrayList<Gated>()
    var question = ""
    var pointed = ""
    override fun working(caption: String, thinking: Boolean) = session.working(caption, thinking)
    override suspend fun confirm(gated: Gated): Boolean { gates += gated; return false }
    override suspend fun offer(text: String, button: String) = true
    override suspend fun ask(question: String): String? { this.question = question; return null }
    override suspend fun choose(question: String, options: List<String>): Int? { this.question = "$question $options"; return choice.coerceIn(options.indices) }
    override suspend fun highlight(marks: List<Pointer>, text: String) {
        pointed = marks.joinToString("; ") { (e, _) -> "${e.role} \"${e.label}\" ${if (e.checkable) (if (e.checked) "on" else "off") else ""}" }
        session.highlight(marks, text)
    }
}

private fun run(service: AgentService, intent: Intent) {
    val task = intent.getStringExtra("task").orEmpty()
    if (intent.getBooleanExtra("fresh", false)) service.memory.forget(task)
    // With real=true the pill asks as usual, for checking the confirmation card by hand.
    val real = intent.getBooleanExtra("real", false)
    val owner = TestOwner(service.session, intent.getIntExtra("pick", 0))
    service.session.submit(task, owner = if (real) service.session else owner) { result, timing ->
        val end = service.look().screen
        Log.i("EeveeEval", JSONObject().put("task", task).put("ok", result.ok).put("gated", result.gated).put("text", result.text).put("source", result.source)
            .put("steps", org.json.JSONArray(result.steps.map { "${it.what} -> ${it.result}" })).put("question", owner.question).put("pointed", owner.pointed)
            .put("gate", owner.gates.joinToString { "${it.title} | ${it.details.joinToString("; ")}" })
            .put("first", timing.firstAction).put("total", timing.total).put("calls", timing.calls).put("app", end.pkg)
            .put("models", org.json.JSONArray(timing.entries.filter { it.kind == "model" }.map { "${it.what} ${it.first}/${it.ms}ms" })).toString())
    }
}

/** adb entry points for trying single actions. See tools/act.sh. */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val service = AgentService.live.value ?: return Unit.also { Log.e("EeveeAct", "service is off") }
        when (intent.action) {
            "eevee.LOOK" -> DebugHooks.dump(service)
            "eevee.CACHE" -> {
                val before = service.windows.size
                val root = service.rootInActiveWindow?.packageName
                val cleared = if (android.os.Build.VERSION.SDK_INT >= 33) service.clearCache() else false
                Log.i("EeveeAct", "windows=$before root=$root cleared=$cleared after=${service.windows.size} root=${service.rootInActiveWindow?.packageName} events=${service.eventCount}")
            }
            "eevee.RAW" -> service.windows.forEach { w ->
                fun walk(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
                    val r = android.graphics.Rect().also(n::getBoundsInScreen)
                    Log.i("EeveeRaw", "  ".repeat(depth) + "${n.className?.toString()?.substringAfterLast('.')} t='${n.text?.take(40) ?: ""}' d='${n.contentDescription?.take(40) ?: ""}' id=${n.viewIdResourceName?.substringAfterLast('/')} $r vis=${n.isVisibleToUser} click=${n.isClickable} check=${n.isCheckable} scroll=${n.isScrollable} imp=${n.isImportantForAccessibility}")
                    for (i in 0 until n.childCount) {
                        val c = n.getChild(i)
                        if (c == null) Log.i("EeveeRaw", "  ".repeat(depth + 1) + "NULL child $i of ${n.childCount}, again=${n.getChild(i) != null}, plain=${n.getChild(i, 0) != null}, refreshed=${n.refresh()} -> ${n.childCount} ${n.getChild(i) != null}")
                        else walk(c, depth + 1)
                    }
                }
                Log.i("EeveeRaw", "== window type=${w.type} layer=${w.layer} active=${w.isActive} title=${w.title}")
                w.root?.takeIf { it.packageName != service.packageName }?.let { walk(it, 0) }
            }
            // Keys arrive through adb so they never need typing on the test phone.
            "eevee.KEY" -> {
                val id = intent.getStringExtra("provider").orEmpty()
                val list = Catalog.merge(service.store.secret("providers")).map { if (it.id == id) it.copy(key = intent.getStringExtra("key").orEmpty(), enabled = true) else it }
                service.store.putSecret("providers", Catalog.save(list))
                Log.i("EeveeAct", "key for $id saved, usable=${list.filter { it.usable }.map { it.id }}")
            }
            "eevee.RUN" -> run(service, intent)
            // Plays a recording into the recogniser at the speed it was spoken, so speech can be timed without a voice.
            "eevee.SAY" -> {
                val file = java.io.File(service.filesDir, "say.pcm")
                val pipe = android.os.ParcelFileDescriptor.createPipe()
                service.session.listen {
                    putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                    putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
                }
                Thread {
                    runCatching {
                        android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                            val sound = file.readBytes()
                            var at = 0
                            while (at < sound.size) { val n = minOf(3200, sound.size - at); out.write(sound, at, n); at += n; Thread.sleep(100) }
                            Log.i("EeveeRun", "recording ended")
                            val silence = ByteArray(3200)
                            repeat(40) { out.write(silence); Thread.sleep(100) }
                        }
                    }
                }.start()
            }
            "eevee.UI" -> when (intent.getStringExtra("do")) {
                "begin" -> service.begin()
                "type" -> service.session.type()
                "stop" -> service.stopEverything("adb")
                "yes" -> service.session.answer(true)
                "no" -> service.session.answer(false)
                "pictures" -> service.store.update { it.copy(alwaysScreenshot = intent.getBooleanExtra("on", false)) }
                "limits" -> Catalog.merge(service.store.secret("providers")).filter { it.usable }.forEach { p ->
                    p.models.forEach { m -> Log.i("EeveeAct", "${m.id}: ${service.quota.left(p, m)} requests left, can send now=${service.quota.canSend(p, m, 1500)}") }
                    Log.i("EeveeAct", "${p.name}: ${service.quota.usedToday(p)} used in 24 h")
                }
                "pick" -> service.session.answer(intent.getIntExtra("i", 0))
                "forget_people" -> { service.store.putSecret(People.PICKS, ""); service.store.putSecret(People.NO_WHATSAPP, "") }
                "state" -> Log.i("EeveeAct", "ui=${service.session.ui.value::class.simpleName} running=${service.session.running}")
                "tell" -> service.session.tell(intent.getStringExtra("text").orEmpty())
                "pause" -> service.session.pause()
                "resume" -> service.session.resume()
                "dismiss" -> service.session.dismiss()
                "forget" -> service.memory.clear()
                "quiet" -> { service.speaker.hush(); service.store.update { it.copy(speakReplies = !intent.getBooleanExtra("on", true)) } }
                "photo" -> service.store.update { it.copy(alwaysScreenshot = intent.getBooleanExtra("on", false)) }
            }
            "eevee.ACT" -> service.scope.launch {
                val act = runCatching { Act.parse(JSONObject(intent.getStringExtra("json").orEmpty())) }.getOrNull()
                if (act == null) return@launch Unit.also { Log.e("EeveeAct", "cannot read ${intent.getStringExtra("json")}") }
                val live = service.look()
                val events = service.eventCount
                val start = SystemClock.elapsedRealtime()
                DebugHooks.watch = true
                val outcome = service.perform(act, live)
                val acted = SystemClock.elapsedRealtime()
                val end = Settle.after(service, act, events, live.screen.fingerprint)
                val settled = SystemClock.elapsedRealtime()
                DebugHooks.watch = false
                Log.i("EeveeAct", "$act -> ok=${outcome.ok} verified=${outcome.verified} note='${outcome.note}' act=${acted - start}ms settle=${settled - acted}ms -> ${end.screen.elements.size} elements, ${end.screen.elements.take(4).map { it.label }}")
            }
        }
    }
}
