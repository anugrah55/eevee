package io.github.anugrah55.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs

/** What came of an action. [note] is written for the model, so it can recover. */
data class Outcome(val ok: Boolean, val note: String = "", val verified: Boolean = false, val choice: Choice? = null)

/** Something only the owner can settle, such as which of two contacts is meant. It never goes to a provider. */
class Choice(val question: String, val options: List<String>, val pick: (Int) -> Unit)

/** Performs single actions on the screen and checks that each one had an effect. */
class Hands(private val service: AgentService) {
    /** Called with the pixel position of every touch, so the owner can follow along. */
    var onTouch: (x: Int, y: Int, toX: Int, toY: Int) -> Unit = { _, _, _, _ -> }

    /** Runs a gesture with our own pill made untouchable, so it can never swallow the tap. */
    var clearWay: suspend (suspend () -> Boolean) -> Boolean = { it() }

    suspend fun tap(live: LiveScreen, id: Int): Outcome {
        val e = live.screen.find(id) ?: return missing(id)
        val node = live.node(id) ?: return missing(id)
        if (!e.enabled) return Outcome(false, "${e.name()} is disabled")
        onTouch(e.box.centerX, e.box.centerY, e.box.centerX, e.box.centerY)
        val before = live.screen.fingerprint
        // A big clickable parent of a small cell is the whole grid, and a click on that says nothing about the cell.
        val clicked = generateSequence(node) { it.parent }.take(4).firstOrNull { it.isClickable }?.takeIf { it === node || area(it) < e.box.area * 6 }
        if (clicked != null && didSomething(before) { clicked.performAction(AccessibilityNodeInfo.ACTION_CLICK) }) {
            return Outcome(true, verified = flipped(node, e))
        }
        // Some apps ignore the click action, so touch the spot like a finger would.
        val spot = settled(node, e.box) ?: return Outcome(false, "${e.name()} moved away")
        if (didSomething(before) { touch(spot.centerX, spot.centerY, TAP_MS) }) return Outcome(true, verified = flipped(node, e))
        return Outcome(false, "tapped ${e.name()} but nothing changed")
    }

    /** Where the element comes to rest. A dialog that is still sliding in would put the finger on its neighbour. */
    private suspend fun settled(node: AccessibilityNodeInfo, first: Box): Box? {
        delay((service.windowAt + SLIDE_MS - SystemClock.uptimeMillis()).coerceIn(0, SLIDE_MS))
        var last = first
        repeat(12) {
            delay(32)
            if (!node.refresh() || !node.isVisibleToUser) return null
            val r = android.graphics.Rect().also(node::getBoundsInScreen)
            val now = Box(r.left, r.top, r.right, r.bottom)
            // The first box is cut to the screen, so only the middle is compared.
            if (now.centerX == last.centerX && now.centerY == last.centerY) return now
            last = now
        }
        return last
    }

    private fun area(node: AccessibilityNodeInfo) = android.graphics.Rect().also(node::getBoundsInScreen).let { it.width().toLong() * it.height() }

    /** True when a switch, radio or tick box now shows the opposite of what it showed before. */
    private fun flipped(node: AccessibilityNodeInfo, e: Element): Boolean {
        if (!e.checkable) return false
        val target = if (node.isCheckable) node else return false
        target.refresh()
        return Eyes.isChecked(target) != e.checked
    }

    suspend fun tapXY(live: LiveScreen, x: Int, y: Int): Outcome {
        val px = live.screen.size.left + live.screen.size.width * x / 1000
        val py = live.screen.size.top + live.screen.size.height * y / 1000
        onTouch(px, py, px, py)
        val done = didSomething(live.screen.fingerprint) { touch(px, py, TAP_MS) }
        // A game or canvas can react without telling Android, so this is a doubt and not a failure.
        return Outcome(true, if (done) "" else "tapped the spot, no change was reported")
    }

