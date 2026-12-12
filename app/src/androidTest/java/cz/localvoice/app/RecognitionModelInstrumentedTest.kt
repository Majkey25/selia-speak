package cz.localvoice.app

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.text.InputType
import android.util.AtomicFile
import android.util.Log
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.WaveReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin

internal const val PARAKEET_ENGLISH_SHA256 = "9576fef4401d5bdcd35be920e9ad4abe31c62e16b809ef2003661210d51d9a23"
internal const val PARAKEET_CZECH_SHA256 = "a8955f943a7dac6667b83388a19c2c3ac7dfa04d6305563b799da9716ee76245"
internal const val ENGLISH_REFERENCE = "Ask not what your country can do for you, ask what you can do for your country."
internal const val CZECH_REFERENCE = "Kácení bylo naplánováno na úterý, ale tomu zabránilo mimořádné rozhodnutí soudu."
internal const val CZECH_LOOPBACK_GAIN = 3.1622777f

@RunWith(AndroidJUnit4::class)
class DictationPowerInstrumentedTest {
    @Test
    fun comparesCpuForCancelledAndCompletedCaptureScans() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("captureScanCancellation") == "true")
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        for (seconds in listOf(5, AudioCapture.DEFAULT_LIMIT_SECONDS)) {
            val samples = FloatArray(seconds * rate) { if (it % 2 == 0) 0.02f else -0.02f }
            val expected = gate.speechRange(samples, rate)
            suspend fun scan(checkCancellation: Boolean, cancelled: Boolean): Long {
                var elapsed = 0L
                coroutineScope {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        if (cancelled) coroutineContext.cancel()
                        val start = Debug.threadCpuTimeNanos()
                        val result = runCatching {
                            if (checkCancellation) gate.findCapturedSpeechRange(samples)
                            else gate.findSpeechRange(samples, rate)
                        }
                        elapsed = Debug.threadCpuTimeNanos() - start
                        if (checkCancellation && cancelled) assertTrue(result.exceptionOrNull() is CancellationException)
                        else assertEquals(expected, result.getOrThrow())
                    }.join()
                }
                return elapsed
            }
            for (cancelled in listOf(false, true)) {
                val order = listOf(false, true, true, false)
                repeat(5) { order.forEach { scan(it, cancelled) } }
                val times = order.associateWith { mutableListOf<Long>() }
                repeat(10) { order.forEach { times.getValue(it) += scan(it, cancelled) } }
                for ((checkCancellation, measured) in times) {
                    val sorted = measured.sorted()
                    val median = (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
                    Log.i("SeliaSpeakQA", "capture_scan seconds=$seconds cancelled=$cancelled " +
                        "checkpoint=$checkCancellation cpu_median_ns=$median samples=${measured.size}")
                }
            }
        }
    }

    @Test
    fun savesTheTerminalPowerReport() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val report = AtomicFile(File.createTempFile("power-report", ".txt", context.cacheDir))
        try {
            val failure = IllegalStateException("work failed")
            for (succeeds in listOf(true, false)) {
                val error = runCatching {
                    DictationPowerMeter(context, false, report = report).runPhases {
                        if (!succeeds) throw failure
                    }
                }.exceptionOrNull()
                assertTrue(error === if (succeeds) null else failure)
                val lines = report.baseFile.readLines()
                val id = lines.first().substringBefore(' ')
                UUID.fromString(id.removePrefix("run_id="))
                val terminal = if (succeeds) "completed" else "invalid"
                assertEquals(listOf("$id event=started battery_only=false stages=0",
                    "$id event=$terminal battery_only=false stages=0"), lines)
            }
        } finally {
            report.delete()
        }
    }

    @Test
    fun reportsPowerReportWriteFailures() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val parentFile = File.createTempFile("power-report-parent", ".txt", context.cacheDir)
        val report = AtomicFile(File(parentFile, "report.txt"))
        try {
            val writeError = runCatching {
                DictationPowerMeter(context, false, report = report).runPhases { }
            }.exceptionOrNull()
            assertTrue("A completed workload must report an unwritable artifact", writeError is java.io.IOException)
            val failure = IllegalStateException("work failed")
            val workError = runCatching {
                DictationPowerMeter(context, false, report = report).runPhases { throw failure }
            }.exceptionOrNull()
            assertTrue(workError === failure)
            assertTrue(failure.suppressed.singleOrNull() is java.io.IOException)
        } finally {
            parentFile.delete()
        }
    }

    @Test
    fun measuresModelReadinessDuringRouteSelection() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("routeReadinessProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recognition = DictationRecognition(context)
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val config = SpeakConfig(
            activeModelId = orukeet.id, detectorModelId = "voxlingua107-ecapa-int8-lid",
            routingEnabled = true, routingAutomaticFallback = true,
            routes = mapOf("cs" to orukeet.id, "en" to english.id),
        )
        val cases = listOf("cs" to RecognitionChoice(orukeet, "cs"), "en" to RecognitionChoice(english, "en"),
            "sk" to RecognitionChoice(orukeet, null))
        fun select(lazy: Boolean, cycles: Int) {
            repeat(cycles) {
                for ((detected, expected) in cases) {
                    val choice = if (lazy) recognition.selectModel(config, detected) else {
                        val installed = ModelCatalog.asrModels.filter(ModelRepository(context)::isInstalled).map { it.id }.toSet()
                        SpeakSettings.selectRecognition(config, detected, installed)
                    }
                    assertEquals(expected, choice)
                }
            }
        }
        select(false, 20)
        select(true, 20)
        val cycles = 100
        for ((run, lazy) in listOf(false, true, true, false, true, false, false, true).withIndex()) {
            val cpu = Process.getElapsedCpuTime()
            val start = SystemClock.elapsedRealtimeNanos()
            select(lazy, cycles)
            val elapsed = SystemClock.elapsedRealtimeNanos() - start
            Log.i("SeliaSpeakQA", "route_readiness run=$run lazy=$lazy choices=${cycles * cases.size} " +
                "catalog_asr=${ModelCatalog.asrModels.size} wall_us=${elapsed / 1_000} cpu_ms=${Process.getElapsedCpuTime() - cpu}")
        }
    }

    @Test
    fun measureInstalledModelVerification() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("verifyBenchmark") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val models = listOf(ModelCatalog.ORUKEET_MODEL_ID, "qwen3-17b-editing").map { id ->
            checkNotNull(ModelCatalog.byId(id)).also { check(repository.isInstalled(it)) { "Install $id first" } }
        }
        for (model in models) checkNotNull(repository.acquireVerified(model)).close()
        repeat(5) { run ->
            for (model in models) {
                val elapsedBefore = SystemClock.elapsedRealtime()
                val cpuBefore = Process.getElapsedCpuTime()
                checkNotNull(repository.acquireVerified(model)).close()
                Log.i("SeliaSpeakQA", "model_verify run=$run model=${model.id} " +
                    "size_bytes=${model.totalBytes} wall_ms=${SystemClock.elapsedRealtime() - elapsedBefore} " +
                    "cpu_ms=${Process.getElapsedCpuTime() - cpuBefore}")
            }
        }
    }

    @Test
    fun rejectsChangedFilesAfterARecentVerification() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = ByteArray(4 * 1024 * 1024) { it.toByte() }
        val digest = MessageDigest.getInstance("SHA-256").digest(original).joinToString("") { "%02x".format(it) }
        val orukeet = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val fixture = orukeet.copy(
            id = "verification-fixture",
            files = listOf(orukeet.files.first().copy(name = "model.onnx", size = original.size.toLong(), sha256 = digest)),
        )
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "model-verification-").toFile()
        val repository = ModelRepository(root, listOf(fixture), { SpeakConfig() })
        val directory = repository.directory(fixture)
        val asset = repository.file(fixture, "model.onnx")
        val changed = original.copyOf().apply { this[0] = 1 }
        suspend fun awaitReusableFileVersion() = withTimeout(5_000) {
            val changedSecond = Os.lstat(asset.path).st_ctime
            while (System.currentTimeMillis() / 1_000L <= changedSecond) delay(20)
        }
        try {
            check(directory.mkdir())
            asset.writeBytes(original)
            val marker = directory.resolve("ready")
            val stamp = "${fixture.id}\nmodel.onnx:${original.size}:$digest"
            marker.writeText(stamp, Charsets.US_ASCII)
            val modified = Files.getLastModifiedTime(asset.toPath())
            awaitReusableFileVersion()
            checkNotNull(repository.acquireVerified(fixture)).use {
                checkNotNull(repository.acquireVerified(fixture)).close()
                asset.writeBytes(changed)
                Files.setLastModifiedTime(asset.toPath(), modified)
                assertEquals(modified, Files.getLastModifiedTime(asset.toPath()))
                assertNull(repository.acquireVerified(fixture, invalidateOnMismatch = false))
                assertTrue(repository.isInstalled(fixture))
                assertNull(repository.acquireVerified(fixture))
                assertFalse(repository.isInstalled(fixture))
            }

            asset.writeBytes(original)
            Files.setLastModifiedTime(asset.toPath(), modified)
            marker.writeText(stamp, Charsets.US_ASCII)
            awaitReusableFileVersion()
            checkNotNull(repository.acquireVerified(fixture)).close()
            val replacement = directory.resolve("replacement.onnx")
            replacement.writeBytes(changed)
            Files.setLastModifiedTime(replacement.toPath(), modified)
            Files.move(replacement.toPath(), asset.toPath(), StandardCopyOption.REPLACE_EXISTING)
            assertEquals(modified, Files.getLastModifiedTime(asset.toPath()))
            assertNull(repository.acquireVerified(fixture, invalidateOnMismatch = false))
            assertFalse(repository.verify(fixture))
            assertFalse(repository.isInstalled(fixture))
        } finally {
            check(root.deleteRecursively())
        }
    }

    @Test
    fun measurePcmRelayBufferReuseWithoutInference() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pcmRelayAllocation") == "true")
        val source = ShortArray(4_096) { (it * 29).toShort() }
        val chunks = 900 * AudioCapture.SAMPLE_RATE / source.size
        fun relay(reuse: Boolean): Pair<Double, Int> {
            var buffer: FloatArray? = null
            var checksum = 0.0
            var newBuffers = 0
            repeat(chunks) { index ->
                source[0] = index.toShort()
                val pcm = source.copyOf()
                val waveform = if (reuse) {
                    pcm.normalizedPcm16(buffer)
                } else {
                    FloatArray(pcm.size) { pcm[it] / 32_768f }
                }
                if (waveform !== buffer) newBuffers++
                buffer = waveform
                checksum += waveform[0] + waveform[index % waveform.size]
            }
            val floatPayloadBytes = newBuffers * source.size * Float.SIZE_BYTES
            Log.i("SeliaSpeakQA", "pcm_relay reuse=$reuse chunks=$chunks sample_count=${chunks * source.size} " +
                "new_float_buffers=$newBuffers float_payload_bytes=$floatPayloadBytes")
            return checksum to newBuffers
        }
        val (originalChecksum, originalBuffers) = relay(reuse = false)
        val (reusedChecksum, reusedBuffers) = relay(reuse = true)
        assertEquals(originalChecksum, reusedChecksum, 0.0)
        assertEquals(chunks, originalBuffers)
        assertEquals(1, reusedBuffers)
    }

    @Test
    fun compareDetectorThreadsOnSameAudio() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("routingThreadProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = selectedTestDetector()
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val samples = mapOf(
            "en" to pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256),
            "cs" to pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256),
        )
        val cases = samples.flatMap { (language, audio) ->
            val bounds = gate.speechRange(audio, rate)
            val start = bounds.audio.first
            listOf("prefix" to 3, "final" to 10).map { (phase, seconds) ->
                val size = minOf(bounds.routingSamples, seconds * rate)
                "$language-$phase" to audio.copyOfRange(start, start + size)
            }
        }
        val expected = mutableMapOf<String, String?>()
        val verifyStart = SystemClock.elapsedRealtime()
        val verified = checkNotNull(repository.acquireVerified(detector))
        val verifyMs = SystemClock.elapsedRealtime() - verifyStart
        verified.use {
            for ((run, threads) in listOf(1, 2, 4, 4, 2, 1).withIndex()) {
                val start = SystemClock.elapsedRealtime()
                val cpu = Process.getElapsedCpuTime()
                SpeechLanguageDetector(context, detector, -1, threads).use { engine ->
                    Log.i("SeliaSpeakRoutePower", "detector_threads model=${detector.id} run=$run threads=$threads " +
                        "verify_ms=$verifyMs load_ms=${SystemClock.elapsedRealtime() - start} load_cpu_ms=${Process.getElapsedCpuTime() - cpu}")
                    for ((name, audio) in cases) {
                        val decodeStart = SystemClock.elapsedRealtime()
                        val decodeCpu = Process.getElapsedCpuTime()
                        val label = engine.detect(audio)
                        val decodeMs = SystemClock.elapsedRealtime() - decodeStart
                        val cpuMs = Process.getElapsedCpuTime() - decodeCpu
                        if (run == 0) expected[name] = label else assertEquals(name, expected[name], label)
                        if (name.endsWith("-final")) assertEquals(name.substringBefore('-'), label)
                        Log.i("SeliaSpeakRoutePower", "detector_threads model=${detector.id} run=$run threads=$threads " +
                            "case=$name label=$label detect_ms=$decodeMs detect_cpu_ms=$cpuMs")
                    }
                }
            }
        }
    }

    @Test
    fun compareRepeatedDetectorVerificationOnSameAudio() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Route workload is opt-in", arguments.getString("powerRouteBenchmark") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = selectedTestDetector()
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val audio = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val prefix = audio.copyOf(AudioCapture.SAMPLE_RATE * 3)
        val finalContext = audio + audio
        val config = SpeakConfig(activeModelId = zipformer.id, language = "en", routingEnabled = true,
            detectorModelId = detector.id, routes = mapOf("en" to zipformer.id))
        check(repository.isInstalled(zipformer)) { "Install the routed English recognizer" }

        fun checkRoute(samples: FloatArray) {
            val language = SpeechLanguageDetector(context, detector).use { it.detect(samples) }
            assertEquals("en", language)
            assertEquals(zipformer, SpeakSettings.selectModel(config, language, setOf(zipformer.id)))
        }

        for ((run, retainLease) in listOf(false, true, true, false).withIndex()) {
            var checks = 0
            var verifyMs = 0L
            var verifyCpu = 0L
            suspend fun <T> verify(work: suspend () -> T): T {
                checks++
                val wall = SystemClock.elapsedRealtime()
                val cpu = Process.getElapsedCpuTime()
                return work().also {
                    verifyMs += SystemClock.elapsedRealtime() - wall
                    verifyCpu += Process.getElapsedCpuTime() - cpu
                }
            }
            val start = SystemClock.elapsedRealtime()
            val cpuStart = Process.getElapsedCpuTime()
            if (retainLease) {
                verify { checkNotNull(repository.acquireVerified(detector)) }.use {
                    checkRoute(prefix)
                    checkRoute(finalContext)
                }
            } else {
                for (samples in listOf(prefix, finalContext)) {
                    verify { check(repository.verify(detector)) }
                    checkRoute(samples)
                }
            }
            Log.i("SeliaSpeakRoutePower", "detector=${detector.id} run=$run lease=$retainLease checks=$checks " +
                "verify_ms=$verifyMs verify_cpu_ms=$verifyCpu wall_ms=${SystemClock.elapsedRealtime() - start} " +
                "cpu_ms=${Process.getElapsedCpuTime() - cpuStart}")
        }
    }

    @Test
    fun recordBatteryGaugeAndProcessCpuForRepresentativeWorkloads() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Power benchmark is opt-in", arguments.getString("powerBenchmark") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val meter = DictationPowerMeter(context, arguments.getString("powerBatteryOnly") == "true")
        val repository = ModelRepository(context)
        val samples = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val orukeetOnly = arguments.getString("powerOrukeet") == "true"
        val speechIds = if (orukeetOnly) listOf(ModelCatalog.ORUKEET_MODEL_ID)
        else listOf("zipformer-en-streaming", "parakeet-tdt-v3-int8")
        val speechModels = speechIds.map { requireNotNull(ModelCatalog.byId(it)) }
        val cleanup = if (orukeetOnly) null else requireNotNull(ModelCatalog.byId("qwen3-06b-editing"))
        val models = speechModels + listOfNotNull(cleanup)
        check(models.all(repository::isInstalled)) {
            "Install ${models.joinToString { it.name }} before measuring"
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.prepareForPowerBenchmark() }
            meter.runPhases {
                repeat(2) { round ->
                    meter.measure(round, "idle") { }
                    val order = if (round == 0) speechModels else speechModels.asReversed()
                    for (model in order) meter.measure(round, model.id) {
                        check(repository.verify(model)) { "Speech model verification failed" }
                        LocalRecognizer(context, model, "en".takeIf { model.manualLanguage }).use { engine ->
                            val result = if (model.streaming) engine.openStream().use { stream ->
                                val started = SystemClock.elapsedRealtime()
                                for (offset in samples.indices step 1_600) {
                                    val end = minOf(offset + 1_600, samples.size)
                                    delay((started + end * 1_000L / AudioCapture.SAMPLE_RATE - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                                    stream.accept(samples.copyOfRange(offset, end))
                                }
                                stream.finish()
                            } else {
                                delay(samples.size * 1_000L / AudioCapture.SAMPLE_RATE)
                                engine.transcribe(samples)
                            }
                            assertTrue("Benchmark fixture yielded no useful transcript", result.text.length > 20)
                        }
                    }
                    if (cleanup != null) meter.measure(round, cleanup.id) {
                        check(repository.verify(cleanup)) { "Cleanup model verification failed" }
                        SemanticEngine(context, cleanup).use { engine ->
                            val result = engine.editSession("The meeting is at five. Never mind, just say OK.", "en")
                            assertTrue("Benchmark fixture yielded no useful cleanup result", result.isNotBlank())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun gaugeCoverageRequiresAdjacentSupportedReadings() {
        val samples = listOf(
            DictationPowerMeter.GaugeSample(0, -100),
            DictationPowerMeter.GaugeSample(500, null),
            DictationPowerMeter.GaugeSample(1_000, -300),
            DictationPowerMeter.GaugeSample(1_500, -500),
        )
        assertEquals(DictationPowerMeter.GaugeSummary(500, -400, -56), DictationPowerMeter.calculate(samples))
        assertEquals(DictationPowerMeter.GaugeSummary(0, null, null), DictationPowerMeter.calculate(samples.take(3)))
    }

    @Test
    fun gaugeCoverageExcludesMissedReadingsDespiteSupportedEndpoints() {
        val samples = listOf(
            DictationPowerMeter.GaugeSample(0, -100),
            DictationPowerMeter.GaugeSample(1_000, -100),
            DictationPowerMeter.GaugeSample(1_540, -300),
            DictationPowerMeter.GaugeSample(5_540, -500),
            DictationPowerMeter.GaugeSample(6_040, -700),
        )
        assertEquals(DictationPowerMeter.GaugeSummary(1_040, -392, -113), DictationPowerMeter.calculate(samples))
        assertEquals(DictationPowerMeter.GaugeSummary(0, null, null), DictationPowerMeter.calculate(samples.take(2)))
    }

    @Test
    fun reconnectInvalidatesTheRunEvenIfTheNextSampleIsUnplugged() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val monitor = BatteryConnectionMonitor()
        monitor.requireDischarge(discharging = true, where = "before the run")
        monitor.onReceive(context, Intent(Intent.ACTION_POWER_CONNECTED))
        monitor.onReceive(context, Intent(Intent.ACTION_POWER_DISCONNECTED))
        val failure = runCatching {
            monitor.requireDischarge(discharging = true, where = "before the next stage")
        }.exceptionOrNull()
        assertTrue("A power event must invalidate the full measurement", failure is IllegalStateException)
    }
}

internal fun android.view.Window.prepareForPowerBenchmark() {
    addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    attributes = attributes.apply { screenBrightness = 0.35f }
}

internal class DictationPowerMeter(
    private val context: Context,
    private val batteryOnly: Boolean,
    private val fixedWorkWindow: Boolean = false,
    private val report: AtomicFile? = null,
) {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val runId = UUID.randomUUID().toString()
    private var powerMonitor: BatteryConnectionMonitor? = null
    private var emittedStages = 0
    private val reportLines = mutableListOf<String>()

    suspend fun runPhases(work: suspend () -> Unit) {
        try {
            if (batteryOnly) {
                awaitBatteryPower()
                val monitor = BatteryConnectionMonitor()
                ContextCompat.registerReceiver(
                    context, monitor, IntentFilter(Intent.ACTION_POWER_CONNECTED), ContextCompat.RECEIVER_EXPORTED,
                )
                powerMonitor = monitor
                requireBatteryPower("before the run")
            }
            logMeasurement(runRecord("started"))
            work()
            if (batteryOnly) withContext(Dispatchers.Main.immediate) { requireBatteryPower("at the end of the run") }
            val completed = runRecord("completed")
            report?.let { saveReport(it, completed) }
            Log.i("SeliaSpeakPower", completed)
        } catch (error: Throwable) {
            val invalid = runRecord("invalid")
            Log.i("SeliaSpeakPower", invalid)
            try {
                report?.let { saveReport(it, invalid) }
            } catch (reportError: Exception) {
                error.addSuppressed(reportError)
            }
            throw error
        } finally {
            powerMonitor?.let(context::unregisterReceiver)
            powerMonitor = null
        }
    }

    private suspend fun awaitBatteryPower() {
        Log.i("SeliaSpeakPower", "Waiting for physical discharge: ${batteryState()} run_id=$runId")
        val unplugged = withTimeoutOrNull(60_000) {
            while (!isDischarging()) delay(500)
            true
        }
        check(unplugged == true) { "No unplugged battery discharge observed. No power stages recorded." }
    }

    suspend fun measure(
        round: Int,
        phase: String,
        work: suspend () -> Unit,
    ) = coroutineScope {
        requireBatteryPower("before $phase")
        val initial = batteryState()
        val start = SystemClock.elapsedRealtime()
        val cpuStart = Process.getElapsedCpuTime()
        val gauge = mutableListOf<GaugeSample>()
        val sampler = launch(Dispatchers.Default) {
            while (true) {
                requireBatteryPower("during $phase")
                val now = SystemClock.elapsedRealtime()
                val current = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                gauge += GaugeSample(now, current.takeUnless { it == Long.MIN_VALUE })
                delay(GAUGE_SAMPLE_INTERVAL_MS)
            }
        }
        val workMs: Long
        val workCpuMs: Long
        try {
            val workStart = SystemClock.elapsedRealtime()
            val workCpuStart = Process.getElapsedCpuTime()
            if (fixedWorkWindow) withTimeout((STAGE_WINDOW_MS - (workStart - start)).coerceAtLeast(0)) { work() }
            else work()
            val workEnd = SystemClock.elapsedRealtime()
            check(!fixedWorkWindow || workEnd - start <= STAGE_WINDOW_MS) { "Power workload exceeded its stage window" }
            workMs = workEnd - workStart
            workCpuMs = Process.getElapsedCpuTime() - workCpuStart
            delay((STAGE_WINDOW_MS - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(0))
        } finally {
            sampler.cancelAndJoin()
        }
        val end = SystemClock.elapsedRealtime()
        val cpuMs = Process.getElapsedCpuTime() - cpuStart
        requireBatteryPower("at the end of $phase")
        val final = batteryState()
        val (coverage, meanMicroamps, integralNanoampHours) = calculate(gauge)
        val chargeDelta = initial.chargeMicroampHours?.let { startCharge -> final.chargeMicroampHours?.minus(startCharge) }
        val energyDelta = initial.energyNanowattHours?.let { startEnergy -> final.energyNanowattHours?.minus(startEnergy) }
        val currents = gauge.mapNotNull { it.microamps }
        val stageIndex = emittedStages + 1
        logMeasurement("round=$round stage=$phase battery_only=$batteryOnly wall_ms=${end - start} work_ms=$workMs " +
            "cpu_ms=$cpuMs work_cpu_ms=$workCpuMs samples=${currents.size} " +
            "coverage_ms=$coverage mean_ua=${meanMicroamps ?: "unsupported"} " +
            "min_ua=${currents.minOrNull()} max_ua=${currents.maxOrNull()} " +
            "initial=$initial final=$final run_id=$runId stage_index=$stageIndex " +
            "current_integral_nah=${integralNanoampHours ?: "unsupported"} " +
            "charge_delta_uah=${chargeDelta ?: "unsupported"} energy_delta_nwh=${energyDelta ?: "unsupported"}")
        emittedStages = stageIndex
    }

    fun recordDictationTranscript(
        language: String, referenceWords: Int, edits: Int, firstWordMatches: Boolean, lastWordMatches: Boolean,
    ) {
        logMeasurement("run_id=$runId event=dictation_transcript for_stage=${emittedStages + 1} language=$language " +
            "reference_words=$referenceWords word_edits=$edits first_word_matches=$firstWordMatches " +
            "last_word_matches=$lastWordMatches")
    }

    fun recordOverlayConditions(
        livePreview: Boolean, mediaVolume: Int, maximumMediaVolume: Int, mixedPlaybackMs: Long? = null,
    ) {
        val mixed = mixedPlaybackMs?.let { " mixed_playback_ms=$it" }.orEmpty()
        logMeasurement("run_id=$runId event=overlay_conditions live_preview=$livePreview " +
            "media_volume=$mediaVolume maximum_media_volume=$maximumMediaVolume$mixed")
    }

    fun recordDictationTiming(
        recordingMs: Long, recordingCpuMs: Long, stopMs: Long, stopCpuMs: Long, undoVerified: Boolean,
    ) {
        logMeasurement("run_id=$runId event=dictation_timing for_stage=${emittedStages + 1} battery_only=$batteryOnly " +
            "recording_ms=$recordingMs recording_cpu_ms=$recordingCpuMs stop_ms=$stopMs stop_cpu_ms=$stopCpuMs " +
            "undo_verified=$undoVerified")
    }

    fun recordVerifiedRoute(model: String, language: String, previewModels: Pair<String, String>? = null) {
        val preview = previewModels?.let { (opening, resumed) ->
            " opening_model=$opening preview_model=$resumed"
        }.orEmpty()
        logMeasurement("run_id=$runId event=verified_route for_stage=$emittedStages model=$model language=$language$preview")
    }

    fun recordLocalTraffic(sentBytes: Long, receivedBytes: Long) {
        logMeasurement("run_id=$runId event=app_network_traffic tx_bytes=$sentBytes rx_bytes=$receivedBytes")
        check(sentBytes == 0L && receivedBytes == 0L) { "The local dictation run did not have zero app network traffic" }
    }

    fun recordModelVerification(modelIds: Set<String>, reused: Boolean) {
        val event = if (reused) "recent_model_verification" else "full_model_verification"
        logMeasurement("run_id=$runId event=$event for_stage=$emittedStages " +
            "models=${modelIds.sorted().joinToString(",")}")
    }

    private fun runRecord(event: String) =
        "run_id=$runId event=$event battery_only=$batteryOnly stages=$emittedStages"

    private fun logMeasurement(message: String) {
        if (report != null) reportLines += message
        Log.i("SeliaSpeakPower", message)
    }

    private fun saveReport(file: AtomicFile, terminal: String) {
        val bytes = (reportLines + terminal).joinToString(separator = "\n", postfix = "\n").toByteArray()
        val output = file.startWrite()
        try {
            output.write(bytes)
            output.fd.sync()
        } catch (error: IOException) {
            file.failWrite(output)
            throw error
        }
        file.finishWrite(output)
        // AtomicFile can log a commit failure without throwing. Reopen the result before announcing completion.
        if (!file.readFully().contentEquals(bytes)) {
            throw IOException("The saved power report does not match the run")
        }
    }

    private fun requireBatteryPower(where: String) {
        if (batteryOnly) checkNotNull(powerMonitor).requireDischarge(isDischarging(), where)
    }

    private fun batteryState(): BatterySnapshot {
        val state = batteryIntent()
        return BatterySnapshot(
            state?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1),
            state?.getIntExtra(BatteryManager.EXTRA_STATUS, -1),
            state?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1),
            state?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1),
            battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeUnless { it == Long.MIN_VALUE },
            battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER).takeUnless { it == Long.MIN_VALUE },
        )
    }

    private fun batteryIntent(): Intent? =
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

    private fun isDischarging(): Boolean {
        val status = batteryIntent() ?: return false
        return status.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) == 0 &&
            status.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_DISCHARGING
    }

    data class GaugeSample(val time: Long, val microamps: Long?)

    data class GaugeSummary(val coverageMs: Long, val meanMicroamps: Int?, val integralNanoampHours: Long?)

    private data class BatterySnapshot(
        val plugged: Int?,
        val status: Int?,
        val voltageMillivolts: Int?,
        val temperatureDeciCelsius: Int?,
        val chargeMicroampHours: Long?,
        val energyNanowattHours: Long?,
    ) {
        override fun toString(): String =
            "$plugged/$status/$voltageMillivolts/$temperatureDeciCelsius/$chargeMicroampHours/$energyNanowattHours"
    }

    companion object {
        private const val STAGE_WINDOW_MS = 20_000L
        private const val GAUGE_SAMPLE_INTERVAL_MS = 500L
        private const val MICROAMP_MILLISECONDS_PER_NANOAMP_HOUR = 3_600.0

        fun calculate(samples: List<GaugeSample>): GaugeSummary {
            var coverage = 0L
            var weighted = 0.0
            for (index in 1 until samples.size) {
                val left = samples[index - 1]
                val right = samples[index]
                val startCurrent = left.microamps ?: continue
                val endCurrent = right.microamps ?: continue
                val duration = right.time - left.time
                // Allow scheduler jitter, but do not interpolate across a missed sampling interval.
                if (duration !in 1L until 2 * GAUGE_SAMPLE_INTERVAL_MS) continue
                coverage += duration
                weighted += duration * (startCurrent.toDouble() + endCurrent) / 2.0
            }
            if (coverage == 0L) return GaugeSummary(0, null, null)
            return GaugeSummary(coverage, (weighted / coverage).roundToInt(),
                (weighted / MICROAMP_MILLISECONDS_PER_NANOAMP_HOUR).roundToLong())
        }
    }
}

internal class BatteryConnectionMonitor : BroadcastReceiver() {
    private val reconnected = AtomicBoolean(false)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_POWER_CONNECTED) reconnected.set(true)
    }

    fun requireDischarge(discharging: Boolean, where: String) {
        check(discharging && !reconnected.get()) { "External power observed $where" }
    }
}

