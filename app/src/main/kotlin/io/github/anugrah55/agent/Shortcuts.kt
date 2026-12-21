package io.github.anugrah55.agent

import android.app.AlarmManager
import android.app.SearchManager
import android.content.Intent
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Process
import android.provider.AlarmClock
import android.provider.Settings
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class App(val name: String, val pkg: String)

/** Jumps straight to where a task happens, instead of tapping through menus. */
class Shortcuts(private val service: AgentService) {
    private val people = People(service)
    private var apps: List<App> = emptyList()

    /** Set by the service. Shows the system permission box and reports the answer. */
    var askForContacts: suspend () -> Boolean = { false }

    fun installedApps(): List<App> {
        if (apps.isEmpty()) refreshApps()
        return apps
    }

    fun refreshApps() {
        apps = service.getSystemService(LauncherApps::class.java).getActivityList(null, Process.myUserHandle())
            .map { App(it.label.toString(), it.applicationInfo.packageName) }.distinctBy { it.pkg }
    }

    fun appNames(): List<String> = installedApps().map { it.name }

    /** True only for the exact name of an installed app. */
    fun isApp(name: String) = installedApps().any { Match.fold(it.name) == Match.fold(name) }

    fun findApp(name: String): App? {
        val best = installedApps().map { Match.score(name, it.name) to it }.filter { it.first >= 66 }.maxByOrNull { it.first }?.second
        return best ?: installedApps().firstOrNull { it.pkg.substringAfterLast('.').equals(Match.fold(name).replace(" ", ""), true) }
    }

