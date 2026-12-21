package io.github.anugrah55.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** What still needs switching on, read fresh each time the app comes to the front. */
data class SetupState(
    val service: Boolean,
    val notifications: Boolean,
    val microphone: Boolean,
    val battery: Boolean,
    val key: Boolean,
) {
    /** Typing a task works with only these two. */
    val ready get() = service && key
    val complete get() = service && notifications && microphone && battery && key

    companion object {
        fun read(context: Context, hasKey: Boolean) = SetupState(
            service = AgentService.live.value?.connected == true,
            notifications = context.has(Manifest.permission.POST_NOTIFICATIONS) || Build.VERSION.SDK_INT < 33,
            microphone = context.has(Manifest.permission.RECORD_AUDIO),
            battery = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
            key = hasKey,
        )
    }
}

fun Context.has(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

fun Context.openSettings(action: String, data: Uri? = null) {
    val intent = Intent(action, data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@SuppressLint("BatteryLife") // Sideloaded only. The service must keep running between tasks.
@Composable
fun SetupSteps(state: SetupState, onKeys: () -> Unit, onChanged: () -> Unit) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onChanged() }
    val app = Uri.parse("package:${context.packageName}")
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Step(1, "Let Eevee read and tap", state.service) {
            Body("In Accessibility settings, open Installed apps, choose Eevee and turn it on.")
            Action("Open Accessibility settings", { context.openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) })
            Body("If Android says the setting is restricted, open App info, tap ⋮ at the top right and choose Allow restricted settings. Then try again. The ⋮ option only appears after Android has blocked you once.")
            Action("Open App info", { context.openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app) }, weight = Weight.Quiet)
        }
        Step(2, "Add a free AI key", state.key) {
            Body("Eevee has no server of its own. It uses your free key from an AI provider, starting with Groq.")
            Action("Add a key", onKeys)
        }
        Step(3, "Allow notifications", state.notifications) {
            Body("While a task runs, a notification gives you a Stop button.")
            Action("Allow notifications", { if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS) })
        }
        Step(4, "Allow the microphone", state.microphone) {
            Body("Only needed to speak your tasks. Skip it if you would rather type.")
            Action("Allow microphone", { ask.launch(Manifest.permission.RECORD_AUDIO) })
        }
        Step(5, "Keep Eevee awake", state.battery) {
            Body("Battery saving can switch Eevee off in the background. This exempts it.")
            Action("Change battery setting", { context.openSettings(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app) })
        }
    }
}

/** Said before anything is switched on. */
@Composable
fun WhatLeaves() = Card {
    Text("What leaves your phone", style = Type.Heading, color = MaterialTheme.colorScheme.onSurface)
    Body("While a task runs, the text on your screen goes to the AI provider whose key you add, and sometimes a picture of the screen too. That can include private messages, and free plans can have weaker privacy, so read the provider's terms.")
    Body("Nothing else is sent, unless you switch on online speech on a phone that cannot turn speech into text by itself. There is no Eevee server and no tracking. Pictures are never saved. History stays here and clears with one tap.")
}

@Composable
private fun Step(number: Int, title: String, done: Boolean, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Card {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(if (done) Tint.Good else c.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (done) "✓" else "$number", style = Type.Small, color = if (done) Color.White else c.onSurface)
            }
            Text(title, style = Type.Heading, color = c.onSurface)
        }
        if (!done) content()
    }
}

@Composable
fun Body(text: String) = Text(text, style = Type.Body, color = MaterialTheme.colorScheme.onSurfaceVariant)
