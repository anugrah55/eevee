package io.github.anugrah55.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.launch
import org.json.JSONObject

/** adb entry points for trying single actions. See tools/act.sh. */
class DebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val service = AgentService.live.value ?: return Unit.also { Log.e("EeveeAct", "service is off") }
        when (intent.action) {
            "eevee.LOOK" -> DebugHooks.dump(service)
            "eevee.ACT" -> service.scope.launch {
                val act = runCatching { Act.parse(JSONObject(intent.getStringExtra("json").orEmpty())) }.getOrNull()
                if (act == null) return@launch Unit.also { Log.e("EeveeAct", "cannot read ${intent.getStringExtra("json")}") }
                val live = service.look()
                val events = service.eventCount
                val start = SystemClock.elapsedRealtime()
                val outcome = service.perform(act, live)
                val acted = SystemClock.elapsedRealtime()
                Settle.after(service, act, events)
                val settled = SystemClock.elapsedRealtime()
                Log.i("EeveeAct", "$act -> ok=${outcome.ok} verified=${outcome.verified} note='${outcome.note}' act=${acted - start}ms settle=${settled - acted}ms")
            }
        }
    }
}
