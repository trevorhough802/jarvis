package app.jarvis.assistant.brain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParsersTest {
    @Test fun cleansGreetingsAndWakeWord() {
        assertEquals("what time is it", Parsers.clean("Hey Jarvis, what time is it?"))
        assertEquals("open spotify", Parsers.clean("yo Jarvis open Spotify").lowercase())
        assertEquals("", Parsers.clean("sup Jarvis"))
        assertEquals("do this", Parsers.clean("do this, Jarvis"))
    }

    @Test fun timers() {
        assertEquals(600, Parsers.timerSeconds("set a timer for 10 minutes"))
        assertEquals(4200, Parsers.timerSeconds("timer for 1 hour 10 minutes"))
        assertEquals(1800, Parsers.timerSeconds("set a timer for half an hour"))
        assertEquals(60, Parsers.timerSeconds("set a timer for a minute"))
        assertEquals(30, Parsers.timerSeconds("timer 30 seconds"))
        assertNull(Parsers.timerSeconds("set a timer"))
    }

    @Test fun alarms() {
        assertEquals(7 to 0, Parsers.alarmTime("set an alarm for 7 am"))
        assertEquals(19 to 30, Parsers.alarmTime("set an alarm for 7:30 p.m."))
        assertEquals(6 to 0, Parsers.alarmTime("wake me up at 6 in the morning"))
        assertEquals(21 to 15, Parsers.alarmTime("alarm for 9 15 tonight"))
        assertEquals(0 to 0, Parsers.alarmTime("alarm for 12 am"))
        assertNull(Parsers.alarmTime("set an alarm"))
    }

    @Test fun apps() {
        assertEquals("spotify", Parsers.appName("open spotify"))
        assertEquals("google maps", Parsers.appName("launch the google maps app"))
        assertNull(Parsers.appName("what is the weather"))
        assert(Parsers.similarity("YouTube Music", "youtube music") == 1.0)
        assert(Parsers.similarity("Spotify", "spotty fy") > 0.5)
    }

    @Test fun durations() {
        assertEquals("1 hour and 10 minutes", Parsers.spokenDuration(4200))
        assertEquals(40, Parsers.percent("set volume to 40 percent"))
    }
}
