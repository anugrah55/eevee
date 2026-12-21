package io.github.anugrah55.agent

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How long to wait before each action, so that the owner can follow along. */
enum class Pace(val pauseMs: Long) { Fast(0), Balanced(350), Deliberate(1200) }

/** The user's switches. */
data class Prefs(
    val stepByStep: Boolean = false,
    val alwaysScreenshot: Boolean = false,
    val speakReplies: Boolean = true,
    val preferVoice: Boolean = true,
    val allowOnlineSpeech: Boolean = false,
    val rememberTasks: Boolean = true,
    val setupDone: Boolean = false,
    val pace: Pace = Pace.Fast,
    val pauseOnTouch: Boolean = true,
    val keepListening: Boolean = true,
)

/** Settings and private data, kept only on this phone. Private text is encrypted. */
class Store(context: Context) {
    private val disk = context.getSharedPreferences("eevee", Context.MODE_PRIVATE)
    private val _prefs = MutableStateFlow(read())
    val prefs: StateFlow<Prefs> = _prefs.asStateFlow()

    fun update(change: (Prefs) -> Prefs) {
        val p = change(_prefs.value)
        _prefs.value = p
        disk.edit()
            .putBoolean("stepByStep", p.stepByStep)
            .putBoolean("alwaysScreenshot", p.alwaysScreenshot)
            .putBoolean("speakReplies", p.speakReplies)
            .putBoolean("preferVoice", p.preferVoice)
            .putBoolean("allowOnlineSpeech", p.allowOnlineSpeech)
            .putBoolean("rememberTasks", p.rememberTasks)
            .putBoolean("setupDone", p.setupDone)
            .putString("pace", p.pace.name)
            .putBoolean("pauseOnTouch", p.pauseOnTouch)
            .putBoolean("keepListening", p.keepListening)
            .apply()
    }

    private fun read(): Prefs {
        val d = Prefs()
        return Prefs(
            stepByStep = disk.getBoolean("stepByStep", d.stepByStep),
            alwaysScreenshot = disk.getBoolean("alwaysScreenshot", d.alwaysScreenshot),
            speakReplies = disk.getBoolean("speakReplies", d.speakReplies),
            preferVoice = disk.getBoolean("preferVoice", d.preferVoice),
            allowOnlineSpeech = disk.getBoolean("allowOnlineSpeech", d.allowOnlineSpeech),
            rememberTasks = disk.getBoolean("rememberTasks", d.rememberTasks),
            setupDone = disk.getBoolean("setupDone", d.setupDone),
            pace = Pace.entries.firstOrNull { it.name == disk.getString("pace", "") } ?: d.pace,
            pauseOnTouch = disk.getBoolean("pauseOnTouch", d.pauseOnTouch),
            keepListening = disk.getBoolean("keepListening", d.keepListening),
        )
    }

    fun secret(name: String): String = disk.getString("s.$name", null)?.let(Vault::open).orEmpty()

    fun putSecret(name: String, value: String) {
        disk.edit().apply { if (value.isEmpty()) remove("s.$name") else putString("s.$name", Vault.seal(value)) }.apply()
    }

    fun plain(name: String): String = disk.getString("p.$name", "").orEmpty()

    fun putPlain(name: String, value: String) = disk.edit().putString("p.$name", value).apply()
}
