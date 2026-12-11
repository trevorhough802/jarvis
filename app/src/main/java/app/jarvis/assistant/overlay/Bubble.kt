package app.jarvis.assistant.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import app.jarvis.assistant.ListenerService
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.Status
import app.jarvis.assistant.Status.Phase
import app.jarvis.assistant.ui.MainActivity
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The floating Jarvis bubble shown on top of other apps while the Jarvis app is in the background.
 * It shows a live voice meter while you talk and while Jarvis answers. Drag it anywhere; drop it
 * on the X at the bottom to close it (it comes back the next time Jarvis is woken). Tap it to open
 * Jarvis full screen.
 */
object Bubble {
    const val PREF_ENABLED = "bubble_enabled"

    /** True while the Jarvis app itself is on screen; the bubble hides then. */
    @Volatile var appVisible = false

    private val main = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var bubble: BubbleView? = null
    private var target: CloseTarget? = null
    private var params: WindowManager.LayoutParams? = null
    private var dismissed = false
    private var lastPhase = Phase.OFF

    /** Start watching Jarvis's state, showing and hiding the bubble as needed. Call once at app start. */
    fun init(context: Context) {
        if (app != null) return
        app = context.applicationContext
        main.post(object : Runnable {
            override fun run() { tick(); main.postDelayed(this, 200) }
        })
    }

    fun enabled(ctx: Context) = Prefs.getBool(ctx, PREF_ENABLED, true)

    private fun tick() {
        val ctx = app ?: return
        val phase = Status.phase
        // Waking Jarvis brings a closed bubble back.
        if (phase == Phase.LISTENING && lastPhase != Phase.LISTENING) dismissed = false
        lastPhase = phase
        val want = ListenerService.isRunning && !appVisible && !dismissed && enabled(ctx) && Settings.canDrawOverlays(ctx)
        if (want && bubble == null) attach(ctx) else if (!want && bubble != null) detach()
    }

    /** Show now (e.g. when called up as the phone's assistant), even if it was closed before. */
    fun show(ctx: Context, force: Boolean = false) {
        main.post {
            if (force) dismissed = false
            init(ctx); tick()
        }
    }

    private fun wm(ctx: Context) = ctx.getSystemService(WindowManager::class.java)

