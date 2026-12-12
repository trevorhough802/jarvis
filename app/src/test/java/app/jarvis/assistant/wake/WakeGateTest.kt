package app.jarvis.assistant.wake

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeGateTest {
    private fun chunk(tag: Int) = ShortArray(1280) { tag.toShort() }

    @Test fun quietRoomSleeps() {
        val g = WakeGate()
        repeat(100) { assertTrue(g.offer(chunk(it), 8.0).isEmpty() || it == 0) }
        assertFalse(g.isOpen)
    }

    @Test fun soundOpensWithCatchUpInOrder() {
        val g = WakeGate(replayChunks = 3)
        for (i in 1..10) g.offer(chunk(i), 8.0)
        val out = g.offer(chunk(99), 500.0)
        assertEquals(listOf(8, 9, 10, 99), out.map { it[0].toInt() })
        // Still open: only the new chunk from now on.
        assertEquals(listOf(100), g.offer(chunk(100), 500.0).map { it[0].toInt() })
    }

    @Test fun staysOpenForHoldThenSleeps() {
        val g = WakeGate(replayChunks = 2, holdChunks = 5)
        repeat(10) { g.offer(chunk(0), 8.0) }
        g.offer(chunk(1), 500.0)
        repeat(4) { assertEquals(1, g.offer(chunk(0), 8.0).size) }
        assertTrue(g.offer(chunk(0), 8.0).isEmpty())
    }

    @Test fun catchUpIsACopyNotOverwritten() {
        val g = WakeGate(replayChunks = 2)
        repeat(5) { g.offer(chunk(it), 8.0) }
        val out = g.offer(chunk(7), 500.0)
        g.offer(chunk(42), 500.0); g.offer(chunk(43), 500.0)
        assertEquals(listOf(3, 4, 7), out.map { it[0].toInt() })
    }

    @Test fun steadyNoiseBecomesBackground() {
        val g = WakeGate()
        repeat(5000) { g.offer(chunk(0), 200.0) }   // fan or AC humming for ~7 minutes
        assertFalse(g.isOpen)
        assertTrue(g.offer(chunk(1), 900.0).isNotEmpty())  // a voice over the hum still opens it
    }

    @Test fun nearSilenceNeverOpens() {
        val g = WakeGate()
        repeat(50) { g.offer(chunk(0), 2.0) }
        assertTrue(g.offer(chunk(0), 20.0).isEmpty())   // below the absolute minimum
    }
}
