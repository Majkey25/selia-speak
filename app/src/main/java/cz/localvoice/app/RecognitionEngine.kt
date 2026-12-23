package cz.localvoice.app

import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlinePunctuation
import com.k2fsa.sherpa.onnx.OnlinePunctuationConfig
import com.k2fsa.sherpa.onnx.OnlinePunctuationModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentification
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationConfig
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationWhisperConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Semaphore
import kotlin.coroutines.CoroutineContext
import kotlin.math.roundToInt

data class RecognitionResult(val text: String, val language: String?)

// One primary speech engine owns the slot. Its route can run a temporary VoxLingua check inside it.
private object RecognitionSlot {
    private val slot = Semaphore(1)

    fun acquire() = check(slot.tryAcquire()) { "Close the previous speech engine before starting another" }
    fun release() = slot.release()
}

// A large cleanup model and a large speech engine do not fit together on a phone below 6 GiB. The dashboard
// reserves the cleanup model while it prepares it, and each speech engine registers from open until its
// native memory is released, so neither side starts beside an incompatible other.
internal object NativeModelGate {
    private class Reservation(val model: ModelSpec, val totalRamBytes: Long)

    private val lock = Any()
    private val openSpeech = mutableListOf<ModelSpec>()
    private var reservation: Reservation? = null
    private val reserved = MutableStateFlow<ModelSpec?>(null)
    private val changes = MutableStateFlow(0L)

    // The cleanup model the dashboard is preparing, if any.
    val preparingCleanup = reserved.asStateFlow()
    val version: Long get() = changes.value

    fun tryReserveCleanup(model: ModelSpec, totalRamBytes: Long): Boolean = synchronized(lock) {
        check(reservation == null) { "A cleanup model is already being prepared" }
        if (openSpeech.any { !ModelCatalog.allowsLiveCleanup(it, model, totalRamBytes) }) return false
        reservation = Reservation(model, totalRamBytes)
        reserved.value = model
        true
    }

    fun releaseCleanup() {
        synchronized(lock) {
            reservation = null
            reserved.value = null
        }
        changes.update { it + 1 }
    }

    fun tryRegisterSpeech(model: ModelSpec): Boolean = synchronized(lock) {
        val held = reservation
        if (held != null && !ModelCatalog.allowsLiveCleanup(model, held.model, held.totalRamBytes)) return false
        openSpeech += model
        true
    }

    fun releaseSpeech(model: ModelSpec) {
        synchronized(lock) { openSpeech.remove(model) }
        changes.update { it + 1 }
    }

    // Read version before a failed attempt, so a release between the attempt and the wait is not missed.
    suspend fun awaitChangeFrom(seen: Long) {
        changes.first { it != seen }
    }
}

internal class CleanupPreparingException : IllegalStateException("The cleanup model is being prepared")

internal fun requireWorkerThread() {
    check(Looper.myLooper() != Looper.getMainLooper()) { "Speech processing must run off the main thread" }
}

internal fun validateAudio(samples: FloatArray, maxSamples: Int, span: IntRange = samples.indices) {
    require(span.first in samples.indices && span.last in span.first..samples.lastIndex &&
        span.last - span.first < maxSamples) { "Audio length is outside the supported limit" }
    for (index in span) {
        val sample = samples[index]
        require(sample.isFinite() && sample in -1f..1f) { "Audio contains invalid samples" }
    }
}

// Keep contentEquals semantics without allocating a slice of the final recording for every cache hit.
internal fun FloatArray.matchesPcm(capture: FloatArray, span: IntRange): Boolean = isNotEmpty() &&
    span.first in capture.indices && span.last in capture.indices && span.last - span.first + 1 == size &&
        indices.all { this[it].toBits() == capture[span.first + it].toBits() }

