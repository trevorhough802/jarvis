package app.jarvis.assistant.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.FloatBuffer

/**
 * On-device wake word detection, a Kotlin port of openWakeWord's streaming pipeline:
 *   16 kHz audio -> mel spectrogram -> speech embeddings -> wake word classifier.
 * Feed it 1280-sample (80 ms) chunks; it returns a score from 0 to 1 for each chunk.
 * The classifier file is swappable, so a custom "Jarvis" model can replace the default.
 */
class WakeWordDetector(context: Context, val classifierAssets: List<String> = defaultModels(context)) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) }
    private val melSession = env.createSession(context.assets.open("wakeword/melspectrogram.onnx").readBytes(), opts)
    private val embSession = env.createSession(context.assets.open("wakeword/embedding_model.onnx").readBytes(), opts)
    private val clsSessions = classifierAssets.map { env.createSession(context.assets.open(it).readBytes(), opts) }

    private val melIn = melSession.inputNames.first()
    private val embIn = embSession.inputNames.first()

    private val prevTail = FloatArray(PREV_SAMPLES)            // last 480 samples of the previous chunk
    private val melFrames = ArrayDeque<FloatArray>()            // rolling mel frames (32 values each)
    private val features = ArrayDeque<FloatArray>()             // rolling embeddings (96 values each)

    init { reset() }

    fun reset() {
        prevTail.fill(0f)
        melFrames.clear()
        repeat(MEL_WINDOW) { melFrames.addLast(FloatArray(32) { 1f }) }
        features.clear()
    }

    /** @param chunk exactly 1280 PCM16 samples. @return one wake word probability (0..1) per classifier */
    fun process(chunk: ShortArray): FloatArray {
        require(chunk.size == CHUNK)
        // 1. Mel spectrogram over previous 480 samples + this chunk (gives 8 new frames).
        val input = FloatArray(PREV_SAMPLES + CHUNK)
        System.arraycopy(prevTail, 0, input, 0, PREV_SAMPLES)
        for (i in chunk.indices) input[PREV_SAMPLES + i] = chunk[i].toFloat()
        for (i in 0 until PREV_SAMPLES) prevTail[i] = chunk[CHUNK - PREV_SAMPLES + i].toFloat()

        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, input.size.toLong())).use { t ->
            melSession.run(mapOf(melIn to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val out = r.get(0).value as Array<Array<Array<FloatArray>>>
                for (frame in out[0][0]) {
                    melFrames.addLast(FloatArray(32) { frame[it] / 10f + 2f })
                }
            }
        }
        while (melFrames.size > MEL_WINDOW) melFrames.removeFirst()

        // 2. One speech embedding from the latest 76 mel frames.
        val embIn4d = FloatArray(MEL_WINDOW * 32)
        melFrames.forEachIndexed { f, row -> System.arraycopy(row, 0, embIn4d, f * 32, 32) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(embIn4d), longArrayOf(1, MEL_WINDOW.toLong(), 32, 1)).use { t ->
            embSession.run(mapOf(embIn to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val out = r.get(0).value as Array<Array<Array<FloatArray>>>
                features.addLast(out[0][0][0].copyOf())
            }
        }
        while (features.size > FEATURE_WINDOW) features.removeFirst()
        if (features.size < FEATURE_WINDOW) return FloatArray(clsSessions.size)

        // 3. Each classifier looks at the last 16 embeddings (~1.3 s of audio).
        val clsInput = FloatArray(FEATURE_WINDOW * 96)
        features.forEachIndexed { i, row -> System.arraycopy(row, 0, clsInput, i * 96, 96) }
        val scores = FloatArray(clsSessions.size)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(clsInput), longArrayOf(1, FEATURE_WINDOW.toLong(), 96)).use { t ->
            clsSessions.forEachIndexed { i, session ->
                session.run(mapOf(session.inputNames.first() to t)).use { r ->
                    @Suppress("UNCHECKED_CAST")
                    scores[i] = (r.get(0).value as Array<FloatArray>)[0][0]
                }
            }
        }
        return scores
    }

    override fun close() {
        melSession.close(); embSession.close(); clsSessions.forEach { it.close() }; opts.close()
    }

    companion object {
        const val CUSTOM_MODEL = "wakeword/jarvis.onnx"
        const val STOCK_MODEL = "wakeword/hey_jarvis_v0.1.onnx"

        /** Run the custom-trained "Jarvis" model (catches "Jarvis" anywhere in a sentence) alongside the
         *  stock "Hey Jarvis" model; either one can wake Jarvis. */
        fun defaultModels(context: Context): List<String> =
            if (context.assets.list("wakeword")?.contains("jarvis.onnx") == true) listOf(CUSTOM_MODEL, STOCK_MODEL)
            else listOf(STOCK_MODEL)

        /**
         * Score needed to wake, per model, from the sensitivity slider (0.2..0.9, default 0.6).
         * Tuned on 10.7 h of everyday audio with the 2-frame rule: custom model at 0.74 (default) gives
         * about 0.9 false wakes/hour; stock at 0.5 gives about 0.2. Real voices scored lower than the
         * synthetic test set, so the custom model is a little more forgiving than before.
         */
        fun threshold(model: String, sensitivity: Float): Float =
            if (model == CUSTOM_MODEL) 0.95f - 0.35f * sensitivity else 1.1f - sensitivity

        /** Short name shown in the app for each detector. */
        fun label(model: String) = if (model == CUSTOM_MODEL) "Jarvis model" else "Hey Jarvis model"

        /** A wake needs this many consecutive 80 ms frames above threshold; halves false wakes. */
        const val CONSECUTIVE_FRAMES = 2

        const val SAMPLE_RATE = 16000
        const val CHUNK = 1280
        private const val PREV_SAMPLES = 480
        private const val MEL_WINDOW = 76
        private const val FEATURE_WINDOW = 16
    }
}
