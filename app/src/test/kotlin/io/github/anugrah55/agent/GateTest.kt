package io.github.anugrah55.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GateTest {
    private val size = Box(0, 0, 1080, 2340)
    private fun el(role: String, label: String, viewId: String = "", id: Int = 1, top: Int = 1000) =
        Element(id, role, label, Box(0, top, 200, top + 100), viewId = viewId, clickable = role != "text", editable = role == "field", checkable = role == "switch")

    private fun tap(e: Element, pkg: String = "com.shop", vararg more: Element) = Gate.check(Act.Tap(1), Screen(pkg, "App", "", size, listOf(e) + more))

    @Test fun `risky buttons need a yes`() {
        for (label in listOf("Send", "SEND", "Post", "Pay ₹250", "Buy now", "Place order", "Delete", "Delete chat", "Install", "Uninstall", "Share", "Video call", "Call", "Log out", "Allow", "Confirm", "Yes, delete", "Clear data", "भेजें")) {
            assertNotNull(label, tap(el("button", label)))
        }
    }

    @Test fun `icon buttons are judged by their id`() {
        for (id in listOf("send", "send_button", "btnSend", "fab_call", "delete_icon", "buyNow")) assertNotNull(id, tap(el("button", "", id)))
    }

    @Test fun `ordinary controls run freely`() {
        for (label in listOf("Dark", "Search", "Display", "Next", "7", "Wi-Fi", "Navigate up", "Cancel", "Sender", "Payload", "Calls and texts guide", "Sort", "Settings", "Shared albums")) {
            assertNull(label, tap(el("button", label)))
        }
    }

    @Test fun `a chat whose preview mentions a risky word can still be opened`() {
        assertNull(tap(el("item", "Mummy · call me when you reach · 9:41"), "com.whatsapp"))
        assertNull(tap(el("item", "Please send the file and delete the old one before you call me"), "com.whatsapp"))
    }

    @Test fun `the owner sees the app, the person and the message`() {
        val g = tap(
            el("button", "Send", "send", top = 2100), "com.whatsapp",
            el("item", "Mummy", id = 2, top = 100), el("field", "Message", id = 3, top = 2100).copy(value = "running 10 min late"),
        )!!
        assertEquals("Send", g.button)
        assertEquals(listOf("App: App", "To: Mummy", "Text: running 10 min late"), g.details)
    }

    @Test fun `a message under the title bar is never shown as the recipient`() {
        // The bubble starts inside the bar and is much larger than the name, as in a real chat.
        val bubble = Element(2, "item", "Reached home · 8:08 AM · Read", Box(0, 150, 900, 600), clickable = true)
        val name = Element(3, "item", "Mummy", Box(270, 97, 695, 230), viewId = "conversation_contact", clickable = true)
        val field = Element(4, "field", "Message", Box(150, 1800, 900, 1900), value = "hi", editable = true)
        val g = tap(el("button", "Send", "send", top = 1800), "com.whatsapp", bubble, name, field)!!
        assertEquals("To: Mummy", g.details[1])
        val unnamed = tap(el("button", "Send", "send", top = 1800), "com.whatsapp", bubble, field)!!
        assertEquals("To: I cannot tell, so check the screen", unnamed.details[1])
    }

    @Test fun `offers that start a paid trial are gated`() {
        assertEquals("Buy", tap(el("button", "Claim 2 month offer"))?.button)
    }

    @Test fun `enter sends in chats but searches in search boxes`() {
        fun enter(label: String, pkg: String) = Gate.check(Act.Submit(1), Screen(pkg, "App", "", size, listOf(el("field", label))))
        assertNotNull(enter("Message", "com.whatsapp"))
        assertNotNull(enter("Write something", "com.unknown"))
        assertNull(enter("Search YouTube", "com.google.android.youtube"))
        assertNull(enter("Search or type web address", "com.android.chrome"))
    }

    @Test fun `every tap in a payment app or installer needs a yes`() {
        for (pkg in listOf("com.phonepe.app", "net.one97.paytm", "com.google.android.apps.nbu.paisa.user", "com.google.android.packageinstaller", "com.google.android.permissioncontroller", "com.sbi.lotusintouch.bank")) {
            assertNotNull(pkg, tap(el("button", "Next"), pkg))
            assertNotNull(pkg, Gate.check(Act.TypeText(1, "500"), Screen(pkg, "App", "", size, listOf(el("field", "Amount")))))
        }
    }

    @Test fun `security switches need a yes and display switches do not`() {
        val s = "com.android.settings"
        assertNull(tap(el("switch", "Eye comfort shield"), s, el("text", "Display", id = 2, top = 100)))
        assertNotNull(tap(el("switch", "Fingerprint unlock"), s, el("text", "Biometrics", id = 2, top = 100)))
        assertNotNull(tap(el("switch", "Chrome"), s, el("text", "Install unknown apps", id = 2, top = 100)))
        assertNull(tap(el("item", "Security and privacy"), s, el("text", "Settings", id = 2, top = 100)))
    }

    @Test fun `tapping by position cannot dodge the gate`() {
        val screen = Screen("com.x", "X", "", size, listOf(el("button", "Send", top = 1000)))
        assertNotNull(Gate.check(Act.TapXY(90, 445), screen))
        assertNull(Gate.check(Act.TapXY(900, 100), screen))
        assertNotNull(Gate.check(Act.TapXY(900, 100), screen.copy(pkg = "com.whatsapp")))
    }
}

