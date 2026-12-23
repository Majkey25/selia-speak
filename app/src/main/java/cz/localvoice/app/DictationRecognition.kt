package cz.localvoice.app

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal class ModelIntegrityException : IllegalStateException("Model integrity check failed")
internal class LanguageDetectorException(cause: Throwable) : IllegalStateException("Language detection failed", cause)

internal inline fun <T> withLanguageDetectorErrors(operation: () -> T): T = try {
    operation()
} catch (error: CancellationException) {
    throw error
} catch (error: ModelIntegrityException) {
    throw error
} catch (error: Exception) {
    throw LanguageDetectorException(error)
} catch (error: LinkageError) {
    throw LanguageDetectorException(error)
}

internal suspend fun transcribeRoutedAudio(
    span: IntRange, splitAt: Int?, decode: suspend (IntRange) -> RecognitionResult,
): RecognitionResult {
    val separated = try {
        splitAt?.takeIf { it > span.first && it <= span.last }?.let {
            val first = decode(span.first until it).text.trim()
            if (first.isEmpty()) return@let null
            val last = decode(it..span.last).text.trim()
            if (last.isNotEmpty() && first.length + last.length < LocalRecognizer.MAX_TRANSCRIPT_CHARS) {
                RecognitionResult("$first $last", null)
            } else null
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: RuntimeException) {
        // A failed optional split must leave the complete recording available.
        null
    }
    return separated ?: decode(span)
}

internal const val ROUTING_FINAL_SAMPLES = 10 * AudioCapture.SAMPLE_RATE
internal const val ROUTING_PREVIEW_RETRY_SAMPLES = 6 * AudioCapture.SAMPLE_RATE
private val unmatchedRouteSuffixSeconds = intArrayOf(4, 8)
private const val ROUTING_TAIL_SAMPLES = 6 * AudioCapture.SAMPLE_RATE
private const val VOX_TAIL_RETRY_SAMPLES = 8 * AudioCapture.SAMPLE_RATE
private const val MIN_ROUTING_TAIL_SAMPLES = 3 * AudioCapture.SAMPLE_RATE
internal const val VOX_MIN_ROUTING_TAIL_SAMPLES = 2 * AudioCapture.SAMPLE_RATE
private const val PARAKEET_SHORT_PAUSE_SPEECH_SAMPLES = 3 * AudioCapture.SAMPLE_RATE / 2
private const val VOX_OVERLAPPING_TAIL_SAMPLES = 3 * AudioCapture.SAMPLE_RATE
private const val PARAKEET_PREPARED_OPENING_SAMPLES = 5 * AudioCapture.SAMPLE_RATE
private const val VOX_ROUTING_PADDING_SAMPLES = 800 * AudioCapture.SAMPLE_RATE / 1_000
private const val ORUKEET_HANDOFF_LEAD_SAMPLES = 2 * AudioCapture.SAMPLE_RATE
private const val ORUKEET_OPENING_MS = 80
private const val ORUKEET_LOOKBACK_MS = 320
private val orukeetOpeningGate = SpeechGate(minimumSpeechMs = ORUKEET_OPENING_MS)

internal fun CapturedSpeech.unmatchedEndingAfterPause(opening: IntRange, end: Int, checkpoint: () -> Unit): IntRange? {
    val start = maxOf(opening.last + 1, end - ROUTING_TAIL_SAMPLES)
    val limit = end - VOX_MIN_ROUTING_TAIL_SAMPLES
    val gate = SpeechGate()
    val pause = gate.languagePauseMidpoint(samples, AudioCapture.SAMPLE_RATE, start until limit, checkpoint) ?: return null
    return gate.findSpeechRange(samples, AudioCapture.SAMPLE_RATE, endExclusive = end,
        startInclusive = pause, checkpoint = checkpoint)?.takeIf { it.routingSamples >= VOX_MIN_ROUTING_TAIL_SAMPLES }?.audio
}

/** The session dispatcher owns these leases. Each open native engine takes its own lease. */
internal class DictationModelFiles(
    private val acquireVerified: suspend (ModelSpec) -> AutoCloseable?,
) : AutoCloseable {
    private val speechVerification = Mutex()
    private val cleanupVerification = Mutex()
    private val leases = mutableMapOf<ModelSpec, AutoCloseable>()
    private var closed = false

    suspend fun verify(
        model: ModelSpec,
        acquire: suspend (ModelSpec) -> AutoCloseable? = acquireVerified,
    ) {
        val verification = if (model.role == ModelRole.SEMANTIC) cleanupVerification else speechVerification
        verification.withLock {
            if (closed) throw CancellationException()
            if (model !in leases) {
                val lease = acquire(model) ?: throw ModelIntegrityException()
                if (closed || !coroutineContext.isActive) {
                    lease.close()
                    throw CancellationException()
                }
                leases[model] = lease
            }
        }
    }

    override fun close() {
        closed = true
        leases.values.forEach(AutoCloseable::close)
        leases.clear()
    }
}

internal data class RecognitionChoice(val model: ModelSpec, val language: String?)

internal val ModelSpec.supportsPreparedBatchRouting: Boolean
    get() = id == ModelCatalog.ORUKEET_MODEL_ID || ModelCatalog.supportsRoutedBatchPreparation(id)

internal data class SessionRecognition(
    val choice: RecognitionChoice,
    val result: RecognitionResult?,
    val languageContextSamples: Int = 0,
    val requiresFinalLanguageCheck: Boolean = false,
    val splitAt: Int? = null,
    val bilingualLanguages: Pair<String, String>? = null,
    val confirmedSwitch: DictationRecognition.ConfirmedSwitch? = null,
    val confirmedLiveEnding: ConfirmedLiveEnding? = null,
    val warmFallback: RecognitionChoice? = null,
)

internal data class ConfirmedLiveEnding(
    val language: String,
    val span: IntRange,
    val samples: FloatArray,
    val continuousSpeech: Boolean = false,
) {
    fun matches(capture: FloatArray): Boolean = samples.isNotEmpty() &&
        span.first in capture.indices && span.last in capture.indices && span.last - span.first + 1 == samples.size &&
        samples.indices.all { capture[span.first + it] == samples[it] }
}

internal data class CapturedSpeech(val samples: FloatArray, val bounds: SpeechGate.Bounds) {
    fun trimmed(): FloatArray = bounds.trim(samples)

    fun matches(window: FloatArray): Boolean = bounds.routingSamples >= window.size &&
        window.indices.all { samples[bounds.routingStart + it] == window[it] }

    fun routingRange(detector: ModelSpec?): IntRange {
        val count = minOf(bounds.routingSamples, ROUTING_FINAL_SAMPLES)
        val padding = if (detector?.family == ModelFamily.VOXLINGUA && count >= AudioCapture.SAMPLE_RATE) {
            minOf(VOX_ROUTING_PADDING_SAMPLES, (ROUTING_FINAL_SAMPLES - count) / 2)
        } else 0
        val first = (bounds.routingStart - padding).coerceAtLeast(0)
        val end = minOf(bounds.routingStart + count + padding, samples.size, bounds.routingEndLimit)
        return first until end
    }
}

internal fun orukeetDecodeSpan(speech: CapturedSpeech, checkpoint: (() -> Unit)? = null): IntRange {
    val bounds = speech.bounds
    val cut = bounds.audio.first
    val rate = AudioCapture.SAMPLE_RATE
    if (!bounds.ordinaryOnset || cut != bounds.routingStart || cut < rate * ORUKEET_OPENING_MS / 1_000) {
        return bounds.audio
    }
    // A short voiced interval may precede the sustained onset that admitted the recording.
    val opening = orukeetOpeningGate.findSpeechRange(speech.samples, rate, endExclusive = cut, checkpoint = checkpoint,
        startInclusive = (cut - rate * ORUKEET_LOOKBACK_MS / 1_000).coerceAtLeast(0)) ?: return bounds.audio
    return opening.audio.first..bounds.audio.last
}

internal fun fastConformerDecodeSpan(speech: CapturedSpeech): IntRange {
    val bounds = speech.bounds
    val size = speech.samples.size
    // The CTC model is sensitive to context removed by trimming a short capture.
    return if (bounds.ordinaryOnset && size <= minOf(DEFAULT_OFFLINE_CHUNK_SAMPLES, bounds.routingEndLimit)) {
        speech.samples.indices
    } else bounds.audio
}

internal class DictationRecognition(
    private val context: Context,
    private val confirmTailSpeech: suspend (FloatArray, IntRange) -> Boolean = { audio, range ->
        val caller = coroutineContext
        supportsSpeechRetry(context.assets, audio, range, requireValidScore = true,
            requireSustainedSpeech = true, checkpoint = caller::ensureActive)
    },
    private val confirmEarlierSpeech: suspend (FloatArray, IntRange, Int) -> Boolean = { audio, range, cutoff ->
        val caller = coroutineContext
        supportsSpeechRetry(context.assets, audio, range, requireValidScore = true,
            requireSustainedSpeech = true, requireSpeechBefore = cutoff, checkpoint = caller::ensureActive)
    },
    private val restoreShortEnding: suspend (FloatArray, IntRange, Int) -> IntRange? = { audio, range, cutoff ->
        val caller = coroutineContext
        restoreSpeechExtent(context.assets, audio, range, onsetBefore = cutoff,
            minimumSamples = VOX_MIN_ROUTING_TAIL_SAMPLES, checkpoint = caller::ensureActive)
    },
    private val openRecognizer: (ModelSpec, String?) -> LocalRecognizer = { model, language ->
        LocalRecognizer(context, model, language)
    },
) {
    internal data class FinalRoute(
        val choice: RecognitionChoice,
        val splitAt: Int? = null,
        val bilingualLanguages: Pair<String, String>? = null,
        val retryEnding: ConfirmedEndingRetry? = null,
        val recoverOrukeetOpening: Boolean = false,
    )

    internal data class ConfirmedEndingRetry(val choice: RecognitionChoice, val span: IntRange, val pause: Int) {
        // The decoder can retain the quiet lead-in from the confirmed language pause.
        fun matches(clause: IntRange): Boolean =
            clause.last == span.last && (clause.first == span.first || clause.first == pause)
    }

    internal data class ConfirmedSwitch(
        val route: FinalRoute,
        val speech: CapturedSpeech,
        val config: SpeakConfig,
        val previewLanguage: String?,
    )

    internal data class EndingRetry(val choice: RecognitionChoice, val samples: FloatArray, val span: IntRange)

    val nativeWork: Mutex get() = recognitionWork

    fun selectModel(
        config: SpeakConfig, detected: String?, allowAutomaticFallback: Boolean = true, previewLanguage: String? = null,
    ): RecognitionChoice {
        val repository = ModelRepository(context)
        return SpeakSettings.selectRecognition(config, detected, allowAutomaticFallback, previewLanguage, repository::isInstalled)
    }

    fun allowsLiveCleanup(config: SpeakConfig, speech: ModelSpec): Boolean {
        val cleanup = SpeakSettings.semanticModel(config)
        if (speech.id == ModelCatalog.ORUKEET_MODEL_ID && SemanticEngine.usesCompactContextForTest(cleanup)) return true
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        return ModelCatalog.allowsLiveCleanup(speech, cleanup, memory.totalMem)
    }

    fun canCheckVoxLinguaWithBatchModel(toLoad: ModelSpec? = null): Boolean {
        val cache = SpeechEngineCache.shared
        // An idle copy of this model already takes its memory. Another idle model leaves before this one opens.
        if (toLoad != null) cache.release { it == toLoad }
        val missing = toLoad?.takeUnless(cache::holds)?.totalBytes ?: 0
        return SpeechEngineCache.freeMemoryBytes(context) >= DETECTOR_HEADROOM_BYTES + missing
    }

    suspend fun recognizeBatch(
        choice: RecognitionChoice,
        verifyModel: suspend (ModelSpec) -> Unit,
        awaitAudio: suspend (LocalRecognizer) -> CapturedSpeech?,
    ): SessionRecognition = nativeWork.withLock {
        transcribe(FinalRoute(choice), verifyModel, awaitAudio = awaitAudio)
    }

    // The preview worker holds nativeWork for this stream.
    suspend fun recognizeStreamingPreview(
        choice: RecognitionChoice,
        routedPrefix: SpeechGate.RoutedPrefix?,
        input: ReceiveChannel<ShortArray>,
        overflow: () -> Boolean,
        verifyModel: suspend (ModelSpec) -> Unit,
        config: SpeakConfig? = null,
        requiresFinalLanguageCheck: Boolean = false,
        finishDeferred: (suspend (LocalRecognizer, SessionRecognition) -> SessionRecognition)? = null,
        stillListening: suspend () -> Boolean = { true },
        stopPreviewAfterHandoff: (() -> Unit)? = null,
        publish: suspend (RecognitionResult) -> Unit,
    ): SessionRecognition {
        val contextSamples = routedPrefix?.let { it.previewAudio.size - it.languageOffset } ?: 0
        val incomplete = SessionRecognition(choice, null, contextSamples, requiresFinalLanguageCheck)
        suspend fun <T : Any> tryPreview(operation: suspend () -> T): T? = try {
            operation()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // The provisional route may change when Stop checks the full recording.
            if (routedPrefix == null) throw error
            null
        } catch (error: LinkageError) {
            if (routedPrefix == null) throw error
            null
        }

        val recognizer = tryPreview {
            verifyModel(choice.model)
            openSpeechModel(choice)
        } ?: return incomplete
        val quiet = routedPrefix?.quiet == true
        val fallback = config?.takeIf {
            it.livePreview && routedPrefix != null && !quiet && it.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID
        }?.let { laterLanguageFallback(it, choice) }?.takeIf { ModelRepository(context).isInstalled(it) }
        val alternateLanguages = fallback?.let { model ->
            config.routes.keys.filter { language ->
                language != choice.language && language in model.languages &&
                    (choice.model.manualLanguage || language !in choice.model.languages)
            }
        }.orEmpty()
        val pauseCheck = if (alternateLanguages.isNotEmpty()) {
            SpeechGate().PreviewLanguageWindow(
                AudioCapture.SAMPLE_RATE, VOX_MIN_ROUTING_TAIL_SAMPLES, ROUTING_PREVIEW_RETRY_SAMPLES,
            )
        } else null
        val czechRoute = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID.takeIf {
            stopPreviewAfterHandoff != null && choice.model.id == "zipformer-en-streaming" &&
                (fallback?.id == ModelCatalog.PARAKEET_V3_MODEL_ID || fallback?.id == ModelCatalog.ORUKEET_MODEL_ID) &&
                "cs" in alternateLanguages &&
                config.routes["cs"] == it
        }?.let(ModelCatalog::byId)
        var openingText = ""
        var czechAudio: FloatArray? = null
        var deferred = incomplete.copy(requiresFinalLanguageCheck = true)
        var needsFinalDecode = false
        suspend fun warmFallbackFor(language: String?): RecognitionChoice? {
            if (stopPreviewAfterHandoff == null) return null
            val eligible = fallback?.id == ModelCatalog.ORUKEET_MODEL_ID ||
                fallback?.id == ModelCatalog.PARAKEET_V3_MODEL_ID && config.routes[language] == fallback.id
            if (!eligible) return null
            return tryPreview { selectModel(config, language, previewLanguage = choice.language) }
                ?.takeIf { it.model == fallback && it.language == null }
        }
        suspend fun consume(detectContinuously: ((FloatArray) -> String?)? = null): SessionRecognition {
            val hold = detectContinuously?.let {
                ContinuousPreviewHold(checkNotNull(choice.language), alternateLanguages)
            }
            val stream = tryPreview { recognizer.openStream() } ?: return incomplete
            val streamed = stream.use streamUse@{
                if (BuildConfig.DEBUG && routedPrefix != null) {
                    observeRoutedRecognitionChoiceForTest?.invoke(choice)
                    Log.d("SeliaSpeakRouting", "preview model=${choice.model.id} language=${choice.language}")
                }
                var acceptedSamples = 0
                var openingBeforePause = ""
                var czechLeadIn: FloatArray? = null
                suspend fun publishOpening(partial: RecognitionResult) {
                    if (czechRoute != null && partial.text.isNotBlank()) openingText = partial.text
                    publish(partial)
                }
                suspend fun acceptPreview(samples: FloatArray): Boolean {
                    acceptedSamples += samples.size
                    hold?.observe(samples)
                    val checkingBefore = pauseCheck?.checking == true
                    val window = pauseCheck?.accept(samples)
                    val resumedAt = pauseCheck?.pendingStart
                    if (czechRoute != null && hold != null && !checkingBefore && resumedAt != null) {
                        // Recover the held tail only if the most recent voiced check still identified English.
                        openingBeforePause = if (hold.lastVoicedLanguage == choice.language) {
                            tryPreview { stream.partial().text }.orEmpty()
                        } else ""
                        val onset = resumedAt - (acceptedSamples - hold.window.size)
                        val padding = AudioCapture.SAMPLE_RATE * SpeechGate.DEFAULT_PADDING_MS / 1_000
                        // Quiet speech can begin before the first active frame used for language detection.
                        czechLeadIn = if (onset in padding..hold.window.size) {
                            hold.window.copyOfRange(onset - padding, onset)
                        } else null
                    }
                    if (window != null) {
                        if (!canCheckVoxLinguaWithBatchModel()) return false
                        val language = tryPreview {
                            coroutineContext.ensureActive()
                            val detected = if (detectContinuously != null) {
                                detectContinuously(window.samples)
                            } else {
                                val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
                                verifyModel(detector)
                                recognizer.checkLanguageWithVoxLingua(detector, window.samples)
                            }
                            detected.orEmpty()
                        }?.takeIf(String::isNotEmpty) ?: return false
                        coroutineContext.ensureActive()
                        if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "preview after pause language=$language samples=${window.samples.size}")
                        if (language != choice.language && (choice.model.manualLanguage || language !in choice.model.languages)) {
                            val confirmedAlternate = language in alternateLanguages &&
                                tryPreview { confirmTailSpeech(window.samples, window.samples.indices) } == true
                            if (confirmedAlternate && (pauseCheck.canRetry || fallback?.id == ModelCatalog.ORUKEET_MODEL_ID)) {
                                routedPrefix?.captureOffset?.let { offset ->
                                    val start = offset + window.start
                                    deferred = deferred.copy(confirmedLiveEnding =
                                        ConfirmedLiveEnding(language, start until start + window.samples.size, window.samples))
                                    if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting",
                                        "confirmed live ending language=$language start=$start samples=${window.samples.size}")
                                }
                            }
                            if (confirmedAlternate || !pauseCheck.canRetry) {
                                val leading = czechLeadIn
                                if (confirmedAlternate && language == "cs" && leading != null && openingText.isNotBlank()) {
                                    val remainder = acceptedSamples - window.start - window.samples.size
                                    // The detector window can end inside this capture chunk.
                                    if (remainder in 0..samples.size) {
                                        czechAudio = FloatArray(leading.size + window.samples.size + remainder).also { audio ->
                                            leading.copyInto(audio)
                                            window.samples.copyInto(audio, leading.size)
                                            samples.copyInto(audio, leading.size + window.samples.size, samples.size - remainder)
                                        }
                                        if (openingBeforePause.isNotBlank()) openingText = openingBeforePause
                                        if (fallback?.id == ModelCatalog.ORUKEET_MODEL_ID && stillListening()) {
                                            deferred = deferred.copy(warmFallback = warmFallbackFor(language))
                                        }
                                    }
                                }
                                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "preview suspended for language=$language")
                                return false
                            }
                            // A short window can mislabel real speech. Keep waiting for more context.
                            pauseCheck.resolve(retry = true)
                        } else {
                            pauseCheck.resolve(retry = false)
                        }
                    }
                    if (pauseCheck?.checking == true) {
                        // Keep the correct preview visible while the resumed speech is being classified.
                        hold?.clearLanguageVotes()
                        return tryPreview { stream.feed(samples) } != null
                    }
                    val partial = tryPreview { stream.accept(samples) } ?: return false
                    val activeHold = hold
                    if (activeHold == null) publishOpening(partial)
                    else {
                        var released: RecognitionResult? = null
                        val checked = tryPreview {
                            released = activeHold.approve(partial, stream.lastRawHypothesis()) { window ->
                                if (stillListening()) {
                                    check(canCheckVoxLinguaWithBatchModel())
                                    checkNotNull(detectContinuously)(window)
                                } else null
                            }
                        }
                        if (checked == null) return false
                        released?.let { publishOpening(it) }
                        if (activeHold.confirmedSwitch && stillListening() &&
                            tryPreview { confirmTailSpeech(activeHold.window, activeHold.window.indices) } == true) {
                            val language = activeHold.lastVoicedLanguage
                            val warm = warmFallbackFor(language)
                            val offset = routedPrefix?.captureOffset
                            val confirmed = if (warm?.model?.id == ModelCatalog.ORUKEET_MODEL_ID &&
                                choice.model.id == "zipformer-en-streaming" && offset != null && language != null) {
                                val through = offset + acceptedSamples
                                ConfirmedLiveEnding(language, through - activeHold.window.size until through,
                                    activeHold.window.copyOf(), continuousSpeech = true)
                            } else null
                            deferred = deferred.copy(warmFallback = warm, confirmedLiveEnding = confirmed)
                            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "preview suspended for continuous language change")
                            return false
                        }
                    }
                    return true
                }
                if (routedPrefix != null) {
                    val audio = routedPrefix.previewAudio
                    val openingEnd = routedPrefix.languageOffset + AudioCapture.SAMPLE_RATE
                    val remaining = if (choice.model.id == "zipformer-en-streaming" && !quiet && openingEnd < audio.size) {
                        // Show the opening words while Zipformer catches up with the buffered audio.
                        if (!acceptPreview(audio.copyOf(openingEnd))) return deferred
                        coroutineContext.ensureActive()
                        if (overflow()) return@streamUse null
                        audio.copyOfRange(openingEnd, audio.size)
                    } else audio
                    if (!acceptPreview(remaining)) return deferred
                }
                var normalized: FloatArray? = null
                for (chunk in input) {
                    coroutineContext.ensureActive()
                    if (overflow()) return@streamUse null
                    if (pauseCheck == null) {
                        val partial = tryPreview { stream.acceptPcm16(chunk, quiet) } ?: return incomplete
                        publish(partial)
                    } else {
                        val samples = chunk.normalizedPcm16(normalized)
                        normalized = samples
                        if (!acceptPreview(samples)) return deferred
                    }
                }
                coroutineContext.ensureActive()
                if (overflow()) return@streamUse null
                pauseCheck?.pendingAudio()?.let { audio ->
                    val caller = coroutineContext
                    // The stream received all samples. Reuse it only if its unchecked tail is noise.
                    if (tryPreview { isConfidentlyNonSpeech(context.assets, audio, audio.indices, caller::ensureActive) } != true) {
                        needsFinalDecode = true
                        return@streamUse null
                    }
                }
                if (quiet || overflow()) null else tryPreview { stream.finish() }
            }
            return incomplete.copy(result = streamed)
        }
        val englishPreview = recognizer.use {
            val result = if (choice.model.id == "zipformer-en-streaming" &&
                (fallback?.id == ModelCatalog.PARAKEET_V3_MODEL_ID || fallback?.id == ModelCatalog.ORUKEET_MODEL_ID) &&
                alternateLanguages.isNotEmpty() &&
                !quiet && canCheckVoxLinguaWithBatchModel() && stillListening()) {
                val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
                if (tryPreview { verifyModel(detector) } != null) {
                    recognizer.withVoxLinguaDetector(detector) { consume(it) }
                } else consume()
            } else consume()
            if (needsFinalDecode) {
                // Close the live stream and its language detector before the final route decodes.
                finishDeferred?.let { finalize -> tryPreview { finalize(recognizer, deferred) } } ?: deferred
            } else result
        }
        // The stream and detector must release their shared native slot before the next model opens.
        val resumed = czechAudio ?: return englishPreview
        val model = checkNotNull(czechRoute)
        val phrases = SpeechGate().PreviewPhrases(AudioCapture.SAMPLE_RATE)
        var phrase = phrases.acceptFirst(resumed)
        while (phrase == null && stillListening() && !overflow()) {
            val chunk = input.receiveCatching().getOrNull() ?: break
            phrase = phrases.acceptFirst(chunk.normalizedPcm16())
        }
        val audio = phrase ?: return englishPreview
        val verified = if (stillListening() && !overflow() && canCheckVoxLinguaWithBatchModel(model)) tryPreview {
            checkNotNull(stopPreviewAfterHandoff).invoke()
            verifyModel(model)
            if (!stillListening() || overflow()) return@tryPreview false
            coroutineScope {
                val verification = englishPreview.warmFallback?.let { warm ->
                    // Hash the fallback files while FastConformer produces the Czech preview.
                    async { tryPreview { verifyModel(warm.model) } != null }
                }
                val czechChoice = RecognitionChoice(model, "cs")
                openSpeechModel(czechChoice).use { czech ->
                    if (!stillListening() || overflow()) return@use
                    val ending = czech.transcribe(audio).text
                    if (ending.isNotBlank() && openingText.length + 1 + ending.length <= LocalRecognizer.MAX_TRANSCRIPT_CHARS &&
                        stillListening() && !overflow()) {
                        if (BuildConfig.DEBUG) {
                            observeRoutedRecognitionChoiceForTest?.invoke(czechChoice)
                            Log.d("SeliaSpeakRouting", "preview resumed model=${model.id} samples=${audio.size}")
                        }
                        publish(RecognitionResult("$openingText $ending", null))
                    }
                }
                verification?.await() ?: true
            }
        } else false
        return if (verified == true || englishPreview.warmFallback == null) englishPreview
        else englishPreview.copy(warmFallback = null)
    }

    // Keep an unverified tail out of the editor while the rolling window identifies its language.
    internal class ContinuousPreviewHold(
        private val opening: String, private val alternatives: List<String>,
    ) {
        private val rate = AudioCapture.SAMPLE_RATE
        val window = FloatArray(rate * 3 / 2)
        private val gate = SpeechGate()
        private data class Hypothesis(val through: Int, val raw: String, val result: RecognitionResult)

        private val pending = ArrayDeque<Hypothesis>()
        private var samplesRead = 0
        private var nextCheck = window.size
        private var lastSpeechCheck = 0
        private val votes = ArrayDeque<String?>()
        private var lastOpeningHypothesis: Hypothesis? = null
        private var lastCheckedHypothesis: Hypothesis? = null
        private var releasedThrough = 0
        private var releasedText: String? = null
        var confirmedSwitch = false
            private set
        var lastVoicedLanguage: String? = null
            private set

        fun clearLanguageVotes() = votes.clear()

        fun observe(samples: FloatArray) {
            val count = minOf(samples.size, window.size)
            window.copyInto(window, startIndex = count)
            samples.copyInto(window, window.size - count, startIndex = samples.size - count)
            samplesRead += samples.size
        }

        suspend fun approve(partial: RecognitionResult, raw: String, detect: suspend (FloatArray) -> String?): RecognitionResult? {
            confirmedSwitch = false
            lastCheckedHypothesis = lastCheckedHypothesis?.takeIf { it.raw == raw }
            fun stillPresent(older: Hypothesis): Boolean {
                if (older.through <= releasedThrough || older.through < samplesRead - 2 * window.size ||
                    older.raw.isBlank() || !raw.startsWith(older.raw)) return false
                val next = raw.getOrNull(older.raw.length)
                return next == null || next.isWhitespace() || next in ".?!,;:"
            }
            lastOpeningHypothesis = lastOpeningHypothesis?.takeIf(::stillPresent)
            pending.removeAll { !stillPresent(it) }
            pending.addLast(Hypothesis(samplesRead, raw, partial))
            if (samplesRead < nextCheck) return null
            nextCheck = samplesRead + window.size / 2
            // A language change may never produce new words in the old recognizer.
            if (votes.isEmpty() && partial.text == releasedText && samplesRead - lastSpeechCheck < 2 * window.size) return null
            val hasSpeech = gate.findSpeechRange(window, rate) != null
            val language = if (hasSpeech) {
                lastSpeechCheck = samplesRead
                detect(window).also { lastVoicedLanguage = it }
            } else null
            val alternate = language?.takeIf { it in alternatives }
            val approved = if (language == opening) {
                lastCheckedHypothesis = pending.last()
                lastOpeningHypothesis = pending.lastOrNull { it.through <= samplesRead - rate / 4 && stillPresent(it) }
                pending.lastOrNull { it.through <= samplesRead - rate / 2 && stillPresent(it) }
            } else {
                // A whole hypothesis that has remained unchanged since the English check is ready now.
                val earlier = lastCheckedHypothesis?.takeIf {
                    it.raw == raw && it.through <= samplesRead - rate / 2
                } ?: lastOpeningHypothesis
                lastCheckedHypothesis = null
                lastOpeningHypothesis = null
                earlier?.takeIf(::stillPresent)
            }?.also {
                releasedThrough = it.through
                releasedText = it.result.text
            }
            if (language == opening || !hasSpeech) clearLanguageVotes()
            else {
                votes.addLast(alternate)
                if (votes.size > 3) votes.removeFirst()
            }
            confirmedSwitch = alternate != null && votes.count { it == alternate } >= 2
            return approved?.result
        }
    }

    // The preview worker owns nativeWork so detection and preparation share one native slot.
    suspend fun prepareRoutedOrukeet(
        config: SpeakConfig,
        candidate: RecognitionChoice?,
        awaitWindow: suspend () -> FloatArray?,
        verifyModel: suspend (ModelSpec) -> Unit,
        detectLanguage: suspend (FloatArray) -> String?,
        verifyCandidate: suspend (ModelSpec) -> Unit,
        previewLanguage: String? = null,
        previewPrepared: (suspend (LocalRecognizer, FloatArray) -> Unit)? = null,
        finalAudio: suspend () -> CapturedSpeech,
    ): SessionRecognition? {
        suspend fun checkCandidate(model: ModelSpec): Boolean = try {
            verifyCandidate(model)
            true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The final route owns verification failures and installation changes.
            false
        }
        val rejectedCandidate = candidate?.model?.takeIf {
            it.id == ModelCatalog.ORUKEET_MODEL_ID && !checkCandidate(it)
        }
        val window = awaitWindow() ?: return null
        try {
            val detected = detectLanguage(window)
            // Stop can retry an unmatched opening if the completed recording has more speech.
            if (config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID &&
                window.size == ROUTING_FINAL_SAMPLES && detected !in config.routes) return null
            val choice = selectModel(config, detected, previewLanguage = previewLanguage)
            val checkEnding = window.size == ROUTING_FINAL_SAMPLES && laterLanguageFallback(config, choice) != null
            // A detector may need the same native slot as Orukeet to resolve the final route.
            if (choice.model.id != ModelCatalog.ORUKEET_MODEL_ID || checkEnding && previewPrepared == null) {
                val speech = finalAudio().takeIf { it.matches(window) } ?: return null
                val finalRoute = if (checkEnding || choice.model.id == ModelCatalog.PARAKEET_V3_MODEL_ID) {
                    val start = speech.bounds.routingStart
                    checkLaterLanguage(config, choice, previewLanguage, speech, start until start + window.size, detectLanguage)
                } else FinalRoute(choice)
                return SessionRecognition(finalRoute.choice, null, window.size, splitAt = finalRoute.splitAt,
                    bilingualLanguages = finalRoute.bilingualLanguages,
                    confirmedSwitch = finalRoute.takeIf { it.retryEnding != null }?.let {
                        ConfirmedSwitch(it, speech, config, previewLanguage)
                    })
            }
            if (choice.model == rejectedCandidate || !checkCandidate(choice.model)) return null
            return transcribe(FinalRoute(choice), verifyModel) { recognizer ->
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "prepared model=${choice.model.id} language=${choice.language}")
                try {
                    previewPrepared?.invoke(recognizer, window)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Publishing an optional preview cannot invalidate the prepared route.
                }
                // Release the provisional recognizer before Stop checks a possible language change.
                if (checkEnding) null else finalAudio().takeIf { it.matches(window) }
            }.takeIf { it.result != null }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // A preparation error may clear before Stop even when the final audio matches.
            return null
        }
    }

    suspend fun finish(
        config: SpeakConfig,
        preview: SessionRecognition?,
        overflow: Boolean,
        samples: FloatArray,
        bounds: SpeechGate.Bounds,
        verifyModel: suspend (ModelSpec) -> Unit,
        detectLanguage: (suspend (FloatArray) -> String?)? = null,
        previewLanguage: String? = null,
        quietWindow: IntRange? = null,
        checkedOpening: Pair<FloatArray, String?>? = null,
        confirmedBatchChange: ConfirmedLiveEnding? = null,
        retireLiveCleanup: suspend () -> Unit,
    ): SessionRecognition {
        val reusable = preview?.takeIf { it.result != null && !overflow }
        val retryEmptyEnglishStream = config.routingEnabled && bounds.ordinaryOnset &&
            bounds.audio.last - bounds.audio.first + 1 <= ROUTING_FINAL_SAMPLES &&
            reusable?.choice?.model?.id == "zipformer-en-streaming" &&
            reusable.choice.language == "en" && reusable.result?.text?.isBlank() == true
        val routingPreview = if (overflow && preview?.confirmedLiveEnding != null) {
            preview.copy(confirmedLiveEnding = null)
        } else preview
        val contextSamples = minOf(bounds.routingSamples, ROUTING_FINAL_SAMPLES)
        val englishFinalProbe = BuildConfig.DEBUG && parakeetEnglishFinalForTest &&
            config.routingEnabled && config.routes["en"] == "zipformer-en-streaming"
        fun useParakeet(choice: RecognitionChoice, wholeRecording: Boolean) =
            englishFinalProbe && wholeRecording && choice.language == "en" && choice.model.id == "zipformer-en-streaming"
        val confirmedRoute = preview?.confirmedSwitch?.takeIf {
            !overflow && config.routingEnabled && it.config == config && it.previewLanguage == previewLanguage &&
                it.speech.samples === samples && it.speech.bounds == bounds
        }?.route
        val checkLanguage = confirmedRoute == null && config.routingEnabled &&
            (preview == null || preview.requiresFinalLanguageCheck ||
                contextSamples - preview.languageContextSamples >= AudioCapture.SAMPLE_RATE)
        val speech = CapturedSpeech(samples, bounds)
        val detectorSpec = if (checkLanguage) ModelCatalog.byId(config.detectorModelId) else null
        val routingRange = if (checkLanguage) speech.routingRange(detectorSpec) else null
        if (confirmedRoute == null && routingRange == null && reusable != null && !retryEmptyEnglishStream &&
            !useParakeet(reusable.choice, reusable.splitAt == null && reusable.bilingualLanguages == null)
        ) return reusable

        return withContext(Dispatchers.Default) {
            nativeWork.withLock {
                val measure = BuildConfig.DEBUG && observeFinalTailForTest != null
                val routingStarted = if (measure) SystemClock.elapsedRealtime() else 0L
                val resolvedRoute = confirmedRoute ?: if (routingRange != null) {
                    suspend fun resolve(detect: suspend (FloatArray) -> String?) =
                        chooseFinalRoute(config, speech, routingRange, previewLanguage, detect,
                            streamingPreview = routingPreview, checkedOpening = checkedOpening,
                            confirmedBatchChange = confirmedBatchChange.takeUnless { overflow },
                            checkShortPauseWithoutPreview = preview == null && !overflow &&
                                previewLanguage == null && checkedOpening == null && quietWindow == null)
                    if (detectLanguage != null) resolve(detectLanguage) else {
                        val spec = requireNotNull(detectorSpec)
                        // Both final windows are independent inputs to the same detector.
                        val detector = withLanguageDetectorErrors {
                            verifyModel(spec)
                            coroutineContext.ensureActive()
                            SpeechLanguageDetector(context, spec)
                        }
                        AutoCloseable { withLanguageDetectorErrors(detector::close) }.use {
                            resolve { audio ->
                                withLanguageDetectorErrors { detector.detect(audio) }.also { language ->
                                    coroutineContext.ensureActive()
                                    if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "final detector language=$language")
                                }
                            }
                        }
                    }
                } else FinalRoute(preview?.choice ?: selectModel(config, null), preview?.splitAt, preview?.bilingualLanguages)
                val route = if (useParakeet(resolvedRoute.choice,
                        resolvedRoute.splitAt == null && resolvedRoute.bilingualLanguages == null)) {
                    val parakeet = requireNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V2_MODEL_ID))
                    resolvedRoute.copy(choice = RecognitionChoice(parakeet, "en"))
                } else resolvedRoute
                val choice = route.choice
                val reused = reusable?.takeIf { it.choice == choice && route.splitAt == null && route.bilingualLanguages == null }
                if (measure) Log.d("SeliaSpeakRouting", "final routing timing model=${choice.model.id} " +
                    "route_ms=${SystemClock.elapsedRealtime() - routingStarted} reused=${reused != null}")
                if (reused != null) {
                    if (!retryEmptyEnglishStream || !hasConfirmedSpeech(samples, bounds.audio)) return@withLock reused
                    // The live stream can return no words even though the retained speech decodes on a fresh stream.
                    val retry = try {
                        transcribe(route, verifyModel, measure = measure) { speech }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        return@withLock reused
                    } catch (_: LinkageError) {
                        return@withLock reused
                    }
                    if (retry.result?.text?.isNotBlank() != true) return@withLock reused
                    if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "recovered empty English stream")
                    return@withLock retry
                }
                if (config.semanticEnabled && !allowsLiveCleanup(config, choice.model)) retireLiveCleanup()
                val quiet = if (quietWindow != null && quietWindow.first < bounds.audio.first) {
                    try {
                        findConfirmedQuietSpeech(
                            context, samples, quietWindow.first, quietWindow.last + 1, openingEnd = bounds.audio.first,
                        )?.audio
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // The optional quiet recheck must not invalidate the ordinary speech range.
                        null
                    }
                } else null
                val decodeBounds = if (quiet != null) {
                    // The detector saw the original audio. Boost only the confirmed opening for decoding.
                    for (from in quiet step 4_096) {
                        coroutineContext.ensureActive()
                        samples.amplifyQuietAudio(from, minOf(from + 4_096, quiet.last + 1))
                    }
                    bounds.copy(audio = quiet.first..bounds.audio.last)
                } else orukeetHandoffBounds(bounds, preview, choice)
                val recoveryStart = bounds.audio.first.takeIf { quiet == null && decodeBounds != bounds }
                transcribe(route, verifyModel, measure = measure, recoveryStart = recoveryStart) {
                    CapturedSpeech(samples, decodeBounds)
                }
            }
        }
    }

    private fun orukeetHandoffBounds(
        bounds: SpeechGate.Bounds, preview: SessionRecognition?, choice: RecognitionChoice,
    ): SpeechGate.Bounds {
        if (preview?.choice?.model?.streaming != true || choice.model.id != ModelCatalog.ORUKEET_MODEL_ID) return bounds
        // The full capture retains the quiet opening even if the preview queue overflows.
        val start = (bounds.audio.first - ORUKEET_HANDOFF_LEAD_SAMPLES).coerceAtLeast(0)
        return bounds.copy(audio = start..bounds.audio.last)
    }

    // The preview worker holds nativeWork and closes the prepared model before any switch.
    suspend fun finishWithOpenModel(
        config: SpeakConfig,
        recognizer: LocalRecognizer,
        speech: CapturedSpeech,
        previewLanguage: String? = null,
        checkedOpening: Pair<FloatArray, String?>? = null,
        verifyDetector: (suspend (ModelSpec) -> Unit)? = null,
        preparedParakeetLanguage: String? = null,
        streamingPreview: SessionRecognition? = null,
        confirmedBatchChange: ConfirmedLiveEnding? = null,
        captureEndingRetry: ((EndingRetry) -> Unit)? = null,
        detectLanguage: (suspend (FloatArray) -> String?)? = null,
    ): SessionRecognition {
        val spec = requireNotNull(ModelCatalog.byId(config.detectorModelId))
        val range = speech.routingRange(spec)
        val measure = BuildConfig.DEBUG && observeFinalTailForTest != null
        val started = if (measure) SystemClock.elapsedRealtime() else 0L
        var detectorFailed = false
        suspend fun resolve(opening: Pair<FloatArray, String?>? = null, detect: suspend (FloatArray) -> String?): FinalRoute? = try {
            chooseFinalRoute(config, speech, range, previewLanguage, { audio ->
                try {
                    detect(audio)
                } catch (error: Exception) {
                    if (error is LanguageDetectorException || error is ModelIntegrityException) detectorFailed = true
                    throw error
                }
            },
                propagateDetectorFailure = true, checkedOpening = opening,
                streamingPreview = streamingPreview,
                confirmedBatchChange = confirmedBatchChange,
                preparedParakeetLanguage = preparedParakeetLanguage.takeIf { recognizer.spec.id == ModelCatalog.PARAKEET_V3_MODEL_ID })
        } catch (error: MissingLanguageRouteException) {
            if (!detectorFailed || streamingPreview == null || recognizer.spec.id != ModelCatalog.PARAKEET_V3_MODEL_ID ||
                error.configuredModelId != null) throw error
            // A failed edge check can leave the opening unassigned. Retry routing after releasing the warmed model.
            if (BuildConfig.DEBUG) {
                Log.d("SeliaSpeakRouting", "retrying route after a prepared Parakeet detector failure")
                observePreparedParakeetRetryForTest?.invoke()
            }
            null
        }
        val route = if (detectLanguage != null) resolve(detect = detectLanguage) else {
            val verify = requireNotNull(verifyDetector)
            recognizer.withVoxLinguaDetector(spec) { detect ->
                var verified = false
                resolve(checkedOpening) { audio ->
                    withLanguageDetectorErrors {
                        check(canCheckVoxLinguaWithBatchModel()) { "Insufficient memory for concurrent language detection" }
                        if (!verified) {
                            verify(spec)
                            verified = true
                        }
                        coroutineContext.ensureActive()
                        detect(audio).also { language ->
                            coroutineContext.ensureActive()
                            if (BuildConfig.DEBUG) {
                                val model = if (recognizer.spec.id == ModelCatalog.ORUKEET_MODEL_ID) "Orukeet" else recognizer.spec.id
                                Log.d("SeliaSpeakRouting", "final VoxLingua with $model open language=$language")
                            }
                        }
                    }
                }
            }
        }
        if (route == null) return checkNotNull(streamingPreview)
        val choice = route.choice
        val contextSamples = minOf(speech.bounds.routingSamples, ROUTING_FINAL_SAMPLES)
        if (detectorFailed && streamingPreview != null && !recognizer.spec.streaming) return streamingPreview
        val deferEndingRetry = route.retryEnding != null && (captureEndingRetry == null || choice.model != recognizer.spec)
        // Keep the preview choice for streaming-to-batch padding when Stop must open another model.
        if (streamingPreview != null && (deferEndingRetry || choice.model != recognizer.spec ||
                recognizer.spec.streaming && streamingPreview.choice != choice)) {
            // Confirmed language evidence survives a failed optional pause check.
            if (detectorFailed && route.bilingualLanguages == null) return streamingPreview
            return streamingPreview.copy(confirmedSwitch = ConfirmedSwitch(route, speech, config, previewLanguage))
        }
        if (deferEndingRetry || route.recoverOrukeetOpening && choice.model != recognizer.spec) {
            // Carry recovery evidence to Stop after the prepared recognizer releases its native slot.
            return SessionRecognition(choice, null, contextSamples,
                confirmedSwitch = ConfirmedSwitch(route, speech, config, previewLanguage))
        }
        if (choice.model != recognizer.spec) {
            if (measure) Log.d("SeliaSpeakRouting", "final model switch from=${recognizer.spec.id} to=${choice.model.id} " +
                "route_ms=${SystemClock.elapsedRealtime() - started}")
            return SessionRecognition(choice, null, contextSamples,
                splitAt = route.splitAt, bilingualLanguages = route.bilingualLanguages)
        }
        val routed = if (measure) SystemClock.elapsedRealtime() else 0L
        val decodeBounds = orukeetHandoffBounds(speech.bounds, streamingPreview, choice)
        val recoveryStart = speech.bounds.audio.first.takeIf { decodeBounds != speech.bounds }
        val result = transcribe(route, recognizer, speech.copy(bounds = decodeBounds),
            verifyDetector = verifyDetector, recoveryStart = recoveryStart, captureEndingRetry = captureEndingRetry)
        if (measure) Log.d("SeliaSpeakRouting", "final open model timing model=${choice.model.id} " +
            "route_ms=${routed - started} decode_ms=${SystemClock.elapsedRealtime() - routed}")
        return if (streamingPreview == null) result else result.copy(languageContextSamples = contextSamples)
    }

    internal suspend fun chooseFinalRoute(
        config: SpeakConfig,
        speech: CapturedSpeech,
        range: IntRange,
        previewLanguage: String?,
        detectLanguage: suspend (FloatArray) -> String?,
        propagateDetectorFailure: Boolean = false,
        streamingPreview: SessionRecognition? = null,
        checkedOpening: Pair<FloatArray, String?>? = null,
        preparedParakeetLanguage: String? = null,
        checkShortPauseWithoutPreview: Boolean = false,
        confirmedBatchChange: ConfirmedLiveEnding? = null,
    ): FinalRoute {
        val (samples, bounds) = speech
        val checked = checkedOpening?.takeIf { it.first.matchesPcm(samples, range) }
        val detected = if (checked == null) {
            detectLanguage(if (range == samples.indices) samples else samples.copyOfRange(range.first, range.last + 1))
        } else {
            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "reused final VoxLingua language=${checked.second}")
            checked.second
        }
        // A final Czech label cannot rule out speech in another language between the opening and Stop.
        fun batchChangeFor(czech: RecognitionChoice) = confirmedBatchChange?.takeIf {
            previewLanguage == "cs" && czech.language == "cs" &&
                czech.model.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID && bounds.ordinaryOnset &&
                it.span.first >= bounds.routingStart && it.span.last <= bounds.audio.last && it.matches(samples)
        }
        suspend fun retainedBatchChange(change: ConfirmedLiveEnding): FinalRoute? {
            val alternate = try {
                selectModel(config, change.language, previewLanguage = previewLanguage)
            } catch (_: MissingLanguageRouteException) {
                return null
            }
            if (alternate.model.id != ModelCatalog.ORUKEET_MODEL_ID || alternate.language != null ||
                !hasConfirmedSpeech(samples, change.span)) return null
            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "retained live batch language=${change.language} span=${change.span}")
            return FinalRoute(alternate, recoverOrukeetOpening = true)
        }
        if (detected !in config.routes && config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID &&
            bounds.routingSamples > ROUTING_FINAL_SAMPLES) {
            val end = minOf(bounds.routingStart + bounds.routingSamples, bounds.routingEndLimit, samples.size)
            if (end > range.last + 1) {
                val caller = coroutineContext
                val windows = sequence {
                    for (seconds in unmatchedRouteSuffixSeconds) {
                        yield((end - seconds * AudioCapture.SAMPLE_RATE until end) to "window_s=$seconds")
                    }
                    // Fixed windows can mix the last short utterance with the previous language.
                    speech.unmatchedEndingAfterPause(range, end, caller::ensureActive)?.let { yield(it to "after_pause") }
                }
                for ((window, source) in windows) {
                    val retry = try {
                        detectLanguage(samples.copyOfRange(window.first, window.last + 1))
                    } catch (error: LanguageDetectorException) {
                        if (propagateDetectorFailure) throw error
                        break
                    } catch (_: ModelIntegrityException) {
                        break
                    }
                    if (BuildConfig.DEBUG) {
                        Log.d("SeliaSpeakRouting", "unmatched route retry language=$retry opening=$detected $source")
                    }
                    if (retry in config.routes) {
                        val choice = selectModel(config, retry, previewLanguage = previewLanguage)
                        if (previewLanguage == null && retry != null) {
                            checkLanguageChangeAcrossPause(config, speech, detectLanguage, propagateDetectorFailure,
                                checkedEnding = window to retry)?.let { return it }
                        }
                        if (previewLanguage == null && preparedParakeetLanguage != null && preparedParakeetLanguage != retry) {
                            // Confirm both sides before letting the recovered suffix replace a prepared opening.
                            checkParakeetBilingualRoute(config, choice, speech, preparedParakeetLanguage, detectLanguage)
                                ?.let { return it }
                        }
                        checkParakeetBilingualRoute(config, choice, speech, previewLanguage ?: retry, detectLanguage)
                            ?.let { return it }
                        return batchChangeFor(choice)?.let { retainedBatchChange(it) } ?: FinalRoute(choice)
                    }
                }
            }
        }
        val opening = try {
            selectModel(config, detected, previewLanguage = previewLanguage)
        } catch (error: MissingLanguageRouteException) {
            val knownLanguage = previewLanguage ?: preparedParakeetLanguage
            if (error.configuredModelId != null || !config.routingFallbackOnLanguageChange ||
                config.detectorModelId != ModelCatalog.VOXLINGUA_MODEL_ID || knownLanguage !in config.routes) throw error
            val knownOpening = try {
                selectModel(config, knownLanguage, allowAutomaticFallback = false)
            } catch (_: MissingLanguageRouteException) {
                throw error
            }
            val leadingSamples = if (previewLanguage == null) PARAKEET_PREPARED_OPENING_SAMPLES else MIN_ROUTING_TAIL_SAMPLES
            val bilingual = checkParakeetBilingualRoute(config, knownOpening, speech, knownLanguage, detectLanguage,
                allowPause = false, leadingSamples = leadingSamples)
            if (bilingual != null) {
                val languages = bilingual.bilingualLanguages
                if (previewLanguage != null && languages != null) {
                    // Keep the edge route available if confirming or decoding the pause fails.
                    val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                    val split = confirmedLanguageSplit(speech, bounds.audio.first + leadingSamples,
                        end - MIN_ROUTING_TAIL_SAMPLES, languages.first, languages.second, detectLanguage)
                    if (split != null) return bilingual.copy(splitAt = split)
                }
                return bilingual
            }
            return previewLanguage?.let {
                recoverShortLanguageChange(config, knownOpening, speech, detectLanguage, propagateDetectorFailure)
            } ?: throw error
        }
        val liveEnding = streamingPreview?.takeIf { it.choice.model.streaming && it.choice.language == previewLanguage }
            ?.confirmedLiveEnding?.takeUnless { it.continuousSpeech }
        if (opening.model.id == ModelCatalog.ORUKEET_MODEL_ID && opening.language == null && bounds.ordinaryOnset &&
            previewLanguage != null && detected != previewLanguage && liveEnding != null && liveEnding.language == detected) {
            val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
            if (liveEnding.span.first in bounds.routingStart..(end - VOX_MIN_ROUTING_TAIL_SAMPLES) &&
                liveEnding.matches(samples)) {
                // A direct fallback choice has no language hint. Keep the confirmed pair for blank recovery.
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting",
                    "Orukeet recovery evidence opening=$previewLanguage ending=$detected span=${liveEnding.span}")
                return FinalRoute(opening, bilingualLanguages = previewLanguage to liveEnding.language)
            }
        }
        if (previewLanguage == null && preparedParakeetLanguage != null && preparedParakeetLanguage != opening.language) {
            // A longer provisional check can prepare Czech without supplying a trusted streaming preview hint.
            checkParakeetBilingualRoute(config, opening, speech, preparedParakeetLanguage, detectLanguage,
                allowPause = false, leadingSamples = PARAKEET_PREPARED_OPENING_SAMPLES)?.let { return it }
        }
        val matchingBatchChange = batchChangeFor(opening)
        val route = checkLaterLanguage(config, opening, previewLanguage, speech, range, detectLanguage,
            propagateDetectorFailure, streamingPreview, checkPausedBatchMiddle = matchingBatchChange == null)
        if (matchingBatchChange != null && route == FinalRoute(opening)) {
            retainedBatchChange(matchingBatchChange)?.let { return it }
        }
        if (checkShortPauseWithoutPreview && config.livePreview && opening.language != null && route == FinalRoute(opening)) {
            checkLanguageChangeAcrossPause(config, speech, detectLanguage, propagateDetectorFailure,
                checkedWholeLanguage = opening.language)?.let { return it }
        }
        return route
    }

    private suspend fun checkParakeetBilingualRoute(
        config: SpeakConfig,
        opening: RecognitionChoice,
        speech: CapturedSpeech,
        openingLanguage: String?,
        detectLanguage: suspend (FloatArray) -> String?,
        allowPause: Boolean = true,
        leadingSamples: Int = MIN_ROUTING_TAIL_SAMPLES,
    ): FinalRoute? {
        if (!config.routingFallbackOnLanguageChange || !config.livePreview || config.detectorModelId != ModelCatalog.VOXLINGUA_MODEL_ID ||
            openingLanguage == null || openingLanguage !in config.routes) return null
        val model = if (opening.model.id == ModelCatalog.PARAKEET_V3_MODEL_ID) opening.model
            else laterLanguageFallback(config, opening)?.takeIf { it.id == ModelCatalog.PARAKEET_V3_MODEL_ID } ?: return null
        if (openingLanguage !in model.languages || config.routes.keys.none { it != openingLanguage && it in model.languages }) return null
        val (samples, bounds) = speech
        val start = bounds.audio.first
        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
        if (bounds.audio.last + 1 - start > PARAKEET_MAX_SAMPLES) return null
        val caller = coroutineContext
        val gate = SpeechGate()
        val rate = AudioCapture.SAMPLE_RATE
        val split = if (allowPause) gate.languagePauseMidpoint(samples, rate,
            (start + VOX_MIN_ROUTING_TAIL_SAMPLES) until (end - VOX_MIN_ROUTING_TAIL_SAMPLES),
            caller::ensureActive) else null
        val window = MIN_ROUTING_TAIL_SAMPLES
        if (split == null && (end - start < leadingSamples + window ||
                SpeakSettings.automaticFallbackModel(config)?.id != model.id)) return null
        return try {
            if (split != null && detectLanguage(samples.copyOfRange(maxOf(start, split - ROUTING_TAIL_SAMPLES), split)) != openingLanguage) {
                return null
            }
            val lastRange = if (split != null) split until minOf(end, split + ROUTING_TAIL_SAMPLES)
                else (end - window) until end
            var last = detectLanguage(samples.copyOfRange(lastRange.first, lastRange.last + 1))
            if (split == null && last !in config.routes) {
                // Confirm a short unassigned label with more tail audio while leaving the opening disjoint.
                val retryStart = maxOf(start + leadingSamples, end - ROUTING_TAIL_SAMPLES)
                if (retryStart < lastRange.first) last = detectLanguage(samples.copyOfRange(retryStart, end))
            }
            if (last == openingLanguage || last !in config.routes || last !in model.languages) return null
            if (split == null && detectLanguage(samples.copyOfRange(start, start + leadingSamples)) != openingLanguage) return null
            val choice = if (model == opening.model) {
                if (split == null) selectModel(config, last, allowAutomaticFallback = false)
                opening
            } else selectModel(config, last, previewLanguage = openingLanguage)
            if (choice.model != model || model != opening.model && choice.language != null) return null
            if (split != null) {
                val localStart = split - MIN_ROUTING_TAIL_SAMPLES
                val localSpeech = if (localStart > start) gate.findSpeechRange(samples, rate, startInclusive = localStart,
                    endExclusive = split, checkpoint = caller::ensureActive) else null
                if (localSpeech != null && localSpeech.routingSamples >= PARAKEET_SHORT_PAUSE_SPEECH_SAMPLES) {
                    // The six-second window before the pause can mask a change that happened inside it.
                    suspend fun matchesEnding(from: Int): Boolean = try {
                        detectLanguage(samples.copyOfRange(from, split)) == last
                    } catch (_: LanguageDetectorException) {
                        false
                    } catch (_: ModelIntegrityException) {
                        false
                    }
                    val shortLead = localSpeech.routingSamples < VOX_MIN_ROUTING_TAIL_SAMPLES
                    val confirmed = if (!shortLead) matchesEnding(localStart) else {
                        // Require agreement in both windows when the speech before the pause is brief.
                        val shortStart = split - VOX_MIN_ROUTING_TAIL_SAMPLES
                        val shortSpeech = gate.findSpeechRange(samples, rate, startInclusive = shortStart,
                            endExclusive = split, checkpoint = caller::ensureActive)
                        shortSpeech != null && shortSpeech.routingSamples >= PARAKEET_SHORT_PAUSE_SPEECH_SAMPLES &&
                            matchesEnding(localStart) && matchesEnding(shortStart)
                    }
                    if (confirmed) {
                        checkParakeetBilingualRoute(config, opening, speech, openingLanguage, detectLanguage,
                            allowPause = false, leadingSamples = leadingSamples)?.let { edges ->
                            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting",
                                "Parakeet rejected pause sample=$split language=$last on both sides short_lead=$shortLead")
                            return edges
                        }
                    }
                }
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "Parakeet language pause sample=$split before=$openingLanguage after=$last")
                FinalRoute(choice, split)
            } else {
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "Parakeet language edges before=$openingLanguage after=$last")
                FinalRoute(choice.copy(language = null), bilingualLanguages = openingLanguage to checkNotNull(last))
            }
        } catch (_: LanguageDetectorException) {
            null
        } catch (_: ModelIntegrityException) {
            null
        } catch (_: MissingLanguageRouteException) {
            null
        }
    }

    private suspend fun recoverShortLanguageChange(
        config: SpeakConfig,
        opening: RecognitionChoice,
        speech: CapturedSpeech,
        detectLanguage: suspend (FloatArray) -> String?,
        propagateDetectorFailure: Boolean,
        allowOpeningOverlap: Boolean = false,
    ): FinalRoute? {
        val (samples, bounds) = speech
        val overlapsOpening = bounds.routingSamples > ROUTING_FINAL_SAMPLES
        if (overlapsOpening && (!allowOpeningOverlap ||
                bounds.routingSamples > ROUTING_FINAL_SAMPLES + VOX_MIN_ROUTING_TAIL_SAMPLES)) return null
        val fallback = laterLanguageFallback(config, opening)?.takeIf { it.id == ModelCatalog.ORUKEET_MODEL_ID } ?: return null
        if (!ModelRepository(context).isInstalled(fallback)) return null
        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
        val caller = coroutineContext
        val gate = SpeechGate()
        val start = bounds.routingStart
        val confirmedCzechOpening = allowOpeningOverlap && bounds.ordinaryOnset &&
            opening.model.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        suspend fun routeAfter(pause: Int?): FinalRoute? {
            val ending = if (pause != null) {
                val tail = gate.findSpeechRange(samples, AudioCapture.SAMPLE_RATE, startInclusive = pause, endExclusive = end,
                    checkpoint = caller::ensureActive)?.takeIf { it.routingSamples >= VOX_MIN_ROUTING_TAIL_SAMPLES } ?: return null
                // Check the start of the new utterance. A short suffix can lose the words that identify its language.
                tail.routingStart until minOf(tail.audio.last + 1, tail.routingStart + MIN_ROUTING_TAIL_SAMPLES)
            } else {
                if (!confirmedCzechOpening || overlapsOpening ||
                    end - start < 2 * MIN_ROUTING_TAIL_SAMPLES) return null
                end - MIN_ROUTING_TAIL_SAMPLES until end
            }
            val language = detectLanguage(samples.copyOfRange(ending.first, ending.last + 1))
            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "short route ending language=$language opening=${opening.language}")
            if (language == opening.language || language !in config.routes || language !in fallback.languages) return null
            if (!hasConfirmedSpeech(samples, ending)) return null
            if (overlapsOpening || pause == null) {
                val openingEnd = pause ?: start + MIN_ROUTING_TAIL_SAMPLES
                if (detectLanguage(samples.copyOfRange(start, openingEnd)) != opening.language ||
                    !hasConfirmedSpeech(samples, start until openingEnd)) return null
            }
            val choice = selectModel(config, language, previewLanguage = opening.language)
            if (choice.model != fallback || choice.language != null) return null
            if (pause == null) {
                val before = checkNotNull(opening.language)
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "Orukeet language edges before=$before after=$language")
                return FinalRoute(choice, bilingualLanguages = before to checkNotNull(language))
            }
            return FinalRoute(choice)
        }

        val earlyLimit = start + ROUTING_TAIL_SAMPLES
        val pauseLimit = end - VOX_MIN_ROUTING_TAIL_SAMPLES
        return try {
            val earlyPause = gate.languagePauseMidpoint(samples, AudioCapture.SAMPLE_RATE,
                (start + MIN_ROUTING_TAIL_SAMPLES) until minOf(earlyLimit, pauseLimit), caller::ensureActive)
            val earlyRoute = routeAfter(earlyPause)
            if (earlyRoute != null || !confirmedCzechOpening || !overlapsOpening) return earlyRoute

            // A later hesitation must not displace a confirmed language change.
            val latePause = gate.languagePauseMidpoint(samples, AudioCapture.SAMPLE_RATE,
                earlyLimit until pauseLimit, caller::ensureActive) ?: return null
            routeAfter(latePause)
        } catch (error: LanguageDetectorException) {
            if (propagateDetectorFailure) throw error
            null
        } catch (_: ModelIntegrityException) {
            null
        }
    }

    private fun laterLanguageFallback(config: SpeakConfig, opening: RecognitionChoice): ModelSpec? {
        val language = opening.language ?: return null
        if (!config.routingFallbackOnLanguageChange) return null
        val fallback = SpeakSettings.automaticFallbackModel(config) ?: return null
        return fallback.takeIf {
            language in it.languages && config.routes.keys.any { candidate ->
                candidate != language && candidate in it.languages &&
                    (opening.model.manualLanguage || candidate !in opening.model.languages)
            }
        }
    }

    private suspend fun checkLanguageChangeAcrossPause(
        config: SpeakConfig,
        speech: CapturedSpeech,
        detectLanguage: suspend (FloatArray) -> String?,
        propagateDetectorFailure: Boolean,
        checkedOpening: String? = null,
        checkedEnding: Pair<IntRange, String>? = null,
        pauseAfter: Int = 0,
        searchBeforeTail: Boolean = false,
        streamedOpening: Boolean = false,
        liveEnding: ConfirmedLiveEnding? = null,
        rejectedEnding: Pair<IntRange, String>? = null,
        restoreShortWindow: Boolean = false,
        checkedWholeLanguage: String? = null,
    ): FinalRoute? {
        if (config.detectorModelId != ModelCatalog.VOXLINGUA_MODEL_ID || !config.routingFallbackOnLanguageChange) return null
        val short = speech.bounds.routingSamples <= ROUTING_FINAL_SAMPLES
        if (checkedWholeLanguage == null) {
            if (short || config.livePreview && !streamedOpening) return null
        } else if (!short || !speech.bounds.ordinaryOnset) return null
        val fallback = SpeakSettings.automaticFallbackModel(config)?.takeIf { it.id == ModelCatalog.ORUKEET_MODEL_ID } ?: return null
        if (!ModelRepository(context).isInstalled(fallback)) return null
        val (samples, bounds) = speech
        val start = bounds.routingStart
        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, start + bounds.routingSamples)
        val caller = coroutineContext
        val gate = SpeechGate()
        val liveRetry = liveEnding?.takeIf { it.samples.size == ROUTING_PREVIEW_RETRY_SAMPLES }
        val searchEnd = if (liveRetry != null) {
            // The six-second retry can include quiet after the final voiced sample.
            if (liveRetry.span.first !in start..(end - VOX_MIN_ROUTING_TAIL_SAMPLES) ||
                liveRetry.span.last !in samples.indices) return null
            liveRetry.span.first
        } else end - VOX_MIN_ROUTING_TAIL_SAMPLES
        val searchStart = maxOf(start + MIN_ROUTING_TAIL_SAMPLES,
            (liveRetry?.span?.first ?: end) - ROUTING_TAIL_SAMPLES)
        fun pauseFrom(first: Int) = gate.languagePauseMidpoint(samples, AudioCapture.SAMPLE_RATE,
            first until searchEnd, caller::ensureActive)
        val pause = pauseFrom(maxOf(searchStart, pauseAfter))
            ?: (if (searchBeforeTail && pauseAfter > searchStart) pauseFrom(searchStart) else null)
            ?: return null
        fun utterance(first: Int, endExclusive: Int): SpeechGate.Bounds? =
            gate.findSpeechRange(samples, AudioCapture.SAMPLE_RATE, startInclusive = first, endExclusive = endExclusive,
                checkpoint = caller::ensureActive)

        val ending = utterance(pause, end) ?: return null
        if (liveRetry != null && liveRetry.span.first > ending.audio.last) return null
        if (liveRetry != null && liveRetry.span.last < ending.audio.last) {
            // Use the live frame grid to distinguish end padding from later speech.
            val voiced = SpeechGate(paddingMs = 0).findSpeechRange(samples, AudioCapture.SAMPLE_RATE,
                startInclusive = liveRetry.span.first, endExclusive = end, checkpoint = caller::ensureActive) ?: return null
            if (voiced.routingStart + voiced.routingSamples > liveRetry.span.last + 1) return null
        }
        val restored = if (ending.routingSamples < VOX_MIN_ROUTING_TAIL_SAMPLES) {
            if (!restoreShortWindow) return null
            // Confirm the earlier voice before counting any samples dropped by the energy gate.
            restoredShortEnding(samples, pause until end, ending.audio.first) ?: return null
        } else null
        val rejected = rejectedEnding?.first
        val endingSpan = if (rejected == null) restored ?: ending.audio else {
            if (rejected.first !in ending.audio || pause >= rejected.first) return null
            // Both energy windows can clip the same quiet onset. Start at the pause and let Silero verify the added samples.
            val first = if (ending.audio.first < rejected.first) ending.audio.first else pause
            first..maxOf(ending.audio.last, rejected.last)
        }
        if (rejected != null && !hasConfirmedSpeech(samples, endingSpan, onsetBefore = rejected.first)) return null
        return try {
            val reused = if (liveEnding != null) {
                val span = liveEnding.span
                if (span.first < pause || liveRetry == null && span.last >= end || !liveEnding.matches(samples)) return null
                span to liveEnding.language
            } else checkedEnding?.takeIf { it.first.first >= pause && it.first.last < end }
            val after = reused?.second ?: detectLanguage(samples.copyOfRange(endingSpan.first, endingSpan.last + 1))
            if (after == checkedOpening || after !in config.routes || after !in fallback.languages ||
                checkedEnding != null && after != checkedEnding.second ||
                rejectedEnding != null && after != rejectedEnding.second) return null
            val leading = utterance(if (checkedWholeLanguage != null) start else maxOf(start, pause - ROUTING_TAIL_SAMPLES), pause)
                ?.takeIf { it.routingSamples >= VOX_MIN_ROUTING_TAIL_SAMPLES } ?: return null
            val before = detectLanguage(leading.trim(samples))
            if (before == after || before !in config.routes || before !in fallback.languages ||
                checkedOpening != null && before != checkedOpening ||
                checkedWholeLanguage != null && checkedWholeLanguage != before && checkedWholeLanguage != after) return null
            // The matching live samples already passed this speech check during preview.
            if (liveEnding == null && rejected == null && restored == null &&
                !hasConfirmedSpeech(samples, reused?.first ?: endingSpan)) return null
            if (!hasConfirmedSpeech(samples, leading.audio)) return null
            val choice = selectModel(config, after, previewLanguage = before)
            if (choice.model != fallback || choice.language != null) return null
            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "language change across pause before=$before after=$after")
            if (BuildConfig.DEBUG && liveEnding != null) {
                Log.d("SeliaSpeakRouting", "confirmed late route from matching live samples language=$after")
            }
            if (BuildConfig.DEBUG && rejected != null) {
                Log.d("SeliaSpeakRouting", "confirmed late route from speech before rejected ending language=$after")
            }
            if (BuildConfig.DEBUG && restored != null) {
                Log.d("SeliaSpeakRouting", "confirmed late route from restored short ending language=$after")
            }
            if (checkedWholeLanguage != null) return FinalRoute(choice)
            // Offline retries require confirmation over the complete ending, not a reused suffix.
            val retrySpan = endingSpan.first..maxOf(endingSpan.last, ending.audio.last)
            val retry = ModelCatalog.byId(config.routes[after])
                ?.takeIf { it.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID && (streamedOpening || reused == null) }
                ?.takeIf { liveEnding == null || liveEnding.span.first in ending.audio && liveEnding.span.last in ending.audio }
                ?.let { ConfirmedEndingRetry(RecognitionChoice(it, after), retrySpan, pause) }
            if (BuildConfig.DEBUG) observeConfirmedPauseForTest?.invoke(pause, retry?.span, liveEnding != null)
            FinalRoute(choice, retryEnding = retry)
        } catch (error: LanguageDetectorException) {
            if (propagateDetectorFailure) throw error
            null
        } catch (_: ModelIntegrityException) {
            null
        } catch (_: MissingLanguageRouteException) {
            null
        }
    }

    private suspend fun checkLaterLanguage(
        config: SpeakConfig,
        opening: RecognitionChoice,
        previewLanguage: String?,
        speech: CapturedSpeech,
        openingRange: IntRange,
        detectLanguage: suspend (FloatArray) -> String?,
        propagateDetectorFailure: Boolean = false,
        streamingPreview: SessionRecognition? = null,
        checkPausedBatchMiddle: Boolean = false,
    ): FinalRoute {
        val unchanged = FinalRoute(opening)
        checkParakeetBilingualRoute(config, opening, speech, previewLanguage ?: opening.language, detectLanguage)?.let { return it }
        val language = opening.language ?: return unchanged
        if (previewLanguage != null && language != previewLanguage) return unchanged
        val vox = config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID
        val fallback = laterLanguageFallback(config, opening) ?: return unchanged
        if (!ModelRepository(context).isInstalled(fallback)) return unchanged
        val (samples, bounds) = speech
        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
        val checkCzechMiddle = checkPausedBatchMiddle && vox && config.livePreview && language == "cs" &&
            previewLanguage == language && bounds.ordinaryOnset &&
            opening.model.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID && fallback.id == ModelCatalog.ORUKEET_MODEL_ID
        var start = maxOf(openingRange.last + 1, end - ROUTING_TAIL_SAMPLES)
        val minimumTailSamples = if (vox) {
            VOX_MIN_ROUTING_TAIL_SAMPLES
        } else MIN_ROUTING_TAIL_SAMPLES
        val streamedContext = streamingPreview?.takeIf {
            previewLanguage == language && opening.model.streaming && it.choice == opening
        }?.languageContextSamples?.takeIf { it > 0 }
        val confirmedEnding = streamingPreview?.confirmedLiveEnding?.takeIf {
            vox && bounds.ordinaryOnset && streamedContext != null
        }
        val liveEnding = confirmedEnding?.takeUnless { it.continuousSpeech }
        if (end - start < minimumTailSamples && vox && streamedContext != null) {
            // A confirmed streaming opening lets a short ending overlap the final check, after the preview window.
            start = maxOf(bounds.routingStart + streamedContext, end - VOX_OVERLAPPING_TAIL_SAMPLES)
        }
        val caller = coroutineContext
        val gate = SpeechGate()
        val tail = if (end - start >= minimumTailSamples) {
            gate.findSpeechRange(samples, AudioCapture.SAMPLE_RATE, endExclusive = end,
                startInclusive = start, checkpoint = caller::ensureActive)
        } else null
        if (tail == null || tail.routingSamples < minimumTailSamples) {
            if (vox && config.livePreview && previewLanguage == language && !opening.model.streaming) {
                try {
                    recoverShortLanguageChange(config, opening, speech, detectLanguage, propagateDetectorFailure = false,
                        allowOpeningOverlap = true)?.let { return it }
                } catch (_: MissingLanguageRouteException) {
                    return unchanged
                }
            }
            if (checkCzechMiddle && bounds.routingSamples in
                (ROUTING_FINAL_SAMPLES + 1)..(ROUTING_FINAL_SAMPLES + VOX_MIN_ROUTING_TAIL_SAMPLES)) {
                confirmPausedBatchMiddle(config, speech, end - VOX_MIN_ROUTING_TAIL_SAMPLES, fallback,
                    detectLanguage, verifyCzechEdges = true)?.let { return it }
            }
            // Confirm both sides when the final window leaves too little of the second phrase.
            return checkLanguageChangeAcrossPause(config, speech, detectLanguage, propagateDetectorFailure,
                checkedOpening = language, streamedOpening = streamedContext != null,
                restoreShortWindow = !config.livePreview && bounds.ordinaryOnset) ?: unchanged
        }
        val liveParakeet = config.livePreview &&
            (opening.model.id == ModelCatalog.PARAKEET_V3_MODEL_ID || fallback.id == ModelCatalog.PARAKEET_V3_MODEL_ID)
        val canRetry = vox && start > openingRange.last && !liveParakeet
        val (tailLanguage, detected) = try {
            val audio = tail.trim(samples)
            if (BuildConfig.DEBUG) observeFinalTailForTest?.invoke(tail.routingSamples, audio.size)
            val label = detectLanguage(audio)
            val finalLanguage = if (canRetry && label !in config.routes) {
                // Keep the first three seconds out of the expanded ending window.
                val retryStart = maxOf(openingRange.first + MIN_ROUTING_TAIL_SAMPLES, end - VOX_TAIL_RETRY_SAMPLES)
                val retry = if (retryStart < tail.audio.first) {
                    gate.findSpeechRange(samples, AudioCapture.SAMPLE_RATE, endExclusive = end,
                        startInclusive = retryStart, checkpoint = { caller.ensureActive() })
                } else null
                if (retry != null && retry.audio.first < tail.audio.first) {
                    detectLanguage(retry.trim(samples)).also { retried ->
                        if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "late route retry language=$retried tail=$label")
                    }
                } else label
            } else label
            label to finalLanguage
        } catch (error: LanguageDetectorException) {
            if (propagateDetectorFailure) throw error
            return unchanged
        } catch (_: ModelIntegrityException) {
            return unchanged
        }
        if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "late route language=$detected opening=$language")
        if (detected == null || detected == language || detected !in config.routes || detected !in fallback.languages ||
            !opening.model.manualLanguage && detected in opening.model.languages) {
            if (detected !in config.routes && liveEnding?.samples?.size == ROUTING_PREVIEW_RETRY_SAMPLES) {
                checkLanguageChangeAcrossPause(config, speech, detectLanguage, propagateDetectorFailure,
                    checkedOpening = language, streamedOpening = true, liveEnding = liveEnding)?.let { return it }
            }
            if (!canRetry && detected != null && detected !in config.routes && config.livePreview && streamedContext != null &&
                opening.model.id == "zipformer-en-streaming" && fallback.id == ModelCatalog.ORUKEET_MODEL_ID &&
                confirmedEnding?.continuousSpeech == true && confirmedEnding.language != language &&
                confirmedEnding.language in config.routes && confirmedEnding.language in fallback.languages &&
                confirmedEnding.span.first >= bounds.routingStart + streamedContext && confirmedEnding.span.last < end &&
                confirmedEnding.matches(samples)) {
                // A matching live window has already passed multiple language checks and speech confirmation.
                val alternate = try {
                    selectModel(config, confirmedEnding.language, previewLanguage = language)
                } catch (_: MissingLanguageRouteException) {
                    null
                }
                if (alternate?.model == fallback && alternate.language == null) {
                    if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting",
                        "retained continuous language=${confirmedEnding.language} span=${confirmedEnding.span} tail=$detected")
                    return FinalRoute(alternate, bilingualLanguages = language to confirmedEnding.language)
                }
            }
            if (!canRetry || detected != language && detected in config.routes) return unchanged
            // An unassigned tail can start inside the second phrase, after the language pause.
            checkLanguageChangeAcrossPause(config, speech, detectLanguage, propagateDetectorFailure,
                checkedOpening = language, pauseAfter = tail.audio.first,
                searchBeforeTail = tailLanguage !in config.routes, streamedOpening = streamedContext != null)?.let { return it }
            if (checkCzechMiddle && detected == language && tailLanguage == language) {
                confirmPausedBatchMiddle(config, speech, minOf(openingRange.last + 1, tail.audio.first), fallback,
                    detectLanguage)?.let { return it }
            }
            // Confirm returning speech on audio outside the Czech window, even if the usual tail overlaps it.
            if (language == "en" && tailLanguage == language && opening.model.id == "zipformer-en-streaming" &&
                fallback.id == ModelCatalog.ORUKEET_MODEL_ID && liveEnding?.language == "cs" &&
                liveEnding.span.first >= bounds.routingStart && liveEnding.span.last < tail.audio.last &&
                liveEnding.matches(samples)) {
                val returned = if (liveEnding.span.last < tail.audio.first) tail else {
                    gate.findSpeechRange(samples, AudioCapture.SAMPLE_RATE, startInclusive = liveEnding.span.last + 1,
                        endExclusive = end, checkpoint = caller::ensureActive)
                }
                if (returned == null || returned.routingSamples < minimumTailSamples ||
                    !hasConfirmedSpeech(samples, returned.audio)) return unchanged
                val alternate = try {
                    if (returned !== tail && detectLanguage(returned.trim(samples)) != language) return unchanged
                    selectModel(config, liveEnding.language, previewLanguage = language)
                } catch (error: LanguageDetectorException) {
                    if (propagateDetectorFailure) throw error
                    return unchanged
                } catch (_: ModelIntegrityException) {
                    return unchanged
                } catch (_: MissingLanguageRouteException) {
                    return unchanged
                }
                if (alternate.model == fallback && alternate.language == null) {
                    if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting",
                        "retained live streaming language=${liveEnding.language} span=${liveEnding.span} return=${returned.audio}")
                    return FinalRoute(alternate)
                }
            }
            return unchanged
        }
        val lateChoice = try {
            selectModel(config, detected, previewLanguage = language)
        } catch (_: MissingLanguageRouteException) {
            return unchanged
        }
        if (lateChoice.language != null) return unchanged
        if (!hasConfirmedSpeech(samples, tail.audio)) {
            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "late route rejected: no confirmed speech")
            val live = liveEnding?.takeIf {
                it.samples.size != ROUTING_PREVIEW_RETRY_SAMPLES && it.language == detected &&
                    it.span.first <= tail.audio.last && it.span.last >= tail.audio.first
            }
            if (live == null) {
                if (!canRetry || !bounds.ordinaryOnset || tailLanguage != detected) return unchanged
                return checkLanguageChangeAcrossPause(config, speech, detectLanguage, propagateDetectorFailure,
                    checkedOpening = language, streamedOpening = streamedContext != null,
                    rejectedEnding = tail.audio to detected) ?: unchanged
            }
            // Stop's trimmed window can miss voiced samples from the same post-pause utterance.
            return checkLanguageChangeAcrossPause(config, speech, detectLanguage, propagateDetectorFailure,
                checkedOpening = language, streamedOpening = true, liveEnding = live) ?: unchanged
        }
        val split = if (lateChoice.model.family == ModelFamily.NEMOTRON) {
            confirmedLanguageSplit(speech, openingRange.last + 1, tail.audio.first, language, detected, detectLanguage)
        } else null
        val bilingualLanguages = if (vox && streamedContext != null && lateChoice.model.id == ModelCatalog.ORUKEET_MODEL_ID) {
            language to detected
        } else null
        return FinalRoute(lateChoice, split, bilingualLanguages)
    }

    private suspend fun confirmPausedBatchMiddle(
        config: SpeakConfig, speech: CapturedSpeech, end: Int, fallback: ModelSpec,
        detectLanguage: suspend (FloatArray) -> String?,
        verifyCzechEdges: Boolean = false,
    ): FinalRoute? {
        val (samples, bounds) = speech
        val caller = coroutineContext
        val rate = AudioCapture.SAMPLE_RATE
        val start = bounds.routingStart + VOX_MIN_ROUTING_TAIL_SAMPLES
        val gate = SpeechGate()
        fun pause(first: Int, last: Int) = gate.languagePauseMidpoint(samples, rate, first until last, caller::ensureActive)
        fun utterance(first: Int, last: Int) = gate.findSpeechRange(samples, rate,
            startInclusive = first, endExclusive = last, checkpoint = caller::ensureActive)
        suspend fun confirmsCzech(first: Int, last: Int): Boolean {
            val phrase = utterance(first, last) ?: return false
            val window = VOX_MIN_ROUTING_TAIL_SAMPLES
            val span = phrase.audio
            return phrase.routingSamples > window &&
                detectLanguage(samples.copyOfRange(span.first, span.first + window)) == "cs" &&
                detectLanguage(samples.copyOfRange(span.last + 1 - window, span.last + 1)) == "cs" &&
                hasConfirmedSpeech(samples, span)
        }

        // The middle language is diluted in the opening window and has already ended before the final Czech window.
        val anchor = pause(start, end) ?: return null
        val earlier = pause(start, anchor - VOX_MIN_ROUTING_TAIL_SAMPLES)
        val later = pause(anchor + VOX_MIN_ROUTING_TAIL_SAMPLES, end)
        val candidates = listOfNotNull(earlier?.let { it until anchor }, later?.let { anchor until it })
        val window = if (verifyCzechEdges) MIN_ROUTING_TAIL_SAMPLES else VOX_MIN_ROUTING_TAIL_SAMPLES
        for (between in candidates) {
            val middle = utterance(between.first, between.last + 1) ?: continue
            if (middle.routingSamples <= window) continue
            try {
                val language = detectLanguage(middle.trim(samples)) ?: continue
                if (language == "cs" || language !in config.routes || language !in fallback.languages) continue
                val confirmingStart = if (verifyCzechEdges) middle.audio.first else middle.audio.last + 1 - window
                if (detectLanguage(samples.copyOfRange(confirmingStart, confirmingStart + window)) != language ||
                    !hasConfirmedSpeech(samples, middle.audio)) continue
                if (verifyCzechEdges) {
                    // The short tail overlaps the usual opening check, so confirm both isolated Czech phrases.
                    val capturedEnd = minOf(bounds.audio.last + 1, bounds.routingEndLimit,
                        bounds.routingStart + bounds.routingSamples)
                    if (!confirmsCzech(bounds.routingStart, between.first) ||
                        !confirmsCzech(between.last + 1, capturedEnd)) continue
                }
                val choice = selectModel(config, language, previewLanguage = "cs")
                if (choice.model == fallback && choice.language == null) {
                    if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting",
                        "confirmed batch middle language=$language span=${middle.audio} czech_edges=$verifyCzechEdges")
                    return FinalRoute(choice, recoverOrukeetOpening = true)
                }
            } catch (_: LanguageDetectorException) {
                return null
            } catch (_: ModelIntegrityException) {
                return null
            } catch (_: MissingLanguageRouteException) {
                return null
            }
        }
        return null
    }

    private suspend fun hasConfirmedSpeech(samples: FloatArray, span: IntRange, onsetBefore: Int? = null): Boolean = try {
        if (onsetBefore == null) confirmTailSpeech(samples, span) else confirmEarlierSpeech(samples, span, onsetBefore)
    } catch (error: CancellationException) {
        throw error
    } catch (_: RuntimeException) {
        false
    } catch (_: LinkageError) {
        false
    }

    private suspend fun restoredShortEnding(samples: FloatArray, span: IntRange, cutoff: Int): IntRange? = try {
        restoreShortEnding(samples, span, cutoff)
    } catch (error: CancellationException) {
        throw error
    } catch (_: RuntimeException) {
        null
    } catch (_: LinkageError) {
        null
    }

    private suspend fun confirmedLanguageSplit(
        speech: CapturedSpeech,
        openingEnd: Int,
        tailStart: Int,
        openingLanguage: String,
        tailLanguage: String,
        detectLanguage: suspend (FloatArray) -> String?,
    ): Int? {
        val (samples, bounds) = speech
        val rate = AudioCapture.SAMPLE_RATE
        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
        val from = maxOf(openingEnd, tailStart - ROUTING_TAIL_SAMPLES, bounds.audio.first + MIN_ROUTING_TAIL_SAMPLES)
        val to = minOf(tailStart + rate / 2, end - MIN_ROUTING_TAIL_SAMPLES)
        val caller = coroutineContext
        val split = SpeechGate().languagePauseMidpoint(samples, rate, from until to, caller::ensureActive) ?: return null
        return try {
            // Confirm the transition at the proposed pause. The original detector windows can be seconds away.
            val before = maxOf(bounds.audio.first, split - ROUTING_TAIL_SAMPLES)
            val after = minOf(end, split + ROUTING_TAIL_SAMPLES)
            if (after - split < MIN_ROUTING_TAIL_SAMPLES) return null
            val beforeLabel = detectLanguage(samples.copyOfRange(before, split))
            val afterLabel = if (beforeLabel == openingLanguage) detectLanguage(samples.copyOfRange(split, after)) else null
            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "language pause sample=$split before=$beforeLabel after=$afterLabel")
            split.takeIf { beforeLabel == openingLanguage && afterLabel == tailLanguage }
        } catch (_: LanguageDetectorException) {
            null
        } catch (_: ModelIntegrityException) {
            null
        }
    }

    private suspend fun transcribe(
        route: FinalRoute,
        verifyModel: suspend (ModelSpec) -> Unit,
        measure: Boolean = false,
        recoveryStart: Int? = null,
        awaitAudio: suspend (LocalRecognizer) -> CapturedSpeech?,
    ): SessionRecognition {
        val choice = route.choice
        val started = if (measure) SystemClock.elapsedRealtime() else 0L
        verifyModel(choice.model)
        coroutineContext.ensureActive()
        val verified = if (measure) SystemClock.elapsedRealtime() else 0L
        var ending: EndingRetry? = null
        val primary = openSpeechModel(choice).use {
            val opened = if (measure) SystemClock.elapsedRealtime() else 0L
            val speech = awaitAudio(it) ?: return SessionRecognition(choice, null)
            val decoding = if (measure) SystemClock.elapsedRealtime() else 0L
            transcribe(route, it, speech, verifyDetector = verifyModel, recoveryStart = recoveryStart,
                captureEndingRetry = { retry -> ending = retry }).also {
                if (measure) Log.d("SeliaSpeakRouting", "final batch timing model=${choice.model.id} " +
                    "verify_ms=${verified - started} open_ms=${opened - verified} " +
                    "decode_ms=${SystemClock.elapsedRealtime() - decoding} " +
                    "gated_samples=${speech.bounds.audio.last - speech.bounds.audio.first + 1}")
            }
        }
        return recoverEmptyEnding(primary, ending, verifyModel)
    }

    // Both final paths release the primary recognizer before opening the alternate.
    suspend fun recoverEmptyEnding(
        primary: SessionRecognition,
        ending: EndingRetry?,
        verifyModel: suspend (ModelSpec) -> Unit,
    ): SessionRecognition {
        val original = primary.result ?: return primary
        val (alternateChoice, audio, span) = ending ?: return primary
        val recovered = try {
            verifyModel(alternateChoice.model)
            coroutineContext.ensureActive()
            openSpeechModel(alternateChoice).use {
                it.transcribe(audio, splitOrukeetAtPauses = false, span = span).text.trim()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return primary
        } catch (_: LinkageError) {
            return primary
        }
        if (recovered.isEmpty() || recovered.length >= LocalRecognizer.MAX_TRANSCRIPT_CHARS - original.text.length) return primary
        if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "recovered empty ending model=${alternateChoice.model.id}")
        return primary.copy(result = original.copy(text = "${original.text} $recovered"))
    }

    private suspend fun transcribe(
        route: FinalRoute,
        recognizer: LocalRecognizer,
        speech: CapturedSpeech,
        verifyDetector: (suspend (ModelSpec) -> Unit)? = null,
        recoveryStart: Int? = null,
        captureEndingRetry: ((EndingRetry) -> Unit)? = null,
    ): SessionRecognition {
        val (choice, splitAt, bilingualLanguages) = route
        val caller = coroutineContext
        caller.ensureActive()
        if (BuildConfig.DEBUG) observeBatchAudioForTest?.invoke(choice, speech)
        val span = when {
            splitAt == null && choice.model.id == ModelCatalog.ORUKEET_MODEL_ID -> orukeetDecodeSpan(speech, caller::ensureActive)
            splitAt == null && choice.model.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID -> fastConformerDecodeSpan(speech)
            choice.model.id == ModelCatalog.PARAKEET_V3_MODEL_ID && speech.bounds.ordinaryOnset &&
                speech.bounds.audio.first == speech.bounds.routingStart ->
                parakeetV3DecodeSpan(context.assets, speech.samples, speech.bounds.audio, caller::ensureActive)
            else -> speech.bounds.audio
        }
        val result = transcribeRoutedAudio(span, splitAt) { range ->
            val retry = route.retryEnding
            recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = range,
                recoverOrukeetOpeningAcrossPauses = route.recoverOrukeetOpening,
                recoverParakeetEdge = range == span && bilingualLanguages != null,
                onEmptyOrukeetEnding = if (retry != null && captureEndingRetry != null) { actual ->
                    if (retry.matches(actual)) captureEndingRetry(EndingRetry(retry.choice, speech.samples, actual))
                } else null)
        }
        val recovered = if (result.text.isBlank() && bilingualLanguages != null && verifyDetector != null) {
            // Orukeet may try extra lead-in first. Retry the split over the original speech range.
            val recoverySpan = recoveryStart?.let { maxOf(span.first, it)..span.last } ?: span
            recoverBlankBilingual(recognizer, speech.samples, recoverySpan, bilingualLanguages, verifyDetector, result)
        } else result
        return SessionRecognition(choice, recovered)
    }

    private suspend fun recoverBlankBilingual(
        recognizer: LocalRecognizer, samples: FloatArray, span: IntRange, languages: Pair<String, String>,
        verifyDetector: suspend (ModelSpec) -> Unit, original: RecognitionResult,
    ): RecognitionResult {
        val orukeet = recognizer.spec.id == ModelCatalog.ORUKEET_MODEL_ID
        val radius = VOX_MIN_ROUTING_TAIL_SAMPLES
        val minimumSide = if (orukeet) radius else MIN_ROUTING_TAIL_SAMPLES
        if (span.last - span.first + 1 !in 2 * minimumSide..PARAKEET_MAX_SAMPLES ||
            !canCheckVoxLinguaWithBatchModel()) return original
        val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val caller = coroutineContext
        val started = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
        return try {
            verifyDetector(detector)
            caller.ensureActive()
            var score = Float.NEGATIVE_INFINITY
            val split = recognizer.withVoxLinguaDetector(detector, onWinningScore = { score = it }) { detect ->
                val windows = mutableMapOf<Int, Pair<String?, Float>>()
                suspend fun label(start: Int): Pair<String?, Float> {
                    caller.ensureActive()
                    return windows.getOrPut(start) { detect(samples.copyOfRange(start, start + radius)) to score }
                }
                suspend fun findCut(minSide: Int): Int? {
                    val firstCut = span.first + minSide
                    val lastCut = span.last + 1 - minSide
                    // Rank at most 15 cuts by the weaker of the two expected language scores.
                    val step = maxOf(AudioCapture.SAMPLE_RATE / 4, (lastCut - firstCut + 13) / 14)
                    var bestCut: Int? = null
                    var bestScore = Float.NEGATIVE_INFINITY
                    for (cut in firstCut..lastCut step step) {
                        val (opening, openingScore) = label(cut - radius)
                        // The ending cannot raise the weaker score above the opening score.
                        if (opening != languages.first || openingScore <= bestScore) continue
                        val ending = label(cut)
                        if (ending.first != languages.second) continue
                        val confidence = minOf(openingScore, ending.second)
                        if (confidence > bestScore) {
                            bestScore = confidence
                            bestCut = cut
                        }
                    }
                    return bestCut
                }
                // A short second phrase can fit a detector window even when the usual cut range misses it.
                findCut(MIN_ROUTING_TAIL_SAMPLES) ?: if (orukeet) findCut(radius) else null
            } ?: return original
            if (!confirmTailSpeech(samples, span.first until split) ||
                !confirmTailSpeech(samples, split..span.last)) return original
            transcribeRoutedAudio(span, split) { range ->
                // An empty half keeps the original result without decoding the full range twice.
                if (range == span) original else recognizer.transcribe(samples, splitOrukeetAtPauses = false, span = range)
            }.also {
                if (BuildConfig.DEBUG && it.text.isNotBlank()) {
                    val model = if (orukeet) "Orukeet" else "Parakeet"
                    Log.d("SeliaSpeakRouting",
                        "$model recovered blank transcript sample=$split ms=${SystemClock.elapsedRealtime() - started}")
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            original
        } catch (_: LinkageError) {
            original
        }
    }

    // Waits while the dashboard prepares a cleanup model that cannot share memory with this speech model.
    suspend fun openSpeechModel(choice: RecognitionChoice): LocalRecognizer {
        while (true) {
            val seen = NativeModelGate.version
            try {
                return openSpeechModelNow(choice)
            } catch (_: CleanupPreparingException) {
                NativeModelGate.awaitChangeFrom(seen)
            }
        }
    }

    // Throws CleanupPreparingException instead of waiting.
    fun openSpeechModelNow(choice: RecognitionChoice): LocalRecognizer = try {
        openRecognizer(choice.model, choice.language.takeIf { choice.model.manualLanguage })
    } catch (error: LinkageError) {
        throw IllegalStateException("Local speech runtime could not be loaded", error)
    }

    companion object {
        private val recognitionWork = Mutex()
        @Volatile internal var parakeetEnglishFinalForTest = false
        @Volatile internal var observeBatchAudioForTest: ((RecognitionChoice, CapturedSpeech) -> Unit)? = null
        @Volatile internal var observeFinalTailForTest: ((Int, Int) -> Unit)? = null
        @Volatile internal var observeConfirmedPauseForTest: ((Int, IntRange?, Boolean) -> Unit)? = null
        @Volatile internal var observePreparedParakeetRetryForTest: (() -> Unit)? = null
        @Volatile internal var observeRoutedRecognitionChoiceForTest: ((RecognitionChoice) -> Unit)? = null
    }
}
