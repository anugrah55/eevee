package io.github.anugrah55.agent

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

@Composable
fun PageTitle(text: String, onBack: (() -> Unit)? = null) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    if (onBack != null) {
        Text("←", Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Back", onClick = onBack).padding(horizontal = 12.dp, vertical = 8.dp), style = Type.Title, color = MaterialTheme.colorScheme.onBackground)
    }
    Text(text, style = Type.Title, color = MaterialTheme.colorScheme.onBackground)
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false, lines: Int = 1, onGo: (() -> Unit)? = null) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, textStyle = Type.Body, singleLine = lines == 1, minLines = lines, shape = RoundedCornerShape(14.dp),
    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(
        capitalization = if (onGo != null) KeyboardCapitalization.Sentences else KeyboardCapitalization.None,
        keyboardType = if (secret) KeyboardType.Password else KeyboardType.Text, imeAction = if (onGo != null) ImeAction.Go else ImeAction.Default,
    ),
    keyboardActions = KeyboardActions(onGo = { onGo?.invoke() }),
    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Tint.Marigold, unfocusedBorderColor = MaterialTheme.colorScheme.outline, focusedLabelColor = MaterialTheme.colorScheme.onSurface),
)

private val examples = listOf(
    "Set an alarm for 6:30 am tomorrow", "Open YouTube and search for lo-fi study music",
    "Turn on dark mode and set brightness to 40%", "Where do I turn off Instagram notifications?",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomePage(setup: SetupState, go: (Page) -> Unit) {
    val service by AgentService.live.collectAsStateWithLifecycle()
    var task by rememberSaveable { mutableStateOf("") }
    fun start(text: String) { task = ""; service?.session?.submit(text) }
    EyesMark(Mood.Idle, 44.dp, MaterialTheme.colorScheme.onBackground, Tint.Marigold)
    PageTitle("What should I do?")
    if (!setup.ready) {
        Card {
            Body(if (!setup.service) "Eevee's accessibility access is off, so it cannot read or tap yet." else "Add a free AI key so Eevee can think.")
            Action("Finish setup", { go(Page.Setup) })
        }
    }
    Card {
        Field(task, { task = it }, "Type a task", lines = 2, onGo = { if (setup.service) start(task) })
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Action("Start", { start(task) }, Modifier.weight(1f), enabled = setup.service && task.isNotBlank())
            Action("Speak", { service?.listen() }, Modifier.weight(1f), weight = Weight.Quiet, enabled = setup.service)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        examples.forEach {
            Text(
                it, Modifier.clip(RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp)).clickable { task = it }.padding(horizontal = 14.dp, vertical = 12.dp),
                style = Type.Small, color = MaterialTheme.colorScheme.onBackground,
            )
        }
    }
    Card {
        Line("AI providers and keys", onClick = { go(Page.Providers) })
        Line("Standing wishes", "Things Eevee should always know, such as “Mom is saved as Mummy”", onClick = { go(Page.Wishes) })
        Line("Saved tasks", "Repeated without using AI", onClick = { go(Page.Tasks) })
        Line("History", onClick = { go(Page.History) })
        Line("Settings", onClick = { go(Page.Settings) })
        if (!setup.complete) Line("Setup", "Some steps are still open", onClick = { go(Page.Setup) })
    }
    Body("To stop a task, tap Stop on the pill or in the notification, or press volume down.")
}

@Composable
fun ProvidersPage(onChanged: () -> Unit) {
    val context = LocalContext.current
    val store = context.store
    val service by AgentService.live.collectAsStateWithLifecycle()
    var list by remember { mutableStateOf(Catalog.merge(store.secret("providers"))) }
    fun save(p: Provider) {
        list = if (list.any { it.id == p.id }) list.map { if (it.id == p.id) p else it } else list + p
        store.putSecret("providers", Catalog.save(list)); onChanged()
    }
    Body("While a task runs, the visible text of the screen goes to one of these providers, and sometimes a picture of it. That can include private messages. Passwords, card numbers and one-time codes are removed when Eevee recognises them, but it can miss some.")
    list.forEach { p -> ProviderCard(p, service, ::save, onRemove = { list = list.filter { it.id != p.id }; store.putSecret("providers", Catalog.save(list)); onChanged() }) }
    var adding by rememberSaveable { mutableStateOf(false) }
    if (!adding) Action("Add another provider", { adding = true }, weight = Weight.Quiet)
    else Card {
        var name by rememberSaveable { mutableStateOf("") }
        var url by rememberSaveable { mutableStateOf("https://") }
        var model by rememberSaveable { mutableStateOf("") }
        var pictures by rememberSaveable { mutableStateOf(false) }
        Text("Another provider", style = Type.Heading, color = MaterialTheme.colorScheme.onSurface)
        Body("Any service with an OpenAI-compatible chat completions address. Only add one you trust with your screen.")
        Field(name, { name = it }, "Name")
        Field(url, { url = it }, "Address, up to /v1")
        Field(model, { model = it }, "Model")
        Toggle("Model accepts pictures", null, pictures) { pictures = it }
        val valid = name.isNotBlank() && model.isNotBlank() && Regex("""https://[^\s/]+\.[^\s]+""").matches(url.trim())
        Action("Add", { save(Provider("custom-${System.currentTimeMillis()}", name.trim(), url.trim().trimEnd('/'), listOf(Model(model.trim(), vision = pictures)))); adding = false }, enabled = valid)
    }
}

