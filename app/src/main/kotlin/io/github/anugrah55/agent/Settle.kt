package io.github.anugrah55.agent

import android.os.SystemClock
import kotlinx.coroutines.delay

/** Waits until the screen has stopped changing, instead of sleeping for a fixed time. */
object Settle {
    /**
     * [first]: how long to wait for any change at all. [quiet]: no reports for this long means still.
     * [steady]: new content that reads the same for this long is still too, even while an animation keeps
     * reporting changes, as Samsung's launcher does ten times a second.
     */
    data class Pace(val first: Long, val quiet: Long, val steady: Long, val limit: Long)

    private val Quick = Pace(first = 100, quiet = 100, steady = 60, limit = 500)
    private val Normal = Pace(first = 350, quiet = 180, steady = 120, limit = 1500)
    private val Launch = Pace(first = 1500, quiet = 300, steady = 200, limit = 4000)

    fun paceFor(act: Act) = when (act) {
        is Act.TypeText, is Act.SetValue -> Quick
        is Act.OpenApp, is Act.OpenSettings, is Act.Search, is Act.WhatsApp, is Act.Dial, is Act.Maps,
        is Act.SetAlarm, is Act.SetTimer, is Act.Submit -> Launch
        else -> Normal
    }

    /** Returns the settled screen, so the next step need not read it again. */
    suspend fun after(service: AgentService, act: Act, eventsBefore: Long, before: Int?): LiveScreen {
        val pace = paceFor(act)
        val start = SystemClock.uptimeMillis()
        var last: LiveScreen? = null
        var since = start
        var sampledAt = 0L
        while (true) {
            delay(16)
            val now = SystemClock.uptimeMillis()
            if (now - start >= pace.limit) break
            if (service.eventCount == eventsBefore) { if (now - start >= pace.first) break else continue }
            if (now - sampledAt < SAMPLE_MS) continue
            if (now - service.lastEventAt >= pace.quiet) {
                // Silence on the old screen can also mean that the new one has not started to open.
                val quiet = service.look()
                if (quiet.screen.fingerprint != before && quiet.screen.elements.size > 1 || now - start >= pace.first) return quiet
                sampledAt = now
                continue
            }
            sampledAt = now
            val seen = service.look()
            val same = last?.screen?.fingerprint == seen.screen.fingerprint
            if (!same) since = now
            last = seen
            // A splash screen is steady as well, but has nothing on it.
            val loaded = seen.screen.elements.size > 1
            val enough = if (seen.screen.fingerprint == before) UNCHANGED_MS else pace.steady
            if (same && loaded && now - since >= enough) return seen
        }
        return service.look()
    }

    private const val SAMPLE_MS = 50L
    private const val UNCHANGED_MS = 500L
}
