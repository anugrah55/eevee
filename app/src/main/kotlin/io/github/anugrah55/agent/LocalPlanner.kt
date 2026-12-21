package io.github.anugrah55.agent

import java.time.LocalTime

/**
 * A plan made on the phone in under a millisecond. When [complete] is false it is only a head
 * start: the first move happens at once and the model takes over from the screen it leads to.
 */
data class Plan(val acts: List<Act>, val complete: Boolean, val goals: List<Goal> = emptyList())

/** One setting to bring about: a switch to be on or off, or a slider to be at a percentage. */
data class Goal(val page: String, val name: String, val on: Boolean? = null, val percent: Int? = null) {
    /** The row that carries this setting, by its exact name. */
    fun row(screen: Screen): Element? = screen.elements.filter { e ->
        val name = Match.fold(e.label.substringBefore(" · "))
        (if (percent != null) e.percent != null && e.role == "slider" else e.checkable) && name == Match.fold(this.name)
    }.minByOrNull { if (it.role == "switch") 1 else 0 }

    fun met(e: Element) = if (percent != null) e.percent != null && kotlin.math.abs(e.percent - percent) <= 1 else e.checked == on
}

enum class Mode { Act, Guide, Read }

object LocalPlanner {
    private val polite = Regex("""^(?:hey |hi |ok |okay )?(?:eevee[, ]+)?(?:please |can you |could you |would you |will you |i want to |i need to |just |go ahead and )*|(?: please| for me| thanks| thank you|[.!?])+$""", RegexOption.IGNORE_CASE)

    fun tidy(task: String): String {
        var t = task.trim().replace('’', '\'').replace(Regex("""\s+"""), " ")
        repeat(2) { t = polite.replace(t, "").trim() }
        return t
    }

    fun mode(task: String): Mode {
        val t = tidy(task).lowercase()
        return when {
            Regex("""^(where (?:do|can|is|are|would|should)|how (?:do|can|would|should) (?:i|you|we)|show me (?:where|how)|which (?:button|setting)|point (?:to|at))\b.*""").matches(t) -> Mode.Guide
            Regex("""^(what(?:'s| is| does)? (?:on (?:my|the|this) (?:screen|page|phone)|this|is on|here|it)\b.*|(?:summari[sz]e|sum up|describe|read)\b.*|(?:explain|translate) (?:this|it|that|the (?:page|screen|message|text))\b.*|what am i looking at.*|tldr)$""").matches(t) &&
                !Regex("""\b(open|go to|then)\b""").containsMatchIn(t) -> Mode.Read
            else -> Mode.Act
        }
    }

    /** True for a plain question, such as "which Wi-Fi am I on?". A request in the form of a question does not count. */
    fun asks(task: String): Boolean {
        val t = tidy(task).lowercase()
        return Regex("""^(what|what's|which|who|whose|when|why|how (?:much|many|long|old|far|big|fast|full)|is|are|am|do(?! not)|does|did|has|have|was|were|will)\b.*""").matches(t) &&
            !Regex("""\b(turn|switch|set|enable|disable|change|make|put|start|play|send|call|open and)\b""").containsMatchIn(t)
    }

    fun plan(task: String): Plan? {
        val t = tidy(task)
        // Two jobs in one sentence need thinking, apart from "open YouTube and search for x".
        return goals(t) ?: gadget(t) ?: messages(t) ?: search(t) ?: alarm(t) ?: timer(t) ?: settings(t) ?: call(t) ?: maps(t) ?: open(t) ?: global(t)
    }

    private val plainWords = setOf("mode", "settings", "setting", "enable", "allow", "show", "turn", "with", "from", "when", "your", "this", "that", "always", "automatic", "smart", "phone", "screen", "display")

    /** True when a control's name shares no telling word with what was said. */
    fun unrelated(label: String, said: String): Boolean {
        fun words(s: String) = Match.fold(s).split(' ').filter { it.length >= 4 && it !in plainWords }
        val mine = words(label)
        val theirs = Match.fold(said).split(' ')
        return mine.isNotEmpty() && mine.none { w -> theirs.any { it.length >= 3 && (it.take(4) == w.take(4) || it == w) } }
    }


    /** True when the point is what the owner is told. The answer can change, so it is worked out afresh each time. */
    fun wantsAnswer(task: String) = asks(task) || Regex("""\b(tell me|let me know|read (me|out|it)|report|find out|what|which|when|who|how (much|many|long|far)|check (if|whether|how))\b""", RegexOption.IGNORE_CASE).containsMatchIn(task)

