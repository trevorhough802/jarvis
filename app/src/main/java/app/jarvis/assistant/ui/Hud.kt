package app.jarvis.assistant.ui

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import app.jarvis.assistant.Status.Phase
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

/** Colors of the Jarvis interface. The accent (cyan) is Jarvis's identity; everything else stays quiet. */
object Hud {
    // Surfaces, darkest to lightest
    val Bg = Color(0xFF05070A)
    val Surface = Color(0xFF0D1117)
    val Raised = Color(0xFF161C24)
    val Track = Color(0xFF262E39)
    val Glass = Color(0x14FFFFFF)
    val GlassEdge = Color(0x1FFFFFFF)
    val Hairline = Color(0x17FFFFFF)
    val Panel = Surface
    // Text
    val Text = Color(0xFFF2F5F8)
    val Text2 = Color(0xFF8E98A5)
    val Text3 = Color(0xFF5A6470)
    // Accents
    val Cyan = Color(0xFF4CD3FF)
    val Ice = Color(0xFFB9F0FF)
    val Amber = Color(0xFFFFB84D)
    val Red = Color(0xFFFF5D5D)
    val Green = Color(0xFF34D17A)
    val Yellow = Color(0xFFFFD35C)
    val Dim = Color(0xFF5A6470)

    fun color(p: Phase) = when (p) {
        Phase.OFF -> Dim
        Phase.IDLE -> Cyan
        Phase.LISTENING -> Ice
        Phase.THINKING -> Amber
        Phase.SPEAKING -> Cyan
        Phase.ERROR -> Red
    }
}

/**
 * Everything the animation remembers between frames. Each "mix" eases from 0 to 1 when its
 * state starts, so switching from listening to thinking to talking blends instead of jumping.
 */
private class HudAnim {
    var t = 0f
    var ringA = 0f
    var ringB = 0f
    var ringC = 0f
    var power = 0f
    var listen = 0f
    var think = 0f
    var speak = 0f
    var voice = 0f
    var talk = 0f
    var color = Hud.Dim

    fun step(dt: Float, phase: Phase, voiceIn: Float, wordAt: Long, wordsSupported: Boolean) {
        t += dt
        fun ease(cur: Float, target: Float, rate: Float) = cur + (target - cur) * (1f - exp(-rate * dt))
        power = ease(power, if (phase == Phase.OFF) 0.15f else 1f, 3f)
        listen = ease(listen, if (phase == Phase.LISTENING) 1f else 0f, 6f)
        think = ease(think, if (phase == Phase.THINKING) 1f else 0f, 5f)
        speak = ease(speak, if (phase == Phase.SPEAKING) 1f else 0f, 6f)
        voice = ease(voice, voiceIn, 14f)
        // Talking level: a pulse at every word when the voice engine reports words, else a speech-like wobble.
        val sinceWord = (SystemClock.elapsedRealtime() - wordAt) / 1000f
        val wobble = 0.45f + 0.35f * abs(sin(t * 7.3f) * sin(t * 3.1f + 1f)) + 0.2f * abs(sin(t * 13f))
        val talkTarget = if (wordsSupported) 0.25f + 0.75f * exp(-sinceWord * 5f) * (0.7f + 0.3f * wobble) else wobble
        talk = ease(talk, talkTarget, 18f)
        color = lerp(color, Hud.color(phase), 1f - exp(-4f * dt))
        // Rings spin slowly when waiting, fast and in opposite directions when thinking.
        val speed = 0.25f + 1.2f * listen + 4f * think + 0.8f * speak
        ringA += dt * 10f * speed * power
        ringB -= dt * 16f * speed * power
        ringC += dt * 40f * (0.3f + 3f * think) * power
    }
}

/** The animated core: calm rings while waiting, ripples while listening, a spinning scanner while
 *  thinking, and a ring of sound bars that move with the voice while talking. */
@Composable
fun HudCore(phase: Phase, voiceLevel: Float, wordAt: Long, wordsSupported: Boolean, modifier: Modifier = Modifier) {
    val anim = remember { HudAnim() }
    var frame by remember { mutableLongStateOf(0L) }
    val ph by rememberUpdatedState(phase)
    val v by rememberUpdatedState(voiceLevel)
    val w by rememberUpdatedState(wordAt)
    val ws by rememberUpdatedState(wordsSupported)
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (true) {
            withFrameNanos { now ->
                anim.step(((now - last) / 1e9f).coerceIn(0f, 0.1f), ph, v, w, ws)
                last = now
                frame = now
            }
        }
    }
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            if (frame >= 0L) drawHud(anim) // reading frame redraws every frame
        }
    }
}

