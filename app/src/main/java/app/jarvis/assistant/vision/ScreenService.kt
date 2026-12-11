package app.jarvis.assistant.vision

import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import app.jarvis.assistant.JarvisApp
import app.jarvis.assistant.R
import app.jarvis.assistant.chat.Conversation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Screen sharing with Jarvis. Android asks for permission each time it starts (that's a system rule),
 * then shows its own "sharing" indicator. Jarvis only looks at a frame when you ask him something;
 * nothing is recorded or sent anywhere otherwise.
 */
class ScreenService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Any()
    private var latest: Image? = null
    private var width = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null || projection != null) return START_NOT_STICKY
        // Android requires the foreground notification before the projection is created.
        startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        try { start(code, data) } catch (e: Exception) {
            Log.e("Jarvis", "screen share failed", e)
            Conversation.reply(this, "Sorry sir, Android wouldn't let me see the screen.")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start(code: Int, data: Intent) {
        val ht = HandlerThread("jarvis-screen").also { it.start() }
        thread = ht
        val handler = Handler(ht.looper)
        val mp = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, handler)
        // Half resolution is plenty for reading the screen and keeps uploads small.
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val scale = minOf(1f, 720f / bounds.width())
        val w = (bounds.width() * scale).toInt().coerceAtLeast(2)
        val h = (bounds.height() * scale).toInt().coerceAtLeast(2)
        width = w
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ ir ->
            val img = try { ir.acquireLatestImage() } catch (e: Exception) { null } ?: return@setOnImageAvailableListener
            synchronized(lock) { latest?.close(); latest = img }
        }, handler)
        reader = r
        display = mp.createVirtualDisplay(
            "jarvis-screen", w, h, (resources.displayMetrics.densityDpi * scale).toInt().coerceAtLeast(120),
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler
        )
        Eyes.screen = Eyes.Source { snapshot() }
        sharing = true
        scope.launch {
            delay(900)
            val q = Eyes.pendingScreen
            Eyes.pendingScreen = null
            if (q != null) Eyes.look(this@ScreenService, q, "screen")?.let { Conversation.reply(this@ScreenService, it) }
            else Conversation.reply(this@ScreenService, "I can see your screen now, sir. Ask me anything about it.")
        }
    }

    /** The newest screen frame as a bitmap. */
    private fun snapshot(): Bitmap? = synchronized(lock) {
        val img = latest ?: return null
        val plane = img.planes[0]
        val buf = plane.buffer.also { it.rewind() }
        val rowPixels = plane.rowStride / plane.pixelStride
        val full = Bitmap.createBitmap(rowPixels, img.height, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(buf)
        if (rowPixels == img.width) full else Bitmap.createBitmap(full, 0, 0, img.width, img.height)
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(this, 3, Intent(this, ScreenService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_LISTENING)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("Jarvis can see your screen")
            .setContentText("He only looks when you ask him something.")
            .setOngoing(true)
            .addAction(0, "Stop sharing", stop)
            .build()
    }

    override fun onDestroy() {
        Eyes.screen = null
        sharing = false
        scope.cancel()
        try { display?.release() } catch (_: Exception) {}
        synchronized(lock) { latest?.close(); latest = null }
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        thread?.quitSafely()
        projection = null
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 9
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP = "app.jarvis.SCREEN_STOP"
        @Volatile var sharing = false

        fun stop(context: Context) {
            if (!sharing) return
            context.startService(Intent(context, ScreenService::class.java).setAction(ACTION_STOP))
        }
    }
}
