package cz.localvoice.app

import android.content.Context
import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

private const val QUIET_GAIN = 16f
private const val VAD_WINDOW = 512
private const val VAD_CONFIDENCE = 0.90f
private const val VAD_SPEECH_WINDOWS = 6
private const val VAD_RESTORED_ONSET_WINDOWS = 2
private val sustainedSpeechScores = VAD_CONFIDENCE.toRawBits()..1f.toRawBits()
private const val VAD_CONTEXT_SAMPLES = AudioCapture.SAMPLE_RATE / 2
private const val SHORT_QUIET_CAPTURE_SAMPLES = 2 * AudioCapture.SAMPLE_RATE
internal const val QUIET_SPEECH_RMS = SpeechGate.DEFAULT_MINIMUM_RMS / QUIET_GAIN
private const val TAIL_RECHECK_CONFIDENCE = 0.25f
private const val OPENING_PAUSE_WINDOWS = 28
private const val ORUKEET_RETRY_CONFIDENCE = 0.50f
private const val ORUKEET_RETRY_SPEECH_WINDOWS = 2
private const val TAIL_PAUSE_WINDOWS = 16
private const val MIN_TAIL_SAMPLES = AudioCapture.SAMPLE_RATE
private const val MAX_TAIL_SAMPLES = 3 * AudioCapture.SAMPLE_RATE
private const val TAIL_SEARCH_SAMPLES = 6 * AudioCapture.SAMPLE_RATE
private val quietEnergyGate = SpeechGate(minimumRms = QUIET_SPEECH_RMS)

internal fun amplifiedQuietSample(sample: Float): Float = (sample * QUIET_GAIN).coerceIn(-1f, 1f)

internal fun FloatArray.amplifyQuietAudio(from: Int = 0, end: Int = size) {
    var peak = 0f
    for (index in from until end) peak = maxOf(peak, abs(this[index]))
    val gain = minOf(QUIET_GAIN, 1f / peak)
    for (index in from until end) this[index] = (this[index] * gain).coerceIn(-1f, 1f)
}

internal fun openSpeechVad(assets: AssetManager): Vad = Vad(assets, VadModelConfig(
    sileroVadModelConfig = SileroVadModelConfig(model = "vad/silero_vad.int8.onnx", windowSize = VAD_WINDOW),
    sampleRate = AudioCapture.SAMPLE_RATE,
))

internal fun supportsSpeechRetry(
    assets: AssetManager, samples: FloatArray, range: IntRange, requireValidScore: Boolean = false,
    requireSustainedSpeech: Boolean = false,
    requireSpeechBefore: Int? = null,
    checkpoint: () -> Unit,
): Boolean = findSpeechEvidence(assets, samples, range, requireValidScore, requireSustainedSpeech,
    requireSpeechBefore, checkpoint = checkpoint) != null

internal fun restoreSpeechExtent(
    assets: AssetManager, samples: FloatArray, range: IntRange, onsetBefore: Int, minimumSamples: Int,
    checkpoint: () -> Unit,
): IntRange? = findSpeechEvidence(assets, samples, range, requireValidScore = true, requireSustainedSpeech = true,
    requireSpeechBefore = onsetBefore, minimumPaddedExtent = minimumSamples, checkpoint = checkpoint)

private fun findSpeechEvidence(
    assets: AssetManager, samples: FloatArray, range: IntRange, requireValidScore: Boolean,
    requireSustainedSpeech: Boolean, requireSpeechBefore: Int?, minimumPaddedExtent: Int? = null,
    checkpoint: () -> Unit,
): IntRange? {
    checkpoint()
    val vad = openSpeechVad(assets)
    val window = FloatArray(VAD_WINDOW)
    val end = range.last + 1
    val speechWindows = if (requireSustainedSpeech) VAD_SPEECH_WINDOWS else ORUKEET_RETRY_SPEECH_WINDOWS
    try {
        // Give quiet speech a second chance without carrying recurrent state between gains.
        for (gain in listOf(1f, QUIET_GAIN)) {
            vad.reset()
            var consecutive = 0
            var speechStart: Int? = null
            var speechEnd = range.first
            for (offset in range step VAD_WINDOW) {
                checkpoint()
                // A wider window can change Silero's state even when it adds only silence.
                if (requireSpeechBefore != null && speechStart == null && consecutive == 0 &&
                    offset + VAD_RESTORED_ONSET_WINDOWS * VAD_WINDOW > requireSpeechBefore) break
                for (index in window.indices) {
                    val position = offset + index
                    window[index] = if (position < end) (samples[position] * gain).coerceIn(-1f, 1f) else 0f
                }
                val confidence = vad.compute(window)
                if (!confidence.isFinite()) return range.takeUnless { requireValidScore }
                val speech = if (requireSustainedSpeech) {
                    // Compare encodings directly because Huawei logged a subthreshold score on acceptance.
                    confidence.toRawBits() in sustainedSpeechScores
                } else confidence >= ORUKEET_RETRY_CONFIDENCE
                consecutive = if (speech) consecutive + 1 else 0
                if (consecutive >= speechWindows) {
                    val onset = offset - (consecutive - 1) * VAD_WINDOW
                    val confirmedEnd = minOf(end, offset + VAD_WINDOW)
                    if (minimumPaddedExtent == null) return onset until confirmedEnd
                    // The run must cross the cropped onset. A separate earlier sound cannot extend the utterance.
                    if (speechStart == null && requireSpeechBefore != null && confirmedEnd <= requireSpeechBefore) continue
                    if (speechStart == null) speechStart = onset
                    speechEnd = confirmedEnd
                }
            }
            if (speechStart != null && minimumPaddedExtent != null) {
                val padding = AudioCapture.SAMPLE_RATE * SpeechGate.DEFAULT_PADDING_MS / 1_000
                val paddedStart = maxOf(range.first, speechStart - padding)
                val paddedEnd = minOf(end, speechEnd + padding)
                if (paddedEnd - paddedStart >= minimumPaddedExtent) return paddedStart until paddedEnd
            }
        }
        return null
    } finally {
        vad.release()
    }
}