@WorkerThread
class LocalRecognizer internal constructor(
    context: Context,
    val spec: ModelSpec,
    private val language: String?,
    threads: Int,
    nemoBeamSearchForTest: Boolean = false,
    orukeetProviderForTest: String? = null,
) : AutoCloseable {
    constructor(context: Context, spec: ModelSpec, language: String?) : this(
        context, spec, language, defaultThreads(spec),
    )

    private val application = context.applicationContext
    private val lock = Any()
    private val repository = ModelRepository(context)
    private val assets = context.assets
    private var lease: AutoCloseable? = null
    private var slotHeld = false
    private var gateHeld = false
    private var engine: SpeechEngine? = null
    private val offline: OfflineRecognizer? get() = engine?.offline
    private val online: OnlineRecognizer? get() = engine?.online
    // Only an engine that never failed may serve another dictation.
    private var reusable = !nemoBeamSearchForTest && orukeetProviderForTest == null
    private var activeStream: StreamingRecognition? = null
    private var closed = false
    private var previewPrimary: OrukeetPreview? = null
    private var preparedClauses: MutableMap<IntRange, OrukeetPreview>? = null

    private data class OrukeetPreview(val audio: FloatArray, val result: OfflineRecognizerResult)

    init {
        requireWorkerThread()
        require(spec.role == ModelRole.ASR) { "Selected model is not a speech recognizer" }
        require(language == null && spec.autoLanguage || language in spec.languages) {
            "Selected model does not support this language mode"
        }
        require(language == null || spec.manualLanguage) { "This model does not accept a manual language hint" }
        require(!nemoBeamSearchForTest || BuildConfig.DEBUG && spec.family == ModelFamily.PARAKEET)
        require(orukeetProviderForTest == null || BuildConfig.DEBUG && spec.id == ModelCatalog.ORUKEET_MODEL_ID)
        try {
            if (!NativeModelGate.tryRegisterSpeech(spec)) throw CleanupPreparingException()
            gateHeld = true
            RecognitionSlot.acquire()
            slotHeld = true
            lease = repository.acquire(spec)
            val key = SpeechEngine.Key(spec, language.takeIf { spec.family == ModelFamily.WHISPER }, threads)
            if (!reusable) SpeechEngineCache.shared.release()
            engine = SpeechEngineCache.shared.take(key)
                ?: load(context, key, nemoBeamSearchForTest, orukeetProviderForTest)
        } catch (error: Throwable) {
            runCatching(::close).onFailure(error::addSuppressed)
            throw error
        }
    }

    private fun load(
        context: Context, key: SpeechEngine.Key, nemoBeamSearchForTest: Boolean, orukeetProviderForTest: String?,
    ): SpeechEngine {
        val threads = key.threads
        fun offlineEngine(config: OfflineRecognizerConfig) = SpeechEngine(key, offline = OfflineRecognizer(config = config))
        fun onlineEngine(config: OnlineRecognizerConfig) = SpeechEngine(key, online = OnlineRecognizer(config = config))
        return when (spec.family) {
            ModelFamily.WHISPER -> offlineEngine(
                OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = AudioCapture.SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = path("encoder.onnx"), decoder = path("decoder.onnx"),
                            language = key.language.orEmpty(), task = "transcribe",
                        ),
                        tokens = path("tokens.txt"), modelType = "whisper", numThreads = threads,
                    ),
                ),
            )
            // sherpa-onnx detects the NeMo graph from its decoder and reads NeMo features from encoder metadata.
            ModelFamily.ZIPFORMER, ModelFamily.NEMOTRON, ModelFamily.PARAKEET_UNIFIED -> onlineEngine(
                OnlineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = AudioCapture.SAMPLE_RATE, featureDim = 80),
                    modelConfig = OnlineModelConfig(
                        transducer = OnlineTransducerModelConfig(
                            encoder = path("encoder.onnx"), decoder = path("decoder.onnx"),
                            joiner = path("joiner.onnx"),
                        ),
                        tokens = path("tokens.txt"),
                        modelType = if (spec.family == ModelFamily.ZIPFORMER) "zipformer2" else "",
                        numThreads = threads,
                    ),
                    enableEndpoint = false,
                ),
            )
            ModelFamily.PARAKEET -> {
                // sherpa reads the profile synchronously while constructing the recognizer.
                val profile = if (orukeetProviderForTest == null && threads > 1) {
                    File(context.filesDir, "parakeet-cpu.conf")
                } else null
                try {
                    val provider = orukeetProviderForTest ?: profile?.let {
                        try {
                            it.writeText(
                                "SessionConfig.session.intra_op.spin_duration_us=1000\n" +
                                    "SessionConfig.session.intra_op.spin_backoff_max=8\n",
                            )
                            "cpu:${it.absolutePath}"
                        } catch (_: IOException) {
                            "cpu"
                        }
                    } ?: "cpu"
                    offlineEngine(
                        OfflineRecognizerConfig(
                            featConfig = FeatureConfig(sampleRate = AudioCapture.SAMPLE_RATE, featureDim = 128),
                            modelConfig = OfflineModelConfig(
                                transducer = OfflineTransducerModelConfig(
                                    encoder = path("encoder.onnx"), decoder = path("decoder.onnx"),
                                    joiner = path("joiner.onnx"),
                                ),
                                tokens = path("tokens.txt"), modelType = "nemo_transducer", numThreads = threads,
                                provider = provider,
                            ),
                            decodingMethod = if (nemoBeamSearchForTest) "modified_beam_search" else "greedy_search",
                            maxActivePaths = if (nemoBeamSearchForTest) 2 else 4,
                        ),
                    )
                } finally {
                    profile?.delete()
                }
            }
            ModelFamily.NEMO_CTC -> offlineEngine(
                OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = AudioCapture.SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        nemo = OfflineNemoEncDecCtcModelConfig(model = path("model.onnx")),
                        tokens = path("tokens.txt"), modelType = "nemo_ctc",
                        numThreads = threads,
                    ),
                    decodingMethod = "greedy_search",
                ),
            )
            ModelFamily.MOONSHINE -> offlineEngine(
                OfflineRecognizerConfig(
                    modelConfig = OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            encoder = path("encoder_model.ort"), mergedDecoder = path("decoder_model_merged.ort"),
                        ),
                        tokens = path("tokens.txt"), numThreads = threads,
                    ),
                ),
            )
            ModelFamily.OMNILINGUAL -> offlineEngine(
                OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = AudioCapture.SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        omnilingual = OfflineOmnilingualAsrCtcModelConfig(model = path("model.onnx")),
                        tokens = path("tokens.txt"), numThreads = threads,
                    ),
                ),
            )
            ModelFamily.VOXLINGUA, ModelFamily.QWEN, ModelFamily.GEMMA, ModelFamily.HORIZON ->
                error("Selected model is not a speech recognizer")
        }
    }

    suspend fun transcribe(samples: FloatArray): RecognitionResult = transcribe(samples, splitOrukeetAtPauses = true)

    internal suspend fun checkLanguageWithVoxLingua(detector: ModelSpec, samples: FloatArray): String? =
        withVoxLinguaDetector(detector) { detect -> detect(samples) }

    // The route owns nativeWork and releases the detector before closing its recognizer.
    internal suspend fun <T> withVoxLinguaDetector(
        detector: ModelSpec, onWinningScore: ((Float) -> Unit)? = null,
        route: suspend ((FloatArray) -> String?) -> T,
    ): T {
        require(detector.family == ModelFamily.VOXLINGUA && detector.role == ModelRole.LANGUAGE_DETECTOR)
        var lease: AutoCloseable? = null
        var vox: VoxLinguaDetector? = null
        try {
            return route { samples ->
                synchronized(lock) {
                    requireWorkerThread()
                    check(!closed && (spec.supportsPreparedBatchRouting || spec.streaming))
                    validateAudio(samples, ROUTING_FINAL_SAMPLES)
                    if (samples.size < AudioCapture.SAMPLE_RATE) return@synchronized null
                    if (lease == null) lease = repository.acquire(detector)
                    val active = vox ?: openVoxLingua(repository, detector,
                        minOf(2, Runtime.getRuntime().availableProcessors())).also { vox = it }
                    active.detect(samples, onWinningScore)
                }
            }
        } finally {
            try {
                vox?.close()
            } finally {
                lease?.close()
            }
        }
    }

    // A model that failed inside native code is released at close instead of serving the next dictation.
    private inline fun <T> native(operation: () -> T): T = try {
        operation()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        reusable = false
        throw error
    }

    private fun OfflineRecognizer.decodeSegment(
        segment: FloatArray, caller: CoroutineContext,
    ): OfflineRecognizerResult = native {
        caller.ensureActive()
        val stream = createStream()
        try {
            // A tiny last CTC chunk needs enough samples for a 25 ms feature window.
            val waveform = if (spec.family == ModelFamily.NEMO_CTC && segment.size < NEMO_CTC_FRAME_SAMPLES) {
                segment.copyOf(NEMO_CTC_FRAME_SAMPLES)
            } else segment
            stream.acceptWaveform(waveform, AudioCapture.SAMPLE_RATE)
            caller.ensureActive()
            decode(stream)
            caller.ensureActive()
            getResult(stream)
        } finally {
            stream.release()
        }
    }

    internal suspend fun prepareOrukeetClause(
        clauses: OrukeetPreviewClauses,
        stillListening: () -> Boolean,
    ): Boolean = withContext(Dispatchers.Default) {
        synchronized(lock) {
            coroutineContext.ensureActive()
            ensureOpen()
            check(spec.id == ModelCatalog.ORUKEET_MODEL_ID)
            val (range, audio) = clauses.next() ?: return@synchronized false
            if (!stillListening()) return@synchronized false
            val result = checkNotNull(offline).decodeSegment(audio, coroutineContext)
            val prepared = preparedClauses ?: mutableMapOf<IntRange, OrukeetPreview>().also { preparedClauses = it }
            prepared[range] = OrukeetPreview(audio, result)
            true
        }
    }

    internal suspend fun transcribe(
        samples: FloatArray,
        splitOrukeetAtPauses: Boolean,
        tolerateOrukeetClicks: Boolean = true,
        recoverOrukeetOmissions: Boolean = splitOrukeetAtPauses,
        span: IntRange = samples.indices,
        recoverOrukeetInterior: Boolean = true,
        rememberOrukeetPreview: Boolean = false,
        onOrukeetRecoveryForTest: ((String) -> Unit)? = null,
        onDecodeForTest: (() -> Unit)? = null,
        verifyOrukeetPauseOpening: Boolean = true,
        onOrukeetEndingForTest: ((IntRange, OfflineRecognizerResult?) -> Unit)? = null,
        recoverParakeetEdge: Boolean = false,
        recoverOrukeetOpeningAcrossPauses: Boolean = false,
        onEmptyOrukeetEnding: ((IntRange) -> Unit)? = null,
    ): RecognitionResult = withContext(Dispatchers.Default) {
        synchronized(lock) {
            coroutineContext.ensureActive()
            ensureOpen()
            validateAudio(samples, MAX_SAMPLES, span)
            val previousPreview = previewPrimary.also { previewPrimary = null }
            val prepared = if (rememberOrukeetPreview) null else preparedClauses.also { preparedClauses = null }
            val sampleCount = span.last - span.first + 1
            if (spec.family == ModelFamily.PARAKEET) {
                require(sampleCount >= AudioCapture.SAMPLE_RATE / 200) { "Audio is too short to decode" }
            }
            check(activeStream == null) { "A streaming dictation is already active" }
            val recognizer = offline
            if (recognizer == null) {
                openStream().use { stream ->
                    AudioChunks.ranges(sampleCount, AudioCapture.SAMPLE_RATE).forEach { range ->
                        coroutineContext.ensureActive()
                        stream.feed(samples.copyOfRange(span.first + range.first, span.first + range.last + 1))
                        coroutineContext.ensureActive()
                    }
                    return@synchronized stream.finish().also { coroutineContext.ensureActive() }
                }
            }
            val text = StringBuilder()
            var detectedLanguage = language
            val caller = coroutineContext
            val isOrukeet = spec.id == ModelCatalog.ORUKEET_MODEL_ID
            val isBilingualParakeet = recoverParakeetEdge && spec.id == ModelCatalog.PARAKEET_V3_MODEL_ID
            var attemptedRecovery = false
            var recoveredText: Pair<Int, String>? = null
            val ranges = when {
                isOrukeet && splitOrukeetAtPauses -> orukeetRanges(samples, tolerateOrukeetClicks, span,
                    checkLeadingSpeech = if (verifyOrukeetPauseOpening) { opening ->
                        try {
                            supportsSpeechRetry(assets, samples, opening, checkpoint = caller::ensureActive)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            // Keep the proposed split when optional VAD could not check it.
                            true
                        }
                    } else null, checkpoint = caller::ensureActive,
                )
                spec.family == ModelFamily.PARAKEET -> parakeetRanges(samples, span)
                else -> AudioChunks.ranges(sampleCount, DEFAULT_OFFLINE_CHUNK_SAMPLES).asSequence().map { range ->
                    (span.first + range.first)..(span.first + range.last)
                }
            }
            fun decode(segment: FloatArray): OfflineRecognizerResult {
                val result = recognizer.decodeSegment(segment, caller)
                if (BuildConfig.DEBUG) onDecodeForTest?.invoke()
                return result
            }
            fun recoverEdge(segment: FloatArray, missing: IntRange, strict: Boolean = false): OfflineRecognizerResult? {
                val hasSpeech = try {
                    supportsSpeechRetry(
                        assets, segment, missing, requireValidScore = strict, checkpoint = caller::ensureActive,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    !strict
                }
                return if (hasSpeech) decode(segment.copyOfRange(missing.first, missing.last + 1)) else null
            }
            fun recoverInterior(segment: FloatArray, result: OfflineRecognizerResult, part: String): String? {
                if (segment.first() != 0f || segment.last() != 0f) return null
                val gap = orukeetInteriorGap(segment, result.timestamps) ?: return null
                return try {
                    val hasSpeech = supportsSpeechRetry(
                        assets, segment, gap, requireValidScore = true, checkpoint = caller::ensureActive,
                    )
                    if (!hasSpeech) return null
                    val first = segment.indexOfFirst { it != 0f }
                    val last = segment.indexOfLast { it != 0f }
                    if (first < 0 || last < first) return null
                    val trimmed = segment.copyOfRange(first, last + 1)
                    val alternate = decode(trimmed)
                    val alternateText = alternate.text.trim()
                    if (alternateText.isEmpty()) return null
                    val edge = orukeetUntranscribedEdge(trimmed, alternate, allowPrefix = true)
                    val recovered = edge?.let { recoverEdge(trimmed, it, strict = true)?.text?.trim() }.orEmpty()
                    val candidate = when {
                        recovered.isEmpty() -> alternateText
                        edge?.first == 0 -> "$recovered $alternateText"
                        else -> "$alternateText $recovered"
                    }
                    addOrukeetInteriorWords(part, candidate)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // The primary transcript is still usable if optional recovery fails.
                    null
                }
            }
            ranges.forEach { range ->
                caller.ensureActive()
                val candidate = if (!rememberOrukeetPreview && range == span) previousPreview else prepared?.remove(range)
                val cached = candidate?.takeIf { it.audio.matchesPcm(samples, range) }
                val segment = cached?.audio ?: if (range == samples.indices) samples
                    else samples.copyOfRange(range.first, range.last + 1)
                val result = cached?.result ?: decode(segment)
                // Keep the native result so final transcription still runs its own speech recovery.
                if (rememberOrukeetPreview && isOrukeet && range == span && segment.size <= ORUKEET_PREVIEW_SAMPLES) {
                    previewPrimary = OrukeetPreview(if (segment === samples) segment.copyOf() else segment, result)
                }
                val forceEmpty = BuildConfig.DEBUG && isOrukeet && onEmptyOrukeetEnding != null &&
                    text.isNotEmpty() && range.last == span.last && forceLastOrukeetClauseBlankForTest?.invoke(range) == true
                val part = if (forceEmpty) "" else result.text.trim()
                if (BuildConfig.DEBUG && isOrukeet) observeOrukeetClauseForTest?.invoke(range, part.isEmpty())
                if (isOrukeet && part.isEmpty() && text.isNotEmpty() && range.last == span.last) {
                    onEmptyOrukeetEnding?.invoke(range)
                }
                if (part.isNotEmpty()) {
                    if (text.isNotEmpty()) text.append(' ')
                    check(text.length + part.length <= MAX_TRANSCRIPT_CHARS) { "Dictation text exceeds the supported limit" }
                    text.append(part)
                    val retryOrukeet = isOrukeet && recoverOrukeetOmissions
                    val retryParakeet = isBilingualParakeet && range == span
                    if ((retryOrukeet || retryParakeet) && !attemptedRecovery) {
                        val allowPrefix = range == span || recoverOrukeetOpeningAcrossPauses && range.first == span.first
                        val missing = if (retryParakeet) parakeetUntranscribedEdge(segment.size, result.timestamps)
                            else orukeetUntranscribedEdge(segment, result, allowPrefix)
                        if (missing == null && retryOrukeet && range == span && recoverOrukeetInterior && splitOrukeetAtPauses) {
                            recoverInterior(segment, result, part)?.let { repaired ->
                                if (BuildConfig.DEBUG) onOrukeetRecoveryForTest?.invoke("interior")
                                return@synchronized RecognitionResult(
                                    repaired,
                                    detectedLanguage ?: result.lang.takeIf { it in spec.languages },
                                )
                            }
                        } else if (missing != null) {
                            attemptedRecovery = true
                            val recovery = try {
                                recoverEdge(segment, missing, strict = retryParakeet)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                // The original segment remains usable if the optional decode fails.
                                null
                            }
                            if (BuildConfig.DEBUG && retryOrukeet && missing.first != 0) {
                                onOrukeetEndingForTest?.invoke((range.first + missing.first)..(range.first + missing.last), recovery)
                            }
                            val recovered = recovery?.text?.trim().orEmpty()
                            if (recovered.isNotEmpty()) {
                                recoveredText = if (missing.first == 0) 0 to "$recovered "
                                else text.length to " $recovered"
                            }
                        }
                    }
                }
                if (detectedLanguage == null) detectedLanguage = result.lang.takeIf { it in spec.languages }
            }
            recoveredText?.let { (offset, recovered) ->
                if (recovered.length <= MAX_TRANSCRIPT_CHARS - text.length) {
                    text.insert(offset, recovered)
                    if (BuildConfig.DEBUG) {
                        val edge = if (offset == 0) "opening" else "ending"
                        if (isBilingualParakeet) Log.d("SeliaSpeakRouting", "Parakeet recovered $edge")
                        else {
                            if (edge == "opening" && recoverOrukeetOpeningAcrossPauses) {
                                Log.d("SeliaSpeakRouting", "Orukeet recovered the mixed opening")
                            }
                            onOrukeetRecoveryForTest?.invoke(edge)
                        }
                    }
                }
            }
            RecognitionResult(text.toString(), detectedLanguage)
        }
    }

    fun openStream(): StreamingRecognition = synchronized(lock) {
        ensureOpen()
        check(spec.streaming && online != null) { "Selected model does not support native streaming" }
        check(activeStream == null) { "A streaming dictation is already active" }
        val stream = native { requireNotNull(online).createStream() }
        try {
            if (spec.family == ModelFamily.NEMOTRON) {
                // These languages have only locale keys in the pinned encoder's prompt dictionary.
                val prompt = when (language) {
                    null -> "auto"
                    "ja" -> "ja-JP"
                    "vi" -> "vi-VN"
                    "zh" -> "zh-CN"
                    else -> language
                }
                stream.setOption("language", prompt)
            }
        } catch (error: Throwable) {
            stream.release()
            throw error
        }
        StreamingRecognition(stream).also { activeStream = it }
    }

    override fun close() = synchronized(lock) {
        requireWorkerThread()
        if (!closed) {
            closed = true
            previewPrimary = null
            preparedClauses = null
            val loaded = engine
            engine = null
            try {
                activeStream?.releaseLocked()
            } catch (error: Throwable) {
                reusable = false
                throw error
            } finally {
                try {
                    if (loaded != null) {
                        if (reusable) SpeechEngineCache.shared.keep(application, loaded) else loaded.release()
                    }
                } finally {
                    try {
                        lease?.close()
                        lease = null
                    } finally {
                        if (slotHeld) RecognitionSlot.release()
                        slotHeld = false
                        if (gateHeld) NativeModelGate.releaseSpeech(spec)
                        gateHeld = false
                    }
                }
            }
        }
    }

    private fun ensureOpen() {
        requireWorkerThread()
        check(!closed) { "Speech engine is closed" }
    }

    private fun path(name: String): String = repository.file(spec, name).path

    inner class StreamingRecognition internal constructor(private val stream: OnlineStream) : AutoCloseable {
        private var sampleCount = 0
        private var pcmBuffer: FloatArray? = null
        private var finished = false
        private var released = false
        private var punctuation: OnlinePunctuation? = null
        private var resultNeedsRefresh = true
        private var previousRaw: String? = null
        private var previousResult: RecognitionResult? = null

        fun accept(samples: FloatArray): RecognitionResult = synchronized(lock) {
            feed(samples)
            result()
        }

        internal fun acceptPcm16(samples: ShortArray, quiet: Boolean = false): RecognitionResult = synchronized(lock) {
            // sherpa-onnx reads the array synchronously and releases its JNI elements before returning.
            val normalized = samples.normalizedPcm16(pcmBuffer)
            if (quiet) normalized.amplifyQuietAudio()
            pcmBuffer = normalized
            feed(normalized)
            result()
        }

        internal fun feed(samples: FloatArray) = synchronized(lock) {
            ensureActive()
            check(!finished) { "Streaming dictation is already finished" }
            validateAudio(samples, MAX_SAMPLES - sampleCount)
            sampleCount += samples.size
            stream.acceptWaveform(samples, AudioCapture.SAMPLE_RATE)
            decodeReady()
        }

        fun partial(): RecognitionResult = synchronized(lock) {
            ensureActive()
            result()
        }

        internal fun lastRawHypothesis(): String = synchronized(lock) {
            ensureActive()
            checkNotNull(previousRaw)
        }

        fun finish(): RecognitionResult = synchronized(lock) {
            ensureActive()
            check(!finished) { "Streaming dictation is already finished" }
            finished = true
            resultNeedsRefresh = true
            // Parakeet Unified pads its final window internally once inputFinished() is signalled.
            if (spec.family != ModelFamily.PARAKEET_UNIFIED) {
                val padding = if (spec.family == ModelFamily.NEMOTRON) NEMOTRON_TAIL_PADDING_SAMPLES else TAIL_PADDING_SAMPLES
                stream.acceptWaveform(FloatArray(padding), AudioCapture.SAMPLE_RATE)
            }
            stream.inputFinished()
            decodeReady()
            result()
        }

        override fun close() = synchronized(lock) {
            requireWorkerThread()
            releaseLocked()
        }

        internal fun releaseLocked() {
            if (!released) {
                released = true
                pcmBuffer = null
                try {
                    punctuation?.release()
                } finally {
                    punctuation = null
                    try {
                        stream.release()
                    } finally {
                        if (activeStream === this) activeStream = null
                    }
                }
            }
        }

        private fun ensureActive() {
            ensureOpen()
            check(!released && activeStream === this) { "Streaming dictation is closed" }
        }

        private fun decodeReady() {
            val recognizer = requireNotNull(online)
            native {
                while (recognizer.isReady(stream)) {
                    resultNeedsRefresh = true
                    recognizer.decode(stream)
                }
            }
        }

        private fun result(): RecognitionResult {
            // Buffered samples can change the hypothesis once the recognizer decodes them.
            val cached = previousResult
            if (!resultNeedsRefresh && cached != null) return cached
            if (BuildConfig.DEBUG) observeStreamingResultReadForTest?.invoke()
            val raw = requireNotNull(online).getResult(stream).text.trim()
            check(raw.length <= MAX_TRANSCRIPT_CHARS) { "Dictation text exceeds the supported limit" }
            val current = cached?.takeIf { previousRaw == raw }
                ?: RecognitionResult(format(raw), language ?: spec.languages.singleOrNull())
            previousRaw = raw
            previousResult = current
            resultNeedsRefresh = false
            return current
        }

        private fun format(raw: String): String {
            if (spec.id != "zipformer-en-streaming" || raw.isEmpty() || unsupportedPunctuationInput.containsMatchIn(raw)) return raw
            val formatter = punctuation ?: OnlinePunctuation(
                assets, OnlinePunctuationConfig(OnlinePunctuationModelConfig(
                    cnnBilstm = "punctuation-en/model.int8.onnx",
                    bpeVocab = "punctuation-en/bpe.vocab",
                )),
            ).also { punctuation = it }
            return formatter.addPunctuation(raw.lowercase(Locale.ROOT))
                .takeIf { it.isNotBlank() && it.length <= MAX_TRANSCRIPT_CHARS } ?: raw
        }
    }

    companion object {
        @Volatile internal var observeOrukeetClauseForTest: ((IntRange, Boolean) -> Unit)? = null
        @Volatile internal var forceLastOrukeetClauseBlankForTest: ((IntRange) -> Boolean)? = null
        @Volatile internal var observeStreamingResultReadForTest: (() -> Unit)? = null
        const val MAX_TRANSCRIPT_CHARS = 50_000
        private const val MAX_SAMPLES = AudioCapture.SAMPLE_RATE * 900
        private const val TAIL_PADDING_SAMPLES = AudioCapture.SAMPLE_RATE * 66 / 100
        // Nemotron's last token can require one more 560 ms step after the speech ends.
        private const val NEMOTRON_TAIL_PADDING_SAMPLES = TAIL_PADDING_SAMPLES + AudioCapture.SAMPLE_RATE * 56 / 100
        // The native English formatter encodes whole ASCII words into a 200-token window.
        private val unsupportedPunctuationInput = Regex("[^ -~]|[^ ]{190}")
    }
}

