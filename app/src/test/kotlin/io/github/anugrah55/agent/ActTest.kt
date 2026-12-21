package io.github.anugrah55.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ActTest {
    private fun p(s: String) = Act.parse(JSONObject(s))

    @Test fun `reads each kind of action`() {
        assertEquals(Act.Tap(4), p("""{"a":"tap","id":4}"""))
        assertEquals(Act.Tap(4), p("""{"a":"tap","id":"4"}"""))
        assertEquals(Act.TapXY(500, 20), p("""{"a":"tap","x":500,"y":20}"""))
        assertEquals(Act.SetValue(6, 40), p("""{"a":"set","id":6,"value":"40%"}"""))
        assertEquals(Act.TypeText(3, ""), p("""{"a":"type","id":3,"text":""}"""))
        assertEquals(Act.Scroll(null, Dir.Down), p("""{"a":"scroll","dir":"down"}"""))
        assertEquals(Act.SetAlarm(6, 30, "tomorrow"), p("""{"a":"alarm","hour":6,"minute":30,"day":"Tomorrow"}"""))
        assertEquals(Act.WhatsApp("Mummy", "hi"), p("""{"a":"whatsapp","contact":"Mummy","text":"hi"}"""))
        assertEquals(Act.OpenSettings("notifications", "Instagram"), p("""{"a":"settings","page":"notifications","app":"Instagram"}"""))
    }

    @Test fun `rejects what is incomplete or out of range`() {
        for (s in listOf("""{"a":"tap"}""", """{"a":"alarm","hour":25}""", """{"a":"set","id":1,"value":140}""", """{"a":"tap","x":1200,"y":3}""", """{"a":"format_phone"}""", """{"a":"type","id":2}""", "{}")) assertNull(s, p(s))
    }

    @Test fun `weekday and date words become dates`() {
        val tue = LocalDate.of(2026, 12, 22)
        assertEquals(tue.plusDays(1), Shortcuts.wantedDate("tomorrow", tue))
        assertEquals(LocalDate.of(2026, 12, 25), Shortcuts.wantedDate("friday", tue))
        assertEquals(tue, Shortcuts.wantedDate("tue", tue))
        assertNull(Shortcuts.wantedDate("", tue))
        val night = tue.atTime(3, 48)
        assertTrue("6:30 is still to come today", Shortcuts.smallHours("tomorrow", night, java.time.LocalTime.of(6, 30)))
        assertFalse("2:00 has passed", Shortcuts.smallHours("tomorrow", night, java.time.LocalTime.of(2, 0)))
        assertFalse(Shortcuts.smallHours("tomorrow", tue.atTime(14, 0), java.time.LocalTime.of(18, 0)))
        assertFalse(Shortcuts.smallHours("", night, java.time.LocalTime.of(6, 30)))
    }
}

class MatchTest {
    @Test fun `finds the app or person that was meant`() {
        assertEquals(100, Match.score("you tube".replace(" ", ""), "YouTube"))
        assertEquals(97, Match.score("you tube", "YouTube"))
        assert(Match.score("whatsap", "WhatsApp") >= 66)
        assert(Match.score("calculator app", "Calculator") >= 66)
        assertEquals(0, Match.score("mail", "Maps"))
        assertEquals(0, Match.score("mum", "Mom"))
    }

    @Test fun `two people with close names are never guessed between`() {
        val rahuls = listOf(900 to Person("Rahul Sharma", "+911"), 890 to Person("Rahul Verma", "+912"))
        assertEquals(Lookup.Several(rahuls.map { it.second }), People.pick(rahuls) { it })
        assertEquals(Lookup.Found(Person("Mummy", "+913")), People.pick(listOf(1000 to Person("Mummy", "+913"), 740 to Person("Mumma", "+914"))) { it })
        assertEquals(Lookup.NotFound, People.pick(emptyList()) { it })
    }
}
