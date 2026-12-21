package io.github.anugrah55.agent

import android.os.SystemClock
import kotlinx.coroutines.delay

/** Waits until apps stop reporting changes, instead of sleeping for a fixed time. */
object Settle {
    /** [quiet]: how long the screen must be still. [first]: how long to wait for any change at all. */
    data class Pace(val quiet: Long, val first: Long, val limit: Long)

    private val Quick = Pace(quiet = 120, first = 120, limit = 700)
    private val Normal = Pace(quiet = 200, first = 350, limit = 1800)
    private val Launch = Pace(quiet = 320, first = 1500, limit = 4000)

    fun paceFor(act: Act) = when (act) {
        is Act.TypeText, is Act.SetValue -> Quick
        is Act.OpenApp, is Act.OpenSettings, is Act.Search, is Act.WhatsApp, is Act.Dial, is Act.Maps,
        is Act.SetAlarm, is Act.SetTimer, is Act.Submit -> Launch
        else -> Normal
    }

    suspend fun after(service: AgentService, act: Act, eventsBefore: Long) = until(service, paceFor(act), eventsBefore)

    suspend fun until(service: AgentService, pace: Pace, eventsBefore: Long) {
        val start = SystemClock.uptimeMillis()
        while (true) {
            val now = SystemClock.uptimeMillis()
            val changed = service.eventCount != eventsBefore
            if (now - start >= pace.limit) return
            if (!changed && now - start >= pace.first) return
            if (changed && now - service.lastEventAt >= pace.quiet) return
            delay(20)
        }
    }
}