    /** True when the same words mean something else on another day, so the steps must not be replayed. */
    fun leansOnTime(task: String) = Regex("""\b(today|tonight|tomorrow|yesterday|(mon|tues|wednes|thurs|fri|satur|sun)days?|(next|this|last|coming) (week|weekend|month|year|morning|evening|night)|in (a|an|\d+|half an) (minutes?|hours?|days?|weeks?))\b""", RegexOption.IGNORE_CASE).containsMatchIn(task)

    /** True for "turn it on" and the like, which mean something else each time. */
    fun leansOnContext(task: String) = Regex("""\b(it|that|this|these|those|them|there|here|again|same|instead)\b""", RegexOption.IGNORE_CASE).containsMatchIn(tidy(task))

    /** The app named at the start of a sentence that is still being spoken, once the words after it show the name is complete. */
    fun early(partial: String): String? =
        Regex("""^(?:open|launch|start|go to) (?:the )?(.{2,30}?)(?: app)?(?:,| and| then| to)(?: .*)?$""", RegexOption.IGNORE_CASE).find(tidy(partial))?.groupValues?.get(1)

    /** The settings page a "where do I" question is about, when its words name one. */
    fun pageFor(task: String): Act.OpenSettings? {
        val t = tidy(task).lowercase().replace("wi-fi", "wifi")
        Regex("""(?:turn (?:off|on)|stop|mute|silence|disable|enable|change|manage|allow|block|get) (?:the |my )?(.+?)(?:'s)? notifications?\b""").find(t)?.groupValues?.get(1)?.let { app ->
            if (app !in setOf("all", "app", "my", "the", "phone")) return Act.OpenSettings("notifications", app)
        }
        return pages.firstOrNull { it.length > 3 && Regex("""\b${Regex.escape(it)}\b""").containsMatchIn(t) }?.let { Act.OpenSettings(it) }
    }

    /** On or off, when a question asks how to get something there. */
    fun wantedState(task: String): Boolean? {
        val t = tidy(task).lowercase()
        val off = Regex("""\b(turn|switch)(?: \w+){0,4} off\b|\b(disable|stop|mute|silence|block)\b""").containsMatchIn(t)
        val on = Regex("""\b(turn|switch)(?: \w+){0,4} on\b|\b(enable|allow|activate)\b""").containsMatchIn(t)
        return if (on == off) null else on
    }

    private fun gadget(t: String): Plan? {
        fun one(act: Act) = Plan(listOf(act), complete = true)
        r("""^(?:turn|switch) (on|off) (?:the |my )?(?:torch|flash ?light)$""").find(t)?.let { return one(Act.Torch(it.groupValues[1].equals("on", true))) }
        r("""^(?:(?:turn|switch) )?(?:the |my )?(?:torch|flash ?light) (on|off)$""").find(t)?.let { return one(Act.Torch(it.groupValues[1].equals("on", true))) }
        r("""^(?:(?:set|turn|change|put|make) )?(?:the |my )?(?:media |music )?volume (?:(?:up|down) )?(?:to |at )?(?:about |around )?(\d{1,3}) ?(?:%|percent)$""").find(t)?.let { m -> return m.groupValues[1].toInt().takeIf { it <= 100 }?.let { one(Act.Volume(it)) } }
        r("""^(?:turn )?(?:the |my )?(?:volume (up|down)|(up|down) the volume)$""").find(t)?.let { return one(Act.Louder("up" in it.value.lowercase())) }
        if (r("""^(?:mute|silence) (?:the |my )?(?:media|music|video|sound|volume)$""").matches(t)) return one(Act.Volume(0))
        if (r("""^(?:take|grab|capture) (?:a |the )?screen ?shot(?: of (?:this|the screen|my screen|this page))?$""").matches(t)) return one(Act.Screenshot)
        r("""^(pause|resume|next|previous|skip)(?: (?:the|this|my))?(?: (?:music|song|track|playback|video|podcast))?$""").find(t)?.let {
            return one(Act.Media(when (val w = it.groupValues[1].lowercase()) { "resume" -> "play"; "skip" -> "next"; else -> w }))
        }
        return null
    }

