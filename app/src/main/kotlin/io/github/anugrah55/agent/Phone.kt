package io.github.anugrah55.agent

import android.os.SystemClock

/** Connects the agent loop to the real screen. */
class Phone(private val service: AgentService) : Device {
    @Volatile private var live: LiveScreen? = null

    /** When [live] was read while waiting for the screen to settle, so the next look can reuse it. */
    @Volatile private var settledAt = 0L

    override fun look(): Screen {
        val recent = live?.takeIf { SystemClock.uptimeMillis() - settledAt < 60 }
        return (recent ?: service.look().also { live = it }).screen
    }

    override suspend fun perform(act: Act): Outcome = service.perform(act, live ?: service.look().also { live = it })

    override val changes get() = service.eventCount

    override suspend fun settle(act: Act, changesBefore: Long) {
        live = Settle.after(service, act, changesBefore, live?.screen?.fingerprint)
        settledAt = SystemClock.uptimeMillis()
    }

    override val facts get() = Facts.read(service)
    override suspend fun photo(screen: Screen): String? = Camera.shoot(service, screen, live?.windowId ?: -1)
}
