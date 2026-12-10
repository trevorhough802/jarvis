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
class WakeWordDetector(context: Context, classifierAsset: String = defaultModel(context)) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) }
    private val melSession = env.createSession(context.assets.open("wakeword/melspectrogram.onnx").readBytes(), opts)
    private val embSession = env.createSession(context.assets.open("wakeword/embedding_model.onnx").readBytes(), opts)
    private val clsSession = env.createSession(context.assets.open(classifierAsset).readBytes(), opts)

    private val melIn = melSession.inputNames.first()
    private val embIn = embSession.inputNames.first()
    private val clsIn = clsSession.inputNames.first()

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

    /** @param chunk exactly 1280 PCM16 samples. @return wake word probability 0..1 */
    fun process(chunk: ShortArray): Float {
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
        if (features.size < FEATURE_WINDOW) return 0f

        // 3. Classifier over the last 16 embeddings (~1.3 s of audio).
        val clsInput = FloatArray(FEATURE_WINDOW * 96)
        features.forEachIndexed { i, row -> System.arraycopy(row, 0, clsInput, i * 96, 96) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(clsInput), longArrayOf(1, FEATURE_WINDOW.toLong(), 96)).use { t ->
            clsSession.run(mapOf(clsIn to t)).use { r ->
                @Suppress("UNCHECKED_CAST")
                val out = r.get(0).value as Array<FloatArray>
                return out[0][0]
            }
        }
    }

    override fun close() {
        melSession.close(); embSession.close(); clsSession.close(); opts.close()
    }

    companion object {
        /** Prefer the custom-trained "Jarvis" model; fall back to the stock "Hey Jarvis" model. */
        fun defaultModel(context: Context): String =
            if (context.assets.list("wakeword")?.contains("jarvis.onnx") == true) "wakeword/jarvis.onnx"
            else "wakeword/hey_jarvis_v0.1.onnx"

        const val SAMPLE_RATE = 16000
        const val CHUNK = 1280
        private const val PREV_SAMPLES = 480
        private const val MEL_WINDOW = 76
        private const val FEATURE_WINDOW = 16
    }
}
