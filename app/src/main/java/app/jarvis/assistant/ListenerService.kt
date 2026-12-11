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
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.app.NotificationManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.jarvis.assistant.brain.Brain
import app.jarvis.assistant.speech.CommandListener
import app.jarvis.assistant.speech.Speaker
import app.jarvis.assistant.ui.MainActivity
import app.jarvis.assistant.update.PushListener
import app.jarvis.assistant.wake.KeywordWake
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
    private var commandWatchdog: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        speaker = Speaker(this)
        commands = CommandListener(this)
        brain = Brain(this)
        tone = try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 90) } catch (e: Exception) { null }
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
            Status.state = "Starting..."
            Status.phase = Status.Phase.IDLE
            Status.problem = ""
            Status.engineErrors.clear()
            startAudioLoop()
            push = PushListener(applicationContext).also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        Status.state = "Off"
        Status.phase = Status.Phase.OFF
        commandWatchdog?.let { main.removeCallbacks(it) }
        push?.stop()
        commands.cancel()
        speaker.shutdown()
        tone?.release()
        scope.cancel()
        instance = null
        super.onDestroy()
    }

    private fun buildNotification(text: String = "Listening for \"Jarvis\""): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ListenerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, JarvisApp.CHANNEL_LISTENING)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("Jarvis")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    /** Runs the audio loop; if it ever crashes, report why and restart it after 2 seconds. */
    private fun startAudioLoop() {
        audioThread = thread(name = "jarvis-audio", priority = Thread.NORM_PRIORITY) {
            while (running) {
                try {
                    audioLoop()
                } catch (t: Throwable) {
                    Log.e(TAG, "audio loop crashed", t)
                    Status.problem = "Listening stopped unexpectedly (${t.javaClass.simpleName}); restarting."
                    try { Thread.sleep(2000) } catch (_: InterruptedException) {}
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun audioLoop() {
        // Load each wake word detector separately, so one failing never silences the others.
        val detector = try { WakeWordDetector(applicationContext) } catch (t: Throwable) {
            Log.e(TAG, "wake word model failed", t); Status.engineErrors["Jarvis models"] = t.message ?: t.toString(); null
        }
        val keyword = try { KeywordWake(applicationContext) } catch (t: Throwable) {
            Log.e(TAG, "keyword spotter failed", t); Status.engineErrors["Speech detector"] = t.message ?: t.toString(); null
        }
        if (detector == null && keyword == null) {
            Status.state = "Wake word engine failed to load"
            Status.phase = Status.Phase.ERROR
            Status.problem = "None of the wake word detectors could start. Use Talk now while this gets fixed."
            Thread.sleep(30_000); return
        }
        val models = detector?.classifierAssets.orEmpty()
        val labels = models.map { WakeWordDetector.label(it) } + (if (keyword != null) listOf(KEYWORD_LABEL) else emptyList())
        Status.detectors = labels
        val minBuf = AudioRecord.getMinBufferSize(
            WakeWordDetector.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val chunk = ShortArray(WakeWordDetector.CHUNK)
        var record: AudioRecord? = null
        var cooldown = 0
        val hits = IntArray(models.size)
        var silentSince = 0L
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
                        record.release(); record = null
                        Status.state = "Can't open the microphone"
                        Status.phase = Status.Phase.ERROR
                        Status.problem = "Android would not give Jarvis the microphone. Check Microphone permission, and that mic access is on in quick settings."
                        Thread.sleep(1000); continue
                    }
                    record.startRecording()
                    detector?.reset(); keyword?.reset()
                    cooldown = 10
                    silentSince = 0L
                    Status.state = "Listening for \"Jarvis\""
                    Status.phase = Status.Phase.IDLE
                }
                var read = 0
                while (read < chunk.size && running && !paused) {
                    val n = record.read(chunk, read, chunk.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < chunk.size) continue

                // Microphone level, and a warning if Android is feeding us pure silence (mic blocked).
                var sum = 0.0; var peak = 0
                for (v in chunk) { sum += v.toDouble() * v; val a = kotlin.math.abs(v.toInt()); if (a > peak) peak = a }
                Status.micLevel = kotlin.math.sqrt(kotlin.math.sqrt(sum / chunk.size) / 3000.0).coerceIn(0.0, 1.0).toFloat()
                val now = SystemClock.elapsedRealtime()
                if (peak == 0) {
                    if (silentSince == 0L) silentSince = now
                    if (now - silentSince > 4000) Status.problem =
                        "The microphone is sending pure silence. Another app may be using it, or mic access is turned off in quick settings."
                } else {
                    if (silentSince != 0L && Status.problem.startsWith("The microphone is sending")) Status.problem = ""
                    silentSince = 0L
                }

                val sensitivity = Prefs.sensitivity(applicationContext)
                val scores = detector?.process(chunk) ?: FloatArray(0)
                val kwHit = try { keyword?.process(chunk, sensitivity) == true } catch (t: Throwable) {
                    Status.engineErrors["Speech detector"] = t.message ?: t.toString(); false
                }
                if (cooldown > 0) { cooldown--; hits.fill(0); continue }
                lastScore = scores.maxOrNull() ?: 0f
                Status.report(scores, kwHit)
                var wokeBy: String? = if (kwHit) KEYWORD_LABEL else null
                scores.forEachIndexed { i, sc ->
                    val th = WakeWordDetector.threshold(models[i], sensitivity)
                    hits[i] = if (sc >= th) hits[i] + 1 else 0
                    if (hits[i] >= WakeWordDetector.CONSECUTIVE_FRAMES && wokeBy == null) wokeBy = labels[i]
                }
                if (wokeBy != null) {
                    hits.fill(0)
                    Status.lastWakeAt = System.currentTimeMillis()
                    Status.lastWakeBy = wokeBy!!
                    paused = true
                    main.post { onWake() }
                }
            }
        } finally {
            record?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
            detector?.close()
            keyword?.close()
        }
    }

    /** Wake word heard: chime, listen for the command, act, answer out loud, then go back to listening. */
    private fun onWake() {
        paused = true
        val pm = getSystemService(PowerManager::class.java)
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:command").apply { acquire(60_000) }
        speaker.stop()
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        buzz()
        Status.partial = ""
        setState("Heard you. Listening for your command...", Status.Phase.LISTENING)
        // Safety net: if the speech recognizer or the AI never answers, go back to listening anyway.
        commandWatchdog?.let { main.removeCallbacks(it) }
        commandWatchdog = Runnable {
            Log.w(TAG, "command watchdog fired")
            Status.problem = "A command took too long, so Jarvis went back to listening."
            commands.cancel(); speaker.stop(); resume(wl)
        }.also { main.postDelayed(it, 45_000) }
        main.postDelayed({
            commands.listen { text ->
                Log.i(TAG, "heard: $text")
                lastHeard = text
                if (text.isBlank()) {
                    lastHeard = "(didn't catch anything)"
                    resume(wl); return@listen
                }
                setState("Thinking...", Status.Phase.THINKING)
                scope.launch {
                    val reply = try { brain.handle(text) } catch (e: Exception) {
                        Log.e(TAG, "brain", e); Brain.Reply("Sorry, something went wrong.")
                    }
                    lastReply = reply.text
                    if (reply.text.isBlank()) { resume(wl); return@launch }
                    setState("Speaking...", Status.Phase.SPEAKING)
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
        commandWatchdog?.let { main.removeCallbacks(it) }; commandWatchdog = null
        if (wl.isHeld) wl.release()
        paused = false
        setState("Listening for \"Jarvis\"", Status.Phase.IDLE)
    }

    /** Update the on-screen status and the notification text. */
    private fun setState(text: String, phase: Status.Phase) {
        Status.state = text
        Status.phase = phase
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
        } catch (_: Exception) {}
    }

    /** A short buzz on wake, so you can feel that Jarvis heard you even with the volume down. */
    private fun buzz() {
        try {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
                ?.vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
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
        const val KEYWORD_LABEL = "Speech detector"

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