@RunWith(AndroidJUnit4::class)
class RecognitionModelInstrumentedTest {
    @Test
    fun comparesFreshNemotronStreamsAtTheFixtureLanguageBoundary() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nemotronFreshStream") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        val (english, czech) = continuousBilingualFixtures(context)
        val samples = publicFixturePcm16(english + czech).normalizedPcm16()
        val rate = AudioCapture.SAMPLE_RATE
        val expectedEnglish = ENGLISH_REFERENCE.wordsOnly()
        val expectedCzech = CZECH_REFERENCE.wordsOnly()
        val expected = "$expectedEnglish $expectedCzech"
        DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
            files.verify(model)
            LocalRecognizer(context, model, null).use { engine ->
                val joined = engine.transcribe(samples).text.wordsOnly()
                Log.i("SeliaSpeakQA", "nemotron_fresh joined_edits=${wordEdits(expected, joined)} text=$joined")
                val opening = engine.transcribe(samples, splitOrukeetAtPauses = false, span = 0 until english.size)
                    .text.wordsOnly()
                for (offsetMs in listOf(-640, -320, 0, 160)) {
                    val start = english.size + offsetMs * rate / 1_000
                    val before = SystemClock.elapsedRealtime()
                    val ending = engine.transcribe(samples, splitOrukeetAtPauses = false, span = start..samples.lastIndex)
                        .text.wordsOnly()
                    val elapsed = SystemClock.elapsedRealtime() - before
                    Log.i("SeliaSpeakQA", "nemotron_fresh offset_ms=$offsetMs " +
                        "english_edits=${wordEdits(expectedEnglish, opening)} czech_edits=${wordEdits(expectedCzech, ending)} " +
                        "elapsed_ms=$elapsed text=$ending")
                }
            }
        }
    }

    @Test
    fun comparesDecodersAtTheKnownBlankRecoveryBoundary() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("blankRecoveryBoundary") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        if (arguments.getString("blankRecoveryBoundaryCorpus") == "true") {
            val compareAlternatives = arguments.getString("blankRecoveryBoundaryAlternatives") == "true"
            val compareStop = arguments.getString("blankRecoveryBoundaryStopComparison") == "true"
            require(!compareAlternatives || compareStop)
            compareDecodersOnPinnedBoundaries(context, repository,
                compareStop = compareStop, compareAlternatives = compareAlternatives)
            return@runBlocking
        }
        val rate = AudioCapture.SAMPLE_RATE
        val inputs = listOf(true, false).associateWith { trim ->
            val (first, second, czech) = shortBilingualRecoveryClips(context, trim)
            val mixed = first + second + czech
            val pcm = publicFixturePcm16(mixed).normalizedPcm16()
            val seam = (pcm.size - mixed.size) / 2 + first.size + second.size
            pcm to seam
        }
        for ((id, languages) in listOf(
            ModelCatalog.PARAKEET_V3_MODEL_ID to listOf("en", "cs"),
            ModelCatalog.PARAKEET_V2_MODEL_ID to listOf("en"),
            "zipformer-en-streaming" to listOf("en"),
            ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID to listOf("cs"),
            ModelCatalog.ORUKEET_MODEL_ID to listOf("en", "cs"),
        )) {
            val model = checkNotNull(ModelCatalog.byId(id))
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, languages.singleOrNull().takeIf { model.manualLanguage }).use { recognizer ->
                    for ((trim, input) in inputs) {
                        val (pcm, seam) = input
                        val speech = SpeechGate().speechRange(pcm, rate).audio
                        val cuts = if (trim) listOf(90_400, seam, seam + rate / 10) else listOf(seam)
                        for (cut in cuts) for (language in languages) {
                            val (reference, span) = if (language == "en") {
                                BLANK_RECOVERY_ENGLISH to (speech.first until cut)
                            } else BLANK_RECOVERY_CZECH to (cut..speech.last)
                            val started = SystemClock.elapsedRealtime()
                            val words = recognizer.transcribe(pcm, splitOrukeetAtPauses = false, span = span).text.wordsOnly()
                            Log.i("SeliaSpeakQA", "blank_boundary trim=$trim model=$id language=$language " +
                                "cut=$cut seam=$seam first=${span.first} end=${span.last + 1} " +
                                "edits=${wordEdits(reference.wordsOnly(), words)} elapsed_ms=${SystemClock.elapsedRealtime() - started} text=$words")
                        }
                    }
                }
            }
        }
    }

    private suspend fun compareDecodersOnPinnedBoundaries(
        context: Context, repository: ModelRepository, compareStop: Boolean, compareAlternatives: Boolean,
    ) {
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate(paddingMs = 20)
        val pairs = loadPinnedShortBilingualPairs(File(context.filesDir, "short-full-routing"))
        data class BoundaryInput(
            val pair: Int, val first: BenchmarkCase, val last: BenchmarkCase,
            val samples: FloatArray, val seam: Int, val span: IntRange,
        )
        val inputs = pairs.flatMapIndexed { index, (english, czech) ->
            val orders = if (compareStop) listOf(english to czech, czech to english) else listOf(english to czech)
            orders.map { (first, last) ->
                val opening = if (compareStop) gate.trim(first.samples, rate) else first.samples
                val ending = if (compareStop) gate.trim(last.samples, rate) else last.samples
                val joined = opening + ending
                val lead = rate / 2
                val audio = if (compareStop) joined + FloatArray(3 * rate / 2) else joined
                val samples = publicFixturePcm16(audio).normalizedPcm16()
                val span = if (compareStop) {
                    val bounds = SpeechGate().speechRange(samples, rate)
                    orukeetDecodeSpan(CapturedSpeech(samples, bounds))
                } else lead until lead + joined.size
                val seam = lead + opening.size
                check(seam > span.first && seam <= span.last)
                BoundaryInput(index, first, last, samples, seam, span)
            }
        }

        val bilingual = setOf("en", "cs")
        val decoders = if (compareAlternatives) listOf(
            ModelCatalog.ORUKEET_MODEL_ID to bilingual,
            ModelCatalog.PARAKEET_V3_MODEL_ID to bilingual,
            "nemotron-3-5-streaming-560ms-int8" to bilingual,
            "whisper-base-int8" to bilingual,
            "whisper-base-int8" to setOf("en"),
            "whisper-base-int8" to setOf("cs"),
        ) else buildList {
            add(ModelCatalog.PARAKEET_V3_MODEL_ID to bilingual)
            add(ModelCatalog.ORUKEET_MODEL_ID to bilingual)
            add("zipformer-en-streaming" to setOf("en"))
            add(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID to setOf("cs"))
            if (compareStop) add(ModelCatalog.PARAKEET_V2_MODEL_ID to setOf("en"))
        }
        for ((id, languages) in decoders) {
            val model = checkNotNull(ModelCatalog.byId(id))
            checkNotNull(repository.acquireVerified(model)).use {
                val hint = languages.singleOrNull().takeIf { model.manualLanguage }
                val openingStarted = SystemClock.elapsedRealtime()
                val openingCpu = Process.getElapsedCpuTime()
                LocalRecognizer(context, model, hint).use { recognizer ->
                    if (compareStop) Log.i("SeliaSpeakQA", "boundary_open model=$id hint=$hint " +
                        "wall_ms=${SystemClock.elapsedRealtime() - openingStarted} cpu_ms=${Process.getElapsedCpuTime() - openingCpu}")
                    for ((pair, first, last, pcm, seam, span) in inputs) {
                        val order = "${first.language}_${last.language}"
                        if (compareStop && (id == ModelCatalog.ORUKEET_MODEL_ID || compareAlternatives && hint == null)) {
                            val reference = (first.reference + last.reference).joinToString(" ").wordsOnly()
                            val started = SystemClock.elapsedRealtime()
                            val cpu = Process.getElapsedCpuTime()
                            val decoded = recognizer.transcribe(pcm, splitOrukeetAtPauses = true, span = span)
                            val elapsed = SystemClock.elapsedRealtime() - started
                            val cpuMs = Process.getElapsedCpuTime() - cpu
                            val words = decoded.text.wordsOnly()
                            Log.i("SeliaSpeakQA", "boundary_whole pair=$pair order=$order model=$id span=$span seam=$seam " +
                                "edits=${wordEdits(reference, words)} elapsed_ms=$elapsed cpu_ms=$cpuMs " +
                                "expected=$reference actual=$words")
                        }
                        for ((case, part) in listOf(first to (span.first until seam), last to (seam..span.last))) {
                            if (case.language !in languages) continue
                            val reference = case.reference.joinToString(" ").wordsOnly()
                            val started = SystemClock.elapsedRealtime()
                            val cpu = Process.getElapsedCpuTime()
                            val decoded = recognizer.transcribe(pcm, splitOrukeetAtPauses = false, span = part)
                            val elapsed = SystemClock.elapsedRealtime() - started
                            val cpuMs = Process.getElapsedCpuTime() - cpu
                            val words = decoded.text.wordsOnly()
                            Log.i("SeliaSpeakQA", "pinned_boundary pair=$pair model=$id case=${case.name} language=${case.language} " +
                                "start=${part.first} end=${part.last + 1} edits=${wordEdits(reference, words)} " +
                                "elapsed_ms=$elapsed expected=$reference actual=$words" +
                                if (compareStop) " order=$order cpu_ms=$cpuMs hint=$hint" else "")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun comparesCompactBilingualRecognitionOnAudioPrefixes() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("psyOfflinePreview") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val parakeet = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val source = "https://huggingface.co/pantinor/transcribepsy-250m-eu-sherpa"
        val pinned = "$source/resolve/6a233aada1e8888233c788e9c8a1632db8f814ff"
        val psy = parakeet.copy(
            id = "transcribepsy-eu-probe", name = "TranscribePsy 250M EU", sourceUrl = source,
            license = "Apache-2.0", benchmarks = emptyList(),
            files = listOf(
                ModelFile("encoder.onnx", "$pinned/encoder.onnx", 269_930_725,
                    "b8bb98c98e0eaba9f7005abf0e30ec17aa386a8bbe1d6cd45c9ddb685a041cac"),
                ModelFile("decoder.onnx", "$pinned/decoder.onnx", 8_543_695,
                    "2c0e8d272d5c42754538883581fc422b191f0cd7f7a3e3406ccdd08d08a14cad"),
                ModelFile("joiner.onnx", "$pinned/joiner.onnx", 6_109_808,
                    "1501bd4cc2943d22294564c86f7ec35a0417c650fddc8f5d293b719d1a5304ef"),
                ModelFile("tokens.txt", "$pinned/tokens.txt", 93_939,
                    "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
            ),
        )
        val repository = ModelRepository(File(context.filesDir, "models/catalog-v1"), listOf(parakeet, psy), { SpeakConfig() })
        val rate = AudioCapture.SAMPLE_RATE
        val (english, czech) = continuousBilingualFixtures(context)
        val cases = mutableListOf(
            Triple("en", english, ENGLISH_REFERENCE),
            Triple("cs", czech, CZECH_REFERENCE),
            Triple("en_cs", english + czech, "$ENGLISH_REFERENCE $CZECH_REFERENCE"),
            Triple("cs_en", czech + english, "$CZECH_REFERENCE $ENGLISH_REFERENCE"),
        )
        if (args.getString("psyHeldOut") == "true") {
            val (samples, reference) = shortBilingualRecoveryFixture(context)
            cases.add(Triple("heldout_en_cs", samples, reference))
        }
        for (model in listOf(parakeet, psy, psy, parakeet)) {
            DictationModelFiles(repository::acquireVerified).use { files ->
                files.verify(model)
                val opening = SystemClock.elapsedRealtime()
                val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = rate, featureDim = 128),
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = repository.file(model, "encoder.onnx").path,
                            decoder = repository.file(model, "decoder.onnx").path,
                            joiner = repository.file(model, "joiner.onnx").path,
                        ),
                        tokens = repository.file(model, "tokens.txt").path,
                        modelType = "nemo_transducer",
                        numThreads = 1,
                    ),
                ))
                try {
                    Log.i("SeliaSpeakQA", "compact_bilingual model=${model.id} open_ms=${SystemClock.elapsedRealtime() - opening}")
                    for ((name, sourceAudio, reference) in cases) {
                        val samples = publicFixturePcm16(sourceAudio).normalizedPcm16()
                        val cuts = if (name in setOf("en_cs", "cs_en")) listOf(rate, rate / 2, 0) else listOf(0)
                        for (shortOfEnd in cuts) {
                            val clock = SystemClock.elapsedRealtime()
                            val cpu = Process.getElapsedCpuTime()
                            val stream = recognizer.createStream()
                            val text = try {
                                stream.acceptWaveform(samples.copyOf(samples.size - shortOfEnd), rate)
                                recognizer.decode(stream)
                                recognizer.getResult(stream).text
                            } finally {
                                stream.release()
                            }
                            val elapsed = SystemClock.elapsedRealtime() - clock
                            val cpuMs = Process.getElapsedCpuTime() - cpu
                            val edits = wordEdits(reference.wordsOnly(), text.wordsOnly())
                            Log.i("SeliaSpeakQA", "compact_bilingual model=${model.id} fixture=$name " +
                                "short_samples=$shortOfEnd elapsed_ms=$elapsed cpu_ms=$cpuMs edits=$edits " +
                                "pss_kib=${Debug.getPss()} text=$text")
                        }
                    }
                } finally {
                    recognizer.release()
                }
            }
        }
    }

    @Test
    fun decodesCaptureSpanLikeACroppedCopy() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("captureSpanCheck") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val phrase = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val models = listOf(ModelCatalog.ORUKEET_MODEL_ID, "parakeet-tdt-v2-int8", "whisper-base-int8", "zipformer-en-streaming")
        for ((index, id) in models.withIndex()) {
            val model = requireNotNull(ModelCatalog.byId(id))
            val repetitions = if (model.streaming) 1 else 7
            val step = phrase.size + 12_800
            val span = 137 until 137 + (repetitions - 1) * step + phrase.size
            val capture = FloatArray(span.last + 173)
            capture.fill(0.8f, 0, span.first)
            capture.fill(-0.8f, span.last + 1)
            repeat(repetitions) { phrase.copyInto(capture, span.first + it * step) }

            DictationModelFiles(repository::acquireVerified).use { files ->
                files.verify(model)
                LocalRecognizer(context, model, "en".takeIf { model.manualLanguage }).use { recognizer ->
                    var expected: RecognitionResult? = null
                    val order = listOf(false, true, true, false).map { if (index % 2 == 0) it else !it }
                    for ((trial, useSpan) in order.withIndex()) {
                        val allocatedBefore = artAllocatedBytes()
                        val started = SystemClock.elapsedRealtime()
                        val result = if (useSpan) recognizer.transcribe(capture, splitOrukeetAtPauses = true, span = span)
                        else recognizer.transcribe(capture.copyOfRange(span.first, span.last + 1))
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val allocated = artAllocationDelta(allocatedBefore)
                        if (expected == null) {
                            assertTrue(result.text.isNotBlank())
                            expected = result
                        } else assertEquals(expected, result)
                        Log.i("SeliaSpeakQA", "capture_span model=$id trial=$trial ranged=$useSpan samples=${span.count()} " +
                            "wall_ms=$elapsed allocated_bytes=$allocated")
                    }
                }
            }
        }
    }

    @Test
    fun measuresPreparingFinalAudioAtTheCaptureLimit() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("captureSpanCheck") == "true")
        val capture = FloatArray(900 * AudioCapture.SAMPLE_RATE)
        val range = 137 until capture.size - 173
        capture[range.first] = 0.25f
        capture[range.last] = -0.5f
        val bounds = SpeechGate.Bounds(range, range.count())
        for ((trial, useSpan) in listOf(false, true, true, false).withIndex()) {
            val allocatedBefore = artAllocatedBytes()
            val started = SystemClock.elapsedRealtimeNanos()
            val speech = CapturedSpeech(capture, bounds)
            val samples = if (useSpan) speech.samples else speech.trimmed()
            val selected = if (useSpan) speech.bounds.audio else samples.indices
            val elapsed = SystemClock.elapsedRealtimeNanos() - started
            val allocated = artAllocationDelta(allocatedBefore)
            assertEquals(range.count(), selected.count())
            assertEquals(capture[range.first], samples[selected.first], 0f)
            assertEquals(capture[range.last], samples[selected.last], 0f)
            Log.i("SeliaSpeakQA", "capture_prepare trial=$trial ranged=$useSpan samples=${selected.count()} " +
                "wall_us=${elapsed / 1_000} allocated_bytes=$allocated")
        }
    }

    private fun artAllocatedBytes(): Long? = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()

    private fun artAllocationDelta(before: Long?): String {
        val after = artAllocatedBytes()
        return when {
            before == null || after == null -> "unavailable"
            after < before -> "decreased"
            else -> (after - before).toString()
        }
    }

    @Test
    fun pcm16RelayMatchesFloatPreviewAndFinalOnTheSameSamples() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pcmRelayReplay") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val cases = listOf(
            Triple("nemotron-3-5-streaming-560ms-int8", "cs",
                pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)),
            Triple("zipformer-en-streaming", "en",
                pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)),
        )
        for ((modelId, language, clip) in cases) {
            val model = requireNotNull(ModelCatalog.byId(modelId))
            val pcm = ShortArray(clip.size) { (clip[it] * 32_768f).roundToInt().coerceIn(-32_768, 32_767).toShort() }
            val chunks = pcm.indices.step(4_096).map { pcm.copyOfRange(it, minOf(it + 4_096, pcm.size)) }
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, language).use { engine ->
                    val old = engine.openStream().use { stream ->
                        val partials = chunks.map { chunk -> stream.accept(FloatArray(chunk.size) { chunk[it] / 32_768f }) }
                        partials + stream.finish()
                    }
                    val new = engine.openStream().use { stream ->
                        val partials = chunks.map(stream::acceptPcm16)
                        partials + stream.finish()
                    }
                    assertEquals("$modelId preview and final", old, new)
                    assertTrue(new.dropLast(1).any { it.text.isNotBlank() })
                    assertTrue(new.last().text.isNotBlank())
                    Log.i("SeliaSpeakQA", "pcm_replay model=$modelId language=$language matched_chunks=${chunks.size} final_match=true")
                }
            }
        }
    }

    @Test
    fun countsStreamingNativeResultReadsOnTheSameAudio() = runBlocking<Unit>(Dispatchers.Default) {
        val mode = InstrumentationRegistry.getArguments().getString("streamingResultReads")
        assumeTrue(mode in listOf("baseline", "candidate"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val clip = publicFixturePcm16(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256))
        val models = listOf("zipformer-en-streaming", "nemotron-3-5-streaming-560ms-int8", "parakeet-unified-en-560ms-int8")
        for (id in models) {
            val spec = checkNotNull(ModelCatalog.byId(id))
            val unified = spec.family == ModelFamily.PARAKEET_UNIFIED
            val gap = AudioCapture.SAMPLE_RATE / 2
            val joined = ShortArray(if (unified) clip.size else clip.size * 3 + gap * 2)
            repeat(if (unified) 1 else 3) { clip.copyInto(joined, it * (clip.size + gap)) }
            val chunks = joined.indices.step(4_096).map { joined.copyOfRange(it, minOf(it + 4_096, joined.size)) }
            checkNotNull(repository.acquireVerified(spec)).use {
                LocalRecognizer(context, spec, "en".takeIf { spec.manualLanguage }).use { recognizer ->
                    check(LocalRecognizer.observeStreamingResultReadForTest == null)
                    var reads = 0
                    LocalRecognizer.observeStreamingResultReadForTest = { reads++ }
                    try {
                        repeat(if (unified) 1 else 2) { trial ->
                            reads = 0
                            val (results, wallMs, cpuMs) = recognizer.openStream().use { stream ->
                                val cpu = Process.getElapsedCpuTime()
                                val start = SystemClock.elapsedRealtime()
                                val partials = chunks.map(stream::acceptPcm16)
                                val results = partials + stream.finish()
                                Triple(results, SystemClock.elapsedRealtime() - start, Process.getElapsedCpuTime() - cpu)
                            }
                            val content = results.joinToString("\u0000") { "${it.language.orEmpty()}\u0001${it.text}" }
                            val digest = MessageDigest.getInstance("SHA-256").digest(content.toByteArray())
                                .joinToString("") { "%02x".format(it) }
                            Log.i("SeliaSpeakQA", "stream_result_reads mode=$mode model=$id trial=$trial " +
                                "chunks=${chunks.size} reads=$reads wall_ms=$wallMs cpu_ms=$cpuMs digest=$digest")
                            assertTrue(results.last().text.isNotBlank())
                            if (mode == "baseline") assertEquals(chunks.size + 1, reads)
                            else assertTrue("$id should reuse the result when no audio was decoded", reads in 2..chunks.size)
                        }
                    } finally {
                        LocalRecognizer.observeStreamingResultReadForTest = null
                    }
                }
            }
        }
    }

    @Test
    fun failedRoutedPreviewStillAllowsFinalModelSwitch() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("failedRoutedPreview") == "true")
        val linkageFailure = arguments.getString("previewLinkageFailure") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val english = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val detector = checkNotNull(ModelCatalog.byId("whisper-base-lid"))
        val repository = ModelRepository(context)
        val config = SpeakConfig(activeModelId = english.id, language = "en", routingEnabled = true,
            detectorModelId = detector.id, routes = mapOf("en" to english.id, "cs" to czech.id))
        val samples = routeHandoffFixture(context, czechGain = 1f)
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val chunks = (samples.indices step 4_096).iterator()
        val prefix = gate.readRoutedPrefix(rate) {
            if (!chunks.hasNext()) null else chunks.next().let { samples.copyOfRange(it, minOf(it + 4_096, samples.size)) }
        }
        val emptyInput = Channel<ShortArray>().apply { close() }
        var failedOpen = false
        val recognition = DictationRecognition(context) { model, language ->
            if (model == english) {
                failedOpen = true
                if (linkageFailure) System.loadLibrary("selia_recognizer_linkage_missing_fixture")
                error("Injected English preview open failure")
            }
            LocalRecognizer(context, model, language)
        }
        DictationModelFiles(repository::acquireVerified).use { models ->
            suspend fun detect(audio: FloatArray): String? {
                models.verify(detector)
                return SpeechLanguageDetector(context, detector).use { it.detect(audio) }
            }
            val initial = recognition.selectModel(config, detect(prefix.languageAudio()))
            assertEquals(RecognitionChoice(english, "en"), initial)
            suspend fun preview(
                routed: SpeechGate.RoutedPrefix?,
                verify: suspend (ModelSpec) -> Unit,
            ) = recognition.nativeWork.withLock {
                recognition.recognizeStreamingPreview(initial, routed, emptyInput, { false }, verify) {
                    error("A failed preview cannot publish text")
                }
            }
            val failed = preview(prefix, models::verify)
            assertTrue(failedOpen)
            assertEquals(null, failed.result)
            assertEquals(initial, failed.choice)
            assertEquals(prefix.languageAudio().size, failed.languageContextSamples)
            val integrityFailure = ModelIntegrityException()
            assertEquals(failed, preview(prefix) { throw integrityFailure })
            val cancellation = CancellationException("Cancelled preview")
            assertEquals(cancellation, runCatching { preview(prefix) { throw cancellation } }.exceptionOrNull())
            val directFailure = runCatching { preview(null, models::verify) }.exceptionOrNull()
            if (linkageFailure) {
                assertTrue(directFailure is IllegalStateException && directFailure.cause is UnsatisfiedLinkError)
                val batchFailure = runCatching {
                    recognition.recognizeBatch(initial, models::verify) { error("Opening failed before reading samples") }
                }.exceptionOrNull()
                assertTrue(batchFailure is IllegalStateException && batchFailure.cause is UnsatisfiedLinkError)
            } else {
                assertEquals("Injected English preview open failure", directFailure?.message)
            }

            val short = prefix.previewAudio
            val shortFailure = runCatching {
                recognition.finish(
                    config, failed, false, short, gate.speechRange(short, rate),
                    verifyModel = { model ->
                        assertEquals(english, model)
                        throw integrityFailure
                    },
                    detectLanguage = { error("The known route applies to this short recording") },
                    retireLiveCleanup = { error("This test has no text cleanup") },
                )
            }.exceptionOrNull()
            assertEquals(integrityFailure, shortFailure)

            val bounds = gate.speechRange(samples, rate)
            val stop = SystemClock.elapsedRealtime()
            val final = recognition.finish(
                config, failed, false, samples, bounds, models::verify,
                detectLanguage = ::detect,
                retireLiveCleanup = { error("This test has no text cleanup") },
            )
            assertEquals(RecognitionChoice(czech, "cs"), final.choice)
            val words = checkNotNull(final.result).text.wordsOnly()
            assertTrue("The final model must retain the original English opening", words.startsWith("after early nightfall"))
            assertTrue("The final model must retain the Czech ending", words.endsWith("rozhodnutí soudu"))
            Log.i("SeliaSpeakQA", "failed_routed_preview final_model=${final.choice.model.id} " +
                "linkage_failure=$linkageFailure opening_and_ending=true stop_ms=${SystemClock.elapsedRealtime() - stop}")

            val streaming = DictationRecognition(context)
            var sawPreview = false
            val overflowed = streaming.nativeWork.withLock {
                streaming.recognizeStreamingPreview(initial, prefix, emptyInput, { sawPreview }, models::verify) {
                    sawPreview = it.text.isNotBlank()
                }
            }
            assertTrue("Zipformer must produce text before the simulated overflow", sawPreview)
            assertEquals(failed, overflowed)

            val recovered = streaming.finish(
                config, overflowed, true, samples, bounds, models::verify,
                detectLanguage = ::detect,
                retireLiveCleanup = { error("This test has no text cleanup") },
            )
            assertEquals(final.choice, recovered.choice)
            assertEquals("Overflow must preserve the full handoff transcript", words,
                checkNotNull(recovered.result).text.wordsOnly())
            Log.i("SeliaSpeakQA", "overflow_routed_preview final_model=${recovered.choice.model.id} transcript_matches=true")
        }
    }

    @Test
    fun keepsTheConfirmedOpeningLanguageAfterStreamingPreviewOverflow() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("overlappingRouteOverflow") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val englishModel = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(activeModelId = englishModel.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("en" to englishModel.id, "cs" to orukeet.id), routingFallbackModelId = orukeet.id,
            routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        // The source has more than two seconds of lead-in before the Czech sentence starts.
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
            .copyOfRange(22 * rate / 10, 52 * rate / 10)
        val englishOpening = english + FloatArray(rate / 4) + english
        val recognition = DictationRecognition(context)
        val englishText = "$ENGLISH_REFERENCE $ENGLISH_REFERENCE".wordsOnly()
        val routes = mutableListOf<Pair<String, String?>>()
        DictationModelFiles(repository::acquireVerified).use { files ->
            files.verify(detector)
            for ((ending, fixture) in listOf(
                "cs" to englishOpening + FloatArray(rate * 2 / 5) + czech,
                "en" to english + FloatArray(rate) + english,
            )) {
                val samples = publicFixturePcm16(fixture).normalizedPcm16()
                val bounds = SpeechGate().speechRange(samples, rate)
                assertTrue("The ending check must overlap the final opening window",
                    bounds.routingSamples - ROUTING_FINAL_SAMPLES < 2 * rate)
                val prefix = SpeechGate.RoutedPrefix(samples.copyOf(3 * rate), 0)
                val language = SpeechLanguageDetector(context, detector).use { it.detect(prefix.languageAudio()) }
                val initial = recognition.selectModel(config, language)
                assertEquals(RecognitionChoice(englishModel, "en"), initial)
                val input = Channel<ShortArray>().apply { close() }
                var published = false
                val overflowed = recognition.nativeWork.withLock {
                    recognition.recognizeStreamingPreview(initial, prefix, input, { published }, files::verify) {
                        published = published || it.text.isNotBlank()
                    }
                }
                assertTrue("Zipformer must publish text before overflow", published)
                assertNull(overflowed.result)
                val final = recognition.finish(config, overflowed, true, samples, bounds, files::verify,
                    previewLanguage = language, retireLiveCleanup = {})
                routes += final.choice.model.id to final.choice.language
                val transcript = checkNotNull(final.result).text.wordsOnly()
                Log.i("SeliaSpeakQA", "overlapping_route_overflow ending=$ending model=${final.choice.model.id} " +
                    "language=${final.choice.language} samples_after_opening=${bounds.routingSamples - ROUTING_FINAL_SAMPLES}")
                if (ending == "en") assertEquals(englishText, transcript)
                if (final.choice == RecognitionChoice(orukeet, null)) {
                    assertTrue(transcript.startsWith(englishText))
                    assertTrue("The fallback must transcribe the Czech ending", " kácení bylo " in transcript)
                }
            }
        }
        assertEquals(listOf(orukeet.id to null, englishModel.id to "en"), routes)
    }

    @Test
    fun keepsAContinuousLanguageChangeWhenStopCannotRouteItsEnding() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("continuousLanguageChangeStop") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val englishModel = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czechModel = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val opening = RecognitionChoice(englishModel, "en")
        val alternate = RecognitionChoice(fallback, null)
        val config = SpeakConfig(activeModelId = englishModel.id, routingEnabled = true, livePreview = true,
            detectorModelId = detector.id, routes = mapOf("en" to englishModel.id, "cs" to czechModel),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val cases = loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing")).associateBy { it.name }
        val english = cases.getValue("en-5013644788394205460.wav").leveledShortRoutingFixture()
        val czech = cases.getValue("cs-193624626168378395.wav").leveledShortRoutingFixture()
        val rate = AudioCapture.SAMPLE_RATE
        val trim = SpeechGate(paddingMs = 20)
        val fixture = trim.trim(english.samples, rate) + trim.trim(czech.samples, rate)
        val pcm = publicFixturePcm16(fixture + FloatArray(rate * 3 / 2))
        val samples = pcm.normalizedPcm16()
        val gate = SpeechGate()
        val speech = CapturedSpeech(samples, gate.speechRange(samples, rate))
        val range = speech.routingRange(detector)
        val finalOpening = samples.copyOfRange(range.first, range.last + 1)
        var endingChecks = 0
        fun stopLanguage(window: FloatArray): String = if (window.contentEquals(finalOpening)) "en" else {
            endingChecks++
            "ha"
        }

        val chunkSamples = 4_096
        var offset = 0
        val prefix = gate.readRoutedPrefix(rate) {
            if (offset >= samples.size) null else {
                val next = minOf(offset + chunkSamples, samples.size)
                samples.copyOfRange(offset, next).also { offset = next }
            }
        }
        val input = Channel<ShortArray>((pcm.size - offset + chunkSamples - 1) / chunkSamples)
        for (start in offset until pcm.size step chunkSamples) {
            check(input.trySend(pcm.copyOfRange(start, minOf(start + chunkSamples, pcm.size))).isSuccess)
        }
        input.close()
        val recognition = DictationRecognition(context)
        DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
            files.verify(detector)
            assertEquals("en", SpeechLanguageDetector(context, detector).use { it.detect(prefix.languageAudio()) })
            val preview = recognition.nativeWork.withLock {
                recognition.recognizeStreamingPreview(opening, prefix, input, { false }, files::verify,
                    config, requiresFinalLanguageCheck = true, stopPreviewAfterHandoff = {}) {}
            }
            val evidence = checkNotNull(preview.confirmedLiveEnding) { "The native preview did not confirm a language change" }
            assertTrue(evidence.continuousSpeech)
            assertEquals("cs", evidence.language)
            assertEquals(alternate, preview.warmFallback)
            assertTrue("The live window must match the captured PCM", evidence.matches(samples))

            val warmed = recognition.nativeWork.withLock {
                files.verify(fallback)
                recognition.openSpeechModel(alternate).use { recognizer ->
                    recognition.finishWithOpenModel(config, recognizer, speech, "en",
                        verifyDetector = files::verify, streamingPreview = preview, detectLanguage = ::stopLanguage)
                }
            }
            assertEquals(1, endingChecks)
            assertEquals(alternate, warmed.choice)
            val words = checkNotNull(warmed.result).text.wordsOnly()
            assertTrue(words.startsWith("police said"))
            assertTrue(words.endsWith("na konci července"))

            suspend fun finish(overflow: Boolean) = recognition.finish(config, preview, overflow, samples, speech.bounds,
                files::verify, detectLanguage = ::stopLanguage, previewLanguage = "en", retireLiveCleanup = {})
            val cold = finish(overflow = false)
            assertEquals(2, endingChecks)
            assertEquals(alternate, cold.choice)
            assertEquals(words, checkNotNull(cold.result).text.wordsOnly())
            val overflowed = finish(overflow = true)
            assertEquals(3, endingChecks)
            assertEquals(opening, overflowed.choice)
            val reference = (english.reference + czech.reference).joinToString(" ")
            Log.i("SeliaSpeakQA", "continuous_stop_proof span=${evidence.span} pcm_match=true " +
                "warm=${warmed.choice.model.id} cold=${cold.choice.model.id} overflow=${overflowed.choice.model.id} " +
                "tail_checks=$endingChecks edits=${wordEdits(reference, words)}")
        }
    }

    @Test
    fun finishesAnUncertainPreviewWithTheOpenStreamingRecognizer() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("uncertainStreamingFinish") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val parakeet = requireNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val choice = RecognitionChoice(english, "en")
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("en" to english.id, "cs" to parakeet.id), routingFallbackModelId = parakeet.id,
            routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val quote = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val pcm = publicFixturePcm16(quote + FloatArray(rate) + quote.copyOf(rate * 3 / 2))
        val samples = pcm.normalizedPcm16()
        val bounds = SpeechGate().speechRange(samples, rate)
        val captured = CapturedSpeech(samples, bounds)
        val prefix = SpeechGate.RoutedPrefix(samples.copyOf(3 * rate), 0)
        DictationModelFiles(repository::acquireVerified).use { files ->
            files.verify(english)
            files.verify(detector)
            suspend fun compare(pair: Int, keepOpen: Boolean): RecognitionResult = coroutineScope {
                var opens = 0
                val recognition = DictationRecognition(context) { spec, language ->
                    opens++
                    LocalRecognizer(context, spec, language)
                }
                val input = Channel<ShortArray>()
                val finalAudio = CompletableDeferred<CapturedSpeech>()
                val finalize: (suspend (LocalRecognizer, SessionRecognition) -> SessionRecognition)? = if (keepOpen) {
                    { recognizer, deferred ->
                        recognition.finishWithOpenModel(config, recognizer, finalAudio.await(), "en",
                            verifyDetector = files::verify, streamingPreview = deferred)
                    }
                } else null
                val preview = async {
                    recognition.nativeWork.withLock {
                        recognition.recognizeStreamingPreview(choice, prefix, input, { false }, files::verify,
                            config, requiresFinalLanguageCheck = true, finishDeferred = finalize) {}
                    }
                }
                for (offset in prefix.previewAudio.size until pcm.size step 4_096) {
                    val chunk = pcm.copyOfRange(offset, minOf(offset + 4_096, pcm.size))
                    select<Unit> {
                        input.onSend(chunk) {}
                        preview.onAwait { error("The preview exited before Stop") }
                    }
                }
                val wall = SystemClock.elapsedRealtime()
                val cpu = Process.getElapsedCpuTime()
                input.close()
                finalAudio.complete(captured)
                val provisional = preview.await()
                val final = recognition.finish(config, provisional, false, samples, bounds, files::verify,
                    previewLanguage = "en", retireLiveCleanup = {})
                Log.i("SeliaSpeakQA", "uncertain_finish_timing pair=$pair keep_open=$keepOpen model_opens=$opens " +
                    "stop_ms=${SystemClock.elapsedRealtime() - wall} cpu_ms=${Process.getElapsedCpuTime() - cpu}")
                assertEquals(keepOpen, provisional.result != null)
                assertEquals(!keepOpen, provisional.requiresFinalLanguageCheck)
                assertEquals(if (keepOpen) 1 else 2, opens)
                assertEquals(choice, final.choice)
                val result = checkNotNull(final.result)
                assertTrue("The short continuation must survive Stop", result.text.wordsOnly().startsWith("${ENGLISH_REFERENCE.wordsOnly()} "))
                result
            }
            repeat(3) { pair ->
                val keepFirst = pair % 2 != 0
                assertEquals(compare(pair, keepFirst), compare(pair, !keepFirst))
            }
            val recognition = DictationRecognition(context)
            val deferred = SessionRecognition(choice, null, prefix.previewAudio.size, requiresFinalLanguageCheck = true)
            recognition.nativeWork.withLock {
                recognition.openSpeechModel(choice).use { open ->
                    val alternate = recognition.finishWithOpenModel(config, open, captured, "en",
                        streamingPreview = deferred, detectLanguage = { "cs" })
                    assertEquals("A changed route must retain the opening preview for ordinary finalization",
                        deferred, alternate.copy(confirmedSwitch = null))
                    assertEquals(RecognitionChoice(parakeet, null), alternate.confirmedSwitch?.route?.choice)
                }
            }
        }
    }

    @Test
    fun keepsTheConfirmedSwitchAfterClosingTheStreamingRecognizer() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("finalSwitchReuse") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val settings = SpeakConfig(activeModelId = english.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("en" to english.id, "cs" to czech.id), routingFallbackModelId = czech.id,
            routingFallbackOnLanguageChange = true)
        val preview = SessionRecognition(RecognitionChoice(english, "en"), null, AudioCapture.SAMPLE_RATE * 3,
            requiresFinalLanguageCheck = true)
        val samples = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val capture = CapturedSpeech(samples, SpeechGate().speechRange(samples, AudioCapture.SAMPLE_RATE))
        val mismatches = mutableListOf<String>()
        DictationModelFiles(repository::acquireVerified).use { files ->
            for (model in listOf(english, czech, detector)) files.verify(model)
            val recognition = DictationRecognition(context)
            suspend fun compare(round: Int, arm: String): SessionRecognition {
                var sessions = 0
                var detections = 0
                check(VoxLinguaDetector.observeLifecycleForTest == null && VoxLinguaDetector.observeScoresForTest == null)
                VoxLinguaDetector.observeLifecycleForTest = { opened -> if (opened) sessions++ }
                VoxLinguaDetector.observeScoresForTest = { _, _, _ -> detections++ }
                try {
                    var started = 0L
                    var cpu = 0L
                    val handoff = recognition.nativeWork.withLock {
                        recognition.openSpeechModel(preview.choice).use { live ->
                            started = SystemClock.elapsedRealtime()
                            cpu = Process.getElapsedCpuTime()
                            recognition.finishWithOpenModel(settings, live, capture, "en", verifyDetector = files::verify,
                                streamingPreview = preview)
                        }
                    }
                    val before = detections
                    val input = if (arm == "different_pcm") samples.copyOf() else samples
                    val finalConfig = if (arm == "different_settings") settings.copy(livePreview = !settings.livePreview) else settings
                    val final = recognition.finish(finalConfig, if (arm == "recheck") preview else handoff, false, input,
                        capture.bounds, files::verify, previewLanguage = "en", retireLiveCleanup = {})
                    val transcript = checkNotNull(final.result).text.wordsOnly()
                    val edits = wordEdits(CZECH_REFERENCE.wordsOnly(), transcript)
                    Log.i("SeliaSpeakQA", "final_switch_reuse round=$round arm=$arm detector_opens=$sessions " +
                        "early_checks=$before final_checks=${detections - before} model=${final.choice.model.id} " +
                        "language=${final.choice.language} edits=$edits " +
                        "stop_ms=${SystemClock.elapsedRealtime() - started} cpu_ms=${Process.getElapsedCpuTime() - cpu}")
                    assertEquals(RecognitionChoice(czech, null), final.choice)
                    assertTrue("The Czech switch must preserve the fixture", edits <= 1)
                    assertEquals(1, before)
                    val expectedFinal = if (arm == "reuse") 0 else 1
                    if (detections - before != expectedFinal || sessions != 1 + expectedFinal) mismatches += "$round/$arm"
                    return final
                } finally {
                    VoxLinguaDetector.observeLifecycleForTest = null
                    VoxLinguaDetector.observeScoresForTest = null
                }
            }
            repeat(3) { round ->
                val order = if (round % 2 == 0) listOf("recheck", "reuse") else listOf("reuse", "recheck")
                assertEquals(compare(round, order.first()), compare(round, order.last()))
            }
            assertEquals(compare(3, "different_pcm"), compare(3, "different_settings"))

            val parakeet = requireNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
            val config = settings.copy(routes = mapOf("en" to english.id, "cs" to parakeet.id),
                routingFallbackModelId = parakeet.id)
            val rate = AudioCapture.SAMPLE_RATE
            val joined = FloatArray(rate * 4) { if (it % 2 == 0) 0.1f else -0.1f } +
                FloatArray(rate / 2) + FloatArray(rate * 4) { if (it % 2 == 0) 0.2f else -0.2f }
            val mixed = CapturedSpeech(joined, SpeechGate().speechRange(joined, rate))
            for (failure in listOf(LanguageDetectorException(IllegalStateException()), ModelIntegrityException())) {
                var calls = 0
                val handoff = recognition.nativeWork.withLock {
                    recognition.openSpeechModel(preview.choice).use { live ->
                        recognition.finishWithOpenModel(config, live, mixed, "en", streamingPreview = preview,
                            detectLanguage = { if (++calls == 1) "cs" else throw failure })
                    }
                }
                assertTrue("An optional language probe must fail in this case", calls > 1)
                assertEquals("Stop must check again after a failed optional probe", preview, handoff)
                val stopBeforeDecoding = IllegalStateException("Routed to verified Parakeet")
                val secondAttempt = mutableListOf<Int>()
                val error = runCatching {
                    recognition.finish(config, handoff, false, joined, mixed.bounds, verifyModel = { model ->
                        assertEquals(parakeet, model)
                        throw stopBeforeDecoding
                    }, detectLanguage = { audio ->
                        secondAttempt += audio.size
                        when (secondAttempt.size) {
                            2 -> "en"
                            else -> "cs"
                        }
                    }, previewLanguage = "en", retireLiveCleanup = {})
                }.exceptionOrNull()
                assertSame(stopBeforeDecoding, error)
                assertEquals("Stop confirms the opening and ending for the optional split", 3, secondAttempt.size)
            }
        }
        assertTrue("Wrong number of final detector opens or calls: $mismatches", mismatches.isEmpty())
    }

    @Test
    fun finalLanguageChangeReplacesTheEnglishPreviewAfterReleasingLiveCleanup() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("finalRouteChange") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val closed = CompletableDeferred<Unit>()
        val recognition = DictationRecognition(context) { model, language ->
            assertTrue("The old Qwen engine must close before the final recognizer opens", closed.isCompleted)
            LocalRecognizer(context, model, language)
        }
        val detector = requireNotNull(ModelCatalog.byId("whisper-base-lid"))
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        val cleanup = requireNotNull(ModelCatalog.byId("qwen3-17b-editing"))
        val config = SpeakConfig(
            activeModelId = english.id, language = "en", routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("en" to english.id, "cs" to czech.id), semanticEnabled = true, semanticModelId = cleanup.id,
        )
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        assumeTrue("This probe exercises devices reporting less than 6 GiB", memory.totalMem < (6L shl 30))
        assertFalse("Nemotron must defer Qwen3 1.7B on this device", recognition.allowsLiveCleanup(config, czech))
        assertTrue(recognition.allowsLiveCleanup(config, english))
        val repository = ModelRepository(context)
        assertTrue(repository.verify(detector))
        assertTrue(repository.verify(english))
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val samples = routeHandoffFixture(context, czechGain = 1f)
        val input = Channel<FloatArray>(Channel.UNLIMITED)
        for (offset in samples.indices step 4_096) {
            input.send(samples.copyOfRange(offset, minOf(offset + 4_096, samples.size)))
        }
        input.close()
        val prefix = gate.readLanguagePrefix(rate) { input.receiveCatching().getOrNull() }
        val firstLanguage = SpeechLanguageDetector(context, detector).use { it.detect(prefix) }
        assertEquals("English must be detected during the preview", "en", firstLanguage)
        val firstChoice = recognition.selectModel(config, firstLanguage)
        assertEquals(english.id, firstChoice.model.id)
        var liveText = ""
        val firstResult = LocalRecognizer(context, english, firstLanguage).use { engine ->
            engine.openStream().use { stream ->
                liveText = stream.accept(prefix).text
                assertTrue("The English recognizer must produce a preview", liveText.isNotBlank())
                for (chunk in input) stream.accept(chunk).text.takeIf(String::isNotBlank)?.let { liveText = it }
                stream.finish()
            }
        }
        val preview = SessionRecognition(firstChoice, firstResult, prefix.size)
        val draft = FieldDraft(FieldSnapshot.from(FieldFacts(
            "fixture.editor", 1, "message", 0, 0, 100, 100, "Before | after", 7, 7,
            true, true, true, false, InputType.TYPE_CLASS_TEXT,
        )))
        val interim = checkNotNull(draft.replacement(liveText, draft.original.facts))
        draft.acknowledge(interim)

        coroutineScope {
            val checkedModels = mutableMapOf<String, Long>()
            val models = DictationModelFiles { model ->
                check(model.id !in checkedModels) { "A model was verified twice in the same dictation" }
                val started = SystemClock.elapsedRealtime()
                repository.acquireVerified(model).also { checkedModels[model.id] = SystemClock.elapsedRealtime() - started }
            }
            suspend fun verifyModel(model: ModelSpec) = withContext(Dispatchers.Main.immediate) { models.verify(model) }
            val ready = CompletableDeferred<Unit>()
            val retiring = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val updates = LiveTextCleanup()
            val worker = async<String> {
                val engine = SemanticEngine(context, cleanup)
                try {
                    verifyModel(cleanup)
                    check(engine.editSession("Please keep this simple.", "en").isNotBlank())
                    ready.complete(Unit)
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        retiring.complete(Unit)
                        release.await()
                        engine.close()
                        closed.complete(Unit)
                    }
                }
            }
            updates.worker = worker
            try {
                withTimeout(90_000) { ready.await() }
                var finalLanguage: String? = null
                val stop = SystemClock.elapsedRealtime()
                val final = async {
                    recognition.finish(
                        config, preview, false, samples, gate.speechRange(samples, rate),
                        verifyModel = ::verifyModel,
                        detectLanguage = { audio ->
                            SpeechLanguageDetector(context, detector).use { it.detect(audio) }
                                .also { finalLanguage = it }
                        },
                        retireLiveCleanup = { withContext(Dispatchers.Main.immediate) { updates.retireWorker() } },
                    )
                }
                withTimeout(20_000) {
                    select<Unit> {
                        retiring.onAwait {}
                        final.onAwait { error("Final recognition bypassed retirement: language=$finalLanguage model=${it.choice.model.id}") }
                    }
                }
                assertTrue("The final decoder must wait for the old Qwen engine to close", final.isActive)
                assertFalse("The old Qwen engine is still held by the fixture", closed.isCompleted)
                assertEquals("Cancel must still find the retiring worker", worker, updates.worker)
                release.complete(Unit)
                val result = withTimeout(90_000) { final.await() }
                assertTrue(closed.isCompleted)
                assertEquals("cs", finalLanguage)
                assertEquals(RecognitionChoice(czech, "cs"), result.choice)
                val text = checkNotNull(result.result).text
                assertTrue("Final Czech words missing: $text", text.wordsOnly().contains("rozhodnutí soudu"))
                val commit = checkNotNull(draft.replacement(text, draft.expected.facts, final = true))
                assertEquals("Before ${text}| after", commit.text)
                val recognitionMs = SystemClock.elapsedRealtime() - stop
                val correction = "$text Vlastně napiš jen OK."
                var reuseMs = -1L
                val cleaned = updates.finishOrStart(correction, "cs") {
                    async {
                        val verificationStart = SystemClock.elapsedRealtime()
                        verifyModel(cleanup)
                        reuseMs = SystemClock.elapsedRealtime() - verificationStart
                        SemanticEngine(context, cleanup).use { it.editSession(correction, "cs") }
                    }
                }.await()
                assertEquals(setOf(czech.id, cleanup.id), checkedModels.keys)
                assertEquals("OK", cleaned.trim().trimEnd('.'))
                assertEquals("Before ${cleaned}| after",
                    checkNotNull(draft.replacement(cleaned, draft.expected.facts, final = true)).text)
                Log.i("SeliaSpeakQA", "final_route before=$firstLanguage after=$finalLanguage " +
                    "preview=${firstChoice.model.id} final=${result.choice.model.id} " +
                    "prefix_samples=${prefix.size} total_samples=${samples.size} " +
                    "recognition_ms=$recognitionMs stop_ms=${SystemClock.elapsedRealtime() - stop} " +
                    "cleanup_verify_ms=${checkedModels.getValue(cleanup.id)} cleanup_reuse_ms=$reuseMs")
            } finally {
                release.complete(Unit)
                worker.cancelAndJoin()
                withContext(NonCancellable + Dispatchers.Main.immediate) { models.close() }
            }
        }
    }

    @Test
    fun installedLanguageDetectorSwitchesBetweenCzechAndEnglishRoutes() = runBlocking<Unit>(Dispatchers.Default) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = selectedTestDetector()
        val arguments = InstrumentationRegistry.getArguments()
        val routes = mapOf(
            "cs" to (arguments.getString("routeCzechModel") ?: "parakeet-tdt-v3-int8"),
            "en" to (arguments.getString("routeEnglishModel") ?: "zipformer-en-streaming"),
        )
        val installed = ModelCatalog.asrModels.filter(repository::isInstalled).map { it.id }.toSet()
        assertTrue("Install the Czech and English recognizers first", installed.containsAll(routes.values))
        val english = requireNotNull(ModelCatalog.byId(routes.getValue("en")))
        val config = SpeakConfig(activeModelId = english.id, language = "en".takeIf { english.manualLanguage }, routingEnabled = true,
            detectorModelId = detector.id, routes = routes)
        val recognition = DictationRecognition(context)
        for (language in listOf("cs", "en", "cs")) {
            verifyPinnedDictation(context, recognition, config, language, routes.getValue(language))
        }
    }

    @Test
    fun compareAutomaticOrukeetAndRoutingOnFleursValidationClips() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fleursValidationRouting") == "true")
        val comparePrefixLead = arguments.getString("fleursPrefixLead") == "true"
        val manifestHash = requireNotNull(arguments.getString("fleursValidationSha256"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        assertTrue("Install Orukeet, Zipformer and VoxLingua first", listOf(orukeet, zipformer, detector).all(repository::isInstalled))
        val automatic = SpeakConfig(activeModelId = orukeet.id)
        val routed = automatic.copy(
            routingEnabled = true, detectorModelId = detector.id, routes = mapOf("cs" to orukeet.id, "en" to zipformer.id),
        )
        val fixtureDir = "routing-fleurs-validation"
        val manifest = File(context.filesDir, "$fixtureDir/clips.tsv").readBytes()
        assertEquals(manifestHash, MessageDigest.getInstance("SHA-256").digest(manifest).joinToString("") { "%02x".format(it) })
        val cases = manifest.decodeToString().lineSequence().filter(String::isNotBlank).map { line ->
            line.split('\t').also { require(it.size == 5) }
        }.toList()
        assertEquals(30, cases.map { it[1] }.distinct().size)
        val expectedCounts = mapOf("cs" to mapOf("MALE" to 12),
            "en" to mapOf("FEMALE" to 6, "MALE" to 6), "sk" to mapOf("FEMALE" to 3, "MALE" to 3))
        for ((language, counts) in expectedCounts) {
            assertEquals(counts, cases.filter { it[0] == language }.groupingBy { it[2] }.eachCount())
        }
        assertEquals(30, cases.size)
        val recognition = DictationRecognition(context)
        val gate = SpeechGate()
        if (comparePrefixLead) {
            checkNotNull(repository.acquireVerified(detector)).use {
                SpeechLanguageDetector(context, detector).use { engine ->
                    for ((index, row) in cases.withIndex()) {
                        val (language, fixture, gender, hash) = row
                        require(fixture.matches(Regex("$language-[0-9]+\\.wav")))
                        val audio = pinnedFixture(context, "$fixtureDir/$fixture", hash)
                        val rate = AudioCapture.SAMPLE_RATE
                        var offset = 0
                        val prefix = try {
                            gate.readRoutedPrefix(rate) {
                                if (offset >= audio.size) null else {
                                    val end = minOf(offset + 4_096, audio.size)
                                    audio.copyOfRange(offset, end).also { offset = end }
                                }
                            }
                        } catch (error: IllegalArgumentException) {
                            if (error.message != "No speech detected") throw error
                            Log.i("SeliaFleursRoute", "prefix_lead fixture=$fixture expected=$language gender=$gender gate=rejected")
                            continue
                        }
                        val normal = prefix.languageAudio()
                        val lead = minOf(prefix.languageOffset, 800 * rate / 1_000).takeIf { normal.size >= rate } ?: 0
                        val withLead = prefix.previewAudio.copyOfRange(prefix.languageOffset - lead, prefix.previewAudio.size)
                        val inputs = listOf("current" to normal, "with_lead" to withLead)
                        for ((variant, samples) in if (index % 2 == 0) inputs else inputs.asReversed()) {
                            val started = SystemClock.elapsedRealtime()
                            val cpuStart = Process.getElapsedCpuTime()
                            val label = engine.detect(samples)
                            val cpu = Process.getElapsedCpuTime() - cpuStart
                            val elapsed = SystemClock.elapsedRealtime() - started
                            Log.i("SeliaFleursRoute", "prefix_lead fixture=$fixture expected=$language gender=$gender " +
                                "variant=$variant samples=${samples.size} label=$label " +
                                "route=${label?.let(routed.routes::get)} cpu_ms=$cpu elapsed_ms=$elapsed")
                        }
                    }
                }
            }
            return@runBlocking
        }
        fun speechBounds(audio: FloatArray): SpeechGate.Bounds? = try {
            gate.speechRange(audio, AudioCapture.SAMPLE_RATE)
        } catch (error: IllegalArgumentException) {
            if (error.message != "No speech detected") throw error
            null
        }
        for ((language, fixture, gender, hash, reference) in cases) {
            require(fixture.matches(Regex("$language-[0-9]+\\.wav")))
            val original = pinnedFixture(context, "$fixtureDir/$fixture", hash)
            val originalBounds = speechBounds(original)
            val referenceWords = reference.wordsOnly()
            assertTrue(referenceWords.isNotBlank())
            val wordCount = referenceWords.split(' ').size
            val inputs = if (originalBounds == null) listOf("original", "boosted") else listOf("original")
            for (input in inputs) {
                val audio = if (input == "original") original else
                    FloatArray(original.size) { (original[it] * 16f).coerceIn(-1f, 1f) }
                val bounds = if (input == "original") originalBounds else speechBounds(audio)
                for (config in if (language == "sk") listOf(routed) else listOf(routed, automatic)) {
                    val started = SystemClock.elapsedRealtime()
                    var detected: String? = null
                    val result = if (bounds == null) null else DictationModelFiles(repository::acquireVerified).use { models ->
                        try {
                            recognition.finish(
                                config, preview = null, overflow = false, samples = audio, bounds = bounds,
                                verifyModel = models::verify,
                                detectLanguage = { speech ->
                                    models.verify(detector)
                                    SpeechLanguageDetector(context, detector).use { it.detect(speech) }.also { detected = it }
                                },
                                retireLiveCleanup = { error("The routing benchmark has no text cleanup") },
                            )
                        } catch (_: MissingLanguageRouteException) {
                            check(config.routingEnabled)
                            null
                        }
                    }
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val transcript = result?.let { checkNotNull(it.result).text.wordsOnly() }.orEmpty()
                    val edits = wordEdits(referenceWords, transcript)
                    val mode = if (config.routingEnabled) "routed" else "auto"
                    Log.i(
                        "SeliaFleursRoute", "input=$input gate=${if (bounds != null) "accepted" else "rejected"} " +
                            "mode=$mode expected=$language fixture=$fixture gender=$gender " +
                            "detected=$detected route=${result?.choice?.language} model=${result?.choice?.model?.id} " +
                            "words=$wordCount edits=$edits elapsed_ms=$elapsed",
                    )
                }
            }
        }
    }

    @Test
    fun checksTheEndingAfterRecoveringTheOpeningRoute() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("finalOpeningRecovery") == "true")
        val openingWithOrukeet = arguments.getString("finalOpeningWithOrukeet") == "true"
        val compareReuse = arguments.getString("finalOpeningCompareReuse") == "true"
        require(!compareReuse || openingWithOrukeet)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val englishModel = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(activeModelId = englishModel.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("en" to englishModel.id, "cs" to orukeet.id), routingFallbackModelId = orukeet.id,
            routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "context-cleanup/cs-weekday.wav",
            "08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a")
        val opening = english + FloatArray(rate) + english
        val recognition = DictationRecognition(context)

        for (ending in listOf("cs", "en")) {
            val fixture = if (ending == "cs") opening + FloatArray(rate) + czech else opening + FloatArray(rate / 4) + english
            val samples = publicFixturePcm16(fixture).normalizedPcm16()
            val bounds = SpeechGate().speechRange(samples, rate)
            val speech = CapturedSpeech(samples, bounds)
            val window = speech.routingRange(detector).let { samples.copyOfRange(it.first, it.last + 1) }
            val expected = if (ending == "cs") RecognitionChoice(orukeet, null) else RecognitionChoice(englishModel, "en")
            DictationModelFiles(repository::acquireVerified).use { files ->
                files.verify(detector)
                val labels = mutableListOf<String?>()
                val prepared = recognition.nativeWork.withLock {
                    if (openingWithOrukeet) {
                        files.verify(orukeet)
                        recognition.openSpeechModel(RecognitionChoice(orukeet, "cs")).use { recognizer ->
                            if (ending == "en") {
                                val unavailable = LanguageDetectorException(IllegalStateException("Test detector unavailable"))
                                val failure = runCatching {
                                    recognition.finishWithOpenModel(config, recognizer, speech) { audio ->
                                        if (audio.contentEquals(window)) "en" else throw unavailable
                                    }
                                }.exceptionOrNull()
                                assertTrue("The open recognizer must yield on a tail detector failure", failure === unavailable)
                            }
                            if (!compareReuse) {
                                recognition.finishWithOpenModel(config, recognizer, speech) { audio ->
                                    recognizer.checkLanguageWithVoxLingua(detector, audio).also(labels::add)
                                }
                            } else {
                                data class Observation(val result: SessionRecognition, val labels: List<String>,
                                                       val scores: List<FloatArray>, val samples: List<Int>)
                                suspend fun finish(reuse: Boolean, pair: Int): Observation {
                                    val lifecycle = mutableListOf<Boolean>()
                                    val detected = mutableListOf<String>()
                                    val scores = mutableListOf<FloatArray>()
                                    val windows = mutableListOf<Int>()
                                    check(VoxLinguaDetector.observeScoresForTest == null &&
                                        VoxLinguaDetector.observeLifecycleForTest == null &&
                                        DictationRecognition.observeBatchAudioForTest == null)
                                    VoxLinguaDetector.observeLifecycleForTest = { lifecycle += it }
                                    VoxLinguaDetector.observeScoresForTest = { languages, values, count ->
                                        detected += languages[values.indices.maxBy { values[it] }]
                                        scores += values
                                        windows += count
                                    }
                                    DictationRecognition.observeBatchAudioForTest = { _, _ ->
                                        check(lifecycle.lastOrNull() == false) { "VoxLingua was still open at decode" }
                                    }
                                    val cpu = Process.getElapsedCpuTime()
                                    val started = SystemClock.elapsedRealtime()
                                    val result = try {
                                        if (reuse) recognition.finishWithOpenModel(config, recognizer, speech,
                                            verifyDetector = { files.verify(it) })
                                        else recognition.finishWithOpenModel(config, recognizer, speech) { audio ->
                                            check(recognition.canCheckVoxLinguaWithBatchModel())
                                            files.verify(detector)
                                            recognizer.checkLanguageWithVoxLingua(detector, audio)
                                        }
                                    } finally {
                                        VoxLinguaDetector.observeLifecycleForTest = null
                                        VoxLinguaDetector.observeScoresForTest = null
                                        DictationRecognition.observeBatchAudioForTest = null
                                    }
                                    val mode = if (reuse) "reuse" else "reopen"
                                    Log.i("SeliaSpeakQA", "orukeet_vox_reuse ending=$ending pair=$pair mode=$mode " +
                                        "windows=$windows labels=$detected opens=${lifecycle.count { it }} " +
                                        "wall_ms=${SystemClock.elapsedRealtime() - started} cpu_ms=${Process.getElapsedCpuTime() - cpu}")
                                    assertEquals(if (reuse) listOf(true, false) else listOf(true, false, true, false), lifecycle)
                                    assertEquals(listOf("en", ending), detected)
                                    return Observation(result, detected, scores, windows)
                                }
                                var chosen: Observation? = null
                                repeat(5) { pair ->
                                    val order = if (pair % 2 == 0) listOf(false, true) else listOf(true, false)
                                    val a = finish(order.first(), pair)
                                    val b = finish(order.last(), pair)
                                    assertEquals(a.result, b.result)
                                    assertEquals(a.samples, b.samples)
                                    assertEquals(2, a.scores.size)
                                    assertTrue(a.scores.zip(b.scores).all { (left, right) -> left.contentEquals(right) })
                                    chosen = b
                                }
                                checkNotNull(chosen).also { labels.addAll(it.labels) }.result
                            }
                        }
                    } else recognition.prepareRoutedOrukeet(config, null, { window },
                        verifyModel = { error("No recognizer was selected for the preview") },
                        detectLanguage = { audio ->
                            SpeechLanguageDetector(context, detector).use { it.detect(audio) }.also(labels::add)
                        },
                        verifyCandidate = { error("The opening selected a streaming model") },
                        finalAudio = { speech },
                    )
                }
                val result = prepared?.takeIf { openingWithOrukeet && it.result != null }
                    ?: recognition.finish(config, prepared, false, samples, bounds, files::verify,
                        detectLanguage = { error("The exact opening and ending were already checked") }, retireLiveCleanup = {})
                val transcript = checkNotNull(result.result).text.wordsOnly()
                val endReference = if (ending == "cs") "kácení bylo napalované na úterý" else ENGLISH_REFERENCE
                val reference = "$ENGLISH_REFERENCE $ENGLISH_REFERENCE $endReference".wordsOnly()
                val edits = wordEdits(reference, transcript)
                Log.i("SeliaSpeakQA", "final_opening_recovery open_orukeet=$openingWithOrukeet ending=$ending labels=$labels " +
                    "model=${result.choice.model.id} reused=${prepared?.result != null} word_edits=$edits")
                assertEquals(listOf("en", ending), labels)
                assertEquals(expected, checkNotNull(prepared).choice)
                assertEquals(expected, result.choice)
                if (openingWithOrukeet) assertEquals(ending == "cs", prepared.result != null)
                if (ending == "cs") {
                    assertTrue(transcript.endsWith("na úterý"))
                    assertTrue(edits <= 2)
                } else assertEquals(reference, transcript)
            }
        }
    }

    @Test
    fun preparedOrukeetChecksAnEndingInAnUnsupportedLanguage() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("preparedOrukeetLanguageSwitch") == "true")
        val preview = arguments.getString("preparedOrukeetPreview") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val fallback = requireNotNull(ModelCatalog.byId(arguments.getString("preparedOrukeetFallback", "whisper-base-int8")))
        val config = SpeakConfig(activeModelId = orukeet.id, detectorModelId = detector.id, routingEnabled = true,
            routes = mapOf("cs" to orukeet.id, "ja" to "nemotron-3-5-streaming-560ms-int8"),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val firstCzech = pinnedFixture(context, "prepared-language-switch/cs-first.wav",
            "c953dd9fb2e0c9df67443c00e4d2f78c52b5d83f6c50a7233281ac00d1645985")
        val secondCzech = pinnedFixture(context, "prepared-language-switch/cs-second.wav",
            "f71d3f4b447bff41a2d2de89cb1672e5459230d7c3518928fd5316975405d071")
        val japanese = pinnedFixture(context, "prepared-language-switch/ja-ending.wav",
            "0a70bb710ca5143a71be4c162f5978890517491137f8a842a304eb71ce96dd43")
        val pause = FloatArray(rate / 3)
        val opening = firstCzech + pause + secondCzech + pause
        for ((language, ending) in mapOf("ja" to japanese, "cs" to secondCzech)) {
            val samples = publicFixturePcm16(opening + ending).normalizedPcm16()
            val bounds = SpeechGate().speechRange(samples, rate)
            val speech = CapturedSpeech(samples, bounds)
            val range = speech.routingRange(detector)
            val window = samples.copyOfRange(range.first, range.last + 1)
            assertEquals(ROUTING_FINAL_SAMPLES, window.size)
            val opened = mutableListOf<String>()
            val recognition = DictationRecognition(context) { model, hint ->
                opened += model.id
                LocalRecognizer(context, model, hint)
            }
            val labels = mutableListOf<String?>()
            var previewText: String? = null
            DictationModelFiles(repository::acquireVerified).use { files ->
                val prepared = recognition.nativeWork.withLock {
                    files.verify(detector)
                    recognition.prepareRoutedOrukeet(config, null, { window }, files::verify,
                        detectLanguage = { audio ->
                            SpeechLanguageDetector(context, detector).use { it.detect(audio) }.also(labels::add)
                        },
                        verifyCandidate = files::verify,
                        previewPrepared = if (preview) { engine, audio ->
                            previewText = engine.transcribe(audio).text
                        } else null,
                        finalAudio = { speech },
                    )
                }
                Log.i("SeliaSpeakQA", "prepared_orukeet_switch ending=$language labels=$labels " +
                    "selected=${prepared?.choice?.model?.id} opened_before_final=$opened preview=$preview")
                val expected = if (language == "ja") RecognitionChoice(fallback, null) else RecognitionChoice(orukeet, "cs")
                val expectSplit = language == "ja" && fallback.family == ModelFamily.NEMOTRON
                val previewModels = if (preview) listOf(orukeet.id) else emptyList()
                assertEquals(previewModels, opened)
                if (preview) {
                    check(!previewText.isNullOrBlank())
                    assertEquals(listOf("cs"), labels)
                    assertEquals(null, prepared)
                } else {
                    val expectedLabels = listOf("cs", language)
                    assertEquals(if (expectSplit) expectedLabels + expectedLabels else expectedLabels, labels)
                    assertEquals(expected, checkNotNull(prepared).choice)
                    assertEquals(expectSplit, prepared.splitAt != null)
                }
                val started = SystemClock.elapsedRealtime()
                val result = recognition.finish(config, prepared, false, samples, bounds, files::verify,
                    detectLanguage = if (preview) null else { _ -> error("The prepared route already checked the final recording") },
                    retireLiveCleanup = {})
                assertEquals(expected, result.choice)
                assertEquals(previewModels + expected.model.id, opened)
                val decoded = checkNotNull(result.result)
                val transcript = decoded.text
                check(transcript.isNotBlank())
                if (expectSplit) {
                    check("indickém oceánu" in transcript.wordsOnly())
                    check("散策" in transcript) { "The Japanese phrase must survive the final decode" }
                    assertEquals(null, decoded.language)
                }
                Log.i("SeliaSpeakQA", "prepared_orukeet_switch committed_model=${result.choice.model.id} " +
                    "ending=$language japanese_characters=${transcript.count { it in '\u3040'..'\u30ff' }} " +
                    "final_decode_ms=${SystemClock.elapsedRealtime() - started}")
            }
        }
    }

    @Test
    fun voxLinguaRoutesCzechAndEnglishAndReleasesTheNativeSlot() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("voxLinguaCheck") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        if (!repository.isInstalled(detector) && arguments.getString("downloadMissingModels") == "true") {
            repository.download(detector) { _, _ -> }
        }
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val labels = repository.file(detector, "labels.txt")
        checkNotNull(repository.acquireVerified(detector)).use {
            val missingModel = File(context.cacheDir, "missing-voxlingua-test-model.onnx")
            check(!missingModel.exists())
            VoxLinguaDetector(missingModel, labels, detector.languages, threads = 2).use { broken ->
                assertTrue(runCatching { broken.detect(english) }.exceptionOrNull() is IllegalStateException)
            }
            val engine = SpeechLanguageDetector(context, detector)
            engine.use {
                assertEquals(null, it.detect(english.copyOf(AudioCapture.SAMPLE_RATE - 1)))
                assertTrue(it.detect(english.copyOf(AudioCapture.SAMPLE_RATE)) in detector.languages)
                assertEquals("en", it.detect(english))
                assertTrue(runCatching { it.detect(FloatArray(ROUTING_FINAL_SAMPLES + 1)) }.exceptionOrNull()
                    is IllegalArgumentException)
            }
            engine.close()
            assertTrue(runCatching { engine.detect(english) }.exceptionOrNull() is IllegalStateException)
        }
        val config = SpeakConfig(activeModelId = zipformer.id, language = "en", routingEnabled = true,
            detectorModelId = detector.id, routes = mapOf("cs" to orukeet.id, "en" to zipformer.id))
        val recognition = DictationRecognition(context)
        val rate = AudioCapture.SAMPLE_RATE
        val preview = SessionRecognition(RecognitionChoice(zipformer, "en"), RecognitionResult(ENGLISH_REFERENCE, "en"),
            english.size - rate / 2)
        val samples = FloatArray(rate) + english + FloatArray(rate)
        val bounds = SpeechGate.Bounds(rate until rate + english.size, english.size)
        assertEquals(preview, recognition.finish(config, preview, overflow = false, samples, bounds,
            verifyModel = { error("An unchanged preview must not reopen a model") },
            detectLanguage = { error("Padding alone must not repeat detection") },
            retireLiveCleanup = { error("The replay has no text cleanup") },
        ))
        verifyPinnedDictation(context, recognition, config, "cs", orukeet.id)
        verifyPinnedDictation(context, recognition, config, "en", zipformer.id)

        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val czechSpeech = CapturedSpeech(czech, SpeechGate().speechRange(czech, rate))
        val englishSpeech = CapturedSpeech(samples, bounds)
        if (arguments.getString("reuseFinalDetectorBenchmark") == "true") {
            val opening = (english + FloatArray(rate) + english + FloatArray(rate) + english)
                .copyOf(ROUTING_FINAL_SAMPLES)
            val ending = czechSpeech.trimmed().takeLast(6 * rate).toFloatArray()
            val windows = listOf(opening, ending)
            checkNotNull(repository.acquireVerified(detector)).use {
                repeat(6) { pair ->
                    for (reuse in if (pair % 2 == 0) listOf(false, true) else listOf(true, false)) {
                        val started = SystemClock.elapsedRealtime()
                        val cpu = Process.getElapsedCpuTime()
                        val labels = if (reuse) SpeechLanguageDetector(context, detector).use { engine ->
                            windows.map(engine::detect)
                        } else windows.map { window ->
                            SpeechLanguageDetector(context, detector).use { it.detect(window) }
                        }
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val cpuMs = Process.getElapsedCpuTime() - cpu
                        assertEquals(listOf("en", "cs"), labels)
                        Log.i("SeliaSpeakQA", "final_detector_pair pair=$pair reuse=$reuse wall_ms=$elapsed cpu_ms=$cpuMs")
                    }
                }
            }
        }
        suspend fun finish(speech: CapturedSpeech, choice: SessionRecognition? = null): SessionRecognition =
            DictationModelFiles(repository::acquireVerified).use { models ->
                recognition.finish(config, choice, overflow = false, speech.samples, speech.bounds,
                    verifyModel = models::verify,
                    detectLanguage = { audio ->
                        check(choice == null) { "The final route was already detected" }
                        models.verify(detector)
                        SpeechLanguageDetector(context, detector).use { it.detect(audio) }
                    },
                    retireLiveCleanup = { error("The replay has no text cleanup") },
                )
            }
        val freshCzech = finish(czechSpeech)
        val freshEnglish = finish(englishSpeech)
        DictationModelFiles(repository::acquireVerified).use { models ->
            for ((audio, expected) in listOf(czechSpeech to freshCzech, englishSpeech to freshEnglish)) {
                assertEquals(expected, recognition.finish(config, preview = null, overflow = false,
                    audio.samples, audio.bounds, verifyModel = models::verify,
                    retireLiveCleanup = { error("The replay has no text cleanup") },
                ))
            }
        }
        val switched = DictationModelFiles(repository::acquireVerified).use { models ->
            models.verify(orukeet)
            models.verify(detector)
            recognition.nativeWork.withLock {
                LocalRecognizer(context, orukeet, null).use { open ->
                    assertEquals(freshCzech, recognition.finishWithOpenModel(config, open, czechSpeech) {
                        open.checkLanguageWithVoxLingua(detector, it)
                    })
                    recognition.finishWithOpenModel(config, open, englishSpeech) {
                        open.checkLanguageWithVoxLingua(detector, it)
                    }.also { finalRoute ->
                        assertEquals(freshEnglish.choice, finalRoute.choice)
                        assertEquals(null, finalRoute.result)
                    }
                }
            }
        }
        assertEquals(freshEnglish, finish(englishSpeech, switched))
    }

    @Test
    fun routesBothLanguagesAcrossAnOffsetPause() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("nemotronOffsetPause") == "true")
        val expectOffsetSplit = arguments.getString("nemotronOffsetSplit", "true") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val englishModel = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czechModel = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val fallback = checkNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        val config = SpeakConfig(activeModelId = englishModel.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("en" to englishModel.id, "cs" to czechModel.id), routingFallbackModelId = fallback.id,
            routingFallbackOnLanguageChange = true)
        assertTrue(listOf(englishModel, czechModel, fallback, detector).all(repository::isInstalled))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val gap = FloatArray(AudioCapture.SAMPLE_RATE / 4)
        val opening = english + gap + english + gap + english
        val pause = FloatArray(AudioCapture.SAMPLE_RATE * 4 / 5)
        val original = opening + pause + czech
        val reference = "$ENGLISH_REFERENCE $ENGLISH_REFERENCE $ENGLISH_REFERENCE $CZECH_REFERENCE".wordsOnly()
        val recognition = DictationRecognition(context)
        val gate = SpeechGate()
        val czechSpeechStart = gate.speechRange(czech, AudioCapture.SAMPLE_RATE).audio.first
        val pauseRange = opening.size until opening.size + pause.size + czechSpeechStart
        val originalBounds = gate.speechRange(original, AudioCapture.SAMPLE_RATE)
        DictationModelFiles(repository::acquireVerified).use { files ->
            files.verify(detector)
            for (offset in listOf(0f, 0.02f)) {
                val samples = FloatArray(original.size) { original[it] + offset }
                val bounds = gate.speechRange(samples, AudioCapture.SAMPLE_RATE)
                assertEquals(originalBounds, bounds)
                val speech = CapturedSpeech(samples, bounds)
                val start = bounds.routingStart
                val window = samples.copyOfRange(start, start + ROUTING_FINAL_SAMPLES)
                val labels = mutableListOf<String?>()
                val prepared = SpeechLanguageDetector(context, detector).use { engine ->
                    checkNotNull(recognition.prepareRoutedOrukeet(config, null, { window },
                        verifyModel = { error("The fallback is opened at Stop") },
                        detectLanguage = { engine.detect(it).also(labels::add) },
                        verifyCandidate = { error("Orukeet is not the selected model") },
                        finalAudio = { speech }))
                }
                val result = recognition.finish(config, prepared, false, samples, bounds,
                    verifyModel = { files.verify(it) }, retireLiveCleanup = {})
                val words = checkNotNull(result.result).text.wordsOnly()
                val englishOpening = words.startsWith("ask not what your country can do for you")
                val ending = words.endsWith("rozhodnutí soudu")
                Log.i("SeliaSpeakQA", "nemotron_offset offset=$offset labels=$labels split=${prepared.splitAt} " +
                    "model=${result.choice.model.id} words=${reference.split(' ').size} edits=${wordEdits(reference, words)} " +
                    "english_opening=$englishOpening czech_ending=$ending")
                assertEquals(RecognitionChoice(fallback, null), result.choice)
                assertEquals("Both detector windows must agree with their respective passages",
                    listOf("en", "cs"), labels.take(2))
                if (offset == 0f || expectOffsetSplit) {
                    assertEquals(listOf("en", "cs", "en", "cs"), labels)
                    assertTrue("The split must precede the Czech speech", checkNotNull(prepared.splitAt) in pauseRange)
                    assertTrue(englishOpening)
                    assertTrue(ending)
                } else assertNull(prepared.splitAt)
            }
        }
    }

    @Test
    fun keepsTheParakeetBilingualSplitInsideABiasedPause() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("parakeetBiasedPause") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val english = gate.trim(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256), rate)
        val czech = gate.trim(pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256), rate)
        val gap = FloatArray(rate / 4)
        val opening = english + gap + english + gap + english + gap + english
        val frame = rate / 50
        val pauseStart = (opening.size + frame - 1) / frame * frame
        val pauseEnd = pauseStart + 40 * frame
        check(pauseStart >= rate * 14 && pauseEnd < rate * 20)
        val clean = opening.copyOf(pauseStart) + FloatArray(pauseEnd - pauseStart) + czech
        // Distinguish the intentionally silent pause from digitally silent frames in the clips.
        for (index in clean.indices) if (index !in pauseStart until pauseEnd) {
            clean[index] = (clean[index] + if (index % 2 == 0) 1f / 32768 else -1f / 32768).coerceIn(-1f, 1f)
        }
        val reference = (List(4) { ENGLISH_REFERENCE } + CZECH_REFERENCE).joinToString(" ").wordsOnly()
        val splits = mutableListOf<Int>()
        val wordErrors = mutableListOf<Int>()
        checkNotNull(ModelRepository(context).acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { engine ->
                for (offset in listOf(0f, 0.03125f, -0.03125f)) {
                    val samples = clean.copyOf().apply { fill(offset, pauseStart, pauseEnd) }
                    val split = parakeetRanges(samples).first().last + 1
                    splits += split
                    val words = engine.transcribe(samples).text.wordsOnly()
                    val edits = wordEdits(reference, words)
                    wordErrors += edits
                    Log.i("SeliaSpeakQA", "parakeet_biased_pause offset=$offset split=$split pause_start=$pauseStart " +
                        "pause_end=$pauseEnd edits=$edits " +
                        "keeps_czech_ending=${words.endsWith("rozhodnutí soudu")}")
                }
            }
        }
        assertTrue("The long-recording split left the known bilingual pause: $splits",
            splits.distinct().size == 1 && splits.all { it in pauseStart until pauseEnd })
        assertEquals("Both passages must keep every word at every tested offset", listOf(0, 0, 0), wordErrors)
    }

    @Test
    fun preparedParakeetFollowsTheFinalRouteAndMatchesFreshRecognition() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("parakeetPreparedRoute") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val recognition = DictationRecognition(context)
        val englishModel = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V2_MODEL_ID))
        val czechModel = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val config = SpeakConfig(activeModelId = englishModel.id, language = "en", routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
            routes = mapOf("cs" to czechModel.id, "en" to englishModel.id))
        val cases = loadPinnedBilingualCases(File(context.filesDir, "asr-benchmark"))
        fun speech(id: String): CapturedSpeech {
            val samples = cases.single { it.name == id }.samples
            return CapturedSpeech(samples, SpeechGate().speechRange(samples, AudioCapture.SAMPLE_RATE))
        }
        val english = speech("en-16702780028313283623.wav")
        val czech = speech("cs-17255481229945333283.wav")
        DictationModelFiles(repository::acquireVerified).use { models ->
            suspend fun fresh(speech: CapturedSpeech, expected: RecognitionChoice) =
                recognition.finish(config, preview = null, overflow = false, speech.samples, speech.bounds,
                    verifyModel = models::verify, retireLiveCleanup = { error("This replay has no text cleanup") }).also {
                    assertEquals(expected, it.choice)
                    assertTrue(checkNotNull(it.result).text.isNotBlank())
                }
            val freshEnglish = fresh(english, RecognitionChoice(englishModel, "en"))
            val freshCzech = fresh(czech, RecognitionChoice(czechModel, "cs"))
            suspend fun compare(start: CapturedSpeech, initial: SessionRecognition, end: CapturedSpeech, expected: SessionRecognition) {
                val changed = recognition.nativeWork.withLock {
                    recognition.openSpeechModel(initial.choice).use { prepared ->
                        assertEquals(initial, recognition.finishWithOpenModel(config, prepared, start, verifyDetector = models::verify))
                        recognition.finishWithOpenModel(config, prepared, end, verifyDetector = models::verify)
                    }
                }
                assertEquals(expected.choice, changed.choice)
                assertEquals(null, changed.result)
                val switched = recognition.finish(config, changed, overflow = false, end.samples, end.bounds,
                    verifyModel = models::verify, detectLanguage = { error("The final route was already detected") },
                    retireLiveCleanup = { error("This replay has no text cleanup") })
                assertEquals(expected, switched)
            }
            compare(english, freshEnglish, czech, freshCzech)
            compare(czech, freshCzech, english, freshEnglish)
        }
    }

    @Test
    fun keepsTheConfirmedPreparedOpeningWhenTheFinalWindowMisses() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("preparedBilingualRetry") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val recognition = DictationRecognition(context)
        val parakeet = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val english = "zipformer-en-streaming"
        val config = SpeakConfig(activeModelId = english, language = "en", routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to parakeet.id, "en" to english),
            routingFallbackModelId = parakeet.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).copyOf(rate * 88 / 10)
        val quote = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val samples = czech + FloatArray(rate) + quote
        val speech = CapturedSpeech(samples, SpeechGate().speechRange(samples, rate))
        assertTrue(speech.bounds.routingSamples > ROUTING_FINAL_SAMPLES)
        val detections = listOf("sk", "en", "cs", "en").iterator()

        DictationModelFiles(repository::acquireVerified).use { models ->
            models.verify(parakeet)
            val result = recognition.nativeWork.withLock {
                recognition.openSpeechModel(RecognitionChoice(parakeet, "cs")).use { prepared ->
                    recognition.finishWithOpenModel(config, prepared, speech, preparedParakeetLanguage = "cs") {
                        detections.next()
                    }
                }
            }
            assertEquals(parakeet.id, result.choice.model.id)
            assertFalse(detections.hasNext())
            val expected = "${CZECH_REFERENCE.wordsOnly()} ${ENGLISH_REFERENCE.wordsOnly()}"
            assertTrue(wordEdits(expected, checkNotNull(result.result).text.wordsOnly()) <= 2)
        }
    }

    @Test
    fun comparesProcessCpuWhenKeepingOrukeetForTheFinalRoute() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetReuseCpu") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val config = SpeakConfig(
            activeModelId = orukeet.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("cs" to orukeet.id, "en" to "zipformer-en-streaming"),
        )
        val rate = AudioCapture.SAMPLE_RATE
        val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val pcm = publicFixturePcm16(FloatArray(source.size) { source[it] * CZECH_LOOPBACK_GAIN }).normalizedPcm16()
        val gate = SpeechGate()
        val speech = CapturedSpeech(pcm, gate.speechRange(pcm, rate))
        val phrases = gate.PreviewPhrases(rate)
        val preview = pcm.indices.step(rate / 10).firstNotNullOf { start ->
            phrases.accept(pcm.copyOfRange(start, minOf(start + rate / 10, pcm.size)))
        }
        val recognition = DictationRecognition(context)
        val reference = CZECH_REFERENCE.wordsOnly()

        DictationModelFiles(repository::acquireVerified).use { models ->
            models.verify(orukeet)
            models.verify(detector)
            suspend fun runStop(reuse: Boolean, pair: Int): SessionRecognition {
                val open = LocalRecognizer(context, orukeet, null)
                try {
                    assertTrue(open.transcribe(preview, splitOrukeetAtPauses = true,
                        recoverOrukeetOmissions = false).text.isNotBlank())
                    if (reuse) check(recognition.canCheckVoxLinguaWithBatchModel()) {
                        "The reuse path requires enough available memory"
                    }
                    val started = SystemClock.elapsedRealtime()
                    val cpuStarted = Process.getElapsedCpuTime()
                    val result = if (reuse) {
                        recognition.nativeWork.withLock {
                            open.use {
                                recognition.finishWithOpenModel(config, it, speech) { audio ->
                                    it.checkLanguageWithVoxLingua(detector, audio)
                                }
                            }
                        }
                    } else {
                        open.close()
                        recognition.finish(config, preview = null, overflow = false, pcm, speech.bounds,
                            verifyModel = models::verify,
                            detectLanguage = { audio -> SpeechLanguageDetector(context, detector).use { it.detect(audio) } },
                            retireLiveCleanup = { error("Text cleanup is disabled for this benchmark") },
                        )
                    }
                    val cpu = Process.getElapsedCpuTime() - cpuStarted
                    val elapsed = SystemClock.elapsedRealtime() - started
                    assertEquals(RecognitionChoice(orukeet, "cs"), result.choice)
                    val edits = wordEdits(reference, checkNotNull(result.result).text.wordsOnly())
                    assertTrue("The fixture must retain the Czech sentence", edits <= 2)
                    Log.i("SeliaSpeakQA", "routed_stop_cpu pair=$pair reuse=$reuse wall_ms=$elapsed cpu_ms=$cpu edits=$edits")
                    return result
                } finally {
                    open.close()
                }
            }

            val expected = runStop(reuse = false, pair = 0)
            assertEquals(expected, runStop(reuse = true, pair = 0))
            for (pair in 1..4) {
                val first = pair % 2 == 0
                assertEquals(expected, runStop(first, pair))
                assertEquals(expected, runStop(!first, pair))
            }
        }
    }

    @Test
    fun endingRetryReportsTheMissingAssignedModel() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("missingEndingRoute") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val missing = requireNotNull(ModelCatalog.byId("omnilingual-300m-int8"))
        assertTrue("The test needs an absent Czech model", !repository.isInstalled(missing))
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        assertTrue("Install Orukeet to exercise automatic fallback", repository.isInstalled(fallback))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val gap = FloatArray(AudioCapture.SAMPLE_RATE / 2)
        val audio = english + gap + english + gap + english + gap + czech
        val bounds = SpeechGate().speechRange(audio, AudioCapture.SAMPLE_RATE)
        val config = SpeakConfig(activeModelId = fallback.id, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to missing.id),
            routingAutomaticFallback = true, routingFallbackModelId = fallback.id)
        DictationModelFiles(repository::acquireVerified).use { models ->
            val result = runCatching {
                DictationRecognition(context).finish(config, null, false, audio, bounds, models::verify, retireLiveCleanup = {})
            }
            val failure = result.exceptionOrNull() as? MissingLanguageRouteException
                ?: throw AssertionError("Expected the assigned model error, got ${result.getOrNull()?.choice?.model?.id}",
                    result.exceptionOrNull())
            assertEquals("cs", failure.detectedLanguage)
            assertEquals(missing.id, failure.configuredModelId)
            Log.i("SeliaSpeakQA", "missing_ending_route language=${failure.detectedLanguage} model=${failure.configuredModelId}")
        }
    }

    @Test
    fun unmatchedDetectorCanUseLocalAutomaticRecognizer() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("routingFallbackCheck") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId("whisper-base-lid"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(
            activeModelId = orukeet.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("cs" to orukeet.id, "en" to "zipformer-en-streaming"),
        )
        val recognition = DictationRecognition(context)
        val fixtures = mapOf(
            "sk" to (
                pinnedFixture(context, "routing-fallback-cs.wav",
                    "3a6c63f5e18e5e841834514d33749f79f4e568decb812e3dd5a28aa56ba19422") to
                    "Kari může být buď suché nebo mokré podle toho kolik obsahuje tekutiny"
                ),
            "pl" to (
                pinnedFixture(context, "routing-fallback-cs-pl.wav",
                    "326dd79451690d6fffb007827b12470113a0736fd65250d0ed3431e87aeefc43") to
                    "Výsledek vykreslovací analýzy bude zveřejněn na veřejně přístupném webu"
                ),
        )
        for ((label, fixture) in fixtures) {
            val (audio, reference) = fixture
            val bounds = SpeechGate().speechRange(audio, AudioCapture.SAMPLE_RATE)
            suspend fun finish(settings: SpeakConfig): SessionRecognition =
                DictationModelFiles(repository::acquireVerified).use { models ->
                    recognition.finish(
                        settings, preview = null, overflow = false, samples = audio, bounds = bounds,
                        verifyModel = models::verify,
                        detectLanguage = { speech ->
                            check(settings.routingEnabled) { "Direct transcription must not use the detector" }
                            models.verify(detector)
                            SpeechLanguageDetector(context, detector).use { it.detect(speech) }.also {
                                assertEquals("The fixture has an unmatched detector label", label, it)
                            }
                        },
                        retireLiveCleanup = { error("This fixture has no text cleanup") },
                    )
                }
            assertTrue(runCatching { finish(config) }.exceptionOrNull() is MissingLanguageRouteException)
            val result = finish(config.copy(routingAutomaticFallback = true))
            val direct = finish(config.copy(routingEnabled = false))
            assertEquals(RecognitionChoice(orukeet, null), result.choice)
            assertEquals(direct, result)
            val transcript = checkNotNull(result.result).text.wordsOnly()
            assertTrue(transcript.isNotBlank())
            val edits = wordEdits(reference.wordsOnly(), transcript)
            Log.i("SeliaSpeakQA", "routing_fallback detector=$label model=${orukeet.id} word_edits=$edits")
            if (label == "pl") assertTrue("The automatic model must recover the Czech phrase", edits <= 2)
        }
    }

    @Test
    fun quietEnglishReachesItsConfiguredRecognizer() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("lidHoldout") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = selectedTestDetector()
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val samples = pinnedFixture(context, "lid-corpus-holdout/en-17476880836582943567.wav",
            "e959a920977986c503e4a1cd5a0dfd2a512faea2521543a7bcc0f00c7fde50fd")
        val bounds = SpeechGate().speechRange(samples, AudioCapture.SAMPLE_RATE)
        val speech = samples.copyOfRange(bounds.audio.first, bounds.audio.last + 1)
        val contextAudio = samples.copyOfRange(bounds.audio.first, bounds.audio.first + bounds.routingSamples)
        assertTrue("Install the catalog language detector", repository.verify(detector))
        val detected = SpeechLanguageDetector(context, detector).use { it.detect(contextAudio) }
        val config = SpeakConfig(activeModelId = zipformer.id, language = "en", routingEnabled = true,
            detectorModelId = detector.id, routes = mapOf("en" to zipformer.id))
        val chosen = SpeakSettings.selectModel(config, detected, setOf(zipformer.id))
        assertEquals("en", detected)
        assertEquals(zipformer.id, chosen.id)
        assertTrue("Install the configured English recognizer", repository.verify(chosen))
        LocalRecognizer(context, chosen, detected).use { recognizer ->
            val spelledOk = Regex("\\bo k$")
            val original = recognizer.transcribe(samples).text.wordsOnly().replace(spelledOk, "ok")
            val trimmed = recognizer.transcribe(speech).text.wordsOnly().replace(spelledOk, "ok")
            val reference = "Be firm in turning down men, and don't be afraid to stand your ground " +
                "(cultural differences or not, it doesn't make it ok!)."
            val expected = reference.wordsOnly()
            val originalEdits = wordEdits(expected, original)
            val trimmedEdits = wordEdits(expected, trimmed)
            Log.i("SeliaSpeakQA", "quiet fixture original_samples=${samples.size} trimmed_samples=${speech.size} " +
                "original_edits=$originalEdits trimmed_edits=$trimmedEdits")
            assertTrue(trimmed.startsWith("be firm in turning down"))
            assertTrue(trimmed.endsWith("it doesn t make it ok"))
            assertTrue("Trimming must not increase word errors", trimmedEdits <= originalEdits)
        }
    }

    @Test
    fun installedZipformerProducesLiveAndFinalText() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        assertTrue("Install the catalog Zipformer model before this explicit live suite", ModelRepository(context).verify(model))
        val fixture = File(context.filesDir, "asr-fixture.wav")
        assertTrue("Copy the pinned public test WAV to files/asr-fixture.wav first; see QA.md", fixture.isFile)
        val digest = MessageDigest.getInstance("SHA-256").digest(fixture.readBytes())
            .joinToString("") { "%02x".format(it) }
        assertEquals("6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f", digest)
        withContext(Dispatchers.Default) {
            val wave = WaveReader.readWave(fixture.path)
            assertEquals(AudioCapture.SAMPLE_RATE, wave.sampleRate)
            val started = SystemClock.elapsedRealtime()
            LocalRecognizer(context, model, "en").use { engine ->
                val loaded = SystemClock.elapsedRealtime()
                var firstPartialMs: Long? = null
                var formattedPreview = false
                engine.openStream().use { stream ->
                    wave.samples.asList().chunked(1_600).forEach { chunk ->
                        val partial = stream.accept(chunk.toFloatArray())
                        if (partial.text.isNotBlank() && firstPartialMs == null) {
                            firstPartialMs = SystemClock.elapsedRealtime() - loaded
                        }
                        formattedPreview = formattedPreview || (partial.text.firstOrNull()?.isUpperCase() == true &&
                            partial.text.any(Char::isLowerCase) && partial.text.any { it in ".,?!" })
                    }
                    val result = stream.finish()
                    assertTrue("Native streaming returned no provisional text", firstPartialMs != null)
                    assertTrue("English preview should contain casing and punctuation", formattedPreview)
                    assertTrue("Native recognizer returned no useful final text", result.text.length > 20)
                    assertTrue("English final output should contain lowercase text and punctuation",
                        result.text.any(Char::isLowerCase) && result.text.any { it in ".,?!" })
                    assertEquals("after early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels",
                        result.text.wordsOnly())
                    Log.i("SeliaSpeakQA", "public_fixture_ms load=${loaded - started} first_partial=$firstPartialMs total=${SystemClock.elapsedRealtime() - started} audio=${wave.samples.size * 1_000L / wave.sampleRate}; text=${result.text}")
                }
            }
        }
    }

    @Test
    fun modelTrialUsesItsOwnChoiceWithoutChangingDictation() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("tryModelReplay") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val before = SpeakSettings.load(context)
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val audio = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val choice = RecognitionChoice(model, null)
        val result = transcribeModelTrial(context, choice, prepareModelTrial(context, audio.copyOf()))
        assertEquals(ENGLISH_REFERENCE.wordsOnly(), result.text.wordsOnly())
        val repository = ModelRepository(context)
        DictationModelFiles(repository::acquireVerified).use { recording ->
            recording.verify(model) { repository.acquireVerified(it, invalidateOnMismatch = false) }
            val overlapping = transcribeModelTrial(context, choice, prepareModelTrial(context, audio))
            assertEquals(result.text, overlapping.text)
        }
        assertEquals(before, SpeakSettings.load(context))
    }

    @Test
    fun parakeetTranscribesCzechAndEnglishAutomatically() = transcribesCzechAndEnglishAutomatically(
        "parakeet", "parakeet-tdt-v3-int8",
        download = InstrumentationRegistry.getArguments().getString("downloadMissingModels") == "true",
    )

    @Test
    fun orukeetDownloadsAndTranscribesCzechAndEnglishAutomatically() {
        // The production download is about 671 MB, so it never runs by default.
        assumeTrue("Orukeet download is opt-in", InstrumentationRegistry.getArguments().getString("orukeetModel") == "true")
        transcribesCzechAndEnglishAutomatically("orukeet", ModelCatalog.ORUKEET_MODEL_ID, download = true)
    }

    @Test
    fun comparesContinuousBilingualInputAcrossCaptureFormats() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("continuousBilingualFormats") == "true")
        val probeEdges = InstrumentationRegistry.getArguments().getString("continuousBilingualProbeEdges") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val rate = AudioCapture.SAMPLE_RATE
        val (english, czech) = continuousBilingualFixtures(context)
        val padding = rate / 2
        val cases = listOf(
            Triple("cs_en", czech + english, "$CZECH_REFERENCE $ENGLISH_REFERENCE"),
            Triple("en_cs", english + czech, "$ENGLISH_REFERENCE $CZECH_REFERENCE"),
            Triple("cs", czech, CZECH_REFERENCE),
            Triple("en", english, ENGLISH_REFERENCE),
        )
        DictationModelFiles(repository::acquireVerified).use { files ->
            files.verify(model)
            LocalRecognizer(context, model, null).use { recognizer ->
                suspend fun transcribe(audio: FloatArray): String {
                    val span = SpeechGate().speechRange(audio, rate).audio
                    return recognizer.transcribe(audio, splitOrukeetAtPauses = true, span = span).text
                }
                for ((order, source, reference) in cases) {
                    val pcm16 = publicFixturePcm16(source)
                    val normalized = FloatArray(pcm16.size).also { pcm16.writeNormalizedPcm16(it) }
                    if (probeEdges) {
                        val bounds = SpeechGate().speechRange(normalized, rate).audio
                        val first = bounds.first { normalized[it] != 0f }
                        val last = bounds.last { normalized[it] != 0f }
                        val ranges = listOf("neither" to bounds, "front" to (first..bounds.last),
                            "back" to (bounds.first..last), "both" to (first..last))
                        for ((trim, span) in ranges) {
                            val words = recognizer.transcribe(
                                normalized, splitOrukeetAtPauses = true, span = span, recoverOrukeetInterior = false,
                            )
                                .text.wordsOnly()
                            Log.i("SeliaSpeakQA", "continuous_edges order=$order trim=$trim edits=${wordEdits(reference.wordsOnly(), words)} " +
                                "en_opening=${" ask not what " in " $words "} cs_opening=${" kácení bylo " in " $words "}")
                        }
                        continue
                    }
                    val formats = listOf(
                        Triple("float", source, FloatArray(padding) + source + FloatArray(padding)),
                        Triple("pcm16", normalized.copyOfRange(padding, padding + source.size), normalized),
                    )
                    for ((format, plain, padded) in formats) {
                        val baseline = transcribe(plain)
                        val actual = transcribe(padded)
                        val edits = wordEdits(reference.wordsOnly(), actual.wordsOnly())
                        Log.i("SeliaSpeakQA", "continuous_format order=$order format=$format edits=$edits " +
                            "padding_parity=${baseline == actual}")
                        assertEquals("Outer zero padding changed the $order $format transcript", baseline, actual)
                        assertTrue("Word edits for $order $format: $edits", edits <= 3)
                    }
                }
            }
        }
    }

    @Test
    fun reusesOnlyTheIdenticalOrukeetPreviewAtStop() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetPreviewDecodeReuse") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val fixtures = listOf(
            "en" to pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256),
            "cs" to pinnedFixture(context, "context-cleanup/cs-weekday.wav",
                "08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a"),
        )
        repository.acquireVerified(model).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for ((language, fixture) in fixtures) {
                    val samples = publicFixturePcm16(fixture + FloatArray(rate)).normalizedPcm16()
                    val phrases = gate.PreviewPhrases(rate)
                    val preview = samples.indices.step(4_096).firstNotNullOf { start ->
                        phrases.accept(samples.copyOfRange(start, minOf(start + 4_096, samples.size)))
                    }
                    val bounds = gate.speechRange(samples, rate)
                    assertTrue("$language preview and final audio differ", preview.contentEquals(bounds.trim(samples)))

                    suspend fun finish(input: FloatArray, rememberPreview: Boolean, label: String): Pair<RecognitionResult, Int> {
                        val provisional = recognizer.transcribe(
                            preview, splitOrukeetAtPauses = true, recoverOrukeetOmissions = false,
                            rememberOrukeetPreview = rememberPreview,
                        )
                        assertTrue(provisional.text.isNotBlank())
                        var decodes = 0
                        val start = SystemClock.elapsedRealtime()
                        val cpuStart = Process.getElapsedCpuTime()
                        val final = recognizer.transcribe(
                            input, splitOrukeetAtPauses = true, span = bounds.audio,
                            onDecodeForTest = { decodes++ },
                        )
                        val cpu = Process.getElapsedCpuTime() - cpuStart
                        val elapsed = SystemClock.elapsedRealtime() - start
                        Log.i("SeliaSpeakQA", "orukeet_preview_reuse language=$language case=$label " +
                            "remember=$rememberPreview decodes=$decodes wall_ms=$elapsed cpu_ms=$cpu")
                        return final to decodes
                    }

                    val baseline = finish(samples, rememberPreview = false, label = "match")
                    assertTrue(baseline.second > 0)
                    repeat(2) {
                        val candidate = finish(samples, rememberPreview = true, label = "match")
                        assertEquals(baseline.first, candidate.first)
                        assertEquals(baseline.second - 1, candidate.second)
                    }
                    assertEquals(baseline, finish(samples, rememberPreview = false, label = "match"))

                    val changed = samples.copyOf().apply { this[bounds.audio.first] += 1f / 32_768 }
                    val changedBaseline = finish(changed, rememberPreview = false, label = "changed")
                    assertEquals(changedBaseline, finish(changed, rememberPreview = true, label = "changed"))
                }
            }
        }
    }

    @Test
    fun reusesClosedOrukeetClausesWithoutChangingTheFinalTranscript() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetClosedClauses") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val clips = loadPinnedShortBilingualPairs(File(context.filesDir, "short-full-routing"))
            .flatMap { (english, czech) -> listOf(english, czech) }
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val playlist = List(20) { clips[it % clips.size] }
        val samples = publicFixturePcm16(editorMatrixAudio(playlist, 1_000)).normalizedPcm16()
        val span = orukeetDecodeSpan(CapturedSpeech(samples, gate.speechRange(samples, rate)))
        val ranges = orukeetRanges(samples, span = span).toList()
        assertEquals(playlist.size, ranges.size)
        DictationRecognition(context).nativeWork.withLock {
            checkNotNull(ModelRepository(context).acquireVerified(model)).use {
                LocalRecognizer(context, model, null).use { recognizer ->
                    suspend fun replay(prepared: Boolean): Pair<RecognitionResult, Int> {
                        val clauses = if (prepared) OrukeetPreviewClauses() else null
                        val phrases = gate.PreviewPhrases(rate)
                        var ahead = 0
                        val before = Process.getElapsedCpuTime()
                        for (start in samples.indices step 4_096) {
                            val chunk = samples.copyOfRange(start, minOf(samples.size, start + 4_096))
                            clauses?.accept(chunk)
                            val phrase = phrases.accept(chunk) ?: continue
                            val preview = recognizer.transcribe(phrase, splitOrukeetAtPauses = true,
                                recoverOrukeetOmissions = false, rememberOrukeetPreview = true)
                            if (clauses != null && preview.text.isNotEmpty() &&
                                recognizer.prepareOrukeetClause(clauses) { true }) ahead++
                        }
                        var decodes = 0
                        val allocatedBefore = artAllocatedBytes()
                        val stopCpu = Process.getElapsedCpuTime()
                        val stop = SystemClock.elapsedRealtime()
                        val result = recognizer.transcribe(samples, splitOrukeetAtPauses = true, span = span,
                            onDecodeForTest = { decodes++ })
                        Log.i("SeliaSpeakQA", "orukeet_closed prepared=$prepared previews_cpu_ms=${stopCpu - before} " +
                            "ahead=$ahead final_decodes=$decodes final_ms=${SystemClock.elapsedRealtime() - stop} " +
                            "final_cpu_ms=${Process.getElapsedCpuTime() - stopCpu} " +
                            "final_allocated_bytes=${artAllocationDelta(allocatedBefore)}")
                        if (prepared) assertEquals(ranges.size - 2, ahead)
                        return result to decodes
                    }
                    val baseline = replay(false)
                    val candidate = replay(true)
                    assertTrue(baseline.first.text.isNotBlank())
                    assertEquals(baseline.first, candidate.first)
                    assertEquals(ranges.size - 2, baseline.second - candidate.second)

                    // Even a single changed sample invalidates the prepared primary decode.
                    val firstThree = ranges.first().first..ranges[2].last
                    val changed = samples.copyOf().apply { this[ranges[1].first] += 1f / 32_768 }
                    fun firstClauses() = OrukeetPreviewClauses().apply { accept(samples.copyOfRange(0, firstThree.last + 1)) }
                    assertFalse(recognizer.prepareOrukeetClause(firstClauses()) { false })
                    suspend fun decodesFor(input: FloatArray): Int {
                        assertTrue(recognizer.prepareOrukeetClause(firstClauses()) { true })
                        var decodes = 0
                        recognizer.transcribe(input, splitOrukeetAtPauses = true, span = firstThree,
                            recoverOrukeetOmissions = false, onDecodeForTest = { decodes++ })
                        return decodes
                    }
                    assertEquals(2, decodesFor(samples))
                    assertEquals(3, decodesFor(changed))
                }
            }
        }
    }

    @Test
    fun recoversVoicedOrukeetGapWithoutChangingControlTranscripts() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetVoicedGap") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val rate = AudioCapture.SAMPLE_RATE
        val (english, czech) = continuousBilingualFixtures(context)
        val holdoutEn = pinnedFixture(context, "asr-fixture.wav", "6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f")
        val holdoutCs = pinnedFixture(context, "orukeet-extra-cs.wav", "4059388989ebfd50c22f8ec241973b334ddb3de4e6366706432855b12669de77")
        val holdoutEnReference = "After early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels."
        val holdoutCsReference = "Ačkoliv se v momentě nárazu auta v domě nacházeli tři lidé, ani jeden z nich nebyl zraněn."
        val pause = FloatArray(rate * 13 / 10)
        val seam = SpeechGate(paddingMs = 20)
        val clippedEn = seam.trim(holdoutEn, rate)
        val clippedCs = seam.trim(holdoutCs, rate)
        val cases = listOf(
            Triple("cs_en", czech + english, "$CZECH_REFERENCE $ENGLISH_REFERENCE"),
            Triple("en_cs", english + czech, "$ENGLISH_REFERENCE $CZECH_REFERENCE"),
            Triple("cs_pause_en", czech + pause + english, "$CZECH_REFERENCE $ENGLISH_REFERENCE"),
            Triple("en_pause_cs", english + pause + czech, "$ENGLISH_REFERENCE $CZECH_REFERENCE"),
            Triple("cs", czech, CZECH_REFERENCE),
            Triple("en", english, ENGLISH_REFERENCE),
            Triple("cs_holdout_en", clippedCs + clippedEn, "$holdoutCsReference $holdoutEnReference"),
            Triple("en_holdout_cs", clippedEn + clippedCs, "$holdoutEnReference $holdoutCsReference"),
            Triple("cs_holdout_pause_en", clippedCs + pause + clippedEn, "$holdoutCsReference $holdoutEnReference"),
            Triple("cs_holdout", clippedCs, holdoutCsReference),
            Triple("en_holdout", clippedEn, holdoutEnReference),
        )
        DictationModelFiles(repository::acquireVerified).use { files ->
            files.verify(model)
            LocalRecognizer(context, model, null).use { recognizer ->
                for ((name, source, reference) in cases) {
                    val pcm = publicFixturePcm16(source)
                    val samples = FloatArray(pcm.size).also { pcm.writeNormalizedPcm16(it) }
                    val bounds = SpeechGate().speechRange(samples, rate).audio
                    var baselineDecodes = 0
                    var candidateDecodes = 0
                    val baselineStart = SystemClock.elapsedRealtime()
                    val baseline = recognizer.transcribe(
                        samples, true, span = bounds, recoverOrukeetInterior = false,
                        onDecodeForTest = { baselineDecodes++ },
                    )
                    val baselineMs = SystemClock.elapsedRealtime() - baselineStart
                    val candidateStart = SystemClock.elapsedRealtime()
                    val candidate = recognizer.transcribe(
                        samples, true, span = bounds, onDecodeForTest = { candidateDecodes++ },
                    )
                    val candidateMs = SystemClock.elapsedRealtime() - candidateStart
                    val expected = reference.wordsOnly()
                    val baselineEdits = wordEdits(expected, baseline.text.wordsOnly())
                    val candidateWords = candidate.text.wordsOnly()
                    val candidateEdits = wordEdits(expected, candidateWords)
                    Log.i("SeliaSpeakQA", "orukeet_gap_regression fixture=$name baseline_edits=$baselineEdits " +
                        "candidate_edits=$candidateEdits baseline_decodes=$baselineDecodes candidate_decodes=$candidateDecodes " +
                        "baseline_ms=$baselineMs candidate_ms=$candidateMs")
                    if (name == "cs_en") {
                        assertTrue("The baseline must reproduce the missing clause", baselineEdits > 3)
                        assertTrue("Word edits after recovery: $candidateEdits", candidateEdits <= 3)
                        assertTrue(candidateWords.startsWith("kácení bylo "))
                        assertTrue(candidateWords.indexOf(" ask not what ") > 0)
                        assertEquals(1, baselineDecodes)
                        assertTrue(candidateDecodes in 2..3)
                    } else {
                        assertEquals("$name transcript and language", baseline, candidate)
                        assertEquals("$name native decode count", baselineDecodes, candidateDecodes)
                    }
                }
            }
        }
    }

    @Test
    fun orukeetQuietPausesPreserveBothLanguages() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetPauseProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        data class Clip(val pcm: FloatArray, val reference: String) {
            fun followedBy(next: Clip, gapMs: Int, background: Float = 0f): Clip {
                val gap = FloatArray(AudioCapture.SAMPLE_RATE * gapMs / 1_000) { if (it % 2 == 0) background else -background }
                return Clip(pcm + gap + next.pcm, "$reference ${next.reference}")
            }
        }
        val en = Clip(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256), ENGLISH_REFERENCE)
        val cs = Clip(pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256), CZECH_REFERENCE)
        val extraEn = Clip(
            pinnedFixture(context, "asr-fixture.wav", "6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f"),
            "After early nightfall the yellow lamps would light up here and there the squalid quarter of the brothels.",
        )
        val extraCs = Clip(
            pinnedFixture(context, "orukeet-extra-cs.wav", "4059388989ebfd50c22f8ec241973b334ddb3de4e6366706432855b12669de77"),
            "Ačkoliv se v momentě nárazu auta v domě nacházeli tři lidé, ani jeden z nich nebyl zraněn.",
        )
        val clips = mapOf(
            "en_cs" to en.followedBy(cs, 400),
            "cs_en" to cs.followedBy(en, 400),
            "different_en_cs" to extraEn.followedBy(extraCs, 1_000, background = 0.001f),
            "en_en" to en.followedBy(extraEn, 1_000),
            "cs_cs" to extraCs.followedBy(cs, 1_000),
            "en_single" to en,
            "cs_single" to cs,
        )
        val mixed = setOf("en_cs", "cs_en", "different_en_cs")
        val scores = mutableMapOf<Pair<String, Boolean>, Int>()
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for (split in listOf(false, true, true, false)) {
                    for ((name, clip) in clips) {
                        val started = SystemClock.elapsedRealtime()
                        val cpuStarted = Process.getElapsedCpuTime()
                        val result = recognizer.transcribe(clip.pcm, splitOrukeetAtPauses = split, recoverOrukeetOmissions = false)
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val cpuMs = Process.getElapsedCpuTime() - cpuStarted
                        val reference = clip.reference.wordsOnly()
                        val words = result.text.wordsOnly()
                        val edits = wordEdits(reference, words)
                        val spans = if (split) orukeetRanges(clip.pcm) else parakeetRanges(clip.pcm)
                        Log.i("SeliaSpeakQA", "orukeet_pauses case=$name split=$split segments=${spans.count()} " +
                            "decode_ms=$elapsed cpu_ms=$cpuMs edits=$edits words=${reference.count { it == ' ' } + 1}")
                        assertEquals("Word edits changed on repetition", scores.getOrPut(name to split) { edits }, edits)
                    }
                }
            }
        }
        for (name in clips.keys) {
            assertTrue("$name added word errors", scores.getValue(name to true) <= scores.getValue(name to false))
        }
        for (name in mixed) {
            assertTrue("$name did not retain both clauses", scores.getValue(name to true) <= 1)
        }
        assertTrue("Pauses did not improve any mixed-language clip", mixed.any { scores.getValue(it to true) < scores.getValue(it to false) })
    }

    @Test
    fun comparesOrukeetPauseDecodingWithLeadingNoise() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetLeadingNoise") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val rate = AudioCapture.SAMPLE_RATE
        val gap = FloatArray(rate * 13 / 10)
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val noiseFiles = mapOf(
            "1-100210-A-36.wav" to "351f7fa9ee5cb3c3ccccb76eea86d0b314f49e0b921244b566040e30c448776f",
            "1-17367-A-10.wav" to "a8a44b69235172c45443596bb2e651558825836d392bc14da860097b77054f38",
            "1-1791-A-26.wav" to "3eed0511dcf252308a43602155d76757883f3531bd47f9f9a869c2f82ea67efb",
            "1-18631-A-23.wav" to "6a7556411b561525d1f0933f216fd866e00a16247fb57fbe0b5c833f7310642a",
            "1-19111-A-24.wav" to "465aed65bad449f620eea7395dcd1bbfb6e971c424608f45c4579661ada48612",
            "1-20545-A-28.wav" to "82c2edee8d090ca940b269cc51a45f0224b5736c5d039711479a2b5faf961990",
            "1-21934-A-38.wav" to "56707e4e1ef7a4894a91808cd4ed352d27fb2de1fc146aadcda4299d49446c6e",
            "1-26143-A-21.wav" to "ab7a047cc0d33f5b7d4cb06bb11862799ce9e1f07f2a4e07c9338fb37b7e86a0",
            "1-36393-A-23.wav" to "4e01b66b23aa090f030c30d94cacee324e21e248b316a566e99bc24ff5b0ee25",
            "1-39937-A-28.wav" to "5d79a83f16f844c0ddb3b954b81d7261f60e514a7382b7dc5d2ff41469674cfd",
        )
        val repository = ModelRepository(context)
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                suspend fun compare(name: String, audio: FloatArray, reference: String) {
                    val ranges = orukeetRanges(audio).toList()
                    val speech = ranges.map { supportsSpeechRetry(context.assets, audio, it, requireValidScore = true) {} }
                    val expected = reference.wordsOnly()
                    val scores = mutableMapOf<Boolean, Int>()
                    for (verify in listOf(false, true, true, false)) {
                        val started = SystemClock.elapsedRealtime()
                        val cpu = Process.getElapsedCpuTime()
                        var decodes = 0
                        val words = recognizer.transcribe(audio, splitOrukeetAtPauses = true,
                            recoverOrukeetOmissions = false, verifyOrukeetPauseOpening = verify,
                            onDecodeForTest = { decodes++ }).text.wordsOnly()
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val cpuMs = Process.getElapsedCpuTime() - cpu
                        val edits = wordEdits(expected, words)
                        Log.i("SeliaSpeakQA", "orukeet_leading_noise case=$name verify=$verify " +
                            "ends=${ranges.joinToString(",") { (it.last + 1).toString() }} speech=${speech.joinToString(",")} " +
                            "decodes=$decodes elapsed_ms=$elapsed cpu_ms=$cpuMs edits=$edits " +
                            "expected_ending=${words.endsWith(CZECH_REFERENCE.wordsOnly())}")
                        assertEquals("$name changed between repeats", scores.getOrPut(verify) { edits }, edits)
                    }
                    assertTrue("$name gained word errors", scores.getValue(true) <= scores.getValue(false))
                    if (name == "1-20545-A-28.wav") {
                        assertTrue("The baseline must reproduce the lost ending", scores.getValue(false) > 0)
                        assertEquals("The verified opening must preserve all words", 0, scores.getValue(true))
                        assertEquals(expected, recognizer.transcribe(audio).text.wordsOnly())
                    }
                }
                compare("clean", czech, CZECH_REFERENCE)
                compare("en_cs", english + gap + czech, "$ENGLISH_REFERENCE $CZECH_REFERENCE")
                compare("cs_cs", czech + gap + czech, "$CZECH_REFERENCE $CZECH_REFERENCE")
                for ((name, hash) in noiseFiles) {
                    val noise = pinnedFixture(context, "orukeet-leading/$name", hash)
                    val gain = 0.20f / noise.maxOf { kotlin.math.abs(it) }
                    for (index in noise.indices) noise[index] *= gain
                    compare(name, noise + gap + czech, CZECH_REFERENCE)
                }
            }
        }
    }

    @Test
    fun orukeetKeepsTheBilingualPauseWithAConstantSignalOffset() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetOffsetProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val english = gate.trim(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256), rate)
        val czech = gate.trim(pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256), rate)
        val gap = FloatArray(rate * 13 / 10)
        var correct = true
        checkNotNull(ModelRepository(context).acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for ((name, first, second) in listOf(
                    Triple("en_cs", english, czech),
                    Triple("cs_en", czech, english),
                )) {
                    val reference = if (name == "en_cs") "$ENGLISH_REFERENCE $CZECH_REFERENCE"
                    else "$CZECH_REFERENCE $ENGLISH_REFERENCE"
                    val audio = first + gap + second
                    var cleanRanges = emptyList<IntRange>()
                    for (bias in listOf(0f, 0.02f)) {
                        val samples = FloatArray(audio.size) { audio[it] * 0.97f + bias }
                        val ranges = orukeetRanges(samples).toList()
                        if (bias == 0f) cleanRanges = ranges
                        val cut = ranges.first().last + 1
                        val splitsAtPause = ranges.size == 2 && cut in first.size..first.size + gap.size
                        val start = SystemClock.elapsedRealtime()
                        val result = recognizer.transcribe(samples, splitOrukeetAtPauses = true)
                        val edits = wordEdits(reference.wordsOnly(), result.text.wordsOnly())
                        Log.i("SeliaSpeakQA", "orukeet_offset case=$name bias=$bias segments=${ranges.size} " +
                            "first_end=$cut edits=$edits words=28 decode_ms=${SystemClock.elapsedRealtime() - start}")
                        if (!splitsAtPause || ranges != cleanRanges || edits > 2) correct = false
                    }
                }
            }
        }
        assertTrue("A constant offset must preserve the bilingual pause and both clauses", correct)
    }

    @Test
    fun measuresOrukeetRecoveryWithAnOffsetQuietTail() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetOffsetTailProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val rate = AudioCapture.SAMPLE_RATE
        val fixture = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val appended = fixture + FloatArray(4 * rate)
        val reference = ENGLISH_REFERENCE.wordsOnly()
        checkNotNull(ModelRepository(context).acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for (bias in listOf(0f, 0.02f, -0.02f)) {
                    val samples = FloatArray(appended.size) { appended[it] * 0.97f + bias }
                    val tail = fixture.size until appended.size
                    val permitsRetry = hasOrukeetEdgeActivity(samples, tail)
                    val transcripts = mutableListOf<String>()
                    for (recover in listOf(false, true, true, false)) {
                        val started = SystemClock.elapsedRealtime()
                        val cpu = Process.getElapsedCpuTime()
                        var decodes = 0
                        val words = recognizer.transcribe(samples, splitOrukeetAtPauses = true,
                            recoverOrukeetOmissions = recover, onDecodeForTest = { decodes++ }).text.wordsOnly()
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val cpuMs = Process.getElapsedCpuTime() - cpu
                        transcripts += words
                        Log.i("SeliaSpeakQA", "orukeet_offset_tail bias=$bias recovery=$recover tail_activity=$permitsRetry " +
                            "decodes=$decodes edits=${wordEdits(reference, words)} elapsed_ms=$elapsed cpu_ms=$cpuMs")
                    }
                    assertEquals(listOf(reference, reference, reference, reference), transcripts)
                }
            }
        }
    }

    @Test
    fun orukeetSwitchesLanguagesEvenWithAClickInThePause() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetPauseProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val english = gate.trim(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256), rate)
        val czech = gate.trim(pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256), rate)
        val audio = english + fixturePause(withClick = true) + czech
        val reference = "$ENGLISH_REFERENCE $CZECH_REFERENCE".wordsOnly()
        assertEquals(1, orukeetRanges(audio, tolerateClicks = false).count())
        assertEquals(2, orukeetRanges(audio).count())
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                val before = recognizer.transcribe(
                    audio, splitOrukeetAtPauses = true, tolerateOrukeetClicks = false, recoverOrukeetOmissions = false,
                ).text
                val after = recognizer.transcribe(audio, splitOrukeetAtPauses = true, recoverOrukeetOmissions = false).text
                val baselineEdits = wordEdits(reference, before.wordsOnly())
                val candidateEdits = wordEdits(reference, after.wordsOnly())
                Log.i("SeliaSpeakQA", "orukeet_pause_click edits_before=$baselineEdits edits_after=$candidateEdits")
                assertTrue("The noisy pause must preserve both clauses", candidateEdits <= 2)
                assertTrue("The noisy pause must improve recognition", candidateEdits < baselineEdits)
            }
        }
    }

    @Test
    fun orukeetRecoversAnOmittedClauseWithoutAnInsertedPause() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("orukeetTailRecovery") == "true")
        val acousticEvidence = arguments.getString("orukeetTailAcousticEvidence") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val rate = AudioCapture.SAMPLE_RATE
        val frame = rate / 50
        fun trimToActiveFrames(pcm: FloatArray): FloatArray {
            val active = (pcm.indices step frame).filter { offset ->
                val end = minOf(pcm.size, offset + frame)
                var energy = 0.0
                for (index in offset until end) energy += pcm[index] * pcm[index]
                energy >= (end - offset) * 0.005 * 0.005
            }
            return pcm.copyOfRange((active.first() - frame).coerceAtLeast(0), (active.last() + 2 * frame).coerceAtMost(pcm.size))
        }
        val czech = pinnedFixture(context, "orukeet-tail-probe/cs-11809492102821246284.wav",
            "42c3c51ea6c698fe959ca29460dda795cf44a82775c0d0b4c2566d44dc271f3d")
        val english = pinnedFixture(context, "orukeet-tail-probe/en-2074231104398719826.wav",
            "ad6137575f2ded01074e6ae90b457022170078ea43d12d0552112a272e97604e")
        val audio = trimToActiveFrames(czech) + trimToActiveFrames(english)
        val reference = ("Na pyramidy se promítají různé scény, jednotlivé pyramidy jsou postupně osvětlovány. " +
            "These are sometimes crowded family beaches with a good range of shops lining the shore. Swimming is safe.").wordsOnly()
        val captures = if (acousticEvidence) {
            val playback = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
                for (index in indices) this[index] *= CZECH_LOOPBACK_GAIN
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                listOf(0L, 800L, 800L, 1_600L, 800L, 3_200L, 800L, 6_400L).map { hold ->
                    hold to recordPublicFixture(context, playback, quietHoldMs = hold)
                }
            }
        } else emptyList()
        val editsByMode = mutableMapOf<Boolean, Int>()
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                val hum = FloatArray(3 * rate) { index ->
                    (0.012 * sin(2 * Math.PI * 180 * index / rate)).toFloat()
                }
                for ((label, control) in listOf("Czech" to czech, "English" to english, "Leading hum" to (hum + english))) {
                    val original = recognizer.transcribe(control, splitOrukeetAtPauses = true,
                        recoverOrukeetOmissions = false).text
                    assertEquals("Recovery changed $label", original, recognizer.transcribe(control).text)
                }
                for (recover in listOf(false, true, true, false)) {
                    val started = SystemClock.elapsedRealtime()
                    val cpu = Process.getElapsedCpuTime()
                    val actual = if (recover) recognizer.transcribe(audio)
                    else recognizer.transcribe(audio, splitOrukeetAtPauses = true, recoverOrukeetOmissions = false)
                    val elapsed = SystemClock.elapsedRealtime() - started
                    val cpuMs = Process.getElapsedCpuTime() - cpu
                    val edits = wordEdits(reference, actual.text.wordsOnly())
                    assertEquals(editsByMode.getOrPut(recover) { edits }, edits)
                    Log.i("SeliaSpeakQA", "orukeet_omitted_clause recover=$recover edits=$edits decode_ms=$elapsed cpu_ms=$cpuMs")
                }
                if (acousticEvidence) {
                    val caller = coroutineContext
                    fun scoreEnding(name: String, pcm: FloatArray, range: IntRange, timestamps: FloatArray = floatArrayOf()) {
                        val vad = openSpeechVad(context.assets)
                        try {
                            val window = FloatArray(512)
                            for (boost in listOf(false, true)) {
                                vad.reset()
                                var consecutive = 0
                                var consecutiveHigh = 0
                                var longest = 0
                                var longestHigh = 0
                                var firstRunSample = -1
                                var lastActiveSample = -1
                                var peak = 0f
                                for (offset in range step window.size) {
                                    caller.ensureActive()
                                    window.fill(0f)
                                    for (index in offset..minOf(offset + window.lastIndex, range.last)) {
                                        val sample = pcm[index]
                                        window[index - offset] = if (boost) amplifiedQuietSample(sample) else sample.coerceIn(-1f, 1f)
                                    }
                                    val confidence = vad.compute(window)
                                    check(confidence.isFinite())
                                    peak = maxOf(peak, confidence)
                                    consecutive = if (confidence >= 0.50f) consecutive + 1 else 0
                                    consecutiveHigh = if (confidence >= 0.90f) consecutiveHigh + 1 else 0
                                    longest = maxOf(longest, consecutive)
                                    longestHigh = maxOf(longestHigh, consecutiveHigh)
                                    if (consecutive == 2 && firstRunSample < 0) firstRunSample = offset - window.size - range.first
                                    if (consecutive > 0) lastActiveSample = minOf(offset + window.lastIndex, range.last) - range.first
                                }
                                Log.i("SeliaSpeakQA", "orukeet_ending_vad case=$name boost=$boost " +
                                    "first_run_sample=$firstRunSample last_active_sample=$lastActiveSample " +
                                    "peak_permille=${(peak * 1000).toInt()} run_50=$longest run_90=$longestHigh " +
                                    "last_token_sample=${timestamps.lastOrNull()?.let { (it * rate).toInt() } ?: -1}")
                            }
                        } finally {
                            vad.release()
                        }
                    }
                    suspend fun compareEnding(name: String, pcm: FloatArray, span: IntRange, expected: String): Boolean {
                        var ending: Pair<IntRange, OfflineRecognizerResult?>? = null
                        val primary = recognizer.transcribe(pcm, splitOrukeetAtPauses = true,
                            recoverOrukeetOmissions = false, span = span).text.wordsOnly()
                        val recovered = recognizer.transcribe(pcm, splitOrukeetAtPauses = true, span = span,
                            onOrukeetEndingForTest = { range, result -> ending = range to result }).text.wordsOnly()
                        val (retryRange, result) = ending ?: run {
                            Log.i("SeliaSpeakQA", "orukeet_ending_evidence case=$name retry=false " +
                                "span_first=${span.first} span_end=${span.last + 1} pcm_samples=${pcm.size} " +
                                "primary_edits=${wordEdits(expected, primary)} final_edits=${wordEdits(expected, recovered)}")
                            return false
                        }
                        val retry = result?.text?.trim().orEmpty()
                        scoreEnding(name, pcm, retryRange, result?.timestamps ?: floatArrayOf())
                        if (retry.isBlank()) {
                            val outcome = if (result == null) "no_result" else "empty"
                            Log.i("SeliaSpeakQA", "orukeet_ending_evidence case=$name retry=$outcome " +
                                "span_first=${span.first} span_end=${span.last + 1} pcm_samples=${pcm.size} " +
                                "retry_first=${retryRange.first} retry_end=${retryRange.last + 1} " +
                                "primary_edits=${wordEdits(expected, primary)} final_edits=${wordEdits(expected, recovered)}")
                            return false
                        }
                        val muted = pcm.copyOf().apply { fill(0f, retryRange.first, retryRange.last + 1) }
                        val masked = recognizer.transcribe(muted, splitOrukeetAtPauses = true,
                            recoverOrukeetOmissions = false, span = span).text.wordsOnly()
                        val primaryWords = primary.split(' ').toSet()
                        val retryWords = retry.wordsOnly().split(' ').filter(String::isNotEmpty)
                        val localToken = result?.timestamps?.lastOrNull()
                            ?.takeIf { it.isFinite() && it >= 0f }?.let { (it * rate).roundToInt() }
                        val lastTokenSupported = localToken?.takeIf { it <= retryRange.last - retryRange.first }?.let { sample ->
                            val center = retryRange.first + sample
                            val contextSamples = rate / 2
                            val tokenContext = maxOf(retryRange.first, center - contextSamples)..
                                minOf(retryRange.last, center + contextSamples - 1)
                            supportsSpeechRetry(context.assets, pcm, tokenContext, checkpoint = caller::ensureActive)
                        }
                        val retained = if (lastTokenSupported == false) primary else recovered
                        Log.i("SeliaSpeakQA", "orukeet_ending_evidence case=$name retry=true " +
                            "span_first=${span.first} span_end=${span.last + 1} pcm_samples=${pcm.size} " +
                            "retry_first=${retryRange.first} retry_end=${retryRange.last + 1} " +
                            "retry_words=${retryWords.size} in_primary=${retryWords.count(primaryWords::contains)} " +
                            "primary_edits=${wordEdits(expected, primary)} final_edits=${wordEdits(expected, recovered)} " +
                            "masked_edits=${wordEdits(expected, masked)} changes_from_primary=${wordEdits(primary, masked)} " +
                            "last_token_supported=$lastTokenSupported candidate_edits=${wordEdits(expected, retained)}")
                        return lastTokenSupported == true
                    }
                    assertTrue("The omitted English clause must retain its ending under the candidate check",
                        compareEnding("mixed_control", audio, audio.indices, reference))
                    val reducedGain = FloatArray(audio.size) { audio[it] * .75f }
                    compareEnding("mixed_reduced_gain", reducedGain, reducedGain.indices, reference)
                    val englishSpeech = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                    val shortQuietEnding = englishSpeech.copyOfRange(englishSpeech.size - 7 * rate / 8, englishSpeech.size)
                    for (index in shortQuietEnding.indices) shortQuietEnding[index] /= 16f
                    scoreEnding("quiet_spoken_control", shortQuietEnding, shortQuietEnding.indices)
                    assertTrue("The attenuated control must contain speech",
                        supportsSpeechRetry(context.assets, shortQuietEnding, shortQuietEnding.indices, checkpoint = caller::ensureActive))
                    val speechGate = SpeechGate()
                    val czechReference = CZECH_REFERENCE.wordsOnly()
                    for ((index, capture) in captures.withIndex()) {
                        val (hold, pcm) = capture
                        val name = "mic_${index + 1}_hold_$hold"
                        val bounds = speechGate.findSpeechRange(pcm, rate)
                        if (bounds == null) {
                            Log.i("SeliaSpeakQA", "orukeet_ending_evidence case=$name speech=false")
                        } else {
                            val span = orukeetDecodeSpan(CapturedSpeech(pcm, bounds))
                            compareEnding(name, pcm, span, czechReference)
                            if (span != pcm.indices) compareEnding("${name}_full", pcm, pcm.indices, czechReference)
                        }
                    }
                }
            }
        }
        assertTrue("The regression case must omit the English clause with recovery off", editsByMode.getValue(false) >= 17)
        assertTrue("Recovery must retain most of both clauses", editsByMode.getValue(true) <= 6)
    }

    @Test
    fun orukeetCpuThreadComparison() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("orukeetThreadProbe") == "true")
        val lateHandoff = arguments.getString("orukeetHandoffThreads") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val en = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val cs = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val rate = AudioCapture.SAMPLE_RATE
        val clips = listOf(
            Triple("en", en, ENGLISH_REFERENCE),
            Triple("cs", cs, CZECH_REFERENCE),
        ) + if (lateHandoff) {
            val phrase = en + FloatArray(rate * 13 / 10)
            val boostedCzech = cs.copyOf().apply {
                val gain = 10f.pow(10f / 20f)
                for (index in indices) this[index] *= gain
            }
            val reference = List(3) { ENGLISH_REFERENCE }.joinToString(" ") + " $CZECH_REFERENCE"
            listOf(Triple("late_en_cs", phrase + phrase + phrase + boostedCzech, reference))
        } else listOf(Triple("en_cs", en + FloatArray(rate * 2 / 5) + cs, "$ENGLISH_REFERENCE $CZECH_REFERENCE"))
        val order = if (lateHandoff) listOf(2, 3, 3, 2, 2, 3, 3, 2) else listOf(1, 2, 4, 4, 2, 1)
        val gate = SpeechGate()
        val baseline = mutableMapOf<String, RecognitionResult>()
        var verificationAttempts = 0
        DictationModelFiles {
            verificationAttempts++
            repository.acquireVerified(it)
        }.use { files ->
            val verifyStarted = SystemClock.elapsedRealtime()
            files.verify(model)
            val verifyMs = SystemClock.elapsedRealtime() - verifyStarted
            for (threads in order) {
                val openStarted = SystemClock.elapsedRealtime()
                files.verify(model)
                val reuseMs = SystemClock.elapsedRealtime() - openStarted
                val cpuStarted = Process.getElapsedCpuTime()
                LocalRecognizer(context, model, null, threads).use { recognizer ->
                    Log.i("SeliaSpeakQA", "orukeet_threads threads=$threads load_ms=${SystemClock.elapsedRealtime() - openStarted - reuseMs} " +
                        "load_cpu_ms=${Process.getElapsedCpuTime() - cpuStarted} pss_kib=${Debug.getPss()}")
                    for ((language, audio, reference) in clips) {
                        val span = if (language == "late_en_cs") gate.speechRange(audio, rate).audio else audio.indices
                        val started = SystemClock.elapsedRealtime()
                        val cpu = Process.getElapsedCpuTime()
                        val result = recognizer.transcribe(audio, splitOrukeetAtPauses = true, span = span)
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val cpuMs = Process.getElapsedCpuTime() - cpu
                        val edits = wordEdits(reference.wordsOnly(), result.text.wordsOnly())
                        Log.i("SeliaSpeakQA", "orukeet_threads threads=$threads language=$language " +
                            "decode_ms=$elapsed cpu_ms=$cpuMs word_edits=$edits")
                        if (language == "en" || language == "cs") assertEquals(0, edits)
                        assertEquals(baseline.getOrPut(language) { result }, result)
                    }
                }
            }
            assertEquals(1, verificationAttempts)
            Log.i("SeliaSpeakQA", "orukeet_threads verification_attempts=$verificationAttempts verify_ms=$verifyMs bytes=${model.totalBytes}")
        }
    }

    @Test
    fun comparesOrukeetSessionInitialization() = runBlocking<Unit>(Dispatchers.Default) {
        val mode = InstrumentationRegistry.getArguments().getString("orukeetSessionProbe")
        assumeTrue(mode in listOf("true", "spin"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "context-cleanup/cs-weekday.wav",
            "08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a")
        val rate = AudioCapture.SAMPLE_RATE
        val mixed = english + FloatArray(rate / 4) + english + FloatArray(rate * 2 / 5) + czech
        val gate = SpeechGate()
        val source = if (mode == "spin") {
            val czechSpeech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
            mapOf("mixed" to mixed, "en" to english, "cs" to czechSpeech,
                "long" to mixed + FloatArray(rate) + czechSpeech + FloatArray(rate) + english)
        } else mapOf("mixed" to mixed, "en" to english, "cs" to czech)
        val clips = source.mapValues { (_, audio) ->
            CapturedSpeech(audio, gate.speechRange(audio, rate))
        }
        val profiles = if (mode == "spin") linkedMapOf(
            "default" to null,
            "no_spin" to "SessionConfig.session.intra_op.allow_spinning=0",
            "spin_100us" to "SessionConfig.session.intra_op.spin_duration_us=100",
            "spin_1000us" to null,
        ) else linkedMapOf(
            "default" to null,
            "unoptimized" to "GraphOptimizationLevel=0",
            "basic" to "GraphOptimizationLevel=1",
            "extended" to "GraphOptimizationLevel=2",
            "no_prepack" to "SessionConfig.session.disable_prepacking=1",
        )
        val baseline = mutableMapOf<String, RecognitionResult>()
        val configFile = File.createTempFile("orukeet-profile-", ".conf", context.cacheDir)
        try {
            checkNotNull(ModelRepository(context).acquireVerified(model)).use {
                for (id in profiles.keys.toList() + profiles.keys.reversed()) {
                    val config = profiles.getValue(id)
                    if (config != null) configFile.writeText("$config\nDEBUG=1\n")
                    val provider = when {
                        id == "spin_1000us" -> null
                        config == null -> "cpu"
                        else -> "cpu:${configFile.absolutePath}"
                    }
                    val start = SystemClock.elapsedRealtime()
                    val cpu = Process.getElapsedCpuTime()
                    LocalRecognizer(context, model, null, 2, orukeetProviderForTest = provider).use { recognizer ->
                        Log.i("SeliaSpeakQA", "orukeet_session id=$id phase=open " +
                            "wall_ms=${SystemClock.elapsedRealtime() - start} cpu_ms=${Process.getElapsedCpuTime() - cpu} " +
                            "pss_kib=${Debug.getPss()}")
                        for ((clip, speech) in clips) {
                            val decodeStarted = SystemClock.elapsedRealtime()
                            val decodeCpu = Process.getElapsedCpuTime()
                            val result = recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = speech.bounds.audio)
                            check(result.text.isNotBlank())
                            val expected = baseline.getOrPut(clip) { result }
                            Log.i("SeliaSpeakQA", "orukeet_session id=$id phase=decode clip=$clip " +
                                "wall_ms=${SystemClock.elapsedRealtime() - decodeStarted} cpu_ms=${Process.getElapsedCpuTime() - decodeCpu} " +
                                "exact=${expected == result} word_edits=${wordEdits(expected.text.wordsOnly(), result.text.wordsOnly())}")
                            if (id == "spin_1000us") assertEquals(expected, result)
                        }
                    }
                }
            }
        } finally {
            configFile.delete()
        }
    }

    @Test
    fun orukeetPreparationMovesWorkBeforeStopAndReleasesOnCancel() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetPreparationProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val config = SpeakConfig(activeModelId = model.id)
        val clips = mapOf(
            "en" to pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256),
            "cs" to pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256),
        )

        for ((language, audio) in clips) {
            val bounds = gate.speechRange(audio, rate)
            var expected: RecognitionResult? = null
            val order = if (language == "en") listOf(false, true, true, false) else listOf(true, false, false, true)
            for (prepare in order) coroutineScope {
                DictationModelFiles(repository::acquireVerified).use { files ->
                    val openedAt = CompletableDeferred<Long>()
                    val recognition = DictationRecognition(context) { spec, hint ->
                        LocalRecognizer(context, spec, hint).also { openedAt.complete(SystemClock.elapsedRealtime()) }
                    }
                    val input = Channel<FloatArray>(64)
                    val speech = CompletableDeferred<CapturedSpeech>()
                    val worker = if (prepare) async {
                        check(gate.awaitSpeech(rate) { input.receiveCatching().getOrNull() })
                        input.cancel()
                        recognition.recognizeBatch(RecognitionChoice(model, null), files::verify) { speech.await() }
                    } else null

                    val started = SystemClock.elapsedRealtime()
                    val cpuStarted = Process.getElapsedCpuTime()
                    for (offset in audio.indices step 4_096) {
                        val end = minOf(offset + 4_096, audio.size)
                        val frameEnd = started + end * 1_000L / rate
                        delay((frameEnd - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        if (prepare) input.trySend(audio.copyOfRange(offset, end))
                    }
                    val stopped = SystemClock.elapsedRealtime()
                    input.close()
                    val result = if (worker != null) {
                        speech.complete(CapturedSpeech(audio, bounds))
                        worker.await()
                    } else recognition.finish(config, null, false, audio, bounds, files::verify, {
                        error("Automatic Orukeet uses no separate language detector")
                    }, retireLiveCleanup = {})
                    val finished = SystemClock.elapsedRealtime()
                    val cpuUsed = Process.getElapsedCpuTime() - cpuStarted
                    val ready = openedAt.await()
                    val output = checkNotNull(result.result)
                    if (expected == null) expected = output else assertEquals(expected, output)
                    assertTrue(output.text.isNotBlank())
                    Log.i("SeliaSpeakQA", "orukeet_preparation language=$language prepare=$prepare " +
                        "record_ms=${stopped - started} open_relative_to_stop_ms=${ready - stopped} " +
                        "stop_ms=${finished - stopped} cpu_ms=$cpuUsed")
                }
            }
        }

        DictationModelFiles(repository::acquireVerified).use { files ->
            val opened = CompletableDeferred<Unit>()
            val recognition = DictationRecognition(context) { spec, hint ->
                LocalRecognizer(context, spec, hint).also { opened.complete(Unit) }
            }
            val worker = async {
                recognition.recognizeBatch(RecognitionChoice(model, null), files::verify) { awaitCancellation() }
            }
            opened.await()
            val loadedPss = Debug.getPss()
            worker.cancelAndJoin()
            val releasedPss = Debug.getPss()
            assertTrue(worker.isCancelled)
            // A fresh recognizer takes the same native slot and requires the old one to be closed.
            LocalRecognizer(context, model, null).close()
            Log.i("SeliaSpeakQA", "orukeet_preparation cancel_loaded_pss_kib=$loadedPss released_pss_kib=$releasedPss")
        }
    }

    @Test
    fun routedPreparationRetriesWhenTheDetectorBecomesAvailableAtStop() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("batchRoutePreparation") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(activeModelId = model.id, detectorModelId = detector.id, routingEnabled = true,
            livePreview = true, routes = mapOf("cs" to model.id, "en" to "zipformer-en-streaming"))
        val rate = AudioCapture.SAMPLE_RATE
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val samples = czech + FloatArray(rate / 4) + czech
        val bounds = SpeechGate().speechRange(samples, rate)
        val range = CapturedSpeech(samples, bounds).routingRange(detector)
        assertEquals(ROUTING_FINAL_SAMPLES, range.last - range.first + 1)
        val window = samples.copyOfRange(range.first, range.last + 1)

        val recognition = DictationRecognition(context)
        DictationModelFiles(repository::acquireVerified).use { files ->
            var detectorBusy = false
            val prepared = SpeechLanguageDetector(context, detector).use {
                recognition.nativeWork.withLock {
                    recognition.prepareRoutedOrukeet(config, null, { window }, files::verify,
                        detectLanguage = { audio ->
                            files.verify(detector) { repository.acquireVerified(it, invalidateOnMismatch = false) }
                            try {
                                SpeechLanguageDetector(context, detector).use { it.detect(audio) }
                            } catch (error: IllegalStateException) {
                                detectorBusy = true
                                throw error
                            }
                        },
                        verifyCandidate = { throw AssertionError("An unavailable detector cannot select a model") },
                        previewPrepared = { _, _ -> throw AssertionError("Preparation failed before decoding a preview") },
                        finalAudio = { throw AssertionError("Preparation failure must return before Stop") },
                    )
                }
            }
            assertTrue(detectorBusy)
            assertEquals(null, prepared)
            suspend fun detect(audio: FloatArray): String? {
                assertTrue(window.contentEquals(audio))
                files.verify(detector)
                return SpeechLanguageDetector(context, detector).use { it.detect(audio) }
            }
            val result = recognition.finish(config, prepared, false, samples, bounds, files::verify,
                detectLanguage = ::detect,
                retireLiveCleanup = { error("This fixture has no text cleanup") },
            )
            assertEquals(RecognitionChoice(model, "cs"), result.choice)
            assertTrue(checkNotNull(result.result).text.isNotBlank())
            var previewPrepared = false
            val preparedResult = recognition.nativeWork.withLock {
                recognition.prepareRoutedOrukeet(config, null, { window }, files::verify, ::detect,
                    verifyCandidate = files::verify,
                    previewPrepared = { _, audio ->
                        assertTrue(window.contentEquals(audio))
                        previewPrepared = true
                    },
                    finalAudio = { CapturedSpeech(samples, bounds) },
                )
            }
            assertTrue(previewPrepared)
            assertEquals("The same audio must yield the same model and text", result, preparedResult)
        }
    }

    @Test
    fun routedOrukeetCanPrepareOnceTheFinalLanguageWindowIsAvailable() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetRoutedWindowProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId("whisper-base-lid"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(
            activeModelId = orukeet.id, detectorModelId = detector.id, routingEnabled = true,
            routes = mapOf("cs" to orukeet.id, "en" to "zipformer-en-streaming"),
        )
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val clip = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val samples = clip + FloatArray(rate / 4) + clip
        val fullBounds = gate.speechRange(samples, rate)
        check(fullBounds.routingSamples >= ROUTING_FINAL_SAMPLES)
        val window = samples.copyOfRange(fullBounds.audio.first, fullBounds.audio.first + ROUTING_FINAL_SAMPLES)
        val finalAudio = CapturedSpeech(samples, fullBounds)
        var previous: SessionRecognition? = null
        for (prepare in listOf(false, true, true, false)) coroutineScope {
            DictationModelFiles(repository::acquireVerified).use { files ->
                val opened = CompletableDeferred<Long>()
                val recognizer = DictationRecognition(context) { model, hint ->
                    LocalRecognizer(context, model, hint).also { opened.complete(SystemClock.elapsedRealtime()) }
                }
                suspend fun detect(audio: FloatArray): String? {
                    assertTrue("Only the exact final routing window can be reused", window.contentEquals(audio))
                    files.verify(detector)
                    return SpeechLanguageDetector(context, detector).use { it.detect(audio) }
                }
                val completed = CompletableDeferred<CapturedSpeech>()
                val input = Channel<FloatArray>(64)
                val observedWindowAt = CompletableDeferred<Long>()
                val started = SystemClock.elapsedRealtime()
                val cpuStarted = Process.getElapsedCpuTime()
                val worker = if (prepare) async {
                    val readChunk = suspend { input.receiveCatching().getOrNull() }
                    val prefix = gate.readLanguagePrefix(rate, readChunk)
                    val ready = checkNotNull(gate.readFinalLanguageWindow(prefix, rate, ROUTING_FINAL_SAMPLES, readChunk))
                    observedWindowAt.complete(SystemClock.elapsedRealtime())
                    recognizer.nativeWork.withLock {
                        checkNotNull(recognizer.prepareRoutedOrukeet(
                            config, null, { ready }, files::verify, ::detect,
                            verifyCandidate = { model ->
                                files.verify(model) { repository.acquireVerified(it, invalidateOnMismatch = false) }
                            },
                            finalAudio = completed::await,
                        ))
                    }
                } else null

                for (offset in samples.indices step 4_096) {
                    val end = minOf(offset + 4_096, samples.size)
                    delay((started + end * 1_000L / rate - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    if (prepare && !observedWindowAt.isCompleted) input.trySend(samples.copyOfRange(offset, end))
                }
                val stopped = SystemClock.elapsedRealtime()
                input.close()
                val result = if (worker == null) {
                    recognizer.finish(
                        config, null, false, samples, fullBounds, files::verify, ::detect,
                        retireLiveCleanup = { error("This fixture has no text cleanup") },
                    )
                } else {
                    completed.complete(finalAudio)
                    worker.await()
                }
                val ended = SystemClock.elapsedRealtime()
                val cpuUsed = Process.getElapsedCpuTime() - cpuStarted
                assertEquals("cs", result.choice.language)
                assertEquals(orukeet, result.choice.model)
                assertTrue(checkNotNull(result.result).text.isNotBlank())
                if (previous == null) previous = result else assertEquals(previous, result)
                Log.i("SeliaSpeakQA", "orukeet_routed_window prepare=$prepare audio_ms=${stopped - started} " +
                    "window_ready_ms=${if (prepare) observedWindowAt.await() - started else -1} " +
                    "open_relative_to_stop_ms=${opened.await() - stopped} stop_ms=${ended - stopped} cpu_ms=$cpuUsed")
            }
        }
        DictationModelFiles(repository::acquireVerified).use { files ->
            val modified = samples.copyOf()
            modified[fullBounds.audio.first] = 0.01f
            val different = CapturedSpeech(modified, fullBounds)
            check(!different.matches(window))
            val recognition = DictationRecognition(context)
            val stale = recognition.nativeWork.withLock {
                recognition.prepareRoutedOrukeet(config, null, { window }, files::verify, { "cs" },
                    verifyCandidate = { model ->
                        files.verify(model) { repository.acquireVerified(it, invalidateOnMismatch = false) }
                    },
                ) { different }
            }
            assertEquals("Changed recorded audio must discard the prepared recognizer's result", null, stale)
            LocalRecognizer(context, orukeet, null).close()
        }
        val recognition = DictationRecognition(context)
        var rejectedCandidate = false
        val switched = recognition.nativeWork.withLock {
            recognition.prepareRoutedOrukeet(
                config, RecognitionChoice(orukeet, "cs"), { window },
                verifyModel = { error("The changed route opens its model at Stop") },
                verifyCandidate = { model ->
                    assertEquals(orukeet.id, model.id)
                    rejectedCandidate = true
                    throw ModelIntegrityException()
                },
                detectLanguage = { "en" },
                finalAudio = { finalAudio },
            )
        }
        assertTrue(rejectedCandidate)
        assertEquals("zipformer-en-streaming", checkNotNull(switched).choice.model.id)
        assertEquals(null, switched.result)
        recognition.nativeWork.withLock {
            val rejected = recognition.prepareRoutedOrukeet(
                config, null, { window },
                verifyModel = { error("An unconfirmed route cannot invalidate a model") },
                detectLanguage = { "cs" },
                verifyCandidate = { throw ModelIntegrityException() },
                finalAudio = { error("A rejected candidate leaves the recording to final recognition") },
            )
            assertEquals(null, rejected)
        }
    }

    @Test
    fun routedOrukeetCanVerifyDuringShortRecordings() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("routedWarmProbe") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detectorId = arguments.getString("routedWarmDetector", "whisper-base-lid")
        require(detectorId in setOf("whisper-base-lid", "voxlingua107-ecapa-int8-lid"))
        val detector = requireNotNull(ModelCatalog.byId(detectorId))
        val modelId = arguments.getString("routedWarmModel", ModelCatalog.ORUKEET_MODEL_ID)
        require(modelId in setOf(ModelCatalog.ORUKEET_MODEL_ID, "parakeet-tdt-v3-int8"))
        val speechModel = requireNotNull(ModelCatalog.byId(modelId))
        val config = SpeakConfig(activeModelId = modelId, detectorModelId = detector.id, routingEnabled = true,
            routes = mapOf("cs" to modelId, "en" to "zipformer-en-streaming"))
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val source = if (detector.family == ModelFamily.VOXLINGUA) {
            pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        } else pinnedFixture(
            context,
            "routed-warm-cs-10156394800443028290.wav",
            "dab192032a7de374c6f3b3ab4165411abce40ad89cfce3c00fccc24d304fdedb",
        )
        val clipped = source.copyOfRange(0, minOf(source.size, 8 * rate))
        val samples = if (detector.family == ModelFamily.VOXLINGUA) source else clipped
        val bounds = gate.speechRange(samples, rate)
        assertTrue(bounds.routingSamples in (4 * rate) until ROUTING_FINAL_SAMPLES)
        val finalAudio = CapturedSpeech(samples, bounds)
        if (detector.family == ModelFamily.VOXLINGUA && modelId == ModelCatalog.ORUKEET_MODEL_ID) {
            val clippedBounds = gate.speechRange(clipped, rate)
            val recognition = DictationRecognition(context)
            DictationModelFiles(repository::acquireVerified).use { files ->
                suspend fun finish(settings: SpeakConfig): SessionRecognition = recognition.finish(
                    settings, null, false, clipped, clippedBounds, files::verify,
                    detectLanguage = { audio ->
                        files.verify(detector)
                        SpeechLanguageDetector(context, detector).use { it.detect(audio) }.also {
                            Log.i("SeliaSpeakQA", "routed_orukeet_clipped fallback=${settings.routingAutomaticFallback} label=$it")
                        }
                    },
                    retireLiveCleanup = { error("This fixture has no text cleanup") },
                )
                val rejection = try {
                    finish(config)
                    null
                } catch (error: MissingLanguageRouteException) {
                    error
                }
                assertEquals("sk", checkNotNull(rejection).detectedLanguage)
                assertEquals(null, rejection.configuredModelId)
                val recovered = finish(config.copy(activeModelId = "zipformer-en-streaming", language = "en",
                    routingAutomaticFallback = true, routingFallbackModelId = modelId))
                val direct = finish(config.copy(routingEnabled = false))
                assertEquals(RecognitionChoice(speechModel, null), recovered.choice)
                assertTrue(checkNotNull(recovered.result).text.isNotBlank())
                assertEquals(direct, recovered)
                Log.i("SeliaSpeakQA", "routed_orukeet_clipped recovered_matches_direct=true")
            }
        }
        var baseline: SessionRecognition? = null
        for (warm in listOf(false, true, true, false)) coroutineScope {
            var verifiedAt = 0L
            var hashMs = 0L
            var hashCalls = 0
            val detections = mutableListOf<Triple<Int, Long, Long>>()
            var asrOpenedAt = 0L
            var asrOpenMs = 0L
            suspend fun acquire(model: ModelSpec, invalidateOnMismatch: Boolean = true): AutoCloseable? {
                val started = SystemClock.elapsedRealtime()
                return repository.acquireVerified(model, invalidateOnMismatch).also {
                    if (model == speechModel) {
                        hashCalls++
                        verifiedAt = SystemClock.elapsedRealtime()
                        hashMs = verifiedAt - started
                    }
                }
            }
            DictationModelFiles(::acquire).use { files ->
                suspend fun verifyCandidate(model: ModelSpec) {
                    files.verify(model) { acquire(it, invalidateOnMismatch = false) }
                }
                suspend fun detect(audio: FloatArray): String? {
                    files.verify(detector)
                    val opening = SystemClock.elapsedRealtime()
                    return SpeechLanguageDetector(context, detector).use {
                        val opened = SystemClock.elapsedRealtime()
                        it.detect(audio).also {
                            detections += Triple(audio.size, opened - opening, SystemClock.elapsedRealtime() - opened)
                        }
                    }
                }
                val input = Channel<FloatArray>(64)
                val started = SystemClock.elapsedRealtime()
                val cpuStarted = Process.getElapsedCpuTime()
                val recognition = DictationRecognition(context) { model, hint ->
                    val opening = SystemClock.elapsedRealtime()
                    LocalRecognizer(context, model, hint).also {
                        asrOpenedAt = SystemClock.elapsedRealtime()
                        asrOpenMs = asrOpenedAt - opening
                    }
                }
                val preview = async {
                    val read = suspend { input.receiveCatching().getOrNull() }
                    val prefix = gate.readLanguagePrefix(rate, read)
                    val language = detect(prefix)
                    assertEquals("Czech prefix must choose the candidate recognizer", "cs", language)
                    val choice = recognition.selectModel(config, language)
                    if (modelId == ModelCatalog.ORUKEET_MODEL_ID) {
                        val prepared = recognition.nativeWork.withLock {
                            recognition.prepareRoutedOrukeet(
                                config, choice.takeIf { warm }, {
                                    assertEquals(if (warm) 1 else 0, hashCalls)
                                    gate.readFinalLanguageWindow(prefix, rate, ROUTING_FINAL_SAMPLES, read)
                                },
                                files::verify, ::detect, ::verifyCandidate, finalAudio = { finalAudio },
                            )
                        }
                        assertEquals("The short recording has no full preparation window", null, prepared)
                    } else if (warm) {
                        verifyCandidate(choice.model)
                    }
                    SessionRecognition(choice, null, prefix.size)
                }
                for (offset in samples.indices step 4_096) {
                    val end = minOf(offset + 4_096, samples.size)
                    delay((started + end * 1_000L / rate - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    input.send(samples.copyOfRange(offset, end))
                }
                val stopped = SystemClock.elapsedRealtime()
                input.close()
                val result = recognition.finish(
                    config, preview.await(), false, samples, bounds, files::verify, ::detect,
                    retireLiveCleanup = { error("This fixture has no text cleanup") },
                )
                val end = SystemClock.elapsedRealtime()
                assertEquals("cs", result.choice.language)
                assertEquals(modelId, result.choice.model.id)
                assertTrue(checkNotNull(result.result).text.isNotBlank())
                if (baseline == null) baseline = result else assertEquals(baseline, result)
                assertEquals("The model must be hashed only once", 1, hashCalls)
                assertEquals("The short path must check both the prefix and the final route", 2, detections.size)
                val (finalSamples, detectorOpenMs, detectorInferenceMs) = detections.last()
                Log.i("SeliaSpeakQA", "routed_batch_short model=$modelId detector=$detectorId warm=$warm audio_ms=${stopped - started} " +
                    "hash_ms=$hashMs hash_relative_to_stop_ms=${verifiedAt - stopped} " +
                    "final_samples=$finalSamples final_detector_open_ms=$detectorOpenMs final_detector_run_ms=$detectorInferenceMs " +
                    "asr_open_ms=$asrOpenMs asr_decode_and_close_ms=${end - asrOpenedAt} " +
                    "stop_ms=${end - stopped} cpu_ms=${Process.getElapsedCpuTime() - cpuStarted}")
            }
        }
    }

    @Test
    fun nemotronStreamsCzechAndEnglishLiveAndAfterStop() = runBlocking<Unit> {
        // The production download is about 682 MB, so it never runs by default.
        assumeTrue("Nemotron download is opt-in", InstrumentationRegistry.getArguments().getString("nemotronModel") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        installedForTest(context, model)
        val fixtures = mapOf(
            "cs" to (pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256) to CZECH_REFERENCE),
            "en" to (pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256) to ENGLISH_REFERENCE),
        )
        withContext(Dispatchers.Default) {
            for ((spoken, fixture) in fixtures) for (hint in listOf(spoken, null)) {
                val (samples, reference) = fixture
                LocalRecognizer(context, model, hint).use { engine ->
                    var partials = 0
                    val live = engine.openStream().use { stream ->
                        for (offset in samples.indices step 1_600) {
                            val partial = stream.accept(samples.copyOfRange(offset, minOf(offset + 1_600, samples.size)))
                            if (partial.text.isNotBlank()) partials++
                        }
                        stream.finish()
                    }
                    val afterStop = engine.transcribe(samples)
                    val words = reference.wordsOnly().split(' ').size
                    val edits = wordEdits(reference.wordsOnly(), live.text.wordsOnly())
                    Log.i("SeliaSpeakQA", "nemotron public_fixture=$spoken hint=${hint ?: "auto"} partials=$partials " +
                        "word_edits=$edits/$words; live=${live.text}; after_stop=${afterStop.text}")
                    assertTrue("Native streaming returned no provisional text", partials > 0)
                    assertEquals("Live and after-Stop decoding must agree", live, afterStop)
                    // sherpa-onnx strips the auto-detected tag, so only a manual hint becomes the result language.
                    assertEquals(hint, live.language)
                    assertTrue("Native output should keep casing and punctuation",
                        live.text.first().isUpperCase() && live.text.any { it in ".,?!" })
                    assertTrue("Transcript drifted far from the fixture", edits * 2 <= words)
                    if (spoken == "cs") assertTrue("Czech output lost its diacritics", live.text.any { it in "áčďéěíňóřšťúůýž" })
                }
            }
        }
    }

    @Test
    fun parakeetV2DownloadsAndTranscribesEnglish() = runBlocking<Unit> {
        // The production download is about 661 MB, so it never runs by default.
        assumeTrue("Parakeet v2 download is opt-in", InstrumentationRegistry.getArguments().getString("parakeetV2Model") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId("parakeet-tdt-v2-int8"))
        installedForTest(context, model)
        val samples = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val result = withContext(Dispatchers.Default) { LocalRecognizer(context, model, "en").use { it.transcribe(samples) } }
        Log.i("SeliaSpeakQA", "parakeet_v2 public_fixture=en; text=${result.text}")
        assertEquals(ENGLISH_REFERENCE.wordsOnly(), result.text.wordsOnly())
        assertEquals("en", result.language)
    }

    private suspend fun installedForTest(context: Context, model: ModelSpec) {
        val repository = ModelRepository(context)
        if (!repository.isInstalled(model)) {
            val started = SystemClock.elapsedRealtime()
            repository.download(model) { _, _ -> }
            Log.i("SeliaSpeakQA", "${model.id} download_ms=${SystemClock.elapsedRealtime() - started}")
        }
        assertTrue("Install the catalog ${model.id} model before this native suite", repository.verify(model))
    }

    private fun transcribesCzechAndEnglishAutomatically(label: String, modelId: String, download: Boolean) = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(modelId))
        val repository = ModelRepository(context)
        if (download && !repository.isInstalled(model)) {
            val started = SystemClock.elapsedRealtime()
            repository.download(model) { _, _ -> }
            Log.i("SeliaSpeakQA", "$label download_ms=${SystemClock.elapsedRealtime() - started}")
        }
        val verifyStarted = SystemClock.elapsedRealtime()
        assertTrue("Install the catalog $label model before this native suite", repository.verify(model))
        val verifyMs = SystemClock.elapsedRealtime() - verifyStarted
        withContext(Dispatchers.Default) {
            val beforePss = Debug.getPss()
            val loadStarted = SystemClock.elapsedRealtime()
            LocalRecognizer(context, model, null).use { engine ->
                val loadMs = SystemClock.elapsedRealtime() - loadStarted
                val loadedPss = Debug.getPss()
                Log.i("SeliaSpeakQA", "$label verify_ms=$verifyMs load_ms=$loadMs base_pss_kib=$beforePss loaded_pss_kib=$loadedPss")
                val fixtures = listOf(
                    Triple(
                        "en", PARAKEET_ENGLISH_SHA256,
                        ENGLISH_REFERENCE,
                    ),
                    Triple(
                        "cs", PARAKEET_CZECH_SHA256,
                        CZECH_REFERENCE,
                    ),
                )
                for ((language, expectedSha, reference) in fixtures) {
                    val fixture = File(context.filesDir, "parakeet-$language.wav")
                    assertTrue("Copy the pinned public Parakeet fixture first; see QA.md", fixture.isFile)
                    val digest = MessageDigest.getInstance("SHA-256").digest(fixture.readBytes())
                        .joinToString("") { "%02x".format(it) }
                    assertEquals(expectedSha, digest)
                    val wave = WaveReader.readWave(fixture.path)
                    assertEquals(AudioCapture.SAMPLE_RATE, wave.sampleRate)
                    val decodeStarted = SystemClock.elapsedRealtime()
                    val result = engine.transcribe(wave.samples)
                    val decodeMs = SystemClock.elapsedRealtime() - decodeStarted
                    Log.i("SeliaSpeakQA", "$label public_fixture=$language decode_ms=$decodeMs audio_ms=${wave.samples.size * 1_000L / wave.sampleRate} pss_kib=${Debug.getPss()} word_edits=${wordEdits(reference.wordsOnly(), result.text.wordsOnly())}; text=${result.text}")
                    assertEquals(reference.wordsOnly(), result.text.wordsOnly())
                    assertEquals(null, result.language)
                }
            }
        }
    }
}