class LocalPlannerTest {
    private fun first(s: String) = LocalPlanner.plan(s)?.acts?.first()
    private fun done(s: String) = LocalPlanner.plan(s)?.complete

    @Test fun `common requests need no model`() {
        assertEquals(Act.SetAlarm(6, 30, "tomorrow"), first("Set an alarm for 6:30 am tomorrow"))
        assertEquals(Act.SetAlarm(6, 30, "tomorrow"), first("set an alarm for tomorrow at 6:30 AM"))
        assertEquals(Act.SetAlarm(19, 0, ""), first("Set alarm for 7 p.m."))
        assertEquals(Act.SetAlarm(7, 0, "tomorrow"), first("wake me up at 7 tomorrow morning"))
        assertEquals(Act.Search("youtube", "lo-fi study music"), first("Open YouTube and search for lo-fi study music"))
        assertEquals(Act.Search("play store", "chess"), first("search for chess on the Play Store".replace("the ", "")))
        assertEquals(Act.SetTimer(600), first("Set a timer for 10 minutes"))
        assertEquals(Act.SetTimer(5400), first("set a timer for 1 hour and 30 minutes"))
        assertEquals(Act.OpenApp("calculator"), first("Hey Eevee, can you open the calculator app please?"))
        assertEquals(Act.OpenSettings("bluetooth"), first("open bluetooth settings"))
        assertEquals(Act.OpenSettings("wifi"), first("Open Wi-Fi settings"))
        assertEquals(Act.OpenSettings("notifications", "instagram"), first("Open Instagram notification settings"))
        assertEquals(Act.OpenSettings("main"), first("open settings"))
    }

    @Test fun `an unclear hour is left to the owner`() = assertNull(LocalPlanner.plan("set an alarm for 6"))

    @Test fun `messages are prepared and never finished locally`() {
        for (s in listOf("Send Mummy 'running 10 min late' on WhatsApp", "Send my Mummy “running 10 min late” on WhatsApp.", "whatsapp Mummy saying running 10 min late", "Send a message to Mummy on WhatsApp saying running 10 min late")) {
            assertEquals(s, Act.WhatsApp("Mummy", "running 10 min late"), first(s))
            assertEquals(s, false, done(s))
        }
    }

    @Test fun `longer jobs only get a head start`() {
        assertEquals(Act.OpenSettings("display"), first("Turn on dark mode and set brightness to about 40%"))
        assertEquals(false, done("Turn on dark mode and set brightness to about 40%"))
        assertEquals(Act.OpenApp("Calculator"), first("Open Calculator and work out 23 times 7"))
        assertEquals(false, done("Open Calculator and work out 23 times 7"))
        assertEquals(Act.Search("youtube", "cats"), first("Open YouTube and search for cats and play the first one"))
        assertEquals(false, done("Open YouTube and search for cats and play the first one"))
        assertEquals(true, done("Open YouTube and search for salt and pepper"))
        assertEquals(false, done("call Mummy"))
        assertEquals(true, done("dial 2025550111"))
    }

    @Test fun `questions are answered and not acted on`() {
        assertEquals(Mode.Guide, LocalPlanner.mode("Where do I turn off Instagram notifications?"))
        assertEquals(Mode.Guide, LocalPlanner.mode("How do I change my wallpaper"))
        assertEquals(Mode.Read, LocalPlanner.mode("What's on my screen?"))
        assertEquals(Mode.Read, LocalPlanner.mode("Summarise this page"))
        assertEquals(Mode.Act, LocalPlanner.mode("Turn on dark mode"))
        assertEquals(Mode.Act, LocalPlanner.mode("Open Chrome and summarise the page"))
    }
}
