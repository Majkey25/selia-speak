package cz.localvoice.app

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.WaveReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln1p
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.coroutines.coroutineContext

private const val TAG = "SeliaSpeakAsrBench"

// Runtime bounds for an opt-in device run; they are not quality thresholds.
private const val MAX_CASES_PER_LANGUAGE = 50
private const val MAX_REPEATS = 5
private val nonWord = Regex("[^\\p{L}\\p{M}\\p{N}]+")

@RunWith(AndroidJUnit4::class)
class SpeechModelBenchmarkInstrumentedTest {
    @Test
    fun recordsFinalRecognitionOnPinnedBilingualPcm() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        val debuggable = arguments.getString("mixedFinalParityDebuggable")
        assumeTrue(debuggable != null)
        val comparePause = arguments.getString("mixedFinalComparePause") == "true"
        val microphone = arguments.getString("mixedFinalMicrophone") == "true"
        require(!microphone || comparePause)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals(requireNotNull(debuggable).toBooleanStrict(),
            context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        val directory = File(context.filesDir, "short-full-routing")
        val pairs = loadPinnedShortBilingualPairs(directory)
        val (english, czech) = pairs.last()
        val cases = pairs.flatMap { (first, last) -> listOf(first to last, last to first) }
        val controls = if (comparePause) {
            val groups = loadPinnedShortRoutingCases(directory).map(BenchmarkCase::leveledShortRoutingFixture)
                .groupBy(BenchmarkCase::language)
            val sameLanguage = listOf("en", "cs").flatMap { language ->
                val clips = groups.getValue(language)
                clips.mapIndexed { index, clip -> clip to clips[(index + 1) % clips.size] }
            }
            val otherLanguages = listOf("sk", "sl").flatMap { language ->
                groups.getValue(language).flatMapIndexed { index, clip ->
                    val en = groups.getValue("en")[index]
                    val cs = groups.getValue("cs")[index]
                    if (index % 2 == 0) listOf(clip to en, cs to clip) else listOf(en to clip, clip to cs)
                }
            }
            sameLanguage + otherLanguages
        } else emptyList()
        val inputs = if (microphone) {
            val grouped = controls.groupBy { (first, last) ->
                listOf(first.language, last.language).firstOrNull { it == "sk" || it == "sl" } ?: first.language
            }
            cases + grouped.values.flatMap { it.take(2) }
        } else cases + controls + listOf(english to null, czech to null)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val inputAudio = inputs.map { (first, last) ->
            val phrase = last?.let { first.samples + FloatArray(rate) + it.samples } ?: first.samples
            phrase + FloatArray(3 * rate / 2)
        }
        val microphoneAudio = if (microphone) {
            val audio = context.getSystemService(AudioManager::class.java)
            check(!audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                inputAudio.mapIndexed { index, playback ->
                    recordPublicFixture(context, playback).also {
                        Log.i(TAG, "mixed_final_pause_capture case=$index samples=${it.size}")
                    }
                }
            }
        } else null
        val zipformer = "zipformer-en-streaming"
        val config = SpeakConfig(activeModelId = zipformer, livePreview = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
            routes = mapOf("en" to zipformer, "cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID),
            routingFallbackModelId = ModelCatalog.ORUKEET_MODEL_ID, routingFallbackOnLanguageChange = true)
        val repository = ModelRepository(context)
        val recognition = DictationRecognition(context)
        Log.i(TAG, "mixed_final_parity debuggable=$debuggable cases=${inputs.size} microphone=$microphone")
        DictationModelFiles({ repository.acquireVerified(it, invalidateOnMismatch = false) }).use { files ->
            for ((index, input) in inputs.withIndex()) {
                val (first, last) = input
                val name = listOfNotNull(first.name, last?.name).joinToString("+")
                val reference = first.reference + last?.reference.orEmpty()
                val captured = microphoneAudio?.get(index)
                val pcm = if (captured == null) publicFixturePcm16(inputAudio[index]) else
                    ShortArray(captured.size) { (captured[it] * 32768).toInt().toShort() }
                val bytes = ByteBuffer.allocate(pcm.size * Short.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                bytes.asShortBuffer().put(pcm)
                val inputHash = MessageDigest.getInstance("SHA-256").digest(bytes.array())
                    .joinToString("") { "%02x".format(it) }
                val samples = pcm.normalizedPcm16()
                check(captured == null || captured.contentEquals(samples)) { "Changed capture PCM for $name" }
                val bounds = checkNotNull(gate.findCapturedSpeechRange(samples)) { "Missing speech in $name" }
                val final = try {
                    recognition.finish(config, null, false, samples, bounds, verifyModel = { files.verify(it) },
                        retireLiveCleanup = {})
                } catch (error: MissingLanguageRouteException) {
                    check(error.configuredModelId == null) { "Missing assigned model in $name" }
                    null
                }
                val words = final?.result?.text?.normalizedWords().orEmpty()
                Log.i(TAG, "mixed_final_parity_case case=$name input_sha256=$inputHash span=${bounds.audio} " +
                    "model=${final?.choice?.model?.id} language=${final?.choice?.language} " +
                    "edits=${align(reference, words).total} words=${reference.size} text=${words.joinToString(" ")}")
                if (comparePause) {
                    val candidate = noPreviewPauseChoice(context, recognition, config, files, final?.choice,
                        CapturedSpeech(samples, bounds), name)
                    val candidateWords = candidate?.let { choice ->
                        recognition.recognizeBatch(choice, { files.verify(it) }) { CapturedSpeech(samples, bounds) }
                            .result?.text?.normalizedWords().orEmpty()
                    } ?: words
                    Log.i(TAG, "mixed_final_pause_result case=$name expected=${first.language}+${last?.language} " +
                        "changed=${candidate != null} model=${(candidate ?: final?.choice)?.model?.id} " +
                        "edits=${align(reference, candidateWords).total} words=${reference.size} " +
                        "text=${candidateWords.joinToString(" ")}")
                }
            }
        }
    }

    private suspend fun noPreviewPauseChoice(
        context: Context, recognition: DictationRecognition, config: SpeakConfig, files: DictationModelFiles,
        baseline: RecognitionChoice?, speech: CapturedSpeech, name: String,
    ): RecognitionChoice? {
        val (samples, bounds) = speech
        val language = baseline?.language ?: return null
        if (!bounds.ordinaryOnset || bounds.routingSamples > ROUTING_FINAL_SAMPLES) return null
        val caller = coroutineContext
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val start = bounds.routingStart
        val end = minOf(bounds.audio.last + 1, start + bounds.routingSamples, bounds.routingEndLimit)
        val pause = gate.languagePauseMidpoint(samples, rate, maxOf(start + 3 * rate, end - 6 * rate) until end - 2 * rate,
            caller::ensureActive) ?: return null
        val head = gate.findSpeechRange(samples, rate, endExclusive = pause, startInclusive = start,
            checkpoint = caller::ensureActive)?.takeIf { it.routingSamples >= 2 * rate } ?: return null
        val tail = gate.findSpeechRange(samples, rate, endExclusive = end, startInclusive = pause,
            checkpoint = caller::ensureActive)?.takeIf { it.routingSamples >= 2 * rate } ?: return null
        val spec = checkNotNull(ModelCatalog.byId(config.detectorModelId))
        files.verify(spec)
        val (before, after) = SpeechLanguageDetector(context, spec).use { detector ->
            detector.detect(head.trim(samples)) to detector.detect(tail.trim(samples))
        }
        val candidate = if (before != after && before in config.routes && after in config.routes &&
            (language == before || language == after) && listOf(head, tail).all {
                supportsSpeechRetry(context.assets, samples, it.audio, requireValidScore = true,
                    requireSustainedSpeech = true, checkpoint = caller::ensureActive)
            }) recognition.selectModel(config, after, previewLanguage = before).takeIf {
                it.model.id == ModelCatalog.ORUKEET_MODEL_ID && it.language == null
            } else null
        Log.i(TAG, "mixed_final_pause_labels case=$name pause=$pause leading=${head.audio} ending=${tail.audio} " +
            "baseline=$language before=$before after=$after changed=${candidate != null}")
        return candidate
    }

    @Test
    fun comparesPauseEvidenceAfterCzechBatchOpenings() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("czechBatchPauseEvidence") == "true")
        val digitalOnly = arguments.getString("routedPcmReplay") == "true"
        val compareSilero = arguments.getString("czechBatchSileroPause") == "true"
        val compareUnassigned = arguments.getString("czechBatchUnassignedPause") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rate = AudioCapture.SAMPLE_RATE
        val caller = coroutineContext
        val gate = SpeechGate()
        val fixtures = loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing"))
            .associate { it.name to it.leveledShortRoutingFixture() }
        val pairs = listOf(
            "cs-12893857618241686520.wav" to "en-15171207303196664800.wav",
            "cs-17601571562489382698.wav" to "en-10846227846460802233.wav",
            "cs-6672510053332439564.wav" to "en-14159306883861268418.wav",
        )
        val controls = pairs.indices.map { index -> pairs[index].first to pairs[(index + 1) % pairs.size].first } +
            if (compareSilero) listOf("sk", "sl").map { language ->
                pairs.first().first to fixtures.values.first { it.language == language }.name
            } else emptyList()
        val slavicControls = if (compareUnassigned) fixtures.values.filter { it.language in setOf("sk", "sl") }
            .mapIndexed { index, opening -> opening.name to pairs[index % pairs.size].second } else emptyList()
        val acousticPairs = if (compareUnassigned) pairs + listOf("sk", "sl").flatMap { language ->
            slavicControls.filter { (name, _) -> fixtures.getValue(name).language == language }.take(2)
        } else pairs + controls
        data class Input(
            val opening: BenchmarkCase, val ending: BenchmarkCase, val source: String, val speech: CapturedSpeech,
            val alignedEnding: Int?,
        )
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val audio = context.getSystemService(AudioManager::class.java)
            check(digitalOnly || !audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0)
            (pairs + controls + slavicControls).flatMap { (first, last) ->
                val opening = fixtures.getValue(first)
                val ending = fixtures.getValue(last)
                val prefix = opening.samples + FloatArray(rate)
                val fixture = prefix + ending.samples
                val playback = fixture + FloatArray(3 * rate / 2)
                val digital = publicFixturePcm16(playback)
                fun observe(source: String, samples: FloatArray, aligned: Int?) =
                    Input(opening, ending, source, CapturedSpeech(samples, gate.speechRange(samples, rate)), aligned)
                val pcm = observe("pcm", digital.normalizedPcm16(), rate / 2 + prefix.size)
                if (digitalOnly) {
                    listOf(pcm, observe("pcm_extended", withRetainedTestTail(digital).normalizedPcm16(), pcm.alignedEnding))
                } else if ((first to last) in acousticPairs) {
                    val mic = recordPublicFixture(context, playback)
                    listOf(pcm, observe("mic", mic, alignedAcousticFixtureCut(fixture, prefix.size, mic)))
                } else listOf(pcm)
            }
        }

        val repository = ModelRepository(context)
        val detectorModel = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val fast = requireNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(activeModelId = fast.id, livePreview = true, routingEnabled = true,
            detectorModelId = detectorModel.id, routes = mapOf("cs" to fast.id, "en" to "zipformer-en-streaming"),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        class Selected(val model: String) : RuntimeException()
        val misses = mutableListOf<Input>()
        checkNotNull(repository.acquireVerified(detectorModel)).use {
            SpeechLanguageDetector(context, detectorModel).use { detector ->
                detector.prepareVoxLingua()
                for (input in inputs) {
                    val (first, last, source, speech, alignedEnding) = input
                    val (samples, bounds) = speech
                    val start = bounds.routingStart
                    val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, start + bounds.routingSamples)
                    fun detect(span: IntRange?) = span?.let { detector.detect(samples.copyOfRange(it.first, it.last + 1)) }
                    fun speechIn(span: IntRange) = supportsSpeechRetry(context.assets, samples, span,
                        requireValidScore = true, requireSustainedSpeech = true, checkpoint = caller::ensureActive)
                    val prefix = detect(start until minOf(start + 3 * rate, end))
                    val preview = "cs".takeIf { prefix == it }
                    val finalChecks = mutableListOf<String>()
                    val route = try {
                        DictationRecognition(context).finish(config, null, false, samples, bounds,
                            verifyModel = { throw Selected(it.id) }, detectLanguage = { audio ->
                                detector.detect(audio).also { finalChecks += "${audio.size}:$it" }
                            }, previewLanguage = preview, retireLiveCleanup = {})
                        error("Expected the production route before model opening")
                    } catch (selected: Selected) {
                        selected.model
                    } catch (_: MissingLanguageRouteException) {
                        "unassigned"
                    }
                    val pause = gate.languagePauseMidpoint(samples, rate,
                        (start + 3 * rate) until minOf(start + 6 * rate, end - 2 * rate), caller::ensureActive)
                    val leading = pause?.let { start until it }
                    val ending = pause?.let {
                        gate.findSpeechRange(samples, rate, startInclusive = it, endExclusive = end,
                            checkpoint = caller::ensureActive)?.takeIf { tail -> tail.routingSamples >= 2 * rate }
                    }?.let { it.routingStart until minOf(it.audio.last + 1, it.routingStart + 3 * rate) }
                    val before = detect(leading)
                    val after = detect(ending)
                    val voiced = leading != null && ending != null && speechIn(leading) && speechIn(ending)
                    val switches = route == fast.id && preview == "cs" && before == "cs" && after == "en" && voiced
                    val aligned = alignedEnding?.takeIf { it in samples.indices && samples.size - it >= 2 * rate }
                    val alignedLabel = detect(aligned?.let { it until minOf(it + 3 * rate, samples.size) })
                    if (last.language == "en" && (route == fast.id || source == "pcm_extended")) misses += input
                    Log.i(TAG, "czech_batch_pause case=${first.name}+${last.name} source=$source expected=${last.language} " +
                        "samples=${samples.size} routing=${bounds.routingSamples} span=${bounds.audio} " +
                        "prefix=$prefix final=${finalChecks.joinToString(",")} route=$route pause=$pause " +
                        "before=$before after=$after voiced=$voiced candidate=$switches aligned=$aligned aligned_label=$alignedLabel")
                    if (compareSilero) {
                        val started = SystemClock.elapsedRealtimeNanos()
                        val pauses = measureSileroPauses(context, samples, start until end, caller::ensureActive)
                        val vadUs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
                        for ((threshold, gap) in pauses) {
                            val midpoint = gap?.let { (it.first + it.last + 1) / 2 }
                            val resumed = gap?.last?.plus(1)?.takeIf { end - it >= 2 * rate }
                            val head = midpoint?.let { start until it }
                            val tail = resumed?.let { it until minOf(it + 3 * rate, end) }
                            val firstLabel = detect(head)
                            val lastLabel = detect(tail)
                            val confirmed = head != null && tail != null && speechIn(head) && speechIn(tail)
                            val selects = route == fast.id && prefix == "cs" && firstLabel == "cs" && lastLabel == "en" && confirmed
                            Log.i(TAG, "czech_batch_silero case=${first.name}+${last.name} source=$source expected=${last.language} " +
                                "threshold=$threshold gap=$gap energy_pause=$pause before=$firstLabel after=$lastLabel " +
                                "voiced=$confirmed eligible=${route == fast.id && prefix == "cs"} candidate=$selects vad_us=$vadUs")
                        }
                    }
                    if (compareUnassigned) {
                        val bothAssigned = before == "cs" && after == "en" && voiced
                        val eligible = route == "unassigned" && preview == null
                        Log.i(TAG, "czech_batch_unassigned case=${first.name}+${last.name} source=$source " +
                            "expected_opening=${first.language} eligible=$eligible independently_routed=$bothAssigned " +
                            "candidate=${eligible && bothAssigned}")
                    }
                }
            }
        }

