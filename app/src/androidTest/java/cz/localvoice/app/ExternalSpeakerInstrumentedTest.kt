package cz.localvoice.app

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserDpdfNetModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class ExternalSpeakerInstrumentedTest {
    @Test
    fun comparesSpeechAdmissionOnUnplayedMicrophoneInput() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("microphoneSpeechAdmission") == "true")
        val compareNoiseProfile = arguments.getString("microphoneNoiseProfile") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        data class Input(
            val name: String,
            val pcm: FloatArray,
            val reference: String? = null,
            val digitalSpeech: Boolean = false,
            val backgroundRms: Double? = null,
        )
        val gate = SpeechGate()
        val tone = FloatArray(4 * rate) { (0.03 * sin(2 * PI * 180 * it / rate)).toFloat() }
        val random = kotlin.random.Random(42)
        var lowBand = 0f
        val noise = FloatArray(4 * rate) {
            lowBand += 0.1f * (0.12f * (2f * random.nextFloat() - 1f) - lowBand)
            lowBand
        }
        val generated = listOf(Input("tone", tone), Input("noise", noise))
        val inputs = generated.toMutableList().apply { addAll(listOf(
            Input("digital_cs", czech.copyOf(), CZECH_REFERENCE.wordsOnly(), digitalSpeech = true),
            Input("digital_en", english.copyOf(), ENGLISH_REFERENCE.wordsOnly(), digitalSpeech = true)))
        }
        val czechPlayback = FloatArray(czech.size) { czech[it] * CZECH_LOOPBACK_GAIN }
        ActivityScenario.launch(MainActivity::class.java).use {
            for (round in 1..3) {
                inputs += Input("unplayed_${2 * round - 1}", captureAtRate(rate, null))
                val isCzech = round != 2
                val playback = if (isCzech) czechPlayback else english
                val reference = if (isCzech) CZECH_REFERENCE else ENGLISH_REFERENCE
                inputs += Input("played_$round", captureAtRate(rate, playback), reference.wordsOnly())
                inputs += Input("unplayed_${2 * round}", captureAtRate(rate, null))
            }
        }
        val unplayed = inputs.filter { it.name.startsWith("unplayed_") }
        val background = unplayed.maxBy { rms(it.pcm) }
        val independentBackground = unplayed.first { it !== background }
        val backgroundRms = rms(background.pcm)
        check(backgroundRms > 0) { "Expected a physical microphone signal" }
        // Compare the captured background at both its observed level and the earlier elevated RMS.
        val elevatedBackgroundGain = (0.043 / backgroundRms).toFloat()
        val czechSpeech = gate.trim(czech, rate)
        val czechReference = CZECH_REFERENCE.wordsOnly()
        fun addMixes(label: String, samples: FloatArray, reference: String, gain: Float) {
            val clean = FloatArray(samples.size) { (samples[it] * gain).coerceIn(-1f, 1f) }
            inputs += Input("clean_$label", clean, reference, digitalSpeech = true)
            for ((name, backgroundGain) in listOf("observed" to 1f, "elevated" to elevatedBackgroundGain)) {
                val merged = FloatArray(clean.size) {
                    (clean[it] + background.pcm.getOrElse(it) { 0f } * backgroundGain).coerceIn(-1f, 1f)
                }
                inputs += Input("background_${name}_$label", merged, reference, backgroundRms = backgroundRms * backgroundGain)
            }
        }
        addMixes("cs_source", czechSpeech, czechReference, 1f)
        addMixes("cs_boosted", czechSpeech, czechReference, CZECH_LOOPBACK_GAIN)
        if (compareNoiseProfile) addMixes("en", gate.trim(english, rate), ENGLISH_REFERENCE.wordsOnly(), 1f)
        Log.i(tag, "capture_speech_background source=${background.name} samples=${background.pcm.size} " +
            "rms=$backgroundRms elevated_gain=$elevatedBackgroundGain")
        val caller = coroutineContext
        val filter = if (compareNoiseProfile) SpectralNoiseFilter(caller::ensureActive) else null
        if (filter != null) {
            val identity = filter.apply(tone, filter.profile(FloatArray(rate)))
            assertTrue("With no background, overlap-add must reconstruct the input",
                tone.indices.all { abs(tone[it] - identity[it]) < 0.00001f })
            val filteredTone = filter.apply(tone, filter.profile(tone))
            assertTrue("The profile must attenuate its own steady tone", rms(filteredTone) < rms(tone) / 5)
            Log.i(tag, "capture_noise_profile sample=${independentBackground.name} rms=${rms(independentBackground.pcm)}")
        }
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { engine ->
                for (input in inputs) {
                    val energy = gate.findSpeechRange(input.pcm, rate)
                    val started = SystemClock.elapsedRealtimeNanos()
                    val confirmed = supportsSpeechRetry(context.assets, input.pcm, input.pcm.indices,
                        requireValidScore = true, checkpoint = caller::ensureActive)
                    val vadUs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000
                    val speech = try {
                        prepareModelTrial(context, input.pcm.copyOf())
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                    val span = speech?.let { orukeetDecodeSpan(it, caller::ensureActive) }
                    suspend fun decode(samples: FloatArray, range: IntRange): String =
                        engine.transcribe(samples, splitOrukeetAtPauses = true, span = range).text.wordsOnly()
                    val words = if (speech != null && span != null) decode(speech.samples, span) else ""
                    val edits = input.reference?.let { wordEdits(it, words) }
                    Log.i(tag, "capture_speech_admission case=${input.name} rms=${rms(input.pcm)} " +
                        "clipped=${input.pcm.count { abs(it) >= 0.999f }} energy=${energy != null} confirmed=$confirmed " +
                        "trial=${speech != null} words=${words.split(' ').count(String::isNotEmpty)} edits=$edits vad_us=$vadUs")
                    if (input.digitalSpeech) {
                        assertTrue("The digital speech control must reach both speech checks", energy != null && confirmed)
                        assertTrue("The digital speech control must decode", requireNotNull(edits) <= 2)
                    } else if (input in generated) {
                        assertTrue("The generated control must exercise the ordinary energy gate", energy != null)
                    }
                    // Keep the admitted span fixed. A quiet-recovery gain would also change the noise profile.
                    if (filter != null && input.reference != null && energy != null && speech != null && span != null) {
                        val round = input.name.removePrefix("played_").toIntOrNull()
                        val profileInput = if (round == null) independentBackground else unplayed[2 * (round - 1)]
                        val profileRms = rms(profileInput.pcm)
                        val relativeGain = input.backgroundRms?.let { it / profileRms } ?: 1.0
                        val startWall = SystemClock.elapsedRealtimeNanos()
                        val startCpu = Debug.threadCpuTimeNanos()
                        val filtered = filter.apply(speech.samples, filter.profile(profileInput.pcm, relativeGain))
                        val filterCpuUs = (Debug.threadCpuTimeNanos() - startCpu) / 1_000
                        val filterWallUs = (SystemClock.elapsedRealtimeNanos() - startWall) / 1_000
                        val highPassEdits = wordEdits(input.reference, decode(highPass(speech.samples), span))
                        val filteredEdits = wordEdits(input.reference, decode(filtered, span))
                        Log.i(tag, "capture_noise_result case=${input.name} baseline_edits=$edits " +
                            "highpass_edits=$highPassEdits profile_edits=$filteredEdits profile=${profileInput.name} " +
                            "profile_gain=$relativeGain output_rms=${rms(filtered)} " +
                            "span_samples=${span.last - span.first + 1} filter_wall_us=$filterWallUs filter_cpu_us=$filterCpuUs")
                    }
                }
            }
        }
    }

    @Test
    fun comparesLocalRoutingAndDecodersAsBackgroundRises() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("localModelsUnderNoise") == "true")
        val enhance = arguments.getString("nativeNoiseEnhancement") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        fun installed(id: String): ModelSpec = requireNotNull(ModelCatalog.byId(id)).also {
            assertTrue("Install $id in the model library", repository.isInstalled(it))
        }
        val detector = installed(ModelCatalog.VOXLINGUA_MODEL_ID)
        val orukeet = installed(ModelCatalog.ORUKEET_MODEL_ID)
        val parakeet = installed(ModelCatalog.PARAKEET_V3_MODEL_ID)
        val models = if (enhance) listOf(orukeet) else listOf(orukeet, parakeet, installed("nemotron-3-5-streaming-560ms-int8"))
        val zipformer = installed("zipformer-en-streaming")
        val gate = SpeechGate()
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        data class Input(val id: String, val language: String, val speech: CapturedSpeech, val decodeRange: IntRange)
        fun input(id: String, language: String, pcm: FloatArray, fixedRange: IntRange? = null): Input {
            val bounds = checkNotNull(gate.findSpeechRange(pcm, rate)) { "Ordinary speech gate rejected $id" }
            return Input(id, language, CapturedSpeech(pcm, bounds), fixedRange ?: bounds.audio)
        }
        val trimmedCzech = gate.trim(czech, rate)
        val trimmedEnglish = gate.trim(english, rate)
        val czechPlayback = FloatArray(czech.size) { czech[it] * CZECH_LOOPBACK_GAIN }
        val inputs = mutableListOf(
            input("clean_cs", "cs", czech),
            input("clean_en", "en", english),
            input("trimmed_cs", "cs", trimmedCzech, trimmedCzech.indices),
        )
        val backgrounds = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            val first = captureAtRate(rate, null)
            inputs += input("mic_cs", "cs", captureAtRate(rate, czechPlayback))
            inputs += input("mic_en", "en", captureAtRate(rate, english))
            listOf(first, captureAtRate(rate, null))
        }
        for ((index, background) in backgrounds.withIndex()) {
            val level = rms(background)
            check(level > 0) { "Expected a physical microphone signal" }
            Log.i(tag, "local_noise_background id=${index + 1} rms=$level samples=${background.size}")
            fun mix(id: String, language: String, samples: FloatArray, target: Double, gain: Float = 1f) {
                val scale = (target / level).toFloat()
                val pcm = FloatArray(samples.size) {
                    (samples[it] * gain + background.getOrElse(it) { 0f } * scale).coerceIn(-1f, 1f)
                }
                inputs += input(id, language, pcm, samples.indices)
            }
            for (target in listOf(0.010, 0.025, 0.043)) {
                mix("mix_cs_${index + 1}_${(target * 1_000).toInt()}", "cs", trimmedCzech, target)
            }
            mix("mix_cs_boosted_${index + 1}_43", "cs", trimmedCzech, 0.043, CZECH_LOOPBACK_GAIN)
            mix("mix_en_${index + 1}_43", "en", trimmedEnglish, 0.043)
        }
        if (enhance) {
            Log.i(tag, "native_noise_platform android_suppressor_available=${NoiseSuppressor.isAvailable()}")
            fun pinnedModel(name: String, sha256: String): String {
                val file = File(context.filesDir, name)
                val digest = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                assertEquals(sha256, digest.joinToString("") { "%02x".format(it) })
                return file.path
            }
            val configurations = mapOf(
                "gtcrn" to OfflineSpeechDenoiserModelConfig(gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(
                    model = pinnedModel("gtcrn_simple.onnx", "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534"),
                )),
                "dpdfnet2" to OfflineSpeechDenoiserModelConfig(dpdfnet = OfflineSpeechDenoiserDpdfNetModelConfig(
                    model = pinnedModel("dpdfnet2.onnx", "ce35d6025fc71df0ef10d1540e1b7916837bbfe5f6896deb744508d2cad487a9"),
                )),
            )
            val original = inputs.toList()
            val caller = coroutineContext
            for ((name, model) in configurations) {
                val opened = SystemClock.elapsedRealtimeNanos()
                val denoiser = OfflineSpeechDenoiser(config = OfflineSpeechDenoiserConfig(model = model))
                try {
                    Log.i(tag, "native_noise_open model=$name open_us=${(SystemClock.elapsedRealtimeNanos() - opened) / 1_000}")
                    for (case in original) {
                        caller.ensureActive()
                        val samples = case.speech.samples
                        // Give the filter room to flush its final frames without moving the decode or routing bounds.
                        val padded = samples.copyOf(samples.size + rate / 10)
                        val start = SystemClock.elapsedRealtimeNanos()
                        val cpu = Process.getElapsedCpuTime()
                        val output = denoiser.run(padded, rate)
                        val cpuMs = Process.getElapsedCpuTime() - cpu
                        val wallUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
                        assertEquals(rate, output.sampleRate)
                        check(output.samples.size >= samples.size) { "$name did not flush the full fixture" }
                        check(output.samples.all(Float::isFinite)) { "$name returned non-finite samples" }
                        val filtered = FloatArray(samples.size) { output.samples[it].coerceIn(-1f, 1f) }
                        inputs += case.copy(id = "${case.id}__$name", speech = case.speech.copy(samples = filtered))
                        Log.i(tag, "native_noise_effect case=${case.id} model=$name " +
                            "samples=${samples.size} raw_rms=${rms(samples)} output_rms=${rms(filtered)} wall_us=$wallUs cpu_ms=$cpuMs")
                    }
                } finally {
                    denoiser.release()
                }
            }
        }
        val config = SpeakConfig(activeModelId = orukeet.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("cs" to parakeet.id, "en" to zipformer.id), routingAutomaticFallback = true)
        val installedIds = setOf(orukeet.id, parakeet.id, zipformer.id)
        checkNotNull(repository.acquireVerified(detector)).use {
            SpeechLanguageDetector(context, detector).use { engine ->
                for (case in inputs) {
                    val range = case.speech.routingRange(detector)
                    val label = engine.detect(case.speech.samples.copyOfRange(range.first, range.last + 1))
                    val choice = SpeakSettings.selectRecognition(config, label, installedIds)
                    Log.i(tag, "local_noise_route case=${case.id} language=${case.language} detected=$label " +
                        "model=${choice.model.id} samples=${range.last - range.first + 1} " +
                        "clipped=${case.speech.samples.count { abs(it) >= 0.999f }}")
                    if (case.id == "clean_cs" || case.id == "clean_en") assertEquals(case.language, label)
                }
            }
        }
        for (model in models) {
            checkNotNull(repository.acquireVerified(model)).use {
                // Use the known language for manual-language models to isolate transcription from routing errors.
                val groups = if (model.manualLanguage) inputs.groupBy(Input::language) else mapOf(null to inputs)
                for ((language, cases) in groups) {
                    LocalRecognizer(context, model, language).use { engine ->
                        for (case in cases) {
                            val reference = if (case.language == "cs") CZECH_REFERENCE else ENGLISH_REFERENCE
                            val wall = SystemClock.elapsedRealtimeNanos()
                            val cpu = Process.getElapsedCpuTime()
                            val result = engine.transcribe(case.speech.samples, splitOrukeetAtPauses = true, span = case.decodeRange)
                            val cpuMs = Process.getElapsedCpuTime() - cpu
                            val wallUs = (SystemClock.elapsedRealtimeNanos() - wall) / 1_000
                            val words = result.text.wordsOnly()
                            val edits = wordEdits(reference.wordsOnly(), words)
                            Log.i(tag, "local_noise_decode case=${case.id} model=${model.id} language=$language " +
                                "edits=$edits words=${words.split(' ').count(String::isNotEmpty)} " +
                                "samples=${case.decodeRange.last - case.decodeRange.first + 1} decode_us=$wallUs cpu_ms=$cpuMs")
                            if ((case.id == "clean_cs" || case.id == "clean_en") && model == orukeet) {
                                assertTrue("The clean baseline must decode", edits <= 2)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun comparesMicrophoneCaptureRates() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("microphoneCaptureRates") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val lowTone = FloatArray(highRate) { (0.25 * sin(2 * PI * 713 * it / highRate)).toFloat() }
        val aliasTone = FloatArray(highRate) { (0.25 * sin(2 * PI * 12_000 * it / highRate)).toFloat() }
        val filteredLow = downsample(lowTone)
        assertEquals(rate, filteredLow.size)
        check(abs(rms(lowTone) - rms(filteredLow)) < 0.002)
        check(rms(downsample(aliasTone)) < 0.003)
        if (arguments.getString("microphoneRateFastConformer") == "true") {
            compareFastConformerCaptureRates(context)
            return@runBlocking
        }

        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "context-cleanup/cs-weekday.wav",
            "08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a")

        data class Speech(val language: String, val reference: String, val playback: FloatArray)
        data class Input(val speech: Speech, val round: Int, val captureRate: Int?, val audio: FloatArray)
        val englishSpeech = Speech("en", ENGLISH_REFERENCE.wordsOnly(), english)
        val czechSpeech = Speech("cs", "kácení bylo napalované na úterý", czech)
        val inputs = mutableListOf(
            Input(englishSpeech, 0, null, publicFixturePcm16(english).normalizedPcm16()),
            Input(czechSpeech, 0, null, publicFixturePcm16(czech).normalizedPcm16()),
        )
        val gate = SpeechGate()
        ActivityScenario.launch(MainActivity::class.java).use {
            for (round in 1..2) {
                for (captureRate in if (round == 1) listOf(rate, highRate) else listOf(highRate, rate)) {
                    val idle = captureAtRate(captureRate, null)
                    val pcm = if (captureRate == rate) idle else downsample(idle)
                    val clipped = idle.count { sample -> abs(sample) >= 0.999f }
                    Log.i(tag, "capture_rate_idle round=$round rate=$captureRate raw_rms=${rms(idle)} " +
                        "input_rms=${rms(pcm)} clipped=$clipped gate=${gate.findSpeechRange(pcm, rate) != null}")
                }
                for ((index, speech) in listOf(englishSpeech, czechSpeech).withIndex()) {
                    val rates = if ((round + index) % 2 == 1) listOf(rate, highRate) else listOf(highRate, rate)
                    for (captureRate in rates) {
                        val raw = captureAtRate(captureRate, speech.playback)
                        val pcm = if (captureRate == rate) raw else downsample(raw)
                        inputs += Input(speech, round, captureRate, pcm)
                        Log.i(tag, "capture_rate_signal lang=${speech.language} round=$round rate=$captureRate " +
                            "raw_rms=${rms(raw)} input_rms=${rms(pcm)} " +
                            "clipped=${raw.count { sample -> abs(sample) >= 0.999f }}")
                    }
                }
            }
        }
        val windows = inputs.map { input -> gate.findSpeechRange(input.audio, rate)?.trim(input.audio) ?: input.audio }
        val languages = checkNotNull(repository.acquireVerified(detector)).use {
            SpeechLanguageDetector(context, detector).use { engine -> windows.map(engine::detect) }
        }
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { engine ->
                for ((index, input) in inputs.withIndex()) {
                    val start = SystemClock.elapsedRealtime()
                    val words = engine.transcribe(windows[index]).text.wordsOnly()
                    val edits = wordEdits(input.speech.reference, words)
                    Log.i(tag, "capture_rate_result lang=${input.speech.language} round=${input.round} " +
                        "rate=${input.captureRate ?: "digital"} detected=${languages[index]} " +
                        "edits=$edits words=${input.speech.reference.split(' ').size} " +
                        "decode_ms=${SystemClock.elapsedRealtime() - start}")
                    if (input.captureRate == null) {
                        assertEquals(input.speech.language, languages[index])
                        check(edits <= 1) { "The pinned digital control must decode" }
                    }
                }
            }
        }
    }

    private suspend fun compareFastConformerCaptureRates(context: Context) {
        val control = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val targetRms = rms(control)
        val clips = listOf(BenchmarkCase("cs", "control", CZECH_REFERENCE.wordsOnly().split(' '), control)) +
            loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing")).filter { it.language == "cs" }.map { clip ->
                val gain = minOf(targetRms / rms(clip.samples), 1.0 / clip.samples.maxOf(::abs))
                clip.copy(samples = FloatArray(clip.samples.size) { (clip.samples[it] * gain).toFloat() })
            }
        data class Sample(val clip: BenchmarkCase, val source: String, val pcm: FloatArray, val bounds: SpeechGate.Bounds?)

        val gate = SpeechGate()
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            buildList {
                for ((index, clip) in clips.withIndex()) {
                    val digital = publicFixturePcm16(clip.samples).normalizedPcm16()
                    add(Sample(clip, "digital", digital, gate.findCapturedSpeechRange(digital)))
                    val order = if (index % 2 == 0) listOf(rate, highRate) else listOf(highRate, rate)
                    for (captureRate in order) {
                        val cpu = Process.getElapsedCpuTime()
                        val raw = captureAtRate(captureRate, clip.samples)
                        val resampleCpu = Process.getElapsedCpuTime()
                        val pcm = if (captureRate == rate) raw else downsample(raw)
                        val after = Process.getElapsedCpuTime()
                        add(Sample(clip, captureRate.toString(), pcm, gate.findCapturedSpeechRange(pcm)))
                        Log.i(tag, "fastconformer_rate_capture case=${clip.name} rate=$captureRate audio_ms=${pcm.size * 1_000L / rate} " +
                            "capture_cpu_ms=${resampleCpu - cpu} resample_cpu_ms=${after - resampleCpu} input_rms=${rms(pcm)} " +
                            "clipped=${raw.count { abs(it) >= 0.999f }}")
                    }
                }
            }
        }
        val repository = ModelRepository(context)
        val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val labels = checkNotNull(repository.acquireVerified(detector)).use {
            SpeechLanguageDetector(context, detector).use { engine ->
                inputs.map { it.bounds?.let { bounds ->
                    val span = CapturedSpeech(it.pcm, bounds).routingRange(detector)
                    engine.detect(it.pcm.copyOfRange(span.first, span.last + 1))
                } }
            }
        }
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, "cs").use { engine ->
                for ((index, input) in inputs.withIndex()) {
                    val span = input.bounds?.let { fastConformerDecodeSpan(CapturedSpeech(input.pcm, it)) } ?: input.pcm.indices
                    val cpu = Process.getElapsedCpuTime()
                    val words = engine.transcribe(input.pcm, splitOrukeetAtPauses = false, span = span).text.wordsOnly()
                    val decodeCpu = Process.getElapsedCpuTime() - cpu
                    val reference = input.clip.reference
                    Log.i(tag, "fastconformer_rate_result case=${input.clip.name} source=${input.source} " +
                        "admitted=${input.bounds != null} detected=${labels[index]} words=${reference.size} " +
                        "edits=${wordEdits(reference.joinToString(" "), words)} cpu_ms=$decodeCpu")
                }
            }
        }
    }

    private suspend fun captureAtRate(captureRate: Int, playback: FloatArray?): FloatArray = coroutineScope {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(captureRate, channel, encoding)
        check(minimum > 0) { "Unsupported microphone rate: $captureRate" }
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, captureRate, channel, encoding,
            max(minimum * 2, captureRate))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            assertEquals(captureRate, recorder.sampleRate)
            recorder.startRecording()
            val ready = CompletableDeferred<Unit>()
            val duration = (playback?.size ?: 4 * rate) * (captureRate / rate) + 2 * captureRate
            val read = async(Dispatchers.IO) {
                val pcm = ShortArray(duration)
                var accepted = 0
                while (accepted < pcm.size) {
                    val count = recorder.read(pcm, accepted, min(pcm.size - accepted, captureRate / 4))
                    check(count > 0) { "Microphone read failed: $count" }
                    accepted += count
                    if (!ready.isCompleted) {
                        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_MIC, recorder.routedDevice?.type)
                        ready.complete(Unit)
                    }
                }
                pcm.normalizedPcm16()
            }
            try {
                withTimeout(duration * 1_000L / captureRate + 4_000) {
                    ready.await()
                    if (playback != null) playPublicFixture(playback)
                    read.await()
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        recorder.stop()
                    } finally {
                        read.cancelAndJoin()
                    }
                }
            }
        } finally {
            recorder.release()
        }
    }

    // Test-only 48-to-16 kHz decimator with a windowed low-pass filter.
    private fun downsample(pcm: FloatArray): FloatArray {
        val radius = 47
        val cutoff = 7_000.0 / highRate
        val taps = DoubleArray(2 * radius + 1) { index ->
            val offset = index - radius
            val sinc = if (offset == 0) 2 * cutoff else sin(2 * PI * cutoff * offset) / (PI * offset)
            sinc * (0.54 + 0.46 * cos(PI * offset / radius))
        }
        val gain = taps.sum()
        return FloatArray(pcm.size / 3) { index ->
            val center = index * 3
            var sample = 0.0
            for (offset in -radius..radius) {
                val position = center + offset
                if (position in pcm.indices) sample += taps[offset + radius] * pcm[position]
            }
            (sample / gain).toFloat().coerceIn(-1f, 1f)
        }
    }

    @Test
    fun measureWindowsSpeakerSignalAtThePhoneMicrophone() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("externalSpeakerProbe") == "true")
        val id = requireNotNull(args.getString("externalSpeakerId")).also {
            require(it.matches(Regex("[a-z0-9]{8,32}")))
        }
        val selfControl = args.getString("externalSpeakerSelfControl") == "true"
        val control = markerAudio(patterns[0]) + FloatArray(rate / 2) + markerAudio(patterns[1])
        assertEquals(patterns.map { it.size }, matchedSlots(control))
        assertEquals(patterns.map { 0 }, matchedSlots(FloatArray(control.size)))
        val actual = record(id, control.takeIf { selfControl })
        val scores = matchedSlots(actual)
        val clipped = actual.count { abs(it) >= 0.999f }
        Log.i(tag, "result id=$id first_slots=${scores[0]} second_slots=${scores[1]} " +
            "recorded_ms=${actual.size * 1_000L / rate} rms=${rms(actual)} peak=${actual.maxOf { abs(it) }} clipped=$clipped")
        if (selfControl) assertEquals("Phone speaker control", patterns.map { it.size }, scores)
    }

    @Test
    fun comparesCzechCaptureWithKnownPlaybackBoundaries() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("czechPlaybackBoundaries") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
            for (index in indices) this[index] = (this[index] * CZECH_LOOPBACK_GAIN).coerceIn(-1f, 1f)
        }
        val gap = rate / 2
        val markerLength = patterns.first().size * slot
        val sourceOffset = markerLength + gap
        val markerDistance = sourceOffset + source.size + gap
        val playback = markerAudio(patterns[0]) + FloatArray(gap) + source + FloatArray(gap) + markerAudio(patterns[1])
        val gate = SpeechGate()
        val reference = CZECH_REFERENCE.wordsOnly()
        val digital = publicFixturePcm16(source).normalizedPcm16()
        val drySpeech = gate.speechRange(source, rate).audio
        val synthetic = publicFixturePcm16(playback).normalizedPcm16()
        val expectedLead = gap
        val syntheticMarkers = locateMarkers(synthetic, expectedLead, markerDistance)
        check(syntheticMarkers.all { it.hits == patterns.first().size })
        check(abs(syntheticMarkers.first().sample - expectedLead) <= gap / 4)
        check(abs(syntheticMarkers.last().sample - syntheticMarkers.first().sample - markerDistance) <= gap / 4)

        suspend fun capture(id: String, stimulus: FloatArray): Pair<String, FloatArray> {
            var beforePlaybackSize = 0
            val pcm = recordPublicFixture(context, stimulus, onChunk = { size ->
                // The fixture starts only after recordPublicFixture receives this first block.
                if (beforePlaybackSize == 0) beforePlaybackSize = size
            })
            val beforePlayback = pcm.copyOfRange(0, beforePlaybackSize)
            val clipped = beforePlayback.count { abs(it) >= 0.999f }
            Log.i(tag, "before_playback id=$id samples=$beforePlaybackSize rms=${rms(beforePlayback)} clipped=$clipped")
            return id to pcm
        }
        val captures = ActivityScenario.launch(MainActivity::class.java).use {
            listOf(capture("unmarked", source)) + List(3) { round -> capture("marked_${round + 1}", playback) }
        }
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        checkNotNull(ModelRepository(context).acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                suspend fun score(id: String, mode: String, samples: FloatArray): Int {
                    val start = SystemClock.elapsedRealtime()
                    val words = recognizer.transcribe(samples).text.wordsOnly()
                    val edits = wordEdits(reference, words)
                    Log.i(tag, "playback_decode id=$id mode=$mode edits=$edits " +
                        "first_matches=${words.substringBefore(' ') == reference.substringBefore(' ')} " +
                        "last_matches=${words.substringAfterLast(' ') == reference.substringAfterLast(' ')} " +
                        "decode_ms=${SystemClock.elapsedRealtime() - start}")
                    return edits
                }
                check(score("digital", "full", digital) <= 1) { "The pinned digital control must decode" }
                score("digital", "highpass", highPass(digital))
                var localized = 0
                for ((id, capture) in captures) {
                    var input = capture
                    if (id.startsWith("marked_")) {
                        val (left, right) = locateMarkers(capture, expectedLead, markerDistance)
                        val clockDifference = right.sample - left.sample - markerDistance
                        Log.i(tag, "playback_markers id=$id first_slots=${left.hits} last_slots=${right.hits} " +
                            "first_ms=${left.sample * 1_000 / rate} spacing_error_ms=${clockDifference * 1_000 / rate}")
                        if (minOf(left.hits, right.hits) < 6 || abs(clockDifference) > gap / 2) continue
                        localized++
                        val idle = left.sample + markerLength + rate / 5
                        val quiet = capture.copyOfRange(idle, idle + rate / 10)
                        Log.i(tag, "playback_silence id=$id rms=${rms(quiet)} highpass_rms=${rms(highPass(quiet))}")
                        val first = left.sample + sourceOffset - gap / 2
                        val end = (right.sample - gap / 2).coerceAtMost(capture.size)
                        input = capture.copyOfRange(first, end)
                        val speechFirst = (left.sample + sourceOffset + drySpeech.first - gap / 4).coerceAtLeast(first)
                        val speechEnd = (right.sample - gap - source.size + drySpeech.last + 1 + gap / 4)
                            .coerceAtMost(end)
                        score(id, "source_speech_window", capture.copyOfRange(speechFirst, speechEnd))
                    }
                    score(id, "full", input)
                    val bounds = gate.findSpeechRange(input, rate)
                    val filtered = highPass(input)
                    val clipping = input.count { abs(it) >= 0.999f }
                    Log.i(tag, "playback_signal id=$id raw_rms=${rms(input)} highpass_rms=${rms(filtered)} " +
                        "clipped=$clipping first_ms=${bounds?.audio?.first?.times(1_000L)?.div(rate)} " +
                        "samples=${input.size}")
                    if (bounds != null) {
                        score(id, "gated", bounds.trim(input))
                        score(id, "gated_highpass", bounds.trim(filtered))
                    }
                }
                Log.i(tag, "playback_summary localized=$localized of=3")
                check(localized > 0) { "Neither marker pair established the source interval on this audio path" }
            }
        }
    }

    private suspend fun record(id: String, control: FloatArray?): FloatArray = coroutineScope {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use {
            val recorder = AudioCapture(maxDurationSeconds = 20)
            val ready = CompletableDeferred<Unit>()
            val captured = CompletableDeferred<Unit>()
            var count = 0
            try {
                recorder.start(context, this, onPcm16 = { chunk ->
                    count += chunk.size
                    ready.complete(Unit)
                    if (count >= 14 * rate) captured.complete(Unit)
                }, onLimit = {
                    captured.completeExceptionally(IllegalStateException("Microphone recording ended early"))
                })
                withTimeout(19_000) {
                    ready.await()
                    Log.i(tag, "ready id=$id")
                    if (control == null) captured.await() else playPublicFixture(control)
                }
                recorder.stop()
            } finally {
                withContext(NonCancellable) { recorder.cancel()?.join() }
            }
        }
    }

    private fun markerAudio(pattern: IntArray): FloatArray = FloatArray(pattern.size * slot) { index ->
        val within = index % slot
        if (within >= tone) 0f
        else (0.20 * sin(2 * PI * frequencies[pattern[index / slot]] * within / rate)).toFloat()
    }

    private data class MarkerMatch(val sample: Int, val hits: Int)

    private fun locateMarkers(pcm: FloatArray, firstHint: Int, separation: Int): List<MarkerMatch> {
        val classification = toneClasses(pcm)
        val first = bestMarker(classification, patterns[0], (firstHint - rate / 2)..(firstHint + rate))
        val lastHint = first.sample + separation
        val last = bestMarker(classification, patterns[1], (lastHint - rate / 3)..(lastHint + rate / 3))
        return listOf(first, last)
    }

    private fun bestMarker(classes: IntArray, expected: IntArray, sampleRange: IntRange): MarkerMatch {
        val slots = slot / stride
        val lastStart = classes.lastIndex - (expected.size - 1) * slots
        var best = MarkerMatch(0, 0)
        for (start in (sampleRange.first / stride).coerceAtLeast(0)..minOf(sampleRange.last / stride, lastStart)) {
            val hits = expected.indices.count { position -> classes[start + position * slots] == expected[position] }
            if (hits > best.hits) best = MarkerMatch(start * stride, hits)
        }
        return best
    }

    private fun matchedSlots(pcm: FloatArray): List<Int> {
        val classes = toneClasses(pcm)
        return patterns.map { bestMarker(classes, it, pcm.indices).hits }
    }

    private fun highPass(samples: FloatArray): FloatArray {
        val alpha = exp(-2 * PI * 100 / rate)
        var previous = 0.0
        var output = 0.0
        return FloatArray(samples.size) { index ->
            val input = samples[index].toDouble()
            output = alpha * (output + input - previous)
            previous = input
            output.coerceIn(-1.0, 1.0).toFloat()
        }
    }

    private fun rms(pcm: FloatArray): Double = sqrt(pcm.sumOf { it.toDouble() * it } / pcm.size)

    private fun toneClasses(pcm: FloatArray): IntArray {
        if (pcm.size < window) return IntArray(0)
        val steps = (pcm.size - window) / stride + 1
        return IntArray(steps) { step ->
            val start = step * stride
            var energy = 0.0
            for (index in start until start + window) energy += pcm[index] * pcm[index]
            if (energy <= 0.0) -1
            else {
                val concentrations = frequencies.map { frequency ->
                    val coefficient = 2 * cos(2 * PI * frequency / rate)
                    var last = 0.0
                    var previous = 0.0
                    for (index in start until start + window) {
                        val current = pcm[index] + coefficient * last - previous
                        previous = last
                        last = current
                    }
                    (last * last + previous * previous - coefficient * last * previous) / (window * energy)
                }
                val best = if (concentrations[0] >= concentrations[1]) 0 else 1
                best.takeIf { concentrations[it] >= 0.12 } ?: -1
            }
        }
    }

    private companion object {
        const val tag = "SeliaSpeakExternal"
        const val rate = AudioCapture.SAMPLE_RATE
        const val highRate = 48_000
        const val stride = rate / 200
        const val slot = rate / 4
        const val tone = rate * 17 / 100
        const val window = rate / 10
        val frequencies = intArrayOf(713, 1259)
        val patterns = listOf(
            intArrayOf(0, 1, 0, 0, 1, 0, 1, 1),
            intArrayOf(1, 0, 1, 1, 0, 1, 0, 0),
        )
    }
}