// Decoding after Stop is what the user waits for. Streaming models already keep up while the user speaks.
internal fun defaultThreads(spec: ModelSpec): Int =
    if (spec.streaming) 1 else minOf(2, Runtime.getRuntime().availableProcessors())

internal const val PARAKEET_MAX_SAMPLES = AudioCapture.SAMPLE_RATE * 20
internal const val DEFAULT_OFFLINE_CHUNK_SAMPLES = AudioCapture.SAMPLE_RATE * 29
// Leaves room for a short detector session or a voice above Android's low-memory threshold.
internal const val DETECTOR_HEADROOM_BYTES = 1_024L * 1_024 * 1_024
private const val NEMO_CTC_FRAME_SAMPLES = AudioCapture.SAMPLE_RATE * 25 / 1_000
private const val ORUKEET_QUIET_RMS = 0.005
private const val ORUKEET_PREVIEW_SAMPLES = AudioCapture.SAMPLE_RATE * 6

internal fun parakeetUntranscribedEdge(sampleCount: Int, timestamps: FloatArray): IntRange? {
    val first = timestamps.firstOrNull() ?: return null
    val last = timestamps.last()
    val rate = AudioCapture.SAMPLE_RATE
    if (!first.isFinite() || !last.isFinite() || first < 0f || last < first || last >= sampleCount.toFloat() / rate) return null
    // Keep 120 ms around emitted tokens and retry only a substantial omission on one side.
    val margin = rate * 120 / 1_000
    val prefixEnd = (first * rate).roundToInt() - margin
    val suffixStart = (last * rate).roundToInt() + margin
    val prefix = prefixEnd >= 2 * rate
    val suffix = sampleCount - suffixStart >= 2 * rate
    return when {
        prefix && !suffix -> 0 until prefixEnd
        suffix && !prefix -> suffixStart until sampleCount
        else -> null
    }
}