        for (model in listOf(fast, fallback)) {
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, "cs".takeIf { model.manualLanguage }).use { recognizer ->
                    for ((first, last, source, speech) in misses) {
                        val span = if (model == fast) fastConformerDecodeSpan(speech) else orukeetDecodeSpan(speech)
                        val words = recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = span).text.normalizedWords()
                        val reference = first.reference + last.reference
                        Log.i(TAG, "czech_batch_decode case=${first.name}+${last.name} source=$source " +
                            "model=${model.id} errors=${align(reference, words).total} words=${reference.size} text=${words.joinToString(" ")}")
                    }
                }
            }
        }
    }

    @Test
    fun comparesLanguageAndDecoderEvidenceForShortEndings() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("shortEndingEvidence") == "true")
        val compareStop = args.getString("shortEndingCompareStop") == "true"
        val scoresOnly = args.getString("shortEndingScoresOnly") == "true"
        require(!(compareStop && scoresOnly))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val caller = coroutineContext
        val fixtures = loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing"))
            .map(BenchmarkCase::leveledShortRoutingFixture)
        val opening = fixtures.single { it.name == "en-9810650684898829002.wav" }
        val target = fixtures.single { it.name == "cs-3881166977906690356.wav" }
        val prefix = opening.samples + FloatArray(rate)
        fun playback(ending: BenchmarkCase) = prefix + ending.samples + FloatArray(3 * rate / 2)

        data class Input(val fixture: BenchmarkCase, val source: String, val samples: FloatArray)
        data class ObservedEnding(val input: Input, val speech: CapturedSpeech, val span: IntRange, val pauseSpan: IntRange?)
        val inputs = fixtures.map { Input(it, "pcm", publicFixturePcm16(playback(it)).normalizedPcm16()) }.toMutableList()
        if (args.getString("shortEndingMicrophone") == "true") {
            val audio = context.getSystemService(AudioManager::class.java)
            check(!audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0) {
                "The public fixture requires audible speaker playback"
            }
            val acoustic = if (scoresOnly) {
                listOf(target) + fixtures + target
            } else if (compareStop) {
                listOf(target, target) + fixtures.filter {
                    it.name in setOf("cs-17601571562489382698.wav", "cs-6672510053332439564.wav")
                } + listOf("en", "sk", "sl").flatMap { language -> fixtures.filter { it.language == language }.take(2) }
            } else listOf(target)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                acoustic.forEachIndexed { index, ending ->
                    val source = if (compareStop || scoresOnly) "microphone-${index + 1}" else "microphone"
                    inputs += Input(ending, source, recordPublicFixture(context, playback(ending)))
                    if (compareStop || scoresOnly) Log.i(TAG, "short_live_capture case=${ending.name} source=$source")
                }
            }
        }

        val repository = ModelRepository(context)
        val spec = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        if (compareStop) {
            checkNotNull(repository.acquireVerified(spec, reuseRecent = false)).use {
                SpeechLanguageDetector(context, spec).use { detector ->
                    detector.prepareVoxLingua()
                    for ((fixture, source, samples) in inputs) {
                        compareShortLiveStop(context, detector, spec.id, fixture, source, samples)
                    }
                }
            }
            return@runBlocking
        }
        val observed = mutableListOf<ObservedEnding>()
        var scores = ""
        check(VoxLinguaDetector.observeScoresForTest == null)
        VoxLinguaDetector.observeScoresForTest = { labels, values, _ ->
            val ranked = values.indices.sortedByDescending { values[it] }
            val top = ranked.take(3).joinToString(",") { "${labels[it]}:${values[it]}" }
            val czech = labels.indexOf("cs")
            scores = "top=$top cs_rank=${ranked.indexOf(czech) + 1} cs_score=${values[czech]}"
        }
        try {
            checkNotNull(repository.acquireVerified(spec, reuseRecent = false)).use {
                SpeechLanguageDetector(context, spec).use { detector ->
                    detector.prepareVoxLingua()
                    for (input in inputs) {
                        caller.ensureActive()
                        val samples = input.samples
                        val bounds = gate.speechRange(samples, rate)
                        val resume = gate.PreviewLanguageWindow(rate, 2 * rate)
                        val firstEnding = samples.indices.step(4_096).firstNotNullOfOrNull { offset ->
                            val window = resume.accept(samples.copyOfRange(offset, minOf(offset + 4_096, samples.size)))
                            if (window != null) resume.resolve(retry = false)
                            window?.takeIf { it.start >= prefix.size }
                        }
                        if (firstEnding == null) {
                            Log.i(TAG, "short_ending_input case=${input.fixture.name} source=${input.source} resumed=false")
                            continue
                        }
                        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                        val voiced = if (firstEnding.start < end) gate.findSpeechRange(samples, rate,
                            startInclusive = firstEnding.start, endExclusive = end, checkpoint = caller::ensureActive) else null
                        if (voiced == null) {
                            Log.i(TAG, "short_ending_input case=${input.fixture.name} source=${input.source} resumed=true voiced=false")
                            continue
                        }
                        val search = maxOf(bounds.audio.first, firstEnding.start - 2 * rate) until firstEnding.start
                        val pauseSpan = gate.languagePauseMidpoint(samples, rate, search, caller::ensureActive)
                            ?.let { it..voiced.audio.last }
                        val ranges = mutableMapOf(
                            "first_2s" to (firstEnding.start until firstEnding.start + firstEnding.samples.size),
                            "first_3s" to (firstEnding.start until minOf(samples.size, firstEnding.start + 3 * rate)),
                            "speech" to voiced.audio,
                        )
                        if (pauseSpan != null) ranges["pause"] = pauseSpan
                        for ((variant, span) in ranges) {
                            scores = ""
                            val started = SystemClock.elapsedRealtimeNanos()
                            val label = detector.detect(samples.copyOfRange(span.first, span.last + 1))
                            val detectUs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
                            check(scores.isNotEmpty())
                            Log.i(TAG, "short_ending_lid case=${input.fixture.name} expected=${input.fixture.language} " +
                                "source=${input.source} variant=$variant span=$span label=$label $scores detect_us=$detectUs")
                        }
                        observed += ObservedEnding(input, CapturedSpeech(samples, bounds), voiced.audio, pauseSpan)
                    }
                }
            }
        } finally {
            VoxLinguaDetector.observeScoresForTest = null
        }
        if (scoresOnly) {
            check(observed.size == inputs.size) { "A short-ending input had no resumed speech" }
            return@runBlocking
        }
        val decodable = observed.filter { it.input.fixture.language == "cs" }

        if (args.getString("shortEndingCompareWhisper") == "true") {
            val whisper = checkNotNull(ModelCatalog.byId("whisper-base-lid"))
            checkNotNull(repository.acquireVerified(whisper)).use {
                SpeechLanguageDetector(context, whisper).use { detector ->
                    for ((input, _, ending, pauseSpan) in observed) {
                        val span = pauseSpan ?: ending
                        val started = SystemClock.elapsedRealtimeNanos()
                        val label = detector.detect(input.samples.copyOfRange(span.first, span.last + 1))
                        val detectUs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
                        Log.i(TAG, "short_ending_whisper_lid case=${input.fixture.name} expected=${input.fixture.language} " +
                            "source=${input.source} span=$span label=$label detect_us=$detectUs")
                    }
                }
            }
        }
        val modelIds = listOf("zipformer-en-streaming", ModelCatalog.ORUKEET_MODEL_ID,
            ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID, ModelCatalog.PARAKEET_V3_MODEL_ID) +
            listOfNotNull("whisper-base-int8".takeIf { args.getString("shortEndingCompareWhisper") == "true" })
        for (id in modelIds) {
            val model = checkNotNull(ModelCatalog.byId(id))
            val language = when (id) {
                "zipformer-en-streaming" -> "en"
                ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID, "whisper-base-int8" -> "cs"
                else -> null
            }
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, language).use { recognizer ->
                    for ((input, speech, ending, pauseSpan) in decodable) {
                        if (id == "whisper-base-int8" && input.fixture.name != target.name) continue
                        suspend fun score(variant: String, span: IntRange, reference: List<String>) {
                            val started = SystemClock.elapsedRealtimeNanos()
                            val text = recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = span).text
                            val words = text.normalizedWords()
                            Log.i(TAG, "short_ending_decode case=${input.fixture.name} source=${input.source} " +
                                "model=$id variant=$variant span=$span errors=${align(reference, words).total} " +
                                "words=${reference.size} decode_us=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000} " +
                                "text=${words.joinToString(" ")}")
                        }
                        if (language != "en") {
                            score("ending", ending, input.fixture.reference)
                            if (pauseSpan != null) score("pause", pauseSpan, input.fixture.reference)
                        }
                        if (language != "cs" && input.fixture.name == target.name) {
                            val span = if (id == ModelCatalog.ORUKEET_MODEL_ID) orukeetDecodeSpan(speech) else speech.bounds.audio
                            score("whole", span, opening.reference + input.fixture.reference)
                        }
                    }
                }
            }
        }
        check(decodable.any { it.input.fixture.name == target.name && it.input.source == "pcm" })
        if (args.getString("shortEndingMicrophone") == "true") {
            check(decodable.any { it.input.fixture.name == target.name && it.input.source == "microphone" })
        }
    }

    private suspend fun compareShortLiveStop(
        context: Context, detector: SpeechLanguageDetector, detectorId: String,
        fixture: BenchmarkCase, source: String, samples: FloatArray,
    ) {
        val rate = AudioCapture.SAMPLE_RATE
        val caller = coroutineContext
        val gate = SpeechGate()
        val bounds = gate.speechRange(samples, rate)
        var offset = 0
        fun nextChunk(): FloatArray? {
            if (offset >= samples.size) return null
            val end = minOf(offset + 4_096, samples.size)
            return samples.copyOfRange(offset, end).also { offset = end }
        }
        val routed = gate.readRoutedPrefix(rate, nextChunk = ::nextChunk)
        val openingAudio = routed.languageAudio()
        val opening = detector.detect(openingAudio)
        val limit = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
        val windows = gate.PreviewLanguageWindow(rate, 2 * rate)
        var window = windows.accept(routed.previewAudio)
        var live: ConfirmedLiveEnding? = null
        var liveLabel: String? = null
        while (window != null || offset < samples.size) {
            val candidate = window
            if (candidate != null) {
                liveLabel = detector.detect(candidate.samples)
                if (liveLabel != "en") {
                    if (liveLabel == "cs" && supportsSpeechRetry(context.assets, candidate.samples, candidate.samples.indices,
                            requireValidScore = true, requireSustainedSpeech = true, checkpoint = caller::ensureActive)) {
                        val start = checkNotNull(routed.captureOffset) + candidate.start
                        live = ConfirmedLiveEnding("cs", start until start + candidate.samples.size, candidate.samples)
                    }
                    break
                }
                windows.resolve(retry = false)
            }
            window = nextChunk()?.let(windows::accept)
        }
        val english = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val fallback = ModelCatalog.ORUKEET_MODEL_ID
        val config = SpeakConfig(activeModelId = english.id, livePreview = true, routingEnabled = true, detectorModelId = detectorId,
            routes = mapOf("en" to english.id, "cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID),
            routingFallbackModelId = fallback, routingFallbackOnLanguageChange = true)
        val preview = SessionRecognition(RecognitionChoice(english, "en"), null, openingAudio.size,
            requiresFinalLanguageCheck = true, confirmedLiveEnding = live).takeIf { opening == "en" }
        class Chosen(val id: String) : RuntimeException()
        val finalLabels = mutableListOf<String?>()
        val model = try {
            DictationRecognition(context).finish(config, preview, false, samples, bounds,
                verifyModel = { throw Chosen(it.id) }, detectLanguage = { detector.detect(it).also(finalLabels::add) },
                previewLanguage = preview?.choice?.language, retireLiveCleanup = {})
            error("Expected to intercept the production model selection")
        } catch (choice: Chosen) {
            choice.id
        } catch (_: MissingLanguageRouteException) {
            "unassigned"
        }
        val start = live?.span?.first
        fun detect(span: IntRange?) = span?.let { detector.detect(samples.copyOfRange(it.first, it.last + 1)) }
        val pause = start?.let {
            gate.languagePauseMidpoint(samples, rate, maxOf(bounds.routingStart, it - 2 * rate) until it, caller::ensureActive)
        }
        val leading = pause?.takeIf { it - bounds.routingStart >= 2 * rate }?.let { bounds.routingStart until it }
        val before = detect(leading)
        val openingVoiced = before == "en" && leading != null && supportsSpeechRetry(context.assets, samples, leading,
            requireValidScore = true, requireSustainedSpeech = true, checkpoint = caller::ensureActive)
        val afterPause = detect(pause?.takeIf { limit - it >= 2 * rate }?.let { it until limit })
        val threeSeconds = detect(start?.takeIf { it + 3 * rate <= samples.size }?.let { it until it + 3 * rate })
        val voiceEnd = start?.takeIf { it < limit }?.let {
            SpeechGate(paddingMs = 0).findSpeechRange(samples, rate, startInclusive = it, endExclusive = limit,
                checkpoint = caller::ensureActive)
        }?.let { it.routingStart + it.routingSamples }
        val eligible = model == english.id && live != null && live.matches(samples) && opening == "en" && openingVoiced &&
            live.span.first in bounds.routingStart..(limit - 2 * rate) && bounds.ordinaryOnset &&
            bounds.routingSamples <= ROUTING_FINAL_SAMPLES && finalLabels.size == 2 && finalLabels[0] == "en" &&
            finalLabels[1] !in config.routes
        Log.i(TAG, "short_live_stop case=${fixture.name} expected=${fixture.language} source=$source opening=$opening " +
            "live=$liveLabel confirmed=${live != null} live_span=${live?.span} final=${finalLabels.joinToString(",")} " +
            "route=$model pause=$pause leading=$before pause_tail=$afterPause extended=$threeSeconds " +
            "retained_end=$limit voice_end=$voiceEnd " +
            "eligible=$eligible corroborated=${eligible && (afterPause == "cs" || threeSeconds == "cs")} " +
            "covered=${eligible && voiceEnd != null && voiceEnd <= live.span.last + 1}")
    }

    @Test
    fun comparesResumedLanguageWindowsAfterAPause() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("resumedLanguageWindows") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rate = AudioCapture.SAMPLE_RATE
        val caller = coroutineContext
        val trim = SpeechGate(paddingMs = 20)
        val english = trim.trim(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256), rate)
        val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val czech = trim.trim(FloatArray(rate * 88 / 10) { source[it] * CZECH_LOOPBACK_GAIN }, rate)
        val czechAndControls = File(context.filesDir, "short-full-routing")
        val polish = File(context.filesDir, "polish-routing")
        assertEquals("289bb5f0b31bf5614e14e710157666380f64b646ea71784ce630df6c0117b80b",
            sha256(File(czechAndControls, "cases.tsv")))
        assertEquals("d20e0c36ac3cf35aabe69eb67cb8f2003d9e68873e24db0fb6acf578a0f34ec3",
            sha256(File(polish, "cases.tsv")))
        val cases = loadCases(czechAndControls, listOf("cs", "en", "sk", "sl").associateWith { 6 }) +
            loadCases(polish, mapOf("pl" to 45))
        data class Ending(val name: String, val language: String, val audio: FloatArray, val hasSpeech: Boolean = true)
        val fixtures = listOf(Ending("quote", "en", english), Ending("weekday", "cs", czech)) + cases.map { case ->
            val gain = minOf(CZECH_LOOPBACK_GAIN, 0.75f / case.samples.maxOf(::abs))
            val audio = FloatArray(case.samples.size) { case.samples[it] * gain }
            val speech = trim.findSpeechRange(audio, rate)
            Ending(case.name, case.language, speech?.trim(audio) ?: audio, speech != null)
        }
        val durations = 2..6
        val spec = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val repository = ModelRepository(context)
        checkNotNull(repository.acquireVerified(spec, reuseRecent = false)).use {
            SpeechLanguageDetector(context, spec).use { detector ->
                detector.prepareVoxLingua()
                fun inspect(ending: Ending, origin: String, pcm: FloatArray, chunks: List<Int>) {
                    val windows = durations.associateWith { seconds -> SpeechGate().PreviewLanguageWindow(rate, seconds * rate) }
                    var cursor = 0
                    val detected = mutableSetOf<Int>()
                    for (size in chunks) {
                        caller.ensureActive()
                        val chunk = pcm.copyOfRange(cursor, cursor + size)
                        cursor += size
                        for ((seconds, gate) in windows) {
                            if (seconds in detected) continue
                            val window = gate.accept(chunk) ?: continue
                            val start = SystemClock.elapsedRealtimeNanos()
                            val cpuStart = Process.getElapsedCpuTime()
                            val label = detector.detect(window.samples)
                            val voiced = label == "cs" && supportsSpeechRetry(context.assets, window.samples,
                                window.samples.indices, requireValidScore = true, requireSustainedSpeech = true,
                                checkpoint = caller::ensureActive)
                            Log.i(TAG, "resumed_window case=${ending.name} expected=${ending.language} source=$origin seconds=$seconds " +
                                "onset=${window.start} ready=$cursor label=$label confirmed_czech=$voiced " +
                                "wall_ms=${(SystemClock.elapsedRealtimeNanos() - start) / 1_000_000} " +
                                "cpu_ms=${Process.getElapsedCpuTime() - cpuStart}")
                            detected.add(seconds)
                        }
                        if (detected.size == durations.count()) break
                    }
                    Log.i(TAG, "resumed_input case=${ending.name} expected=${ending.language} source=$origin samples=${pcm.size} " +
                        "seam=${english.size + rate} fixture_speech=${ending.hasSpeech} " +
                        "missing=${durations.filter { it !in detected }.joinToString(",")}")
                }
                fun playback(ending: Ending) = english + FloatArray(rate) + ending.audio + FloatArray(rate * 3 / 2)
                for (fixture in fixtures) {
                    val pcm = publicFixturePcm16(playback(fixture)).normalizedPcm16()
                    inspect(fixture, "pcm", pcm,
                        pcm.indices.step(4_096).map { minOf(4_096, pcm.size - it) }.toList())
                }
                if (args.getString("resumedLanguageMicrophone") == "true") ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                    val selected = fixtures.take(2) + listOf("cs", "en", "sk", "sl", "pl").map { language ->
                        fixtures.drop(2).first { it.language == language && it.hasSpeech && it.audio.size >= 2 * rate }
                    }
                    for (fixture in selected) {
                        val chunks = mutableListOf<Int>()
                        val pcm = recordPublicFixture(context, playback(fixture), onChunk = { chunks.add(it) })
                        check(chunks.sum() == pcm.size)
                        inspect(fixture, "mic", pcm, chunks)
                    }
                }
            }
        }
    }

    @Test
    fun comparesRecognizerReuseAcrossDictations() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("asrReuseProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val clips = mapOf(
            "en" to pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256),
            "cs" to pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256),
        )
        val models = listOf(ModelCatalog.ORUKEET_MODEL_ID, "zipformer-en-streaming").map {
            requireNotNull(ModelCatalog.byId(it))
        }
        val outputs = mutableMapOf<Pair<String, String>, RecognitionResult>()
        // Alternating models exercises the single native slot in both switch directions.
        repeat(2) { pair ->
            for (model in models) {
                val hint = "en".takeIf { model.manualLanguage }
                val utterances = if ("cs" in model.languages) listOf("en", "cs", "en", "cs") else listOf("en", "en", "en", "en")
                checkNotNull(repository.acquireVerified(model, invalidateOnMismatch = false)).use {
                    // Warm closes the recognizer after each clip, as dictation does, and takes the idle engine back.
                    for (mode in if (pair == 0) listOf("reopen", "reuse", "warm") else listOf("warm", "reuse", "reopen")) {
                        val reuse = mode == "reuse"
                        SpeechEngineCache.shared.release()
                        val fields = "model=${model.id} pair=$pair mode=$mode"
                        val basePss = Debug.getPss()
                        var recognizer: LocalRecognizer? = null
                        try {
                            for ((index, clip) in utterances.withIndex()) {
                                val samples = clips.getValue(clip)
                                val opening = recognizer == null
                                val cpu = Process.getElapsedCpuTime()
                                val started = SystemClock.elapsedRealtimeNanos()
                                val engine = recognizer ?: LocalRecognizer(context, model, hint).also { recognizer = it }
                                val decodedAt = SystemClock.elapsedRealtimeNanos()
                                val result = engine.transcribe(samples)
                                val resultAt = SystemClock.elapsedRealtimeNanos()
                                val resultCpu = Process.getElapsedCpuTime() - cpu
                                if (!reuse || index == utterances.lastIndex) {
                                    engine.close()
                                    recognizer = null
                                }
                                if (mode == "reopen") SpeechEngineCache.shared.release()
                                val finished = SystemClock.elapsedRealtimeNanos()
                                val totalCpu = Process.getElapsedCpuTime() - cpu
                                val idlePss = Debug.getPss()
                                // Sample again during a pause between dictations, outside the timed work.
                                val fiveSecondPss = if (index == 1) {
                                    delay(5_000)
                                    Debug.getPss()
                                } else null
                                assertTrue("Empty output $fields clip=$clip", result.text.isNotBlank())
                                assertEquals("Transcript/language changed $fields clip=$clip index=$index",
                                    outputs.getOrPut(model.id to clip) { result }, result)
                                Log.i(TAG, "asr_reuse $fields index=$index clip=$clip opened=$opening retained=${recognizer != null} " +
                                    "open_ms=${(decodedAt - started) / 1_000_000} decode_ms=${(resultAt - decodedAt) / 1_000_000} " +
                                    "result_ms=${(resultAt - started) / 1_000_000} result_cpu_ms=$resultCpu " +
                                    "total_ms=${(finished - started) / 1_000_000} total_cpu_ms=$totalCpu " +
                                    "base_pss_kib=$basePss idle_pss_kib=$idlePss idle_5s_pss_kib=$fiveSecondPss " +
                                    "language=${result.language}")
                            }
                        } finally {
                            recognizer?.close()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun measuresFormatterFinalization() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("formatterFinalization") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = ModelRepository(context).directory(ModelCatalog.formatter)
        for (component in ModelCatalog.formatter.files) {
            val file = directory.resolve(component.name)
            assertEquals(component.size, file.length())
            assertEquals(component.sha256, sha256(file))
        }
        val short = "jana žije v brně ale pracuje v praze"
        val long = "anna lives in bristol but works in london. she wakes up every morning before six and takes " +
            "the train across the city. tomorrow she will meet her colleagues at the office. " +
            "they are taking a map so they can plan all the stops. please call anna after the meeting"
        val trials = listOf(
            Triple("unchanged", short, short),
            Triple("capitalization", short, short.replace("brně", "BRNĚ")),
            Triple("changed_word", short, short.replace("brně", "olomouci")),
            Triple("long_unchanged", long, long),
        )
        DictationFormatter.load(directory.toPath()).use { formatter ->
            val references = trials.associate { (name, _, final) ->
                formatter.apply("reset", false) {}
                name to formatter.apply(final, true) {}
            }
            assertEquals("Jana žije v Brně, ale pracuje v Praze.", references.getValue("unchanged"))
            assertEquals("Jana žije v BRNĚ, ale pracuje v Praze.", references.getValue("capitalization"))
            repeat(13) { trial ->
                for ((name, preview, final) in trials) {
                    formatter.apply("reset", false) {}
                    val provisional = formatter.apply(preview, false) {}
                    if (name == "unchanged") assertEquals("Jana žije v Brně, ale pracuje v Praze", provisional)
                    val cpu = Process.getElapsedCpuTime()
                    val before = SystemClock.elapsedRealtimeNanos()
                    val result = formatter.apply(final, true) {}
                    val elapsed = (SystemClock.elapsedRealtimeNanos() - before) / 1_000
                    val cpuMs = Process.getElapsedCpuTime() - cpu
                    assertEquals(name, references.getValue(name), result)
                    if (trial > 0) Log.i(TAG, "formatter_final case=$name trial=$trial elapsed_us=$elapsed cpu_ms=$cpuMs")
                }
            }
        }
    }

    @Test
    fun comparesFinalLanguageWindowsAfterRoutingRefusal() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("finalLanguageWindowProbe") == "true")
        val compareInterior = arguments.getString("finalLanguageInteriorProbe") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val controlDirectory = File(context.filesDir, "routing-unconfigured")
        val expectedHash = requireNotNull(arguments.getString("routingControlsSha256"))
        assertEquals("Unconfigured-language controls", expectedHash, sha256(File(controlDirectory, "cases.tsv")))
        val cases = loadPinnedBilingualCases(File(context.filesDir, "asr-benchmark")) +
            loadCases(controlDirectory, mapOf("sk" to 12, "sl" to 12))
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val inputs = cases.associateWith { case ->
            val peak = case.samples.maxOf(::abs)
            check(peak > 0f)
            val gain = minOf(10f.pow(10f / 20f), 0.75f / peak)
            val pcm = publicFixturePcm16(FloatArray(case.samples.size + rate) { (case.samples.getOrNull(it) ?: 0f) * gain })
                .normalizedPcm16()
            val bounds = gate.findSpeechRange(pcm, rate) ?: recoverQuietSpeech(context, pcm)
            bounds?.let { CapturedSpeech(pcm, it) }
        }
        if (compareInterior) {
            assertEquals("Every fixture must pass the speech gate in this comparison", emptyList<String>(),
                inputs.filterValues { it == null }.keys.map { it.name })
        }
        val configured = setOf("cs", "en")
        val detectors = listOf(ModelCatalog.VOXLINGUA_MODEL_ID, "whisper-base-lid")
        for (detectorId in if (compareInterior) detectors + "whisper-small-lid" else detectors) {
            val spec = checkNotNull(ModelCatalog.byId(detectorId))
            checkNotNull(repository.acquireVerified(spec)).use {
                SpeechLanguageDetector(context, spec).use { detector ->
                    if (spec.family == ModelFamily.VOXLINGUA) detector.prepareVoxLingua()
                    for ((case, speech) in inputs) {
                        val fields = "id=$detectorId fixture=${case.name} expected=${case.language}"
                        if (speech == null) {
                            Log.i(TAG, "final_window $fields gate=rejected")
                            continue
                        }
                        fun measure(window: String, range: IntRange): String? {
                            val clock = SystemClock.elapsedRealtime()
                            val label = detector.detect(speech.samples.copyOfRange(range.first, range.last + 1))
                            Log.i(TAG, "final_window $fields window=$window label=$label " +
                                "start=${range.first} samples=${range.last - range.first + 1} ms=${SystemClock.elapsedRealtime() - clock}")
                            return label
                        }
                        val opening = speech.routingRange(spec)
                        val label = measure("opening", opening)
                        if (spec.family != ModelFamily.VOXLINGUA) continue
                        val start = speech.bounds.routingStart
                        val end = minOf(start + speech.bounds.routingSamples, speech.bounds.routingEndLimit, speech.samples.size)
                        val suffix = (end - 4 * rate) until end
                        val productionRetries = label !in configured &&
                            speech.bounds.routingSamples > ROUTING_FINAL_SAMPLES && end > opening.last + 1
                        var baseline = label
                        if (label !in configured) {
                            for (seconds in listOf(4, 6, 8)) {
                                if (end - start <= seconds * rate) continue
                                val retry = measure("suffix$seconds", (end - seconds * rate) until end)
                                if (seconds == 4 && productionRetries && retry in configured) baseline = retry
                            }
                        }
                        if (compareInterior) {
                            val from = start + (end - start - 4 * rate) / 2
                            val middle = from until from + 4 * rate
                            val checked = baseline !in configured && end - start >= 4 * rate &&
                                middle != opening && (!productionRetries || middle != suffix)
                            val candidate = if (checked) measure("middle4", middle).takeIf { it in configured } ?: baseline
                            else baseline
                            Log.i(TAG, "final_policy $fields baseline=$baseline candidate=$candidate " +
                                "suffix_checked=$productionRetries middle_checked=$checked")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun comparesEndingRetriesOnLanguageChanges() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("endingRetryLanguageChanges") == "true")
        val pauseProbe = arguments.getString("endingRetryAfterPause") == "true"
        val lateTailProbe = arguments.getString("lateTailRetryProbe") == "true"
        val finalRouteAudit = arguments.getString("finalRouteAudit") == "true"
        val reverseHandoffControls = finalRouteAudit && arguments.getString("reverseHandoffControls") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val controls = File(context.filesDir, "routing-unconfigured")
        assertEquals("Pinned Slovak and Slovenian controls",
            "c89691153e8800ec89e7fa7d98e315161fb63a3de2b0b0d48cf06ba58d3bf325", sha256(File(controls, "cases.tsv")))
        val unconfigured = loadCases(controls, mapOf("sk" to 12, "sl" to 12))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val rate = AudioCapture.SAMPLE_RATE
        val gap = FloatArray(rate / 2)
        val englishOpening = english + gap + english + gap + english + gap
        val czechOpening = czech + gap + czech + gap + czech + gap
        val spec = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val settings = SpeakConfig(activeModelId = "zipformer-en-streaming", livePreview = false, routingEnabled = true,
            detectorModelId = spec.id, routes = mapOf("en" to "zipformer-en-streaming",
                "cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID), routingFallbackModelId = ModelCatalog.ORUKEET_MODEL_ID,
            routingFallbackOnLanguageChange = true, routingAutomaticFallback = false)
        val gate = SpeechGate()
        val repository = ModelRepository(context)
        if (finalRouteAudit) {
            for (id in settings.routes.values + ModelCatalog.ORUKEET_MODEL_ID) {
                check(repository.isInstalled(checkNotNull(ModelCatalog.byId(id)))) { "Missing model $id" }
            }
        }
        checkNotNull(repository.acquireVerified(spec, reuseRecent = false)).use {
            SpeechLanguageDetector(context, spec).use { detector ->
                detector.prepareVoxLingua()
                suspend fun measure(name: String, audio: FloatArray, configured: String, expected: String?) {
                    val pcm = publicFixturePcm16(audio + gap).normalizedPcm16()
                    val bounds = checkNotNull(gate.findSpeechRange(pcm, rate)) { "Speech gate rejected $name" }
                    val speech = CapturedSpeech(pcm, bounds)
                    val openingRange = speech.routingRange(spec)
                    if (finalRouteAudit) {
                        var offset = 0
                        val prefix = gate.readLanguagePrefix(rate) {
                            if (offset >= pcm.size) null else {
                                val end = minOf(offset + 4096, pcm.size)
                                pcm.copyOfRange(offset, end).also { offset = end }
                            }
                        }
                        val prefixLabel = detector.detect(prefix)
                        val checks = mutableListOf<String>()
                        val selected = IllegalStateException("Selected model")
                        var choice: RecognitionChoice? = null
                        val recognition = DictationRecognition(context) { model, language ->
                            choice = RecognitionChoice(model, language)
                            throw selected
                        }
                        try {
                            recognition.finish(settings, null, false, pcm, bounds, verifyModel = {},
                                detectLanguage = { window ->
                                    detector.detect(window).also { checks += "$it:${window.size}" }
                                }, previewLanguage = prefixLabel?.takeIf { it in settings.routes }, retireLiveCleanup = {})
                            error("Expected model selection for $name")
                        } catch (error: MissingLanguageRouteException) {
                            check(choice == null && error.configuredModelId == null) { "Unexpected unavailable model for $name" }
                        } catch (error: IllegalStateException) {
                            if (error !== selected) throw error
                        }
                        Log.i(TAG, "final_route_audit case=$name expected=$expected prefix=$prefixLabel:${prefix.size} " +
                            "checks=${checks.joinToString(",")} model=${choice?.model?.id} language=${choice?.language}")
                        return
                    }
                    val opening = detector.detect(pcm.copyOfRange(openingRange.first, openingRange.last + 1))
                    val end = minOf(bounds.routingStart + bounds.routingSamples, bounds.routingEndLimit, pcm.size)
                    if (lateTailProbe) {
                        val routes = setOf("en", "cs")
                        val beginning = openingRange.last + 1
                        fun ending(seconds: Int, limit: Int = beginning): IntRange? {
                            val start = maxOf(limit, end - seconds * rate)
                            if (end - start < 2 * rate) return null
                            return gate.findSpeechRange(pcm, rate, endExclusive = end, startInclusive = start)
                                ?.takeIf { it.routingSamples >= 2 * rate }?.audio
                        }
                        fun detect(range: IntRange?) = range?.let { detector.detect(pcm.copyOfRange(it.first, it.last + 1)) }
                        val shortRange = ending(6).takeIf { opening in routes }
                        val shortLabel = detect(shortRange)
                        val limit = openingRange.first + 3 * rate
                        fun retryEnding(seconds: Int): IntRange? =
                            if (shortRange == null || shortLabel in routes) null
                            else ending(seconds, limit)?.takeIf { it.first < shortRange.first }
                        val wider8 = retryEnding(8)
                        val wider10 = retryEnding(10)
                        val at8 = SystemClock.elapsedRealtimeNanos()
                        val label8 = detect(wider8)
                        val ms8 = if (wider8 != null) (SystemClock.elapsedRealtimeNanos() - at8) / 1_000_000 else 0
                        val at10 = SystemClock.elapsedRealtimeNanos()
                        val label10 = if (wider10 == wider8) label8 else detect(wider10)
                        val ms10 = if (wider10 != null && wider10 != wider8) (SystemClock.elapsedRealtimeNanos() - at10) / 1_000_000 else 0
                        val baseline = shortLabel?.takeIf { it in routes && it != opening }
                        val candidate8 = baseline ?: label8?.takeIf { it in routes && it != opening }
                        val candidate10 = baseline ?: label10?.takeIf { it in routes && it != opening }
                        Log.i(TAG, "late_tail_policy case=$name expected=$expected opening=$opening short=$shortLabel " +
                            "short_n=${shortRange?.count()} label8=$label8 n8=${wider8?.count()} ms8=$ms8 " +
                            "label10=$label10 n10=${wider10?.count()} ms10=$ms10 " +
                            "baseline=$baseline candidate8=$candidate8 candidate10=$candidate10")
                        return
                    }
                    val retry = opening != configured && bounds.routingSamples > ROUTING_FINAL_SAMPLES &&
                        end > openingRange.last + 1
                    val short = if (retry) detector.detect(pcm.copyOfRange(end - 4 * rate, end)) else null
                    val baseline = configured.takeIf { opening == it || short == it }
                    val started = SystemClock.elapsedRealtime()
                    val long = if (retry && baseline == null) detector.detect(pcm.copyOfRange(end - 8 * rate, end)) else null
                    val candidate = baseline ?: long?.takeIf { it == configured }
                    val addedMs = if (retry && baseline == null) SystemClock.elapsedRealtime() - started else 0L
                    val pauseStarted = SystemClock.elapsedRealtime()
                    val isolated = if (pauseProbe && retry && candidate == null) {
                        speech.unmatchedEndingAfterPause(openingRange, end) {}
                    } else null
                    val paused = isolated?.let { detector.detect(pcm.copyOfRange(it.first, it.last + 1)) }
                    val pauseMs = if (isolated == null) 0L else SystemClock.elapsedRealtime() - pauseStarted
                    Log.i(TAG, "ending_retry case=$name expected=$expected configured=$configured opening=$opening " +
                        "suffix4=$short suffix8=$long baseline=$baseline candidate=$candidate added_ms=$addedMs " +
                        "pause_samples=${isolated?.let { it.last - it.first + 1 }} pause_label=$paused pause_ms=$pauseMs")
                }

                for (gain in listOf(1f, CZECH_LOOPBACK_GAIN)) {
                    if (lateTailProbe) {
                        measure("en_once_cs_gain$gain", english + gap + FloatArray(czech.size) { czech[it] * gain }, "cs", "cs")
                    }
                    for (seconds in listOf(2, 3, 4, 6, 8, 11)) {
                        val count = minOf(seconds * rate, czech.size)
                        val ending = FloatArray(count) { czech[it] * gain }
                        measure("en_cs_${seconds}s_gain$gain", englishOpening + ending, "cs", "cs")
                    }
                }
                for (seconds in listOf(2, 3, 4)) {
                    val ending = english.copyOf(minOf(seconds * rate, english.size))
                    measure("cs_en_${seconds}s", czechOpening + ending, "en", "en")
                }
                measure("only_en", englishOpening, "cs", null)
                measure("only_cs", czechOpening, "en", null)
                for (clip in unconfigured) {
                    val gain = minOf(CZECH_LOOPBACK_GAIN, 0.75f / clip.samples.maxOf(::abs))
                    val ending = FloatArray(clip.samples.size) { clip.samples[it] * gain }
                    measure(clip.name, ending, "cs", null)
                    measure("en_${clip.name}", englishOpening + ending, "cs", null)
                    if (lateTailProbe) measure("en_once_${clip.name}", english + gap + ending, "cs", null)
                    if (reverseHandoffControls) measure("${clip.name}_en", ending + gap + english, "en", null)
                    if (pauseProbe) {
                        for (seconds in listOf(3, 4)) {
                            measure("en_${clip.name}_${seconds}s", englishOpening + ending.copyOf(seconds * rate), "cs", null)
                        }
                    }
                }
                val lateTailHoldout = arguments.getString("lateTailCzechManifestSha256")
                if (lateTailProbe && lateTailHoldout != null) {
                    val holdout = File(context.filesDir, "short-czech-endings")
                    assertEquals(lateTailHoldout, sha256(File(holdout, "cases.tsv")))
                    for (clip in loadCases(holdout, mapOf("cs" to 12))) {
                        val gain = minOf(CZECH_LOOPBACK_GAIN, 0.75f / clip.samples.maxOf(::abs))
                        val ending = FloatArray(clip.samples.size) { clip.samples[it] * gain }
                        measure("en_once_${clip.name}", english + gap + ending, "cs", "cs")
                        measure("${clip.name}_en", ending + gap + english, "en", "en")
                        if (reverseHandoffControls) measure("only_${clip.name}", ending, "cs", null)
                    }
                }
                if (pauseProbe) {
                    val holdout = File(context.filesDir, "short-czech-endings")
                    assertEquals(requireNotNull(arguments.getString("endingRetryHoldoutSha256")), sha256(File(holdout, "cases.tsv")))
                    for (clip in loadCases(holdout, mapOf("cs" to 12))) {
                        for (seconds in listOf(3, 4)) {
                            measure("en_${clip.name}_${seconds}s", englishOpening + clip.samples.copyOf(seconds * rate), "cs", "cs")
                        }
                    }
                }
            }
        }
        if (finalRouteAudit) {
            val czechModel = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
            val recognition = DictationRecognition(context)
            checkNotNull(repository.acquireVerified(czechModel, reuseRecent = false)).use {
                recognition.openSpeechModel(RecognitionChoice(czechModel, "cs")).use { model ->
                    val cases = if (reverseHandoffControls) listOf(9 to "pl", 11 to "cs") else listOf(9 to "pl")
                    for ((seconds, firstLabel) in cases) {
                        val pause = (seconds - 4) * rate until (seconds - 4) * rate + rate / 2
                        val audio = FloatArray(seconds * rate) { index ->
                            if (index in pause) 0f else if (index % 2 == 0) 0.1f else -0.1f
                        }
                        val speech = CapturedSpeech(audio, gate.speechRange(audio, rate))
                        var calls = 0
                        try {
                            recognition.finishWithOpenModel(settings, model, speech, "cs", detectLanguage = {
                                if (++calls == 1) firstLabel else throw LanguageDetectorException(IllegalStateException())
                            })
                            error("A detector failure must release the prepared model before retrying")
                        } catch (_: LanguageDetectorException) {
                            assertEquals(2, calls)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun routesCompleteShortEndingsAfterEnglish() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        val polishDigest = arguments.getString("polishEndingsSha256")
        val digest = polishDigest ?: arguments.getString("completeShortEndingsSha256")
        assumeTrue(digest != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, if (polishDigest == null) "short-full-routing" else "polish-routing")
        assertEquals(digest, sha256(File(directory, "cases.tsv")))
        val counts = if (polishDigest == null) listOf("cs", "en", "sk", "sl").associateWith { 6 } else mapOf("pl" to 45)
        val cases = loadCases(directory, counts)
        val rate = AudioCapture.SAMPLE_RATE
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val gap = FloatArray(rate / 2)
        val shortOpening = arguments.getString("completeShortEndingShortOpening") == "true"
        val opening = english + gap + english +
            if (shortOpening) FloatArray(rate * 690 / 1_000) else gap + english + gap
        val spec = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val settings = SpeakConfig(activeModelId = "zipformer-en-streaming", livePreview = false, routingEnabled = true,
            detectorModelId = spec.id, routes = mapOf("en" to "zipformer-en-streaming",
                "cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID), routingFallbackModelId = ModelCatalog.ORUKEET_MODEL_ID,
            routingFallbackOnLanguageChange = true, routingAutomaticFallback = false)
        val repository = ModelRepository(context)
        for (id in settings.routes.values + ModelCatalog.ORUKEET_MODEL_ID) {
            check(repository.isInstalled(checkNotNull(ModelCatalog.byId(id)))) { "Missing model $id" }
        }
        val gate = SpeechGate()
        checkNotNull(repository.acquireVerified(spec, reuseRecent = false)).use {
            SpeechLanguageDetector(context, spec).use { detector ->
                detector.prepareVoxLingua()
                val wrongPolishRoutes = mutableListOf<String>()
                suspend fun measure(name: String, expected: String, clip: FloatArray, gain: Float) {
                    val tail = FloatArray(clip.size) { clip[it] * gain }
                    val pcm = publicFixturePcm16(opening + tail + gap).normalizedPcm16()
                    val bounds = gate.speechRange(pcm, rate)
                    val selected = IllegalStateException("Selected model")
                    var choice: RecognitionChoice? = null
                    val recognition = DictationRecognition(context) { model, language ->
                        choice = RecognitionChoice(model, language)
                        throw selected
                    }
                    val checks = mutableListOf<String>()
                    val scoreChecks = mutableListOf<String>()
                    if (polishDigest != null) {
                        check(VoxLinguaDetector.observeScoresForTest == null)
                        VoxLinguaDetector.observeScoresForTest = { labels, scores, _ ->
                            val top = scores.indices.sortedByDescending { scores[it] }.take(2)
                            val monitored = top + listOf("cs", "pl", "sk").map(labels::indexOf)
                            scoreChecks += monitored.distinct().joinToString(",") { "${labels[it]}:${scores[it]}" }
                        }
                    }
                    val started = SystemClock.elapsedRealtime()
                    try {
                        recognition.finish(settings, null, false, pcm, bounds, verifyModel = {}, previewLanguage = "en",
                            detectLanguage = { window ->
                                detector.detect(window).also { checks += "$it:${window.size}" }
                            }, retireLiveCleanup = {})
                        error("Expected model selection for $name")
                    } catch (error: MissingLanguageRouteException) {
                        check(choice == null && error.configuredModelId == null) { "Unexpected unavailable model for $name" }
                    } catch (error: IllegalStateException) {
                        if (choice == null || error.message != selected.message) throw error
                    } finally {
                        if (polishDigest != null) VoxLinguaDetector.observeScoresForTest = null
                    }
                    val routingMs = SystemClock.elapsedRealtime() - started
                    val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                    val searchStart = maxOf(bounds.routingStart + (if (shortOpening) 3 else 10) * rate, end - 6 * rate)
                    val pause = gate.languagePauseMidpoint(pcm, rate, searchStart until end - 2 * rate) { ensureActive() }
                    val range = pause?.let { gate.findSpeechRange(pcm, rate, startInclusive = it, endExclusive = end) }
                        ?.takeIf { it.routingSamples >= 2 * rate }
                    val isolated = range?.let { detector.detect(it.trim(pcm)) }
                    val clean = if (opening.size < end) {
                        gate.findSpeechRange(pcm, rate, startInclusive = opening.size, endExclusive = end)
                    } else null
                    val cleanLabel = clean?.let { detector.detect(it.trim(pcm)) }
                    Log.i(TAG, "complete_short_ending case=$name expected=$expected gain=$gain " +
                        "clip_samples=${clip.size} checks=${checks.joinToString(",")} model=${choice?.model?.id} " +
                        "route_ms=$routingMs pause_samples=${range?.routingSamples} pause_label=$isolated clean_label=$cleanLabel")
                    if (polishDigest != null) {
                        Log.i(TAG, "polish_ending_scores case=$name gain=$gain checks=${scoreChecks.joinToString("|")}")
                        val selectedModel = choice?.model?.id
                        if (selectedModel != null && selectedModel != settings.routes["en"]) {
                            wrongPolishRoutes += "$name @$gain -> $selectedModel"
                        }
                    }
                }
                for (clip in cases) {
                    val maximum = if (polishDigest == null) 9 * rate / 2 else 11 * rate / 2
                    require(clip.samples.size in 2 * rate..maximum)
                    val boosted = minOf(CZECH_LOOPBACK_GAIN, 0.75f / clip.samples.maxOf(::abs))
                    val gains = if (shortOpening || polishDigest != null) listOf(10f.pow(-3f / 20f), 1f, boosted) else listOf(1f, boosted)
                    for (gain in gains) measure(clip.name, clip.language, clip.samples, gain)
                }
                if (polishDigest == null) {
                    val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
                    for (seconds in 2..4) {
                        for (gain in listOf(1f, CZECH_LOOPBACK_GAIN)) measure("truncated_${seconds}s", "cs", czech.copyOf(seconds * rate), gain)
                    }
                } else {
                    assertTrue("Unexpected Czech or bilingual model: $wrongPolishRoutes", wrongPolishRoutes.isEmpty())
                }
            }
        }
    }

    @Test
    fun comparesFluidSpeechCleanAndVerbatim() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("fluidSpeechCleanProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "fluid-speech-pro-probe")
        val digests = mapOf(
            "encoder-model.int8.onnx" to "07ad77459bd3bb165c2c53e978ed1dfd64c6e129b18af2ec5ee38343be1d4451",
            "encoder-model.clean.int8.onnx" to "cc9ffaba4d01f3ba4ca276aa7d8b38719266522b426ee093d7f60513823f5b2b",
            "encoder-model.int8.onnx.data" to "d2f8bfbb1fa399f207cde85aa3fabee0d67f6730cb31cbf31832c10de69f9c3c",
            "decoder.int8.onnx" to "0bd3e225124a8a90373e500f62516270fd85fdf42237aa569489b232d21cac08",
            "decoder.clean.int8.onnx" to "38b69847defd184b0b4924d161b70cf9b454a2ba2cdf776226f74acc519a7d84",
            "decoder.int8.onnx.data" to "632c3cbf59d3e52d2f7f4dda3bf8e28c045f7a3bb3dbef0f44529ba63926efaa",
            "joiner.int8.onnx" to "c0e995b659ed5e15fc0c38408ee56cd9a03e6d3329f304c32b9d5017c8cdd381",
            "joiner.clean.int8.onnx" to "397e03c1de42926dc09a82ad0db3c65de92fb3600141bf5f0ab430a4161962f6",
            "joiner.int8.onnx.data" to "7473427ab99417fae8cf7025ba11507cb5dcc223194bae2f79064dde0936d0af",
            "vocab.txt" to "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
        )
        for ((file, expected) in digests) assertEquals(file, expected, sha256(File(directory, file)))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val correction = pinnedFixture(context, "fluid-speech-pro-probe/fluid-correction.wav",
            "a5228405c608b568db904e91a27c9a9d1ede845eb7721269c34e81af288b9c37")
        val rate = AudioCapture.SAMPLE_RATE
        val clips = listOf("en" to english, "cs" to czech,
            "en_cs" to (english + FloatArray(rate / 2) + czech), "spoken_correction" to correction)
        for (clean in listOf(false, true)) {
            val variant = if (clean) ".clean" else ""
            fun path(name: String) = File(directory, "$name$variant.int8.onnx").path
            val started = SystemClock.elapsedRealtime()
            val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = rate, featureDim = 128),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = path("encoder-model"), decoder = path("decoder"), joiner = path("joiner"),
                    ),
                    tokens = File(directory, "vocab.txt").path, modelType = "nemo_transducer", numThreads = 2,
                ),
            ))
            try {
                Log.i(TAG, "fluid_load clean=$clean load_ms=${SystemClock.elapsedRealtime() - started} pss_kib=${Debug.getPss()}")
                for ((name, audio) in clips) {
                    val decodeAt = SystemClock.elapsedRealtime()
                    val stream = recognizer.createStream()
                    val text = try {
                        stream.acceptWaveform(audio, rate)
                        recognizer.decode(stream)
                        recognizer.getResult(stream).text
                    } finally {
                        stream.release()
                    }
                    assertTrue("Empty Fluid Speech output in $name", text.isNotBlank())
                    Log.i(TAG, "fluid_decode clean=$clean case=$name decode_ms=${SystemClock.elapsedRealtime() - decodeAt} text=$text")
                }
            } finally {
                recognizer.release()
            }
        }
    }

    @Test
    fun measureSelectedRecognizersOnPinnedCases() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("ASR benchmark is opt-in", arguments.getString("asrBenchmark") == "true")
        val ids = requireNotNull(arguments.getString("benchmarkModels")) { "Pass -e benchmarkModels id[,id]" }.split(',')
        require(ids.distinct().size == ids.size) { "Duplicate benchmark model" }
        val models = ids.map { id ->
            requireNotNull(ModelCatalog.byId(id)) { "Unknown model $id" }
                .also { require(it.role == ModelRole.ASR) { "$id is not a speech recognizer" } }
        }
        val expected = parseCounts(requireNotNull(arguments.getString("benchmarkCases")) {
            "Pass -e benchmarkCases with exact counts, for example cs:12,en:12"
        })
        val repeats = arguments.getString("benchmarkRepeats")?.toInt() ?: 1
        require(repeats in 1..MAX_REPEATS) { "benchmarkRepeats must be 1..$MAX_REPEATS" }
        val werBands = arguments.getString("werGradeBands")?.let(::parseBands)
        val rtfBands = arguments.getString("rtfGradeBands")?.let(::parseBands)
        val splitOrukeetAtPauses = arguments.getString("orukeetUnsplit") != "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val power = context.getSystemService(PowerManager::class.java)
        val directory = File(context.filesDir, "asr-benchmark")
        val cases = loadCases(directory, expected)
        Log.i(TAG, "fixtures cases_sha256=${sha256(File(directory, "cases.tsv"))} cases=${cases.size} " +
            "counts=${expected.entries.joinToString(",") { "${it.key}:${it.value}" }} repeats=$repeats " +
            "device=${Build.MANUFACTURER}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT} orukeet_pauses=$splitOrukeetAtPauses")
        val repository = ModelRepository(context)

        for (model in models) {
            val languages = expected.keys.filter { it in model.languages }
            (expected.keys - languages.toSet()).forEach { Log.i(TAG, "unsupported model=${model.id} language=$it") }
            check(languages.isNotEmpty()) { "${model.id} supports none of the benchmark languages" }
            val verifyStarted = SystemClock.elapsedRealtime()
            assertTrue("Install ${model.id} in the model library", repository.verify(model))
            Log.i(TAG, "verify model=${model.id} verify_ms=${SystemClock.elapsedRealtime() - verifyStarted}")
            val results = mutableListOf<CaseResult>()
            // Models without a manual language hint load once for every language.
            for ((hint, group) in languages.groupBy { it.takeIf { model.manualLanguage } }) {
                val basePss = Debug.getPss()
                val loadStarted = SystemClock.elapsedRealtime()
                LocalRecognizer(context, model, hint).use { recognizer ->
                    Log.i(TAG, "load model=${model.id} hint=$hint load_ms=${SystemClock.elapsedRealtime() - loadStarted} " +
                        "base_pss_kib=$basePss loaded_pss_kib=${Debug.getPss()}")
                    for (case in cases.filter { it.language in group }) {
                        var first: List<String>? = null
                        repeat(repeats) { run ->
                            val cpuStarted = Process.getElapsedCpuTime()
                            val started = SystemClock.elapsedRealtimeNanos()
                            val text = recognizer.transcribe(case.samples, splitOrukeetAtPauses).text
                            val decodeNanos = SystemClock.elapsedRealtimeNanos() - started
                            val cpuMs = Process.getElapsedCpuTime() - cpuStarted
                            val words = text.normalizedWords()
                            first?.let { assertEquals("Transcript changed between repeats: ${case.name}", it, words) }
                            first = words
                            val result = CaseResult(case, run, decodeNanos, cpuMs, align(case.reference, words))
                            results += result
                            Log.i(TAG, "case model=${model.id} language=${case.language} fixture=${case.name} run=$run " +
                                "audio_ms=${case.audioMs} decode_ms=${decodeNanos / 1_000_000} " +
                                "rtf=${format(result.rtf)} process_cpu_ms=$cpuMs ref_words=${case.reference.size} " +
                                "hyp_words=${words.size} sub=${result.edits.substitutions} del=${result.edits.deletions} " +
                                "ins=${result.edits.insertions} edits=${result.edits.total} hyp=${words.joinToString(" ")}")
                        }
                    }
                }
            }
            for (language in languages) {
                val all = results.filter { it.case.language == language }
                val scored = all.filter { it.run == 0 }
                assertEquals("Every ${model.id} $language case must be decoded", expected.getValue(language), scored.size)
                assertEquals(expected.getValue(language) * repeats, all.size)
                val referenceWords = scored.sumOf { it.case.reference.size }
                val sub = scored.sumOf { it.edits.substitutions }
                val del = scored.sumOf { it.edits.deletions }
                val ins = scored.sumOf { it.edits.insertions }
                val werPct = 100.0 * (sub + del + ins) / referenceWords
                val audioMs = all.sumOf { it.case.audioMs }
                val decodeMs = all.sumOf { it.decodeNanos } / 1_000_000.0
                val rtf = decodeMs / audioMs
                val caseRtfs = all.map(CaseResult::rtf).sorted()
                val medianRtf = (caseRtfs[(caseRtfs.size - 1) / 2] + caseRtfs[caseRtfs.size / 2]) / 2
                val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else null
                Log.i(TAG, "summary model=${model.id} language=$language cases=${scored.size} repeats=$repeats " +
                    "ref_words=$referenceWords hits=${referenceWords - sub - del} sub=$sub del=$del ins=$ins " +
                    "edits=${sub + del + ins} wer_pct=${format(werPct)} word_accuracy_pct=${format(100 - werPct)} " +
                    "audio_ms=$audioMs decode_ms=${format(decodeMs)} rtf=${format(rtf)} median_case_rtf=${format(medianRtf)} " +
                    "speed_x=${format(1 / rtf)} process_cpu_ms=${all.sumOf { it.cpuMs }} " +
                    "wer_grade=${grade(werPct, werBands)} rtf_grade=${grade(rtf, rtfBands)} thermal_status=$thermal")
            }
        }
    }

    @Test
    fun comparesCzechModelsOnTheSameMicrophoneCaptures() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("czechAcousticDecoders") == "true")
        val compareOmnilingual = arguments.getString("czechAcousticOmnilingual") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "asr-benchmark")
        val manifestHash = sha256(File(directory, "cases.tsv"))
        if (compareOmnilingual) {
            assertEquals("Pinned Czech acoustic benchmark",
                "552452d397dc111cf266e31a00115a784c54dfa55c9d58894f08895109042d29", manifestHash)
        }
        val cases = loadCases(directory, mapOf("cs" to 12))
        val control = BenchmarkCase("cs", "control-start", CZECH_REFERENCE.normalizedWords(),
            pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256))
        val inputs = listOf(control) + cases + control.copy(name = "control-end")
        val repository = ModelRepository(context)
        val comparison = if (compareOmnilingual) "omnilingual-300m-int8" else "nemotron-3-5-streaming-560ms-int8"
        val models = listOf(ModelCatalog.ORUKEET_MODEL_ID, "parakeet-tdt-v3-int8", comparison).map { id ->
            requireNotNull(ModelCatalog.byId(id)).also {
                assertTrue("Install $id in the model library", repository.isInstalled(it))
            }
        }
        val gate = SpeechGate()
        val maxGain = 10f.pow(10f / 20f)
        Log.i(TAG, "czech_acoustic_corpus manifest=$manifestHash captures=${inputs.size}")
        val captures = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            inputs.map { case ->
                val peak = case.samples.maxOf(::abs)
                check(peak > 0f)
                val gain = minOf(maxGain, 0.75f / peak)
                val pcm = recordPublicFixture(context, FloatArray(case.samples.size) { case.samples[it] * gain })
                val bounds = gate.findSpeechRange(pcm, AudioCapture.SAMPLE_RATE)
                Log.i(TAG, "czech_acoustic_capture fixture=${case.name} gain=$gain gate_passed=${bounds != null}")
                Triple(case, pcm, bounds)
            }
        }
        for (model in models) {
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, "cs".takeIf { model.manualLanguage }).use { recognizer ->
                    for ((case, pcm, bounds) in captures) {
                        if (bounds == null) continue
                        val cpuStarted = Process.getElapsedCpuTime()
                        val started = SystemClock.elapsedRealtime()
                        val result = recognizer.transcribe(pcm, splitOrukeetAtPauses = true, span = bounds.audio)
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val cpuMs = Process.getElapsedCpuTime() - cpuStarted
                        val words = result.text.normalizedWords()
                        Log.i(TAG, "czech_acoustic_case model=${model.id} fixture=${case.name} " +
                            "ref_words=${case.reference.size} edits=${align(case.reference, words).total} " +
                            "last_word_matches=${words.lastOrNull() == case.reference.last()} decode_ms=$elapsed " +
                            "process_cpu_ms=$cpuMs")
                    }
                }
            }
        }
    }

    @Test
    fun comparesCzechDecoderSearchOnTheSameInputs() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        val compareThreads = arguments.getString("czechThreadComparison") == "true"
        val spanMode = arguments.getString("czechDecodeSpans")
        val controlsOnly = spanMode == "controls"
        val compareSpans = spanMode == "true" || controlsOnly
        assumeTrue(compareThreads || compareSpans || arguments.getString("czechDecoderSearch") == "true")
        require(!(compareThreads && compareSpans))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        fun installed(id: String) = checkNotNull(ModelCatalog.byId(id)).also {
            assertTrue("Install $id in the model library", repository.isInstalled(it))
        }
        val parakeet = installed("parakeet-tdt-v3-int8")
        val orukeet = if (compareThreads) null else installed(ModelCatalog.ORUKEET_MODEL_ID)
        val whisper = if (compareThreads || compareSpans) null else installed("whisper-base-int8")
        val fastConformer = if (compareSpans) installed(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID) else null
        val directory = File(context.filesDir, "czech-search-corpus")
        val cases = if (controlsOnly) emptyList() else {
            assertEquals("Pinned Czech development subset", "8d26962dcedebf92127867dfacd80319b9fb5557e0eeb07da675792ea36d972f",
                sha256(File(directory, "cases.tsv")))
            loadCases(directory, mapOf("cs" to 12))
        }
        val control = BenchmarkCase("cs", "control-start", CZECH_REFERENCE.normalizedWords(),
            pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256))
        data class Input(val case: BenchmarkCase, val source: String, val speech: CapturedSpeech?)
        val gate = SpeechGate()
        suspend fun input(case: BenchmarkCase, source: String, pcm: FloatArray): Input {
            val ordinary = gate.findSpeechRange(pcm, AudioCapture.SAMPLE_RATE)
            val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
            val admission = if (ordinary != null) "ordinary" else if (bounds != null) "quiet" else "rejected"
            Log.i(TAG, "czech_search_input fixture=${case.name} source=$source gate=$admission")
            return Input(case, source, bounds?.let { CapturedSpeech(pcm, it) })
        }
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            (listOf(control) + cases + control.copy(name = "control-end")).flatMap { case ->
                val gain = minOf(10f.pow(10f / 20f), 0.75f / case.samples.maxOf(::abs))
                val playback = FloatArray(case.samples.size) { case.samples[it] * gain }
                val recorded = recordPublicFixture(context, playback)
                listOf(input(case, "digital", playback), input(case, "microphone", recorded))
            }
        }
        val rows = mutableListOf<String>()
        val results = mutableMapOf<Pair<String, String>, RecognitionResult>()
        if (compareSpans) {
            data class DecodeInput(val mode: String, val samples: FloatArray, val span: IntRange)
            val checkpoint = coroutineContext::ensureActive
            for (model in listOf(parakeet, checkNotNull(fastConformer), checkNotNull(orukeet))) {
                checkNotNull(repository.acquireVerified(model)).use {
                    LocalRecognizer(context, model, "cs".takeIf { model.manualLanguage }).use { recognizer ->
                        val digitalControl = mutableMapOf<String, List<String>>()
                        for ((index, input) in inputs.withIndex()) {
                            val (case, source, speech) = input
                            val captured = checkNotNull(speech) { "No admitted speech for ${case.name} $source" }
                            val (samples, bounds) = captured
                            val variants = when (model.id) {
                                ModelCatalog.PARAKEET_V3_MODEL_ID -> {
                                    val span = if (bounds.ordinaryOnset && bounds.audio.first == bounds.routingStart) {
                                        parakeetV3DecodeSpan(context.assets, samples, bounds.audio, checkpoint)
                                    } else bounds.audio
                                    val padded = FloatArray(samples.size)
                                    samples.copyInto(padded, span.first, span.first, span.last + 1)
                                    val fixedStart = maxOf(0, span.first - AudioCapture.SAMPLE_RATE * 320 / 1_000)
                                    listOf(
                                        DecodeInput("guarded", samples, span),
                                        DecodeInput("lead_320ms", samples, fixedStart..span.last),
                                        DecodeInput("capture_lead", samples, 0..span.last),
                                        DecodeInput("capture_tail", samples, span.first..samples.lastIndex),
                                        DecodeInput("full_capture", samples, samples.indices),
                                        DecodeInput("zero_surround", padded, padded.indices),
                                    )
                                }
                                ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID ->
                                    listOf(DecodeInput("production_span", samples, fastConformerDecodeSpan(captured)))
                                else -> listOf(DecodeInput("production_span", samples, orukeetDecodeSpan(captured, checkpoint)))
                            }
                            val order = if (index / 2 % 2 == 0) variants else variants.asReversed()
                            for ((mode, pcm, span) in order) {
                                val cpuStart = Process.getElapsedCpuTime()
                                val start = SystemClock.elapsedRealtimeNanos()
                                val words = recognizer.transcribe(pcm, splitOrukeetAtPauses = true, span = span)
                                    .text.normalizedWords()
                                val wallUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
                                val cpuMs = Process.getElapsedCpuTime() - cpuStart
                                if (source == "digital" && case.name == "control-start") digitalControl[mode] = words
                                if (source == "digital" && case.name == "control-end") {
                                    assertEquals("Repeat changed ${model.id} $mode control", digitalControl.getValue(mode), words)
                                }
                                val edits = align(case.reference, words)
                                val row = "czech_span_case fixture=${case.name} source=$source model=${model.id} mode=$mode " +
                                    "span=${span.first}..${span.last} samples=${samples.size} words=${case.reference.size} " +
                                    "edits=${edits.total} empty=${words.isEmpty()} " +
                                    "first=${words.firstOrNull() == case.reference.first()} last=${words.lastOrNull() == case.reference.last()} " +
                                    "wall_us=$wallUs cpu_ms=$cpuMs"
                                rows.add(row)
                                Log.i(TAG, row)
                            }
                        }
                    }
                }
            }
            assertEquals(if (controlsOnly) 32 else 224, rows.size)
            return@runBlocking
        }
        suspend fun compare(model: ModelSpec, mode: String, beam: Boolean = false, threads: Int? = null, round: Int = 0) {
            val language = "cs".takeIf { model.manualLanguage }
            checkNotNull(repository.acquireVerified(model)).use {
                val openCpuStart = Process.getElapsedCpuTime()
                val openStart = SystemClock.elapsedRealtimeNanos()
                val recognizer = when {
                    threads != null -> LocalRecognizer(context, model, language, threads)
                    beam -> LocalRecognizer(context, model, language, 1, nemoBeamSearchForTest = true)
                    else -> LocalRecognizer(context, model, language)
                }
                recognizer.use {
                    if (threads != null) {
                        val wallUs = (SystemClock.elapsedRealtimeNanos() - openStart) / 1_000
                        val cpuMs = Process.getElapsedCpuTime() - openCpuStart
                        Log.i(TAG, "czech_threads_open threads=$threads round=$round wall_us=$wallUs cpu_ms=$cpuMs")
                    }
                    for ((case, source, speech) in inputs) {
                        val cpuStart = Process.getElapsedCpuTime()
                        val start = SystemClock.elapsedRealtimeNanos()
                        val result = speech?.let {
                            recognizer.transcribe(it.samples, splitOrukeetAtPauses = true, span = it.bounds.audio)
                        }
                        val words = result?.text?.normalizedWords().orEmpty()
                        val wallUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
                        val cpuMs = Process.getElapsedCpuTime() - cpuStart
                        if (threads != null) {
                            check(result != null && words.isNotEmpty()) { "No recognized words for ${case.name} $source" }
                            check(results.getOrPut(case.name to source) { result } == result) {
                                "Thread count or repeat changed recognition for ${case.name} $source"
                            }
                        }
                        val edits = align(case.reference, words)
                        val row = "czech_search_case fixture=${case.name} source=$source model=${model.id} mode=$mode " +
                            "words=${case.reference.size} edits=${edits.total} empty=${words.isEmpty()} " +
                            "first=${words.firstOrNull() == case.reference.first()} last=${words.lastOrNull() == case.reference.last()} " +
                            "wall_us=$wallUs cpu_ms=$cpuMs" + if (threads == null) "" else " threads=$threads round=$round"
                        rows.add(row)
                        Log.i(TAG, row)
                    }
                }
            }
        }
        if (compareThreads) {
            for ((round, order) in listOf(listOf(1, 2), listOf(2, 1)).withIndex()) {
                for (threads in order) compare(parakeet, "greedy", threads = threads, round = round)
            }
        } else {
            compare(checkNotNull(orukeet), "greedy")
            compare(parakeet, "greedy")
            compare(parakeet, "beam2", beam = true)
            compare(checkNotNull(whisper), "greedy")
        }
        assertEquals(112, rows.size)
        val report = if (compareThreads) "czech-parakeet-threads.log" else "czech-decoder-search.log"
        File(context.cacheDir, report).writeText(rows.joinToString("\n", postfix = "\n"))
    }

    @Test
    fun keepsFastConformerTextWhenAnOfflineChunkHasOneSampleLeft() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("czechFastConformerChunk") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val repository = ModelRepository(context)
        val samples = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
            .copyOf(DEFAULT_OFFLINE_CHUNK_SAMPLES + 1)
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, "cs").use { recognizer ->
                val complete = recognizer.transcribe(samples, splitOrukeetAtPauses = true,
                    span = 0 until DEFAULT_OFFLINE_CHUNK_SAMPLES)
                assertTrue(complete.text.isNotBlank())
                assertEquals(complete, recognizer.transcribe(samples))
            }
        }
    }

    @Test
    fun comparesParakeetV3TrailingAudioOnTheSameCzechSpeech() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("parakeetV3Tail") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val rate = AudioCapture.SAMPLE_RATE
        val reference = CZECH_REFERENCE.normalizedWords()
        val pcm = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).let { clip ->
            val gain = 10f.pow(10f / 20f)
            publicFixturePcm16(FloatArray(clip.size) { clip[it] * gain }).normalizedPcm16()
        }
        val padding = rate / 2 // publicFixturePcm16 adds this before and after the clip.
        val prefixEnd = padding + rate * 88 / 10 // Same utterance and padding as the interruption replay.
        val muted = pcm.copyOf().apply { fill(0f, fromIndex = prefixEnd) }
        // The pinned clip has a brief impulse at 10.06 s, well after the speech ends.
        val impulseStart = padding + rate * 1006 / 100
        val impulseEnd = impulseStart + rate * 40 / 1_000
        val removedImpulse = pcm.copyOf().apply { fill(0f, fromIndex = impulseStart, toIndex = impulseEnd) }
        val onlyImpulse = muted.copyOf().also { pcm.copyInto(it, impulseStart, impulseStart, impulseEnd) }
        val gate = SpeechGate()
        val full = gate.speechRange(pcm, rate).audio
        val prefix = checkNotNull(gate.findSpeechRange(muted, rate, endExclusive = prefixEnd + padding)).audio
        val withoutImpulse = gate.speechRange(removedImpulse, rate).audio
        check(full.first == prefix.first && full.last >= impulseEnd && prefix.last < prefixEnd)
        val candidates = listOf(
            Triple("gated_full", pcm, full),
            Triple("gated_prefix", muted, prefix),
            Triple("muted_keep_span", muted, full),
            Triple("without_impulse_keep_span", removedImpulse, full),
            Triple("only_impulse_keep_span", onlyImpulse, full),
            Triple("without_impulse_gated", removedImpulse, withoutImpulse),
        )
        val repository = ModelRepository(context)
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                repeat(2) { round ->
                    for ((mode, samples, span) in if (round == 0) candidates else candidates.asReversed()) {
                        val start = SystemClock.elapsedRealtimeNanos()
                        val cpu = Process.getElapsedCpuTime()
                        val words = recognizer.transcribe(samples, splitOrukeetAtPauses = true, span = span).text.normalizedWords()
                        val decodeUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
                        val cpuMs = Process.getElapsedCpuTime() - cpu
                        Log.i(TAG, "parakeet_v3_tail round=${round + 1} mode=$mode start=${span.first} end=${span.last + 1} " +
                            "ref_words=${reference.size} edits=${align(reference, words).total} last=${words.lastOrNull()} " +
                            "decode_us=$decodeUs cpu_ms=$cpuMs")
                    }
                }
            }
        }
    }

    @Test
    fun comparesGuardedParakeetV3EndWithQuietAndResumedSpeech() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("parakeetV3EndGuard") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rate = AudioCapture.SAMPLE_RATE
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).let { clip ->
            val gain = 10f.pow(10f / 20f)
            FloatArray(clip.size) { clip[it] * gain }
        }
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czechReference = CZECH_REFERENCE.normalizedWords()
        val englishReference = ENGLISH_REFERENCE.normalizedWords()
        val lastWordRange = (rate * 745 / 100) until (rate * 825 / 100)
        val quietLastWord = czech.copyOf().apply {
            for (index in lastWordRange) this[index] *= 0.25f
        }
        val postponedLastWord = czech.copyOf().apply {
            fill(0f, fromIndex = lastWordRange.first, toIndex = rate * 9)
            for ((offset, index) in lastWordRange.withIndex()) this[rate * 9 + offset] = czech[index] * 0.16f
        }
        val clauseStart = rate * 62 / 10
        val clause = czech.copyOfRange(clauseStart, lastWordRange.last + 1)
        val belowGateGain = (SpeechGate.DEFAULT_MINIMUM_RMS * 0.98 / clause.maxOf(::abs)).toFloat()
        val quietClause = czech.copyOf(clauseStart) + FloatArray(rate * 4 / 5) +
            FloatArray(clause.size) { clause[it] * belowGateGain } + FloatArray(rate / 5) +
            czech.copyOfRange(rate * 1006 / 100, czech.size)
        val cases = listOf(
            Triple("late_impulse", czech, czechReference),
            Triple("late_impulse_after_long_start", FloatArray(30 * rate) + czech, czechReference),
            Triple("clean", czech.copyOf(rate * 88 / 10), czechReference),
            Triple("quiet_last_word", quietLastWord, czechReference),
            Triple("quiet_word_after_pause", postponedLastWord, czechReference),
            Triple("below_gate_clause_after_pause", quietClause, czechReference),
            Triple("czech_after_pause", czech + FloatArray(rate) + czech, czechReference + czechReference),
            Triple("english_after_pause", czech + FloatArray(rate) + english, czechReference + englishReference),
        )
        val repository = ModelRepository(context)
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val gate = SpeechGate()
        val caller = coroutineContext
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                repeat(2) { round ->
                    for ((name, clip, reference) in cases) {
                        val samples = publicFixturePcm16(clip).normalizedPcm16()
                        val span = gate.speechRange(samples, rate).audio
                        val proposed = isolatedParakeetTailStart(samples, span)
                        val variants = listOf("baseline", "guard")
                        val transcripts = mutableMapOf<String, List<String>>()
                        for (mode in if (round == 0) variants else variants.asReversed()) {
                            val started = SystemClock.elapsedRealtimeNanos()
                            val cpu = Process.getElapsedCpuTime()
                            val used = if (mode == "guard") {
                                parakeetV3DecodeSpan(context.assets, samples, span, caller::ensureActive)
                            } else span
                            val guardUs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
                            val words = recognizer.transcribe(samples, splitOrukeetAtPauses = true, span = used).text.normalizedWords()
                            val elapsedUs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
                            val cpuMs = Process.getElapsedCpuTime() - cpu
                            transcripts[mode] = words
                            Log.i(TAG, "parakeet_v3_end round=${round + 1} case=$name mode=$mode " +
                                "start=${span.first} end=${span.last + 1} proposal=$proposed used=${used.last + 1} " +
                                "ref_words=${reference.size} edits=${align(reference, words).total} last=${words.lastOrNull()} " +
                                "guard_us=$guardUs total_us=$elapsedUs cpu_ms=$cpuMs")
                            if (mode == "guard" && name.startsWith("late_impulse")) {
                                assertTrue("The impulse must be trimmed", used.last < span.last)
                            }
                            if (mode == "guard" && name == "below_gate_clause_after_pause") {
                                assertTrue("Low-energy speech must reach the VAD check", proposed != null)
                                assertEquals("The VAD must preserve the weak continuation", span, used)
                            }
                        }
                        if (name.startsWith("late_impulse") || name in setOf("clean", "quiet_last_word")) {
                            assertEquals("Complete Czech text: $name", reference, transcripts.getValue("guard"))
                        } else {
                            assertEquals("Preserve resumed transcript: $name", transcripts.getValue("baseline"), transcripts.getValue("guard"))
                        }
                    }
                }
                if (arguments.getString("parakeetV3EndCorpus") == "true") {
                    compareParakeetV3EndCorpus(context, recognizer, czech.copyOfRange(rate * 1006 / 100, rate * 1010 / 100))
                }
            }
        }
    }

    @Test
    fun comparesParakeetV3AcrossABilingualPause() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("parakeetV3BilingualPause") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).let { clip ->
            val gain = 10f.pow(10f / 20f)
            FloatArray(rate * 88 / 10) { clip[it] * gain }
        }
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val clips = mapOf("cs" to czech, "en" to english)
        val pauseEvidence = arguments.getString("parakeetV3PauseEvidence")
        if (pauseEvidence != null) {
            require(pauseEvidence in setOf("microphone", "corpus", "acoustic-corpus", "short-lead"))
            compareParakeetPauseEvidence(context, clips, mode = pauseEvidence)
            return@runBlocking
        }
        val references = mapOf("cs" to CZECH_REFERENCE.normalizedWords(), "en" to ENGLISH_REFERENCE.normalizedWords())
        val parakeet = ModelCatalog.PARAKEET_V3_MODEL_ID
        val config = SpeakConfig(activeModelId = parakeet, routingEnabled = true, livePreview = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to parakeet, "en" to "zipformer-en-streaming"),
            routingFallbackModelId = parakeet)
        val recognition = DictationRecognition(context)
        if (arguments.getString("compareCzechPresetMixedSpeech") == "true") {
            val trim = SpeechGate(paddingMs = 20)
            val opening = trim.trim(czech, rate)
            val ending = trim.trim(english, rate)
            val czechWords = references.getValue("cs")
            val englishWords = references.getValue("en")
            val models = listOf(parakeet, ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                for (gapMs in listOf(0, 1_000)) {
                    // The preceding Czech speech fills the opening language window.
                    val fixture = opening + FloatArray(rate / 2) + opening + FloatArray(gapMs * rate / 1_000) + ending
                    val reference = czechWords + czechWords + englishWords
                    val microphone = recordPublicFixture(context, fixture)
                    val playback = publicFixturePcm16(fixture).normalizedPcm16()
                    for ((source, samples) in listOf("digital" to playback, "microphone" to microphone)) {
                        val bounds = gate.speechRange(samples, rate)
                        val order = if (gapMs == 0) models else models.asReversed()
                        DictationModelFiles(repository::acquireVerified).use { files ->
                            for (id in order) {
                                val routed = config.copy(activeModelId = "zipformer-en-streaming", livePreview = false,
                                    routes = config.routes + ("cs" to id), routingFallbackModelId = null)
                                val selected = recognition.finish(routed, null, false, samples, bounds,
                                    verifyModel = { files.verify(it) }, retireLiveCleanup = {})
                                assertEquals("Czech opening in $source with ${gapMs}ms gap", "cs", selected.choice.language)
                                assertEquals(id, selected.choice.model.id)
                                val words = checkNotNull(selected.result).text.normalizedWords()
                                Log.i(TAG, "preset_mixed_case source=$source gap_ms=$gapMs model=$id ref_words=${reference.size} " +
                                    "edits=${align(reference, words).total} ends_with_english=${words.takeLast(englishWords.size) == englishWords} " +
                                    "text=${words.joinToString(" ")}")
                            }
                        }
                    }
                }
            }
            return@runBlocking
        }
        if (arguments.getString("parakeetV3AcousticJunction") == "true") {
            compareAcousticParakeetJunctions(context, repository, recognition, config, clips, references)
            return@runBlocking
        }
        if (arguments.getString("parakeetV3JunctionSweep") == "true") {
            compareParakeetJunctions(context, repository, recognition, config, clips, references)
            return@runBlocking
        }
        for ((first, second) in listOf("cs" to "en", "en" to "cs", "cs" to "cs", "en" to "en")) {
            val samples = publicFixturePcm16(clips.getValue(first) + FloatArray(rate) + clips.getValue(second)).normalizedPcm16()
            val bounds = gate.speechRange(samples, rate)
            val reference = references.getValue(first) + references.getValue(second)
            repeat(2) { pair ->
                val outputs = mutableMapOf<Boolean, RecognitionResult>()
                for (enabled in if (pair == 0) listOf(false, true) else listOf(true, false)) {
                    val started = SystemClock.elapsedRealtime()
                    val cpu = Process.getElapsedCpuTime()
                    val selection = DictationModelFiles({ repository.acquireVerified(it, reuseRecent = true) }).use { files ->
                        recognition.finish(config.copy(routingFallbackOnLanguageChange = enabled), null, false, samples, bounds,
                            verifyModel = { files.verify(it) }, previewLanguage = first, retireLiveCleanup = {})
                    }
                    val result = checkNotNull(selection.result)
                    outputs[enabled] = result
                    val edits = align(reference, result.text.normalizedWords()).total
                    Log.i(TAG, "parakeet_v3_bilingual first=$first second=$second pair=$pair enabled=$enabled " +
                        "model=${selection.choice.model.id} ref_words=${reference.size} edits=$edits " +
                        "wall_ms=${SystemClock.elapsedRealtime() - started} cpu_ms=${Process.getElapsedCpuTime() - cpu}")
                    if (enabled && first != second) {
                        assertEquals(parakeet, selection.choice.model.id)
                        assertEquals("Both languages in spoken order: $first then $second", reference, result.text.normalizedWords())
                    }
                }
                if (first == second) assertEquals("Preserve same-language output: $first", outputs[false], outputs[true])
            }
        }
    }

    private suspend fun compareParakeetPauseEvidence(context: Context, clips: Map<String, FloatArray>, mode: String) {
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val trim = SpeechGate(paddingMs = 20)
        val caller = coroutineContext
        val spec = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val shortLead = mode == "short-lead"
        val shortLeadCases = mutableListOf<Pair<String, CapturedSpeech>>()
        val corpus = if (mode == "microphone") emptyMap() else {
            loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing"))
                .filter { it.language in clips }
                .groupBy({ it.language }) { case ->
                    val rms = sqrt(case.samples.sumOf { (it * it).toDouble() } / case.samples.size).toFloat()
                    val gain = minOf(0.06f / rms, 0.75f / case.samples.maxOf(::abs))
                    trim.trim(FloatArray(case.samples.size) { case.samples[it] * gain }, rate)
                }
        }
        var scores = ""
        check(VoxLinguaDetector.observeScoresForTest == null)
        VoxLinguaDetector.observeScoresForTest = { labels, values, _ ->
            scores = "en=${values[labels.indexOf("en")]} cs=${values[labels.indexOf("cs")]} best=${values.max()}"
        }
        try {
            DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
                files.verify(spec)
                SpeechLanguageDetector(context, spec).use { detector ->
                    detector.prepareVoxLingua()
                    fun measure(name: String, first: String, last: String, samples: FloatArray, seam: Int) {
                        val bounds = gate.speechRange(samples, rate)
                        val start = bounds.audio.first
                        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                        val pause = gate.languagePauseMidpoint(samples, rate, start + 2 * rate until end - 2 * rate,
                            caller::ensureActive)
                        Log.i(TAG, "parakeet_pause_evidence case=$name first=$first last=$last seam=$seam pause=$pause start=$start")
                        if (pause == null) return
                        fun score(window: String, from: Int, to: Int): Pair<String?, Int> {
                            val audio = samples.copyOfRange(from, to)
                            scores = ""
                            val label = detector.detect(audio)
                            val speechSamples = gate.findSpeechRange(audio, rate)?.routingSamples ?: 0
                            check(scores.isNotEmpty())
                            Log.i(TAG, "parakeet_pause_score case=$name window=$window label=$label $scores " +
                                "speech_samples=$speechSamples")
                            return label to speechSamples
                        }
                        val before = listOf(6, 4, 3, 2).associateWith { seconds ->
                            score("before_$seconds", maxOf(start, pause - seconds * rate), pause)
                        }
                        val after = score("after_6", pause, minOf(end, pause + 6 * rate))
                        if (shortLead && before.getValue(6).first == first && after.first == last &&
                            pause - 3 * rate > start && before.getValue(3).first == last && before.getValue(2).first == last &&
                            before.getValue(3).second in 3 * rate / 2 until 2 * rate && before.getValue(2).second >= 3 * rate / 2) {
                            shortLeadCases += name to CapturedSpeech(samples, bounds)
                        }
                    }
                    suspend fun playAndMeasure(
                        name: String, first: String, last: String, fixture: FloatArray, openingSamples: Int,
                        silenceBeforeChange: Int = 0,
                    ) {
                        val captured = recordPublicFixture(context, fixture)
                        val alignment = alignedAcousticFixtureCut(fixture, openingSamples, captured)
                        if (alignment == null) Log.i(TAG, "parakeet_pause_alignment_failed case=$name")
                        else measure(name, first, last, captured, alignment + silenceBeforeChange / 2)
                    }
                    for ((first, last) in listOf("cs" to "en", "en" to "cs")) {
                        if (shortLead && first != "en") continue
                        val opening = trim.trim(clips.getValue(first), rate)
                        val ending = trim.trim(clips.getValue(last), rate)
                        if (mode == "microphone") {
                            for ((take, gapMs) in listOf(0, 1_000, 0).withIndex()) {
                                val gap = FloatArray(gapMs * rate / 1_000)
                                playAndMeasure("mic_${first}_${last}_${gapMs}_$take", first, last,
                                    opening + gap + ending, opening.size, silenceBeforeChange = gap.size)
                            }
                        } else if (mode == "acoustic-corpus") {
                            val openings = corpus.getValue(first)
                            val endings = corpus.getValue(last)
                            val gap = FloatArray(rate)
                            for (index in listOf(1, 2, 3, 5)) {
                                val head = openings[index]
                                val tail = endings[index]
                                playAndMeasure("acoustic_true_${first}_${last}_$index", first, last,
                                    head + gap + tail, head.size, silenceBeforeChange = gap.size)
                                val earlyEnding = tail.copyOf(minOf(tail.size, 2 * rate))
                                val lateEnding = endings[(index + 1) % endings.size]
                                playAndMeasure("acoustic_late_${first}_${last}_$index", first, last,
                                    head + earlyEnding + gap + lateEnding, head.size)
                            }
                        } else {
                            val openings = corpus.getValue(first)
                            val endings = corpus.getValue(last)
                            val gap = FloatArray(rate)
                            for ((index, pair) in openings.zip(endings).withIndex()) {
                                val (head, tail) = pair
                                val sampleLead = rate / 2
                                val lateEnding = endings[(index + 1) % endings.size]
                                if (!shortLead) {
                                    measure("corpus_true_${first}_${last}_$index", first, last,
                                        publicFixturePcm16(head + gap + tail).normalizedPcm16(), sampleLead + head.size + gap.size / 2)
                                }
                                val transition = FloatArray(if (shortLead) 9 * rate / 10 else 0)
                                for (endingMs in if (shortLead) listOf(1_700, 1_800) else listOf(2_000, 2_400)) {
                                    val earlyEnding = tail.copyOf(minOf(tail.size, endingMs * rate / 1_000))
                                    measure("${mode}_late_${first}_${last}_${index}_$endingMs", first, last,
                                        publicFixturePcm16(head + transition + earlyEnding + gap + lateEnding).normalizedPcm16(),
                                        sampleLead + head.size + transition.size / 2)
                                }
                            }
                        }
                    }
                }
                if (shortLead) {
                    check(shortLeadCases.isNotEmpty()) { "No short speech lead confirmed both language windows" }
                    val parakeet = ModelCatalog.PARAKEET_V3_MODEL_ID
                    val config = SpeakConfig(activeModelId = parakeet, livePreview = true, routingEnabled = true,
                        detectorModelId = spec.id, routes = mapOf("en" to "zipformer-en-streaming", "cs" to parakeet),
                        routingFallbackModelId = parakeet, routingFallbackOnLanguageChange = true)
                    for ((name, speech) in shortLeadCases) {
                        Log.i(TAG, "parakeet_short_lead_route case=$name")
                        val result = DictationRecognition(context).finish(config, null, false, speech.samples, speech.bounds,
                            verifyModel = { files.verify(it) }, previewLanguage = "en", retireLiveCleanup = {})
                        assertEquals(parakeet, result.choice.model.id)
                        check(!result.result?.text.isNullOrBlank()) { "The short lead route returned an empty transcript" }
                    }
                }
            }
        } finally {
            VoxLinguaDetector.observeScoresForTest = null
        }
    }

    private suspend fun compareAcousticParakeetJunctions(
        context: Context,
        repository: ModelRepository,
        recognition: DictationRecognition,
        config: SpeakConfig,
        clips: Map<String, FloatArray>,
        references: Map<String, List<String>>,
    ) {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val rate = AudioCapture.SAMPLE_RATE
        val frame = rate / 100
        val trim = SpeechGate(paddingMs = 20)
        val trimmed = clips.mapValues { (_, clip) -> trim.trim(clip, rate) }
        val gate = SpeechGate()
        val parakeet = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        DictationModelFiles({ repository.acquireVerified(it, reuseRecent = true) }).use { files ->
            files.verify(detector)
            for ((first, second) in listOf("cs" to "en", "en" to "cs")) {
                val opening = trimmed.getValue(first)
                val ending = trimmed.getValue(second)
                val reference = references.getValue(first) + references.getValue(second)
                for (gapMs in listOf(0, 240)) {
                    val gap = FloatArray(gapMs * rate / 1_000)
                    val fixture = opening + gap + ending
                    val playback = publicFixturePcm16(fixture).normalizedPcm16()
                    val padding = (playback.size - fixture.size) / 2
                    val start = padding / frame
                    val firstEnd = (padding + opening.size) / frame
                    val secondStart = (padding + opening.size + gap.size) / frame
                    val end = (padding + fixture.size) / frame
                    val envelope = junctionEnvelope(playback, frame)
                    val firstClause = envelope.copyOfRange(start, firstEnd)
                    val secondClause = envelope.copyOfRange(secondStart, end)
                    val delay = frame * 17
                    val control = junctionEnvelope(FloatArray(delay) + FloatArray(playback.size) { playback[it] * 0.6f }, frame)
                    for ((clause, offset) in listOf(firstClause to start, secondClause to secondStart)) {
                        val matched = bestEnvelopeLag(clause, control, offset)
                        assertEquals(17, matched.lag)
                        check(matched.isDistinct)
                        val silence = bestEnvelopeLag(clause, DoubleArray(control.size), offset)
                        check(!silence.isDistinct)
                    }

                    val captured = recordPublicFixture(context, fixture, quietHoldMs = 250)
                    val capturedEnvelope = junctionEnvelope(captured, frame)
                    val firstMatch = bestEnvelopeLag(firstClause, capturedEnvelope, start)
                    val lastMatch = bestEnvelopeLag(secondClause, capturedEnvelope, secondStart)
                    Log.i(TAG, "parakeet_acoustic_alignment order=$first-$second gap_ms=$gapMs " +
                        "first_lag_ms=${firstMatch.lag * 10} last_lag_ms=${lastMatch.lag * 10} " +
                        "first_correlation=${firstMatch.score} last_correlation=${lastMatch.score} " +
                        "first_alternative=${firstMatch.alternative} last_alternative=${lastMatch.alternative}")
                    check(firstMatch.isDistinct && lastMatch.isDistinct && abs(firstMatch.lag - lastMatch.lag) <= 3) {
                        "The two microphone clauses could not be aligned to the playback"
                    }
                    val seam = (firstMatch.lag + lastMatch.lag) * frame / 2 + padding + opening.size + gap.size / 2
                    val bounds = gate.speechRange(captured, rate)
                    val languageWindows = acousticLanguageWindows(context, detector, captured, bounds.audio)
                    Log.i(TAG, "parakeet_acoustic_language order=$first-$second gap_ms=$gapMs seam_sample=$seam $languageWindows")
                    val routedAt = SystemClock.elapsedRealtime()
                    val routed = try {
                        recognition.finish(config.copy(routingFallbackOnLanguageChange = true), null, false, captured, bounds,
                            verifyModel = { files.verify(it) }, previewLanguage = first, retireLiveCleanup = {})
                    } catch (error: MissingLanguageRouteException) {
                        Log.i(TAG, "parakeet_acoustic_rejected order=$first-$second gap_ms=$gapMs language=${error.detectedLanguage}")
                        null
                    }
                    val routedMs = SystemClock.elapsedRealtime() - routedAt
                    val routedEdits = routed?.result?.let { align(reference, it.text.normalizedWords()).total }
                    files.verify(parakeet)
                    LocalRecognizer(context, parakeet, null).use { engine ->
                        val span = bounds.audio
                        suspend fun decode(split: Int?) = transcribeRoutedAudio(span, split) { part ->
                            engine.transcribe(captured, splitOrukeetAtPauses = true, span = part)
                        }.text.normalizedWords()
                        val wholeEdits = align(reference, decode(null)).total
                        val sweepEdits = listOf(-80, -40, 0, 40, 80).map { offset ->
                            val split = seam + offset * rate / 1_000
                            check(split > span.first && split <= span.last)
                            align(reference, decode(split)).total
                        }
                        Log.i(TAG, "parakeet_acoustic_junction order=$first-$second gap_ms=$gapMs seam_sample=$seam " +
                            "model=${routed?.choice?.model?.id} routed_ms=$routedMs routed_edits=$routedEdits whole_edits=$wholeEdits " +
                            "split_edits=$sweepEdits ref_words=${reference.size}")
                    }
                }
            }
        }
    }

    private fun acousticLanguageWindows(
        context: Context, model: ModelSpec, samples: FloatArray, span: IntRange,
    ): String {
        val rate = AudioCapture.SAMPLE_RATE
        val window = 3 * rate
        check(VoxLinguaDetector.observeScoresForTest == null)
        var odds = Float.NaN
        VoxLinguaDetector.observeScoresForTest = { labels, scores, _ ->
            odds = scores[labels.indexOf("cs")] - scores[labels.indexOf("en")]
        }
        try {
            SpeechLanguageDetector(context, model).use { detector ->
                detector.prepareVoxLingua()
                val started = SystemClock.elapsedRealtime()
                val windows = (span.first..span.last - window + 1 step rate / 2).joinToString(",") { start ->
                    val language = detector.detect(samples.copyOfRange(start, start + window))
                    check(odds.isFinite())
                    "${start + window / 2}:$language:${(odds * 10).roundToInt()}"
                }
                return "windows_ms=${SystemClock.elapsedRealtime() - started} center:label:cs_en_log_odds_x10=$windows"
            }
        } finally {
            VoxLinguaDetector.observeScoresForTest = null
        }
    }

    private suspend fun compareParakeetJunctions(
        context: Context,
        repository: ModelRepository,
        recognition: DictationRecognition,
        config: SpeakConfig,
        clips: Map<String, FloatArray>,
        references: Map<String, List<String>>,
    ) {
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val trim = SpeechGate(paddingMs = 20)
        val trimmed = clips.mapValues { (_, clip) -> trim.trim(clip, rate) }
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val enabled = config.copy(routingFallbackOnLanguageChange = true)
        val modelFiles = DictationModelFiles({ repository.acquireVerified(it, reuseRecent = true) })
        modelFiles.use { files ->
            for ((first, second) in listOf("cs" to "en", "en" to "cs", "cs" to "cs", "en" to "en")) {
                val opening = trimmed.getValue(first)
                val ending = trimmed.getValue(second)
                val reference = references.getValue(first) + references.getValue(second)
                val gaps = if (first == second) listOf(120) else listOf(0, 120, 240, 1_000)
                for (gapMs in gaps) {
                    val gap = FloatArray(gapMs * rate / 1_000)
                    val speech = opening + gap + ending
                    val samples = publicFixturePcm16(speech).normalizedPcm16()
                    val bounds = gate.speechRange(samples, rate)
                    val seam = (samples.size - speech.size) / 2 + opening.size + gap.size / 2
                    val time = SystemClock.elapsedRealtime()
                    var rejectedLanguage: String? = null
                    val selected = try {
                        recognition.finish(enabled, null, false, samples, bounds,
                            verifyModel = { files.verify(it) }, previewLanguage = first, retireLiveCleanup = {})
                    } catch (error: MissingLanguageRouteException) {
                        rejectedLanguage = error.detectedLanguage
                        null
                    }
                    val words = selected?.result?.text?.normalizedWords()
                    val stopMs = SystemClock.elapsedRealtime() - time
                    if (first == second) {
                        val baselineStart = SystemClock.elapsedRealtime()
                        val baseline = recognition.finish(config, null, false, samples, bounds,
                            verifyModel = { files.verify(it) }, previewLanguage = first, retireLiveCleanup = {})
                        val baselineMs = SystemClock.elapsedRealtime() - baselineStart
                        assertEquals(baseline.choice, selected?.choice)
                        assertEquals(baseline.result, selected?.result)
                        Log.i(TAG, "parakeet_v3_junction_control language=$first edits=${align(reference, checkNotNull(words)).total} " +
                            "ref_words=${reference.size} baseline_ms=$baselineMs candidate_ms=$stopMs")
                        continue
                    }
                    files.verify(model)
                    val oracle = LocalRecognizer(context, model, null).use { engine ->
                        transcribeRoutedAudio(bounds.audio, seam) {
                            engine.transcribe(samples, splitOrukeetAtPauses = true, span = it)
                        }.text.normalizedWords()
                    }
                    Log.i(TAG, "parakeet_v3_junction first=$first second=$second gap_ms=$gapMs " +
                        "seam_sample=$seam " +
                        "model=${selected?.choice?.model?.id} rejected_language=$rejectedLanguage " +
                        "edits=${words?.let { align(reference, it).total }} " +
                        "oracle_edits=${align(reference, oracle).total} ref_words=${reference.size} stop_ms=$stopMs")
                }
            }
        }
    }

    private suspend fun compareParakeetV3EndCorpus(context: Context, recognizer: LocalRecognizer, impulse: FloatArray) {
        val directory = File(context.filesDir, "czech-search-corpus")
        assertEquals("Pinned Czech development subset",
            "8d26962dcedebf92127867dfacd80319b9fb5557e0eeb07da675792ea36d972f", sha256(File(directory, "cases.tsv")))
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val caller = coroutineContext
        var trimmed = 0
        for (case in loadCases(directory, mapOf("cs" to 12))) {
            val gain = minOf(10f.pow(10f / 20f), 0.75f / case.samples.maxOf(::abs))
            val clean = FloatArray(case.samples.size) { case.samples[it] * gain }
            val cleanPcm = publicFixturePcm16(clean).normalizedPcm16()
            val noisyPcm = publicFixturePcm16(clean + FloatArray(rate * 13 / 10) + impulse).normalizedPcm16()
            val cleanSpan = gate.speechRange(cleanPcm, rate).audio
            val noisySpan = gate.speechRange(noisyPcm, rate).audio
            val cleanWords = recognizer.transcribe(cleanPcm, splitOrukeetAtPauses = true, span = cleanSpan).text.normalizedWords()
            val baseline = recognizer.transcribe(noisyPcm, splitOrukeetAtPauses = true, span = noisySpan).text.normalizedWords()
            val start = SystemClock.elapsedRealtimeNanos()
            val guardedSpan = parakeetV3DecodeSpan(context.assets, noisyPcm, noisySpan, caller::ensureActive)
            val guardUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
            val guarded = recognizer.transcribe(noisyPcm, splitOrukeetAtPauses = true, span = guardedSpan).text.normalizedWords()
            val last = case.reference.last()
            val baselineEdits = align(case.reference, baseline).total
            val guardEdits = align(case.reference, guarded).total
            Log.i(TAG, "parakeet_v3_end_corpus case=${case.name} ref_words=${case.reference.size} " +
                "clean_edits=${align(case.reference, cleanWords).total} baseline_edits=$baselineEdits " +
                "guard_edits=$guardEdits clean_last=${cleanWords.lastOrNull() == last} " +
                "baseline_last=${baseline.lastOrNull() == last} guard_last=${guarded.lastOrNull() == last} " +
                "removed=${noisySpan.last - guardedSpan.last} matches_clean=${guarded == cleanWords} " +
                "matches_baseline=${guarded == baseline} guard_us=$guardUs")
            assertTrue("No added errors: ${case.name}", guardEdits <= baselineEdits)
            if (baseline.lastOrNull() == last) assertEquals("Preserve the final word: ${case.name}", last, guarded.lastOrNull())
            if (guardedSpan != noisySpan) {
                trimmed++
                assertEquals("Recover the clean transcript: ${case.name}", cleanWords, guarded)
            } else {
                assertEquals("Preserve an untrimmed transcript: ${case.name}", baseline, guarded)
            }
        }
        assertTrue("Exercise a positive trim outside the single-clip probe", trimmed > 0)
    }

    @Test
    fun comparesRecognizersOnCapturedBilingualEndings() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        val digest = arguments.getString("bilingualEndingAcousticSha256")
        assumeTrue("The microphone comparison is opt-in", digest != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "short-full-routing")
        assertEquals(digest, sha256(File(directory, "cases.tsv")))
        val routingOnly = arguments.getString("bilingualEndingRoutingOnly") == "true"
        val decoderStability = arguments.getString("bilingualEndingDecoderStability") == "true"
        require(!decoderStability || !routingOnly && arguments.getString("bilingualEndingAlternates") != "true")
        val digitalOnly = routingOnly && arguments.getString("routedPcmReplay") == "true"
        val czechOnly = routingOnly && arguments.getString("bilingualEndingCzechOnly") == "true"
        val rate = AudioCapture.SAMPLE_RATE
        val longCases = if (decoderStability) {
            val voxPopuli = File(context.filesDir, "voxpopuli-cs-routing")
            assertEquals("Pinned VoxPopuli manifest", "d93df0621804120c52a16b50b03d3217ed00cdac4e9a0238fe388e5dd98efb0e",
                sha256(File(voxPopuli, "cases.tsv")))
            loadCases(voxPopuli, mapOf("cs" to 12))
                .filter { it.samples.size >= 6 * rate }
                .also { assertEquals("Long Czech fixtures", 6, it.size) }
        } else emptyList()
        val cases = loadCases(directory, listOf("cs", "en", "sk", "sl").associateWith { 6 })
            .filter { routingOnly && !czechOnly || it.language == "cs" } + longCases
        val openingWords = ENGLISH_REFERENCE.normalizedWords().let { if (decoderStability) it else it + it }
        val gap = rate * 690 / 1_000
        val opening = if (czechOnly) {
            pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256) + FloatArray(gap)
        } else {
            val quote = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
            if (decoderStability) quote + FloatArray(gap) else quote + FloatArray(rate / 2) + quote + FloatArray(gap)
        }
        val gain = 10f.pow(-3f / 20f)
        val gate = SpeechGate()
        val caller = coroutineContext
        val repository = ModelRepository(context)
        val detectorModel = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val models = buildList {
            add(ModelCatalog.ORUKEET_MODEL_ID)
            add(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
            if (arguments.getString("bilingualEndingAlternates") == "true") {
                add(ModelCatalog.PARAKEET_V3_MODEL_ID)
                add("whisper-small-int8")
            }
        }.map { checkNotNull(ModelCatalog.byId(it)) }
        val englishModelId = "zipformer-en-streaming"
        val routeConfig = SpeakConfig(activeModelId = englishModelId, livePreview = false, routingEnabled = true,
            detectorModelId = detectorModel.id, routes = mapOf("en" to englishModelId, "cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID),
            routingFallbackModelId = models.first().id, routingFallbackOnLanguageChange = true, routingAutomaticFallback = false)
        for (id in routeConfig.routes.values + models.map { it.id } + detectorModel.id) {
            check(repository.isInstalled(checkNotNull(ModelCatalog.byId(id)))) { "Install $id before measuring routing" }
        }
        data class Input(
            val case: BenchmarkCase, val source: String, val speech: CapturedSpeech,
            val ending: Pair<Int, SpeechGate.Bounds>?,
        )

        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.flatMap { case ->
                val playback = opening + FloatArray(case.samples.size) { case.samples[it] * gain }
                val digital = publicFixturePcm16(playback).normalizedPcm16()
                val recordings = buildList {
                    add("digital" to digital)
                    if (!digitalOnly) add("microphone" to recordPublicFixture(context, playback))
                }
                recordings.map { (source, samples) ->
                    val bounds = gate.speechRange(samples, rate)
                    val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                    val estimatedPause = bounds.routingStart + opening.size - gap / 2
                    val search = maxOf(bounds.audio.first, estimatedPause - rate / 2) until minOf(end, estimatedPause + rate / 2)
                    val ending = gate.languagePauseMidpoint(samples, rate, search, caller::ensureActive)?.let { pause ->
                        gate.findSpeechRange(samples, rate, startInclusive = pause, endExclusive = end,
                            checkpoint = caller::ensureActive)?.let { pause to it }
                    }
                    check(routingOnly || ending != null) { "Could not locate the ending for ${case.name} $source" }
                    Input(case, source, CapturedSpeech(samples, bounds), ending)
                }
            }
        }

        DictationModelFiles(repository::acquireVerified).use { files ->
            files.verify(detectorModel)
            SpeechLanguageDetector(context, detectorModel).use { detector ->
                class Selected(val modelId: String) : RuntimeException()
                for ((case, source, speech, ending) in inputs) {
                    fun confirmed(range: IntRange): Boolean = supportsSpeechRetry(context.assets, speech.samples, range,
                        requireValidScore = true, requireSustainedSpeech = true, checkpoint = caller::ensureActive)
                    suspend fun chooseRoute(previewLanguage: String?): Pair<String, List<String>> {
                        val decisions = mutableListOf<String>()
                        val recognition = DictationRecognition(context, confirmTailSpeech = { _, range ->
                            confirmed(range).also { decisions += "vad:${range.first}:${range.last + 1}:$it" }
                        })
                        val route = try {
                            recognition.finish(routeConfig, null, false, speech.samples, speech.bounds,
                                verifyModel = { throw Selected(it.id) }, detectLanguage = { audio ->
                                    detector.detect(audio).also { decisions += "lid:${audio.size}:$it" }
                                }, previewLanguage = previewLanguage, retireLiveCleanup = {})
                            error("The final route did not select a model")
                        } catch (selected: Selected) {
                            selected.modelId
                        } catch (_: MissingLanguageRouteException) {
                            "unassigned"
                        }
                        return route to decisions
                    }
                    val end = minOf(speech.bounds.audio.last + 1, speech.bounds.routingEndLimit,
                        speech.bounds.routingStart + speech.bounds.routingSamples)
                    val openingRange = speech.routingRange(detectorModel)
                    val start = maxOf(openingRange.last + 1, end - 6 * rate)
                    val narrow = if (end - start >= 2 * rate) {
                        gate.findSpeechRange(speech.samples, rate, startInclusive = start, endExclusive = end,
                            checkpoint = caller::ensureActive)
                    } else null
                    val narrowLabel = narrow?.let { detector.detect(it.trim(speech.samples)) }
                    val startNs = SystemClock.elapsedRealtimeNanos()
                    val (route, decisions) = chooseRoute(if (czechOnly) "cs" else "en")
                    val hintEndNs = SystemClock.elapsedRealtimeNanos()
                    val unprepared = if (routingOnly) chooseRoute(null) else null
                    val noHintUs = if (unprepared != null) (SystemClock.elapsedRealtimeNanos() - hintEndNs) / 1_000 else null
                    val (pause, tail) = ending ?: (null to null)
                    val head = pause?.let { maxOf(speech.bounds.audio.first, it - 6 * rate) until it }
                    val headLabel = head?.let { detector.detect(speech.samples.copyOfRange(it.first, it.last + 1)) }
                    Log.i(TAG, "bilingual_ending_gate fixture=${case.name} source=$source head=$headLabel " +
                        "head_speech=${head?.let(::confirmed)} pause_speech=${ending?.let { confirmed(it.first..it.second.audio.last) }} " +
                        "wide=${tail?.let { detector.detect(it.trim(speech.samples)) }} wide_speech=${tail?.let { confirmed(it.audio) }} narrow=$narrowLabel " +
                        "narrow_speech=${narrow?.let { confirmed(it.audio) }} narrow_samples=${narrow?.routingSamples} " +
                        "narrow_eligible=${(narrow?.routingSamples ?: 0) >= 2 * rate} pause=$pause route=$route " +
                        "bounds=${speech.bounds.routingStart}:$end decisions=${decisions.joinToString(",")} " +
                        "route_us=${(hintEndNs - startNs) / 1_000} without_hint=${unprepared?.first} " +
                        "without_hint_decisions=${unprepared?.second?.joinToString(",")} without_hint_us=$noHintUs")
                }
            }
            if (routingOnly) return@use

            val splitOpenings = mutableMapOf<Pair<String, String>, List<String>>()
            for (model in models) {
                files.verify(model)
                val orukeet = model.id == ModelCatalog.ORUKEET_MODEL_ID
                val openStart = SystemClock.elapsedRealtime()
                LocalRecognizer(context, model, "cs".takeIf { model.manualLanguage }).use { recognizer ->
                    Log.i(TAG, "bilingual_ending_model model=${model.id} open_ms=${SystemClock.elapsedRealtime() - openStart}")
                    for ((case, source, speech, ending) in inputs) {
                        val (pause, tail) = checkNotNull(ending)
                        suspend fun score(
                            variant: String, whole: Boolean = false, span: IntRange? = null, decode: suspend () -> List<String>,
                        ) {
                            val started = SystemClock.elapsedRealtimeNanos()
                            val cpuStart = android.os.Process.getElapsedCpuTime()
                            val words = decode()
                            val cpuMs = android.os.Process.getElapsedCpuTime() - cpuStart
                            val elapsedUs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
                            val reference = if (whole) openingWords + case.reference else case.reference
                            val edits = align(reference, words)
                            val detail = if (decoderStability) " span=$span text=${words.joinToString(" ")}" else ""
                            Log.i(TAG, "bilingual_ending_decode fixture=${case.name} source=$source model=${model.id} " +
                                "variant=$variant errors=${edits.total} words=${reference.size} emitted=${words.size} " +
                                "correct=${reference.size - edits.substitutions - edits.deletions} " +
                                "opening_exact=${whole && words.take(openingWords.size) == openingWords} " +
                                "last_exact=${words.lastOrNull() == reference.last()} decode_us=$elapsedUs cpu_ms=$cpuMs$detail")
                        }
                        suspend fun decode(samples: FloatArray, span: IntRange): List<String> =
                            recognizer.transcribe(samples, splitOrukeetAtPauses = !decoderStability, span = span).text.normalizedWords()

                        val range = pause..tail.audio.last
                        val key = case.name to source
                        score("paused", span = range) { decode(speech.samples, range) }
                        score("gated", span = tail.audio) { decode(speech.samples, tail.audio) }
                        if (decoderStability) continue
                        if (orukeet) {
                            val span = orukeetDecodeSpan(speech)
                            score("whole", whole = true) { decode(speech.samples, span) }
                            score("split", whole = true) {
                                val first = decode(speech.samples, span.first until pause)
                                splitOpenings[key] = first
                                first + decode(speech.samples, pause..span.last)
                            }
                            val samples = speech.samples.copyOfRange(range.first, range.last + 1)
                            val boost = minOf(2f, 0.95f / samples.maxOf(::abs))
                            for (i in samples.indices) samples[i] *= boost
                            score("boosted") { decode(samples, samples.indices) }
                        } else {
                            score("splice", whole = true) {
                                splitOpenings.getValue(key) + decode(speech.samples, pause..speech.bounds.audio.last)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun comparesCzechEndingsWithLessPrecedingContext() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("czechEndingContext") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "czech-search-corpus")
        assertEquals("Pinned Czech development subset",
            "8d26962dcedebf92127867dfacd80319b9fb5557e0eeb07da675792ea36d972f", sha256(File(directory, "cases.tsv")))
        val cases = loadCases(directory, mapOf("cs" to 12))
        val control = BenchmarkCase("cs", "control-start", CZECH_REFERENCE.normalizedWords(),
            pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256))
        val repository = ModelRepository(context)
        val models = listOf(ModelCatalog.ORUKEET_MODEL_ID, "parakeet-tdt-v3-int8").map { id ->
            checkNotNull(ModelCatalog.byId(id)).also { check(repository.isInstalled(it)) { "Install $id first" } }
        }
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        data class Input(val case: BenchmarkCase, val source: String, val pcm: FloatArray, val span: IntRange?)
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            (listOf(control) + cases + control.copy(name = "control-end")).flatMap { case ->
                val gain = minOf(10f.pow(10f / 20f), 0.75f / case.samples.maxOf(::abs))
                val playback = FloatArray(case.samples.size) { case.samples[it] * gain }
                val digital = publicFixturePcm16(playback).normalizedPcm16()
                val recorded = recordPublicFixture(context, playback)
                listOf("digital" to digital, "microphone" to recorded).map { (source, pcm) ->
                    val bounds = gate.findSpeechRange(pcm, rate) ?: recoverQuietSpeech(context, pcm)
                    val span = bounds?.let { orukeetDecodeSpan(CapturedSpeech(pcm, it)) }
                    Input(case, source, pcm, span)
                }
            }
        }
        for (model in models) {
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, null).use { recognizer ->
                    for ((case, source, pcm, span) in inputs) {
                        if (span == null) {
                            Log.i(TAG, "czech_ending_context fixture=${case.name} source=$source model=${model.id} gate=rejected")
                            continue
                        }
                        val baselineStart = SystemClock.elapsedRealtimeNanos()
                        val baseline = recognizer.transcribe(pcm, splitOrukeetAtPauses = true, span = span).text.normalizedWords()
                        val baselineUs = (SystemClock.elapsedRealtimeNanos() - baselineStart) / 1_000
                        val sampleCount = span.last - span.first + 1
                        val compared = sampleCount > 4 * rate && baseline.size >= 2
                        val retryStart = SystemClock.elapsedRealtimeNanos()
                        val (shortTail, longTail) = if (compared) {
                            listOf(2, 4).map { seconds ->
                                val tail = (span.last + 1 - seconds * rate)..span.last
                                recognizer.transcribe(pcm, splitOrukeetAtPauses = true, span = tail)
                                    .text.normalizedWords().takeLast(2)
                            }
                        } else listOf(emptyList(), emptyList())
                        val retryUs = (SystemClock.elapsedRealtimeNanos() - retryStart) / 1_000
                        val last = case.reference.last()
                        val candidate = if (shortTail.size == 2 && shortTail == longTail && shortTail.first() == baseline[baseline.lastIndex - 1]) {
                            baseline.dropLast(1) + shortTail.last()
                        } else baseline
                        Log.i(TAG, "czech_ending_context fixture=${case.name} source=$source model=${model.id} " +
                            "words=${case.reference.size} samples=$sampleCount " +
                            "full_edits=${align(case.reference, baseline).total} candidate_edits=${align(case.reference, candidate).total} " +
                            "full_last=${baseline.lastOrNull() == last} candidate_last=${candidate.lastOrNull() == last} " +
                            "short_last=${shortTail.lastOrNull() == last} long_last=${longTail.lastOrNull() == last} " +
                            "changed=${candidate != baseline} compared=$compared " +
                            "baseline_us=$baselineUs retry_us=$retryUs")
                    }
                }
            }
        }
    }

    @Test
    fun comparesCzechRoutingOnVoxPopuliCaptures() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        val manifestHash = arguments.getString("voxPopuliAcousticSha256")
        assumeTrue("VoxPopuli microphone comparison is opt-in", manifestHash != null)
        val productionFinish = arguments.getString("voxPopuliProductionFinish") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "voxpopuli-cs-routing")
        assertEquals("Pinned VoxPopuli manifest", manifestHash, sha256(File(directory, "cases.tsv")))
        val cases = loadCases(directory, mapOf("cs" to 12)) + if (productionFinish) {
            listOf(BenchmarkCase("en", "english-control", ENGLISH_REFERENCE.normalizedWords(),
                pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)))
        } else emptyList()
        val repository = ModelRepository(context)
        val recognition = DictationRecognition(context)
        val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val czechModels = listOf(ModelCatalog.ORUKEET_MODEL_ID, ModelCatalog.PARAKEET_V3_MODEL_ID) +
            listOfNotNull(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID.takeIf { productionFinish })
        val englishId = "zipformer-en-streaming"
        for (id in czechModels + englishId + detector.id) {
            assertTrue("Install $id in the model library", repository.isInstalled(checkNotNull(ModelCatalog.byId(id))))
        }
        val config = SpeakConfig(
            activeModelId = englishId, language = "en", routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("cs" to czechModels[0], "en" to englishId), livePreview = false,
        )
        data class Input(val case: BenchmarkCase, val source: String, val speech: CapturedSpeech?)
        val gate = SpeechGate()
        suspend fun prepare(case: BenchmarkCase, source: String, pcm: FloatArray): Input {
            val ordinary = gate.findCapturedSpeechRange(pcm)
            val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
            val admission = when {
                ordinary != null -> "ordinary"
                bounds != null -> "quiet"
                else -> "rejected"
            }
            Log.i(TAG, "vox_acoustic_input fixture=${case.name} source=$source gate=$admission")
            return Input(case, source, bounds?.let { CapturedSpeech(pcm, it) })
        }
        Log.i(TAG, "vox_acoustic_start manifest=$manifestHash cases=${cases.size}")
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.flatMap { case ->
                val peak = case.samples.maxOf(::abs)
                check(peak > 0f)
                val gain = minOf(10f.pow(10f / 20f), 0.75f / peak)
                val playback = FloatArray(case.samples.size) { case.samples[it] * gain }
                val recorded = recordPublicFixture(context, playback)
                val digital = if (productionFinish) publicFixturePcm16(playback).normalizedPcm16() else playback
                listOf(prepare(case, "digital", digital), prepare(case, "microphone", recorded))
            }
        }

        if (productionFinish) {
            var measured = 0
            for ((index, input) in inputs.withIndex()) {
                val (case, source, speech) = input
                // Rotate the model order so verification and native opens do not favor a fixed position.
                val start = index % czechModels.size
                for (id in czechModels.drop(start) + czechModels.take(start)) {
                    val routed = config.copy(routes = config.routes + ("cs" to id))
                    val wallStart = SystemClock.elapsedRealtime()
                    val cpuStart = Process.getElapsedCpuTime()
                    var refusal: String? = null
                    val result = speech?.let { captured ->
                        DictationModelFiles({ model -> repository.acquireVerified(model, reuseRecent = false) }).use { files ->
                            try {
                                recognition.finish(routed, preview = null, overflow = false, captured.samples, captured.bounds,
                                    verifyModel = files::verify, retireLiveCleanup = { error("Text cleanup is disabled") })
                            } catch (error: MissingLanguageRouteException) {
                                check(error.configuredModelId == null)
                                refusal = error.detectedLanguage ?: "unassigned"
                                null
                            }
                        }
                    }
                    val wallMs = SystemClock.elapsedRealtime() - wallStart
                    val cpuMs = Process.getElapsedCpuTime() - cpuStart
                    val choice = result?.choice
                    val words = result?.let { checkNotNull(it.result).text }.orEmpty().normalizedWords()
                    if (choice?.language == case.language) assertEquals(routed.routes.getValue(case.language), choice.model.id)
                    val status = when {
                        speech == null -> "no_speech"
                        refusal != null -> "refused"
                        choice?.language != case.language -> "wrong_language"
                        words.isEmpty() -> "empty"
                        else -> "recognized"
                    }
                    Log.i(TAG, "vox_finish_case fixture=${case.name} source=$source configured_cs=$id expected=${case.language} " +
                        "model=${choice?.model?.id} language=${choice?.language ?: refusal} status=$status " +
                        "ref_words=${case.reference.size} edits=${align(case.reference, words).total} " +
                        "first=${words.firstOrNull() == case.reference.first()} last=${words.lastOrNull() == case.reference.last()} " +
                        "wall_ms=$wallMs cpu_ms=$cpuMs")
                    if (case.language == "en") {
                        assertEquals("English control route on $source", englishId, choice?.model?.id)
                        assertEquals("English control transcript on $source", case.reference, words)
                    }
                    measured++
                }
            }
            assertEquals(78, measured)
            return@runBlocking
        }

        val decisions = checkNotNull(repository.acquireVerified(detector)).use {
            SpeechLanguageDetector(context, detector).use { engine ->
                inputs.map { input ->
                    val label = input.speech?.let { speech ->
                        val span = speech.routingRange(detector)
                        engine.detect(speech.samples.copyOfRange(span.first, span.last + 1))
                    }
                    val route = if (input.speech == null) null else try {
                        recognition.selectModel(config, label).language
                    } catch (_: MissingLanguageRouteException) {
                        null
                    }
                    Log.i(TAG, "vox_acoustic_route fixture=${input.case.name} source=${input.source} " +
                        "label=$label route=$route")
                    input to label
                }
            }
        }
        for (id in czechModels) {
            val routed = config.copy(routes = config.routes + ("cs" to id))
            val model = checkNotNull(ModelCatalog.byId(id))
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, null).use { recognizer ->
                    for ((input, label) in decisions) {
                        val (case, source, speech) = input
                        if (speech == null || label != "cs") continue
                        assertEquals(id, recognition.selectModel(routed, label).model.id)
                        val cpuStarted = Process.getElapsedCpuTime()
                        val started = SystemClock.elapsedRealtimeNanos()
                        val result = recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = speech.bounds.audio)
                        val wallMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                        val cpuMs = Process.getElapsedCpuTime() - cpuStarted
                        val words = result.text.normalizedWords()
                        Log.i(TAG, "vox_acoustic_decode fixture=${case.name} source=$source model=$id " +
                            "ref_words=${case.reference.size} edits=${align(case.reference, words).total} " +
                            "last_word_matches=${words.lastOrNull() == case.reference.last()} " +
                            "decode_ms=${format(wallMs)} cpu_ms=$cpuMs")
                    }
                }
            }
        }
    }

    @Test
    fun comparesFinalRoutesOnTheSameMicrophoneCaptures() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("pairedFinalRoutes") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val recognition = DictationRecognition(context)
        val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val zipformer = "zipformer-en-streaming"
        val routes = mapOf("cs" to orukeet, "en" to zipformer)
        val alternatives = mapOf("cs" to "parakeet-tdt-v3-int8", "en" to "parakeet-tdt-v2-int8")
        val strict = SpeakConfig(activeModelId = zipformer, language = "en", routingEnabled = true,
            detectorModelId = detector.id, routes = routes, livePreview = false)
        val fallback = strict.copy(routingAutomaticFallback = true, routingFallbackModelId = orukeet)
        val shortCorpus = args.getString("pairedFinalShortCorpus") == "true"
        val englishModels = args.getString("benchmarkModels")?.split(',')?.also { ids ->
            require(shortCorpus && ids.distinct().size == ids.size && ids.all { id ->
                ModelCatalog.byId(id)?.let { it.role == ModelRole.ASR && "en" in it.languages } == true
            }) { "Set benchmarkModels to distinct English recognizers with pairedFinalShortCorpus" }
        }
        val cases = if (shortCorpus) {
            loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing")).filter {
                if (englishModels == null) it.language in routes else it.language == "en"
            }
        } else {
            val selected = setOf("cs-4844243567685415206.wav", "cs-10536307417697686214.wav",
                "cs-9505050723297396822.wav", "cs-17255481229945333283.wav",
                "en-6351367445025505944.wav", "en-13070914954918539330.wav", "en-16702780028313283623.wav")
            loadPinnedBilingualCases(File(context.filesDir, "asr-benchmark")).filter { it.name in selected }.also { inputs ->
                assertEquals(selected, inputs.map { it.name }.toSet())
            }
        }
        for (id in englishModels ?: (routes.values + alternatives.values + detector.id).distinct()) {
            assertTrue("Install $id in the model library", repository.isInstalled(checkNotNull(ModelCatalog.byId(id))))
        }

        val captures = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.map { case ->
                val peak = case.samples.maxOf(::abs)
                check(peak > 0f)
                val gain = minOf(10f.pow(10f / 20f), 0.75f / peak)
                val playback = FloatArray(case.samples.size) { case.samples[it] * gain }
                Triple(case, publicFixturePcm16(playback).normalizedPcm16(), recordPublicFixture(context, playback))
            }
        }

        val gate = SpeechGate()
        DictationModelFiles(repository::acquireVerified).use { files ->
            for ((case, digital, microphone) in captures) {
                val expected = routes.getValue(case.language)
                val alternate = alternatives.getValue(case.language)
                for ((source, pcm) in listOf("digital" to digital, "microphone" to microphone)) {
                    val ordinary = gate.findCapturedSpeechRange(pcm)
                    val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
                    if (bounds == null && shortCorpus) {
                        Log.i(TAG, "paired_final_no_speech fixture=${case.name} source=$source " +
                            "ref_words=${case.reference.size} samples=${pcm.size} peak=${pcm.maxOfOrNull(::abs)}")
                        continue
                    }
                    checkNotNull(bounds) { "The speech gate refused ${case.name} $source" }
                    val phase = if (ordinary != null) "ordinary" else "quiet"
                    Log.i(TAG, "paired_final_input fixture=${case.name} source=$source gate=$phase " +
                        "samples=${pcm.size} span=${bounds.audio.first}..${bounds.audio.last}")
                    fun direct(id: String): SpeakConfig {
                        val model = checkNotNull(ModelCatalog.byId(id))
                        return SpeakConfig(activeModelId = id, language = case.language.takeIf { model.manualLanguage })
                    }
                    val modes = englishModels?.map { it to direct(it) } ?: listOf("strict" to strict, "fallback" to fallback,
                        "direct" to direct(expected), "alternate" to direct(alternate))
                    for ((mode, settings) in modes) {
                        val fields = "fixture=${case.name} source=$source mode=$mode"
                        Log.i(TAG, "paired_final_start $fields")
                        val started = SystemClock.elapsedRealtime()
                        val initialCpu = Process.getElapsedCpuTime()
                        val result = try {
                            recognition.finish(settings, preview = null, overflow = false, pcm, bounds,
                                verifyModel = files::verify,
                                retireLiveCleanup = { error("Text cleanup is disabled for this test") },
                            )
                        } catch (error: MissingLanguageRouteException) {
                            check(mode == "strict" && error.configuredModelId == null)
                            Log.i(TAG, "paired_final_refused $fields label=${error.detectedLanguage}")
                            null
                        }
                        val words = result?.let { checkNotNull(it.result).text }.orEmpty().normalizedWords()
                        val edits = align(case.reference, words).total
                        Log.i(TAG, "paired_final_case $fields " +
                            "model=${result?.choice?.model?.id} language=${result?.choice?.language} " +
                            "ref_words=${case.reference.size} words=${words.size} edits=$edits " +
                            "wall_ms=${SystemClock.elapsedRealtime() - started} cpu_ms=${Process.getElapsedCpuTime() - initialCpu} " +
                            "text=${words.joinToString(" ")}")
                    }
                }
            }
        }
    }

    @Test
    fun diagnosesMissingFinalTextOnPairedMicrophoneInput() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pairedMicrophoneFinal") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(AudioManager::class.java)
        check(!manager.isStreamMute(AudioManager.STREAM_MUSIC) && manager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0)
        val (english, czech) = loadPinnedShortBilingualPairs(File(context.filesDir, "short-full-routing")).first()
        val gap = FloatArray(AudioCapture.SAMPLE_RATE)
        val inputs = listOf(
            Triple("en", english.samples, english.reference),
            Triple("cs", czech.samples, czech.reference),
            Triple("en_cs", english.samples + czech.samples, english.reference + czech.reference),
            Triple("cs_en", czech.samples + gap + english.samples, czech.reference + english.reference),
        )
        val captures = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            inputs.map { (_, playback, _) -> recordPublicFixture(context, playback) }
        }
        val zipformer = "zipformer-en-streaming"
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val routing = SpeakConfig(activeModelId = zipformer, language = "en", livePreview = true,
            routingEnabled = true, detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
            routes = mapOf("en" to zipformer, "cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID),
            routingAutomaticFallback = false, routingFallbackModelId = orukeet, routingFallbackOnLanguageChange = true)
        val direct = routing.copy(activeModelId = orukeet, language = null, routingEnabled = false)
        val recognition = DictationRecognition(context)
        val repository = ModelRepository(context)
        val gate = SpeechGate()
        DictationModelFiles({ repository.acquireVerified(it, invalidateOnMismatch = false) }).use { files ->
            for ((index, input) in inputs.withIndex()) {
                val (name, playback, reference) = input
                val digital = publicFixturePcm16(playback).normalizedPcm16()
                for ((source, pcm) in listOf("digital" to digital, "microphone" to captures[index])) {
                    val fields = "case=$name source=$source samples=${pcm.size} ref_words=${reference.size}"
                    val ordinary = gate.findCapturedSpeechRange(pcm)
                    val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
                    if (bounds == null) {
                        Log.i(TAG, "paired_microphone_input $fields gate=rejected peak=${pcm.maxOfOrNull(::abs)}")
                        continue
                    }
                    Log.i(TAG, "paired_microphone_input $fields gate=${if (ordinary != null) "ordinary" else "quiet"} " +
                        "span=${bounds.audio} peak=${pcm.maxOfOrNull(::abs)}")
                    for ((mode, settings) in listOf("routed" to routing, "direct" to direct)) {
                        try {
                            val result = recognition.finish(settings, preview = null, overflow = false, pcm.copyOf(),
                                bounds, verifyModel = { files.verify(it) }, retireLiveCleanup = {})
                            val words = checkNotNull(result.result).text.normalizedWords()
                            Log.i(TAG, "paired_microphone_final $fields mode=$mode model=${result.choice.model.id} " +
                                "language=${result.choice.language} edits=${align(reference, words).total} " +
                                "words=${words.size} text=${words.joinToString(" ")}")
                        } catch (error: MissingLanguageRouteException) {
                            check(mode == "routed" && error.configuredModelId == null)
                            Log.i(TAG, "paired_microphone_final $fields mode=$mode refused=${error.detectedLanguage}")
                        }
                    }
                }
            }
        }
        Log.i(TAG, "paired_microphone_done clips=${inputs.size}")
    }

    @Test
    fun comparesOrukeetGainOnIdenticalMicrophoneSamples() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetMicrophoneGain") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "asr-benchmark")
        val manifestHash = sha256(File(directory, "cases.tsv"))
        assertEquals("Pinned Czech and English benchmark",
            "8aa48e7c884c7c95da94d43c054b0e462a621498c3a4837fdf745157ea8dcca2", manifestHash)
        val cases = loadCases(directory, mapOf("cs" to 12, "en" to 12))
        val gate = SpeechGate()
        val maxPlaybackGain = 10f.pow(10f / 20f)
        Log.i(TAG, "orukeet_microphone_gain_start manifest=$manifestHash cases=${cases.size}")
        val captures = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.map { case ->
                val peak = case.samples.maxOf(::abs)
                check(peak > 0f)
                val playbackGain = minOf(maxPlaybackGain, 0.75f / peak)
                val pcm = recordPublicFixture(context, FloatArray(case.samples.size) { case.samples[it] * playbackGain })
                val ordinary = gate.findSpeechRange(pcm, AudioCapture.SAMPLE_RATE)
                val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
                val admission = when {
                    ordinary != null -> "ordinary"
                    bounds != null -> "quiet"
                    else -> "rejected"
                }
                Log.i(TAG, "orukeet_microphone_gain_capture fixture=${case.name} gate=$admission samples=${pcm.size}")
                bounds?.let { CapturedSpeech(pcm, it) } to admission
            }
        }
        for (language in listOf("cs", "en")) {
            assertTrue("At least one $language capture must contain speech",
                cases.indices.any { cases[it].language == language && captures[it].first != null })
        }
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val rows = mutableListOf<String>()
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for ((index, case) in cases.withIndex()) {
                    val (speech, admission) = captures[index]
                    val peak = speech?.let { it.bounds.audio.maxOf { sample -> abs(it.samples[sample]) } }
                    val raised = peak?.let { (0.98f / it).coerceIn(1f, 2f) } ?: 1f
                    val levels = listOf("original" to 1f, "half" to 0.5f, "raised" to raised)
                    for (offset in levels.indices) {
                        val (level, gain) = levels[(index + offset) % levels.size]
                        var decodeMs = 0.0
                        var cpuMs = 0L
                        val words = if (speech == null) emptyList() else {
                            val (pcm, bounds) = speech
                            val input = if (gain == 1f) pcm else pcm.copyOf().apply {
                                for (sample in bounds.audio) this[sample] *= gain
                            }
                            val cpuStarted = Process.getElapsedCpuTime()
                            val started = SystemClock.elapsedRealtimeNanos()
                            val result = recognizer.transcribe(input, splitOrukeetAtPauses = true, span = bounds.audio)
                            decodeMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                            cpuMs = Process.getElapsedCpuTime() - cpuStarted
                            result.text.normalizedWords()
                        }
                        val row = "orukeet_microphone_gain fixture=${case.name} language=${case.language} " +
                            "gate=$admission level=$level gain=${gain.takeIf { speech != null }} peak=$peak ref_words=${case.reference.size} " +
                            "edits=${align(case.reference, words).total} ending=${words.lastOrNull() == case.reference.last()} " +
                            "decode_ms=${format(decodeMs)} cpu_ms=$cpuMs"
                        rows += row
                        Log.i(TAG, row)
                    }
                }
            }
        }
        File(context.cacheDir, "orukeet-microphone-gain.txt").writeText(rows.joinToString("\n", postfix = "\n"))
    }

    @Test
    fun comparesOrukeetSearchAndTailOnIdenticalMicrophoneCaptures() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetAcousticSearch") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "asr-benchmark")
        val corpus = loadPinnedBilingualCases(directory)
        val czech = BenchmarkCase("cs", "control-cs", CZECH_REFERENCE.normalizedWords(),
            pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256))
        val english = BenchmarkCase("en", "control-en",
            "ask not what your country can do for you ask what you can do for your country".normalizedWords(),
            pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256))
        val alternating = corpus.take(12).zip(corpus.drop(12)).flatMap { (cs, en) -> listOf(cs, en) }
        val cases = listOf(czech.copy(name = "control-cs-start")) + alternating.take(12) +
            listOf(czech.copy(name = "control-cs-middle"), english) + alternating.drop(12) +
            czech.copy(name = "control-cs-end")
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val playbackGainLimit = 10f.pow(10f / 20f)
        Log.i(TAG, "orukeet_acoustic_search_start manifest=$PINNED_BILINGUAL_CASES_SHA256 captures=${cases.size}")
        val captures = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.map { case ->
                val peak = case.samples.maxOf(::abs)
                check(peak > 0f)
                val gain = minOf(playbackGainLimit, 0.75f / peak)
                val pcm = recordPublicFixture(context, FloatArray(case.samples.size) { case.samples[it] * gain }, quietHoldMs = 600)
                val ordinary = gate.findSpeechRange(pcm, rate)
                val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
                val admission = if (ordinary != null) "ordinary" else if (bounds != null) "quiet" else "rejected"
                Log.i(TAG, "orukeet_acoustic_search_capture fixture=${case.name} language=${case.language} gate=$admission")
                bounds?.let { CapturedSpeech(pcm, it) }
            }
        }
        assertTrue("Czech controls at the start and end must both contain detectable speech",
            captures.first() != null && captures.last() != null)
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val threads = minOf(2, Runtime.getRuntime().availableProcessors())
        checkNotNull(repository.acquireVerified(model)).use {
            for ((block, indices) in cases.indices.chunked(cases.size / 2).withIndex()) {
                val modes = if (block == 0) listOf(false, true) else listOf(true, false)
                for (beam in modes) {
                    LocalRecognizer(context, model, null, threads, nemoBeamSearchForTest = beam).use { recognizer ->
                        for (index in indices) {
                            val case = cases[index]
                            val capture = captures[index]
                            val span = capture?.bounds?.audio
                            val extra = if (span == null) 0 else minOf(rate / 2, capture.samples.lastIndex - span.last)
                            val ends = if (index / 2 % 2 == 0) listOf(false, true) else listOf(true, false)
                            for (keepTail in ends) {
                                var elapsed = 0.0
                                var cpu = 0L
                                val words = if (capture == null || span == null) emptyList() else {
                                    val decodeSpan = if (keepTail) span.first..span.last + extra else span
                                    val startCpu = Process.getElapsedCpuTime()
                                    val start = SystemClock.elapsedRealtimeNanos()
                                    val result = recognizer.transcribe(capture.samples, splitOrukeetAtPauses = true, span = decodeSpan)
                                    elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                                    cpu = Process.getElapsedCpuTime() - startCpu
                                    result.text.normalizedWords()
                                }
                                Log.i(TAG, "orukeet_acoustic_search fixture=${case.name} language=${case.language} beam=$beam " +
                                    "keep_tail=$keepTail available_tail_samples=$extra ref_words=${case.reference.size} " +
                                    "edits=${align(case.reference, words).total} ending=${words.lastOrNull() == case.reference.last()} " +
                                    "decode_ms=${format(elapsed)} cpu_ms=$cpu")
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun comparesOrukeetOnsetOnPinnedCases() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetOnsetSweep") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "orukeet-onset-corpus")
        val manifestHash = sha256(File(directory, "cases.tsv"))
        assertEquals("Pinned onset benchmark",
            "b6bc0841a4cc7cfa1ec13922a616d32239c6695a2f89b66ec2c57743d5510f68", manifestHash)
        val cases = loadCases(directory, mapOf("cs" to 12, "en" to 12))
        val rate = AudioCapture.SAMPLE_RATE
        val leadingMillis = listOf(0, 20, 80)
        val gate = SpeechGate()
        val playbackGainLimit = 10f.pow(10f / 20f)
        Log.i(TAG, "orukeet_onset_start manifest=$manifestHash cases=${cases.size}")
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.map { case ->
                val peak = case.samples.maxOf(::abs)
                check(peak > 0f)
                val gain = minOf(playbackGainLimit, 0.75f / peak)
                val digital = FloatArray(case.samples.size) { case.samples[it] * gain }
                val captured = recordPublicFixture(context, digital)
                Log.i(TAG, "orukeet_onset_capture fixture=${case.name} samples=${captured.size}")
                listOf("digital" to digital, "microphone" to captured)
            }
        }
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for ((index, case) in cases.withIndex()) {
                    for ((source, pcm) in inputs[index]) {
                        val ordinary = gate.findSpeechRange(pcm, rate)
                        val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
                        val gateName = when {
                            ordinary != null -> "ordinary"
                            bounds != null -> "quiet"
                            else -> "rejected"
                        }
                        for (offset in leadingMillis.indices) {
                            val lead = leadingMillis[(index + offset) % leadingMillis.size]
                            val span = bounds?.audio?.let { (it.first - rate * lead / 1_000).coerceAtLeast(0)..it.last }
                            val cpuStarted = Process.getElapsedCpuTime()
                            val started = SystemClock.elapsedRealtimeNanos()
                            val result = span?.let { recognizer.transcribe(pcm, splitOrukeetAtPauses = true, span = it) }
                            val decodeMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                            val cpuMs = Process.getElapsedCpuTime() - cpuStarted
                            val words = result?.text?.normalizedWords().orEmpty()
                            val edits = align(case.reference, words)
                            Log.i(TAG, "orukeet_onset_case fixture=${case.name} source=$source language=${case.language} " +
                                "gate=$gateName lead_ms=$lead first=${span?.first} end=${span?.let { it.last + 1 }} " +
                                "ref_words=${case.reference.size} edits=${edits.total} " +
                                "first_word_matches=${words.firstOrNull() == case.reference.first()} " +
                                "last_word_matches=${words.lastOrNull() == case.reference.last()} " +
                                "decode_ms=${format(decodeMs)} cpu_ms=$cpuMs")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun comparesOrukeetEndpointPaddingOnPinnedCases() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetEndpointPadding") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "asr-benchmark")
        val cases = loadCases(directory, mapOf("cs" to 12, "en" to 12))
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val repository = ModelRepository(context)
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        Log.i(TAG, "orukeet_padding_corpus manifest=${sha256(File(directory, "cases.tsv"))} cases=${cases.size}")
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for ((index, case) in cases.withIndex()) {
                    val speech = gate.trim(case.samples, rate)
                    val candidates = listOf("gated" to speech, "pad_80" to speech.copyOf(speech.size + rate * 80 / 1_000))
                    for ((mode, samples) in if (index % 2 == 0) candidates else candidates.asReversed()) {
                        val started = SystemClock.elapsedRealtime()
                        val words = recognizer.transcribe(samples).text.normalizedWords()
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val edits = align(case.reference, words).total
                        Log.i(TAG, "orukeet_padding_case fixture=${case.name} mode=$mode " +
                            "ref_words=${case.reference.size} edits=$edits ending=${words.lastOrNull() == case.reference.last()} " +
                            "decode_ms=$elapsed")
                    }
                }
            }
        }
    }

    @Test
    fun comparesOrukeetWithSpeechBeforeTheTrim() = runBlocking<Unit>(Dispatchers.Default) {
        val options = InstrumentationRegistry.getArguments()
        val mode = options.getString("orukeetOnsetGuard")
        assumeTrue(mode == "cue" || mode == "corpus")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cases = if (mode == "cue") {
            val name = "correction-cs.wav"
            listOf(BenchmarkCase("cs", name,
                "Faktura je zaplacená. Schůzka bude v úterý. Oprava diktátu. Schůzka bude ve čtvrtek.".normalizedWords(),
                pinnedFixture(context, name, "220a62b3f744e5d54b80c8f4f0768eb9915114bb6c40346588c1eba4eaccb94f")))
        } else {
            val directory = File(context.filesDir, "orukeet-onset-corpus")
            assertEquals("b6bc0841a4cc7cfa1ec13922a616d32239c6695a2f89b66ec2c57743d5510f68",
                sha256(File(directory, "cases.tsv")))
            loadCases(directory, mapOf("cs" to 12, "en" to 12))
        }
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.flatMap { case ->
                val playback = if (mode == "cue") case.samples else {
                    val gain = minOf(10f.pow(10f / 20f), 0.75f / case.samples.maxOf(::abs))
                    FloatArray(case.samples.size) { case.samples[it] * gain }
                }
                val count = if (mode == "cue") 3 else 1
                listOf(Triple(case, "digital", publicFixturePcm16(playback).normalizedPcm16())) +
                    List(count) { index ->
                        val samples = recordPublicFixture(context, playback)
                        Log.i(TAG, "orukeet_onset_guard_capture fixture=${case.name} take=${index + 1} samples=${samples.size}")
                        Triple(case, "mic_${index + 1}", samples)
                    }
            }
        }
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val repository = ModelRepository(context)
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                inputs.forEachIndexed { index, (case, source, samples) ->
                    val ordinary = gate.findSpeechRange(samples, rate)
                    val bounds = checkNotNull(ordinary ?: recoverQuietSpeech(context, samples)) {
                        "No detected speech in ${case.name} $source"
                    }
                    val span = bounds.audio
                    val retained = orukeetDecodeSpan(CapturedSpeech(samples, bounds))
                    val ranges = listOf("current" to span, "guard" to retained) +
                        if (retained != span) listOf("zero_prefix" to retained) else emptyList()
                    val order = if (index % 2 == 0) ranges else ranges.asReversed()
                    for ((variant, range) in order) {
                        val input = if (variant == "zero_prefix") samples.copyOf().apply {
                            fill(0f, range.first, span.first)
                        } else samples
                        val cpu = Process.getElapsedCpuTime()
                        val start = SystemClock.elapsedRealtimeNanos()
                        val words = recognizer.transcribe(input, splitOrukeetAtPauses = true, span = range).text.normalizedWords()
                        val wallMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                        val cpuMs = Process.getElapsedCpuTime() - cpu
                        Log.i(TAG, "orukeet_onset_guard fixture=${case.name} language=${case.language} source=$source " +
                            "variant=$variant start=${range.first} end=${range.last + 1} first=" +
                            "${words.firstOrNull() == case.reference.first()} edits=${align(case.reference, words).total} " +
                            "reference=${case.reference.size} decode_ms=${format(wallMs)} cpu_ms=$cpuMs")
                    }
                }
            }
        }
        if (mode == "cue") {
            val (case, source, samples) = inputs.first()
            check(source == "digital")
            val speech = CapturedSpeech(samples, gate.speechRange(samples, rate))
            DictationModelFiles(repository::acquireVerified).use { files ->
                val final = DictationRecognition(context).recognizeBatch(RecognitionChoice(model, "cs"), files::verify) {
                    speech
                }
                assertEquals(case.reference, checkNotNull(final.result).text.normalizedWords())
            }
        }
    }

    @Test
    fun comparesNemotronCzechWithAndWithoutAnEnglishOpening() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nemotronCzechCorpus") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "asr-benchmark")
        val cases = loadCases(directory, mapOf("cs" to 12))
        val opening = routeHandoffOpening(context)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val repository = ModelRepository(context)
        val model = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        val inputs = cases.map { case ->
            val joined = opening + gate.trim(case.samples, rate)
            case to CapturedSpeech(joined, gate.speechRange(joined, rate))
        }
        val words = cases.sumOf { it.reference.size }
        Log.i(TAG, "nemotron_czech_corpus manifest=${sha256(File(directory, "cases.tsv"))} cases=${cases.size} ref_words=$words")
        val openingChunks = AudioChunks.ranges(opening.size, 4_096).iterator()
        val prefix = gate.readLanguagePrefix(rate) {
            if (openingChunks.hasNext()) openingChunks.next().let { opening.copyOfRange(it.first, it.last + 1) }
            else null
        }

        for (detectorId in listOf("whisper-base-lid", "voxlingua107-ecapa-int8-lid")) {
            val detector = requireNotNull(ModelCatalog.byId(detectorId))
            checkNotNull(repository.acquireVerified(detector)).use {
                SpeechLanguageDetector(context, detector).use { identifier ->
                    val first = identifier.detect(prefix)
                    val finalLabels = inputs.map { (case, speech) ->
                        val range = speech.routingRange(detector)
                        val label = identifier.detect(speech.samples.copyOfRange(range.first, range.last + 1))
                        Log.i(TAG, "nemotron_czech_route model=$detectorId fixture=${case.name} first=$first final=$label")
                        label
                    }
                    Log.i(TAG, "nemotron_czech_detector model=$detectorId prefix=$first labels=${finalLabels.groupingBy { it }.eachCount()}")
                }
            }
        }

        checkNotNull(repository.acquireVerified(model)).use {
            for (hint in listOf("cs", null)) {
                LocalRecognizer(context, model, hint).use { recognizer ->
                    for ((case, speech) in inputs) {
                        val end = speech.bounds.audio.last
                        val direct = opening.size..end
                        for ((mode, range) in listOf("direct" to direct, "joined" to speech.bounds.audio)) {
                            val started = SystemClock.elapsedRealtime()
                            val result = recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = range)
                            val elapsed = SystemClock.elapsedRealtime() - started
                            val output = result.text.normalizedWords()
                            val edits = (0..output.size).minOf { align(case.reference, output.drop(it)).total }
                            val openingPresent = output.windowed(2).any { it == case.reference.take(2) }
                            Log.i(TAG, "nemotron_czech_case hint=${hint ?: "auto"} mode=$mode fixture=${case.name} " +
                                "ref_words=${case.reference.size} words=${output.size} suffix_edits=$edits " +
                                "opening=$openingPresent decode_ms=$elapsed")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun measureOrukeetGreedyAndBeamOnPinnedAudio() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Orukeet search pilot is opt-in",
            arguments.getString("orukeetDecodeSearch") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        fun path(name: String) = repository.file(model, name).path
        fun fixture(language: String, hash: String, reference: String): BenchmarkCase {
            val name = "parakeet-$language.wav"
            return BenchmarkCase(language, name, reference.normalizedWords(), pinnedFixture(context, name, hash))
        }
        val corpusCounts = arguments.getString("benchmarkCases")?.let(::parseCounts)
        val fixtures = if (corpusCounts != null) {
            val directory = File(context.filesDir, "asr-benchmark")
            loadCases(directory, corpusCounts).also {
                Log.i(TAG, "orukeet_search_corpus cases_sha256=${sha256(File(directory, "cases.tsv"))} cases=${it.size}")
            }
        } else {
            listOf(
                fixture("cs", PARAKEET_CZECH_SHA256,
                    "Kácení bylo naplánováno na úterý, ale tomu zabránilo mimořádné rozhodnutí soudu."),
                fixture("en", PARAKEET_ENGLISH_SHA256,
                    "Ask not what your country can do for you, ask what you can do for your country."),
            )
        }
        val cases = fixtures.flatMap { case ->
            listOf(1f to case, 0.125f to case.copy(samples = FloatArray(case.samples.size) { case.samples[it] * 0.125f }))
        }
        checkNotNull(repository.acquireVerified(model)) { "Install verified ${model.id} first" }.use {
            val modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = path("encoder.onnx"), decoder = path("decoder.onnx"), joiner = path("joiner.onnx"),
                ),
                tokens = path("tokens.txt"), modelType = "nemo_transducer", numThreads = 2,
            )
            val modes = if (corpusCounts == null) {
                listOf("greedy_search" to 1, "modified_beam_search" to 2, "modified_beam_search" to 4)
            } else {
                listOf("greedy_search" to 1, "modified_beam_search" to 2)
            }
            repeat(2) { run ->
                for ((method, paths) in if (run == 0) modes else modes.asReversed()) {
                    val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = AudioCapture.SAMPLE_RATE, featureDim = 128),
                        modelConfig = modelConfig, decodingMethod = method, maxActivePaths = paths,
                    ))
                    try {
                        for ((gain, case) in cases) {
                            val stream = recognizer.createStream()
                            try {
                                stream.acceptWaveform(case.samples, AudioCapture.SAMPLE_RATE)
                                val cpuStart = Process.getElapsedCpuTime()
                                val start = SystemClock.elapsedRealtimeNanos()
                                recognizer.decode(stream)
                                val elapsed = SystemClock.elapsedRealtimeNanos() - start
                                val cpuMs = Process.getElapsedCpuTime() - cpuStart
                                val words = recognizer.getResult(stream).text.normalizedWords()
                                val edits = align(case.reference, words)
                                Log.i(TAG, "orukeet_search run=$run method=$method max_paths=$paths fixture=${case.name} gain=$gain " +
                                    "language=${case.language} audio_ms=${case.audioMs} ref_words=${case.reference.size} hyp_words=${words.size} edits=${edits.total} " +
                                    "decode_ms=${format(elapsed / 1_000_000.0)} process_cpu_ms=$cpuMs hyp=${words.joinToString(" ")}")
                            } finally {
                                stream.release()
                            }
                        }
                    } finally {
                        recognizer.release()
                    }
                }
            }
        }
    }

    private fun parseCounts(value: String): Map<String, Int> {
        val entries = value.split(',').map { entry ->
            val parts = entry.split(':')
            require(parts.size == 2 && parts[0].matches(Regex("[a-z]{2,3}"))) { "Invalid benchmarkCases entry" }
            parts[0] to parts[1].toInt().also { require(it in 1..MAX_CASES_PER_LANGUAGE) { "Count must be 1..$MAX_CASES_PER_LANGUAGE" } }
        }
        return entries.toMap().also { require(it.size == entries.size) { "Duplicate benchmark language" } }
    }

    // Caller-supplied ascending upper bounds for grades A, B, ...; larger values grade F.
    private fun parseBands(value: String): List<Double> = value.split(',').map(String::toDouble).also { bands ->
        require(bands.size in 1..5 && bands.all { it.isFinite() && it >= 0 } && bands.zipWithNext().all { (a, b) -> a < b }) {
            "Grade bands must be 1..5 ascending non-negative numbers"
        }
    }

    private fun grade(value: Double, bands: List<Double>?): String =
        if (bands == null) "ungraded" else bands.indexOfFirst { value <= it }.let { if (it < 0) "F" else "ABCDE"[it].toString() }

    // Minimum word edit distance, backtraced into substitutions, deletions and insertions.
    private fun align(reference: List<String>, hypothesis: List<String>): WordEdits {
        val cost = Array(reference.size + 1) { i -> IntArray(hypothesis.size + 1) { j -> if (i == 0) j else if (j == 0) i else 0 } }
        for (i in 1..reference.size) for (j in 1..hypothesis.size) {
            val change = if (reference[i - 1] == hypothesis[j - 1]) 0 else 1
            cost[i][j] = minOf(cost[i - 1][j - 1] + change, cost[i - 1][j] + 1, cost[i][j - 1] + 1)
        }
        var i = reference.size
        var j = hypothesis.size
        var substitutions = 0
        var deletions = 0
        var insertions = 0
        while (i > 0 || j > 0) {
            val change = if (i > 0 && j > 0 && reference[i - 1] == hypothesis[j - 1]) 0 else 1
            when {
                i > 0 && j > 0 && cost[i][j] == cost[i - 1][j - 1] + change -> { substitutions += change; i--; j-- }
                i > 0 && cost[i][j] == cost[i - 1][j] + 1 -> { deletions++; i-- }
                else -> { insertions++; j-- }
            }
        }
        return WordEdits(substitutions, deletions, insertions).also { check(it.total == cost[reference.size][hypothesis.size]) }
    }

    private fun format(value: Double): String = String.format(Locale.ROOT, "%.4f", value)

    private data class WordEdits(val substitutions: Int, val deletions: Int, val insertions: Int) {
        val total: Int get() = substitutions + deletions + insertions
    }

    private data class CaseResult(val case: BenchmarkCase, val run: Int, val decodeNanos: Long, val cpuMs: Long, val edits: WordEdits) {
        val rtf: Double get() = decodeNanos / 1_000_000.0 / case.audioMs
    }
}

