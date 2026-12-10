package app.jarvis.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.jarvis.assistant.brain.Brain
import app.jarvis.assistant.speech.CommandListener
import app.jarvis.assistant.speech.Speaker
import app.jarvis.assistant.ui.MainActivity
import app.jarvis.assistant.update.PushListener
import app.jarvis.assistant.wake.WakeWordDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/**
 * The always-on part of Jarvis. Runs as a foreground service (the "Jarvis is listening" notification),
 * reads the microphone in 80 ms chunks, and when it hears the wake word, hands off to the speech
 * recognizer, the brain, and the voice.
 */
class ListenerService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var running = false
    @Volatile private var paused = false
    private var audioThread: Thread? = null
    private lateinit var speaker: Speaker
    private lateinit var commands: CommandListener
    private lateinit var brain: Brain
    private var push: PushListener? = null
    private var tone: ToneGenerator? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        speaker = Speaker(this)
        commands = CommandListener(this)
        brain = Brain(this)
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 70) } catch (e: Exception) { null }
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_TEST -> { main.post { onWake() }; return START_STICKY }
        }
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        if (!running) {
            running = true
            startAudioLoop()
            push = PushListener(applicationContext).also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        push?.stop()
        commands.cancel()
        speaker.shutdown()
        tone?.release()
        scope.cancel()
        instance = null
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ListenerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_LISTENING)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("Jarvis is listening")
            .setContentText("Say \"Jarvis\" followed by a command.")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun startAudioLoop() {
        audioThread = thread(name = "jarvis-audio", priority = Thread.NORM_PRIORITY) {
            val detector = try { WakeWordDetector(applicationContext) } catch (e: Exception) {
                Log.e(TAG, "wake word model failed", e); running = false; return@thread
            }
            val minBuf = AudioRecord.getMinBufferSize(
                WakeWordDetector.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val chunk = ShortArray(WakeWordDetector.CHUNK)
            var record: AudioRecord? = null
            var cooldown = 0
            val hits = IntArray(detector.classifierAssets.size)
            try {
                while (running) {
                    if (paused) {
                        record?.let { it.stop(); it.release() }; record = null
                        Thread.sleep(100); continue
                    }
                    if (record == null) {
                        record = AudioRecord(
                            MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeWordDetector.SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                            maxOf(minBuf, WakeWordDetector.CHUNK * 4)
                        )
                        if (record.state != AudioRecord.STATE_INITIALIZED) {
                            record.release(); record = null; Thread.sleep(1000); continue
                        }
                        record.startRecording()
                        detector.reset()
                        cooldown = 10
                    }
                    var read = 0
                    while (read < chunk.size && running && !paused) {
                        val n = record.read(chunk, read, chunk.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    if (read < chunk.size) continue
                    val scores = detector.process(chunk)
                    if (cooldown > 0) { cooldown--; hits.fill(0); continue }
                    lastScore = scores.maxOrNull() ?: 0f
                    val sensitivity = Prefs.sensitivity(applicationContext)
                    var wake = false
                    scores.forEachIndexed { i, sc ->
                        val th = WakeWordDetector.threshold(detector.classifierAssets[i], sensitivity)
                        hits[i] = if (sc >= th) hits[i] + 1 else 0
                        if (hits[i] >= WakeWordDetector.CONSECUTIVE_FRAMES) wake = true
                    }
                    if (wake) {
                        hits.fill(0)
                        paused = true
                        main.post { onWake() }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "audio loop", e)
            } finally {
                record?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
                detector.close()
            }
        }
    }

    /** Wake word heard: chime, listen for the command, act, answer out loud, then go back to listening. */
    private fun onWake() {
        paused = true
        val pm = getSystemService(PowerManager::class.java)
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:command").apply { acquire(60_000) }
        speaker.stop()
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
        main.postDelayed({
            commands.listen { text ->
                Log.i(TAG, "heard: $text")
                lastHeard = text
                if (text.isBlank()) { resume(wl); return@listen }
                scope.launch {
                    val reply = try { brain.handle(text) } catch (e: Exception) {
                        Log.e(TAG, "brain", e); Brain.Reply("Sorry, something went wrong.")
                    }
                    lastReply = reply.text
                    if (reply.text.isBlank()) { resume(wl); return@launch }
                    speaker.speak(reply.text) {
                        main.post {
                            if (reply.followUp) onWake() else resume(wl)
                        }
                    }
                }
            }
        }, 150)
    }

    private fun resume(wl: PowerManager.WakeLock) {
        if (wl.isHeld) wl.release()
        paused = false
    }

    companion object {
        private const val TAG = "Jarvis"
        private const val NOTIFICATION_ID = 7
        const val ACTION_STOP = "app.jarvis.STOP"
        const val ACTION_TEST = "app.jarvis.TEST"
        @Volatile var instance: ListenerService? = null
        @Volatile var lastScore = 0f
        @Volatile var lastHeard = ""
        @Volatile var lastReply = ""

        val isRunning get() = instance != null

        /** @return false if Android refused to start the microphone service from the background. */
        fun tryStart(context: Context): Boolean {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
            return try {
                ContextCompat.startForegroundService(context, Intent(context, ListenerService::class.java))
                true
            } catch (e: Exception) {
                Log.w(TAG, "could not start service", e); false
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ListenerService::class.java).setAction(ACTION_STOP))
        }
    }
}
