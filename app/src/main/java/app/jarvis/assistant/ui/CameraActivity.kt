package app.jarvis.assistant.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import android.os.SystemClock
import android.util.Size
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.jarvis.assistant.ListenerService
import app.jarvis.assistant.Prefs
import app.jarvis.assistant.Status
import app.jarvis.assistant.chat.Conversation
import app.jarvis.assistant.vision.Eyes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Camera mode ("Jarvis Lens"): a live camera view. In Auto mode Jarvis describes what you point at
 * as soon as the view settles on something new; in On request mode he waits for you to ask
 * ("Jarvis, what's this?") or tap Describe.
 */
class CameraActivity : ComponentActivity() {
    @Volatile private var latest: Bitmap? = null
    @Volatile private var latestThumb: IntArray? = null
    @Volatile private var lastFrameAt = 0L
    private val analyzer = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var previewView: PreviewView? = null

    private var auto by mutableStateOf(true)
    private var back by mutableStateOf(true)
    private var busy by mutableStateOf(false)
    private var caption by mutableStateOf("")
    private var hasPermission by mutableStateOf(false)

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        hasPermission = ok
        if (ok) bindCamera() else { Conversation.reply(this, "I'll need camera permission to see, sir."); finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = WeakReference(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        auto = Prefs.getBool(this, PREF_AUTO, true)
        hasPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        setContent { JarvisTheme { Screen() } }
        if (!hasPermission) askPermission.launch(Manifest.permission.CAMERA)
        watch()
    }

    override fun onStart() {
        super.onStart()
        Eyes.camera = Eyes.Source { latest }
        if (hasPermission) bindCamera()
    }

    override fun onStop() {
        super.onStop()
        if (Eyes.camera != null) Eyes.camera = null
        provider?.unbindAll()
        latest = null; latestThumb = null
    }

    override fun onDestroy() {
        if (current?.get() === this) current = null
        analyzer.shutdown()
        super.onDestroy()
    }

    private fun bindCamera() {
        val view = previewView ?: return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val p = future.get()
            provider = p
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
            val analysis = ImageAnalysis.Builder()
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                    ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build())
                .build()
            analysis.setAnalyzer(analyzer) { proxy ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastFrameAt >= 300) {
                    try {
                        val raw = proxy.toBitmap()
                        val deg = proxy.imageInfo.rotationDegrees
                        val frame = if (deg == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
                        latest = frame
                        latestThumb = thumb(frame)
                        lastFrameAt = now
                    } catch (_: Exception) {}
                }
                proxy.close()
            }
            try {
                p.unbindAll()
                p.bindToLifecycle(this, if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
            } catch (e: Exception) {
                caption = "The camera wouldn't start: ${e.message}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Watches the view: answers a question asked before the camera opened, and in Auto mode describes new scenes. */
    private fun watch() = lifecycleScope.launch {
        var described: IntArray? = null
        var prev: IntArray? = null
        var steady = 0
        var lastAt = 0L
        val opened = SystemClock.elapsedRealtime()
        while (true) {
            delay(400)
            val t = latestThumb ?: continue
            val now = SystemClock.elapsedRealtime()
            caption = Eyes.lastSeen.ifBlank { caption }
            steady = if (prev != null && diff(t, prev) < STEADY) steady + 1 else 0
            prev = t
            val talking = Status.phase == Status.Phase.LISTENING || Status.phase == Status.Phase.THINKING || Status.phase == Status.Phase.SPEAKING
            if (busy || Eyes.looking) continue
            val pending = Eyes.pendingCamera
            if (pending != null) {
                Eyes.pendingCamera = null
                describe(pending); described = t; lastAt = now; continue
            }
            if (!auto || talking) continue
            val last = described
            val first = last == null && now - opened > 700
            val changed = last != null && diff(t, last) > CHANGED && steady >= 3 && now - lastAt > 5000
            if (first || changed) { describe(null); described = latestThumb ?: t; lastAt = SystemClock.elapsedRealtime() }
        }
    }

    private suspend fun describe(question: String?) {
        busy = true
        try {
            val text = Eyes.look(this, question ?: Eyes.PROACTIVE, "camera") ?: return
            caption = text
            Conversation.reply(this, text)
        } finally { busy = false }
    }

    /** 16x16 brightness map of a frame, to notice when you point at something new. */
    private fun thumb(b: Bitmap): IntArray {
        val s = Bitmap.createScaledBitmap(b, 16, 16, true)
        val px = IntArray(256)
        s.getPixels(px, 0, 16, 0, 0, 16, 16)
        return IntArray(256) { val c = px[it]; ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10 }
    }

    private fun diff(a: IntArray, b: IntArray): Int { var d = 0; for (i in a.indices) d += abs(a[i] - b[i]); return d / a.size }

    @Composable
    private fun Screen() {
        var phase by remember { mutableStateOf(Status.phase) }
        var partial by remember { mutableStateOf("") }
        LaunchedEffect(Unit) {
            while (true) { phase = if (ListenerService.isRunning) Status.phase else Status.Phase.OFF; partial = Status.partial; delay(80) }
        }
        val thinking = busy || Eyes.looking || phase == Status.Phase.THINKING
        val accent by animateColorAsState(if (thinking) Hud.color(Status.Phase.THINKING) else Hud.color(phase), tween(400), label = "a")
        val scan = rememberInfiniteTransition(label = "scan")
        val y by scan.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Reverse), label = "y")

        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { c ->
                PreviewView(c).also { previewView = it; if (hasPermission) bindCamera() }
            }, modifier = Modifier.fillMaxSize())

            // Viewfinder: soft rounded corner marks, and a gentle scanning sweep while Jarvis is looking.
            Box(Modifier.fillMaxSize().drawBehind {
                val k = 28.dp.toPx(); val w = 2.5.dp.toPx(); val m = 28.dp.toPx(); val rr = 14.dp.toPx()
                val top = size.height * 0.17f; val bottom = size.height * 0.64f
                val c = accent.copy(alpha = 0.95f)
                val st = Stroke(w, cap = StrokeCap.Round)
                fun corner(x: Float, y: Float, sx: Float, sy: Float) {
                    val path = Path().apply {
                        moveTo(x, y + sy * k)
                        lineTo(x, y + sy * rr)
                        quadraticTo(x, y, x + sx * rr, y)
                        lineTo(x + sx * k, y)
                    }
                    drawPath(path, c, style = st)
                }
                corner(m, top, 1f, 1f); corner(size.width - m, top, -1f, 1f)
                corner(m, bottom, 1f, -1f); corner(size.width - m, bottom, -1f, -1f)
                if (thinking) {
                    val ly = top + (bottom - top) * y
                    drawRect(
                        Brush.verticalGradient(listOf(Color.Transparent, c.copy(alpha = 0.22f)), startY = ly - 60.dp.toPx(), endY = ly),
                        topLeft = Offset(m, ly - 60.dp.toPx()), size = androidx.compose.ui.geometry.Size(size.width - 2 * m, 60.dp.toPx())
                    )
                    drawLine(c.copy(alpha = 0.8f), Offset(m, ly), Offset(size.width - m, ly), 1.dp.toPx())
                }
            })
            // Darken the top and bottom so the controls stay readable over any scene.
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                0f to Color.Black.copy(alpha = 0.55f), 0.18f to Color.Transparent, 0.62f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.7f)
            )))

            Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f, fill = false).clip(Shapes.Pill).background(Color.Black.copy(alpha = 0.45f))
                            .border(0.5.dp, Hud.GlassEdge, Shapes.Pill).padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusDot(accent, 8.dp)
                        Text(when {
                            thinking -> "Analyzing"
                            phase == Status.Phase.LISTENING -> "Listening"
                            phase == Status.Phase.SPEAKING -> "Speaking"
                            auto -> "Auto \u00b7 describes what you point at"
                            else -> "Ask me anything"
                        }, style = Type.Footnote.copy(fontWeight = FontWeight.SemiBold), color = Hud.Text, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                    }
                    Spacer(Modifier.weight(0.01f))
                    CircleButton(Icons.Flip, { back = !back; bindCamera() }, size = 42.dp, description = "Flip camera",
                        modifier = Modifier.padding(start = 10.dp))
                    CircleButton(Icons.Close, { finish() }, size = 42.dp, description = "Close", modifier = Modifier.padding(start = 10.dp))
                }
                Spacer(Modifier.weight(1f))
                val shown = if (phase == Status.Phase.LISTENING && partial.isNotBlank()) partial else caption
                if (shown.isNotBlank()) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(min = 60.dp).clip(Shapes.Card).background(Color.Black.copy(alpha = 0.6f))
                            .border(0.5.dp, Hud.GlassEdge, Shapes.Card).padding(horizontal = 18.dp, vertical = 14.dp)
                    ) {
                        Text(if (phase == Status.Phase.LISTENING && partial.isNotBlank()) "YOU" else "JARVIS",
                            style = Type.Eyebrow.copy(fontSize = Type.Caption.fontSize), color = accent)
                        Text(shown, style = Type.Body.copy(fontSize = Type.Headline.fontSize, lineHeight = Type.Headline.lineHeight),
                            color = Hud.Text, maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                // Controls: auto toggle, a big shutter-style Describe button, and Ask.
                Row(
                    Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top
                ) {
                    CircleButton(Icons.Auto, {
                        auto = !auto; Prefs.putBool(this@CameraActivity, PREF_AUTO, auto)
                    }, label = if (auto) "Auto" else "On request", active = auto)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(74.dp).clip(CircleShape).border(3.dp, Color.White.copy(alpha = if (busy) 0.4f else 0.95f), CircleShape)
                                .padding(6.dp).clip(CircleShape).background(if (busy) Hud.Amber else Color.White)
                                .clickable(enabled = !busy) { lifecycleScope.launch { describe(null) } },
                            contentAlignment = Alignment.Center
                        ) { Icon(Icons.Sparkle, "Describe", tint = Hud.Bg, modifier = Modifier.size(26.dp)) }
                        Text("Describe", style = Type.Caption, color = Hud.Text, modifier = Modifier.padding(top = 7.dp))
                    }
                    CircleButton(Icons.Mic, {
                        startService(Intent(this@CameraActivity, ListenerService::class.java).setAction(ListenerService.ACTION_TEST))
                    }, label = "Ask", enabled = ListenerService.isRunning)
                }
            }
        }
    }

    companion object {
        const val PREF_AUTO = "camera_auto"
        private const val STEADY = 10    // average brightness change (0-255) that still counts as holding still
        private const val CHANGED = 26   // change from the last described view that counts as "something new"
        @Volatile private var current: WeakReference<CameraActivity>? = null

        fun closeAll() { current?.get()?.let { a -> a.runOnUiThread { a.finish() } } }
    }
}