internal fun parakeetV3DecodeSpan(
    assets: AssetManager, samples: FloatArray, span: IntRange, checkpoint: () -> Unit,
): IntRange {
    val pulse = isolatedParakeetTailStart(samples, span) ?: return span
    val prefix = SpeechGate().findSpeechRange(samples, AudioCapture.SAMPLE_RATE, endExclusive = pulse,
        checkpoint = checkpoint, startInclusive = span.first)?.audio ?: return span
    if (prefix.first != span.first || prefix.last >= span.last) return span
    val keep = prefix.last + 1
    checkpoint()
    val discardedEnd = span.last + 1
    return try {
        if (isConfidentlyNonSpeech(assets, samples, keep until discardedEnd, checkpoint)) span.first until keep else span
    } catch (error: CancellationException) {
        throw error
    } catch (_: RuntimeException) {
        span
    } catch (_: LinkageError) {
        span
    }
}

internal fun isConfidentlyNonSpeech(
    assets: AssetManager, samples: FloatArray, range: IntRange, checkpoint: () -> Unit,
): Boolean {
    val vad = openSpeechVad(assets)
    val end = range.last + 1
    try {
        val window = FloatArray(VAD_WINDOW)
        for (gain in listOf(1f, QUIET_GAIN)) {
            vad.reset()
            for (offset in range step VAD_WINDOW) {
                checkpoint()
                for (index in window.indices) {
                    val position = offset + index
                    window[index] = if (position < end) (samples[position] * gain).coerceIn(-1f, 1f) else 0f
                }
                // A single possibly voiced window is enough to preserve the original input.
                val confidence = vad.compute(window)
                if (!(confidence >= 0f && confidence < TAIL_RECHECK_CONFIDENCE)) return false
            }
        }
        return true
    } finally {
        vad.release()
    }
}

// The caller owns the captured PCM. Only confirmed speech is amplified for decoding.
internal suspend fun recoverQuietSpeech(context: Context, samples: FloatArray): SpeechGate.Bounds? {
    val retained = findConfirmedQuietSpeech(context, samples) ?: return null
    val caller = coroutineContext
    for (offset in samples.indices step VAD_WINDOW) {
        caller.ensureActive()
        for (index in offset until minOf(offset + VAD_WINDOW, samples.size)) {
            samples[index] = amplifiedQuietSample(samples[index])
        }
    }
    return retained
}