private const val PINNED_BILINGUAL_CASES_SHA256 = "8aa48e7c884c7c95da94d43c054b0e462a621498c3a4837fdf745157ea8dcca2"

internal fun alignedAcousticFixtureCut(fixture: FloatArray, openingSamples: Int, captured: FloatArray): Int? {
    val frame = AudioCapture.SAMPLE_RATE / 100
    val playback = publicFixturePcm16(fixture).normalizedPcm16()
    val padding = (playback.size - fixture.size) / 2
    val start = padding / frame
    val seam = (padding + openingSamples) / frame
    val end = (padding + fixture.size) / frame
    val expected = junctionEnvelope(playback, frame)
    val actual = junctionEnvelope(captured, frame)
    val first = bestEnvelopeLag(expected.copyOfRange(start, seam), actual, start)
    val second = bestEnvelopeLag(expected.copyOfRange(seam, end), actual, seam)
    if (!first.isDistinct || !second.isDistinct || abs(first.lag - second.lag) > 3) return null
    return padding + openingSamples + (first.lag + second.lag) * frame / 2
}

private fun junctionEnvelope(audio: FloatArray, frame: Int): DoubleArray = DoubleArray(audio.size / frame) { index ->
    val first = index * frame
    var energy = 0.0
    var sum = 0.0
    for (sample in first until first + frame) {
        val value = audio[sample].toDouble()
        sum += value
        energy += value * value
    }
    ln1p(1_000 * sqrt((energy / frame - (sum / frame).let { it * it }).coerceAtLeast(0.0)))
}

