package app.jarvis.assistant.wake

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    private val clsIns = clsSessions.map { it.inputNames.first() }

    // All working memory is allocated once and reused for every 80 ms chunk, so the always-on loop
    // creates almost no garbage (less garbage collection = less CPU wake-up = less battery).
    // Inputs live in native ("direct") memory that ONNX Runtime reads without copying.
    private val melInput = direct(PREV_SAMPLES + CHUNK)
    private val embInput = direct(MEL_WINDOW * MEL_BINS)
    private val clsInput = direct(FEATURE_WINDOW * EMB_DIM)
    private val melShape = longArrayOf(1, (PREV_SAMPLES + CHUNK).toLong())
    private val embShape = longArrayOf(1, MEL_WINDOW.toLong(), MEL_BINS.toLong(), 1)
    private val clsShape = longArrayOf(1, FEATURE_WINDOW.toLong(), EMB_DIM.toLong())

    private val prevTail = FloatArray(PREV_SAMPLES)                   // last 480 samples of the previous chunk
    private val mel = FloatArray(MEL_WINDOW * MEL_BINS)               // rolling mel frames, oldest first
    private val features = FloatArray(FEATURE_WINDOW * EMB_DIM)       // rolling embeddings, oldest first
    private var featureCount = 0
    private var newFrames = FloatArray(16 * MEL_BINS)

    init { reset() }

    fun reset() {
        prevTail.fill(0f)
        mel.fill(1f)
        features.fill(0f)
        featureCount = 0
    }

    /** @param chunk exactly 1280 PCM16 samples. @return one wake word probability (0..1) per classifier */
    fun process(chunk: ShortArray): FloatArray {
        require(chunk.size == CHUNK)
        // 1. Mel spectrogram over previous 480 samples + this chunk (gives 8 new frames).
        melInput.clear()
        melInput.put(prevTail)
        for (v in chunk) melInput.put(v.toFloat())
        melInput.rewind()
        for (i in 0 until PREV_SAMPLES) prevTail[i] = chunk[CHUNK - PREV_SAMPLES + i].toFloat()

        var frames = 0
        OnnxTensor.createTensor(env, melInput, melShape).use { t ->
            melSession.run(mapOf(melIn to t)).use { r ->
                val out = (r.get(0) as OnnxTensor).floatBuffer   // [1, 1, frames, 32], flat
                frames = out.remaining() / MEL_BINS
                if (newFrames.size < out.remaining()) newFrames = FloatArray(out.remaining())
                out.get(newFrames, 0, out.remaining())
            }
        }
        // Slide the window left by the new frames and append them (scaled as openWakeWord does).
        val keep = (MEL_WINDOW - frames).coerceAtLeast(0)
        val skip = (frames - MEL_WINDOW).coerceAtLeast(0)
        System.arraycopy(mel, (MEL_WINDOW - keep) * MEL_BINS, mel, 0, keep * MEL_BINS)
        for (k in 0 until (frames - skip) * MEL_BINS) mel[keep * MEL_BINS + k] = newFrames[skip * MEL_BINS + k] / 10f + 2f

        // 2. One speech embedding from the latest 76 mel frames.
        embInput.clear(); embInput.put(mel); embInput.rewind()
        OnnxTensor.createTensor(env, embInput, embShape).use { t ->
            embSession.run(mapOf(embIn to t)).use { r ->
                val out = (r.get(0) as OnnxTensor).floatBuffer   // [1, 1, 1, 96]
                System.arraycopy(features, EMB_DIM, features, 0, (FEATURE_WINDOW - 1) * EMB_DIM)
                out.get(features, (FEATURE_WINDOW - 1) * EMB_DIM, EMB_DIM)
            }
        }
        if (featureCount < FEATURE_WINDOW) featureCount++
        if (featureCount < FEATURE_WINDOW) return FloatArray(clsSessions.size)

        // 3. Each classifier looks at the last 16 embeddings (~1.3 s of audio).
        clsInput.clear(); clsInput.put(features); clsInput.rewind()
        val scores = FloatArray(clsSessions.size)
        OnnxTensor.createTensor(env, clsInput, clsShape).use { t ->
            clsSessions.forEachIndexed { i, session ->
                session.run(mapOf(clsIns[i] to t)).use { r ->
                    scores[i] = (r.get(0) as OnnxTensor).floatBuffer.get(0)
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
        private const val MEL_BINS = 32
        private const val EMB_DIM = 96

        private fun direct(floats: Int): FloatBuffer =
            ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
