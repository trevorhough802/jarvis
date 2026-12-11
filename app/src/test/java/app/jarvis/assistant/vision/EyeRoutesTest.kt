package app.jarvis.assistant.vision

import app.jarvis.assistant.chat.ModeWords
import app.jarvis.assistant.vision.EyeRoutes.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EyeRoutesTest {
    private fun r(t: String, camera: Boolean = false, screen: Boolean = false, local: Boolean = false) =
        EyeRoutes.route(t, camera, screen, local)

    @Test fun opensCameraForSightQuestions() {
        assertEquals(Route.CAMERA_ON_ASK, r("what am i looking at"))
        assertEquals(Route.CAMERA_ON_ASK, r("what's this"))
        assertEquals(Route.CAMERA_ON_ASK, r("what kind of dog is this"))
        assertEquals(Route.CAMERA_ON_ASK, r("is this ripe"))
        assertEquals(Route.NONE, r("what is this song"))
        assertEquals(Route.NONE, r("what's the weather this weekend", local = true))
        assertEquals(Route.NONE, r("what time is it", local = true))
    }

    @Test fun cameraOnOff() {
        assertEquals(Route.CAMERA_ON, r("open your camera"))
        assertEquals(Route.CAMERA_ON, r("camera mode"))
        assertEquals(Route.CAMERA_ON, r("turn on lens mode"))
        assertEquals(Route.NONE, r("open the camera", local = true)) // the phone's own camera app
        assertEquals(Route.CAMERA_OFF, r("close the camera", camera = true))
        assertEquals(Route.CAMERA_OFF, r("stop looking", camera = true))
    }

    @Test fun cameraModeKeepsPhoneActions() {
        assertEquals(Route.NONE, r("set a timer for 5 minutes", camera = true, local = true))
        assertEquals(Route.LOOK_CAMERA, r("how old is this tree", camera = true))
        assertEquals(Route.LOOK_CAMERA, r("tell me a joke", camera = true))
    }

    @Test fun screen() {
        assertEquals(Route.SCREEN_ON, r("look at my screen"))
        assertEquals(Route.SCREEN_ON, r("share my screen"))
        assertEquals(Route.SCREEN_ON, r("what's on my screen", screen = true))
        assertEquals(Route.SCREEN_OFF, r("stop sharing my screen", screen = true))
        assertEquals(Route.LOOK_SCREEN, r("read this", screen = true))
        assertEquals(Route.LOOK_SCREEN, r("what does this say", screen = true))
        assertEquals(Route.NONE, r("call mom", screen = true, local = true))
        assertEquals(Route.NONE, r("cast my screen", local = true))
        assertTrue(EyeRoutes.isBareShare("look at my screen"))
        assertFalse(EyeRoutes.isBareShare("what's on my screen"))
    }

    @Test fun replyModeWords() {
        assertTrue(ModeWords.textOn.matches("text mode"))
        assertTrue(ModeWords.textOn.matches("switch to text mode"))
        assertTrue(ModeWords.textOn.matches("quiet mode"))
        assertFalse(ModeWords.textOn.matches("text mode off"))
        assertTrue(ModeWords.textOff.matches("voice mode"))
        assertTrue(ModeWords.textOff.matches("text mode off"))
        assertTrue(ModeWords.textOff.matches("turn off text mode"))
        assertTrue(ModeWords.textOff.matches("talk to me"))
        assertFalse(ModeWords.textOn.matches("text mom"))
    }
}
