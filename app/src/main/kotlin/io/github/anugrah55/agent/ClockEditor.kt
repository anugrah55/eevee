package io.github.anugrah55.agent

import android.content.Intent
import android.provider.AlarmClock
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Sets an alarm for a later date in the clock app's own editor. Android's alarm link names only a time, and Samsung's
 * clock saves it for the next time the clock shows it, so the link would set the wrong day.
 */
class ClockEditor(private val service: AgentService) {
    /** Null when this clock app looks different, and nothing has been saved then. */
    suspend fun add(time: LocalTime, date: LocalDate): Outcome? {
        val opened = service.shortcuts.start(Intent(AlarmClock.ACTION_SHOW_ALARMS), "")
        if (!opened.ok) return null
        if (!tap { it.role == "button" && it.label.equals("Add alarm", true) }) return null
        if (wait { hour(it) != null && minute(it) != null } == null) return null

        val half = if (time.hour < 12) "AM" else "PM"
        val shown = service.look().screen
        if (shown.elements.none { it.viewId == PICKER && it.value == half }) {
            // A clock that runs on 24 hours has no such button.
            if (shown.elements.any { it.viewId == PICKER && it.value in setOf("AM", "PM") } && !tap { it.label == half }) return null
        }
        val twelve = service.look().screen.elements.any { it.viewId == PICKER && it.value in setOf("AM", "PM") }
        val h = if (twelve) (time.hour + 11) % 12 + 1 else time.hour
        if (!enter(h, ::hour) || !enter(time.minute, ::minute)) return null

        if (!tap { it.role == "button" && it.label.startsWith("Set date", true) }) return null
        val day = date.format(DAY)
        if (wait { s -> s.elements.any { it.label.equals("Next month", true) } } == null) return null
        for (month in 0..12) {
            if (wait(500) { s -> s.elements.any { it.label == day } } != null) break
            if (month == 12 || !tap { it.label.equals("Next month", true) }) return null
        }
        if (!tap { it.label == day } || !tap { it.role == "button" && it.label.equals("Done", true) }) return null

        // Everything is read back before saving, so a slip in any step can not leave a wrong alarm behind.
        val right = wait { s ->
            number(hour(s)) == h && number(minute(s)) == time.minute && s.elements.any { date.format(MONTH_DAY) in it.label } &&
                (!twelve || s.elements.any { it.viewId == PICKER && it.value == half })
        }
        if (right == null) { DebugHooks.log("the clock editor shows something else, so nothing was saved"); return null }
        if (!tap { it.role == "button" && it.label.equals("Save", true) }) return null

        val label = "${if (time.minute == 0) time.format(FULL) else time.format(ROW)}, $day".substringBeforeLast(',')
        val saved = wait(1500) { s -> s.elements.any { row(it, label) } } ?: run {
            service.hands.find(service.look(), label)
            wait(300) { s -> s.elements.any { row(it, label) } }
        }
        val said = "alarm set for ${time.format(CLOCK)}, ${date.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH))}"
        return if (saved != null) Outcome(true, said, verified = true) else Outcome(true, "$said, but it is not confirmed. Look for it in the alarm list")
    }

    private fun row(e: Element, label: String) = e.checkable && e.checked && label in e.label

    private fun hour(s: Screen) = s.elements.firstOrNull { it.viewId == PICKER && it.value.endsWith("Hour") }
    private fun minute(s: Screen) = s.elements.firstOrNull { it.viewId == PICKER && it.value.endsWith("Minute") }
    private fun number(e: Element?) = e?.value?.substringBefore(',')?.trim()?.toIntOrNull()

    private suspend fun enter(value: Int, field: (Screen) -> Element?): Boolean {
        if (number(field(service.look().screen)) == value) return true
        var live = service.look()
        if (!service.hands.tap(live, field(live.screen)?.id ?: return false).ok) return false
        wait(600) { field(it)?.focused == true } ?: return false
        live = service.look()
        val id = field(live.screen)?.id ?: return false
        if (!service.hands.type(live, id, "%02d".format(Locale.ENGLISH, value)).ok) return false
        live = service.look()
        service.hands.submit(live, field(live.screen)?.id ?: return false)
        return wait { number(field(it)) == value } != null
    }

    private suspend fun tap(which: (Element) -> Boolean): Boolean {
        wait { s -> s.elements.any { which(it) && it.enabled } } ?: return false
        val live = service.look()
        return service.hands.tap(live, live.screen.elements.firstOrNull { which(it) && it.enabled }?.id ?: return false).ok
    }

    private suspend fun wait(ms: Long = 1800, until: (Screen) -> Boolean): Screen? {
        repeat((ms / 60).toInt().coerceAtLeast(1)) {
            service.look().screen.takeIf(until)?.let { return it }
            delay(60)
        }
        return null
    }

    private companion object {
        const val PICKER = "numberpicker_input"
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.ENGLISH)
        val MONTH_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH)
        val ROW: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
        val FULL: DateTimeFormatter = DateTimeFormatter.ofPattern("h a", Locale.ENGLISH) // Samsung writes "2 AM".
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    }
}