internal suspend fun findConfirmedQuietSpeech(
    context: Context, samples: FloatArray, from: Int = 0, end: Int = samples.size,
    openingEnd: Int? = null,
): SpeechGate.Bounds? {
    requireWorkerThread()
    val rate = AudioCapture.SAMPLE_RATE
    val caller = coroutineContext
    val bounds = quietEnergyGate.findSpeechRange(samples, rate, end, caller::ensureActive, from) ?: return null
    caller.ensureActive()
    val vad = openSpeechVad(context.assets)
    var consecutive = 0
    var confirmed: IntRange? = null
    val window = FloatArray(VAD_WINDOW)
    fun score(offset: Int, end: Int): Float {
        caller.ensureActive()
        for (index in window.indices) {
            val position = offset + index
            window[index] = if (position < end) amplifiedQuietSample(samples[position]) else 0f
        }
        return vad.compute(window)
    }
    fun rejects(start: Int, end: Int): Boolean {
        vad.reset()
        return (start until end step VAD_WINDOW).all { offset ->
            val windowEnd = minOf(offset + VAD_WINDOW, end)
            (offset until windowEnd).all { samples[it] == 0f } || score(offset, end) < TAIL_RECHECK_CONFIDENCE
        }
    }
    try {
        for (offset in from until end step VAD_WINDOW) {
            consecutive = if (score(offset, end) >= VAD_CONFIDENCE) consecutive + 1 else 0
            if (consecutive >= VAD_SPEECH_WINDOWS) {
                val onset = offset - (VAD_SPEECH_WINDOWS - 1) * VAD_WINDOW
                confirmed = onset until minOf(offset + VAD_WINDOW, end)
                break
            }
        }
        val speech = confirmed ?: return null
        val keepShortOnset = end - from <= SHORT_QUIET_CAPTURE_SAMPLES
        val original = boundsIncludingQuietSpeech(bounds, speech, end, keepShortOnset, from)
        if (openingEnd != null) {
            // Confirm against the same window as the preview, then follow that opening until a pause.
            val scanEnd = minOf(openingEnd, end + TAIL_SEARCH_SAMPLES)
            var lastSpeechEnd = speech.last + 1
            for (offset in lastSpeechEnd until scanEnd step VAD_WINDOW) {
                val windowEnd = minOf(offset + VAD_WINDOW, scanEnd)
                // Recurrent confidence can linger into a pause after the voice has stopped.
                if (score(offset, scanEnd) >= TAIL_RECHECK_CONFIDENCE && hasQuietEnergy(samples, offset, windowEnd)) {
                    lastSpeechEnd = windowEnd
                } else if (offset + VAD_WINDOW - lastSpeechEnd >= OPENING_PAUSE_WINDOWS * VAD_WINDOW) {
                    break
                }
            }
            val start = original.audio.first
            val boostEnd = minOf(scanEnd, lastSpeechEnd + VAD_CONTEXT_SAMPLES)
            if (start >= boostEnd) return null
            val routingStart = minOf(original.routingStart, boostEnd - 1)
            return SpeechGate.Bounds(start until boostEnd, boostEnd - routingStart, routingStart)
        }
        val originalEnd = original.audio.last + 1
        val tailStart = separatedQuietTail(samples, speech.last + 1, originalEnd)
        return if (tailStart != null && rejects(tailStart, originalEnd)) {
            val prefix = quietEnergyGate.findSpeechRange(samples, rate, tailStart, caller::ensureActive, from)
                ?.let { boundsIncludingQuietSpeech(it, speech, tailStart, keepShortOnset, from) }
            // Very quiet speech can still occur during the energy-based pause.
            prefix?.takeIf {
                val proposedEnd = it.audio.last + 1
                it.audio.first == original.audio.first && it.routingStart == original.routingStart &&
                    originalEnd - proposedEnd <= TAIL_SEARCH_SAMPLES && rejects(proposedEnd, tailStart)
            }?.copy(routingEndLimit = tailStart) ?: original
        } else original
    } finally {
        vad.release()
    }
}

private fun hasQuietEnergy(samples: FloatArray, start: Int, end: Int): Boolean {
    var energy = 0.0
    for (index in start until end) energy += samples[index] * samples[index]
    return energy >= (end - start) * QUIET_SPEECH_RMS * QUIET_SPEECH_RMS
}

private fun separatedQuietTail(samples: FloatArray, speechEnd: Int, end: Int): Int? {
    var tailEnd = 0
    var tailStart = 0
    var quietWindows = 0
    val firstWindow = maxOf(speechEnd, end - TAIL_SEARCH_SAMPLES)
    val lastWindow = (end - 1) / VAD_WINDOW * VAD_WINDOW
    for (offset in lastWindow downTo firstWindow step VAD_WINDOW) {
        val windowEnd = minOf(offset + VAD_WINDOW, end)
        if (hasQuietEnergy(samples, offset, windowEnd)) {
            if (quietWindows >= TAIL_PAUSE_WINDOWS) {
                return tailStart.takeIf { tailEnd - it >= MIN_TAIL_SAMPLES && end - it <= MAX_TAIL_SAMPLES }
            }
            if (tailEnd == 0) tailEnd = windowEnd
            tailStart = offset
            quietWindows = 0
        } else if (tailEnd != 0) {
            quietWindows++
        }
    }
    return null
}

internal fun boundsIncludingQuietSpeech(
    energy: SpeechGate.Bounds,
    speech: IntRange,
    sampleCount: Int,
    keepShortOnset: Boolean = false,
    startInclusive: Int = 0,
): SpeechGate.Bounds {
    val onset = (speech.first - VAD_CONTEXT_SAMPLES).coerceAtLeast(startInclusive)
    val energyStart = if (speech.first in energy.audio) energy.audio.first else onset
    // In short captures, trimming the opening can remove most of the first word.
    val first = if (keepShortOnset) minOf(energyStart, onset) else energyStart
    val tail = (speech.last + 1 + VAD_CONTEXT_SAMPLES).coerceAtMost(sampleCount)
    val end = if (speech.last > energy.audio.last) tail else energy.audio.last + 1
    val routingStart = maxOf(energyStart, onset)
    val routingEnd = maxOf(energy.routingStart + energy.routingSamples, tail).coerceAtMost(end)
    return SpeechGate.Bounds(first until end, routingEnd - routingStart, routingStart)
}
