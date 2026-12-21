package io.github.anugrah55.agent

import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The pill, its cards, and the marks that show where Eevee touches. */
class Overlay(private val service: AgentService) : LifecycleOwner, SavedStateRegistryOwner {
    private val windows = service.getSystemService(WindowManager::class.java)
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry

    private class Mark(val x: Int, val y: Int, val toX: Int, val toY: Int)

    private val marks = mutableStateListOf<Mark>()
    private lateinit var card: ComposeView
    private lateinit var paint: ComposeView
    private lateinit var cardAt: LayoutParams
    private var shape = Shape.Pill

    private enum class Shape { Pill, Card, Keyboard, Low }

    fun show() {
        saved.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
        paint = view { Marks(service.session.ui.collectAsState().value) }
        windows.addView(paint, LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply { layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS; gravity = Gravity.TOP or Gravity.START; title = "Eevee marks" })

        card = view { Content() }
        // A touch anywhere outside the card means the owner is using the phone.
        card.setOnTouchListener { _, e ->
            // Taps made through accessibility also arrive here, but with no kind of tool.
            val byHand = e.getToolType(0) == android.view.MotionEvent.TOOL_TYPE_FINGER || e.getToolType(0) == android.view.MotionEvent.TOOL_TYPE_STYLUS
            if (e.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE && byHand && SystemClock.uptimeMillis() > ownTouchUntil) service.session.pause()
            false
        }
        cardAt = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, BASE, PixelFormat.TRANSLUCENT)
            .apply { title = "Eevee"; layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        place(Shape.Pill)
        windows.addView(card, cardAt)
        service.scope.launch {
            service.session.ui.map(::shapeFor).distinctUntilChanged().collect { place(it); update() }
        }
    }

    fun close() {
        registry.currentState = Lifecycle.State.DESTROYED
        runCatching { windows.removeViewImmediate(card) }
        runCatching { windows.removeViewImmediate(paint) }
    }

    fun touched(x: Int, y: Int, toX: Int, toY: Int) { service.scope.launch { marks += Mark(x, y, toX, toY) } }

    fun hideForPhoto(hide: Boolean) { service.scope.launch { card.alpha = if (hide) 0f else 1f; paint.alpha = if (hide) 0f else 1f } }

    /** Until when touches are Eevee's own. */
    @Volatile private var ownTouchUntil = 0L

    /** Lets a gesture pass through the card to the app underneath. */
    suspend fun clearWay(gesture: suspend () -> Boolean): Boolean {
        ownTouchUntil = Long.MAX_VALUE
        withContext(Dispatchers.Main) { cardAt.flags = cardAt.flags or LayoutParams.FLAG_NOT_TOUCHABLE; update() }
        delay(24)
        return try { gesture() } finally {
            ownTouchUntil = SystemClock.uptimeMillis() + 250
            service.scope.launch { cardAt.flags = cardAt.flags and LayoutParams.FLAG_NOT_TOUCHABLE.inv(); update() }
        }
    }

    private fun shapeFor(ui: Ui) = when (ui) {
        Ui.Idle -> Shape.Pill
        Ui.Typing, Ui.Steering, is Ui.Question -> Shape.Keyboard
        // Keeps the note away from the control it points at.
        is Ui.Pointing -> if ((ui.spots.firstNotNullOfOrNull { it.box }?.centerY ?: Int.MAX_VALUE) < windows.maximumWindowMetrics.bounds.height() * 2 / 5) Shape.Low else Shape.Card
        else -> Shape.Card
    }

