package io.github.anugrah55.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CompletableDeferred

/** Opened by the assistant gesture or side key. It starts Eevee over the current app and vanishes. */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val service = AgentService.live.value
        finish()
        if (service == null) startActivity(Intent(this, MainActivity::class.java)) else service.beginSoon()
    }
}

/** The Quick Settings tile. */
class StartTile : TileService() {
    override fun onStartListening() {
        qsTile?.apply { state = if (AgentService.live.value != null) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE; updateTile() }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        // Opening the see-through activity is also what closes the shade.
        val intent = Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(intent)
    }
}

/** Shows Android's contacts question the first time a task names a person. */
class ContactsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), 1)
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        finish()
    }

    override fun onDestroy() {
        if (isFinishing) waiting?.complete(has(Manifest.permission.READ_CONTACTS))
        super.onDestroy()
    }

    companion object {
        private var waiting: CompletableDeferred<Boolean>? = null

        suspend fun ask(service: AgentService): Boolean {
            val answer = CompletableDeferred<Boolean>()
            waiting = answer
            service.startActivity(Intent(service, ContactsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY))
            return answer.await()
        }
    }
}
