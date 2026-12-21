package io.github.anugrah55.agent

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Tint {
    val Ink = Color(0xFF15233B)
    val InkSoft = Color(0xFF24365A)
    val Marigold = Color(0xFFFFB020)
    val Paper = Color(0xFFF4F6F8)
    val Good = Color(0xFF1D8A57)
    val Stop = Color(0xFFE05252)
}

private val Light = lightColorScheme(
    primary = Tint.Ink, onPrimary = Color.White,
    secondary = Tint.Marigold, onSecondary = Tint.Ink,
    background = Tint.Paper, onBackground = Tint.Ink,
    surface = Color.White, onSurface = Tint.Ink,
    surfaceVariant = Color(0xFFE8EDF2), onSurfaceVariant = Color(0xFF51617A),
    outline = Color(0xFFCBD4DE), error = Color(0xFFB93838),
)

private val Dark = darkColorScheme(
    primary = Tint.Marigold, onPrimary = Tint.Ink,
    secondary = Tint.Marigold, onSecondary = Tint.Ink,
    background = Color(0xFF0D1626), onBackground = Color(0xFFE9EEF5),
    surface = Color(0xFF182640), onSurface = Color(0xFFE9EEF5),
    surfaceVariant = Color(0xFF223353), onSurfaceVariant = Color(0xFFA7B5CA),
    outline = Color(0xFF3A4C6E), error = Color(0xFFFF8B8B),
)

@Composable
fun EeveeTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}

object Type {
    val Title = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.4).sp)
    val Heading = TextStyle(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    val Body = TextStyle(fontSize = 16.sp, lineHeight = 23.sp)
    val Label = TextStyle(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium)
    val Small = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
}

enum class Mood { Idle, Listening, Thinking, Acting, Waiting }

/**
 * The mark: two lowercase e's that double as eyes. They roll while thinking, open wider with the
 * voice while listening, and one of them winks while waiting for the owner.
 */
@Composable
fun EyesMark(mood: Mood, size: Dp, left: Color, right: Color, modifier: Modifier = Modifier, level: Float = 0f) {
    val loop = rememberInfiniteTransition(label = "eyes")
    val roll by loop.animateFloat(0f, 360f, infiniteRepeatable(tween(1500, easing = LinearEasing)), label = "roll")
    val sway by loop.animateFloat(-14f, 14f, infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "sway")
    val wink by loop.animateFloat(
        1f, 1f,
        infiniteRepeatable(keyframes { durationMillis = 2200; 1f at 0; 1f at 1700; 0.12f at 1850; 1f at 2000 }),
        label = "wink",
    )
    val open by animateFloatAsState(if (mood == Mood.Listening) 0.92f + level.coerceIn(0f, 1f) * 0.22f else 1f, tween(90), label = "open")
    Canvas(modifier.size(width = size * 1.9f, height = size)) {
        val d = this.size.height
        val turn = when (mood) {
            Mood.Thinking -> roll
            Mood.Acting -> sway
            else -> 0f
        }
        e(Offset(d * 0.5f, d * 0.5f), d * 0.72f * open, left, turn, 1f)
        e(Offset(d * 1.4f, d * 0.5f), d * 0.72f * open, right, if (mood == Mood.Thinking) -turn else turn, if (mood == Mood.Waiting) wink else 1f)
    }
}

private fun DrawScope.e(center: Offset, d: Float, color: Color, turn: Float, open: Float) {
    val stroke = d * 0.19f
    val r = d / 2
    rotate(turn, center) {
        drawLine(color, Offset(center.x - r, center.y), Offset(center.x + r, center.y), stroke, StrokeCap.Round)
        drawArc(
            color, startAngle = 0f, sweepAngle = -312f, useCenter = false,
            topLeft = Offset(center.x - r, center.y - r * open), size = Size(d, d * open),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

enum class Weight { Main, Quiet, Danger }

@Composable
fun Action(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, weight: Weight = Weight.Main, enabled: Boolean = true, tight: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val (back, front) = when (weight) {
        Weight.Main -> c.primary to c.onPrimary
        Weight.Quiet -> c.surfaceVariant to c.onSurface
        Weight.Danger -> c.error.copy(alpha = 0.14f) to c.error
    }
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) back else c.surfaceVariant)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = if (tight) 4.dp else 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, maxLines = if (tight) 1 else Int.MAX_VALUE, style = if (tight) Type.Small.copy(fontWeight = FontWeight.Medium) else Type.Label, color = if (enabled) front else c.onSurfaceVariant)
    }
}

@Composable
fun Line(title: String, note: String? = null, onClick: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth()
            .let { if (onClick != null) it.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick) else it }
            .heightIn(min = 52.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Type.Label, color = MaterialTheme.colorScheme.onSurface)
            if (note != null) Text(note, style = Type.Small, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        end()
    }
}

@Composable
fun Toggle(title: String, note: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    Line(title, note, onClick = { onChange(!on) }) {
        Switch(
            checked = on, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Tint.Marigold, checkedThumbColor = Tint.Ink,
                uncheckedBorderColor = MaterialTheme.colorScheme.outline,
            ),
        )
    }
}