    suspend fun run(act: Act): Outcome = when (act) {
        is Act.OpenApp -> openApp(act.name)
        is Act.OpenSettings -> openSettings(act)
        is Act.SetAlarm -> alarm(act)
        is Act.SetTimer -> start(
            Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, act.seconds)
                .putExtra(AlarmClock.EXTRA_MESSAGE, act.label).putExtra(AlarmClock.EXTRA_SKIP_UI, true),
            "timer started",
        )
        is Act.Search -> search(act)
        is Act.Maps -> maps(act.query)
        is Act.WhatsApp -> whatsApp(act)
        is Act.Dial -> dial(act.who)
        else -> Outcome(false, "not a shortcut")
    }

    private fun openApp(name: String): Outcome {
        val app = findApp(name) ?: return Outcome(false, "no installed app is called \"$name\"")
        if (app.pkg == service.packageName) return Outcome(false, "that is this assistant")
        val intent = service.packageManager.getLaunchIntentForPackage(app.pkg) ?: return Outcome(false, "${app.name} cannot be opened")
        return start(intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), "opened ${app.name}")
    }

    private fun openSettings(act: Act.OpenSettings): Outcome {
        if (act.app.isNotBlank()) {
            val app = findApp(act.app) ?: return Outcome(false, "no installed app is called \"${act.app}\"")
            val intent = if (act.page.startsWith("notif")) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.pkg)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}"))
            }
            return start(intent.addFlags(FRESH), "opened ${act.page} settings for ${app.name}")
        }
        val action = PAGES[act.page] ?: PAGES.entries.firstOrNull { Match.score(act.page, it.key) >= 70 }?.value
            ?: return start(Intent(Settings.ACTION_SETTINGS).addFlags(FRESH), "opened the main settings page, there is no direct link to ${act.page}")
        if (action == Settings.ACTION_INTERNAL_STORAGE_SETTINGS) {
            // Samsung's storage page only passes the request on, in a way that makes Android ask which app to use.
            val direct = Intent("com.sec.android.app.myfiles.RUN_STORAGE_ANALYSIS").setPackage("com.sec.android.app.myfiles")
            if (direct.resolveActivity(service.packageManager) != null) return start(direct.addFlags(FRESH), "opened storage settings")
        }
        val page = Intent(action).addFlags(FRESH)
        // Other apps can claim the same page, and then Android asks which one to use.
        val own = Intent(page).setPackage("com.android.settings")
        return start(if (own.resolveActivity(service.packageManager) != null) own else page, "opened ${act.page} settings")
    }

    private suspend fun alarm(act: Act.SetAlarm): Outcome {
        val now = LocalDateTime.now()
        val time = LocalTime.of(act.hour, act.minute)
        val next = if (time > now.toLocalTime()) now.toLocalDate() else now.toLocalDate().plusDays(1)
        var wanted = wantedDate(act.day, now.toLocalDate()) ?: next
        if (smallHours(act.day, now, time)) {
            val picked = pickedDay ?: return Outcome(false, choice = Choice(
                "It is already past midnight. Which day do you mean?",
                listOf("Today, ${now.format(WEEKDAY)}, in ${span(now, LocalDateTime.of(next, time))}", now.plusDays(1).format(WEEKDAY)),
            ) { pickedDay = now.toLocalDate().plusDays(it.toLong()) })
            pickedDay = null
            wanted = picked
        }
        if (wanted < next) return Outcome(false, "$time has already passed on that day. Ask the owner which day they mean")
        if (wanted != next) {
            return ClockEditor(service).add(time, wanted)
                ?: Outcome(false, "this clock app has to be set by hand. Open its alarms, add a new alarm for $time, set its date to $wanted, check both and save. Do not change another alarm")
        }
        val sent = start(alarmIntent(act, skipUi = true), "")
        if (!sent.ok) return sent
        val due = LocalDateTime.of(next, time)
        val label = "alarm set for ${due.format(DateTimeFormatter.ofPattern("h:mm a, EEEE d MMMM"))}"
        repeat(12) {
            delay(120)
            val shown = service.getSystemService(AlarmManager::class.java).nextAlarmClock?.triggerTime ?: return@repeat
            if (java.time.Instant.ofEpochMilli(shown).atZone(ZoneId.systemDefault()).toLocalDateTime().withSecond(0).withNano(0) == due) {
                return Outcome(true, label, verified = true)
            }
        }
        return Outcome(true, "$label, but another alarm rings first so it is not confirmed yet")
    }

    private var pickedDay: LocalDate? = null

    private fun span(from: LocalDateTime, to: LocalDateTime): String {
        val m = java.time.Duration.between(from, to).toMinutes() + 1
        return listOfNotNull("${m / 60} h".takeIf { m >= 60 }, "${m % 60} min".takeIf { m % 60 > 0 }).joinToString(" ")
    }

    private fun alarmIntent(act: Act.SetAlarm, skipUi: Boolean) = Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, act.hour).putExtra(AlarmClock.EXTRA_MINUTES, act.minute)
        .putExtra(AlarmClock.EXTRA_MESSAGE, act.label).putExtra(AlarmClock.EXTRA_SKIP_UI, skipUi)

    private fun search(act: Act.Search): Outcome {
        val q = Uri.encode(act.query)
        val where = act.where
        return when {
            "youtube" in where -> view("https://www.youtube.com/results?search_query=$q", "com.google.android.youtube", "searched YouTube")
            "play" in where -> view("market://search?q=$q&c=apps", "com.android.vending", "searched the Play Store")
            "map" in where -> maps(act.query)
            "spotify" in where -> view("spotify:search:$q", "com.spotify.music", "searched Spotify")
            where in setOf("web", "google", "chrome", "internet", "browser") ->
                view("https://www.google.com/search?q=$q", "com.android.chrome", "searched the web")
                    .let { if (it.ok) it else start(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, act.query), "searched the web") }
            else -> openApp(where).let { if (it.ok) it.copy(note = "opened $where, now search inside it") else it }
        }
    }

    private suspend fun whatsApp(act: Act.WhatsApp): Outcome {
        val without = people.notOnWhatsApp()
        var person: Person? = null
        val opened = withPerson(act.contact, without) { p ->
            person = p
            view("https://wa.me/${digits(p)}?text=${Uri.encode(act.text)}", "com.whatsapp", "opened the WhatsApp chat with ${p.name} and filled in the message. It is not sent yet")
        }
        val p = person ?: return if (without.isEmpty() || opened.choice != null) opened else opened.copy(note = "${opened.note}, or their number is not on WhatsApp")
        if (!opened.ok) return opened
        repeat(25) {
            delay(120)
            val shown = service.look().screen
            if (!shown.pkg.startsWith("com.whatsapp")) return@repeat
            if (shown.elements.any { it.editable && it.value.isNotBlank() }) return opened
            // WhatsApp names the number in a dialog when nobody has registered it, in whatever language.
            if (shown.elements.size < 6 && shown.elements.any { it.role == "text" && it.label.filter(Char::isDigit).endsWith(digits(p).takeLast(8)) }) {
                service.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                people.addNotOnWhatsApp(p)
                DebugHooks.log("a number ending ${digits(p).takeLast(2)} is not on WhatsApp")
                return if (people.find(act.contact, people.notOnWhatsApp()) is Lookup.NotFound) Outcome(false, "${p.name}'s number is not on WhatsApp. Tell the owner and stop") else whatsApp(act)
            }
        }
        return Outcome(false, "WhatsApp did not open the chat with ${p.name}")
    }

    private fun digits(p: Person) = people.international(p.number).filter(Char::isDigit)

    private suspend fun dial(who: String): Outcome = withPerson(who) { p ->
        start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", p.number, null)), "the dialer shows ${p.name}. Nobody has been called yet")
    }

    private suspend fun withPerson(who: String, without: Set<String> = emptySet(), use: (Person) -> Outcome): Outcome {
        var found = people.find(who, without)
        if (found is Lookup.NoPermission && askForContacts()) found = people.find(who, without)
        return when (found) {
            is Lookup.Found -> use(found.person)
            is Lookup.Several -> Outcome(false, "several contacts match \"$who\"", choice = Choice(
                "Which “$who” do you mean? I'll remember it.",
                found.people.map { "${it.name}, ${it.kind} ending ${it.number.filter(Char::isDigit).takeLast(2)}" },
            ) { people.remember(who, found.people[it]) })
            Lookup.NotFound -> Outcome(false, "no contact is called \"$who\"")
            Lookup.NoPermission -> Outcome(false, "contacts access was not allowed, so open the app and search for \"$who\" there")
        }
    }

    /** Names Google Maps when it is there, so Android does not stop to ask which app to use. */
    private fun maps(query: String): Outcome {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(query)))
        val google = start(Intent(intent).setPackage("com.google.android.apps.maps"), "searched maps")
        return if (google.ok) google else start(intent, "searched maps")
    }

    private fun view(url: String, pkg: String, note: String): Outcome = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg), note)

    fun start(intent: Intent, note: String): Outcome = runCatching {
        service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Outcome(true, note)
    }.getOrElse { Outcome(false, "this phone has no app for that") }

    companion object {
        // Without this, Settings shows the page it was left on for a moment, and that page gets read.
        private const val FRESH = Intent.FLAG_ACTIVITY_CLEAR_TASK

        val PAGES = mapOf(
            "main" to Settings.ACTION_SETTINGS,
            "display" to Settings.ACTION_DISPLAY_SETTINGS,
            "wifi" to Settings.ACTION_WIFI_SETTINGS,
            "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
            "sound" to Settings.ACTION_SOUND_SETTINGS,
            "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
            "power saving" to Settings.ACTION_BATTERY_SAVER_SETTINGS,
            "apps" to Settings.ACTION_APPLICATION_SETTINGS,
            "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
            "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
            "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
            "date" to Settings.ACTION_DATE_SETTINGS,
            "language" to Settings.ACTION_LOCALE_SETTINGS,
            "keyboard" to Settings.ACTION_INPUT_METHOD_SETTINGS,
            "airplane mode" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
            "mobile data" to Settings.ACTION_DATA_USAGE_SETTINGS,
            "hotspot" to Settings.ACTION_WIRELESS_SETTINGS,
            "nfc" to Settings.ACTION_NFC_SETTINGS,
            "notifications" to "android.settings.NOTIFICATION_SETTINGS",
            "do not disturb" to "android.settings.ZEN_MODE_SETTINGS",
            "security" to Settings.ACTION_SECURITY_SETTINGS,
            "about phone" to Settings.ACTION_DEVICE_INFO_SETTINGS,
            "software update" to "android.settings.SYSTEM_UPDATE_SETTINGS",
        )

        /** Null means the next time the clock shows that hour. */
        private val WEEKDAY = DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.ENGLISH)

        /** After midnight, "tomorrow at 6:30" often means the morning that is about to come. */
        fun smallHours(day: String, now: LocalDateTime, time: LocalTime) = day == "tomorrow" && now.hour < 5 && time > now.toLocalTime()

        fun wantedDate(day: String, today: LocalDate): LocalDate? = when (day) {
            "" -> null
            "today", "tonight" -> today
            "tomorrow" -> today.plusDays(1)
            else -> java.time.DayOfWeek.entries.firstOrNull { it.name.startsWith(day.uppercase()) && day.length >= 3 }
                ?.let { d -> (0L..6L).map(today::plusDays).first { it.dayOfWeek == d } }
                ?: runCatching { LocalDate.parse(day) }.getOrNull()
        }
    }
}
