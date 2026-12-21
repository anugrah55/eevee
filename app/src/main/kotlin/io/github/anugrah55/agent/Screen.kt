package io.github.anugrah55.agent

/** A rectangle in screen pixels. Kept free of Android types so the logic can be unit tested. */
data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val area get() = width.toLong() * height

    fun clip(other: Box) = Box(
        maxOf(left, other.left), maxOf(top, other.top),
        minOf(right, other.right), minOf(bottom, other.bottom),
    )

    val isEmpty get() = width <= 0 || height <= 0
}

/** One thing on the screen that the model can read or act on. */
data class Element(
    val id: Int,
    val role: String,
    val label: String,
    val box: Box,
    val pkg: String = "",
    /** Last part of the resource id, for example `send`. */
    val viewId: String = "",
    /** What is typed in a field. Always empty for password fields. */
    val value: String = "",
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val focused: Boolean = false,
    val enabled: Boolean = true,
    val password: Boolean = false,
    /** 0 to 100 for sliders and progress bars. */
    val percent: Int? = null,
)

/** Everything the agent knows about the screen at one moment. */
data class Screen(
    val pkg: String,
    val appName: String,
    val activity: String,
    val size: Box,
    val elements: List<Element>,
    val keyboardOpen: Boolean = false,
    /** Elements left out because the list was too long. */
    val hidden: Int = 0,
) {
    fun find(id: Int) = elements.firstOrNull { it.id == id }

    /** Changes when the content changes, and ignores element numbers and pixel positions. */
    val fingerprint: Int by lazy {
        elements.fold(pkg.hashCode()) { acc, e ->
            31 * acc + listOf(e.role, e.label, e.value, e.checked, e.selected, e.percent).hashCode()
        }
    }

    /** True when nothing at all can be seen, which is never a reason to guess. */
    val isBlind: Boolean get() = pkg.isBlank() && elements.isEmpty()

    /** True when the list is too thin to act on, as with games, canvases and some web views. */
    val isPoor: Boolean
        get() = elements.count { (it.clickable || it.editable) && (it.label.isNotBlank() || it.viewId.isNotBlank()) } < 2

    /** The compact text the model reads. */
    fun describe(maxChars: Int = MAX_CHARS): String = buildString {
        append("App: ").append(appName.ifBlank { pkg }).append(" (").append(pkg).append(')')
        if (activity.isNotBlank()) append(" / ").append(activity)
        if (keyboardOpen) append("\nKeyboard is open")
        var skipped = hidden
        for (e in elements) {
            val line = e.line(size)
            if (length + line.length + 1 > maxChars) skipped++ else append('\n').append(line)
        }
        if (skipped > 0) append("\n(").append(skipped).append(" more not listed)")
    }

    companion object {
        const val MAX_CHARS = 6500
    }
}

/** For example: `6 slider "Brightness" [71%]`. */
fun Element.line(screen: Box): String = buildString {
    append(id).append(' ').append(role)
    if (label.isNotBlank()) {
        append(" \"").append(label.replace('"', '\'')).append('"')
    } else {
        if (viewId.isNotBlank()) append(" #").append(viewId)
        append(" @").append(box.centerX * 1000 / screen.width.coerceAtLeast(1))
        append(',').append(box.centerY * 1000 / screen.height.coerceAtLeast(1))
    }
    if (editable && value.isNotBlank()) append(" = \"").append(value.replace('"', '\'')).append('"')
    val flags = buildList {
        if (percent != null) add("$percent%" + if (role == "slider" && enabled) ", adjustable" else "")
        if (checkable) add(if (checked) "on" else "off")
        if (selected && !checkable) add("selected")
        if (focused && editable) add("focused")
        if (scrollable) add("scrolls")
        if (password) add("private, only the owner may fill this")
        if (!enabled) add("disabled")
    }
    if (flags.isNotEmpty()) append(flags.joinToString(prefix = " [", postfix = "]"))
}