private data class EnvelopeMatch(val lag: Int, val score: Double, val alternative: Double) {
    // Nearby lags share the same syllables. Compare against peaks at least 100 ms away.
    val isDistinct: Boolean get() = score >= 0.4 && score - alternative >= 0.1
}

private fun bestEnvelopeLag(reference: DoubleArray, observed: DoubleArray, start: Int): EnvelopeMatch {
    val mean = reference.average()
    val centeredReference = DoubleArray(reference.size) { reference[it] - mean }
    val referenceEnergy = centeredReference.sumOf { it * it }
    val shifts = observed.size - start - reference.size + 1
    if (referenceEnergy <= 0.0 || shifts <= 0) return EnvelopeMatch(0, -1.0, -1.0)
    val scores = DoubleArray(shifts) { lag ->
        var sum = 0.0
        var energy = 0.0
        var dot = 0.0
        for (index in reference.indices) {
            val sample = observed[start + lag + index]
            sum += sample
            energy += sample * sample
            dot += centeredReference[index] * sample
        }
        val variance = energy - sum * sum / reference.size
        if (variance > 0.0) dot / sqrt(variance * referenceEnergy) else -1.0
    }
    val bestLag = scores.indices.maxBy { scores[it] }
    val alternative = scores.indices.filter { abs(it - bestLag) >= 10 }.maxOfOrNull { scores[it] } ?: -1.0
    return EnvelopeMatch(bestLag, scores[bestLag], alternative)
}