@Composable
private fun ProviderCard(p: Provider, service: AgentService?, save: (Provider) -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val info = Catalog.info[p.id]
    var key by rememberSaveable(p.id) { mutableStateOf("") }
    var status by remember(p.id) { mutableStateOf<String?>(null) }
    var testing by remember(p.id) { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    Card {
        Toggle(p.name + if (p.id == "groq") " (start here)" else "", if (p.key.isBlank()) "No key yet" else "Key saved", p.enabled) { save(p.copy(enabled = it)) }
        info?.let { Body(it.privacy); Body(it.limits) }
        if (p.key.isBlank()) {
            if (info != null) Action("Get a free key", { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.keyPage))) }, weight = Weight.Quiet)
            Field(key, { key = it }, "Paste your ${p.name} key", secret = true)
            Action("Save key", { save(p.copy(key = key.trim(), enabled = true)); key = ""; status = null }, enabled = key.isNotBlank())
        } else {
            val quota = service?.quota
            if (quota != null) {
                Body("${quota.usedToday(p)} requests from this phone in the last 24 hours")
                p.models.forEach { m -> quota.left(p, m)?.let { Body("${m.id.substringAfter('/')}: about $it left, says ${p.name}") } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Action(if (testing) "Testing" else "Test key", {
                    testing = true
                    scope.launch {
                        status = runCatching { ChatClient().stream(p, p.models.first(), Ask("Reply with the word ok.", "Test", maxTokens = 40)) {} }
                            .fold({ "Works. ${it.model} answered in ${it.totalMs} ms." }, { it.message ?: "Failed." })
                        testing = false
                    }
                }, enabled = !testing)
                Action("Remove key", { save(p.copy(key = "")); status = null }, weight = Weight.Danger)
            }
            status?.let { Text(it, style = Type.Body, color = c.onSurface) }
        }
        if (info == null) Action("Remove provider", onRemove, weight = Weight.Danger)
    }
}

@Composable
fun WishesPage() {
    val store = LocalContext.current.store
    var text by rememberSaveable { mutableStateOf(store.secret(Session.INSTRUCTIONS)) }
    var saved by remember { mutableStateOf(true) }
    Body("Eevee reads these with every task it sends to a provider.")
    Card {
        Field(text, { text = it.take(1200); saved = false }, "For example: Use WhatsApp for messages. Mom is saved as Mummy.", lines = 6)
        Action(if (saved) "Saved" else "Save", { store.putSecret(Session.INSTRUCTIONS, text.trim()); saved = true }, enabled = !saved)
    }
    PeopleCard()
}

/** The people chosen when two contacts share a name. */
@Composable
fun PeopleCard() {
    val store = LocalContext.current.store
    var json by remember { mutableStateOf(runCatching { org.json.JSONObject(store.secret(People.PICKS)) }.getOrDefault(org.json.JSONObject())) }
    if (json.length() == 0) return
    Card {
        Text("People you picked", style = Type.Heading, color = MaterialTheme.colorScheme.onSurface)
        json.keys().asSequence().toList().forEach { who ->
            Line(who.replaceFirstChar(Char::uppercase), "Number ending ${json.getString(who).takeLast(2)}") {
                Action("Forget", { json = org.json.JSONObject(json.toString()).apply { remove(who) }; store.putSecret(People.PICKS, json.toString()) }, weight = Weight.Danger)
            }
        }
    }
}

@Composable
fun TasksPage() {
    val service by AgentService.live.collectAsStateWithLifecycle()
    val memory = service?.memory ?: return Body("Turn on Eevee's accessibility access to see saved tasks.")
    var version by remember { mutableIntStateOf(0) }
    val all = remember(version) { memory.all() }
    Body("After a task works, Eevee remembers the steps and repeats them without AI. It still asks before sending, paying or deleting.")
    if (all.isEmpty()) Body("Nothing saved yet.")
    all.forEach { r ->
        Card {
            Line(r.task.replaceFirstChar(Char::uppercase), "${r.moves.size} ${if (r.moves.size == 1) "step" else "steps"}") { Action("Delete", { memory.forget(r.task); version++ }, weight = Weight.Danger) }
        }
    }
    if (all.isNotEmpty()) Action("Delete all", { memory.clear(); version++ }, weight = Weight.Danger)
}