private fun DrawScope.drawHud(a: HudAnim) {
    val c = center
    val r = min(size.width, size.height) / 2f
    val col = a.color
    val p = a.power
    val breathe = 0.5f + 0.5f * sin(a.t * 1.4f)
    val u = r / 160f // line widths scale with the size of the drawing

    // Soft bloom: a wide faint halo plus a tighter, brighter one.
    drawCircle(
        Brush.radialGradient(listOf(col.copy(alpha = 0.10f * p + 0.06f * a.talk * a.speak), Color.Transparent), center = c, radius = r),
        radius = r, center = c
    )
    drawCircle(
        Brush.radialGradient(listOf(col.copy(alpha = 0.22f * p), Color.Transparent), center = c, radius = r * 0.55f),
        radius = r * 0.55f, center = c
    )

    // Outer hairline tick ring, slowly turning. Majors every 30 degrees.
    rotate(a.ringA, c) {
        val n = 120
        for (i in 0 until n) {
            val major = i % 10 == 0
            val ang = (i * 2 * PI / n).toFloat()
            val r1 = r * 0.94f
            val r2 = r * (if (major) 0.885f else 0.915f)
            drawLine(
                col.copy(alpha = (if (major) 0.55f else 0.16f) * p),
                Offset(c.x + r1 * cos(ang), c.y + r1 * sin(ang)), Offset(c.x + r2 * cos(ang), c.y + r2 * sin(ang)),
                strokeWidth = (if (major) 1.4f else 0.8f) * u, cap = StrokeCap.Round
            )
        }
    }

    // Three long, fine arcs.
    rotate(a.ringB, c) {
        for ((start, sweep) in listOf(10f to 96f, 130f to 84f, 238f to 102f)) arc(col.copy(alpha = 0.45f * p), r * 0.80f, start, sweep, 1.1f * u)
    }
    // Faint dotted inner ring.
    rotate(-a.ringA * 1.7f, c) {
        for (i in 0 until 48) arc(col.copy(alpha = 0.22f * p), r * 0.71f, i * 7.5f, 2.2f, 1f * u)
    }

    // Thinking: a bright comet sweeping around plus three orbiting particles with tails.
    if (a.think > 0.01f) {
        val k = a.think
        rotate(a.ringC, c) {
            drawArc(
                Brush.sweepGradient(listOf(Color.Transparent, Hud.Amber.copy(alpha = 0.95f * k)), c),
                0f, 120f, false, topLeft = Offset(c.x - r * 0.62f, c.y - r * 0.62f), size = Size(r * 1.24f, r * 1.24f),
                style = Stroke(2.6f * u, cap = StrokeCap.Round)
            )
        }
        for (j in 0 until 3) {
            val base = a.t * (2.4f + j * 0.7f) * (if (j == 1) -1 else 1) + j * 2.1f
            val orbit = r * (0.50f + j * 0.05f)
            for (tail in 0 until 10) {
                val ang = base - tail * 0.06f * (if (j == 1) -1 else 1)
                drawCircle(
                    Hud.Amber.copy(alpha = k * (1f - tail / 10f) * 0.85f), radius = 1.8f * u * (1f - tail / 12f),
                    center = Offset(c.x + orbit * cos(ang), c.y + orbit * sin(ang))
                )
            }
        }
    }

    // Listening: ripples that grow louder with your voice.
    if (a.listen > 0.01f) {
        for (i in 0 until 3) {
            val ph = ((a.t * 0.8f + i / 3f) % 1f)
            drawCircle(
                Hud.Ice.copy(alpha = a.listen * (1f - ph) * (0.18f + 0.5f * a.voice)),
                radius = r * (0.36f + ph * 0.52f), center = c, style = Stroke(u * (0.8f + 1.6f * a.voice))
            )
        }
    }

    // Sound bars around the core: your voice while listening, Jarvis's voice while talking.
    val barMix = maxOf(a.listen, a.speak)
    if (barMix > 0.01f) {
        val n = 90
        val level = a.listen * (0.08f + 0.92f * a.voice) + a.speak * a.talk
        for (i in 0 until n) {
            val ang = (i * 2 * PI / n).toFloat() - (PI / 2).toFloat()
            val shape = 0.35f + 0.65f * abs(sin(i * 0.61f + a.t * 8f) * sin(i * 0.23f - a.t * 5.3f))
            val len = r * 0.20f * level * shape * barMix
            val r1 = r * 0.40f
            drawLine(
                col.copy(alpha = 0.8f * barMix),
                Offset(c.x + r1 * cos(ang), c.y + r1 * sin(ang)),
                Offset(c.x + (r1 + len + u) * cos(ang), c.y + (r1 + len + u) * sin(ang)),
                strokeWidth = 1.3f * u, cap = StrokeCap.Round
            )
        }
    }

    // Core: a luminous glass sphere with a soft highlight.
    val coreR = r * (0.26f + 0.012f * breathe + 0.04f * a.speak * a.talk + 0.03f * a.listen * a.voice)
    drawCircle(
        Brush.radialGradient(
            0f to Color.White.copy(alpha = 0.95f * p), 0.28f to lerp(Color.White, col, 0.55f).copy(alpha = 0.9f * p),
            0.7f to col.copy(alpha = 0.35f * p), 1f to Color.Transparent,
            center = c, radius = coreR
        ), radius = coreR, center = c
    )
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.35f * p), Color.Transparent),
            center = Offset(c.x - coreR * 0.3f, c.y - coreR * 0.35f), radius = coreR * 0.5f),
        radius = coreR * 0.5f, center = Offset(c.x - coreR * 0.3f, c.y - coreR * 0.35f)
    )
    drawCircle(col.copy(alpha = 0.55f * p), radius = r * 0.33f, center = c, style = Stroke(0.9f * u))
    rotate(-a.ringC * 0.5f, c) {
        for (i in 0 until 4) arc(col.copy(alpha = 0.6f * p), r * 0.36f, i * 90f + 12f, 54f, 1.2f * u)
    }
}

private fun DrawScope.arc(color: Color, radius: Float, start: Float, sweep: Float, width: Float) {
    drawArc(
        color, start, sweep, false,
        topLeft = Offset(center.x - radius, center.y - radius), size = Size(radius * 2, radius * 2),
        style = Stroke(width, cap = StrokeCap.Round)
    )
}