internal data class BenchmarkCase(val language: String, val name: String, val reference: List<String>, val samples: FloatArray) {
    val audioMs: Long get() = samples.size * 1_000L / AudioCapture.SAMPLE_RATE
}

internal fun BenchmarkCase.leveledShortRoutingFixture(): BenchmarkCase {
    val rms = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size).toFloat()
    val gain = minOf(0.06f / rms, 0.75f / samples.maxOf(::abs))
    return copy(samples = FloatArray(samples.size) { samples[it] * gain })
}

internal fun withRetainedTestTail(pcm: ShortArray): ShortArray {
    val rate = AudioCapture.SAMPLE_RATE
    val bounds = SpeechGate().speechRange(pcm.normalizedPcm16(), rate)
    // Keep the speech fixed while the energy gate retains a little over eleven seconds.
    val end = bounds.routingStart + 11 * rate + rate / 4
    val noiseStart = end - rate / 3
    check(noiseStart > bounds.audio.last)
    return pcm.copyOf(end).also { extended ->
        for (index in noiseStart until end) extended[index] = if (index % 2 == 0) 262 else -262
    }
}

private fun measureSileroPauses(
    context: Context, samples: FloatArray, span: IntRange, checkpoint: () -> Unit,
): Map<Float, IntRange?> {
    val rate = AudioCapture.SAMPLE_RATE
    val frame = 512
    val window = FloatArray(frame)
    val scores = FloatArray((span.last + 1 - span.first) / frame)
    val vad = openSpeechVad(context.assets)
    try {
        for (index in scores.indices) {
            checkpoint()
            val first = span.first + index * frame
            samples.copyInto(window, startIndex = first, endIndex = first + frame)
            scores[index] = vad.compute(window)
        }
    } finally {
        vad.release()
    }

    return listOf(0.25f, 0.5f).associateWith { threshold ->
        var quietStart = -1
        var spoken = false
        var widest: IntRange? = null
        for ((index, score) in scores.withIndex()) {
            if (score in 0f..<threshold) {
                if (spoken && quietStart < 0) quietStart = index
            } else {
                if (quietStart >= 0 && score.isFinite()) {
                    val gap = (span.first + quietStart * frame) until (span.first + index * frame)
                    val midpoint = (gap.first + gap.last + 1) / 2
                    if (gap.last + 1 - gap.first >= rate * 320 / 1_000 &&
                        midpoint in span.first + 3 * rate until minOf(span.first + 6 * rate, span.last + 1 - 2 * rate) &&
                        (widest == null || gap.last - gap.first > widest.last - widest.first)) widest = gap
                }
                quietStart = -1
                if (score in 0.9f..1f) spoken = true
            }
        }
        widest
    }
}

