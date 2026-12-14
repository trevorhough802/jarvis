package app.jarvis.assistant.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeechTextTest {
    private fun say(s: String) = SpeechText.forSpeech(s)

    @Test fun plainRepliesAreUnchanged() {
        assertEquals("It's 3:15 PM, sir.", say("It's 3:15 PM, sir."))
        assertEquals("Timer set for 10 minutes", say("Timer set for 10 minutes"))
        assertEquals("Café au lait costs 5 dollars.", say("Café au lait costs 5 dollars."))
    }

    @Test fun emojiAreNotReadOut() {
        assertEquals("Done, sir!", say("Done, sir! ✅"))
        assertEquals("Happy birthday to her!", say("Happy birthday to her! 🎉🎂"))
        assertEquals("Great job, Trevor", say("Great job, Trevor 👍🏽"))
        assertEquals("Family photo saved.", say("👨‍👩‍👧 Family photo saved."))
        assertEquals("It's sunny today.", say("It's sunny ☀️ today."))
    }

    @Test fun linksBecomeShortWords() {
        assertEquals("You can read more at the nytimes link.", say("You can read more at https://www.nytimes.com/2026/12/14/world/story.html."))
        assertEquals("Check the espn link for scores.", say("Check www.espn.com/nfl/scoreboard?week=15 for scores."))
        assertEquals("See the Wikipedia page.", say("See the [Wikipedia page](https://en.wikipedia.org/wiki/Jarvis)."))
    }

    @Test fun markdownIsNotSpoken() {
        assertEquals("This is important.", say("This is **important**."))
        assertEquals("Summary. The game ended 24 to 17.", say("## Summary\nThe game ended 24 to 17."))
    }

    @Test fun listsGetPausesBetweenItems() {
        assertEquals(
            "Here are three options: Pizza Hut on Main Street. Olive Garden, 2 miles away. Chipotle.",
            say("Here are three options:\n- Pizza Hut on Main Street\n* Olive Garden, 2 miles away\n\n1. Chipotle"),
        )
        assertEquals("Steps: Open settings. Tap Wi-Fi.", say("Steps:\n1) Open settings\n2) Tap Wi-Fi"))
    }

    @Test fun symbolsAreSaidAsWords() {
        assertEquals("It's 34 degrees Fahrenheit outside.", say("It's 34°F outside."))
        assertEquals("Bake at 200 degrees Celsius.", say("Bake at 200 °C."))
        assertEquals("High of 48 degrees.", say("High of 48°."))
        assertEquals("Salt and pepper.", say("Salt & pepper."))
    }

    @Test fun phoneNumbersAndTimesSurvive() {
        assertEquals("Call 555-123-4567 at 9:30.", say("Call 555-123-4567 at 9:30."))
        assertEquals("Score was 3-1, final.", say("Score was 3-1, final."))
    }
}