private fun orukeetUntranscribedEdge(
    samples: FloatArray,
    result: OfflineRecognizerResult,
    allowPrefix: Boolean,
): IntRange? {
    val rate = AudioCapture.SAMPLE_RATE
    val time = result.timestamps.lastOrNull() ?: return null
    val duration = result.durations.lastOrNull() ?: 0f
    if (!time.isFinite() || !duration.isFinite() || time < 0f || duration < 0f) return null
    // TDT reports seconds. Leave a margin around emitted tokens to avoid repeating words.
    val tailStart = ((time + duration + 0.12f) * rate).roundToInt()
    val tail = tailStart until samples.size
    if (hasOrukeetEdgeActivity(samples, tail)) return tail
    // Keep the retry for a later clause's suffix unless the route needs to protect its opening.
    if (!allowPrefix) return null
    // Restrict prefix recovery to a substantial omission, well beyond a slow first word.
    val first = result.timestamps.first()
    if (!first.isFinite() || first < 2f || first > time) return null
    val prefix = 0 until ((first - 0.12f) * rate).roundToInt()
    return prefix.takeIf { prefix.last < samples.size && hasOrukeetEdgeActivity(samples, it) }
}

internal fun hasOrukeetEdgeActivity(samples: FloatArray, range: IntRange): Boolean {
    val rate = AudioCapture.SAMPLE_RATE
    val frame = rate / 50
    val minimumActivity = rate * 600 / 1_000
    if (range.last - range.first + 1 < minimumActivity) return false
    var active = 0
    for (offset in range step frame) {
        val end = minOf(offset + frame, range.last + 1)
        val count = end - offset
        if (samples.centeredFrameEnergy(offset, end) >= count * ORUKEET_QUIET_RMS * ORUKEET_QUIET_RMS) {
            active += count
            if (active >= minimumActivity) return true
        }
    }
    return false
}