@Composable
fun HistoryPage() {
    val store = LocalContext.current.store
    val history = remember { History(store) }
    var version by remember { mutableIntStateOf(0) }
    val all = remember(version) { history.all() }
    if (all.isEmpty()) return Body("No tasks yet. Finished tasks are listed here as text and stay on this phone.")
    Action("Clear history", { history.clear(); version++ }, weight = Weight.Danger)
    all.forEach { h ->
        var open by remember(h.at) { mutableStateOf(false) }
        Card(Modifier.clickable { open = !open }) {
            Text(h.task, style = Type.Label, color = MaterialTheme.colorScheme.onSurface)
            Body(h.text)
            val t = h.timing
            val how = when (h.source) { "memory" -> "Repeated from memory"; "local" -> "Done without AI"; else -> t.optInt("calls").let { "$it AI ${if (it == 1) "request" else "requests"}" } }
            Text("${DateUtils.getRelativeTimeSpanString(h.at)} · $how · ${"%.1f".format(t.optLong("total") / 1000.0)} s", style = Type.Small, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (open) {
                h.steps.forEach { Text("• $it", style = Type.Small, color = MaterialTheme.colorScheme.onSurface) }
                val rows = t.optJSONArray("entries")
                if (rows != null) for (i in 0 until rows.length()) rows.getJSONObject(i).let { e ->
                    val extra = when { e.has("first") -> ", first word after ${e.getLong("first")} ms"; e.has("settle") -> ", screen settled in ${e.getLong("settle")} ms"; else -> "" }
                    Text("${e.getLong("at")} ms: ${e.getString("what")} took ${e.getLong("ms")} ms$extra", style = Type.Small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
fun SettingsPage(go: (Page) -> Unit) {
    val context = LocalContext.current
    val store = context.store
    val p by store.prefs.collectAsStateWithLifecycle()
    val service by AgentService.live.collectAsStateWithLifecycle()
    Card {
        Toggle("Step by step", "Show each action and wait for your OK before doing it", p.stepByStep) { on -> store.update { it.copy(stepByStep = on) } }
        Text("Speed of actions", style = Type.Label, color = MaterialTheme.colorScheme.onSurface)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pace.entries.reversed().forEach { pace -> Action(pace.name, { store.update { it.copy(pace = pace) } }, Modifier.weight(1f), weight = if (p.pace == pace) Weight.Main else Weight.Quiet, tight = true) }
        }
        Toggle("Pause when I touch the screen", "Eevee waits until you tell it to carry on", p.pauseOnTouch) { on -> store.update { it.copy(pauseOnTouch = on) } }
        Toggle("Always send a picture", "Slower. Otherwise a picture is sent only when the text of the screen is not enough", p.alwaysScreenshot) { on -> store.update { it.copy(alwaysScreenshot = on) } }
        Toggle("Remember finished tasks", "Repeats them without AI", p.rememberTasks) { on -> store.update { it.copy(rememberTasks = on) } }
    }
    Card {
        Toggle("Start by listening", "Off: the pill opens the keyboard", p.preferVoice) { on -> store.update { it.copy(preferVoice = on) } }
        Toggle("Keep listening after a reply", "For a few seconds, so you can ask for the next thing", p.keepListening) { on -> store.update { it.copy(keepListening = on) } }
        Toggle("Read replies aloud", "For tasks you speak", p.speakReplies) { on -> store.update { it.copy(speakReplies = on) } }
        if (service?.voice?.onDevice == true) Body("Your speech is turned into text on this phone.")
        else Toggle("Allow online speech", "This phone has no offline speech. Online speech may send your voice to Google or Samsung", p.allowOnlineSpeech) { on -> store.update { it.copy(allowOnlineSpeech = on) } }
    }
    Card {
        Line("Make Eevee your assistant", "Then the assistant gesture starts it from any app. Choose Eevee under Digital assistant app", onClick = { context.openSettings(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS) })
        if (android.os.Build.VERSION.SDK_INT >= 33) Line("Add a Quick Settings tile", "Starts Eevee from the notification shade", onClick = {
            context.getSystemService(android.app.StatusBarManager::class.java).requestAddTileService(
                android.content.ComponentName(context, StartTile::class.java), context.getString(R.string.app_name),
                android.graphics.drawable.Icon.createWithResource(context, R.drawable.ic_eyes_small), context.mainExecutor,
            ) {}
        })
        Line("Setup", "Access, keys and permissions", onClick = { go(Page.Setup) })
    }
    Text("Eevee ${BuildConfig.VERSION_NAME}", style = Type.Small, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
