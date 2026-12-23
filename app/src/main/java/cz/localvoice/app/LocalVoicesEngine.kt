package cz.localvoice.app

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import java.io.File

/** A loaded speech model. Not thread-safe; [LocalVoiceSynth] serializes calls. */
internal interface LocalVoiceEngine {
    val sampleRate: Int
    val numSpeakers: Int

    /** [keepGoing] is polled between native batches; returning false stops early. */
    fun generate(text: String, speaker: Int, speed: Float, language: String, keepGoing: () -> Boolean): FloatArray

    fun release()
}

// sherpa looks up invoke([F)Ljava/lang/Integer; via JNI. A desugared lambda exposes
// only invoke(Object), which makes Android abort the process on the first synthesis.
internal class VoiceProgressCallback(private val keepGoing: () -> Boolean) : (FloatArray) -> Int {
    override fun invoke(samples: FloatArray): Int = if (keepGoing()) 1 else 0
}

internal class SherpaVoiceEngine private constructor(private val tts: OfflineTts) : LocalVoiceEngine {
    override val sampleRate: Int = tts.sampleRate()
    override val numSpeakers: Int = tts.numSpeakers()

    override fun generate(
        text: String,
        speaker: Int,
        speed: Float,
        language: String,
        keepGoing: () -> Boolean,
    ): FloatArray {
        val config = GenerationConfig(sid = speaker, speed = speed, extra = mapOf("lang" to language))
        // The callback must not throw across JNI. Supertonic ignores its result, so the
        // caller also stops between its own sentence chunks.
        return tts.generateWithConfigAndCallback(text, config, VoiceProgressCallback(keepGoing)).samples
    }

    override fun release() {
        tts.release()
        NativeMemory.returnFreed()
    }

    companion object {
        fun open(spec: LocalVoiceSpec, directory: File): SherpaVoiceEngine {
            fun path(name: String): String = File(directory, spec.file(name).path).absolutePath
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
            val model = when (spec.engine) {
                LocalVoiceEngineKind.POCKET -> error("Pocket TTS uses its own frame decoder")
                LocalVoiceEngineKind.SUPERTONIC -> OfflineTtsModelConfig(
                    supertonic = OfflineTtsSupertonicModelConfig(
                        durationPredictor = path("duration_predictor.int8.onnx"),
                        textEncoder = path("text_encoder.int8.onnx"),
                        vectorEstimator = path("vector_estimator.int8.onnx"),
                        vocoder = path("vocoder.int8.onnx"),
                        ttsJson = path("tts.json"),
                        unicodeIndexer = path("unicode_indexer.bin"),
                        voiceStyle = path("voice.bin"),
                    ),
                    numThreads = threads,
                )
                // A multilingual Kokoro needs a lexicon or a fixed language at load time, or the
                // native loader exits the process. The Chinese lexicon serves Chinese text; every
                // call also names its language.
                LocalVoiceEngineKind.KOKORO -> OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = path("model.int8.onnx"),
                        voices = path("voices.bin"),
                        tokens = path("tokens.txt"),
                        lexicon = path("lexicon-zh.txt"),
                        dataDir = File(directory, "espeak-ng-data").absolutePath,
                    ),
                    numThreads = threads,
                )
            }
            val tts = OfflineTts(assetManager = null, config = OfflineTtsConfig(model = model))
            return try {
                SherpaVoiceEngine(tts)
            } catch (error: Throwable) {
                tts.release()
                throw error
            }
        }
    }
}
