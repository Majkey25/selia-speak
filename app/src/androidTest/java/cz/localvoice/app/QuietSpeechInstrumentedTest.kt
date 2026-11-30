package cz.localvoice.app

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class QuietSpeechInstrumentedTest {
    @Test
    fun recoversQuietSpeechAndRejectsNoise() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("quietSpeech") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val holdout = args.getString("quietSpeechHoldout") == "true"
        val directory = File(context.filesDir, if (holdout) "quiet-holdout" else "quiet-corpus")
        val manifest = File(directory, "clips.tsv").readBytes()
        val sha256 = MessageDigest.getInstance("SHA-256")
        assertEquals(args.getString("quietSpeechSha256"), sha256.digest(manifest).joinToString("") { "%02x".format(it) })
        val cases = manifest.decodeToString().lineSequence().filter(String::isNotEmpty).map { it.split('\t') }.toList()
        assertEquals(if (holdout) mapOf("noise" to 21, "cs" to 3, "en" to 5)
            else mapOf("noise" to 31, "cs" to 4, "en" to 7), cases.groupingBy { it.first() }.eachCount())
        val gate = SpeechGate()
        for ((kind, name, _, hash) in cases) {
            val audio = pinnedFixture(context, "${directory.name}/$name", hash)
            assertNull("Ordinary gate should reject $name", gate.findSpeechRange(audio, AudioCapture.SAMPLE_RATE))
            val clock = SystemClock.elapsedRealtimeNanos()
            val bounds = recoverQuietSpeech(context, audio)
            Log.i(TAG, "production=true kind=$kind clip=$name accepted=${bounds != null} " +
                "ms=${(SystemClock.elapsedRealtimeNanos() - clock) / 1_000_000} " +
                "audio=${bounds?.audio} routing_start=${bounds?.routingStart}")
            // This pinned excerpt ends before the sentence starts, despite the Czech file name.
            val containsSpeech = kind != "noise" && name != "cs-short.wav"
            assertEquals("Quiet fallback for $name", containsSpeech, bounds != null)

            val reference = when (name) {
                "cs-9393482181865594846.wav" -> "Kácení bylo naplánováno na úterý, ale tomu zabránilo mimořádné rozhodnutí soudu"
                "en-786465049904960526.wav" -> "In many cases enrolling on a gap-year course abroad can actually improve your chances of moving into higher education back in your home country"
                else -> continue
            }.wordsOnly()
            val repository = ModelRepository(context)
            val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
            val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
            val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
            val routes = mapOf("cs" to orukeet.id, "en" to zipformer.id)
            val config = SpeakConfig(activeModelId = orukeet.id, routingEnabled = true, detectorModelId = detector.id, routes = routes)
            assertTrue("Install Orukeet, Zipformer and VoxLingua", listOf(orukeet, zipformer, detector).all(repository::isInstalled))
            val result = DictationModelFiles(repository::acquireVerified).use { models ->
                DictationRecognition(context).finish(
                    config, preview = null, overflow = false, samples = audio, bounds = checkNotNull(bounds),
                    verifyModel = models::verify,
                    detectLanguage = { samples ->
                        models.verify(detector)
                        SpeechLanguageDetector(context, detector).use { it.detect(samples) }
                    },
                    retireLiveCleanup = { error("Text cleanup is disabled for this test") },
                )
            }
            val routedEdits = wordEdits(reference, checkNotNull(result.result).text.wordsOnly())
            assertEquals(kind, result.choice.language)
            assertEquals(routes.getValue(kind), result.choice.model.id)
            assertTrue("Routed $kind edits: $routedEdits", routedEdits <= if (kind == "cs") 2 else 10)
            val original = pinnedFixture(context, "${directory.name}/$name", hash)
            val trial = transcribeModelTrial(context, RecognitionChoice(orukeet, null), prepareModelTrial(context, original))
            val trialEdits = wordEdits(reference, trial.text.wordsOnly())
            assertTrue("Direct Orukeet $kind edits: $trialEdits", trialEdits <= 2)
            Log.i(TAG, "route=${result.choice.language} routed_edits=$routedEdits trial_edits=$trialEdits")
        }
    }

    @Test
    fun keepsTheFirstWordsOfShortQuietSpeech() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("quietShortSpeech") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val gate = SpeechGate()
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        suspend fun firstWord(name: String, sha256: String, start: Int): String {
            val source = pinnedFixture(context, name, sha256)
            val quiet = normalizeQuiet(source.copyOfRange(start, start + 24_000))
            assertNull("$name must exercise quiet recovery", gate.findSpeechRange(quiet, AudioCapture.SAMPLE_RATE))
            return transcribeModelTrial(context, RecognitionChoice(model, null), prepareModelTrial(context, quiet))
                .text.wordsOnly().substringBefore(' ')
        }

        val czech = firstWord("parakeet-cs.wav", PARAKEET_CZECH_SHA256, 34_400)
        val english = firstWord("parakeet-en.wav", PARAKEET_ENGLISH_SHA256, 0)
        assertEquals("Retain both first words after quiet recovery", listOf("kácení", "ask"), listOf(czech, english))
    }

    @Test
    fun comparesQuietSpeechWithNonSpeechTail() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("quietSpeechTail") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rate = AudioCapture.SAMPLE_RATE
        val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val speech = normalizeQuiet(source)
        val tail = quietNoiseTail()
        val joined = speech + tail
        val laterSpeech = normalizeQuiet(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256))
        val afterPause = speech + FloatArray(8_192)
        val withNoiseAfterPause = afterPause + tail
        val withLaterSpeech = withNoiseAfterPause + laterSpeech
        val withCleanLaterSpeech = afterPause + FloatArray(tail.size) + laterSpeech
        val withShortEnding = afterPause + laterSpeech.copyOf(7 * rate / 8)
        val gate = SpeechGate()
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))

        suspend fun probe(label: String, samples: FloatArray): CapturedSpeech? {
            assertNull("Ordinary gate should reject $label", gate.findSpeechRange(samples, rate))
            val start = SystemClock.elapsedRealtimeNanos()
            val bounds = recoverQuietSpeech(context, samples)
            val elapsed = SystemClock.elapsedRealtimeNanos() - start
            val captured = bounds?.let { CapturedSpeech(samples, it) }
            Log.i(TAG, "tail_case=$label input_samples=${samples.size} accepted=${bounds != null} " +
                "decoder_end=${bounds?.audio?.last?.plus(1)} " +
                "routing_bounds_end=${bounds?.let { it.routingStart + it.routingSamples }} " +
                "voxlingua_end=${captured?.routingRange(detector)?.last?.plus(1)} recovery_us=${elapsed / 1_000}")
            return captured
        }

        val speechOnly = probe("speech", speech)
        val tailOnly = probe("tail", tail)
        val speechWithTail = probe("speech_with_tail", joined)
        val pausedNoise = checkNotNull(probe("paused_noise", withNoiseAfterPause))
        val continued = checkNotNull(probe("later_after_noise", withLaterSpeech))
        val continuedClean = checkNotNull(probe("later_after_silence", withCleanLaterSpeech))
        val shortEnding = checkNotNull(probe("short_ending", withShortEnding))
        assertNull("Quiet recovery should reject the tail alone", tailOnly)
        val clean = checkNotNull(speechOnly) { "Quiet recovery should accept the pinned speech" }
        val mixed = checkNotNull(speechWithTail) { "Quiet recovery should accept the speech with the tail" }
        val cleanRoutingEnd = clean.bounds.routingStart + clean.bounds.routingSamples
        val mixedRoutingEnd = mixed.bounds.routingStart + mixed.bounds.routingSamples
        Log.i(TAG, "tail_comparison splice_samples=${speech.size} " +
            "decoder_extension_samples=${mixed.bounds.audio.last - clean.bounds.audio.last} " +
            "routing_bounds_extension_samples=${mixedRoutingEnd - cleanRoutingEnd} " +
            "voxlingua_extension_samples=${mixed.routingRange(detector).last - clean.routingRange(detector).last}")
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        checkNotNull(ModelRepository(context).acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                val cleanText = recognizer.transcribe(clean.trimmed()).text.wordsOnly()
                assertTrue("Keep the final spoken word", cleanText.endsWith(" soudu"))
                val noisyText = recognizer.transcribe(mixed.trimmed()).text.wordsOnly()
                Log.i(TAG, "tail_decode edits_vs_clean=${wordEdits(cleanText, noisyText)} " +
                    "keeps_final_word=${noisyText.endsWith(" soudu")}")
                val pausedText = recognizer.transcribe(pausedNoise.trimmed()).text.wordsOnly()
                val continuedText = recognizer.transcribe(continued.trimmed()).text.wordsOnly()
                val continuedReference = recognizer.transcribe(continuedClean.trimmed()).text.wordsOnly()
                val shortText = recognizer.transcribe(shortEnding.trimmed()).text.wordsOnly()
                Log.i(TAG, "paused_decode edits_vs_clean=${wordEdits(cleanText, pausedText)} " +
                    "continued_edits=${wordEdits(continuedReference, continuedText)} " +
                    "later_words=${continuedText.substringAfter(" soudu ", "")} short_end=${shortText.takeLast(32)}")
                assertEquals("A trailing noise burst should not change the Czech transcript", cleanText, noisyText)
                assertEquals("A separated noise tail should not change the Czech transcript", cleanText, pausedText)
                assertEquals("Keep the full bilingual transcript after either pause", continuedReference, continuedText)
                assertTrue("Keep the subsequent English speech in both controls",
                    continuedText.endsWith("for your country") && continuedReference.endsWith("for your country"))
                assertTrue("Keep the Czech ending before the English speech", " soudu " in continuedText)
                assertTrue("Keep the first word of the short continuation", " soudu ask " in shortText)
            }
        }
        assertEquals("Use the clean decoder range for the rejected tail", clean.bounds.audio, pausedNoise.bounds.audio)
        assertTrue("Decoder must exclude the separated noise", pausedNoise.bounds.audio.last < afterPause.size)
        assertTrue("VoxLingua must exclude the separated noise", pausedNoise.routingRange(detector).last < afterPause.size)
        val cleanRouting = clean.routingRange(detector)
        val pausedRouting = pausedNoise.routingRange(detector)
        val cleanRoutingInput = clean.samples.copyOfRange(cleanRouting.first, cleanRouting.last + 1)
        val pausedRoutingInput = pausedNoise.samples.copyOfRange(pausedRouting.first, pausedRouting.last + 1)
        assertArrayEquals("Use the same VoxLingua audio after rejecting the tail", cleanRoutingInput, pausedRoutingInput, 0f)
        checkNotNull(ModelRepository(context).acquireVerified(detector)).use {
            SpeechLanguageDetector(context, detector).use { languageDetector ->
                assertEquals("Detect Czech after trimming the noise", "cs", languageDetector.detect(pausedRoutingInput))
            }
        }
        assertEquals("Keep the same English ending after noise and silence", continuedClean.bounds.audio.last, continued.bounds.audio.last)
        assertTrue("Keep the short speech after the pause", shortEnding.bounds.audio.last >= withShortEnding.lastIndex - 511)
    }

    @Test
    fun comparesSileroTailWithFreshAndResetDetector() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("quietSpeechHistory") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val windowSize = 512
        val speech = normalizeQuiet(pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256))
        val laterSpeech = normalizeQuiet(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256))
        val noise = quietNoiseTail()
        assertEquals("The original splice is aligned to a Silero window", 0, speech.size % windowSize)

        fun scores(prefix: FloatArray, suffix: FloatArray, reset: Boolean = false): List<Float> {
            val vad = Vad(context.assets, VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(model = "vad/silero_vad.int8.onnx", windowSize = windowSize),
                sampleRate = AudioCapture.SAMPLE_RATE,
            ))
            try {
                val window = FloatArray(windowSize)
                fun score(samples: FloatArray, frame: Int): Float {
                    val start = frame * windowSize
                    for (index in window.indices) window[index] = (samples[start + index] * 16f).coerceIn(-1f, 1f)
                    return vad.compute(window)
                }
                repeat(prefix.size / windowSize) { score(prefix, it) }
                if (reset) vad.reset()
                return List(suffix.size / windowSize) { score(suffix, it) }
            } finally {
                vad.release()
            }
        }

        fun report(input: String, arm: String, scores: List<Float>): Int {
            var consecutive = 0
            var longest = 0
            for (confidence in scores) {
                assertTrue("Silero scores must be finite", confidence.isFinite())
                consecutive = if (confidence >= 0.90f) consecutive + 1 else 0
                longest = maxOf(longest, consecutive)
            }
            Log.i(TAG, "tail_history input=$input arm=$arm windows=${scores.size} " +
                "high_windows=${scores.count { it >= 0.90f }} longest_run=$longest peak=${scores.maxOrNull()}")
            return longest
        }

        val withGap = speech + FloatArray(16 * windowSize)
        for ((input, suffix) in listOf("noise" to noise, "later_speech" to laterSpeech)) {
            val fresh = scores(FloatArray(0), suffix)
            val reset = scores(speech, suffix, reset = true)
            val coldRun = report(input, "fresh", fresh)
            val continuousRun = report(input, "continuous", scores(speech, suffix))
            report(input, "reset", reset)
            val gapRun = report(input, "gap_512ms", scores(withGap, suffix))
            if (input == "noise") {
                assertTrue("The pinned noise reproduces false speech only after a speech history",
                    coldRun < 6 && continuousRun >= 6 && gapRun >= 6)
            } else {
                assertTrue("The later speech must be detected with and without prior speech",
                    coldRun >= 6 && continuousRun >= 6 && gapRun >= 6)
            }
            assertEquals("Reset and a fresh detector must score identical input alike", fresh, reset)
        }
    }

    private fun normalizeQuiet(samples: FloatArray): FloatArray {
        val frameSize = AudioCapture.SAMPLE_RATE / 50
        val peakRms = (samples.indices step frameSize).maxOf { start ->
            val end = minOf(start + frameSize, samples.size)
            sqrt((start until end).sumOf { (samples[it] * samples[it]).toDouble() } / (end - start))
        }
        return FloatArray(samples.size) { (samples[it] * 0.0025 / peakRms).toFloat() }
    }

    private fun quietNoiseTail(): FloatArray {
        val random = Random(0)
        // Keep every noise frame above the recovery energy floor and below the ordinary gate.
        return FloatArray(2 * AudioCapture.SAMPLE_RATE) { if (random.nextBoolean()) 0.00125f else -0.00125f }
    }

    private companion object {
        const val TAG = "SeliaQuietSpeech"
    }
}