    private fun place(to: Shape) {
        shape = to
        val bounds = windows.maximumWindowMetrics.bounds
        val dp = service.resources.displayMetrics.density
        cardAt.flags = if (to == Shape.Keyboard) BASE and LayoutParams.FLAG_NOT_FOCUSABLE.inv() else BASE
        cardAt.softInputMode = LayoutParams.SOFT_INPUT_ADJUST_NOTHING or LayoutParams.SOFT_INPUT_STATE_VISIBLE
        if (to == Shape.Pill) {
            cardAt.width = LayoutParams.WRAP_CONTENT
            cardAt.gravity = Gravity.TOP or Gravity.START
            cardAt.x = store("pillX", bounds.width() - (84 * dp).toInt())
            cardAt.y = store("pillY", bounds.height() * 58 / 100)
        } else {
            cardAt.width = minOf(bounds.width() - (20 * dp).toInt(), (420 * dp).toInt())
            cardAt.gravity = (if (to == Shape.Low) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
            cardAt.x = 0
            cardAt.y = ((if (to == Shape.Low) 56 else 40) * dp).toInt()
        }
    }

    private fun store(name: String, fallback: Int) = service.store.plain(name).toIntOrNull() ?: fallback

    private fun update() { runCatching { windows.updateViewLayout(card, cardAt) } }

    private fun drag(dx: Float, dy: Float) {
        val b = windows.maximumWindowMetrics.bounds
        cardAt.x = (cardAt.x + dx.toInt()).coerceIn(0, b.width() - card.width)
        cardAt.y = (cardAt.y + dy.toInt()).coerceIn(0, b.height() - card.height)
        update()
    }

    private fun dropped() { service.store.putPlain("pillX", "${cardAt.x}"); service.store.putPlain("pillY", "${cardAt.y}") }

    private fun view(content: @Composable () -> Unit) = ComposeView(service).apply {
        setViewTreeLifecycleOwner(this@Overlay)
        setViewTreeSavedStateRegistryOwner(this@Overlay)
        setContent { EeveeTheme(dark = true, content = content) }
    }

    // ---- what the owner sees

    @Composable
    private fun Content() {
        val ui by service.session.ui.collectAsState()
        AnimatedContent(ui::class, transitionSpec = { fadeIn(tween(120)) togetherWith fadeOut(tween(60)) }, label = "card") { kind ->
            // The state can move on while the old card is still fading out.
            val now = ui.takeIf { it::class == kind } ?: return@AnimatedContent
            when (now) {
                Ui.Idle -> { val inOwnApp by service.session.inOwnApp.collectAsState(); if (!inOwnApp) Pill() }
                Ui.Typing -> Sheet { Entry("What should I do?", "Start", service.session::submit) }
                is Ui.Listening -> Sheet {
                    Head(Mood.Listening, now.heard.ifBlank { "Listening" }, now.level)
                    Buttons { Action("Type instead", { service.voice.cancel(); service.session.type() }, weight = Weight.Quiet); Action("Cancel", { service.voice.cancel(); service.session.dismiss() }, weight = Weight.Quiet) }
                }
                is Ui.Working -> Sheet {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        EyesMark(if (now.thinking) Mood.Thinking else Mood.Acting, 24.dp, Color.White, Tint.Marigold)
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Type a change") { service.session.typeChange() }) {
                            val hearing by service.session.hearing.collectAsState()
                            Text(if (hearing != null) hearing!!.ifBlank { "Listening for a change" } else now.caption, style = Type.Label, color = Color.White, maxLines = 2)
                            Text(if (hearing != null) "Eevee keeps working meanwhile" else now.task, style = Type.Small, color = Soft, maxLines = 1)
                        }
                        Box(Modifier.size(48.dp).clip(CircleShape).background(Tint.InkSoft).clickable(onClickLabel = "Speak a change", role = Role.Button) { service.session.speakChange() }, contentAlignment = Alignment.Center) {
                            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.ic_mic), "Speak a change", Modifier.size(22.dp))
                        }
                        StopButton()
                    }
                }
                is Ui.Confirm -> Sheet { Confirm(now.gated) }
                is Ui.Offer -> Sheet {
                    Head(Mood.Waiting, now.text)
                    Buttons { Delayed(now.button, 400) { service.session.answer(true) }; Action("No", { service.session.answer(false) }, weight = Weight.Quiet) }
                }
                is Ui.Question -> Sheet { Head(Mood.Waiting, now.text); Entry("Your answer", "Reply") { service.session.answer(it) }; Buttons { Action("Stop", { service.session.stop() }, weight = Weight.Quiet) } }
                is Ui.Pick -> Sheet {
                    Head(Mood.Waiting, now.text)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { now.options.forEachIndexed { i, o -> Delayed(o, 400, Modifier.fillMaxWidth()) { service.session.answer(i) } } }
                    Buttons { Action("Stop", { service.session.stop() }, weight = Weight.Quiet) }
                }
                Ui.Paused -> Sheet {
                    Head(Mood.Waiting, "Paused, because you touched the screen.")
                    Buttons { Action("Stop", { service.stopEverything("pill") }, weight = Weight.Quiet); Action("Carry on", { service.session.resume() }) }
                }
                Ui.Steering -> Sheet { Entry("What should change?", "Send", service.session::tell); Buttons { Action("Never mind", { service.session.resume() }, weight = Weight.Quiet); StopButton() } }
                is Ui.Pointing -> Sheet {
                    Head(Mood.Idle, now.note)
                    Buttons { Action("Do it for me", { service.session.submit("Do that for me now") }, weight = Weight.Quiet); Action("Got it", { service.session.dismiss() }) }
                }
                is Ui.Result -> Sheet {
                    Head(Mood.Idle, now.text)
                    Buttons { Action("Close", { service.session.dismiss() }, weight = Weight.Quiet); Action("New task", { service.begin() }) }
                    if (now.listening) Text("Listening for a follow-up", style = Type.Small, color = Soft)
                    if (now.text.length < 160 && !now.listening) LaunchedEffect(now) { delay(7000); if (service.session.ui.value == now) service.session.dismiss() }
                }
            }
        }
    }

    @Composable
    private fun Pill() = Box(
        Modifier.padding(6.dp).clip(RoundedCornerShape(24.dp)).background(Tint.Ink).border(1.5.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(24.dp))
            .pointerInput(Unit) { detectDragGestures(onDragEnd = ::dropped) { change, by -> change.consume(); drag(by.x, by.y) } }
            .clickable(role = Role.Button) { service.begin() }
            .semantics { contentDescription = "Start Eevee" }
            .padding(horizontal = 12.dp, vertical = 13.dp),
    ) { EyesMark(Mood.Idle, 22.dp, Color.White, Tint.Marigold) }

    @Composable
    private fun Sheet(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) = Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Tint.Ink).border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(24.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), content = content,
    )

    @Composable
    private fun Head(mood: Mood, text: String, level: Float = 0f) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        EyesMark(mood, 24.dp, Color.White, Tint.Marigold, level = level)
        Text(text, Modifier.weight(1f).heightIn(max = 320.dp).verticalScroll(rememberScrollState()), style = Type.Body, color = Color.White)
    }

    @Composable
    private fun Buttons(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End), content = content)

    @Composable
    private fun StopButton() = Box(
        Modifier.clip(RoundedCornerShape(16.dp)).background(Tint.Stop).clickable(role = Role.Button) { service.stopEverything("pill") }
            .heightIn(min = 48.dp).widthIn(min = 64.dp).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) { Text("Stop", style = Type.Label, color = Color.White) }

    @Composable
    private fun Confirm(gated: Gated) {
        Head(Mood.Waiting, gated.title)
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Tint.InkSoft).heightIn(max = 220.dp).verticalScroll(rememberScrollState()).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) { gated.details.forEach { Text(it, style = Type.Body, color = Color.White) } }
        Buttons {
            Action("Don't", { service.session.answer(false) }, weight = Weight.Quiet)
            Delayed(gated.button, UNLOCK_MS) { service.session.answer(true) }
        }
    }

    /** Ignores touches for a moment, so a stray one cannot approve something just as it appears. */
    @Composable
    private fun Delayed(text: String, ms: Long, modifier: Modifier = Modifier, onClick: () -> Unit) {
        var ready by remember(text) { mutableStateOf(false) }
        LaunchedEffect(text) { delay(ms); ready = true }
        Action(text, onClick, modifier, enabled = ready)
    }

    @Composable
    private fun Entry(hint: String, button: String, onSend: (String) -> Unit) {
        var text by remember { mutableStateOf("") }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(60); focus.requestFocus() }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BasicTextField(
                text, { text = it },
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(Tint.InkSoft).padding(14.dp).focusRequester(focus)
                    .onPreviewKeyEvent { e -> (e.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK).also { if (it) service.session.dismiss() } },
                textStyle = Type.Body.copy(color = Color.White), cursorBrush = SolidColor(Tint.Marigold), maxLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onSend(text) }),
                decorationBox = { field -> if (text.isEmpty()) Text(hint, style = Type.Body, color = Soft); field() },
            )
            Action(button, { onSend(text) }, enabled = text.isNotBlank())
        }
        if (service.session.ui.value == Ui.Typing) Buttons { Action("Speak instead", { service.listen() }, weight = Weight.Quiet); Action("Close", { service.session.dismiss() }, weight = Weight.Quiet) }
    }

    @Composable
    private fun Marks(ui: Ui) = Box(Modifier.fillMaxSize()) {
        marks.forEach { m -> key(m) { Ring(m) { marks.remove(m) } } }
        if (ui is Ui.Pointing) Spotlight(ui.spots)
    }

    @Composable
    private fun Ring(m: Mark, onEnd: () -> Unit) {
        val t = remember { Animatable(0f) }
        LaunchedEffect(Unit) { t.animateTo(1f, tween(if (m.x == m.toX && m.y == m.toY) 520 else 700, easing = FastOutSlowInEasing)); onEnd() }
        Canvas(Modifier.fillMaxSize()) {
            val fade = 1f - (t.value - 0.6f).coerceAtLeast(0f) / 0.4f
            val at = Offset(m.x + (m.toX - m.x) * t.value, m.y + (m.toY - m.y) * t.value)
            if (m.x != m.toX || m.y != m.toY) drawLine(Tint.Marigold.copy(alpha = 0.6f * fade), Offset(m.x.toFloat(), m.y.toFloat()), at, 10.dp.toPx(), StrokeCap.Round)
            val r = 12.dp.toPx() + 16.dp.toPx() * t.value
            drawCircle(Tint.Ink.copy(alpha = 0.55f * fade), r, at, style = Stroke(7.dp.toPx()))
            drawCircle(Tint.Marigold.copy(alpha = fade), r, at, style = Stroke(4.dp.toPx()))
        }
    }

    /** Dims everything but the marked controls, and numbers them when there are several. */
    @Composable
    private fun Spotlight(spots: List<Spot>) {
        val boxes = spots.mapIndexedNotNull { i, s -> s.box?.let { (i + 1) to it } }
        if (boxes.isEmpty()) return
        val words = rememberTextMeasurer()
        Canvas(Modifier.fillMaxSize()) {
            val pad = 6.dp.toPx()
            val round = CornerRadius(14.dp.toPx())
            fun at(b: io.github.anugrah55.agent.Box) = Rect(Offset(b.left - pad, b.top - pad), Size(b.width + 2 * pad, b.height + 2 * pad))
            val shade = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, this@Canvas.size))
                boxes.forEach { (_, b) -> addRoundRect(RoundRect(at(b), round)) }
            }
            drawPath(shade, Color.Black.copy(alpha = 0.45f))
            boxes.forEach { (n, b) ->
                val r = at(b)
                drawRoundRect(Tint.Ink, r.topLeft, r.size, round, style = Stroke(7.dp.toPx()))
                drawRoundRect(Tint.Marigold, r.topLeft, r.size, round, style = Stroke(4.dp.toPx()))
                if (spots.size > 1) {
                    val label = words.measure("$n", Type.Label)
                    val c = Offset(r.left + 14.dp.toPx(), r.top)
                    drawCircle(Tint.Marigold, 14.dp.toPx(), c)
                    drawText(label, Tint.Ink, Offset(c.x - label.size.width / 2, c.y - label.size.height / 2))
                }
            }
        }
    }

    companion object {
        private val Soft = Color(0xFFA7B5CA)
        private const val UNLOCK_MS = 900L
        private const val BASE = LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_HARDWARE_ACCELERATED
    }
}
