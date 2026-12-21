package io.github.anugrah55.agent

/** Connects the agent loop to the real screen. */
class Phone(private val service: AgentService) : Device {
    @Volatile private var live: LiveScreen? = null

    override fun look(): Screen = service.look().also { live = it }.screen

    override suspend fun perform(act: Act): Outcome = service.perform(act, live ?: service.look().also { live = it })

    override val changes get() = service.eventCount

    override suspend fun settle(act: Act, changesBefore: Long) = Settle.after(service, act, changesBefore)

    override suspend fun photo(screen: Screen): String? = Camera.shoot(service, screen, live?.windowId ?: -1)
}
