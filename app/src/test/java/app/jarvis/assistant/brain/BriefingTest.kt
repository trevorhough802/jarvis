package app.jarvis.assistant.brain

import app.jarvis.assistant.brain.Briefing.Event
import app.jarvis.assistant.brain.Briefing.Facts
import app.jarvis.assistant.brain.Briefing.Missed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class BriefingTest {
    private val tz = TimeZone.getTimeZone("America/New_York")
    private fun at(h: Int, m: Int = 0) = Calendar.getInstance(tz).apply {
        set(2026, Calendar.DECEMBER, 14, h, m, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test fun fullMorningBriefing() {
        val text = Briefing.compose(Facts(
            now = at(7, 5), tz = tz,
            weather = Briefing.weatherLine(34, "clear", 48, 10),
            events = listOf(Event("Dentist", at(10), false)),
            battery = 82, charging = false,
            missed = listOf(Missed("Mom", "+15551234567")),
            nextAlarm = null,
        ))
        assertEquals("Good morning, sir. It's 34 degrees and clear, high of 48. Today you have Dentist at 10 AM. " +
            "Battery is at 82 percent. You missed one call from Mom.", text)
    }

    @Test fun rainOnlyMentionedWhenLikely() {
        assertEquals("It's 50 degrees and rainy, high of 55, with a 70 percent chance of rain.", Briefing.weatherLine(50, "rainy", 55, 70))
        assertEquals("It's 50 degrees and clear, high of 55.", Briefing.weatherLine(50, "clear", 55, 20))
    }

    @Test fun calendar() {
        assertEquals("Your calendar is clear for the rest of today.", Briefing.calendar(emptyList(), tz))
        assertEquals("Today you have Mom's birthday all day, Standup at 9:30 AM and Gym at 6 PM.",
            Briefing.calendar(listOf(Event("Gym", at(18), false), Event("Standup", at(9, 30), false), Event("Mom's birthday", 0, true)), tz))
        assertEquals("Today you have A at 9 AM, B at 10 AM, C at 11 AM, and 2 more.",
            Briefing.calendar((9..13).map { Event(('A' + (it - 9)).toString(), at(it), false) }, tz))
    }

    @Test fun missedCalls() {
        assertEquals("No missed calls.", Briefing.missed(emptyList()))
        assertEquals("You missed 2 calls from Mom.", Briefing.missed(listOf(Missed("Mom", "1"), Missed("Mom", "1"))))
        assertEquals("You missed one call from a number ending in 4 8 2 1.", Briefing.missed(listOf(Missed(null, "+1 555 123 4821"))))
        assertEquals("You missed one call from a private number.", Briefing.missed(listOf(Missed(null, ""))))
        assertEquals("You missed 3 calls: 2 from Mom and one from Sam.",
            Briefing.missed(listOf(Missed("Mom", "1"), Missed("Sam", "2"), Missed("Mom", "1"))))
    }

    @Test fun skipsWhatItCantReadAndSaysHowToFix() {
        val text = Briefing.compose(Facts(now = at(8), tz = tz, weather = null, events = null, battery = 50, charging = true,
            missed = null, nextAlarm = null))
        assertEquals("Good morning, sir. Battery is at 50 percent and charging. " +
            "To hear your calendar and missed calls as well, allow them in the Jarvis app.", text)
    }

    @Test fun nextAlarmOnlyWhenSoon() {
        fun brief(alarm: Long?) = Briefing.compose(Facts(now = at(6), tz = tz, weather = null, events = emptyList(), battery = 90,
            charging = false, missed = emptyList(), nextAlarm = alarm))
        assertTrue(brief(at(6, 30)).endsWith("Your next alarm is at 6:30 AM."))
        assertFalse(brief(at(6) + 20 * 3600_000L).contains("alarm"))
        assertFalse(brief(null).contains("alarm"))
    }

    @Test fun greetingFitsTheTime() {
        fun hello(h: Int) = Briefing.compose(Facts(now = at(h), tz = tz, weather = null, events = emptyList(), battery = 1,
            charging = false, missed = emptyList(), nextAlarm = null)).substringBefore('.')
        assertEquals("You're up early, sir", hello(3))
        assertEquals("Good morning, sir", hello(9))
        assertEquals("Good afternoon, sir", hello(14))
        assertEquals("Good evening, sir", hello(20))
    }

    @Test fun duplicateEventsAreSaidOnce() {
        assertEquals("Today you have Dentist at 10 AM and Gym at 6 PM.",
            Briefing.calendar(listOf(Event("Dentist", at(10), false), Event("dentist", at(10), false), Event("Gym", at(18), false)), tz))
        // Same title at a different time is a different event.
        assertEquals("Today you have Meds at 8 AM and Meds at 8 PM.",
            Briefing.calendar(listOf(Event("Meds", at(8), false), Event("Meds", at(20), false)), tz))
    }

    @Test fun meetingAlreadyUnderwaySaysUntilWhen() {
        assertEquals("Today you have Standup, which is on now until 10 AM and Gym at 6 PM.",
            Briefing.calendar(listOf(Event("Standup", at(9, 30), false, at(10)), Event("Gym", at(18), false, at(19))), tz, now = at(9, 45)))
        // Not started yet: the normal start time.
        assertEquals("Today you have Standup at 9:30 AM.",
            Briefing.calendar(listOf(Event("Standup", at(9, 30), false, at(10))), tz, now = at(9)))
    }

    @Test fun unreadableBatteryIsLeftOut() {
        fun brief(pct: Int) = Briefing.compose(Facts(now = at(8), tz = tz, weather = null, events = emptyList(), battery = pct,
            charging = false, missed = emptyList(), nextAlarm = null))
        assertFalse(brief(Int.MIN_VALUE).contains("Battery"))
        assertFalse(brief(0).contains("Battery"))
        assertTrue(brief(100).contains("Battery is at 100 percent."))
    }
}