internal fun loadPinnedBilingualCases(directory: File): List<BenchmarkCase> {
    assertEquals("Pinned Czech and English benchmark", PINNED_BILINGUAL_CASES_SHA256, sha256(File(directory, "cases.tsv")))
    return loadCases(directory, mapOf("cs" to 12, "en" to 12))
}

internal fun loadPinnedShortRoutingCases(directory: File): List<BenchmarkCase> {
    assertEquals("Pinned short routing benchmark", "289bb5f0b31bf5614e14e710157666380f64b646ea71784ce630df6c0117b80b",
        sha256(File(directory, "cases.tsv")))
    return loadCases(directory, listOf("cs", "en", "sk", "sl").associateWith { 6 })
}

internal fun loadPinnedShortBilingualPairs(directory: File): List<Pair<BenchmarkCase, BenchmarkCase>> {
    val cases = loadPinnedShortRoutingCases(directory).associateBy { it.name }
    return listOf(
        "en-9810650684898829002.wav" to "cs-3881166977906690356.wav",
        "en-10846227846460802233.wav" to "cs-17601571562489382698.wav",
        "en-14159306883861268418.wav" to "cs-6672510053332439564.wav",
        "en-15171207303196664800.wav" to "cs-12893857618241686520.wav",
    ).map { (english, czech) ->
        cases.getValue(english).leveledShortRoutingFixture() to cases.getValue(czech).leveledShortRoutingFixture()
    }
}

