package app.jarvis.assistant.wake

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Third wake word detector: a tiny speech recognizer (sherpa-onnx keyword spotter, trained on
 * 10,000 hours of real English speech) that listens for the word "Jarvis" anywhere in a sentence.
 * The openWakeWord models were trained only on synthetic voices; this one was trained on real people,
 * so it should cope better with a real voice, accent and room.
 */
class KeywordWake(private val context: Context) : AutoCloseable {
    private var sensitivity = 0.6f
    private var spotter = build(sensitivity)
    private var stream: OnlineStream = spotter.createStream()
    private val floats = FloatArray(WakeWordDetector.CHUNK)

    private fun build(sens: Float) = KeywordSpotter(
        context.assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = WakeWordDetector.SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "kws/encoder.int8.onnx",
                    decoder = "kws/decoder.int8.onnx",
                    joiner = "kws/joiner.int8.onnx",
                ),
                tokens = "kws/tokens.txt",
                numThreads = 1,
                provider = "cpu",
            ),
            maxActivePaths = 4,
            keywordsFile = "kws/keywords.txt",
            keywordsScore = 1.5f,
            keywordsThreshold = threshold(sens),
            numTrailingBlanks = 1,
        )
    )

    /** Feed one 80 ms chunk. @return true if "Jarvis" was just heard. */
    fun process(chunk: ShortArray, sens: Float): Boolean {
        if (kotlin.math.abs(sens - sensitivity) > 0.03f) {
            // Slider moved: rebuild with the new threshold (rare, takes a fraction of a second).
            stream.release(); spotter.release()
            sensitivity = sens
            spotter = build(sens)
            stream = spotter.createStream()
        }
        for (i in chunk.indices) floats[i] = chunk[i] / 32768f
        stream.acceptWaveform(floats, WakeWordDetector.SAMPLE_RATE)
        var hit = false
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            if (spotter.getResult(stream).keyword.isNotBlank()) {
                hit = true
                spotter.reset(stream)
            }
        }
        return hit
    }

    fun reset() {
        stream.release()
        stream = spotter.createStream()
    }

    override fun close() {
        stream.release(); spotter.release()
    }

    companion object {
        /** Lower threshold = wakes more easily. Sensitivity 0.6 (default) gives 0.10.
         *  Tested on synthetic voices: no false wakes even at 0.05. */
        fun threshold(sensitivity: Float) = (0.3f - 0.33f * sensitivity).coerceIn(0.03f, 0.3f)
    }
}