private fun orukeetInteriorGap(samples: FloatArray, timestamps: FloatArray): IntRange? {
    val rate = AudioCapture.SAMPLE_RATE
    val duration = samples.size.toFloat() / rate
    var largest = 2f
    var gap: IntRange? = null
    for (index in 1 until timestamps.size) {
        val before = timestamps[index - 1]
        val after = timestamps[index]
        if (!before.isFinite() || !after.isFinite() || before < 0f || after > duration) continue
        val width = after - before
        if (width < largest) continue
        largest = width
        gap = ((before + 0.12f) * rate).roundToInt() until ((after - 0.12f) * rate).roundToInt()
    }
    return gap?.takeIf { hasOrukeetEdgeActivity(samples, it) }
}

internal val transcriptWord = Regex("[\\p{L}\\p{M}\\p{N}]+")

internal fun addOrukeetInteriorWords(primary: String, retry: String): String? {
    if (retry.length > LocalRecognizer.MAX_TRANSCRIPT_CHARS) return null
    val original = transcriptWord.findAll(primary).toList()
    val candidate = transcriptWord.findAll(retry).toList()
    val added = candidate.size - original.size
    if (added <= 0) return null

    var insertion = original.size
    while (insertion > 0 && original[insertion - 1].value.equals(candidate[insertion + added - 1].value, ignoreCase = true)) {
        insertion--
    }
    if (insertion < 2 || original.size - insertion < 2) return null
    // Align the retry around the insertion. Keep the primary wording and punctuation
    // even when the retry spells an earlier word differently.
    var otherDifferences = 0
    for (index in 0 until insertion) {
        if (original[index].value.equals(candidate[index].value, ignoreCase = true)) continue
        if (index < 2 || index >= insertion - 2 || ++otherDifferences > 1) return null
    }
    fun repeatsNeighbor(start: Int): Boolean =
        start >= 0 && start + added <= original.size && (0 until added).all { index ->
            original[start + index].value.equals(candidate[insertion + index].value, ignoreCase = true)
        }
    if (repeatsNeighbor(insertion - added) || repeatsNeighbor(insertion)) return null

    val offset = original[insertion].range.first
    val extraStart = candidate[insertion].range.first
    val extraEnd = candidate[insertion + added].range.first
    if (!primary[offset - 1].isWhitespace() || !retry[extraStart - 1].isWhitespace() ||
        !retry[extraEnd - 1].isWhitespace()
    ) return null
    val extra = retry.substring(extraStart, extraEnd)
    if (extra.length > LocalRecognizer.MAX_TRANSCRIPT_CHARS - primary.length) return null
    return primary.substring(0, offset) + extra + primary.substring(offset)
}

