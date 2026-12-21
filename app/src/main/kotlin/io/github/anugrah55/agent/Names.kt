package io.github.anugrah55.agent

/** Checks a tap against the name the model gave for it. Models often know the right name but copy the wrong number. */
object Names {
    private fun parts(e: Element) = (e.label.split(" · ") + e.label).map(String::trim).filter(String::isNotEmpty)
    private fun exactly(e: Element, name: String) = parts(e).any { it.equals(name, ignoreCase = true) }

    private fun fits(e: Element, name: String): Boolean {
        if (exactly(e, name)) return true
        val a = Match.fold(name)
        val b = Match.fold(e.label)
        // Short names such as "1" sit inside far too many labels to count as a match.
        return a.length >= 3 && b.length >= 3 && (a in b || b in a)
    }

    /** The same action on the control that was meant, or null when the number and the name cannot be brought together. */
    fun settle(act: Act, screen: Screen): Act? {
        val (id, name) = when (act) { is Act.Tap -> act.id to act.name; is Act.LongPress -> act.id to act.name; else -> return act }
        fun on(id: Int) = if (act is Act.Tap) Act.Tap(id) else Act.LongPress(id)
        val e = screen.find(id)
        if (name.isBlank()) return on(id)
        if (e != null && fits(e, name)) return on(id)
        val exact = screen.elements.filter { it.role != "text" && exactly(it, name) }
        // A row and the switch inside it carry one name and mean the same thing.
        val first = exact.firstOrNull()
        if (first != null && exact.all { it === first || it.box.clip(first.box) == it.box }) return on(first.id)
        // An icon has no label of its own, so the name is only the model's word for it.
        return if (e != null && e.label.isBlank()) on(id) else null
    }

    private val alike = listOf("*x×·", "/÷:", "-−–", "+＋", "=＝", ".٫")

    /** The buttons that spell a text on a keypad, or null when one of the keys is not there. */
    fun keys(text: String, screen: Screen): List<Act.Tap>? = text.filterNot { it == ' ' || it == ',' }.map { c ->
        val same = alike.firstOrNull { c.lowercaseChar() in it } ?: c.toString()
        val key = screen.elements.firstOrNull { e -> e.role != "text" && e.clickable && parts(e).any { it.length == 1 && it[0].lowercaseChar() in same.lowercase() } } ?: return null
        Act.Tap(key.id)
    }

    /** Whether a label is what was looked for, give or take one letter. "5 minutes" and "2 minutes" are one character apart too, so digits have to be right. */
    fun sought(wanted: String, label: String): Boolean {
        val a = Match.fold(wanted)
        if (a.isEmpty()) return wanted.trim().isNotEmpty() && wanted.trim() in label
        val whole = Match.fold(label)
        if (Regex("(^| )${Regex.escape(a)}").containsMatchIn(whole)) return true
        return a.length >= 6 && a.none(Char::isDigit) && Match.distance(a, Match.fold(label.substringBefore(" · "))) <= 1
    }

    private val number = Regex("""\d+(?:[.,:]\d+)*""")

    /** Numbers in an answer that nothing on the phone has shown. */
    fun unseen(answer: String, seen: String): List<String> {
        val plain = seen.replace(",", "")
        return number.findAll(answer).map { it.value.trimEnd('.', ',', ':') }.filter { it !in seen && it.replace(",", "") !in plain }.distinct().toList()
    }
}
