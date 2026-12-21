package io.github.anugrah55.agent

import org.json.JSONObject

enum class Dir { Up, Down, Left, Right }

/** Everything the agent can do. The model asks for one of these as a line of JSON. */
sealed interface Act {
    /** [name] is what the model calls the control, and is checked against the number. */
    data class Tap(val id: Int, val name: String = "") : Act
    data class TapXY(val x: Int, val y: Int) : Act
    data class LongPress(val id: Int, val name: String = "") : Act
    data class TypeText(val id: Int, val text: String) : Act
    data class Submit(val id: Int) : Act

    data class Torch(val on: Boolean) : Act

    /** Media volume, 0 to 100. */
    data class Volume(val percent: Int) : Act

    /** Moves the media volume a step of about a sixth, up or down. */
    data class Louder(val up: Boolean) : Act
    data object Screenshot : Act

    /** `play`, `pause`, `next` or `previous`, for whichever app is playing. */
    data class Media(val what: String) : Act

    /** Presses the keys of an on-screen keypad, one tap each. */
    data class Keys(val text: String) : Act
    data class SetValue(val id: Int, val percent: Int) : Act
    data class Scroll(val id: Int?, val dir: Dir) : Act

    /** Scrolls through the list until something with this name shows up. */
    data class Find(val text: String) : Act
    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int) : Act
    data object Back : Act
    data object Home : Act
    data object Recents : Act
    data object Notifications : Act
    data object QuickSettings : Act
    data class OpenApp(val name: String) : Act
    data class OpenSettings(val page: String, val app: String = "") : Act
    data class SetAlarm(val hour: Int, val minute: Int, val day: String = "", val label: String = "") : Act
    data class SetTimer(val seconds: Int, val label: String = "") : Act
    data class Search(val where: String, val query: String) : Act
    data class WhatsApp(val contact: String, val text: String) : Act
    data class Dial(val who: String) : Act
    data class Maps(val query: String) : Act
    data class Wait(val ms: Int) : Act
    data class Highlight(val id: Int, val note: String) : Act
    data class Ask(val question: String) : Act
    data object LookCloser : Act

    /** Keeps a fact for later steps, because each reply only sees the screen in front of it. */
    data class Note(val text: String) : Act
    data class Done(val summary: String) : Act

    /** True for actions that end the run or hand it back to the owner. */
    val isFinal get() = this is Done || this is Ask || this is Highlight

    companion object {
        /** Reads one action, or returns null when the JSON is not a known, complete action. */
        fun parse(json: JSONObject): Act? {
            fun int(vararg names: String): Int? = names.firstNotNullOfOrNull { n ->
                when (val v = json.opt(n)) {
                    is Number -> v.toDouble().toInt()
                    is String -> v.trim().trim('%').toDoubleOrNull()?.toInt()
                    else -> null
                }
            }
            fun str(vararg names: String): String? = names.firstNotNullOfOrNull { n -> (json.opt(n) as? String)?.trim()?.ifEmpty { null } }
            val id = int("id")
            // Some models put the name where the number belongs.
            val label = str("name", "label") ?: str("id")?.takeIf { it.toIntOrNull() == null }
            return when (str("a", "action")?.lowercase()) {
                "tap", "click" -> if (id != null || label != null) Tap(id ?: 0, label.orEmpty()) else xy(int("x"), int("y"))
                "tap_xy" -> xy(int("x"), int("y"))
                "long_press" -> if (id != null || label != null) LongPress(id ?: 0, label.orEmpty()) else null
                "type" -> if (id != null && json.opt("text") is String) TypeText(id, json.getString("text")) else null
                "torch", "flashlight" -> (json.opt("on") as? Boolean)?.let(::Torch)
                "volume" -> int("value", "percent")?.takeIf { it in 0..100 }?.let(::Volume)
                "screenshot" -> Screenshot
                "media" -> str("what", "do")?.lowercase()?.takeIf { it in setOf("play", "pause", "next", "previous") }?.let(::Media)
                "keys", "press" -> str("text", "keys")?.let(::Keys)
                "submit" -> id?.let(::Submit)
                "set", "set_value" -> int("value", "percent").let { v -> if (id != null && v != null && v in 0..100) SetValue(id, v) else null }
                "scroll" -> dir(str("dir", "direction"))?.let { Scroll(id, it) }
                "find" -> str("text", "name")?.let(::Find)
                "swipe" -> {
                    val p = listOf(int("x1"), int("y1"), int("x2"), int("y2"))
                    if (p.all { it != null && it in 0..1000 }) Swipe(p[0]!!, p[1]!!, p[2]!!, p[3]!!) else null
                }
                "back" -> Back
                "home" -> Home
                "recents" -> Recents
                "notifications" -> Notifications
                "quick_settings" -> QuickSettings
                "open_app" -> str("name", "app")?.let(::OpenApp)
                "settings" -> str("page")?.let { OpenSettings(it.lowercase(), str("app").orEmpty()) }
                "alarm" -> int("hour").let { h ->
                    val m = int("minute") ?: 0
                    if (h != null && h in 0..23 && m in 0..59) SetAlarm(h, m, str("day").orEmpty().lowercase(), str("label").orEmpty()) else null
                }
                "timer" -> int("seconds")?.takeIf { it in 1..86_400 }?.let { SetTimer(it, str("label").orEmpty()) }
                "search" -> str("query")?.let { q -> Search(str("where", "in").orEmpty().lowercase().ifEmpty { "web" }, q) }
                "whatsapp" -> str("contact", "to")?.let { c -> str("text", "message")?.let { WhatsApp(c, it) } }
                "dial" -> str("who", "number")?.let(::Dial)
                "maps" -> str("query")?.let(::Maps)
                "wait" -> Wait((int("ms") ?: 800).coerceIn(100, 5000))
                "note" -> str("text", "note")?.let(::Note)
                "highlight" -> id?.let { Highlight(it, str("note", "text").orEmpty()) }
                "ask" -> str("text", "question")?.let(::Ask)
                "look" -> LookCloser
                "done" -> str("text", "summary")?.let(::Done)
                else -> null
            }
        }

        private fun xy(x: Int?, y: Int?) = if (x != null && y != null && x in 0..1000 && y in 0..1000) TapXY(x, y) else null

        private fun dir(s: String?) = Dir.entries.firstOrNull { it.name.equals(s, ignoreCase = true) }
    }
}