// Keep Parakeet's activation memory bounded and prefer pauses to a fixed cut through speech.
internal fun parakeetRanges(samples: FloatArray, span: IntRange = samples.indices): Sequence<IntRange> = sequence {
    val searchStart = AudioCapture.SAMPLE_RATE * 14
    val frame = AudioCapture.SAMPLE_RATE / 50
    var start = span.first
    val end = span.last + 1
    while (end - start > PARAKEET_MAX_SAMPLES) {
        var quietest = Double.POSITIVE_INFINITY
        var split = start + PARAKEET_MAX_SAMPLES
        val searchEnd = minOf(start + PARAKEET_MAX_SAMPLES, end - AudioCapture.SAMPLE_RATE)
        for (offset in start + searchStart..searchEnd - frame step frame) {
            val energy = samples.centeredFrameEnergy(offset, offset + frame)
            if (energy <= quietest) {
                quietest = energy
                split = offset + frame / 2
            }
        }
        yield(start until split)
        start = split
    }
    if (start < end) yield(start until end)
}

internal fun isolatedParakeetTailStart(samples: FloatArray, span: IntRange): Int? {
    val rate = AudioCapture.SAMPLE_RATE
    val frame = rate / 50
    val threshold = SpeechGate.DEFAULT_MINIMUM_RMS * SpeechGate.DEFAULT_MINIMUM_RMS
    val end = span.last + 1
    // Keep the original boundaries of recordings that the decoder splits.
    if (end - span.first > PARAKEET_MAX_SAMPLES) return null
    val searchStart = maxOf(span.first, end - 4 * rate)
    var burstStart = end
    var burstEnd = end
    var speechStart: Int? = null
    for (offset in (span.last / frame * frame) downTo span.first step frame) {
        if (speechStart == null && offset < searchStart) return null
        val frameEnd = minOf(offset + frame, end)
        if (samples.centeredFrameEnergy(offset, frameEnd) < (frameEnd - offset) * threshold) continue
        if (speechStart != null) {
            // Changing the tail can change recognition of earlier phrases across a pause.
            if (speechStart - frameEnd >= rate) return null
            speechStart = offset
        } else if (burstStart == end) {
            if (end - frameEnd < rate / 10) return null
            burstStart = offset
            burstEnd = frameEnd
        } else if (frameEnd == burstStart && burstEnd - offset <= 2 * frame) {
            burstStart = offset
        } else {
            if (burstStart - frameEnd < rate || frameEnd - span.first < rate) return null
            speechStart = offset
        }
    }
    return burstStart.takeIf { speechStart != null }
}

