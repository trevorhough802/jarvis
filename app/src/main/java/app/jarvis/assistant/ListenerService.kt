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
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.speech.SpeechRecognizer
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.VibratorManager
import android.app.NotificationManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.jarvis.assistant.brain.Brain
import app.jarvis.assistant.brain.SkillRegistry
import app.jarvis.assistant.chat.Conversation
import app.jarvis.assistant.speech.AudioFeed
import app.jarvis.assistant.speech.CommandListener
import app.jarvis.assistant.speech.Speaker
import app.jarvis.assistant.ui.MainActivity
import app.jarvis.assistant.update.PushListener
import app.jarvis.assistant.wake.KeywordWake
import app.jarvis.assistant.wake.WakeGate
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
    @Volatile private var paused = false            // true = release the microphone entirely (MIC mode)
    @Volatile private var detecting = true          // false = don't look for the wake word (busy with a command)
    @Volatile private var micOpen = false
    @Volatile private var feed: AudioFeed? = null   // where to send live audio while a command is heard (STREAM mode)
    @Volatile private var commandPeak = 0f          // loudest mic level heard during the current command
    private var lastSource = CommandListener.Source.MIC
    private var failStreak = 0
    private var audioThread: Thread? = null
    private lateinit var speaker: Speaker
    private lateinit var commands: CommandListener
    private lateinit var brain: Brain
    private var push: PushListener? = null
    private var tone: ToneGenerator? = null
    private var commandWatchdog: Runnable? = null
    private var asideToken = 0                       // bumps when a newer command or remark replaces the current one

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
            ACTION_TEST -> { main.post { onWake(fromWakeWord = false) }; return START_STICKY }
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
        feed?.close(); feed = null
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
        val recent = ArrayDeque<ShortArray>()   // the last second of audio, sent along with a command
        var wasDetecting = true
        // Battery saver: let the detectors sleep while the room is quiet (can be turned off remotely).
        val gate = if (SkillRegistry.config.optBoolean("wake_power_saver", true)) WakeGate() else null
        val silentScores = FloatArray(models.size)
        try {
            while (running) {
                if (paused) {
                    record?.let { it.stop(); it.release() }; record = null
                    micOpen = false
                    Thread.sleep(50); continue
                }
                if (record == null) {
                    record = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeWordDetector.SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(minBuf, WakeWordDetector.CHUNK * 8)  // room for the catch-up burst
                    )
                    if (record.state != AudioRecord.STATE_INITIALIZED) {
                        record.release(); record = null
                        Status.state = "Can't open the microphone"
                        Status.phase = Status.Phase.ERROR
                        Status.problem = "Android would not give Jarvis the microphone. Check Microphone permission, and that mic access is on in quick settings."
                        Thread.sleep(1000); continue
                    }
                    record.startRecording()
                    micOpen = true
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
                recent.addLast(chunk.copyOf()); while (recent.size > PREROLL_CHUNKS) recent.removeFirst()

                // Microphone level, and a warning if Android is feeding us pure silence (mic blocked).
                var sum = 0.0; var peak = 0
                for (v in chunk) { sum += v.toDouble() * v; val a = kotlin.math.abs(v.toInt()); if (a > peak) peak = a }
                val rms = kotlin.math.sqrt(sum / chunk.size)
                Status.micLevel = kotlin.math.sqrt(rms / 3000.0).coerceIn(0.0, 1.0).toFloat()
                val now = SystemClock.elapsedRealtime()
                if (peak == 0) {
                    if (silentSince == 0L) silentSince = now
                    if (now - silentSince > 4000) Status.problem =
                        "The microphone is sending pure silence. Another app may be using it, or mic access is turned off in quick settings."
                } else {
                    if (silentSince != 0L && Status.problem.startsWith("The microphone is sending")) Status.problem = ""
                    silentSince = 0L
                }

                // Busy with a command: pass the audio to the speech recognizer instead of looking for "Jarvis".
                feed?.let { f ->
                    if (f.wantsPreroll) { f.wantsPreroll = false; for (c in recent) f.offer(c) } else f.offer(chunk)
                    if (Status.micLevel > commandPeak) commandPeak = Status.micLevel
                }
                if (!detecting) { wasDetecting = false; continue }
                if (!wasDetecting) {
                    wasDetecting = true
                    detector?.reset(); keyword?.reset(); hits.fill(0); cooldown = 6
                }

                val toRun = gate?.offer(chunk, rms) ?: listOf(chunk)
                if (toRun.isEmpty()) {
                    // Quiet room: the detectors are asleep. Nothing can be a wake word.
                    if (cooldown > 0) cooldown--
                    hits.fill(0); lastScore = 0f
                    Status.report(silentScores, false)
                    continue
                }
                val sensitivity = Prefs.sensitivity(applicationContext)
                // When a sound has just started, the detectors first catch up on the lead-in audio;
                // only the newest chunk's scores count (the lead-in was quiet by definition).
                var scores = silentScores
                var kwHit = false
                for (c in toRun) {
                    scores = detector?.process(c) ?: silentScores
                    kwHit = kwHit or try { keyword?.process(c, sensitivity) == true } catch (t: Throwable) {
                        Status.engineErrors["Speech detector"] = t.message ?: t.toString(); false
                    }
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
                    detecting = false
                    main.post { onWake(fromWakeWord = true) }
                }
            }
        } finally {
            micOpen = false
            record?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
            detector?.close()
            keyword?.close()
        }
    }

    /** Wake word heard: chime, listen for the command, act, answer out loud, then go back to listening. */
    private fun onWake(fromWakeWord: Boolean) {
        asideToken++
        detecting = false
        val pm = getSystemService(PowerManager::class.java)
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jarvis:command").apply { acquire(60_000) }
        speaker.stop()
        tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        buzz()
        // Open the connection to the AI while you're still speaking, so the answer starts sooner.
        brain.warmUp()
        Status.partial = ""
        setState("Heard you. Listening for your command...", Status.Phase.LISTENING)
        // Safety net: if the speech recognizer or the AI never answers, go back to listening anyway.
        commandWatchdog?.let { main.removeCallbacks(it) }
        commandWatchdog = Runnable {
            Log.w(TAG, "command watchdog fired")
            Status.problem = "A command took too long, so Jarvis went back to listening."
            commands.cancel(); speaker.stop(); resume(wl)
        }.also { main.postDelayed(it, 45_000) }
        val useStream = Build.VERSION.SDK_INT >= 33 && Prefs.getString(this, "speech_mode", "stream") != "mic"
        hearCommand(if (useStream) CommandListener.Source.STREAM else CommandListener.Source.MIC, fromWakeWord, wl, retried = false)
    }

    /** Get the spoken command, by streaming Jarvis's own microphone (no hand-over) or letting the recognizer use the mic. */
    private fun hearCommand(source: CommandListener.Source, preroll: Boolean, wl: PowerManager.WakeLock, retried: Boolean) {
        lastSource = source
        commandPeak = 0f
        val onOutcome: (CommandListener.Outcome) -> Unit = { o ->
            feed?.close(); feed = null
            handleOutcome(o, source, preroll, wl, retried)
        }
        if (source == CommandListener.Source.STREAM) {
            val pipe = try { ParcelFileDescriptor.createPipe() } catch (e: Exception) { null }
            if (pipe == null) { hearCommand(CommandListener.Source.MIC, preroll, wl, true); return }
            feed = AudioFeed(pipe[1], preroll)
            commands.listen(pipe[0], onEndOfAudio = { feed?.close() }) { o ->
                try { pipe[0].close() } catch (_: Exception) {}; onOutcome(o)
            }
        } else {
            // Hand the microphone over: release ours, and only start the recognizer once it's really free.
            paused = true
            val started = SystemClock.elapsedRealtime()
            val startWhenFree = object : Runnable {
                override fun run() {
                    if (micOpen && SystemClock.elapsedRealtime() - started < 1500) { main.postDelayed(this, 50); return }
                    commands.listen(null, onResult = onOutcome)
                }
            }
            main.postDelayed(startWhenFree, 100)
        }
    }

    private fun handleOutcome(o: CommandListener.Outcome, source: CommandListener.Source, preroll: Boolean,
                              wl: PowerManager.WakeLock, retried: Boolean) {
        val text = o.text
        Log.i(TAG, "heard ($source, ${o.recognizer}): '$text' error=${o.error}")
        if (text.isBlank()) {
            val why = o.error?.let { CommandListener.describe(it) } ?: "returned nothing"
            val spoke = commandPeak > 0.35f
            Status.problem = "Speech recognizer (${o.recognizer}, ${if (source == CommandListener.Source.STREAM) "shared mic" else "own mic"}) $why." +
                if (spoke) " Your voice did reach the microphone." else ""
            lastHeard = "(didn't catch anything)"
            // Streaming not supported here: try again right away the classic way, and remember it.
            val streamBroken = source == CommandListener.Source.STREAM &&
                o.error != SpeechRecognizer.ERROR_NO_MATCH && o.error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            if (spoke || streamBroken) failStreak++ else failStreak = 0
            if (failStreak >= 2 || streamBroken) {
                failStreak = 0
                val other = if (source == CommandListener.Source.STREAM) CommandListener.Source.MIC else CommandListener.Source.STREAM
                if (other == CommandListener.Source.MIC || Build.VERSION.SDK_INT >= 33) {
                    Prefs.putString(this, "speech_mode", if (other == CommandListener.Source.MIC) "mic" else "stream")
                    Log.w(TAG, "switching command audio to $other")
                }
                if (streamBroken && !retried) {
                    tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
                    hearCommand(CommandListener.Source.MIC, false, wl, retried = true)
                    return
                }
            }
            resume(wl); return
        }
        failStreak = 0
        if (Status.problem.startsWith("Speech recognizer")) Status.problem = ""
        lastHeard = text
        paused = false   // reopen our mic (if it was handed over) but keep wake detection off while busy
        setState("Thinking...", Status.Phase.THINKING)
        Conversation.add(this, true, text)
        scope.launch {
            val reply = try { Conversation.process(this@ListenerService, text, brain) } catch (e: Exception) {
                Log.e(TAG, "brain", e); Brain.Reply("Sorry, something went wrong.")
            }
            lastReply = reply.text
            if (reply.text.isBlank()) { resume(wl); return@launch }
            setState("Speaking...", Status.Phase.SPEAKING)
            speaker.speak(reply.text) {
                main.post {
                    if (reply.followUp) { if (wl.isHeld) wl.release(); onWake(fromWakeWord = false) } else resume(wl)
                }
            }
        }
    }

    /** A message typed in the chat: same brain, reply spoken unless text mode is on. */
    fun handleTyped(text: String) = main.post {
        commandWatchdog?.let { main.removeCallbacks(it) }; commandWatchdog = null
        commands.cancel(); feed?.close(); feed = null
        speaker.stop()
        detecting = false
        paused = false
        lastHeard = text
        setState("Thinking...", Status.Phase.THINKING)
        val token = ++asideToken
        scope.launch {
            val reply = try { Conversation.process(this@ListenerService, text, brain) } catch (e: Exception) {
                Log.e(TAG, "brain", e); Brain.Reply("Sorry, something went wrong.")
            }
            if (token != asideToken) return@launch
            lastReply = reply.text
            if (reply.text.isBlank()) { idleAfterAside(token); return@launch }
            speakAside(reply.text, token)
        }
    }

    /**
     * Say something outside a normal command (camera descriptions, screen share news, typed replies).
     * If a spoken command is in progress, it's only written to the chat so it doesn't talk over you.
     */
    fun say(text: String) = main.post {
        if (Status.phase == Status.Phase.LISTENING || Status.phase == Status.Phase.THINKING) {
            Conversation.add(this, false, text); return@post
        }
        lastReply = text
        speakAside(text, ++asideToken)
    }

    private fun speakAside(text: String, token: Int) {
        detecting = false
        setState("Speaking...", Status.Phase.SPEAKING)
        speaker.speak(text) { main.post { idleAfterAside(token) } }
    }

    private fun idleAfterAside(token: Int) {
        if (token != asideToken || Status.phase == Status.Phase.LISTENING) return
        detecting = true
        setState("Listening for \"Jarvis\"", Status.Phase.IDLE)
    }

    /** Text mode was switched on: stop talking now. */
    fun stopSpeaking() = main.post { speaker.stop(); if (Status.phase == Status.Phase.SPEAKING) idleAfterAside(asideToken) }

    private fun resume(wl: PowerManager.WakeLock) {
        commandWatchdog?.let { main.removeCallbacks(it) }; commandWatchdog = null
        feed?.close(); feed = null
        if (wl.isHeld) wl.release()
        paused = false
        detecting = true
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
        /** About one second of audio from before the beep goes to the recognizer with the command. */
        private const val PREROLL_CHUNKS = 12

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