    /** Names people use, with the page and the name Android gives them. */
    private val switches = mapOf(
        "bluetooth" to ("bluetooth" to "Bluetooth"), "wifi" to ("wifi" to "Wi-Fi"), "wi-fi" to ("wifi" to "Wi-Fi"), "wi fi" to ("wifi" to "Wi-Fi"),
        "airplane mode" to ("airplane mode" to "Airplane mode"), "flight mode" to ("airplane mode" to "Airplane mode"), "aeroplane mode" to ("airplane mode" to "Airplane mode"),
        "location" to ("location" to "Location"), "gps" to ("location" to "Location"), "power saving" to ("power saving" to "Power saving"), "battery saver" to ("power saving" to "Power saving"),
        "power saving mode" to ("power saving" to "Power saving"), "do not disturb" to ("do not disturb" to "Do not disturb"), "dnd" to ("do not disturb" to "Do not disturb"),
        "adaptive brightness" to ("display" to "Adaptive brightness"), "auto brightness" to ("display" to "Adaptive brightness"), "eye comfort shield" to ("display" to "Eye comfort shield"),
        "nfc" to ("nfc" to "NFC and contactless payments"),
    )

    /** "Turn on dark mode and set brightness to 40%". Every part has to be understood, or none is. */
    private fun goals(t: String): Plan? {
        val parts = t.split(Regex(""",? and then |,? and |, then |, | then """, RegexOption.IGNORE_CASE)).map(::goal)
        if (parts.isEmpty() || parts.any { it == null } || parts.size > 4) return null
        return Plan(listOf(Act.OpenSettings(parts[0]!!.page)), complete = false, goals = parts.filterNotNull())
    }

    private fun goal(part: String): Goal? {
        r("""^(?:(?:set|change|turn|put|make|bring|lower|raise|increase|reduce|dim)(?: up| down)? )?(?:the |my )?(?:screen )?brightness(?: up| down)?(?: to| at)?(?: about| around| roughly)? (\d{1,3}) ?(?:%|percent)$""").find(part)?.let { m ->
            return m.groupValues[1].toInt().takeIf { it <= 100 }?.let { Goal("display", "Brightness", percent = it) }
        }
        val m = r("""^(?:turn|switch) (on|off) (?:the |my )?(.+)$""").find(part)?.let { it.groupValues[2] to it.groupValues[1].equals("on", true) }
            ?: r("""^(?:turn|switch) (?:the |my )?(.+) (on|off)$""").find(part)?.let { it.groupValues[1] to it.groupValues[2].equals("on", true) }
            ?: r("""^(enable|disable) (?:the |my )?(.+)$""").find(part)?.let { it.groupValues[2] to it.groupValues[1].equals("enable", true) } ?: return null
        val name = m.first.lowercase()
        if (name in setOf("dark mode", "dark theme", "night mode")) return Goal("display", if (m.second) "Dark" else "Light", on = true)
        return switches[name]?.let { (page, label) -> Goal(page, label, on = m.second) }
    }

    private fun r(p: String) = Regex(p, RegexOption.IGNORE_CASE)

    private fun quoted(s: String) = s.trim().trim('"', '\'', '“', '”', '‘', '’').trim()

    private val where = "youtube|you tube|play store|google play|google maps|maps|spotify|google|chrome|the web|the internet"

    private fun search(t: String): Plan? {
        val m = r("""^(?:open |launch |go to )(${where})(?: app)?,? (?:and |then |and then )?(?:search|look|find)(?: up)?(?: for)? (.+)$""").find(t)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: r("""^(?:search|look up|look for|find)(?: for)? (.+?) (?:on|in) (${where})$""").find(t)?.let { it.groupValues[2] to it.groupValues[1] }
            ?: r("""^(?:search|look on) (${where}) for (.+)$""").find(t)?.let { it.groupValues[1] to it.groupValues[2] }
            ?: r("""^google (?!maps|play|pay|photos|drive|docs|chrome|home)(.+)$""").find(t)?.let { "web" to it.groupValues[1] }
            ?: return null
        val place = m.first.lowercase()
        val rest = split(m.second)
        val act = when {
            "tube" in place -> Act.Search("youtube", quoted(rest.first))
            "play" in place -> Act.Search("play store", quoted(rest.first))
            "map" in place -> Act.Maps(quoted(rest.first))
            "spotify" in place -> Act.Search("spotify", quoted(rest.first))
            else -> Act.Search("web", quoted(rest.first))
        }
        return Plan(listOf(act), complete = !rest.second)
    }

    /** Cuts "cats and play the first one" into the query and a flag for the job that follows. */
    private fun split(q: String): Pair<String, Boolean> {
        val m = r("""^(.+?),? (?:and then|then|and) (?:play|open|tap|click|select|choose|subscribe|download|install|watch|send|share|tell|read|show)\b.*$""").find(q)
        return if (m != null) m.groupValues[1] to true else q to false
    }