// A constant microphone offset must not turn a pause into speech.
private fun FloatArray.centeredFrameEnergy(start: Int, end: Int): Double {
    var sum = 0.0
    var energy = 0.0
    for (index in start until end) {
        val sample = this[index].toDouble()
        sum += sample
        energy += sample * sample
    }
    return (energy - sum * sum / (end - start)).coerceAtLeast(0.0)
}

internal fun orukeetRanges(
    samples: FloatArray,
    tolerateClicks: Boolean = true,
    span: IntRange = samples.indices,
    checkLeadingSpeech: ((IntRange) -> Boolean)? = null,
    checkpoint: () -> Unit = {},
): Sequence<IntRange> = sequence {
    var clauses = orukeetClauses(samples, span, tolerateClicks = false, checkpoint).iterator()
    if (!clauses.hasNext()) return@sequence
    var first = clauses.next()
    // Keep confirmed breaks. Extra cuts inside those clauses can cost words on microphone audio.
    if (tolerateClicks && first.last == span.last) {
        clauses = orukeetClauses(samples, span, tolerateClicks = true, checkpoint).iterator()
        first = clauses.next()
    }
    if (first.last < span.last && first.last - first.first < PARAKEET_MAX_SAMPLES && checkLeadingSpeech?.invoke(first) == false) {
        // An active sound before the speaker need not have its own decode.
        first = first.first..clauses.next().last
    }
    yieldAll(parakeetRanges(samples, first))
    while (clauses.hasNext()) yieldAll(parakeetRanges(samples, clauses.next()))
}

/** Direct preview sees the original capture in order. Only two clean breaks can close an interior clause. */
internal class OrukeetPreviewClauses {
    private val recent = FloatArray(PARAKEET_MAX_SAMPLES)
    private var origin = 0
    private var size = 0
    private var preparedThrough = 0
    // At most 7.68 MB of exact PCM comparisons, even for a fifteen-minute dictation.
    private var remaining = AudioCapture.SAMPLE_RATE * 120

    fun accept(chunk: FloatArray) {
        if (remaining == 0) return
        var from = 0
        while (from < chunk.size) {
            if (size == recent.size) {
                // Shift by whole seconds to preserve the decoder's 20 ms frame grid.
                val shift = ORUKEET_PREVIEW_SAMPLES
                recent.copyInto(recent, startIndex = shift)
                origin += shift
                size -= shift
            }
            val count = minOf(chunk.size - from, recent.size - size)
            chunk.copyInto(recent, size, from, from + count)
            size += count
            from += count
        }
    }