internal suspend fun verifyPinnedDictation(
    context: Context,
    recognition: DictationRecognition,
    config: SpeakConfig,
    language: String,
    modelId: String,
    microphoneLoopback: Boolean = false,
) {
    val (fixture, reference) = when (language) {
        "cs" -> pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256) to CZECH_REFERENCE
        "en" -> pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256) to ENGLISH_REFERENCE
        else -> error("No pinned dictation fixture for $language")
    }
    val audio = if (microphoneLoopback) {
        val playback = if (language == "cs") FloatArray(fixture.size) { fixture[it] * CZECH_LOOPBACK_GAIN } else fixture
        recordPublicFixture(context, playback)
    } else fixture
    val bounds = SpeechGate().speechRange(audio, AudioCapture.SAMPLE_RATE)
    val detector = if (config.routingEnabled) requireNotNull(ModelCatalog.byId(config.detectorModelId)) else null
    val repository = ModelRepository(context)
    val started = SystemClock.elapsedRealtime()
    var detectedLanguage: String? = null
    val finalized = DictationModelFiles(repository::acquireVerified).use { models ->
        recognition.finish(
            config, preview = null, overflow = false, samples = audio, bounds = bounds,
            verifyModel = models::verify,
            detectLanguage = { speech ->
                val selected = checkNotNull(detector) { "Manual dictation must not invoke a detector" }
                models.verify(selected)
                SpeechLanguageDetector(context, selected).use { it.detect(speech) }.also { detectedLanguage = it }
            },
            retireLiveCleanup = { error("This fixture has no text cleanup") },
        )
    }
    val expected = reference.wordsOnly()
    val actual = checkNotNull(finalized.result).text.wordsOnly()
    val edits = wordEdits(expected, actual)
    val mode = if (config.routingEnabled) "routed_fixture" else "manual_fixture"
    Log.i("SeliaSpeakQA", "$mode detector=${detector?.id} language=$language detected=$detectedLanguage " +
        "route=${finalized.choice.language} model=${finalized.choice.model.id} " +
        "microphone=$microphoneLoopback word_edits=$edits stop_ms=${SystemClock.elapsedRealtime() - started}")
    assertEquals("Selected model for $language", modelId, finalized.choice.model.id)
    assertEquals("Selected language for $language (detected $detectedLanguage)",
        if (config.routingEnabled) language else config.language, finalized.choice.language)
    if (microphoneLoopback) {
        assertTrue("The microphone route must transcribe the public phrase (word edits: $edits)", edits <= 2)
    } else if (language == "cs" && modelId == ModelCatalog.ORUKEET_MODEL_ID) {
        // The full Czech clip has a separate exact-match test. This path trims silence.
        assertTrue("Orukeet changed more than one word in the trimmed Czech clip", edits <= 1)
    } else {
        assertEquals(expected, actual)
    }
}