    private const val TIME = """(\d{1,2})(?:[:. ](\d{2}))?\s*(a\.?m\.?|p\.?m\.?|in the morning|in the evening|in the afternoon|at night)?"""

    private fun alarm(t: String): Plan? {
        val m = r("""^(?:set|make|create|add|put)(?: me)?(?: an?| my)? alarm(?: for| at)? $TIME(?: (?:for |on )?(today|tonight|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday))?(?: morning)?$""").find(t)
            ?: r("""^wake me(?: up)?(?: at)? $TIME(?: (?:on )?(today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday))?(?: morning)?$""").find(t)
            ?: r("""^(?:set|make|create|add|put)(?: me)?(?: an?| my)? alarm(?: for)? (tomorrow|today|tonight)(?: morning)?(?: at) $TIME$""").find(t)
                ?.let { return alarm(it.groupValues[2], it.groupValues[3], it.groupValues[4], it.groupValues[1], t) }
            ?: return null
        return alarm(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[4], t)
    }

    private fun alarm(h: String, m: String, half: String, day: String, whole: String): Plan? {
        val time = clock(h, m, half.ifEmpty { if (Regex("""\bmorning\b""").containsMatchIn(whole)) "am" else "" }) ?: return null
        return Plan(listOf(Act.SetAlarm(time.hour, time.minute, day.lowercase())), complete = true)
    }

    /** Null when am or pm is missing and it matters, so the model or the owner can decide. */
    fun clock(h: String, m: String, half: String): LocalTime? {
        val hour = h.toIntOrNull() ?: return null
        val minute = m.ifEmpty { "0" }.toIntOrNull() ?: return null
        val x = half.lowercase().replace(".", "")
        if (minute > 59 || hour > 23) return null
        return when {
            x.isEmpty() -> if (hour > 12 || hour == 0) LocalTime.of(hour, minute) else null
            hour > 12 -> null
            x == "am" || x.endsWith("morning") -> LocalTime.of(hour % 12, minute)
            else -> LocalTime.of(if (x == "at night" && hour == 12) 0 else hour % 12 + 12, minute)
        }
    }

