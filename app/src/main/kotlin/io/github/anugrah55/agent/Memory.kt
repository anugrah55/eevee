package io.github.anugrah55.agent

import org.json.JSONArray
import org.json.JSONObject

/** Remembers how tasks were done, so the next time needs no model at all. */
class Memory(private val load: () -> String, private val write: (String) -> Unit, private val enabled: () -> Boolean = { true }) {

    /** A finished action and the screen it was performed on. */
    data class Done(val act: Act, val screen: Screen)

    /** An action that names its control by id and text, never by position. */
    data class Move(val json: JSONObject, val pkg: String, val role: String, val label: String, val viewId: String) {
        /** The action for the current screen, or null when the control is not there. */
        fun bind(screen: Screen): Act? {
            val act = Act.parse(json) ?: return null
            if (role.isEmpty()) return act
            if (screen.pkg != pkg) return null
            val fits = screen.elements.filter { it.role == role && it.viewId == viewId && it.label.substringBefore(" · ") == label && it.enabled }
            val id = fits.singleOrNull()?.id ?: return null
            return Act.parse(JSONObject(json.toString()).put("id", id))
        }
    }

    data class Recipe(val task: String, val moves: List<Move>, val summary: String, val endPkg: String, val uses: Int = 0, val misses: Int = 0) {
        fun reached(screen: Screen) = endPkg.isEmpty() || screen.pkg == endPkg
    }

    fun all(): List<Recipe> = runCatching {
        val rows = JSONArray(load())
        (0 until rows.length()).map { read(rows.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun recall(task: String): Recipe? = if (enabled()) all().firstOrNull { it.task == key(task) && it.misses < 2 } else null

    fun missed(task: String) = change { list -> list.map { if (it.task == key(task)) it.copy(misses = it.misses + 1) else it } }

    fun forget(task: String) = change { list -> list.filter { it.task != key(task) } }

    fun clear() = write("")

    /** Stores a run when every step can be found again by name. */
    fun save(task: String, done: List<Done>, summary: String = "Done, the same way as last time.") {
        if (!enabled() || done.isEmpty()) return
        val moves = done.filter { it.act !is Act.Wait }.map { move(it) ?: return }
        val recipe = Recipe(key(task), moves, summary, done.last().screen.pkg)
        change { list -> (listOf(recipe) + list.filter { it.task != recipe.task }).take(MAX) }
    }

    private fun move(d: Done): Move? {
        val json = json(d.act) ?: return null
        val id = json.opt("id") as? Int ?: return Move(json, "", "", "", "")
        val e = d.screen.find(id) ?: return null
        if (e.label.isBlank() && e.viewId.isBlank()) return null
        return Move(json, d.screen.pkg, e.role, e.label.substringBefore(" · "), e.viewId)
    }

    private fun change(edit: (List<Recipe>) -> List<Recipe>) = write(
        JSONArray(edit(all()).map { r ->
            JSONObject().put("task", r.task).put("summary", r.summary).put("end", r.endPkg).put("uses", r.uses).put("misses", r.misses)
                .put("moves", JSONArray(r.moves.map { m ->
                    JSONObject().put("act", m.json).put("pkg", m.pkg).put("role", m.role).put("label", m.label).put("view", m.viewId)
                }))
        }).toString(),
    )

    private fun read(o: JSONObject) = Recipe(
        o.getString("task"),
        o.getJSONArray("moves").let { a ->
            (0 until a.length()).map { i -> a.getJSONObject(i).let { Move(it.getJSONObject("act"), it.getString("pkg"), it.getString("role"), it.getString("label"), it.getString("view")) } }
        },
        o.getString("summary"), o.getString("end"), o.optInt("uses"), o.optInt("misses"),
    )

    companion object {
        private const val MAX = 60

        fun key(task: String) = LocalPlanner.tidy(task).lowercase().replace(Regex("""[^\p{L}\p{N}%:.']+"""), " ").trim()

        /** Null for actions that cannot be repeated without looking, such as a tap by position. */
        fun json(act: Act): JSONObject? {
            fun o(name: String) = JSONObject().put("a", name)
            return when (act) {
                is Act.Tap -> o("tap").put("id", act.id)
                is Act.LongPress -> o("long_press").put("id", act.id)
                is Act.TypeText -> o("type").put("id", act.id).put("text", act.text)
                is Act.Submit -> o("submit").put("id", act.id)
                is Act.SetValue -> o("set").put("id", act.id).put("value", act.percent)
                is Act.Scroll -> o("scroll").put("dir", act.dir.name.lowercase())
                Act.Back -> o("back")
                Act.Home -> o("home")
                Act.Recents -> o("recents")
                Act.Notifications -> o("notifications")
                Act.QuickSettings -> o("quick_settings")
                is Act.OpenApp -> o("open_app").put("name", act.name)
                is Act.OpenSettings -> o("settings").put("page", act.page).put("app", act.app)
                is Act.SetTimer -> o("timer").put("seconds", act.seconds).put("label", act.label)
                is Act.Search -> o("search").put("where", act.where).put("query", act.query)
                is Act.Maps -> o("maps").put("query", act.query)
                is Act.WhatsApp -> o("whatsapp").put("contact", act.contact).put("text", act.text)
                is Act.Dial -> o("dial").put("who", act.who)
                else -> null
            }
        }
    }
}