    fun next(): Pair<IntRange, FloatArray>? {
        val frame = AudioCapture.SAMPLE_RATE / 50
        val end = size - size % frame
        if (remaining == 0 || end == 0) return null
        // The first clause may merge after VAD. The last can still grow or split.
        val closed = orukeetClauses(recent, 0 until end, tolerateClicks = false) {}
            .drop(1).lastOrNull { it.last < end - 1 } ?: return null
        if (origin + closed.last < preparedThrough) return null
        preparedThrough = origin + closed.last + 1
        val count = closed.last + 1 - closed.first
        if (count > ORUKEET_PREVIEW_SAMPLES) return null
        if (count > remaining) {
            remaining = 0
            return null
        }
        remaining -= count
        return (origin + closed.first until preparedThrough) to recent.copyOfRange(closed.first, closed.last + 1)
    }
}

// A new decoder stream can choose a different language after an audible break.
private fun orukeetClauses(
    samples: FloatArray,
    span: IntRange,
    tolerateClicks: Boolean,
    checkpoint: () -> Unit,
): Sequence<IntRange> = sequence {
    val rate = AudioCapture.SAMPLE_RATE
    val frame = rate / 50
    val pause = rate * 9 / 10
    val clickPadding = pause / 3
    val activity = rate / 2
    var start = span.first
    var previousActiveEnd = start
    var secondActiveEnd = start
    var thirdActiveEnd = start
    var activeSamples = 0
    var split = 0
    var followingActivity = 0
    val endExclusive = span.last + 1
    for (offset in span step frame) {
        if ((offset - span.first) % rate == 0) checkpoint()
        val end = minOf(offset + frame, endExclusive)
        val count = end - offset
        if (samples.centeredFrameEnergy(offset, end) < count * ORUKEET_QUIET_RMS * ORUKEET_QUIET_RMS) continue
        // Bridge a brief burst in the middle of a pause, away from the edges of speech.
        val pauseStart = when {
            !tolerateClicks || split != 0 || offset - previousActiveEnd !in clickPadding until pause ->
                previousActiveEnd
            previousActiveEnd - secondActiveEnd - frame >= clickPadding && offset - secondActiveEnd >= pause ->
                secondActiveEnd
            secondActiveEnd - thirdActiveEnd - frame >= clickPadding && offset - thirdActiveEnd >= pause ->
                thirdActiveEnd
            else -> previousActiveEnd
        }
        val gap = offset - pauseStart
        // A longer gap already gets a boundary from the decoder's duration cap.
        if (activeSamples >= activity && gap in pause until PARAKEET_MAX_SAMPLES) {
            split = pauseStart + gap / 2
            followingActivity = 0
        }
        thirdActiveEnd = secondActiveEnd
        secondActiveEnd = previousActiveEnd
        previousActiveEnd = end
        activeSamples += count
        if (split != 0) {
            followingActivity += count
            if (followingActivity >= activity) {
                yield(start until split)
                start = split
                activeSamples = followingActivity
                split = 0
            }
        }
    }
    if (start < endExclusive) yield(start until endExclusive)
}

@WorkerThread
class SpeechLanguageDetector internal constructor(
    context: Context,
    private val spec: ModelSpec,
    tailPaddingFrames: Int,
    inferenceThreads: Int,
) : AutoCloseable {
    // On Huawei, two threads materially shortened detection for Tiny, Base and Small.
    constructor(context: Context, spec: ModelSpec, tailPaddingFrames: Int = -1) :
        this(context, spec, tailPaddingFrames, minOf(2, Runtime.getRuntime().availableProcessors()))

    private val lock = Any()
    private val repository = ModelRepository(context)
    private var lease: AutoCloseable? = null
    private var slotHeld = false
    private var detector: SpokenLanguageIdentification? = null
    private var voxDetector: VoxLinguaDetector? = null

    init {
        requireWorkerThread()
        require(spec.role == ModelRole.LANGUAGE_DETECTOR && spec.languageIdentification &&
                (spec.family == ModelFamily.WHISPER || spec.family == ModelFamily.VOXLINGUA)) {
            "Selected model cannot identify the spoken language"
        }
        try {
            RecognitionSlot.acquire()
            slotHeld = true
            lease = repository.acquire(spec)
            SpeechEngineCache.shared.makeRoom(context, DETECTOR_HEADROOM_BYTES + spec.totalBytes)
            if (spec.family == ModelFamily.VOXLINGUA) {
                voxDetector = openVoxLingua(repository, spec, inferenceThreads)
            } else {
                detector = SpokenLanguageIdentification(
                    config = SpokenLanguageIdentificationConfig(
                        whisper = SpokenLanguageIdentificationWhisperConfig(
                            encoder = repository.file(spec, "encoder.onnx").path,
                            decoder = repository.file(spec, "decoder.onnx").path,
                            tailPaddings = tailPaddingFrames,
                        ),
                        numThreads = inferenceThreads,
                    ),
                )
            }
        } catch (error: Throwable) {
            runCatching(::close).onFailure(error::addSuppressed)
            throw error
        }
    }

    internal fun prepareVoxLingua() = synchronized(lock) {
        requireWorkerThread()
        checkNotNull(voxDetector).prepare()
    }

    fun detect(samples: FloatArray): String? = synchronized(lock) {
        requireWorkerThread()
        voxDetector?.let {
            validateAudio(samples, ROUTING_FINAL_SAMPLES)
            return@synchronized it.detect(samples)
        }
        validateAudio(samples, AudioCapture.SAMPLE_RATE * 29)
        val identifier = checkNotNull(detector) { "Language detector is closed" }
        val stream = identifier.createStream()
        try {
            stream.acceptWaveform(samples, AudioCapture.SAMPLE_RATE)
            identifier.compute(stream).takeIf { it in spec.languages }
        } finally {
            stream.release()
        }
    }

    override fun close(): Unit = synchronized(lock) {
        requireWorkerThread()
        try {
            detector?.release()
            voxDetector?.close()
        } finally {
            detector = null
            voxDetector = null
            try {
                lease?.close()
                lease = null
            } finally {
                if (slotHeld) RecognitionSlot.release()
                slotHeld = false
            }
        }
    }
}

private fun openVoxLingua(repository: ModelRepository, spec: ModelSpec, threads: Int) =
    VoxLinguaDetector(repository.file(spec, "model.onnx"), repository.file(spec, "labels.txt"), spec.languages, threads)
