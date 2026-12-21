package io.github.anugrah55.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    private fun el(id: Int, role: String, label: String, y: Int = id * 100) = Element(id, role, label, Box(0, y, 1000, y + 90), clickable = role != "text")
    private fun screen(vararg e: Element) = Screen("com.app", "App", "", Box(0, 0, 1080, 2340), e.toList())
    private val keys = screen(el(1, "button", "7"), el(2, "button", "1"), el(3, "button", "÷ · Division"), el(4, "button", ""), el(5, "text", "1729"))

    @Test fun `the right name and number pass`() {
        assertEquals(Act.Tap(2), Names.settle(Act.Tap(2, "1"), keys))
        assertEquals(Act.Tap(3), Names.settle(Act.Tap(3, "÷"), keys))
        assertEquals(Act.Tap(3), Names.settle(Act.Tap(3, "Division"), keys))
        assertEquals("no name given", Act.Tap(1), Names.settle(Act.Tap(1), keys))
    }

    @Test fun `the name wins over a wrong number`() {
        assertEquals(Act.Tap(2), Names.settle(Act.Tap(1, "1"), keys))
        assertEquals("a name where the number belongs", Act.Tap(3), Names.settle(Act.Tap(0, "÷"), keys))
    }

    @Test fun `a name that is nowhere is refused`() {
        assertNull(Names.settle(Act.Tap(1, "9"), keys))
        assertNull(Names.settle(Act.Tap(99, "Send"), keys))
    }

    @Test fun `icons without a label can be called anything`() = assertEquals(Act.Tap(4), Names.settle(Act.Tap(4, "Search icon"), keys))

    @Test fun `two different controls with one name are not guessed between`() {
        val shop = screen(el(1, "text", "Milk"), el(2, "button", "Add"), el(3, "text", "Bread"), el(4, "button", "Add"))
        assertNull(Names.settle(Act.Tap(1, "Add"), shop))
        assertEquals(Act.Tap(4), Names.settle(Act.Tap(4, "Add"), shop))
    }

    @Test fun `a row and its own switch are one thing`() {
        val row = el(1, "item", "Bluetooth")
        val inside = Element(2, "switch", "Bluetooth", Box(800, 120, 900, 170), clickable = true)
        assertEquals(Act.Tap(1), Names.settle(Act.Tap(7, "Bluetooth"), screen(row, inside)))
    }

    @Test fun `finding by name forgives a letter but not a digit`() {
        assertTrue(Names.sought("5 minutes", "5 minutes · Not checked"))
        assertFalse(Names.sought("5 minutes", "2 minutes · Not checked"))
        assertFalse("15 is not 5", Names.sought("5 minutes", "15 minutes"))
        assertTrue(Names.sought("Screen timout", "Screen timeout · 10 minutes"))
        assertFalse(Names.sought("Adaptive brightness", "Brightness"))
        assertTrue(Names.sought("brightness", "Adaptive brightness"))
    }

    @Test fun `a sum is spelled key by key`() {
        val pad = screen(*"7 4 1 C 8 5 2 0 9 6 3".split(' ').mapIndexed { i, k -> el(i + 1, "button", k) }.toTypedArray(), el(12, "button", "× · Multiplication"), el(13, "button", "÷ · Division"), el(14, "button", "= · Calculation"), el(15, "text", "3"))
        assertEquals(listOf(11, 1, 12, 2, 5, 14), Names.keys("37 * 48=", pad)!!.map { it.id })
        assertEquals(listOf(3, 1, 7, 9, 13, 3, 11), Names.keys("1,729/13", pad)!!.map { it.id })
        assertNull("no such key", Names.keys("5%", pad))
    }

    @Test fun `a PIN pad is never filled in`() {
        val pad = screen(el(1, "text", "Enter your PIN"), el(2, "button", "1"), el(3, "button", "2"))
        assertTrue(Gate.handOver(Act.Keys("12"), pad) != null)
        assertTrue(Gate.handOver(Act.Tap(2), pad) != null)
        assertNull("a calculator is fine", Gate.handOver(Act.Keys("12"), keys))
    }

    @Test fun `backspace deletes nothing that matters`() {
        val key = el(1, "item", "Backspace").copy(viewId = "calc_handle_btn_delete")
        assertNull(Gate.check(Act.Tap(1), screen(key)))
        assertTrue("an icon named delete still asks", Gate.check(Act.Tap(1), screen(el(1, "button", "").copy(viewId = "btn_delete"))) != null)
    }

    @Test fun `numbers nobody has seen are found`() {
        assertEquals(listOf("133"), Names.unseen("1729 ÷ 13 = 133.", "1147÷1 = 1,147\ndivide 1729 by 13"))
        assertEquals(emptyList<String>(), Names.unseen("You have 1,234 points.", "1234"))
        assertEquals(emptyList<String>(), Names.unseen("It is set to 6:30 AM.", "Alarm 6:30 AM"))
    }

    @Test fun `storage is counted the way phones advertise it`() {
        assertEquals("128", Facts.gigabytes(128_000_000_000))
        assertEquals("43.6", Facts.gigabytes(43_560_000_000))
    }

    @Test fun `everyday commands need no model`() {
        fun act(t: String) = LocalPlanner.plan(t)?.acts?.singleOrNull()
        assertEquals(Act.Torch(true), act("Turn on the torch"))
        assertEquals(Act.Torch(false), act("flashlight off please"))
        assertEquals(Act.Volume(30), act("Set the volume to 30%"))
        assertEquals(Act.Louder(false), act("Turn the volume down"))
        assertEquals(Act.Louder(true), act("turn up the volume"))
        assertEquals(Act.Volume(0), act("mute the music"))
        assertEquals(Act.Screenshot, act("Take a screenshot"))
        assertEquals(Act.Media("pause"), act("pause the music"))
        assertEquals(Act.Media("next"), act("skip this song"))
        assertNull(LocalPlanner.plan("take a screenshot and send it to Mum"))
    }

    @Test fun `questions are told apart from requests`() {
        for (q in listOf("Which Wi-Fi network am I connected to?", "Is Bluetooth on?", "How much battery do I have left?", "What's the weather in Delhi today?")) assertTrue(q, LocalPlanner.asks(q))
        for (r in listOf("Can you turn on Wi-Fi?", "Is Wi-Fi off? Then turn it on", "Turn on Bluetooth", "Do not disturb on", "Open YouTube")) assertFalse(r, LocalPlanner.asks(r))
    }

    @Test fun `only questions about the screen are answered from it alone`() {
        for (q in listOf("What's on my screen?", "What is this?", "Summarise this page", "Translate this")) assertEquals(q, Mode.Read, LocalPlanner.mode(q))
        for (q in listOf("What's the weather in Delhi today?", "Translate good morning to Japanese", "What's the capital of Peru?")) assertEquals(q, Mode.Act, LocalPlanner.mode(q))
    }
}