internal fun String.wordsOnly(): String = lowercase().replace(Regex("[^\\p{L}\\p{M}\\p{N}]+"), " ").trim()

internal fun wordEdits(reference: String, transcript: String): Int {
    val actual = transcript.split(' ').filter(String::isNotEmpty)
    var previous = IntArray(actual.size + 1) { it }
    for ((index, word) in reference.split(' ').withIndex()) {
        val row = IntArray(actual.size + 1)
        row[0] = index + 1
        for (column in actual.indices) {
            val substitution = if (word == actual[column]) 0 else 1
            row[column + 1] = minOf(previous[column + 1] + 1, row[column] + 1, previous[column] + substitution)
        }
        previous = row
    }
    return previous.last()
}

@RunWith(AndroidJUnit4::class)
class AcousticLoopbackInstrumentedTest {
    @Test
    fun comparesOrukeetAfterLongQuietHold() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("orukeetQuietHold") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        assertTrue("Install Orukeet first", ModelRepository(context).verify(model))
        val rate = AudioCapture.SAMPLE_RATE
        val fixture = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val holdAfterPlayback = arguments.getString("orukeetQuietHoldAfterPlayback") == "true"
        val publicNoise = arguments.getString("orukeetQuietHoldNoiseCorpus") == "true"
        val holdSeconds = arguments.getString("orukeetQuietHoldSeconds", "12").toInt()
        require(holdSeconds in 12..30)
        val recorded = if (publicNoise) null else ActivityScenario.launch(MainActivity::class.java).use {
            if (holdAfterPlayback) recordPublicFixture(context, fixture, quietHoldMs = holdSeconds * 1_000L)
            else recordPublicFixture(context, fixture + FloatArray(holdSeconds * rate))
        }
        if (recorded != null) {
            assertTrue("Microphone capture ended before the quiet hold", recorded.size >= fixture.size + holdSeconds * rate)
        }