    private val numbers = mapOf("a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "five" to 5, "ten" to 10, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "half an" to 0)

    private fun timer(t: String): Plan? {
        val m = r("""^(?:set|start|put|make)(?: me)?(?: an?| my)? timer(?: for| of)? (\d+|${numbers.keys.joinToString("|")}) (second|sec|minute|min|hour|hr)s?(?: (?:and )?(\d+) (second|sec|minute|min)s?)?$""").find(t)
            ?: r("""^(?:set|start)(?: an?| my)? (\d+|${numbers.keys.joinToString("|")})[- ](second|sec|minute|min|hour|hr)s?() ?()timer$""").find(t) ?: return null
        fun unit(u: String) = when { u.startsWith("h", true) -> 3600; u.startsWith("m", true) -> 60; else -> 1 }
        val n = m.groupValues[1].lowercase()
        val first = if (n == "half an") 1800 else (n.toIntOrNull() ?: numbers[n] ?: return null) * unit(m.groupValues[2])
        val extra = m.groupValues[3].toIntOrNull()?.times(unit(m.groupValues[4])) ?: 0
        return (first + extra).takeIf { it in 1..86_400 }?.let { Plan(listOf(Act.SetTimer(it)), complete = true) }
    }

    private fun messages(t: String): Plan? {
        val m = r("""^(?:send|text|message)(?: a)?(?: whatsapp)?(?: message)?(?: to)? (.+?) ["'“‘](.+)["'”’] (?:on|in|via|through|over|using) whatsapp$""").find(t)
            ?: r("""^(?:send|text|message)(?: a)? (?:whatsapp |message )*(?:to )?(.+?) (?:on|in|via|through|over|using) whatsapp (?:saying|that says|that|telling (?:him|her|them)(?: that)?)? ?["'“‘]?(.+?)["'”’]?$""").find(t)
            ?: r("""^whatsapp (.+?) (?:saying|that says|that) ["'“‘]?(.+?)["'”’]?$""").find(t)
            ?: r("""^(?:tell|message|text) (.+?) (?:on|in|via|over) whatsapp (?:that )?["'“‘]?(.+?)["'”’]?$""").find(t)
            ?: return null
        val who = m.groupValues[1].removePrefix("my ").trim()
        if (who.split(' ').size > 4) return null
        return Plan(listOf(Act.WhatsApp(who, m.groupValues[2].trim())), complete = false)
    }

    private fun call(t: String): Plan? {
        val m = r("""^(dial|call|phone|ring) (.+)$""").find(t) ?: return null
        val who = m.groupValues[2].removePrefix("my ").trim()
        if (who.split(' ').size > 6 || r("""\b(whatsapp|and|then|video)\b""").containsMatchIn(who)) return null
        return Plan(listOf(Act.Dial(who)), complete = m.groupValues[1].equals("dial", true))
    }

    private fun maps(t: String): Plan? {
        val m = r("""^(?:navigate|directions?|take me|get directions|route) (?:to )?(.+)$""").find(t) ?: return null
        return Plan(listOf(Act.Maps(m.groupValues[1])), complete = false)
    }

    private val pages = Shortcuts.PAGES.keys.sortedByDescending { it.length }

    private fun settings(t: String): Plan? {
        r("""^(?:open|go to|show)(?: me)?(?: the| my)? (.+?) (?:settings?|page|options)(?: page)?$""").find(t)?.let { m ->
            val name = m.groupValues[1].lowercase().replace("wi-fi", "wifi").replace(Regex(" settings?$"), "")
            pages.firstOrNull { it == name }?.let { return Plan(listOf(Act.OpenSettings(it)), complete = true) }
            Regex("""^(.+?)(?:'s)? notifications?$""").find(name)?.let { return Plan(listOf(Act.OpenSettings("notifications", it.groupValues[1])), complete = true) }
            if (name.split(' ').size <= 2) return null
        }
        // Changing something: jump to the right page now and let the model work the controls.
        if (!r("""^(?:turn|switch|set|make|change|increase|decrease|raise|lower|enable|disable|connect|put|dim|brighten|reduce)\b""").containsMatchIn(t)) return null
        val page = when {
            r("""\b(dark mode|light mode|night mode|brightness|screen time ?out|font size|adaptive|eye comfort|refresh rate)\b""").containsMatchIn(t) -> "display"
            r("""\b(wi-?fi)\b""").containsMatchIn(t) -> "wifi"
            r("""\bbluetooth\b""").containsMatchIn(t) -> "bluetooth"
            r("""\b(ringtone|vibrat\w*|volume|silent|sound mode)\b""").containsMatchIn(t) -> "sound"
            r("""\b(battery saver|power saving)\b""").containsMatchIn(t) -> "power saving"
            r("""\b(do not disturb|dnd)\b""").containsMatchIn(t) -> "do not disturb"
            r("""\b(airplane|flight) mode\b""").containsMatchIn(t) -> "airplane mode"
            r("""\blocation\b""").containsMatchIn(t) && t.split(' ').size <= 6 -> "location"
            else -> return null
        }
        return Plan(listOf(Act.OpenSettings(page)), complete = false)
    }

    private fun open(t: String): Plan? {
        val m = r("""^(?:open|launch|start|go to|switch to)(?: up)?(?: the| my)? (.+?)(?: app| application)?$""").find(t) ?: return null
        val name = m.groupValues[1]
        r("""^(.+?)(?: app)?,? (?:and then|then|and) .+$""").find(name)?.let { both ->
            val first = both.groupValues[1]
            return if (first.split(' ').size <= 3) Plan(listOf(Act.OpenApp(first)), complete = false) else null
        }
        if (name.equals("settings", true)) return Plan(listOf(Act.OpenSettings("main")), complete = true)
        return if (name.split(' ').size <= 3) Plan(listOf(Act.OpenApp(name)), complete = true) else null
    }

    private fun global(t: String): Plan? = when {
        r("""^(?:go )?(?:to )?(?:the )?home(?: screen)?$""").matches(t) -> Plan(listOf(Act.Home), true)
        r("""^go back$|^back$""").matches(t) -> Plan(listOf(Act.Back), true)
        r("""^(?:show|open|check)(?: me)?(?: my| the)? notifications?$""").matches(t) -> Plan(listOf(Act.Notifications), true)
        r("""^(?:show|open)(?: me)?(?: my| the)? (?:recent apps|recents)$""").matches(t) -> Plan(listOf(Act.Recents), true)
        r("""^scroll (down|up)$""").matches(t) -> Plan(listOf(Act.Scroll(null, if (t.endsWith("up", true)) Dir.Up else Dir.Down)), true)
        else -> null
    }
}