    private fun attach(ctx: Context) {
        val size = dp(ctx, 68)
        val bounds = wm(ctx).currentWindowMetrics.bounds
        val p = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = Prefs.getFloat(ctx, "bubble_x", (bounds.width() - size - dp(ctx, 12)).toFloat()).toInt()
            y = Prefs.getFloat(ctx, "bubble_y", bounds.height() * 0.6f).toInt()
        }
        val v = BubbleView(ctx)
        try {
            wm(ctx).addView(v, p)
            bubble = v; params = p
        } catch (_: Exception) {}
    }

    private fun detach() {
        val ctx = app ?: return
        bubble?.let { try { wm(ctx).removeViewImmediate(it) } catch (_: Exception) {} }
        bubble = null; params = null
        hideTarget()
    }

    private fun showTarget(ctx: Context) {
        if (target != null) return
        val size = dp(ctx, 140)
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM }
        val t = CloseTarget(ctx)
        try { wm(ctx).addView(t, p); target = t } catch (_: Exception) {}
    }

    private fun hideTarget() {
        val ctx = app ?: return
        target?.let { try { wm(ctx).removeViewImmediate(it) } catch (_: Exception) {} }
        target = null
    }

    /** Where the X's center is on screen. */
    private fun targetCenter(ctx: Context): Pair<Float, Float> {
        val b = wm(ctx).currentWindowMetrics.bounds
        return b.width() / 2f to b.height() - dp(ctx, 140) / 2f
    }

    // ---- Dragging, called by the bubble view

    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var overTarget = false

    internal fun onTouch(v: BubbleView, e: MotionEvent): Boolean {
        val ctx = app ?: return false
        val p = params ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = e.rawX; downRawY = e.rawY; startX = p.x; startY = p.y; dragging = false; overTarget = false
                v.pressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downRawX; val dy = e.rawY - downRawY
                if (!dragging && hypot(dx, dy) > ViewConfiguration.get(ctx).scaledTouchSlop) { dragging = true; showTarget(ctx) }
                if (dragging) {
                    val (tx, ty) = targetCenter(ctx)
                    val half = p.width / 2f
                    val near = hypot(e.rawX - tx, e.rawY - ty) < dp(ctx, 70)
                    if (near != overTarget) { overTarget = near; target?.hot = near; if (near) buzz(ctx, 25) }
                    // The bubble snaps into the X when it's close, like a magnet.
                    if (near) { p.x = (tx - half).toInt(); p.y = (ty - half).toInt() }
                    else { p.x = startX + dx.toInt(); p.y = startY + dy.toInt() }
                    try { wm(ctx).updateViewLayout(v, p) } catch (_: Exception) {}
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.pressed = false
                if (!dragging) {
                    if (e.actionMasked == MotionEvent.ACTION_UP) openApp(ctx)
                } else if (overTarget) {
                    buzz(ctx, 40)
                    dismissed = true
                    main.post { detach() }
                } else {
                    hideTarget()
                    snapToEdge(ctx, v, p)
                }
                dragging = false
            }
        }
        return true
    }

    private fun snapToEdge(ctx: Context, v: View, p: WindowManager.LayoutParams) {
        val b = wm(ctx).currentWindowMetrics.bounds
        val margin = dp(ctx, 8)
        val toX = if (p.x + p.width / 2 < b.width() / 2) margin else b.width() - p.width - margin
        p.y = p.y.coerceIn(dp(ctx, 40), b.height() - p.height - dp(ctx, 40))
        ValueAnimator.ofInt(p.x, toX).apply {
            duration = 220; interpolator = DecelerateInterpolator()
            addUpdateListener {
                if (bubble !== v) return@addUpdateListener
                p.x = it.animatedValue as Int
                try { wm(ctx).updateViewLayout(v, p) } catch (_: Exception) {}
            }
            start()
        }
        Prefs.putFloat(ctx, "bubble_x", toX.toFloat())
        Prefs.putFloat(ctx, "bubble_y", p.y.toFloat())
    }

    private fun openApp(ctx: Context) {
        try {
            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        } catch (_: Exception) {}
    }

    private fun buzz(ctx: Context, ms: Long) {
        try {
            ctx.getSystemService(VibratorManager::class.java)?.defaultVibrator
                ?.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    internal fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
}

/** Colors match the main screen (see ui/Hud.kt). */
private fun phaseColor(p: Phase) = when (p) {
    Phase.OFF -> 0xFF5B6B78.toInt()
    Phase.IDLE -> 0xFF3FD8FF.toInt()
    Phase.LISTENING -> 0xFFBDF4FF.toInt()
    Phase.THINKING -> 0xFFFFB547.toInt()
    Phase.SPEAKING -> 0xFF3FD8FF.toInt()
    Phase.ERROR -> 0xFFFF5A6A.toInt()
}

private fun mix(a: Int, b: Int, t: Float): Int {
    fun ch(s: Int) = ((a shr s and 0xFF) + ((b shr s and 0xFF) - (a shr s and 0xFF)) * t).toInt().coerceIn(0, 255)
    return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
}

private fun alpha(c: Int, a: Float) = (c and 0x00FFFFFF) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

/** The round bubble: a small glowing core with a ring of bars that moves with the voice. */
@SuppressLint("ViewConstructor")
internal class BubbleView(ctx: Context) : View(ctx) {
    var pressed = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var last = SystemClock.elapsedRealtime()
    private var t = 0f
    private var color = phaseColor(Status.phase)
    private var level = 0f
    private var spin = 0f
    private var scale = 1f

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = Bubble.onTouch(this, event)

    override fun onDraw(c: Canvas) {
        val now = SystemClock.elapsedRealtime()
        val dt = ((now - last) / 1000f).coerceIn(0f, 0.1f); last = now; t += dt
        val phase = Status.phase
        color = mix(color, phaseColor(phase), 1f - exp(-6f * dt))
        val target = when (phase) {
            Phase.LISTENING -> 0.1f + 0.9f * Status.voiceLevel
            Phase.SPEAKING -> {
                val since = (now - Status.wordAt) / 1000f
                val wobble = 0.45f + 0.35f * abs(sin(t * 7.3f) * sin(t * 3.1f + 1f)) + 0.2f * abs(sin(t * 13f))
                if (Status.wordsSupported) 0.25f + 0.75f * exp(-since * 5f) * (0.7f + 0.3f * wobble) else wobble
            }
            else -> 0f
        }
        level += (target - level) * (1f - exp(-16f * dt))
        spin += dt * if (phase == Phase.THINKING) 360f else 30f
        scale += ((if (pressed) 0.9f else 1f) - scale) * (1f - exp(-20f * dt))

        val cx = width / 2f; val cy = height / 2f
        val r = width / 2f * 0.96f * scale
        c.save(); c.scale(scale, scale, cx, cy)
        // Dark disc with a glow.
        paint.style = Paint.Style.FILL
        paint.shader = null; paint.color = 0xF002070D.toInt()
        c.drawCircle(cx, cy, r / scale, paint)
        val coreR = r / scale * (0.34f + 0.04f * sin(t * 1.6f) + 0.12f * level)
        paint.shader = RadialGradient(cx, cy, coreR, intArrayOf(Color.WHITE, color, alpha(color, 0.12f), 0), floatArrayOf(0f, 0.35f, 0.75f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, coreR, paint)
        paint.shader = null

        // Ring of voice bars.
        val rr = r / scale
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = rr * 0.06f
        paint.color = alpha(color, 0.9f)
        val n = 24
        for (i in 0 until n) {
            val ang = (i * 2 * PI / n).toFloat()
            val shape = 0.35f + 0.65f * abs(sin(i * 0.9f + t * 8f) * sin(i * 0.37f - t * 5.3f))
            val r1 = rr * 0.58f
            val r2 = r1 + rr * 0.05f + rr * 0.3f * level * shape
            c.drawLine(cx + r1 * cos(ang), cy + r1 * sin(ang), cx + r2 * cos(ang), cy + r2 * sin(ang), paint)
        }
        // Outer ring, with a spinning gap (fast and amber while thinking).
        paint.strokeWidth = rr * 0.05f
        paint.strokeCap = Paint.Cap.BUTT
        paint.color = alpha(color, 0.85f)
        val o = rr * 0.92f
        c.drawArc(cx - o, cy - o, cx + o, cy + o, spin, 280f, false, paint)
        c.restore()
        if (isAttachedToWindow) postInvalidateOnAnimation()
    }
}

/** The X target that appears at the bottom while you drag the bubble. */
@SuppressLint("ViewConstructor")
internal class CloseTarget(ctx: Context) : View(ctx) {
    var hot = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var grow = 0f
    private var appear = 0f

    override fun onDraw(c: Canvas) {
        appear += (1f - appear) * 0.25f
        grow += ((if (hot) 1f else 0f) - grow) * 0.3f
        val cx = width / 2f; val cy = height / 2f
        // Fade from the bottom edge so the X stands out over any app.
        paint.style = Paint.Style.FILL
        paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, height.toFloat(), 0, 0x99000000.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
        val r = Bubble.dp(context, 30) * (1f + 0.25f * grow) * appear
        paint.color = if (hot) 0xE6FF5A6A.toInt() else 0xCC1B232B.toInt()
        c.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = Bubble.dp(context, 2).toFloat()
        paint.color = 0xFFFFFFFF.toInt()
        c.drawCircle(cx, cy, r, paint)
        val k = r * 0.35f
        paint.strokeCap = Paint.Cap.ROUND
        c.drawLine(cx - k, cy - k, cx + k, cy + k, paint)
        c.drawLine(cx - k, cy + k, cx + k, cy - k, paint)
        if (isAttachedToWindow) postInvalidateOnAnimation()
    }
}
