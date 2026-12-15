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

    @Test fun unwrapsPoliteCommands() {
        assertEquals("hang up", Parsers.unwrap("can you hang up please"))
        assertEquals("call mom", Parsers.unwrap("could you call mom for me"))
        assertEquals("call mom", Parsers.unwrap("can you please call mom"))
        assertEquals("lock my phone", Parsers.unwrap("lock my phone now"))
        assertEquals("would you rather fly or be invisible", Parsers.unwrap("would you rather fly or be invisible"))
        assertEquals("please", Parsers.unwrap("please"))
        assertEquals("what time is it", Parsers.unwrap("what time is it"))
    }

    @Test fun timers() {
        assertEquals(600, Parsers.timerSeconds("set a timer for 10 minutes"))
        assertEquals(4200, Parsers.timerSeconds("timer for 1 hour 10 minutes"))
        assertEquals(1800, Parsers.timerSeconds("set a timer for half an hour"))
        assertEquals(60, Parsers.timerSeconds("set a timer for a minute"))
        assertEquals(30, Parsers.timerSeconds("timer 30 seconds"))
        assertNull(Parsers.timerSeconds("set a timer"))
        assertEquals(150, Parsers.timerSeconds("set a timer for two and a half minutes"))
        assertEquals(90, Parsers.timerSeconds("set a timer for a minute and a half"))
        assertEquals(5400, Parsers.timerSeconds("timer for an hour and a half"))
        assertEquals(90, Parsers.timerSeconds("timer for 1.5 minutes"))
        assertEquals(3630, Parsers.timerSeconds("timer for 1 hour and 30 seconds"))
    }

    @Test fun alarms() {
        assertEquals(7 to 0, Parsers.alarmTime("set an alarm for 7 am"))
        assertEquals(19 to 30, Parsers.alarmTime("set an alarm for 7:30 p.m."))
        assertEquals(6 to 0, Parsers.alarmTime("wake me up at 6 in the morning"))
        assertEquals(21 to 15, Parsers.alarmTime("alarm for 9 15 tonight"))
        assertEquals(0 to 0, Parsers.alarmTime("alarm for 12 am"))
        assertNull(Parsers.alarmTime("set an alarm"))
    }

    @Test fun spokenNumberWords() {
        assertEquals(1500, Parsers.timerSeconds("set a timer for twenty five minutes"))
        assertEquals(2100, Parsers.timerSeconds("set a timer for thirty-five minutes"))
        assertEquals(1020, Parsers.timerSeconds("timer for seventeen minutes"))
        assertEquals(3900, Parsers.timerSeconds("timer for one hour five minutes"))
        assertEquals(5400, Parsers.timerSeconds("timer for an hour and a half"))
        assertEquals(7 to 30, Parsers.alarmTime("wake me up at seven thirty"))
        assertEquals(18 to 45, Parsers.alarmTime("set an alarm for six forty five pm"))
        assertEquals(7 to 5, Parsers.alarmTime("alarm for seven oh five"))
        assertEquals(19 to 0, Parsers.alarmTime("set an alarm for seven o'clock tonight"))
        assertEquals(12 to 0, Parsers.alarmTime("set an alarm for noon"))
        assertEquals(0 to 0, Parsers.alarmTime("set an alarm for midnight"))
        assertEquals(16 to 0, Parsers.alarmTime("alarm for 4 in the afternoon"))
        assertEquals("set a timer for 25 minutes", Parsers.digits("set a timer for twenty five minutes"))
        assertEquals("someone said a word", Parsers.digits("someone said a word"))
    }

    @Test fun apps() {
        assertEquals("spotify", Parsers.appName("open spotify"))
        assertEquals("google maps", Parsers.appName("launch the google maps app"))
        assertNull(Parsers.appName("what is the weather"))
        assertEquals("instagram", Parsers.appName("can you open instagram"))
        assertEquals("whatsapp", Parsers.appName("could you please open whatsapp"))
        assertEquals("google maps", Parsers.appName("pull up google maps"))
        assert(Parsers.similarity("YouTube Music", "youtube music") == 1.0)
        assert(Parsers.similarity("Spotify", "spotty fy") > 0.5)
    }

    @Test fun clockPhrases() {
        assertEquals(6 to 30, Parsers.alarmTime("wake me up at half past six"))
        assertEquals(6 to 45, Parsers.alarmTime("set an alarm for quarter to seven"))
        assertEquals(19 to 15, Parsers.alarmTime("set an alarm for a quarter past seven tonight"))
        assertEquals(5 to 10, Parsers.alarmTime("alarm for ten after five"))
        assertEquals(7 to 40, Parsers.alarmTime("wake me up at twenty to eight"))
        assertEquals(12 to 55, Parsers.alarmTime("alarm for 5 minutes to 1"))
        assertEquals(17 to 45, Parsers.alarmTime("remind me to call mom at quarter of 6 pm"))
        assertEquals(8 to 25, Parsers.alarmTime("set an alarm for twenty five past eight"))
        assertEquals(21 to 0, Parsers.alarmTime("remind me to take 2 of my pills at 9 pm"))
        assertEquals("2 of 3", Parsers.relativeTime("2 of 3"))
        assertEquals("5:30", Parsers.relativeTime("5:30"))
    }

    @Test fun durations() {
        assertEquals("1 hour and 10 minutes", Parsers.spokenDuration(4200))
        assertEquals(40, Parsers.percent("set volume to 40 percent"))
    }

    @Test fun reminderTimes() {
        assertEquals(21 to 0, Parsers.alarmTime("remind me to take 2 pills at 9 pm"))
        assertEquals(7 to 0, Parsers.alarmTime("set an alarm at 7 am for work"))
    }

    @Test fun queries() {
        val p = Regex("^(?:play|put on) (?<q>.+?)(?: on youtube)$", RegexOption.IGNORE_CASE)
        assertEquals("lofi beats", Parsers.query(p, "play lofi beats on youtube"))
        val noGroup = Regex("\\bweather\\b")
        assertEquals("what's the weather", Parsers.query(noGroup, "what's the weather"))
    }

    @Test fun randomness() {
        val rng = kotlin.random.Random(42)
        assert(Parsers.random("flip a coin", rng) in listOf("Heads.", "Tails."))
        repeat(50) {
            val n = Parsers.random("pick a number between 5 and 7", rng).trimEnd('.').toInt()
            assert(n in 5..7)
        }
        assert(Parsers.random("roll two dice", rng).contains("total"))
        val d20 = Regex("\\d+").find(Parsers.random("roll a d20", rng))!!.value.toInt()
        assert(d20 in 1..20)
    }
}