    suspend fun longPress(live: LiveScreen, id: Int): Outcome {
        val e = live.screen.find(id) ?: return missing(id)
        val node = live.node(id) ?: return missing(id)
        onTouch(e.box.centerX, e.box.centerY, e.box.centerX, e.box.centerY)
        val before = live.screen.fingerprint
        val ok = node.isLongClickable && didSomething(before) { node.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK) } ||
            didSomething(before) { touch(e.box.centerX, e.box.centerY, LONG_MS) }
        return if (ok) Outcome(true) else Outcome(false, "long press on ${e.name()} did nothing")
    }

    suspend fun type(live: LiveScreen, id: Int, text: String): Outcome {
        val e = live.screen.find(id) ?: return missing(id)
        var node = live.node(id) ?: return missing(id)
        if (e.password || node.isPassword) return Outcome(false, "that field is private, ask the owner to fill it")
        if (!node.isEditable) {
            // Many search bars turn into a real field only after a tap.
            val tapped = tap(live, id)
            if (!tapped.ok) return Outcome(false, "${e.name()} is not a text field")
            node = waitForField() ?: return Outcome(false, "tapped ${e.name()} but no text field opened")
            if (node.isPassword) return Outcome(false, "that field is private, ask the owner to fill it")
        }
        onTouch(e.box.centerX, e.box.centerY, e.box.centerX, e.box.centerY)
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return Outcome(false, "${e.name()} did not accept text")
        repeat(10) {
            node.refresh()
            val shown = node.text?.toString()?.trim().orEmpty()
            // Samsung's time wheel says "30, Minute" for a typed 30.
            if (shown.equals(text.trim(), ignoreCase = true) || shown.startsWith(text.trim() + ", ")) return Outcome(true, verified = true)
            delay(40)
        }
        return Outcome(true, "typed, but the field now shows \"${node.text?.take(60) ?: ""}\"")
    }

    private suspend fun waitForField(): AccessibilityNodeInfo? {
        repeat(20) {
            service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && it.packageName != service.packageName }?.let { return it }
            delay(60)
        }
        return null
    }

    suspend fun submit(live: LiveScreen, id: Int): Outcome {
        val node = live.node(id)?.takeIf { it.isEditable } ?: waitForField() ?: return Outcome(false, "there is no text field to submit")
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val ok = didSomething(live.screen.fingerprint) { node.performAction(AccessibilityAction.ACTION_IME_ENTER.id) }
        return if (ok) Outcome(true) else Outcome(false, "pressing enter did nothing, look for a search or go button")
    }

    suspend fun setValue(live: LiveScreen, id: Int, percent: Int): Outcome {
        val e = live.screen.find(id) ?: return missing(id)
        val node = live.node(id) ?: return missing(id)
        val range = node.rangeInfo ?: return Outcome(false, "${e.name()} is not a slider")
        fun now(): Int = node.rangeInfo?.let { ((it.current - it.min) / (it.max - it.min) * 100).toInt() } ?: -1
        val x = e.box.left + e.box.width * percent / 100
        onTouch(e.box.left + e.box.width * now().coerceIn(0, 100) / 100, e.box.centerY, x, e.box.centerY)
        val target = range.min + (range.max - range.min) * percent / 100f
        node.performAction(
            AccessibilityAction.ACTION_SET_PROGRESS.id,
            Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target) },
        )
        // Many sliders only save their value when a finger lifts, so the exact position set above is
        // followed by a touch on the thumb. The usable track is a little shorter than the control.
        val inset = e.box.height / 2
        fun at(p: Int) = e.box.left + inset + (e.box.width - 2 * inset) * p.coerceIn(0, 100) / 100
        var aim = percent
        repeat(3) {
            delay(40)
            touch(at(aim), e.box.centerY, TAP_MS)
            delay(90)
            node.refresh()
            val off = percent - now()
            if (abs(off) <= 1) return Outcome(true, "now at ${now()}%, which is as close as it goes", verified = true)
            aim += off
        }
        if (abs(now() - percent) > 4) {
            drag(at(now()), e.box.centerY, at(percent), e.box.centerY, SWIPE_MS)
            delay(200)
            node.refresh()
        }
        return if (abs(now() - percent) <= 4) Outcome(true, "now at ${now()}%", verified = true) else Outcome(false, "the slider is at ${now()}%, not $percent%")
    }

    suspend fun scroll(live: LiveScreen, id: Int?, dir: Dir): Outcome {
        val e = id?.let { live.screen.find(it) }?.takeIf { it.scrollable }
            ?: live.screen.elements.filter { it.scrollable && it.role != "field" }.maxByOrNull { it.box.area }
        val box = e?.box ?: live.screen.size
        val node = e?.let { live.node(it.id) }
        val action = when (dir) {
            Dir.Down -> AccessibilityAction.ACTION_SCROLL_DOWN
            Dir.Up -> AccessibilityAction.ACTION_SCROLL_UP
            Dir.Left -> AccessibilityAction.ACTION_SCROLL_LEFT
            Dir.Right -> AccessibilityAction.ACTION_SCROLL_RIGHT
        }
        val before = live.screen.fingerprint
        val plain = if (dir == Dir.Down || dir == Dir.Right) AccessibilityAction.ACTION_SCROLL_FORWARD else AccessibilityAction.ACTION_SCROLL_BACKWARD
        val offered = node?.actionList?.let { list -> listOf(action, plain).firstOrNull(list::contains) }
        val dx = box.width * 3 / 10
        val dy = box.height * 3 / 10
        val (x1, y1, x2, y2) = when (dir) {
            Dir.Down -> listOf(box.centerX, box.centerY + dy, box.centerX, box.centerY - dy)
            Dir.Up -> listOf(box.centerX, box.centerY - dy, box.centerX, box.centerY + dy)
            Dir.Right -> listOf(box.centerX + dx, box.centerY, box.centerX - dx, box.centerY)
            Dir.Left -> listOf(box.centerX - dx, box.centerY, box.centerX + dx, box.centerY)
        }
        onTouch(x1, y1, x2, y2)
        val moved = offered != null && didSomething(before) { node.performAction(offered.id) } ||
            didSomething(before) { drag(x1, y1, x2, y2, SWIPE_MS) }
        return if (moved) Outcome(true) else Outcome(false, "it does not scroll ${dir.name.lowercase()} any further")
    }

    /** One look and one scroll at a time, first down and then back up, without a model call for each. */
    suspend fun find(start: LiveScreen, text: String): Outcome {
        // The whole name has to be there. "Brightness" is not "Adaptive brightness".
        val met = LinkedHashSet<String>()
        fun LiveScreen.hit(): Element? {
            screen.elements.filter { it.role != "list" && (it.clickable || it.checkable) && it.label.isNotBlank() }.forEach { met += it.label.substringBefore(" · ").take(40) }
            return screen.elements.firstOrNull { it.role != "list" && Names.sought(text, it.label) }
        }
        var live = start
        live.hit()?.let { return Outcome(true, "“${it.label.take(60)}” is on the screen") }
        for (dir in listOf(Dir.Down, Dir.Up)) {
            for (turn in 0 until 14) {
                currentCoroutineContext().ensureActive()
                val before = live.screen.fingerprint
                if (!scroll(live, null, dir).ok) break
                var now = service.look()
                for (i in 0 until 8) { if (now.screen.fingerprint != before) break; delay(40); now = service.look() }
                live = now
                if (now.screen.fingerprint == before) break
                if (now.hit() != null) {
                    delay(250) // Lets the list come to rest, so that its numbers hold.
                    service.look().hit()?.let { return Outcome(true, "“${it.label.take(60)}” is on the screen now") }
                }
            }
        }
        return Outcome(false, "“$text” is nowhere in this list, from top to bottom. If this is the right page, Android is hiding it from you. Do not use another control in its place. The list has: ${met.take(45).joinToString()}")
    }

    suspend fun swipe(live: LiveScreen, a: Act.Swipe): Outcome {
        val s = live.screen.size
        fun px(v: Int) = s.left + s.width * v / 1000
        fun py(v: Int) = s.top + s.height * v / 1000
        onTouch(px(a.x1), py(a.y1), px(a.x2), py(a.y2))
        return if (drag(px(a.x1), py(a.y1), px(a.x2), py(a.y2), SWIPE_MS)) Outcome(true) else Outcome(false, "the swipe was interrupted")
    }

    fun global(action: Int): Outcome = Outcome(service.performGlobalAction(action))

    /** Runs [action] and reports whether the app reacted within a moment. */
    private suspend fun didSomething(before: Int, action: suspend () -> Boolean): Boolean {
        val count = service.eventCount
        if (!action()) return false
        val end = SystemClock.uptimeMillis() + REACT_MS
        while (SystemClock.uptimeMillis() < end) {
            if (service.eventCount != count) return true
            delay(16)
        }
        return service.look().screen.fingerprint != before
    }

    private suspend fun touch(x: Int, y: Int, ms: Long) = clearWay {
        dispatch(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, ms)
    }

    private suspend fun drag(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) = clearWay {
        dispatch(Path().apply { moveTo(x1.toFloat(), y1.toFloat()); lineTo(x2.toFloat(), y2.toFloat()) }, ms)
    }

    private suspend fun dispatch(path: Path, ms: Long): Boolean = suspendCancellableCoroutine { cont ->
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }
        if (!service.dispatchGesture(gesture, callback, null) && cont.isActive) cont.resume(false)
    }

    private fun missing(id: Int) = Outcome(false, "element $id is not on this screen")

    companion object {
        private const val SLIDE_MS = 380L
        const val TAP_MS = 60L
        private const val LONG_MS = 650L
        private const val SWIPE_MS = 260L
        private const val REACT_MS = 450L

        fun Element.name() = if (label.isNotBlank()) "\"${label.take(40)}\"" else "$role $id"
    }
}