        // Exercise activity-based splitting and recovery with a repeatable, nonverbal suffix.
        val random = kotlin.random.Random(42)
        var lowBand = 0f
        val noise = FloatArray(2 * rate) {
            lowBand += 0.1f * (0.12f * (2f * random.nextFloat() - 1f) - lowBand)
            lowBand
        }
        val digitalTail = if (holdSeconds == 12) FloatArray(10 * rate) + noise
            else FloatArray(holdSeconds * rate) { noise[it % noise.size] }
        val digital = fixture + digitalTail
        val reference = ENGLISH_REFERENCE.wordsOnly()
        val gate = SpeechGate()
        if (holdSeconds > 12 && !publicNoise) {
            val lateWord = fixture.copyOfRange(fixture.size - 7 * rate / 8, fixture.size)
            for (index in lateWord.indices) lateWord[index] /= 16f
            assertTrue("Retry must keep a short, attenuated spoken ending",
                supportsSpeechRetry(context.assets, lateWord, lateWord.indices) {})
            assertFalse("Continuous nonverbal noise should not request a second decode",
                supportsSpeechRetry(context.assets, digitalTail, digitalTail.indices) {})
        }
        LocalRecognizer(context, model, null).use { recognizer ->
            suspend fun compare(label: String, pcm: FloatArray, publicAudio: Boolean) {
                val bounds = gate.speechRange(pcm, rate)
                val speech = bounds.trim(pcm)
                Log.i("SeliaSpeakQA", "orukeet_quiet_hold case=$label samples=${pcm.size} " +
                    "trim_start=${bounds.audio.first} trim_end_exclusive=${bounds.audio.last + 1}")

                var trimmedDefault = ""
                for ((inputKind, input) in listOf("trimmed" to speech, "full" to pcm)) {
                    val splitRanges = orukeetRanges(input).toList()
                    val unsplitRanges = parakeetRanges(input).toList()
                    var defaultWords = ""
                    for (mode in listOf("default", "recovery_off", "split_off")) {
                        val started = SystemClock.elapsedRealtime()
                        val words = when (mode) {
                            "default" -> recognizer.transcribe(input)
                            "recovery_off" -> recognizer.transcribe(input,
                                splitOrukeetAtPauses = true, recoverOrukeetOmissions = false)
                            else -> recognizer.transcribe(input,
                                splitOrukeetAtPauses = false, recoverOrukeetOmissions = false)
                        }.text.wordsOnly()
                        val decodeMs = SystemClock.elapsedRealtime() - started
                        if (publicAudio) assertEquals("$label $inputKind $mode changed the reference words", reference, words)
                        if (mode == "default") defaultWords = words
                        if (inputKind == "trimmed" && mode == "default") trimmedDefault = words
                        val ranges = if (mode == "split_off") unsplitRanges else splitRanges
                        val segmentSizes = ranges.joinToString(",") { (it.last - it.first + 1).toString() }
                        val publicTranscript = if (publicAudio) " transcript=$words" else ""
                        Log.i("SeliaSpeakQA", "orukeet_quiet_hold case=$label input=$inputKind mode=$mode " +
                            "primary_segments=${ranges.size} primary_segment_samples=$segmentSizes " +
                            "decode_ms=$decodeMs words=${words.split(' ').count(String::isNotEmpty)} " +
                            "edits=${wordEdits(reference, words)} same_as_default=${words == defaultWords} " +
                            "same_as_trimmed_default=${words == trimmedDefault}$publicTranscript")
                        assertTrue("$label $inputKind $mode returned no words", words.isNotEmpty())
                        if (inputKind == "trimmed" && mode == "default") {
                            assertTrue("$label ordinary trim did not retain recognizable fixture speech",
                                "country can do for you" in words || "do for your country" in words)
                        }
                    }
                }
            }

            if (recorded != null) {
                compare("digital_noise", digital, publicAudio = true)
                compare(if (holdAfterPlayback) "microphone_after_playback" else "microphone", recorded, publicAudio = false)
            } else {
                val noiseFixtures = mapOf(
                    "1-100210-A-36.wav" to "351f7fa9ee5cb3c3ccccb76eea86d0b314f49e0b921244b566040e30c448776f",
                    "1-137-A-32.wav" to "d70c849afc4eb9d9ec316bf6e43a40233e810b3b928a51ab45bfefb746c277e2",
                    "1-17367-A-10.wav" to "a8a44b69235172c45443596bb2e651558825836d392bc14da860097b77054f38",
                    "1-21896-A-35.wav" to "48a5147219c18ac3ff41231c2e86bc3864883f3d54a50284882ee79c010b7d3b",
                    "1-21934-A-38.wav" to "56707e4e1ef7a4894a91808cd4ed352d27fb2de1fc146aadcda4299d49446c6e",
                )
                for ((name, sha256) in noiseFixtures) {
                    val tail = pinnedFixture(context, "orukeet-tail-noise/$name", sha256)
                    val peak = tail.maxOf { kotlin.math.abs(it) }
                    assertTrue("The noise fixture must be audible", peak > 0f)
                    val gain = 0.20f / peak
                    for (index in tail.indices) tail[index] *= gain
                    compare(name, fixture + FloatArray(10 * rate) + tail, publicAudio = true)
                }
            }
        }
    }

    @Test
    fun measuresQuietSpeechThroughTheHardwareMicrophone() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("quietAcoustic") == "true")
        val probeSpeechAdmission = arguments.getString("quietAcousticAdmissionProbe") == "true"
        val probeQuietPreview = arguments.getString("quietAcousticLivePrefix") == "true"
        val levels = arguments.getString("quietPlaybackDb", "0,-12,-24,-36").split(',').map(String::toInt)
        require(levels.size in 1..6 && 0 in levels && levels.all { it in -60..0 } && levels.distinct().size == levels.size)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val media = context.getSystemService(AudioManager::class.java)
        val volume = media.getStreamVolume(AudioManager.STREAM_MUSIC)
        check(volume > 0 && !media.isStreamMute(AudioManager.STREAM_MUSIC)) { "Set audible media volume" }
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        check(listOf(orukeet, zipformer, detector).all(repository::isInstalled))
        val routes = mapOf("cs" to orukeet.id, "en" to zipformer.id)
        val config = SpeakConfig(
            activeModelId = orukeet.id, routingEnabled = true, detectorModelId = detector.id, routes = routes,
        )
        val gate = SpeechGate()
        val recognition = DictationRecognition(context)
        val rate = AudioCapture.SAMPLE_RATE
        val fixtures = mapOf(
            "en" to (pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256) to ENGLISH_REFERENCE.wordsOnly()),
            "cs" to (pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256) to CZECH_REFERENCE.wordsOnly()),
        )
        fun reportSpeechAdmission(name: String, pcm: FloatArray, bounds: SpeechGate.Bounds?) {
            if (!probeSpeechAdmission || bounds == null) return
            val started = SystemClock.elapsedRealtime()
            val supported = supportsSpeechRetry(context.assets, pcm, bounds.audio, checkpoint = coroutineContext::ensureActive)
            Log.i("SeliaQuietAcoustic", "admission input=$name speech_supported=$supported " +
                "speech_ms=${bounds.audio.count() * 1_000L / rate} ms=${SystemClock.elapsedRealtime() - started}")
        }
        if (probeSpeechAdmission) {
            for ((language, fixture) in fixtures) {
                val gain = if (language == "cs") CZECH_LOOPBACK_GAIN else 1f
                val samples = FloatArray(fixture.first.size) { fixture.first[it] * gain }
                reportSpeechAdmission("${language}_digital", samples, gate.speechRange(samples, rate))
            }
        }
        suspend fun reportQuietPrefix(input: String, pcm: FloatArray, chunks: List<Int>) {
            if (!probeQuietPreview) return
            check(chunks.sum() == pcm.size) { "Replay must contain every microphone sample" }
            val remaining = chunks.iterator()
            var received = 0
            var checks = 0
            val prefix = try {
                gate.readRoutedPrefix(rate, recoverQuietPrefix = { samples ->
                    checks++
                    findConfirmedQuietSpeech(context, samples)?.also { samples.amplifyQuietAudio() }
                }) {
                    if (!remaining.hasNext()) null else {
                        val first = received
                        received += remaining.next()
                        pcm.copyOfRange(first, received)
                    }
                }
            } catch (error: IllegalArgumentException) {
                if (error.message != "No speech detected") throw error
                null
            }
            val language = prefix?.takeIf { it.quiet }?.let {
                checkNotNull(repository.acquireVerified(detector)).use { _ ->
                    SpeechLanguageDetector(context, detector).use { engine -> engine.detect(it.languageAudio()) }
                }
            }
            Log.i("SeliaQuietAcoustic", "live_prefix input=$input checks=$checks kind=" +
                "${if (prefix == null) "none" else if (prefix.quiet) "quiet" else "ordinary"} " +
                "received=$received captured=${pcm.size} language=$language route=${routes[language]}")
        }
        var audibleEnglish = false
        suspend fun recognize(pcm: FloatArray, bounds: SpeechGate.Bounds, config: SpeakConfig): SessionRecognition? =
            DictationModelFiles(repository::acquireVerified).use { models ->
                try {
                    recognition.finish(
                        config, preview = null, overflow = false, samples = pcm, bounds = bounds,
                        verifyModel = models::verify,
                        detectLanguage = { audio ->
                            models.verify(detector)
                            SpeechLanguageDetector(context, detector).use { it.detect(audio) }
                        },
                        retireLiveCleanup = { error("Text cleanup is disabled for this test") },
                    )
                } catch (_: MissingLanguageRouteException) {
                    null
                }
            }
        ActivityScenario.launch(MainActivity::class.java).use {
            val silence = FloatArray(4 * rate)
            val clicks = silence.copyOf().apply {
                for (position in rate / 2 until size step rate) {
                    for (offset in 0 until rate / 50) {
                        this[position + offset] = (0.1 * sin(2.0 * Math.PI * 1_100 * offset / rate)).toFloat()
                    }
                }
            }
            var silencePeak = 0.0
            for ((name, control) in listOf("silence" to silence, "clicks" to clicks)) {
                val chunks = mutableListOf<Int>()
                val pcm = recordPublicFixture(context, control, onChunk = if (probeQuietPreview) ({ chunks.add(it) }) else null)
                val ordinary = gate.findSpeechRange(pcm, rate)
                reportQuietPrefix(name, pcm, chunks)
                reportSpeechAdmission(name, pcm, ordinary)
                var peak = 0.0
                var peakDc = 0.0
                for (start in pcm.indices step rate / 50) {
                    val end = minOf(start + rate / 50, pcm.size)
                    val sum = (start until end).sumOf { pcm[it].toDouble() }
                    val mean = sum / (end - start)
                    val power = (start until end).sumOf { (pcm[it] * pcm[it]).toDouble() } / (end - start)
                    peak = maxOf(peak, kotlin.math.sqrt(power))
                    peakDc = maxOf(peakDc, kotlin.math.abs(mean))
                }
                if (name == "silence") silencePeak = peak
                val boosted = pcm.copyOf()
                val confirmed = recoverQuietSpeech(context, boosted)
                val recovered = ordinary == null && confirmed != null
                val direct = config.copy(routingEnabled = false)
                val observation = if (ordinary != null) recognize(pcm, ordinary, direct)
                    else confirmed?.let { recognize(boosted, it, direct) }
                val words = observation?.result?.text?.wordsOnly()?.split(' ')?.count(String::isNotBlank) ?: 0
                Log.i("SeliaQuietAcoustic", "volume=$volume control=$name gate=${ordinary != null} recovered=$recovered " +
                    "vad_confirmed=${confirmed != null} peak_20ms=$peak dc_20ms=$peakDc " +
                    "peak_over_silence=${peak / maxOf(silencePeak, 1e-6)} first=${ordinary?.audio?.first} " +
                    "last=${ordinary?.audio?.last} orukeet_words=$words")
            }
            for (level in levels) {
                for ((language, fixture) in fixtures) {
                    val (source, reference) = fixture
                    val gain = 10.0.pow(level / 20.0).toFloat() * if (language == "cs") CZECH_LOOPBACK_GAIN else 1f
                    val playback = FloatArray(source.size) { (source[it] * gain).coerceIn(-1f, 1f) }
                    val chunks = mutableListOf<Int>()
                    val pcm = recordPublicFixture(context, playback, onChunk = if (probeQuietPreview) ({ chunks.add(it) }) else null)
                    val rms = kotlin.math.sqrt(pcm.sumOf { (it * it).toDouble() } / pcm.size)
                    val ordinary = gate.findSpeechRange(pcm, rate)
                    reportQuietPrefix("${language}_$level", pcm, chunks)
                    reportSpeechAdmission("${language}_mic_$level", pcm, ordinary)
                    val started = SystemClock.elapsedRealtime()
                    val bounds = ordinary ?: recoverQuietSpeech(context, pcm)
                    val gateMs = SystemClock.elapsedRealtime() - started
                    val result = bounds?.let { recognize(pcm, it, config) }
                    val edits = result?.result?.text?.wordsOnly()?.let { wordEdits(reference, it) }
                    Log.i("SeliaQuietAcoustic", "volume=$volume language=$language relative_db=$level gain=$gain rms=$rms " +
                        "gate=${ordinary != null} recovered=${ordinary == null && bounds != null} gate_ms=$gateMs " +
                        "route=${result?.choice?.language} selected=${result?.choice?.model?.id} edits=$edits words=${reference.split(' ').size} " +
                        "processing_ms=${SystemClock.elapsedRealtime() - started}")
                    if (language == "en" && level == 0) {
                        audibleEnglish = result?.choice?.language == "en" && edits != null && edits <= 8
                    }
                }
            }
        }
        assertTrue("The audible English control must route and transcribe", audibleEnglish)
    }

    @Test
    fun comparesNemotronHandoffWithTheSameCzechAudioAlone() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("nemotronHandoffAudit") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val model = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        val playback = routeHandoffFixture(context)
        val unboosted = routeHandoffFixture(context, czechGain = 1f)
        val recordings = ActivityScenario.launch(MainActivity::class.java).use {
            List(2) { recordPublicFixture(context, playback) }
        }
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val reference = CZECH_REFERENCE.wordsOnly()
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, "cs").use { recognizer ->
                for ((index, pcm) in (listOf(playback) + recordings).withIndex()) {
                    val full = gate.speechRange(pcm, rate).audio
                    // Playback inserts another 500 ms of silence before the fixture. Both cuts are in its pause.
                    val cut = if (index == 0) rate * 7 / 2 else rate * 4
                    check(cut in full && gate.speechRange(pcm.copyOf(cut), rate).audio.last < cut - rate / 5)
                    val suffix = cut..full.last
                    suspend fun report(mode: String, input: FloatArray, span: IntRange) {
                        val started = SystemClock.elapsedRealtime()
                        val result = recognizer.transcribe(input, splitOrukeetAtPauses = true, span = span)
                        val elapsed = SystemClock.elapsedRealtime() - started
                        val words = result.text.wordsOnly()
                        val tokens = words.split(' ')
                        val edits = tokens.indices.minOf { wordEdits(reference, tokens.drop(it).joinToString(" ")) }
                        Log.i("SeliaSpeakQA", "nemotron_handoff input=$index mode=$mode first=${span.first} " +
                            "last=${span.last} words=${tokens.count { it.isNotEmpty() }} czech_suffix_edits=$edits " +
                            "opening=${" kácení bylo " in " $words "} ending=${" $words ".endsWith(" rozhodnutí soudu ")} " +
                            "decode_ms=$elapsed")
                    }
                    report("joined", pcm, full)
                    report("czech_suffix", pcm, suffix)
                    // Match the sample bounds so the decode differs only in level.
                    val quieter = if (index == 0) unboosted else FloatArray(pcm.size) { pcm[it] / CZECH_LOOPBACK_GAIN }
                    report("czech_suffix_minus_10db", quieter, suffix)
                }
            }
        }
    }

    @Test
    fun comparesOrukeetHandoffOpeningOnTheSameMicrophoneSamples() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("orukeetHandoffOpening") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val playback = routeHandoffFixture(context)
        val recordings = ActivityScenario.launch(MainActivity::class.java).use {
            List(3) { recordPublicFixture(context, playback) }
        }
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val english = "after early nightfall"
        val czech = CZECH_REFERENCE.wordsOnly()
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for ((index, pcm) in (listOf(playback) + recordings).withIndex()) {
                    val gated = gate.speechRange(pcm, rate).audio
                    val twiceGain = FloatArray(pcm.size) { (pcm[it] * 2).coerceIn(-1f, 1f) }
                    val inputs = listOf(
                        Triple("usual", pcm, gated),
                        Triple("keep_leading", pcm, 0..gated.last),
                        Triple("double_gain", twiceGain, gated),
                    )
                    for ((arm, input, span) in inputs) {
                        val words = recognizer.transcribe(input, splitOrukeetAtPauses = true, span = span).text.wordsOnly()
                        val opening = words.startsWith("$english ")
                        val tokens = words.split(' ')
                        val czechEdits = tokens.indices.minOf { wordEdits(czech, tokens.drop(it).joinToString(" ")) }
                        Log.i("SeliaSpeakQA", "orukeet_handoff_opening input=$index arm=$arm " +
                            "start=${span.first} end=${span.last} english_opening=$opening " +
                            "english_prefix_edits=${wordEdits(english, tokens.take(3).joinToString(" "))} " +
                            "czech_suffix_edits=$czechEdits")
                    }
                }
            }
        }
    }

    @Test
    fun compareCzechPlaybackBeforeAndAfterSpeechGate() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("czechCaptureAudit") == "true")
        val relativeDb = arguments.getString("czechRelativePlaybackDb", "0").toIntOrNull()
        require(relativeDb != null && relativeDb in -36..0) {
            "czechRelativePlaybackDb must be an integer from -36 to 0"
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val tailAudit = arguments.getString("czechTailAudit") == "true"
        val paddingAudit = arguments.getString("czechTailPaddingAudit") == "true"
        val fastConformerMode = arguments.getString("czechFastConformerGainAudit")
        val fastConformerGainAudit = fastConformerMode == "true" || fastConformerMode == "recorded"
        require(!paddingAudit || tailAudit) { "czechTailPaddingAudit requires czechTailAudit" }
        require(!fastConformerGainAudit || !tailAudit && relativeDb == 0)
        val ids = when {
            fastConformerGainAudit -> listOf(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
            tailAudit -> listOf(ModelCatalog.ORUKEET_MODEL_ID)
            else -> listOf(ModelCatalog.ORUKEET_MODEL_ID, "nemotron-3-5-streaming-560ms-int8")
        }
        val models = ids.map { requireNotNull(ModelCatalog.byId(it)) }
        check(models.all(repository::isInstalled)) { "Install the models selected for this capture audit first" }
        val audio = context.getSystemService(AudioManager::class.java)
        check(!audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0) {
            "The public fixture requires audible speaker playback"
        }
        val rate = AudioCapture.SAMPLE_RATE
        val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        if (fastConformerMode == "recorded") {
            compareFastConformerGainOnRecordedPcm(context, models.single(), source)
            return@runBlocking
        }
        val gain = CZECH_LOOPBACK_GAIN * 10.0.pow(relativeDb / 20.0).toFloat()
        val playback = FloatArray(source.size) { (source[it] * gain).coerceIn(-1f, 1f) }
        Log.i("SeliaSpeakQA", "czech_playback relative_db=$relativeDb gain=$gain")
        val stimuli = if (fastConformerGainAudit) {
            listOf("mic_raw_1" to source, "mic_boost_1" to playback, "mic_boost_2" to playback, "mic_raw_2" to source)
        } else List(4) { round -> "mic_${round + 1}" to playback }
        val recordings = ActivityScenario.launch(MainActivity::class.java).use {
            stimuli.map { (id, clip) -> id to recordPublicFixture(context, clip) }
        }
        val gate = SpeechGate()
        val reference = CZECH_REFERENCE.wordsOnly()
        val inputs = listOf("file" to source, "playback" to playback) + recordings
        val gates = inputs.associate { (id, pcm) ->
            val bounds = try {
                gate.speechRange(pcm, rate)
            } catch (_: IllegalArgumentException) {
                null
            }
            val rms = kotlin.math.sqrt(pcm.sumOf { (it * it).toDouble() } / pcm.size)
            val clipped = pcm.count { kotlin.math.abs(it) >= 0.999f }
            Log.i("SeliaSpeakQA", "czech_capture id=$id samples=${pcm.size} rms=$rms clipped=$clipped " +
                "gate_start=${bounds?.audio?.first} gate_size=${bounds?.audio?.count()} gate_end=${bounds?.audio?.last} " +
                "tail_removed_samples=${bounds?.let { pcm.lastIndex - it.audio.last }}")
            id to bounds
        }
        for (model in models) {
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, "cs".takeIf { model.manualLanguage }).use { recognizer ->
                    for ((id, pcm) in inputs) {
                        suspend fun report(mode: String, input: FloatArray, split: Boolean = true) {
                            val started = SystemClock.elapsedRealtime()
                            val result = recognizer.transcribe(input, splitOrukeetAtPauses = split).text.wordsOnly()
                            val edits = wordEdits(reference, result)
                            Log.i("SeliaSpeakQA", "czech_decode id=$id model=${model.id} mode=$mode " +
                                "edits=$edits empty=${result.isEmpty()} " +
                                "last_word_matches=${result.substringAfterLast(' ') == reference.substringAfterLast(' ')} " +
                                "decode_ms=${SystemClock.elapsedRealtime() - started}")
                            if (id == "file" && mode == "full" && model.id == ModelCatalog.ORUKEET_MODEL_ID) {
                                assertTrue("The pinned Czech control must decode", edits <= 1)
                            }
                        }
                        report("full", pcm)
                        gates.getValue(id)?.let { bounds ->
                            val speech = bounds.trim(pcm)
                            report("gated", speech)
                            if (model.id == ModelCatalog.ORUKEET_MODEL_ID) report("gated_unsplit", speech, split = false)
                            if (tailAudit && bounds.audio.last < pcm.lastIndex) {
                                val extended = pcm.copyOfRange(bounds.audio.first, pcm.size)
                                report("gated_keep_tail", extended)
                                if (paddingAudit) {
                                    val zeros = speech.copyOf(extended.size)
                                    report("gated_zero_pad_matched", zeros)
                                    report("gated_keep_tail_unsplit", extended, split = false)
                                    report("gated_zero_pad_matched_unsplit", zeros, split = false)
                                }
                            }
                            if (paddingAudit) {
                                // Keep the same microphone samples and vary only the decoder's right context.
                                for (milliseconds in listOf(80, 240, 480)) {
                                    report("gated_zero_pad_$milliseconds", speech.copyOf(speech.size + rate * milliseconds / 1_000))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun compareFastConformerGainOnRecordedPcm(context: Context, model: ModelSpec, control: FloatArray) {
        fun rms(samples: FloatArray) = kotlin.math.sqrt(samples.sumOf { (it * it).toDouble() } / samples.size).toFloat()
        fun plusTenDb(samples: FloatArray): FloatArray {
            val gain = minOf(CZECH_LOOPBACK_GAIN, 1f / samples.maxOf { kotlin.math.abs(it) })
            return FloatArray(samples.size) { samples[it] * gain }
        }

        val controlRms = rms(control)
        val clips = listOf(BenchmarkCase("cs", "control", CZECH_REFERENCE.wordsOnly().split(' '), control)) +
            loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing")).filter { it.language == "cs" }.map { clip ->
                val gain = minOf(controlRms / rms(clip.samples), 1f / clip.samples.maxOf { kotlin.math.abs(it) })
                clip.copy(samples = FloatArray(clip.samples.size) { clip.samples[it] * gain })
            }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            checkNotNull(ModelRepository(context).acquireVerified(model)).use {
                LocalRecognizer(context, model, "cs").use { recognizer ->
                    val gate = SpeechGate()
                    for ((index, clip) in clips.withIndex()) {
                        val stronger = plusTenDb(clip.samples)
                        val sources = listOf("weak_mic" to clip.samples, "strong_mic" to stronger)
                        val recordings = (if (index % 2 == 0) sources else sources.reversed()).map { (source, stimulus) ->
                            source to recordPublicFixture(context, stimulus)
                        }
                        for ((source, pcm) in listOf("digital" to publicFixturePcm16(clip.samples).normalizedPcm16()) + recordings) {
                            val span = gate.findCapturedSpeechRange(pcm)
                            val reference = clip.reference.joinToString(" ")
                            val variants = listOf(
                                "original" to pcm,
                                "plus_10_db" to plusTenDb(pcm),
                                "quiet_recovery_gain" to pcm.copyOf().apply { amplifyQuietAudio() },
                            )
                            for ((mode, samples) in variants) {
                                val cpu = Process.getElapsedCpuTime()
                                val result = recognizer.transcribe(samples).text.wordsOnly()
                                Log.i("SeliaSpeakQA", "fastconformer_gain case=${clip.name} source=$source mode=$mode " +
                                    "rms=${rms(samples)} samples=${samples.size} ordinary=${span?.ordinaryOnset == true} " +
                                    "reference_words=${clip.reference.size} edits=${wordEdits(reference, result)} " +
                                    "first_match=${result.substringBefore(' ') == clip.reference.first()} " +
                                    "last_match=${result.substringAfterLast(' ') == clip.reference.last()} " +
                                    "decode_cpu_ms=${Process.getElapsedCpuTime() - cpu}")
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun compareMicrophoneSourcesOnTheSameSpeakerFixtures() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("compareMicrophoneSources") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rate = AudioCapture.SAMPLE_RATE
        val audio = context.getSystemService(AudioManager::class.java)
        val unprocessed = audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
        val optional = if (unprocessed == "true") MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.MIC
        val baseline = MediaRecorder.AudioSource.VOICE_RECOGNITION
        val baselineOnly = arguments.getString("microphoneBaselineOnly") == "true"
        val sources = if (baselineOnly) listOf(baseline, baseline) else listOf(baseline, optional, optional, baseline)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        Log.i("SeliaSpeakQA", "audio_source_support unprocessed=$unprocessed baseline=$baseline comparator=$optional " +
            "baseline_only=$baselineOnly media_volume=$volume")
        val cz = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
            for (index in indices) this[index] *= CZECH_LOOPBACK_GAIN
        }
        val en = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val fixtures = listOf("cs" to cz, "mixed" to (en + FloatArray(rate * 13 / 10) + cz))
        data class Recording(val source: Int, val fixture: String, val round: Int, val pcm: FloatArray, val cpuMs: Long)
        val recordings = ActivityScenario.launch(MainActivity::class.java).use {
            buildList {
                for ((round, source) in sources.withIndex()) {
                    for ((name, clip) in fixtures) {
                        val cpu = Process.getElapsedCpuTime()
                        val pcm = recordPublicFixture(context, clip, source)
                        add(Recording(source, name, round, pcm, Process.getElapsedCpuTime() - cpu))
                    }
                }
            }
        }
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val repository = ModelRepository(context)
        val gate = SpeechGate()
        val czechWords = CZECH_REFERENCE.wordsOnly().split(' ').toSet()
        checkNotNull(repository.acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                for (recording in recordings) {
                    val speech = gate.trim(recording.pcm, rate)
                    val started = SystemClock.elapsedRealtime()
                    val words = recognizer.transcribe(speech).text.wordsOnly()
                    val decodeMs = SystemClock.elapsedRealtime() - started
                    val reference = if (recording.fixture == "cs") CZECH_REFERENCE else "$ENGLISH_REFERENCE $CZECH_REFERENCE"
                    val hits = words.split(' ').toSet().intersect(czechWords).size
                    val clipped = recording.pcm.count { kotlin.math.abs(it) >= 0.999f }
                    val rms = kotlin.math.sqrt(recording.pcm.sumOf { (it * it).toDouble() } / recording.pcm.size)
                    Log.i("SeliaSpeakQA", "audio_source_case fixture=${recording.fixture} source=${recording.source} " +
                        "round=${recording.round} clips=$clipped rms=$rms capture_ms=${recording.pcm.size * 1_000L / rate} " +
                        "segments=${orukeetRanges(speech).count()} czech_hits=$hits edits=${wordEdits(reference.wordsOnly(), words)} " +
                        "exact_czech_end=${words.endsWith("rozhodnutí soudu")} capture_cpu_ms=${recording.cpuMs} decode_ms=$decodeMs")
                }
            }
        }
    }

    @Test
    fun microphoneRecordingSwitchesLocalRoutesAndUsesOptInFallback() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("acousticRouting") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val detector = selectedTestDetector()
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val repository = ModelRepository(context)
        check(listOf(detector, orukeet, zipformer).all(repository::isInstalled)) {
            "Install the language detector, Orukeet and Zipformer before running this test"
        }
        val config = SpeakConfig(
            activeModelId = orukeet.id, detectorModelId = detector.id, routingEnabled = true,
            routes = mapOf("cs" to orukeet.id, "en" to zipformer.id),
        )
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
            // Compensate for the lower source level in the speaker loopback.
            for (index in indices) this[index] *= CZECH_LOOPBACK_GAIN
        }
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val recognition = DictationRecognition(context)
        suspend fun finish(settings: SpeakConfig, audio: FloatArray, expectedLanguage: String): SessionRecognition {
            val bounds = gate.speechRange(audio, rate)
            return DictationModelFiles(repository::acquireVerified).use { models ->
                recognition.finish(
                    settings, preview = null, overflow = false, samples = audio, bounds = bounds,
                    verifyModel = models::verify,
                    detectLanguage = { samples ->
                        models.verify(detector)
                        SpeechLanguageDetector(context, detector).use { it.detect(samples) }.also {
                            assertEquals("Microphone fixture language", expectedLanguage, it)
                        }
                    },
                    retireLiveCleanup = { error("This fixture has no text cleanup") },
                )
            }
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            for (language in listOf("en", "cs", "en")) {
                val isCzech = language == "cs"
                val captured = recordPublicFixture(context, if (isCzech) czech else english)
                val stopped = SystemClock.elapsedRealtime()
                val result = finish(config, captured, language)
                val elapsed = SystemClock.elapsedRealtime() - stopped
                val expected = if (isCzech) orukeet else zipformer
                assertEquals(RecognitionChoice(expected, language), result.choice)
                val reference = if (isCzech) CZECH_REFERENCE else ENGLISH_REFERENCE
                val edits = wordEdits(reference.wordsOnly(), checkNotNull(result.result).text.wordsOnly())
                Log.i("SeliaSpeakQA", "acoustic_route language=$language model=${expected.id} " +
                    "capture_ms=${captured.size * 1_000L / rate} word_edits=$edits stop_ms=$elapsed")
                assertTrue("Microphone route must transcribe the public phrase", edits <= 2)
                if (isCzech) {
                    val missingRoute = config.copy(routes = config.routes - "cs")
                    assertTrue(runCatching { finish(missingRoute, captured, language) }.exceptionOrNull() is MissingLanguageRouteException)
                    val fallback = finish(missingRoute.copy(routingAutomaticFallback = true), captured, language)
                    assertEquals(RecognitionChoice(orukeet, null), fallback.choice)
                    assertEquals(result.result, fallback.result)
                    Log.i("SeliaSpeakQA", "acoustic_route fallback_model=${orukeet.id} same_result=true")
                }
            }
        }
    }

    @Test
    fun compareTinyAndBaseOnTheSameCapturedAudio() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("compareDetectors") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val tiny = requireNotNull(ModelCatalog.byId("whisper-tiny-lid"))
        val base = requireNotNull(ModelCatalog.byId("whisper-base-lid"))
        check(listOf(tiny, base).all(repository::isInstalled)) { "Install both catalog language detectors before measuring" }
        val clips = mapOf(
            "cs" to pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256),
            "en" to pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256),
        )
        val captured = ActivityScenario.launch(MainActivity::class.java).use {
            clips.mapValues { (language, samples) ->
                val playback = if (language == "cs") FloatArray(samples.size) { samples[it] * CZECH_LOOPBACK_GAIN } else samples
                SpeechGate().trim(recordPublicFixture(context, playback), AudioCapture.SAMPLE_RATE)
            }
        }
        for (model in listOf(tiny, base)) {
            assertTrue(repository.verify(model))
            val started = SystemClock.elapsedRealtime()
            SpeechLanguageDetector(context, model).use { engine ->
                val loaded = SystemClock.elapsedRealtime() - started
                for ((language, samples) in clips) {
                    val digital = engine.detect(SpeechGate().trim(samples, AudioCapture.SAMPLE_RATE))
                    val heard = engine.detect(captured.getValue(language))
                    Log.i("SeliaSpeakQA", "detector_comparison model=${model.id} expected=$language digital=$digital microphone=$heard load_ms=$loaded")
                }
            }
        }
    }

    @Test
    fun comparesRoutingWindowsOnPairedMicrophoneAudio() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pairedRoutingWindows") == "true")
        val comparePause = InstrumentationRegistry.getArguments().getString("pauseRoutingProbe") == "true"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detectors = listOf(ModelCatalog.VOXLINGUA_MODEL_ID, "whisper-base-lid")
            .map { requireNotNull(ModelCatalog.byId(it)) }
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        check((detectors + orukeet).all(repository::isInstalled)) { "Install both detectors and Orukeet" }
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
            for (index in indices) this[index] *= CZECH_LOOPBACK_GAIN
        }
        data class Input(val id: String, val language: String, val pcm: FloatArray, val chunks: List<Int>)
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            buildList {
                for ((language, playback) in listOf("en" to english, "cs" to czech)) {
                    val digital = FloatArray(rate / 2) + playback + FloatArray(rate / 2)
                    val chunks = digital.indices.step(4_096).map { minOf(4_096, digital.size - it) }
                    add(Input("${language}_digital", language, digital, chunks))
                    repeat(if (comparePause && language == "cs") 6 else 3) { round ->
                        val hold = if (round >= 3) 2_600L else 0L
                        val chunks = mutableListOf<Int>()
                        val pcm = recordPublicFixture(context, playback, quietHoldMs = hold, onChunk = { chunks.add(it) })
                        check(chunks.sum() == pcm.size) { "Playback capture must retain every routed chunk" }
                        val id = if (hold == 0L) "${language}_mic_${round + 1}" else "${language}_mic_hold_${round - 2}"
                        add(Input(id, language, pcm, chunks))
                    }
                }
            }
        }
        data class Windows(
            val input: Input,
            val prefix: FloatArray?,
            val extended: FloatArray?,
            val bounds: SpeechGate.Bounds?,
            val pause: CapturedSpeech?,
        )
        val windows = inputs.map { input ->
            var consumed = 0
            val chunks = input.chunks.iterator()
            val prefix = try {
                gate.readRoutedPrefix(rate) {
                    if (!chunks.hasNext()) null else {
                        val start = consumed
                        consumed += chunks.next()
                        input.pcm.copyOfRange(start, consumed)
                    }
                }
            } catch (_: IllegalArgumentException) {
                null
            }
            val start = prefix?.let { consumed - it.previewAudio.size + it.languageOffset }
            val extended = start?.let { input.pcm.copyOfRange(it, minOf(input.pcm.size, it + 6 * rate)) }
            val bounds = gate.findSpeechRange(input.pcm, rate)
            val pause = if (comparePause && start != null) {
                var end = consumed
                var window: CapturedSpeech? = null
                // 800 ms includes the gate's normal 120 ms and enough trailing context for VoxLingua.
                val trailingContext = 680 * rate / 1_000
                val minimumEnd = consumed + rate
                while (chunks.hasNext()) {
                    end += chunks.next()
                    if (end >= input.pcm.size || end - start > ROUTING_FINAL_SAMPLES + rate) break
                    if (end < minimumEnd) continue
                    val captured = gate.findSpeechRange(input.pcm, rate, endExclusive = end) ?: continue
                    val speechEnd = captured.routingStart + captured.routingSamples
                    if (captured.routingSamples >= 5 * rate && captured.routingSamples < ROUTING_FINAL_SAMPLES &&
                        end - speechEnd >= trailingContext
                    ) {
                        window = CapturedSpeech(input.pcm.copyOf(end), captured)
                        break
                    }
                }
                window
            } else null
            val rms = kotlin.math.sqrt(input.pcm.sumOf { (it * it).toDouble() } / input.pcm.size)
            Log.i("SeliaSpeakQA", "paired_lid_input id=${input.id} expected=${input.language} " +
                "pcm=${input.pcm.size} prefix_start=$start final_start=${bounds?.routingStart} rms=$rms " +
                "clipped=${input.pcm.count { kotlin.math.abs(it) >= 0.999f }}")
            Windows(input, prefix?.languageAudio(), extended, bounds, pause)
        }
        checkNotNull(repository.acquireVerified(orukeet)).use {
            LocalRecognizer(context, orukeet, null).use { recognizer ->
                for ((input, _, _, bounds) in windows) {
                    val reference = (if (input.language == "cs") CZECH_REFERENCE else ENGLISH_REFERENCE).wordsOnly()
                    val output = recognizer.transcribe(input.pcm, splitOrukeetAtPauses = true,
                        span = bounds?.audio ?: input.pcm.indices).text.wordsOnly()
                    val edits = wordEdits(reference, output)
                    Log.i("SeliaSpeakQA", "paired_lid_asr id=${input.id} edits=$edits words=${reference.split(' ').size}")
                    if (input.id.endsWith("_digital")) assertTrue("The digital control must retain the phrase", edits <= 2)
                }
            }
        }
        for (detector in detectors) {
            checkNotNull(repository.acquireVerified(detector)).use {
                SpeechLanguageDetector(context, detector).use { engine ->
                    for ((input, prefix, extended, bounds, pause) in windows) {
                        val final = bounds?.let {
                            val range = CapturedSpeech(input.pcm, it).routingRange(detector)
                            input.pcm.copyOfRange(range.first, range.last + 1)
                        }
                        for ((name, audio) in listOf("prefix" to prefix, "six_seconds" to extended, "final" to final)) {
                            val started = SystemClock.elapsedRealtime()
                            val label = audio?.let { engine.detect(it) }
                            Log.i("SeliaSpeakQA", "paired_lid_label id=${input.id} model=${detector.id} window=$name " +
                                "samples=${audio?.size ?: 0} label=$label ms=${SystemClock.elapsedRealtime() - started}")
                        }
                        if (comparePause && detector.id == ModelCatalog.VOXLINGUA_MODEL_ID) {
                            val audio = pause?.let {
                                val range = it.routingRange(detector)
                                it.samples.copyOfRange(range.first, range.last + 1)
                            }
                            val started = SystemClock.elapsedRealtime()
                            val cpuStart = Process.getElapsedCpuTime()
                            val label = audio?.let { engine.detect(it) }
                            Log.i("SeliaSpeakQA", "paired_lid_pause id=${input.id} expected=${input.language} " +
                                "capture_samples=${input.pcm.size} available_at=${pause?.samples?.size ?: 0} " +
                                "samples=${audio?.size ?: 0} label=$label cpu_ms=${Process.getElapsedCpuTime() - cpuStart} " +
                                "ms=${SystemClock.elapsedRealtime() - started}")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun comparesShortRoutingWithRecordedContext() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pairedShortRouting") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = ModelRepository(context)
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val clips = listOf(
            "cs_opening" to czech.copyOfRange(41_600, 52_480),
            "cs_ending" to czech.copyOfRange(118_400, 130_000),
            "en_opening" to english.copyOfRange(0, 6_200),
            "en_next" to english.copyOfRange(6_440, 14_080),
        )
        data class Input(val id: String, val source: String, val pcm: FloatArray)
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            buildList {
                for ((id, clip) in clips) {
                    val playback = if (id.startsWith("cs")) FloatArray(clip.size) { clip[it] * CZECH_LOOPBACK_GAIN }
                    else clip
                    val digital = publicFixturePcm16(playback).normalizedPcm16()
                    assertTrue("The digital fixture should pass the gate", gate.findSpeechRange(digital, rate) != null)
                    add(Input(id, "digital", digital))
                    add(Input(id, "microphone", recordPublicFixture(context, playback)))
                }
            }
        }
        checkNotNull(repository.acquireVerified(detector)).use {
            SpeechLanguageDetector(context, detector).use { engine ->
                for ((id, source, pcm) in inputs) {
                    val bounds = gate.findSpeechRange(pcm, rate)
                    if (bounds == null) {
                        Log.i("SeliaSpeakQA", "short_route id=$id source=$source gate=rejected samples=${pcm.size}")
                        continue
                    }
                    val current = CapturedSpeech(pcm, bounds).routingRange(detector)
                    val start = (bounds.routingStart - rate * 4 / 5).coerceAtLeast(0)
                    val end = minOf(bounds.routingStart + bounds.routingSamples + rate * 4 / 5, pcm.size)
                    val extraContext = start until end
                    val needed = rate - bounds.routingSamples
                    val oneSecond = if (needed > 0 && pcm.size >= rate) {
                        val first = (bounds.routingStart - needed / 2).coerceIn(0, pcm.size - rate)
                        first until first + rate
                    } else current
                    for ((mode, range) in listOf("current" to current, "one_second" to oneSecond, "extra_context" to extraContext)) {
                        val label = engine.detect(pcm.copyOfRange(range.first, range.last + 1))
                        Log.i("SeliaSpeakQA", "short_route id=$id source=$source gate=accepted " +
                            "mode=$mode speech_samples=${bounds.routingSamples} samples=${range.count()} label=$label")
                    }
                }
            }
        }
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(
            activeModelId = orukeet.id, routingEnabled = true, detectorModelId = detector.id,
            routes = mapOf("cs" to orukeet.id, "en" to "zipformer-en-streaming"),
        )
        val recognition = DictationRecognition(context)
        val reference = mutableMapOf<String, String>()
        for ((id, source, pcm) in inputs) {
            val bounds = gate.findSpeechRange(pcm, rate) ?: continue
            if (bounds.routingSamples >= rate) continue
            DictationModelFiles(repository::acquireVerified).use { models ->
                suspend fun finish(settings: SpeakConfig) = recognition.finish(
                    settings, preview = null, overflow = false, pcm, bounds,
                    verifyModel = models::verify,
                    detectLanguage = { audio ->
                        models.verify(detector)
                        SpeechLanguageDetector(context, detector).use { it.detect(audio) }
                    },
                    retireLiveCleanup = { error("Text cleanup is disabled for this test") },
                )
                val rejected = runCatching { finish(config) }.exceptionOrNull() as? MissingLanguageRouteException
                assertTrue("Strict routing must report an unknown language", rejected != null && rejected.detectedLanguage == null)
                val fallback = finish(config.copy(routingAutomaticFallback = true))
                assertEquals(RecognitionChoice(orukeet, null), fallback.choice)
                val words = checkNotNull(fallback.result).text.wordsOnly()
                val edits = if (source == "digital") {
                    reference[id] = words
                    // Only public digital fixture transcripts may be printed.
                    Log.i("SeliaSpeakQA", "short_route_reference id=$id words=$words")
                    0
                } else wordEdits(reference.getValue(id), words)
                Log.i("SeliaSpeakQA", "short_route_fallback id=$id source=$source words=${words.split(' ').count(String::isNotEmpty)} " +
                    "edits_vs_digital=$edits strict_rejected=true model=${fallback.choice.model.id}")
            }
        }
    }

    @Test
    fun languageDetectorIdentifiesTheCzechSpeakerFixture() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue("Explicit microphone test", InstrumentationRegistry.getArguments().getString("acousticLoopback") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val detector = selectedTestDetector()
        assertTrue("Install the catalog language detector first", ModelRepository(context).verify(detector))
        val samples = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        // The Czech fixture peak is -13.3 dBFS. Raise it 10 dB for the phone's speaker loopback.
        val playback = FloatArray(samples.size) { samples[it] * CZECH_LOOPBACK_GAIN }
        val recorded = ActivityScenario.launch(MainActivity::class.java).use { recordPublicFixture(context, playback) }
        val speech = SpeechGate().trim(recorded, AudioCapture.SAMPLE_RATE)
        SpeechLanguageDetector(context, detector).use { engine ->
            assertEquals("Physical microphone Czech fixture", "cs", engine.detect(speech))
        }
    }

    @Test
    fun phoneMicrophoneCapturesThePublicPhraseFromItsSpeaker() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        check(arguments.getString("acousticLoopback") == "true") {
            "Explicit microphone test: pass -e acousticLoopback true"
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = requireNotNull(ModelCatalog.byId(arguments.getString("acousticModel", "parakeet-tdt-v3-int8")))
        assertTrue("Install the configured speech model first", ModelRepository(context).verify(model))
        val mixed = arguments.getString("acousticMixed") == "true"
        val czechFirst = mixed && arguments.getString("acousticCzechFirst") == "true"
        val click = mixed && arguments.getString("acousticClick") == "true"
        val diagnostic = mixed && arguments.getString("acousticDiagnostics") == "true"
        val gap = arguments.getString("acousticGapMs")?.toInt() ?: 1_000
        require(gap in 0..2_500)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val clipGate = when {
            click -> gate
            mixed && gap == 0 -> SpeechGate(paddingMs = 20)
            else -> null
        }
        fun gain(key: String, defaultDb: Int): Float {
            val db = arguments.getString(key)?.toInt() ?: defaultDb
            require(db in 0..14)
            return 10f.pow(db / 20f)
        }
        fun clip(name: String, sha256: String, gain: Float): FloatArray {
            val pcm = pinnedFixture(context, name, sha256)
            val audio = clipGate?.trim(pcm, rate) ?: pcm
            for (index in audio.indices) audio[index] = (audio[index] * gain).coerceIn(-1f, 1f)
            return audio
        }
        val englishGain = gain("acousticEnglishGainDb", 0)
        val czechGain = gain("acousticCzechGainDb", 10)
        val english = clip("parakeet-en.wav", PARAKEET_ENGLISH_SHA256, englishGain)
        val czech = if (mixed) clip("parakeet-cs.wav", PARAKEET_CZECH_SHA256, czechGain) else null
        val pause = if (click) fixturePause(withClick = true) else FloatArray(gap * rate / 1_000)
        val samples = czech?.let {
            if (czechFirst) it + pause + english else english + pause + it
        } ?: english

        // Android restricts microphone input for background processes.
        val (recorded, isolated) = ActivityScenario.launch(MainActivity::class.java).use {
            recordPublicFixture(context, samples) to
                if (diagnostic) recordPublicFixture(context, checkNotNull(czech)) else null
        }
        val speech = SpeechGate().trim(recorded, AudioCapture.SAMPLE_RATE)
        LocalRecognizer(context, model, null).use { engine ->
            fun normalized(text: String) = text.lowercase().replace(Regex("[^\\p{L}\\p{M}]+"), " ").trim()
            val started = SystemClock.elapsedRealtime()
            val words = normalized(engine.transcribe(speech).text)
            Log.i("SeliaSpeakQA", "acoustic_fixture model=${model.id} mixed=$mixed click=$click " +
                "czech_first=$czechFirst english_gain=$englishGain czech_gain=$czechGain " +
                "captured_ms=${recorded.size * 1_000L / AudioCapture.SAMPLE_RATE} decode_ms=${SystemClock.elapsedRealtime() - started}")
            if (czech != null) {
                val reference = normalized(CZECH_REFERENCE).split(' ').toSet()
                val baseline = normalized(engine.transcribe(speech, splitOrukeetAtPauses = false).text)
                val strict = normalized(engine.transcribe(speech, splitOrukeetAtPauses = true, tolerateOrukeetClicks = false).text)
                val before = baseline.split(' ').toSet().intersect(reference).size
                val strictHits = strict.split(' ').toSet().intersect(reference).size
                val after = words.split(' ').toSet().intersect(reference).size
                val withoutTrim = normalized(engine.transcribe(recorded).text).split(' ').toSet().intersect(reference).size
                val playbackStart = (recorded.size - rate / 2 - samples.size).coerceAtLeast(0)
                val czechStart = playbackStart + if (czechFirst) 0 else english.size + pause.size
                val czechEnd = minOf(recorded.size, czechStart + czech.size)
                val gapStart = if (czechFirst) czechEnd else (czechStart - pause.size).coerceAtLeast(0)
                val frame = rate / 50
                fun activeFrames(start: Int, end: Int): Int =
                    (start..end - frame step frame).count { offset ->
                        var energy = 0.0
                        for (i in offset until offset + frame) energy += recorded[i] * recorded[i]
                        energy >= frame * 0.005 * 0.005
                    }
                Log.i("SeliaSpeakQA", "acoustic_switch segments=${orukeetRanges(speech).count()} " +
                    "strict_segments=${orukeetRanges(speech, tolerateClicks = false).count()} " +
                    "recognizer_ms=${speech.size * 1_000L / rate} czech_hits_before=$before " +
                    "czech_hits_strict=$strictHits czech_hits_after=$after " +
                    "czech_hits_without_trim=$withoutTrim czech_words=${reference.size} " +
                    "gap_active_frames=${activeFrames(gapStart, minOf(recorded.size, gapStart + pause.size))} " +
                    "czech_active_frames=${activeFrames(czechStart, czechEnd)}")
                if (isolated != null) {
                    val expected = CZECH_REFERENCE.wordsOnly()
                    val oracle = recorded.copyOfRange(
                        (czechStart - rate / 3).coerceIn(0, recorded.size),
                        if (czechFirst) minOf(recorded.size, czechEnd + minOf(pause.size, rate / 3)) else recorded.size,
                    )
                    val fromMixed = wordEdits(expected, engine.transcribe(gate.trim(oracle, rate)).text.wordsOnly())
                    val fromAlone = wordEdits(expected, engine.transcribe(gate.trim(isolated, rate)).text.wordsOnly())
                    val fullReference = (if (czechFirst) "$CZECH_REFERENCE $ENGLISH_REFERENCE"
                        else "$ENGLISH_REFERENCE $CZECH_REFERENCE").wordsOnly()
                    val digital = engine.transcribe(gate.trim(samples, rate)).text.wordsOnly()
                    val withoutRecovery = engine.transcribe(speech,
                        splitOrukeetAtPauses = true, recoverOrukeetOmissions = false).text.wordsOnly()
                    val beforeEdits = wordEdits(fullReference, withoutRecovery)
                    val afterEdits = wordEdits(fullReference, words)
                    val ranges = orukeetRanges(speech).toList()
                    Log.i("SeliaSpeakQA", "acoustic_alignment gap_ms=$gap expected_czech_start_ms=${czechStart * 1_000L / rate} " +
                        "gate_start_ms=${gate.speechRange(recorded, rate).audio.first * 1_000L / rate} " +
                        "splits_ms=${ranges.drop(1).joinToString(",") { (it.first * 1_000L / rate).toString() }} " +
                        "isolated_czech_edits=$fromAlone cropped_mixed_czech_edits=$fromMixed " +
                        "digital_edits=${wordEdits(fullReference, digital)} " +
                        "without_recovery_edits=$beforeEdits microphone_edits=$afterEdits")
                    if (model.id == ModelCatalog.ORUKEET_MODEL_ID && czechFirst && gap == 0) {
                        assertTrue("Recovery introduced errors on the same microphone capture", afterEdits <= beforeEdits)
                        assertTrue("The no-gap capture must retain both clauses in order", afterEdits <= 3)
                    }
                }
                assertTrue("Click tolerance lost Czech words on the same captured audio", after >= strictHits)
            }
            assertTrue("Microphone recording did not contain the public fixture phrase",
                "country can do for you" in words && "do for your country" in words)
            if (mixed) assertTrue("Microphone recording did not retain the Czech clause", "rozhodnutí soudu" in words)
        }
    }
}

internal suspend fun recordPublicFixture(
    context: Context, samples: FloatArray, audioSource: Int? = null, quietHoldMs: Long = 0,
    onChunk: ((Int) -> Unit)? = null,
): FloatArray = coroutineScope {
    val limit = samples.size / AudioCapture.SAMPLE_RATE + 5 + (quietHoldMs / 1_000).toInt()
    val capture = if (audioSource == null) AudioCapture(maxDurationSeconds = limit) else AudioCapture(limit, audioSource) {
        AudioRecord.getMinBufferSize(AudioCapture.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    }
    val micReady = CompletableDeferred<Unit>()
    try {
        capture.start(context, this, onPcm16 = {
            onChunk?.invoke(it.size)
            micReady.complete(Unit)
        }, onLimit = {
            micReady.completeExceptionally(IllegalStateException("Microphone capture ended early"))
        })
        withTimeout(samples.size * 1_000L / AudioCapture.SAMPLE_RATE + quietHoldMs + 4_000) {
            micReady.await()
            playPublicFixture(samples)
            delay(quietHoldMs)
        }
        check(capture.isRunning) { "Microphone capture ended early" }
        capture.stop()
    } finally {
        withContext(NonCancellable) { capture.cancel()?.join() }
    }
}

private fun selectedTestDetector(): ModelSpec {
    val id = InstrumentationRegistry.getArguments().getString("detectorModel", "whisper-tiny-lid")
    return requireNotNull(ModelCatalog.byId(id)).also { require(it.role == ModelRole.LANGUAGE_DETECTOR) }
}

internal fun routeHandoffFixture(context: Context, czechGain: Float = CZECH_LOOPBACK_GAIN): FloatArray {
    val rate = AudioCapture.SAMPLE_RATE
    val czech = SpeechGate().trim(pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256), rate)
    for (i in czech.indices) czech[i] *= czechGain
    return routeHandoffOpening(context) + czech
}

internal fun routeHandoffOpening(context: Context): FloatArray {
    val rate = AudioCapture.SAMPLE_RATE
    val english = pinnedFixture(context, "asr-fixture.wav",
        "6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f")
    val opening = english.copyOf(rate * 5 / 2).copyOf(rate * 4)
    for (i in opening.indices) opening[i] *= 0.3f
    return opening
}

internal fun temporarilyHideModelReadiness(context: Context, model: ModelSpec): AutoCloseable =
    synchronized(ModelRepository.mutationLock) {
        val repository = ModelRepository(context)
        val marker = File(repository.directory(model), "ready")
        val saved = File(marker.parentFile, "ready.route-test")
        check(repository.isInstalled(model) && !saved.exists() && marker.renameTo(saved)) {
            "The installed model's readiness marker could not be moved for the test"
        }
        AutoCloseable {
            synchronized(ModelRepository.mutationLock) {
                check(!marker.exists() && saved.renameTo(marker)) { "Could not restore the original readiness marker" }
            }
        }
    }

private const val BLANK_RECOVERY_ENGLISH = "He built a WiFi door bell, he said. " +
    "Police said that the body appeared to have been there for about a day."
private const val BLANK_RECOVERY_CZECH = "První případy nemoci se v této sezóně objevily na konci července."

internal fun shortBilingualRecoveryFixture(context: Context): Pair<FloatArray, String> {
    val (first, second, ending) = shortBilingualRecoveryClips(context, trim = true)
    return (first + second + ending) to "$BLANK_RECOVERY_ENGLISH $BLANK_RECOVERY_CZECH"
}

private fun shortBilingualRecoveryClips(context: Context, trim: Boolean): Triple<FloatArray, FloatArray, FloatArray> {
    val gate = SpeechGate(paddingMs = 20)
    fun leveled(name: String, digest: String): FloatArray {
        val samples = pinnedFixture(context, name, digest)
        val rms = kotlin.math.sqrt(samples.sumOf { (it * it).toDouble() } / samples.size).toFloat()
        val boost = minOf(0.06f / rms, 0.75f / samples.maxOf { kotlin.math.abs(it) })
        val scaled = FloatArray(samples.size) { samples[it] * boost }
        return if (trim) gate.trim(scaled, AudioCapture.SAMPLE_RATE) else scaled
    }
    val first = leveled("en-18352318493708579158.wav",
        "94ff9e1a36f5135fe5eddec2f581e93fb0a1e27ed50f71d3f8dc55256d281107")
    val second = leveled("en-5013644788394205460.wav",
        "5e1b6a3a40794f4d2d5462a81644f1ff39943a315197a226c571dea3a2aa369d")
    val ending = leveled("cs-193624626168378395.wav",
        "c2e613eb400ba546f2c9b6cd880f6527f7621a8e4a8e04f298abdf73da7c038e")
    return Triple(first, second, ending)
}

internal fun pinnedFixture(context: Context, name: String, sha256: String): FloatArray {
    val fixture = File(context.filesDir, name)
    val digest = MessageDigest.getInstance("SHA-256").digest(fixture.readBytes())
    assertEquals(sha256, digest.joinToString("") { "%02x".format(it) })
    val wave = WaveReader.readWave(fixture.path)
    assertEquals(AudioCapture.SAMPLE_RATE, wave.sampleRate)
    return wave.samples
}

private fun fixturePause(withClick: Boolean): FloatArray {
    val rate = AudioCapture.SAMPLE_RATE
    val gap = FloatArray(rate)
    if (withClick) {
        for (i in rate / 2 until rate / 2 + rate / 50) {
            gap[i] = (0.05 * kotlin.math.sin(2.0 * Math.PI * 800 * i / rate)).toFloat()
        }
    }
    return gap
}

internal fun editorMatrixAudio(clips: List<BenchmarkCase>, firstGap: Int): FloatArray {
    val rate = AudioCapture.SAMPLE_RATE
    return clips.flatMapIndexed { index, clip ->
        val gap = if (index > 1) 1_000 else firstGap
        if (index == 0) listOf(clip.samples) else listOf(FloatArray(rate * gap / 1_000), clip.samples)
    }.reduce(FloatArray::plus) + FloatArray(rate * 3 / 2)
}

internal fun publicFixturePcm16(samples: FloatArray): ShortArray {
    // Silence allows the speaker route to settle and the last spoken word to reach the microphone.
    val padding = AudioCapture.SAMPLE_RATE / 2
    return ShortArray(samples.size + 2 * padding).also { pcm ->
        samples.forEachIndexed { index, value ->
            pcm[padding + index] = (value.coerceIn(-1f, 1f) * Short.MAX_VALUE).roundToInt().toShort()
        }
    }
}

internal fun continuousBilingualFixtures(context: Context): Pair<FloatArray, FloatArray> {
    val gate = SpeechGate(paddingMs = 20)
    fun clip(name: String, hash: String, gainDb: Int): FloatArray {
        val gain = 10f.pow(gainDb / 20f)
        return gate.trim(pinnedFixture(context, name, hash), AudioCapture.SAMPLE_RATE).apply {
            for (index in indices) this[index] = (this[index] * gain).coerceIn(-1f, 1f)
        }
    }
    return clip("parakeet-en.wav", PARAKEET_ENGLISH_SHA256, 10) to
        clip("parakeet-cs.wav", PARAKEET_CZECH_SHA256, 14)
}

internal suspend fun playPublicFixture(samples: FloatArray) {
    val rate = AudioCapture.SAMPLE_RATE
    val pcm = publicFixturePcm16(samples)
    val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(pcm.size * Short.SIZE_BYTES)
        .build()
    val finished = CompletableDeferred<Unit>()
    try {
        assertEquals(pcm.size, track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING))
        track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
            override fun onMarkerReached(track: AudioTrack) { finished.complete(Unit) }
            override fun onPeriodicNotification(track: AudioTrack) = Unit
        }, Handler(Looper.getMainLooper()))
        assertEquals(AudioTrack.SUCCESS, track.setNotificationMarkerPosition(pcm.lastIndex))
        track.play()
        check(track.routedDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            "Fixture playback requires the phone's built-in speaker"
        }
        finished.await()
    } finally {
        track.release()
    }
}
