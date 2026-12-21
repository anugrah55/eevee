package io.github.anugrah55.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTest {
    private val size = Box(0, 0, 1000, 2000)
    private fun el(id: Int, role: String, label: String, box: Box = Box(0, 0, 100, 100)) = Element(id, role, label, box, clickable = true)
    private fun screen(vararg e: Element) = Screen("com.x", "X", "Main", size, e.toList())

    @Test fun `lines show state in brackets`() {
        assertEquals("6 slider \"Brightness\" [71%, adjustable]", el(6, "slider", "Brightness").copy(percent = 71).line(size))
        assertEquals("4 radio \"Dark\" [on, disabled]", el(4, "radio", "Dark").copy(checkable = true, checked = true, enabled = false).line(size))
        assertEquals("2 field \"Search\" = \"cats\" [focused]", el(2, "field", "Search").copy(editable = true, value = "cats", focused = true).line(size))
    }

    @Test fun `unnamed controls get their id and position`() {
        assertEquals("1 button #send @500,500", el(1, "button", "", Box(400, 900, 600, 1100)).copy(viewId = "send").line(size))
    }

    @Test fun `quotes on screen cannot break out of a label`() {
        assertEquals("1 item \"say 'hi'\"", el(1, "item", "say \"hi\"").line(size))
    }

    @Test fun `long lists are cut and counted`() {
        val s = screen(*Array(200) { el(it + 1, "item", "Row number $it with a fairly long label") })
        val text = s.describe(1000)
        assertTrue(text.length < 1100)
        assertTrue(text.endsWith("more not listed)"))
    }

    @Test fun `fingerprint follows content and not position`() {
        val a = screen(el(1, "switch", "Wi-Fi").copy(checkable = true))
        assertEquals(a.fingerprint, screen(el(9, "switch", "Wi-Fi", Box(5, 5, 50, 50)).copy(checkable = true)).fingerprint)
        assertNotEquals(a.fingerprint, screen(el(1, "switch", "Wi-Fi").copy(checkable = true, checked = true)).fingerprint)
    }

    @Test fun `a screen without named controls is poor`() {
        assertTrue(screen(el(1, "text", "Score").copy(clickable = false)).isPoor)
        assertFalse(screen(el(1, "button", "Play"), el(2, "button", "Quit")).isPoor)
    }
}

class RedactTest {
    @Test fun `hides card numbers and codes`() {
        assertEquals("Card [hidden]", Redact.clean("Card 4111 1111 1111 1111"))
        assertEquals("Your OTP is [hidden]. Do not share", Redact.clean("Your OTP is 482913. Do not share"))
        assertEquals("[hidden] is your verification code", Redact.clean("482 913 is your verification code"))
    }

    @Test fun `keeps ordinary numbers`() {
        for (s in listOf("Alarm 6:30", "Brightness 40%", "Order 4111111111111112", "Total ₹1,299", "Call 9876543210", "2026-12-22")) assertEquals(s, Redact.clean(s))
    }
}