internal fun loadCases(directory: File, expected: Map<String, Int>): List<BenchmarkCase> {
    val manifest = File(directory, "cases.tsv")
    assertTrue("Copy the prepared fixture set to files/${directory.name} first", manifest.isFile)
    val cases = manifest.readLines().filter(String::isNotEmpty).map { line ->
        val fields = line.split('\t')
        require(fields.size == 5) { "cases.tsv rows need language, file, SHA-256, word count and reference" }
        val (language, name, hash, count, reference) = fields
        require(language in expected) { "Unexpected benchmark language in cases.tsv" }
        require(name.matches(Regex("$language-[0-9]+\\.wav")) && hash.matches(Regex("[0-9a-f]{64}")))
        val file = File(directory, name)
        assertEquals("Fixture integrity: $name", hash, sha256(file))
        val words = reference.normalizedWords()
        assertEquals("Normalized reference words: $name", count.toInt(), words.size)
        val wave = WaveReader.readWave(file.path)
        assertEquals(AudioCapture.SAMPLE_RATE, wave.sampleRate)
        BenchmarkCase(language, name, words, wave.samples)
    }
    assertEquals("Duplicate fixture", cases.size, cases.map(BenchmarkCase::name).distinct().size)
    assertEquals("Fixture counts must match benchmarkCases exactly", expected,
        cases.groupingBy(BenchmarkCase::language).eachCount())
    return cases
}

internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.forEachBlock { bytes, count -> digest.update(bytes, 0, count) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

// The same normalization is applied to references and transcripts: NFC, lowercase, letters, marks and digits.
private fun String.normalizedWords(): List<String> =
    Normalizer.normalize(this, Normalizer.Form.NFC).lowercase(Locale.ROOT).split(nonWord).filter(String::isNotEmpty)
