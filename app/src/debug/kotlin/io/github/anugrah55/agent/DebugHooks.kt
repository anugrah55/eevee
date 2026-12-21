package io.github.anugrah55.agent

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Debug builds print the element list to logcat (tag EeveeScreen) whenever the screen settles. */
object DebugHooks {
    fun log(line: String) { Log.i("EeveeRun", line) }
    private var pending: Job? = null
    private var last = 0

    fun connected(service: AgentService) {
        Log.i("Eevee", "service connected")
    }

    fun screenChanged(service: AgentService) {
        pending?.cancel()
        pending = service.scope.launch {
            delay(350)
            dump(service, onlyIfChanged = true)
        }
    }

    fun dump(service: AgentService, onlyIfChanged: Boolean = false) {
        val start = SystemClock.elapsedRealtimeNanos()
        val screen = service.look().screen
        val ms = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
        if (onlyIfChanged && screen.fingerprint == last) return
        last = screen.fingerprint
        Log.i("EeveeScreen", "---- ${screen.elements.size} elements, read in $ms ms")
        screen.describe().lines().forEach { Log.i("EeveeScreen", it) }
    }
}
