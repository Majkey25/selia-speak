package cz.localvoice.app

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.sqrt

class SpeechGate(
    private val minimumRms: Double = DEFAULT_MINIMUM_RMS,
    private val minimumSpeechMs: Int = 160,
    private val paddingMs: Int = DEFAULT_PADDING_MS,
) {
    internal data class Bounds(
        val audio: IntRange,
        val routingSamples: Int,
        val routingStart: Int = audio.first,
        val routingEndLimit: Int = Int.MAX_VALUE,
        val ordinaryOnset: Boolean = false,
    ) {
        fun trim(samples: FloatArray): FloatArray =
            if (audio.first == 0 && audio.last == samples.lastIndex) samples
            else samples.copyOfRange(audio.first, audio.last + 1)
    }

    init {
        require(minimumRms > 0 && minimumSpeechMs > 0 && paddingMs >= 0) {
            "Invalid speech gate configuration"
        }
    }

    fun trim(samples: FloatArray, sampleRate: Int): FloatArray = speechRange(samples, sampleRate).trim(samples)

    internal fun speechRange(samples: FloatArray, sampleRate: Int): Bounds =
        requireNotNull(findSpeechRange(samples, sampleRate)) { "No speech detected" }

    internal suspend fun findCapturedSpeechRange(samples: FloatArray): Bounds? {
        val job = currentCoroutineContext()[Job]
        return findSpeechRange(samples, AudioCapture.SAMPLE_RATE, checkpoint = job?.let { it::ensureActive })
    }

    internal fun languagePauseMidpoint(
        samples: FloatArray, sampleRate: Int, search: IntRange, checkpoint: () -> Unit,
    ): Int? {
        val frame = samplesPerFrame(sampleRate)
        val quietLimit = frame * minimumRms * minimumRms
        var longest = (LANGUAGE_PAUSE_MS / FRAME_MS - 1) * frame
        var quiet = 0
        var midpoint: Int? = null
        for (start in search.first..search.last + 1 - frame step frame) {
            checkpoint()
            val end = start + frame
            var sum = 0.0
            var energy = 0.0
            for (index in start until end) {
                val sample = samples[index].toDouble()
                sum += sample
                energy += sample * sample
            }
            // Use the same offset-independent energy as the speech gate.
            val centeredEnergy = energy - sum * sum / frame
            quiet = if (centeredEnergy < quietLimit) quiet + frame else 0
            if (quiet > longest) {
                longest = quiet
                midpoint = end - quiet / 2
            }
        }
        return midpoint
    }

    internal fun findSpeechRange(
        samples: FloatArray,
        sampleRate: Int,
        endExclusive: Int = samples.size,
        checkpoint: (() -> Unit)? = null,
        startInclusive: Int = 0,
    ): Bounds? {
        require(sampleRate > 0 && startInclusive >= 0 && endExclusive in 1..samples.size && startInclusive < endExclusive) {
            "Invalid audio"
        }
        val frames = SpeechFrames(samplesPerFrame(sampleRate), startSample = startInclusive)
        frames.accept(samples, endExclusive, checkpoint, startInclusive)
        frames.finishFrame()
        if (frames.speechStart < 0) return null
        val padding = paddingSamples(sampleRate, frames.quietOnset)
        val start = (frames.speechStart - padding).coerceAtLeast(startInclusive)
        val remaining = endExclusive - frames.lastActiveEnd
        val end = frames.lastActiveEnd + minOf(padding, remaining)
        // Extra tail audio can preserve a word but should not trigger another language check.
        val routingEnd = frames.lastActiveEnd + minOf(paddingSamples(sampleRate), remaining)
        return Bounds(start until end, routingEnd - start,
            ordinaryOnset = minimumRms == DEFAULT_MINIMUM_RMS && startInclusive == 0)
    }

    internal data class RoutedPrefix(
        val previewAudio: FloatArray,
        val languageOffset: Int,
        val quietWindow: IntRange? = null,
        val captureOffset: Int? = null,
    ) {
        val quiet: Boolean get() = quietWindow != null

        fun languageAudio(): FloatArray =
            if (languageOffset == 0) previewAudio else previewAudio.copyOfRange(languageOffset, previewAudio.size)

        suspend fun extendLanguageWindow(minimumSamples: Int, nextChunk: suspend () -> FloatArray?): RoutedPrefix? {
            val wanted = languageOffset + minimumSamples
            if (previewAudio.size >= wanted) return this
            val chunks = mutableListOf<FloatArray>()
            var size = previewAudio.size
            while (size < wanted) {
                val chunk = nextChunk() ?: return null
                chunks += chunk
                size += chunk.size
            }
            val extended = previewAudio.copyOf(size)
            var offset = previewAudio.size
            for (chunk in chunks) {
                chunk.copyInto(extended, offset)
                offset += chunk.size
            }
            return copy(previewAudio = extended)
        }
    }

    internal suspend fun readLanguagePrefix(sampleRate: Int, nextChunk: suspend () -> FloatArray?): FloatArray =
        readRoutedPrefix(sampleRate, nextChunk = nextChunk).languageAudio()

    internal suspend fun readRoutedPrefix(
        sampleRate: Int,
        recoverQuietPrefix: (suspend (FloatArray) -> Bounds?)? = null,
        prepareOpening: (suspend () -> Unit)? = null,
        acceptShortOpening: (suspend (FloatArray) -> Boolean)? = null,
        nextChunk: suspend () -> FloatArray?,
    ): RoutedPrefix {
        require(sampleRate > 0) { "Invalid sample rate" }
        val chunks = ArrayDeque<FloatArray>()
        val frameSize = samplesPerFrame(sampleRate)
        val frames = SpeechFrames(frameSize, watchQuiet = recoverQuietPrefix != null)
        val padding = paddingSamples(sampleRate)
        val previewLead = sampleRate * 2L
        // A quiet opening can precede the onset used to choose a language.
        val leadIn = previewLead + paddingSamples(sampleRate, quietOnset = true) + requiredFrames.toLong() * frameSize
        val context = sampleRate * 3L
        val shortContext = sampleRate * 2
        var size = 0
        var bufferStart = 0
        var prefixStart = -1
        var quietProbe = recoverQuietPrefix
        var prepare = prepareOpening
        var shortProbe = acceptShortOpening
        var quietContext = context
        fun copyFrom(first: Int): FloatArray {
            val audio = FloatArray(size - first)
            var skip = first - bufferStart
            var offset = 0
            for (chunk in chunks) {
                val start = minOf(skip, chunk.size)
                chunk.copyInto(audio, offset, start)
                skip -= start
                offset += chunk.size - start
            }
            return audio
        }
        while (prefixStart < 0 || size - (frames.speechStart - padding).coerceAtLeast(0) < context) {
            val chunk = nextChunk() ?: break
            if (chunk.isEmpty()) continue
            chunks.addLast(chunk)
            size += chunk.size
            if (prefixStart < 0) {
                frames.accept(chunk)
                if (frames.speechStart >= 0) {
                    prefixStart = (frames.speechStart - paddingSamples(sampleRate, frames.quietOnset)).coerceAtLeast(0)
                } else {
                    val tentativeStart = frames.quietSpeechStart
                    val recover = quietProbe
                    if (recover != null && tentativeStart >= 0 && size - tentativeStart >= quietContext) {
                        val first = (tentativeStart - sampleRate / 2).coerceAtLeast(bufferStart)
                        val audio = copyFrom(first)
                        val recovered = recover(audio)
                        if (recovered != null) {
                            return RoutedPrefix(audio, recovered.routingStart, quietWindow = first until size)
                        }
                        // A slow opening gets one longer window. Persistent noise cannot keep retrying.
                        if (quietContext == context) quietContext += context else quietProbe = null
                    }
                    val retain = if (quietProbe == null) leadIn else maxOf(leadIn, quietContext + sampleRate / 2)
                    while (size - bufferStart - chunks.first().size >= retain) {
                        bufferStart += chunks.removeFirst().size
                    }
                }
            }
            if (prefixStart >= 0 && !frames.quietOnset) {
                val count = size - prefixStart
                if (count in sampleRate until shortContext) {
                    prepare?.let { warmUp ->
                        prepare = null
                        warmUp()
                    }
                }
                val probe = shortProbe
                if (probe != null && count >= shortContext && count < context) {
                    shortProbe = null
                    if (probe(copyFrom(prefixStart).copyOf(shortContext))) break
                }
            }
        }
        if (prefixStart < 0) {
            frames.finishFrame()
            require(frames.speechStart >= 0) { "No speech detected" }
            prefixStart = (frames.speechStart - paddingSamples(sampleRate, frames.quietOnset)).coerceAtLeast(0)
        }
        val previewStart = (prefixStart - previewLead).coerceAtLeast(0).toInt()
        return RoutedPrefix(copyFrom(previewStart), prefixStart - previewStart, captureOffset = previewStart)
    }

    internal suspend fun readFinalLanguageWindow(
        prefix: FloatArray,
        sampleRate: Int,
        windowSamples: Int,
        nextChunk: suspend () -> FloatArray?,
    ): FloatArray? {
        require(sampleRate > 0 && windowSamples > 0) { "Invalid routing window" }
        val window = FloatArray(windowSamples)
        val frames = SpeechFrames(samplesPerFrame(sampleRate))
        var copied = 0
        var chunk = prefix
        val padding = paddingSamples(sampleRate)
        do {
            if (copied < windowSamples) {
                val count = minOf(windowSamples - copied, chunk.size)
                chunk.copyInto(window, copied, endIndex = count)
                copied += count
            }
            frames.accept(chunk)
            if (copied == windowSamples && frames.lastActiveEnd >= windowSamples - padding) return window
            chunk = nextChunk() ?: return null
        } while (true)
    }

    internal suspend fun awaitSpeech(sampleRate: Int, nextChunk: suspend () -> FloatArray?): Boolean {
        require(sampleRate > 0) { "Invalid sample rate" }
        val frames = SpeechFrames(samplesPerFrame(sampleRate))
        while (true) {
            // Stop can deliver a last, partial frame. The final transcription handles it.
            val chunk = nextChunk() ?: return false
            frames.accept(chunk)
            if (frames.speechStart >= 0) return true
        }
    }

    internal data class LocatedLanguageWindow(val start: Int, val samples: FloatArray)

    internal inner class PreviewLanguageWindow(
        sampleRate: Int, private val contextSamples: Int, private val retrySamples: Int = contextSamples,
    ) {
        private val frameSize = samplesPerFrame(sampleRate)
        private val pauseSamples = sampleRate * LANGUAGE_PAUSE_MS / 1_000
        private val frames = SpeechFrames(frameSize)
        private val frame = FloatArray(frameSize)
        private var samplesRead = 0
        private var paused = false
        private var window: FloatArray? = null
        private var windowStart = 0
        private var filled = 0
        private var required = contextSamples
        val checking: Boolean get() = window != null
        val pendingStart: Int? get() = windowStart.takeIf { checking }
        val canRetry: Boolean get() = required < retrySamples
        fun pendingAudio(): FloatArray? = window?.copyOf(filled + samplesRead % frameSize)?.also {
            frame.copyInto(it, filled, endIndex = samplesRead % frameSize)
        }

        fun resolve(retry: Boolean) {
            if (retry) required = retrySamples else window = null
        }

        fun accept(samples: FloatArray): LocatedLanguageWindow? {
            var ready: LocatedLanguageWindow? = null
            var from = 0
            while (from < samples.size) {
                val frameOffset = samplesRead % frameSize
                val count = minOf(frameSize - frameOffset, samples.size - from)
                frames.accept(samples, endExclusive = from + count, startInclusive = from)
                samples.copyInto(frame, frameOffset, from, from + count)
                samplesRead += count
                from += count
                if (samplesRead % frameSize != 0) continue

                val lastActive = frames.lastActiveEnd
                if (lastActive >= 0 && window == null && ready == null) {
                    if (samplesRead - lastActive >= pauseSamples) paused = true
                    if (paused && lastActive == samplesRead) {
                        paused = false
                        window = FloatArray(retrySamples)
                        windowStart = samplesRead - frameSize
                        filled = 0
                        required = contextSamples
                    }
                }
                val pending = window
                if (pending != null) {
                    val copied = minOf(frameSize, pending.size - filled)
                    frame.copyInto(pending, filled, endIndex = copied)
                    filled += copied
                    if (ready == null && filled >= required) {
                        ready = LocatedLanguageWindow(windowStart, pending.copyOf(required))
                    }
                }
            }
            return ready
        }
    }

    internal inner class PreviewPhrases(private val sampleRate: Int) {
        private val frameSize = samplesPerFrame(sampleRate)
        private val pause = sampleRate * 480 / 1_000
        private val minimum = sampleRate * 800 / 1_000
        private val maximum = sampleRate * 6
        private val leadIn = paddingSamples(sampleRate, quietOnset = true) + requiredFrames * frameSize.toLong()
        private val chunks = ArrayDeque<FloatArray>()
        private var frames = SpeechFrames(frameSize)
        private var size = 0
        private var bufferStart = 0
        private var consumed = 0
        private var shortPhrase: FloatArray? = null
        var lastSpan: IntRange? = null
            private set
        val hasSpeech: Boolean get() = frames.speechStart >= 0

        // A prebuffered language window can already contain speech after the first pause.
        fun acceptFirst(chunk: FloatArray): FloatArray? {
            for (start in chunk.indices step frameSize) {
                val frame = chunk.copyOfRange(start, minOf(start + frameSize, chunk.size))
                accept(frame)?.let { return it }
            }
            return null
        }

        fun accept(chunk: FloatArray): FloatArray? {
            if (chunk.isEmpty()) return null
            chunks.addLast(chunk)
            size += chunk.size
            frames.accept(chunk)
            if (!hasSpeech) {
                while (size - bufferStart - chunks.first().size >= leadIn) {
                    bufferStart += chunks.removeFirst().size
                }
                return null
            }
            val start = frames.speechStart
            val end = frames.lastActiveEnd
            if (size - end < pause && size - start < maximum) return null
            val padding = paddingSamples(sampleRate, frames.quietOnset)
            val phraseStart = (start - padding).coerceAtLeast(bufferStart)
            val phraseEnd = minOf(size, end + padding)
            val span = consumed + phraseStart until consumed + phraseEnd
            var skip = phraseStart - bufferStart
            val phrase = FloatArray(phraseEnd - phraseStart)
            var offset = 0
            for (pending in chunks) {
                val from = minOf(skip, pending.size)
                val count = minOf(pending.size - from, phrase.size - offset)
                pending.copyInto(phrase, offset, from, from + count)
                skip -= from
                offset += count
                if (offset == phrase.size) break
            }
            chunks.clear()
            frames = SpeechFrames(frameSize)
            consumed += size
            size = 0
            bufferStart = 0
            val previous = shortPhrase
            shortPhrase = null
            lastSpan = span.takeIf { previous == null && end - start >= minimum }
            if (previous != null) return previous + phrase
            if (end - start >= minimum) return phrase
            shortPhrase = phrase
            return null
        }
    }

    private inner class SpeechFrames(
        private val frameSize: Int, private val watchQuiet: Boolean = false, startSample: Int = 0,
    ) {
        private var position = startSample
        private var frameSamples = 0
        private var sum = 0.0
        private var energy = 0.0
        private var runFrames = 0
        private var quietRun = 0
        var quietSpeechStart = -1
            private set
        var speechStart = -1
            private set
        var lastActiveEnd = -1
            private set
        var quietOnset = false
            private set

        fun accept(
            samples: FloatArray,
            endExclusive: Int = samples.size,
            checkpoint: (() -> Unit)? = null,
            startInclusive: Int = 0,
        ) {
            var start = startInclusive
            while (start < endExclusive) {
                checkpoint?.invoke()
                val end = minOf(start + frameSize - frameSamples, endExclusive)
                for (index in start until end) {
                    val sample = samples[index].toDouble()
                    require(sample.isFinite()) { "Invalid audio samples" }
                    sum += sample
                    energy += sample * sample
                }
                val count = end - start
                frameSamples += count
                position += count
                start = end
                if (frameSamples == frameSize) finishFrame()
            }
        }

        fun finishFrame() {
            if (frameSamples == 0) return
            // Only the last 40 ms of an otherwise clear onset can use the lower threshold.
            val threshold = if (speechStart < 0 && runFrames >= relaxedFromFrame) onsetContinuationRms else minimumRms
            // A constant microphone offset does not contribute to speech energy.
            val mean = sum / frameSamples
            val rms = sqrt((energy / frameSamples - mean * mean).coerceAtLeast(0.0))
            if (watchQuiet && speechStart < 0 && quietSpeechStart < 0) {
                quietRun = if (rms >= QUIET_SPEECH_RMS) quietRun + 1 else 0
                if (quietRun >= requiredFrames) quietSpeechStart = position - frameSamples - (quietRun - 1) * frameSize
            }
            if (rms >= threshold) {
                runFrames++
                if (speechStart < 0) {
                    if (rms < minimumRms) quietOnset = true
                    if (runFrames >= requiredFrames) {
                        speechStart = position - frameSamples - (runFrames - 1) * frameSize
                    }
                }
                if (speechStart >= 0) lastActiveEnd = position
            } else {
                runFrames = 0
                if (speechStart < 0) quietOnset = false
            }
            frameSamples = 0
            sum = 0.0
            energy = 0.0
        }
    }

    private val requiredFrames = (minimumSpeechMs - 1) / FRAME_MS + 1
    private val relaxedFromFrame = (requiredFrames - 2).coerceAtLeast(3)
    private val onsetContinuationRms = minimumRms / sqrt(2.0)
    private fun paddingSamples(sampleRate: Int, quietOnset: Boolean = false): Int {
        // Energy alone cannot place the edges of a quiet utterance precisely.
        val padding = paddingMs.toLong() + if (quietOnset) QUIET_PADDING_MS else 0
        return (sampleRate * padding / 1_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
    private fun samplesPerFrame(sampleRate: Int) = (sampleRate * FRAME_MS.toLong() / 1_000).coerceAtLeast(1).toInt()

    internal companion object {
        const val DEFAULT_MINIMUM_RMS = 0.005
        const val DEFAULT_PADDING_MS = 120
        private const val FRAME_MS = 20
        private const val LANGUAGE_PAUSE_MS = 320
        private const val QUIET_PADDING_MS = 1_000
    }
}
