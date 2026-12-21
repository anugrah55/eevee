package io.github.anugrah55.agent

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

/** A [Screen] together with the live nodes behind its element numbers. */
class LiveScreen(
    val screen: Screen,
    private val nodes: Map<Int, AccessibilityNodeInfo>,
    /** The window a screenshot should be taken of. */
    val windowId: Int,
) {
    fun node(id: Int): AccessibilityNodeInfo? = nodes[id]
}

/** Turns the accessibility trees of the visible windows into one short, numbered list. */
class Eyes(private val service: AccessibilityService) {

    fun look(activity: String): LiveScreen {
        val metrics = service.resources.displayMetrics
        val bounds = service.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        val size = if (bounds.isEmpty) Box(0, 0, metrics.widthPixels, metrics.heightPixels)
        else Box(bounds.left, bounds.top, bounds.right, bounds.bottom)

        var windows = service.windows.sortedByDescending { it.layer }
        if (windows.none { it.type == AccessibilityWindowInfo.TYPE_APPLICATION || it.type == AccessibilityWindowInfo.TYPE_SYSTEM }) {
            // An empty answer from while the service was starting can be remembered. Asking afresh clears it.
            if (Build.VERSION.SDK_INT >= 33) service.clearCache()
            windows = service.windows.sortedByDescending { it.layer }
        }
        val keyboard = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val roots = windows.filter { usable(it, size) }.mapNotNull { w -> root(w)?.let { w to it } }
            .filter { (_, root) -> root.packageName?.toString() != service.packageName }

        // The app the user is in, rather than a shade or a bubble that floats over it.
        val main = roots.firstOrNull { (w, _) -> w.isActive } ?: roots.firstOrNull { (w, _) -> w.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: roots.firstOrNull()
        val walk = Walk(size)
        roots.forEach { (_, root) -> walk.visit(root, null, 0) }
        return walk.finish(
            pkg = main?.second?.packageName?.toString().orEmpty(),
            activity = activity,
            keyboard = keyboard,
            windowId = main?.first?.id ?: -1,
        )
    }

    private fun root(window: AccessibilityWindowInfo): AccessibilityNodeInfo? =
        if (Build.VERSION.SDK_INT >= 33) window.getRoot(AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID)
        else window.root

    private fun usable(window: AccessibilityWindowInfo, size: Box): Boolean {
        val r = Rect().also(window::getBoundsInScreen)
        return when (window.type) {
            AccessibilityWindowInfo.TYPE_APPLICATION -> true
            // Skips the status and navigation bars, but keeps the notification shade and system dialogs.
            AccessibilityWindowInfo.TYPE_SYSTEM -> r.height() > size.height / 5
            // Keyboards, split-screen dividers and overlays, which includes our own pill.
            else -> false
        }
    }

    private fun appName(pkg: String): String = runCatching {
        val pm = service.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault("")

    /** An element being assembled while its children are still being read. */
    private class Draft(val node: AccessibilityNodeInfo, val role: String, val box: Box) {
        val words = LinkedHashSet<String>()
        var checkable = node.isCheckable
        var checked = isChecked(node)
        var owner: Draft? = null

        /** Plain cells inside this one, such as the days of a month. */
        val cells = ArrayList<Draft>()
        var cell = false
    }

    private inner class Walk(private val size: Box) {
        private val drafts = ArrayList<Draft>()
        private var visited = 0

        fun visit(node: AccessibilityNodeInfo, owner: Draft?, depth: Int) {
            if (depth > 60 || ++visited > MAX_NODES || !node.isVisibleToUser) return
            val r = Rect().also(node::getBoundsInScreen)
            val box = Box(r.left, r.top, r.right, r.bottom).clip(size)
            if (box.isEmpty && node.childCount == 0) return

            val role = role(node)
            val words = ownWords(node)
            val range = node.rangeInfo != null
            val acts = node.isClickable || node.isLongClickable || node.isEditable || node.isCheckable || node.isScrollable || range

            var next = owner
            // The bare radio button or tick box inside a labelled row only repeats the row.
            val repeatsRow = owner != null && owner.node.isClickable && words.isEmpty() && (role == "radio" || role == "checkbox")
            if (repeatsRow) {
                owner.checkable = true
                owner.checked = isChecked(node)
                return
            }
            if (acts && !box.isEmpty) {
                val draft = Draft(node, role, box)
                draft.owner = owner
                if (!node.isEditable) draft.words += words
                drafts += draft
                // A switch inside a row says whether the row is on.
                if (node.isCheckable && owner != null && !owner.checkable) {
                    owner.checkable = true
                    owner.checked = draft.checked
                }
                val wrapsScreen = box.area > size.area * 6 / 10
                next = when {
                    node.isScrollable || node.isEditable || wrapsScreen -> null
                    else -> draft
                }
            } else if (words.isNotEmpty() && !box.isEmpty) {
                if (owner != null) {
                    owner.words += words
                    if (node.childCount == 0) owner.cells += Draft(node, "item", box).also { it.words += words; it.cell = true; drafts += it }
                } else drafts += Draft(node, "text", box).also { it.words += words }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, next, depth + 1) }
        }

        fun finish(pkg: String, activity: String, keyboard: Boolean, windowId: Int): LiveScreen {
            val nodes = HashMap<Int, AccessibilityNodeInfo>()
            val seen = HashSet<Pair<String, Box>>()
            val elements = ArrayList<Element>()
            val scrollers = drafts.filter { it.node.isScrollable }
            // Many cells of one size are a grid, like a calendar, where each cell is its own target. Otherwise they only caption their row.
            val grids = drafts.filter { Grid.isGrid(it.cells.map(Draft::box)) }.toSet()
            val shown = grids.flatMapTo(HashSet()) { it.cells }
            for (d in Grid.inReadingOrder(drafts, { it.role == "button" }, Draft::box)) {
                if (d.cell && d !in shown || d in grids) continue
                val n = d.node
                val password = n.isPassword
                val limit = if (d.role == "text") MAX_TEXT else MAX_LABEL
                val hint = if (n.isEditable) (n.hintText ?: n.contentDescription)?.toString().orEmpty() else ""
                // An outer scroller that is filled by another one adds nothing.
                if (n.isScrollable && scrollers.any { it !== d && it.box != d.box && it.box.clip(d.box) == it.box && it.box.area > d.box.area * 6 / 10 }) continue
                val range = n.rangeInfo
                var text = if (n.isEditable) hint else d.words.joinToString(" · ")
                if (range != null) {
                    // Sliders often carry only a raw number, so the caption around or just above names them.
                    val named = d.words.filterNot { NUMERIC.matches(it) }
                    text = named.joinToString(" · ").ifBlank {
                        elements.lastOrNull { it.role == "text" && (it.box.clip(d.box) == d.box || d.box.top - it.box.bottom in -d.box.height..size.height / 12) }?.label.orEmpty()
                    }
                } else if (text.isBlank() && n.isCheckable) {
                    text = d.owner?.words?.firstOrNull().orEmpty()
                }
                val label = Redact.clean(text.squash().take(limit))
                if (d.role == "text" && elements.lastOrNull()?.let { it.role == "text" && it.label == label } == true) continue
                val percent = range?.takeIf { it.max > it.min }
                    ?.let { ((it.current - it.min) / (it.max - it.min) * 100).toInt().coerceIn(0, 100) }
                // A bare container that scrolls is useful. One that only wraps other things is not.
                val bare = label.isBlank() && !n.isEditable && !n.isScrollable && percent == null
                val viewId = n.viewIdResourceName?.substringAfterLast('/').orEmpty()
                if (bare && viewId.isBlank() && (n.childCount > 0 || !n.isClickable)) continue
                if (!seen.add((label + d.role) to d.box)) continue
                val id = elements.size + 1
                nodes[id] = n
                elements += Element(
                    id = id,
                    role = d.role,
                    label = label,
                    box = d.box,
                    pkg = n.packageName?.toString().orEmpty(),
                    viewId = viewId,
                    value = if (n.isEditable && !password && !n.isShowingHintText) Redact.clean(n.text?.toString().orEmpty().squash().take(MAX_LABEL)) else "",
                    clickable = n.isClickable,
                    editable = n.isEditable,
                    scrollable = n.isScrollable,
                    checkable = d.checkable,
                    checked = d.checked,
                    selected = n.isSelected,
                    focused = n.isFocused,
                    enabled = n.isEnabled,
                    password = password,
                    percent = percent,
                )
                if (elements.size >= MAX_ELEMENTS) break
            }
            return LiveScreen(
                Screen(
                    pkg = pkg,
                    appName = appName(pkg),
                    activity = activity.substringAfterLast('.'),
                    size = size,
                    elements = elements,
                    keyboardOpen = keyboard,
                    hidden = (drafts.count { !it.cell || it in shown } - MAX_ELEMENTS).coerceAtLeast(0),
                ),
                nodes,
                windowId,
            )
        }

        private fun ownWords(node: AccessibilityNodeInfo): List<String> {
            if (node.isPassword) return emptyList()
            val text = node.text?.toString()?.squash().orEmpty()
            val description = node.contentDescription?.toString()?.squash().orEmpty()
            val state = if (!node.isCheckable) node.stateDescription?.toString()?.squash().orEmpty() else ""
            return listOf(text, description.takeIf { !it.equals(text, true) }.orEmpty(), state).filter { it.isNotBlank() }
        }
    }

    companion object {
        private const val MAX_NODES = 2500
        private const val MAX_ELEMENTS = 140
        private const val MAX_LABEL = 90
        private const val MAX_TEXT = 320
        private val NUMERIC = Regex("""[\d\s.,%·/-]+""")

        private fun String.squash() = replace(Regex("""\s+"""), " ").trim()

        fun isChecked(node: AccessibilityNodeInfo): Boolean =
            if (Build.VERSION.SDK_INT >= 36) node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
            else @Suppress("DEPRECATION") node.isChecked

        private fun role(node: AccessibilityNodeInfo): String {
            val c = node.className?.toString().orEmpty().substringAfterLast('.')
            return when {
                node.isEditable -> "field"
                c.contains("Switch") || c.contains("ToggleButton") -> "switch"
                c.contains("CheckBox") -> "checkbox"
                c.contains("RadioButton") -> "radio"
                c.contains("SeekBar") || c.contains("Slider") -> "slider"
                c.contains("ProgressBar") -> "progress"
                node.isScrollable -> "list"
                c.contains("Button") -> "button"
                c.contains("Tab") && node.isClickable -> "tab"
                c.contains("Image") -> if (node.isClickable) "button" else "image"
                node.isClickable || node.isLongClickable -> "item"
                else -> "text"
            }
        }
    }
}
