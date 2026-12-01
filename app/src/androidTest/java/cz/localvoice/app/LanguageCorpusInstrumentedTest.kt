package cz.localvoice.app

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class LanguageCorpusInstrumentedTest {
    @Test
    fun compareRoutingWindowsOnPinnedFleursClips() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("languageCorpus") == "true")
        val padding = arguments.getString("lidTailPadding")?.toInt() ?: -1
        require(padding == -1 || padding in 1..1_000)
        val finalOnly = arguments.getString("lidFinalOnly") == "true"
        val compareShortPrefix = arguments.getString("lidCompareShortPrefix") == "true"
        require(!compareShortPrefix || !finalOnly)
        val compareLiveRetry = arguments.getString("lidLiveRetryProbe") == "true"
        require(!compareLiveRetry || !finalOnly)
        val exportWindows = arguments.getString("lidExportWindows") == "true"
        require(!exportWindows || finalOnly)
        val finalSeconds = arguments.getString("lidFinalSeconds")?.toInt() ?: 10
        require(finalSeconds in 4..20)
        val extendedSeconds = arguments.getString("lidExtendedSeconds")?.toInt()
        require(extendedSeconds == null || finalOnly && extendedSeconds in (finalSeconds + 1)..20)
        val suffixSeconds = arguments.getString("lidSuffixSeconds")?.split(',')?.map(String::toInt).orEmpty()
        require(suffixSeconds.size <= 3 && suffixSeconds.all { it in 3..finalSeconds } &&
            (suffixSeconds.isEmpty() || finalOnly))
        val holdout = arguments.getString("lidHoldout") == "true"
        val slovakControls = arguments.getString("lidSlovakControls") == "true"
        require(!slovakControls || holdout)
        val controls = (if (holdout) mapOf("de" to 1, "es" to 1, "fr" to 1) else emptyMap()) +
            if (slovakControls) mapOf("sk" to 6) else emptyMap()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val routes = mapOf(
            "cs" to (arguments.getString("routeCzechModel") ?: "parakeet-tdt-v3-int8"),
            "en" to "zipformer-en-streaming",
        )
        val installed = ModelCatalog.asrModels.filter(repository::isInstalled).map { it.id }.toSet()
        assertTrue("Install both routed speech models", installed.containsAll(routes.values))
        val data = File(context.filesDir, if (holdout) "lid-corpus-holdout" else "lid-corpus")
        val cases = File(data, "clips.tsv").readLines().map { line ->
            val fields = line.split('\t')
            require(fields.size == 4)
            val (language, name, gender, hash) = fields
            require((language in setOf("cs", "en") && gender == "MALE") ||
                (language in controls && gender == "CONTROL"))
            require(name.matches(Regex("$language-[0-9]+\\.wav")))
            require(hash.matches(Regex("[0-9a-f]{64}")))
            val file = File(data, name)
            val actual = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals("Fixture integrity: $name", hash, actual)
            val wave = WaveReader.readWave(file.path)
            assertEquals(AudioCapture.SAMPLE_RATE, wave.sampleRate)
            CorpusClip(language, name, wave.samples)
        }
        val expectedCounts = mapOf("cs" to 12, "en" to 12) + controls
        assertEquals(expectedCounts.values.sum(), cases.map(CorpusClip::name).distinct().size)
        assertEquals(expectedCounts, cases.groupingBy { it.language }.eachCount())

        val gate = SpeechGate()
        val words = cases.map { clip ->
            val rate = AudioCapture.SAMPLE_RATE
            val bounds = try {
                gate.speechRange(clip.samples, rate)
            } catch (_: IllegalArgumentException) {
                return@map RoutingWindows(clip, null, null, 0, null, 0)
            }
            var retryWindows = emptyList<Pair<Int, FloatArray>>()
            val prefix = if (finalOnly) null else {
                val chunks = Channel<FloatArray>(Channel.UNLIMITED)
                for (offset in clip.samples.indices step 4_096) {
                    chunks.send(clip.samples.copyOfRange(offset, minOf(offset + 4_096, clip.samples.size)))
                }
                chunks.close()
                suspend fun nextChunk() = chunks.receiveCatching().getOrNull()
                val opening = gate.readRoutedPrefix(rate, nextChunk = ::nextChunk)
                if (compareLiveRetry) {
                    val six = opening.extendLanguageWindow(ROUTING_PREVIEW_RETRY_SAMPLES, ::nextChunk)
                    val eight = six?.extendLanguageWindow(rate * 8, ::nextChunk)
                    retryWindows = listOfNotNull(six?.let { 6 to it.languageAudio() }, eight?.let { 8 to it.languageAudio() })
                }
                opening.languageAudio()
            }
            val finalSamples = minOf(bounds.routingSamples, rate * finalSeconds)
            val start = bounds.audio.first
            val finalContext = clip.samples.copyOfRange(start, start + finalSamples)
            val extendedContext = extendedSeconds?.let { minOf(bounds.routingSamples, rate * it) }
                ?.takeIf { it > finalSamples }?.let { clip.samples.copyOfRange(start, start + it) }
            RoutingWindows(clip, prefix, finalContext, bounds.routingSamples, extendedContext, start, retryWindows)
        }
        if (exportWindows) {
            val output = File(context.filesDir, "${data.name}-windows")
            check(output.isDirectory || output.mkdir())
            val manifest = words.mapNotNull { (clip, _, finalContext) ->
                val audio = finalContext ?: return@mapNotNull null
                val bytes = ByteBuffer.allocate(audio.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                bytes.asFloatBuffer().put(audio)
                val name = clip.name.removeSuffix(".wav") + ".f32"
                File(output, name).writeBytes(bytes.array())
                "${clip.language}\t$name\t${audio.size}"
            }
            File(output, "windows.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }
        val ids = arguments.getString("detectorModel")?.let(::listOf)
            ?: listOf("whisper-tiny-lid", "whisper-base-lid")
        for (id in ids) {
            val detector = requireNotNull(ModelCatalog.byId(id))
            val verifyStarted = SystemClock.elapsedRealtime()
            assertTrue("Install $id in the model library", repository.verify(detector))
            val verifyMs = SystemClock.elapsedRealtime() - verifyStarted
            val config = SpeakConfig(
                activeModelId = routes.getValue("en"), language = "en", routingEnabled = true,
                detectorModelId = id, routes = routes,
            )
            fun route(language: String?): String? = try {
                SpeakSettings.selectModel(config, language, installed)
                language
            } catch (_: MissingLanguageRouteException) {
                null
            }
            val basePss = Debug.getPss()
            val initStarted = SystemClock.elapsedRealtime()
            SpeechLanguageDetector(context, detector, tailPaddingFrames = padding).use { engine ->
                val initMs = SystemClock.elapsedRealtime() - initStarted
                Log.i("SeliaSpeakLid", "model=$id padding=$padding verify_ms=$verifyMs init_ms=$initMs " +
                    "base_pss_kib=$basePss ready_pss_kib=${Debug.getPss()}")
                for ((clip, prefix, finalContext, routingSamples, extendedContext, routingStart, retryWindows) in words) {
                    val record = "model=$id padding=$padding limit_s=$finalSeconds fixture=${clip.name} expected=${clip.language}"
                    if (finalContext == null) {
                        Log.i("SeliaSpeakLid", "$record gate=rejected early=null final=null route=null")
                        continue
                    }
                    val start = SystemClock.elapsedRealtime()
                    val early = prefix?.let(engine::detect)
                    val earlyElapsed = SystemClock.elapsedRealtime() - start
                    val afterPreview = SystemClock.elapsedRealtime()
                    val cpuBefore = Process.getElapsedCpuTime()
                    val final = engine.detect(finalContext)
                    val finalCpuMs = Process.getElapsedCpuTime() - cpuBefore
                    val finalElapsed = SystemClock.elapsedRealtime() - afterPreview
                    val earlyRoute = route(early)
                    val selected = if (earlyRoute == null || routingSamples - (prefix?.size ?: 0) >= AudioCapture.SAMPLE_RATE) {
                        route(final)
                    } else earlyRoute
                    Log.i("SeliaSpeakLid", "$record early=$early final=$final route=$selected " +
                        "early_ms=$earlyElapsed final_ms=$finalElapsed final_cpu_ms=$finalCpuMs")
                    if (compareLiveRetry && earlyRoute == null) {
                        for ((seconds, audio) in retryWindows) {
                            val started = SystemClock.elapsedRealtime()
                            val label = engine.detect(audio)
                            Log.i("SeliaSpeakLid", "$record retry_s=$seconds retry_samples=${audio.size} " +
                                "retry_label=$label retry_route=${route(label)} retry_ms=${SystemClock.elapsedRealtime() - started}")
                        }
                    }
                    if (compareShortPrefix) {
                        val original = checkNotNull(prefix)
                        val shorter = original.copyOf(minOf(original.size, 2 * AudioCapture.SAMPLE_RATE))
                        val label = engine.detect(shorter)
                        Log.i("SeliaSpeakLid", "$record prefix_samples=${original.size} short_prefix_samples=${shorter.size} " +
                            "early=$early short_label=$label early_route=$earlyRoute short_route=${route(label)}")
                    }
                    if (extendedContext != null && selected == null) {
                        val extensionStart = SystemClock.elapsedRealtime()
                        val extended = engine.detect(extendedContext)
                        val extensionMs = SystemClock.elapsedRealtime() - extensionStart
                        Log.i("SeliaSpeakLid", "$record extended_label=$extended extended_route=${route(extended)} " +
                            "extension_samples=${extendedContext.size} extension_ms=$extensionMs")
                    }
                    if (selected == null) for (seconds in suffixSeconds) {
                        val offset = routingSamples - AudioCapture.SAMPLE_RATE * seconds
                        if (offset <= 0) continue
                        val suffix = clip.samples.copyOfRange(routingStart + offset, routingStart + routingSamples)
                        val suffixStarted = SystemClock.elapsedRealtime()
                        val suffixCpuStarted = Process.getElapsedCpuTime()
                        val label = engine.detect(suffix)
                        Log.i("SeliaSpeakLid", "$record suffix_s=$seconds suffix_label=$label suffix_route=${route(label)} " +
                            "suffix_ms=${SystemClock.elapsedRealtime() - suffixStarted} " +
                            "suffix_cpu_ms=${Process.getElapsedCpuTime() - suffixCpuStarted}")
                    }
                }
                Log.i("SeliaSpeakLid", "model=$id padding=$padding post_decode_pss_kib=${Debug.getPss()}")
            }
        }
    }

    private data class CorpusClip(val language: String, val name: String, val samples: FloatArray)
    private data class RoutingWindows(
        val clip: CorpusClip, val prefix: FloatArray?, val finalContext: FloatArray?, val routingSamples: Int,
        val extendedContext: FloatArray?, val routingStart: Int, val retryWindows: List<Pair<Int, FloatArray>> = emptyList(),
    )
}
