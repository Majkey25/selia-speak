package cz.localvoice.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private fun alternating(index: Int, amplitude: Float): Float = if (index % 2 == 0) amplitude else -amplitude

private fun tone(size: Int, amplitude: Float): FloatArray = FloatArray(size) { alternating(it, amplitude) }

private fun FloatArray.fillTone(start: Int, endExclusive: Int, amplitude: Float) {
    for (index in start until endExclusive) this[index] = alternating(index, amplitude)
}

class SpeechGateTest {
    private val gate = SpeechGate()

    @Test fun shortFinalFramesUseTheirActualDuration() = runBlocking<Unit> {
        val rate = 16_000
        for (count in listOf(2_240, 2_242, 2_496, 2_559, 2_560)) {
            val samples = FloatArray(1_600) + tone(count, 0.1f)
            val bounds = gate.findSpeechRange(samples, rate)
            var remaining: FloatArray? = samples
            suspend fun nextChunk(): FloatArray? = remaining.also { remaining = null }
            if (count < 2_560) {
                assertNull(bounds, "Accepted $count samples")
                assertFailsWith<IllegalArgumentException> { gate.readLanguagePrefix(rate) { nextChunk() } }
            } else {
                assertTrue(bounds != null)
                assertContentEquals(samples, gate.readLanguagePrefix(rate) { nextChunk() })
            }
        }
        // 155 ms at 22,050 Hz needs 3,418 samples, partway through the eighth frame.
        val odd = SpeechGate(minimumSpeechMs = 155)
        assertNull(odd.findSpeechRange(tone(3_417, 0.1f), 22_050))
        assertTrue(odd.findSpeechRange(tone(3_418, 0.1f), 22_050) != null)
    }

    @Test fun capturedSpeechRangeMatchesTheOrdinaryGateAndStopsOnCancellation() = runBlocking<Unit> {
        val samples = FloatArray(24_001).apply { fillTone(3_200, 19_200, 0.02f) }
        assertEquals(gate.speechRange(samples, AudioCapture.SAMPLE_RATE), gate.findCapturedSpeechRange(samples))
        launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext().cancel()
            assertFailsWith<CancellationException> { gate.findCapturedSpeechRange(samples) }
        }.join()
    }

    @Test fun orukeetRetainsNearbySpeechWithoutChangingTheRoutingWindowOrDecodeEnd() {
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(24_000).apply {
            fillTone(8_960, 10_560, 0.02f)
            fillTone(12_480, 20_160, 0.02f)
        }
        val bounds = gate.speechRange(samples, rate)
        val capture = CapturedSpeech(samples, bounds)
        assertEquals(10_560 until 22_080, bounds.audio)
        assertEquals(7_040 until 22_080, orukeetDecodeSpan(capture))
        assertEquals(bounds.audio, capture.routingRange(null))
        assertEquals(bounds.audio, orukeetDecodeSpan(capture.copy(bounds = bounds.copy(ordinaryOnset = false))))
        val withIndependentOpening = bounds.copy(audio = 8_960 until 22_080)
        assertEquals(withIndependentOpening.audio, orukeetDecodeSpan(capture.copy(bounds = withIndependentOpening)))
    }

    @Test fun orukeetDoesNotRetainAClickOrAnIsolatedEarlierBurst() {
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(24_000).apply {
            fillTone(3_200, 4_800, 0.02f)
            fillTone(10_240, 10_560, 0.02f)
            fillTone(12_480, 20_160, 0.02f)
        }
        val bounds = gate.speechRange(samples, rate)
        assertEquals(bounds.audio, orukeetDecodeSpan(CapturedSpeech(samples, bounds)))
    }

    @Test fun fastConformerKeepsTheCompleteShortCaptureWithinAnOrdinarySpeechWindow() {
        val samples = FloatArray(DEFAULT_OFFLINE_CHUNK_SAMPLES).apply { fillTone(12_800, 40_000, 0.02f) }
        val bounds = gate.speechRange(samples, AudioCapture.SAMPLE_RATE)
        val capture = CapturedSpeech(samples, bounds)
        assertEquals(samples.indices, fastConformerDecodeSpan(capture))
        assertEquals(bounds.audio, fastConformerDecodeSpan(capture.copy(samples = samples.copyOf(samples.size + 1))))
        assertEquals(bounds.audio, fastConformerDecodeSpan(capture.copy(bounds = bounds.copy(ordinaryOnset = false))))
        assertEquals(bounds.audio, fastConformerDecodeSpan(capture.copy(bounds = bounds.copy(routingEndLimit = 44_800))))
    }

    @Test
    fun quietSpeechOutsideTheEnergyRangeStartsTheRoutingWindow() {
        val earlierNoise = SpeechGate.Bounds(0 until 16_000, 16_000)
        val quietSpeech = 240_000 until 244_000

        val bounds = boundsIncludingQuietSpeech(earlierNoise, quietSpeech, 260_000)

        assertEquals(232_000 until 252_000, bounds.audio)
        assertEquals(232_000 until 252_000, CapturedSpeech(FloatArray(260_000), bounds).routingRange(null))

        val fullRecording = SpeechGate.Bounds(0 until 260_000, 260_000)
        val retained = boundsIncludingQuietSpeech(fullRecording, quietSpeech, 260_000)
        assertEquals(fullRecording.audio, retained.audio)
        assertTrue(quietSpeech.last in CapturedSpeech(FloatArray(260_000), retained).routingRange(null))
    }

    @Test fun quietConfirmationRetainsEarlierDecoderContextWithoutMovingTheRoutingStart() {
        val energy = SpeechGate.Bounds(12_000 until 28_000, 16_000)
        val confirmed = 17_000 until 20_000
        val bounds = boundsIncludingQuietSpeech(energy, confirmed, 30_000, keepShortOnset = true)

        assertEquals(9_000 until 28_000, bounds.audio)
        assertEquals(12_000 until 28_000, CapturedSpeech(FloatArray(30_000), bounds).routingRange(null))
        assertEquals(energy.audio, boundsIncludingQuietSpeech(energy, confirmed, 50_000).audio)
    }

    @Test
    fun rejectsSilence() {
        assertFailsWith<IllegalArgumentException> {
            gate.trim(FloatArray(16_000), 16_000)
        }
    }

    @Test fun liveLanguageWindowStartsWithSpeechAfterAPause() {
        val rate = AudioCapture.SAMPLE_RATE
        val window = gate.PreviewLanguageWindow(rate, 2 * rate, 6 * rate)
        val resumed = tone(6 * rate, 0.12f)
        assertNull(window.accept(FloatArray(rate)))
        assertNull(window.accept(tone(rate, 0.03f)))
        assertFalse(window.checking)
        assertNull(window.accept(FloatArray(rate / 2)))
        assertFalse(window.checking)

        assertNull(window.accept(resumed.copyOfRange(0, 517)))
        assertTrue(window.checking)
        assertEquals(5 * rate / 2, window.pendingStart)
        val short = checkNotNull(window.accept(resumed.copyOfRange(517, 2 * rate + 319)))
        assertEquals(5 * rate / 2, short.start)
        assertContentEquals(resumed.copyOf(2 * rate), short.samples)
        assertTrue(window.checking)
        window.resolve(retry = true)
        val extended = checkNotNull(window.accept(resumed.copyOfRange(2 * rate + 319, resumed.size)))
        assertEquals(short.start, extended.start)
        assertContentEquals(resumed, extended.samples)
        window.resolve(retry = false)
        assertFalse(window.checking)
        assertNull(window.pendingStart)
        assertNull(window.accept(tone(rate, 0.12f)))
        assertFalse(window.checking)
    }

    @Test fun constantMicrophoneOffsetDoesNotHideTheActualSpeechOnset() {
        val rate = AudioCapture.SAMPLE_RATE
        val offset = 0.02f
        val speech = FloatArray(rate * 2) { index ->
            if (index in rate until rate * 3 / 2) {
                alternating(index, 0.012f)
            } else 0f
        }

        assertNull(gate.findSpeechRange(FloatArray(rate) { offset }, rate))
        assertEquals(gate.speechRange(speech, rate),
            gate.speechRange(FloatArray(speech.size) { speech[it] + offset }, rate))
    }

    @Test
    fun scanningAnAudioPrefixMatchesScanningASeparateCapture() {
        val prefix = FloatArray(5_001).apply { fillTone(320, 4_801, 0.01f) }
        val capture = prefix + floatArrayOf(Float.NaN)
        assertEquals(gate.speechRange(prefix, 16_000), gate.findSpeechRange(capture, 16_000, endExclusive = prefix.size))
    }

    @Test
    fun rejectsSeparatedNoiseBursts() {
        val samples = FloatArray(16_000)
        repeat(8) { burst ->
            val start = burst * 640
            samples.fillTone(start, start + 320, 0.1f)
        }

        assertFailsWith<IllegalArgumentException> {
            gate.trim(samples, 16_000)
        }
    }

    @Test fun longerRoutingWindowKeepsTheLeadInAndTheCompleteLastChunk() = runBlocking<Unit> {
        val opening = SpeechGate.RoutedPrefix(floatArrayOf(1f, 2f, 3f), languageOffset = 1, captureOffset = 11)
        val input = Channel<FloatArray>(3).apply {
            send(floatArrayOf(4f, 5f))
            send(floatArrayOf(6f, 7f, 8f))
            send(floatArrayOf(9f))
            close()
        }
        suspend fun nextChunk() = input.receiveCatching().getOrNull()

        val longer = checkNotNull(opening.extendLanguageWindow(5, ::nextChunk))
        assertEquals(11, longer.captureOffset)
        assertContentEquals(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f), longer.previewAudio)
        assertContentEquals(floatArrayOf(2f, 3f, 4f, 5f, 6f, 7f, 8f), longer.languageAudio())
        assertNull(longer.extendLanguageWindow(9, ::nextChunk))
        assertContentEquals(floatArrayOf(1f, 2f, 3f), opening.previewAudio)
    }

    @Test fun optionalShortOpeningKeepsAllBufferedSamplesAndCanDeferToTheUsualWindow() = runBlocking<Unit> {
        val rate = AudioCapture.SAMPLE_RATE
        val chunks = listOf(FloatArray(4_096)) + List(16) { tone(4_096, 0.1f) }
        suspend fun read(
            prepare: (suspend () -> Unit)? = null,
            probe: (suspend (FloatArray) -> Boolean)? = null,
        ): SpeechGate.RoutedPrefix {
            val input = ArrayDeque(chunks)
            return gate.readRoutedPrefix(rate, prepareOpening = prepare, acceptShortOpening = probe) {
                input.removeFirstOrNull()
            }
        }

        val original = read()
        var warmups = 0
        val prepared = read(prepare = { warmups++ })
        assertEquals(1, warmups)
        assertContentEquals(original.previewAudio, prepared.previewAudio)
        assertEquals(original.languageOffset, prepared.languageOffset)

        var preparations = 0
        var trials = 0
        val deferred = read(prepare = { preparations++ }) {
            assertEquals(1, preparations)
            trials++
            assertContentEquals(original.languageAudio().copyOf(rate * 2), it)
            false
        }
        assertEquals(1, preparations)
        assertEquals(1, trials)
        assertContentEquals(original.previewAudio, deferred.previewAudio)
        assertEquals(original.languageOffset, deferred.languageOffset)

        val accepted = read { true }
        assertEquals(original.languageOffset, accepted.languageOffset)
        assertTrue(accepted.languageAudio().size in rate * 2 until original.languageAudio().size)
        assertEquals(0, accepted.previewAudio.size % 4_096)
        assertContentEquals(original.previewAudio.copyOf(accepted.previewAudio.size), accepted.previewAudio)
    }

    @Test fun previewPublishesSeparatePhrasesAfterPauses() {
        val rate = AudioCapture.SAMPLE_RATE
        val preview = gate.PreviewPhrases(rate)
        val first = tone(rate, 0.05f)
        val second = tone(rate, 0.08f)
        val samples = FloatArray(rate * 9) + first + FloatArray(rate) + second + FloatArray(rate)
        val phrases = samples.indices.step(4_096).mapNotNull { start ->
            preview.accept(samples.copyOfRange(start, minOf(start + 4_096, samples.size)))?.also { phrase ->
                val span = checkNotNull(preview.lastSpan)
                assertContentEquals(samples.copyOfRange(span.first, span.last + 1), phrase)
            }
        }.toList()

        assertEquals(2, phrases.size)
        assertContentEquals(first, phrases[0].filter { it != 0f }.toFloatArray())
        assertContentEquals(second, phrases[1].filter { it != 0f }.toFloatArray())
        assertNull(preview.accept(FloatArray(rate)))

        val prebuffered = gate.PreviewPhrases(rate).acceptFirst(samples)
        assertContentEquals(phrases[0], prebuffered)
    }

    @Test fun previewMakesProgressWithoutAPauseAndKeepsAudioAcrossTheCut() {
        val rate = AudioCapture.SAMPLE_RATE
        val preview = gate.PreviewPhrases(rate)
        val samples = FloatArray(rate * 12 + 8_192) { alternating(it, 0.02f + it / 10_000_000f) }
        val phrases = samples.indices.step(4_096).mapNotNull { start ->
            preview.accept(samples.copyOfRange(start, minOf(start + 4_096, samples.size)))
        }.toList()

        assertEquals(2, phrases.size)
        val published = phrases[0] + phrases[1]
        assertContentEquals(samples.copyOf(published.size), published)
        assertTrue(published.size < samples.size)
    }

    @Test fun previewCarriesAShortPhraseIntoTheNextUpdate() {
        val rate = AudioCapture.SAMPLE_RATE
        val preview = gate.PreviewPhrases(rate)
        val short = tone(rate / 3, 0.05f)
        val next = tone(rate, 0.08f)
        assertNull(preview.accept(short + FloatArray(rate)))
        val combined = checkNotNull(preview.accept(next + FloatArray(rate)))
        assertContentEquals(short + next, combined.filter { it != 0f }.toFloatArray())
        assertNull(preview.lastSpan)
    }

    @Test
    fun trimsSilenceAroundContiguousSpeech() {
        val samples = FloatArray(32_000)
        samples.fillTone(8_000, 24_000, 0.1f)

        assertEquals(19_840, gate.trim(samples, 16_000).size)
    }

    @Test fun subrangeBoundsStayInRecordingCoordinates() {
        val rate = AudioCapture.SAMPLE_RATE
        val prefix = tone(3_201, 0.1f)
        val region = FloatArray(8_000).apply { fillTone(2_000, 5_800, 0.02f) }
        val samples = prefix + region + tone(4_000, 0.1f)
        val expected = gate.speechRange(region, rate)
        val actual = checkNotNull(gate.findSpeechRange(samples, rate, prefix.size + region.size, startInclusive = prefix.size))

        assertEquals((prefix.size + expected.audio.first)..(prefix.size + expected.audio.last), actual.audio)
        assertEquals(prefix.size + expected.routingStart, actual.routingStart)
        assertEquals(expected.routingSamples, actual.routingSamples)
    }

    @Test fun quieterFramesCanContinueAClearSpeechOnset() = runBlocking<Unit> {
        val samples = FloatArray(98_304)
        samples.fillTone(32_000, 33_920, 0.006f)
        samples.fillTone(33_920, 34_560, 0.004f)
        val input = Channel<FloatArray>(Channel.UNLIMITED)
        for (start in samples.indices step 4_096) input.send(samples.copyOfRange(start, minOf(start + 4_096, samples.size)))
        input.close()

        val expected = 14_080 until 52_480
        val bounds = gate.speechRange(samples, 16_000)
        assertEquals(expected, bounds.audio)
        assertEquals(22_400, bounds.routingSamples)
        val prefix = gate.readLanguagePrefix(16_000) { input.receiveCatching().getOrNull() }
        assertContentEquals(samples.copyOfRange(expected.first, 81_920), prefix)
    }

    @Test fun aShortBurstDoesNotLetQuietBackgroundStartSpeech() {
        val samples = tone(8_000, 0.004f)
        samples.fillTone(3_200, 4_160, 0.006f)

        assertFailsWith<IllegalArgumentException> { gate.trim(samples, 16_000) }
    }

    @Test
    fun rejectsInvalidSamples() {
        assertFailsWith<IllegalArgumentException> { gate.trim(FloatArray(1), 0) }
        assertFailsWith<IllegalArgumentException> { gate.trim(floatArrayOf(Float.NaN), 16_000) }
    }

    @Test fun routingWaitsForSpeechAfterLongSilenceAndLeavesLaterAudioInTheChannel() = runBlocking<Unit> {
        val input = Channel<FloatArray>(Channel.UNLIMITED)
        repeat(23) { input.send(FloatArray(3_840)) }
        input.send(tone(3_840, 0.002f))
        repeat(12) { input.send(tone(3_840, 0.1f)) }
        val continuation = FloatArray(3_840) { 0.2f }
        input.send(continuation)
        input.close()

        val routedPrefix = gate.readRoutedPrefix(16_000) { input.receiveCatching().getOrNull() }
        assertEquals(58_240, routedPrefix.captureOffset)
        val prefix = routedPrefix.languageAudio()
        assertEquals(48_000, prefix.size)
        assertEquals(46_080, prefix.count { abs(it) == 0.1f })
        assertContentEquals(tone(1_920, 0.002f) + tone(46_080, 0.1f), prefix)
        val beforeLanguageWindow = FloatArray(32_000).apply { fillTone(30_080, size, 0.002f) }
        assertContentEquals(beforeLanguageWindow + prefix, routedPrefix.previewAudio)
        assertSame(continuation, input.receive())
    }

    @Test fun stoppingEarlyUsesAnyAvailableSpeechAndRejectsAnEntirelySilentRecording() = runBlocking<Unit> {
        val silence = Channel<FloatArray>(1).apply {
            send(FloatArray(16_000))
            close()
        }
        assertFailsWith<IllegalArgumentException> { gate.readLanguagePrefix(16_000) { silence.receiveCatching().getOrNull() } }

        val phrase = tone(8_000, 0.1f)
        val short = Channel<FloatArray>(1).apply {
            send(phrase)
            close()
        }
        assertContentEquals(phrase, gate.readLanguagePrefix(16_000) { short.receiveCatching().getOrNull() })
    }

    @Test fun confirmedQuietPreviewKeepsTheOriginalRecordingAndLaterChunks() = runBlocking<Unit> {
        val rate = AudioCapture.SAMPLE_RATE
        val quiet = tone(rate / 4, 0.001f)
        val chunks = ArrayDeque(List(24) { FloatArray(rate / 4) } + List(13) { quiet })
        var probes = 0
        val result = gate.readRoutedPrefix(rate, recoverQuietPrefix = { preview ->
            probes++
            assertEquals(rate * 7 / 2, preview.size)
            assertFailsWith<IllegalArgumentException> { gate.trim(preview, rate) }
            for (index in preview.indices) preview[index] *= 16f
            SpeechGate.Bounds(preview.indices, rate * 3, rate / 2)
        }) { chunks.removeFirstOrNull() }

        assertTrue(result.quiet)
        assertEquals((rate * 11 / 2) until rate * 9, result.quietWindow)
        assertEquals(1, probes)
        assertEquals(rate * 3, result.languageAudio().size)
        assertEquals(0.016f, result.languageAudio().max())
        assertEquals(0.001f, quiet.max())
        assertSame(quiet, chunks.removeFirst())
    }

    @Test fun rejectingQuietNoiseTwiceStillAllowsNormalSpeech() = runBlocking<Unit> {
        val rate = AudioCapture.SAMPLE_RATE
        val quiet = tone(rate / 4, 0.001f)
        val ordinary = tone(rate / 4, 0.1f)
        val chunks = ArrayDeque(List(32) { quiet } + List(12) { ordinary })
        var probes = 0
        val result = gate.readRoutedPrefix(rate, recoverQuietPrefix = { probes++; null }) { chunks.removeFirstOrNull() }

        assertEquals(2, probes)
        assertFalse(result.quiet)
        assertEquals(0.1f, result.languageAudio().max())
    }

    @Test fun delayedQuietConfirmationRetainsTheOriginalOpening() = runBlocking<Unit> {
        val rate = AudioCapture.SAMPLE_RATE
        val quiet = tone(rate / 4, 0.001f)
        val chunks = ArrayDeque(List(24) { FloatArray(rate / 4) } + List(25) { quiet })
        val sizes = mutableListOf<Int>()
        val result = gate.readRoutedPrefix(rate, recoverQuietPrefix = { preview ->
            sizes += preview.size
            if (sizes.size == 1) null else SpeechGate.Bounds(preview.indices, preview.size)
        }) { chunks.removeFirstOrNull() }

        assertEquals(listOf(rate * 7 / 2, rate * 13 / 2), sizes)
        assertEquals((rate * 11 / 2) until rate * 12, result.quietWindow)
        assertSame(quiet, chunks.removeFirst())
    }

    @Test fun routingAndFinalDetectionAgreeWhenChunksStraddleAudioFrames() = runBlocking<Unit> {
        val samples = FloatArray(4 * 4_096)
        samples.fillTone(10_420, 12_724, 0.01f)
        val biased = FloatArray(samples.size) { samples[it] + 0.02f }
        val input = Channel<FloatArray>(4)
        for (start in biased.indices step 4_096) input.send(biased.copyOfRange(start, start + 4_096))
        input.close()

        val onset = gate.speechRange(samples, 16_000).audio.first
        val prefix = gate.readRoutedPrefix(16_000) { input.receiveCatching().getOrNull() }
        assertEquals(onset, gate.speechRange(biased, 16_000).audio.first)
        assertContentEquals(biased.copyOfRange(onset, biased.size), prefix.languageAudio())
        assertContentEquals(biased, prefix.previewAudio)
    }

    @Test fun routingWindowNeedsSpeechNearItsEndAndMatchesFinalAudioAcrossChunkBoundaries() = runBlocking<Unit> {
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(rate * 16)
        samples.fillTone(rate * 2, rate * 7, 0.01f)
        samples.fillTone(rate * 13, rate * 14, 0.02f)

        suspend fun window(endSample: Int): FloatArray? {
            val input = Channel<FloatArray>(Channel.UNLIMITED)
            for (start in 0 until endSample step 4_096) {
                input.send(samples.copyOfRange(start, minOf(start + 4_096, endSample)))
            }
            input.close()
            val prefix = gate.readLanguagePrefix(rate) { input.receiveCatching().getOrNull() }
            return gate.readFinalLanguageWindow(prefix, rate, ROUTING_FINAL_SAMPLES) { input.receiveCatching().getOrNull() }
        }

        // Enough recorded samples, but the final gate trims the trailing silence.
        assertNull(window(rate * 12))
        val bounds = gate.speechRange(samples, rate)
        assertContentEquals(
            samples.copyOfRange(bounds.audio.first, bounds.audio.first + ROUTING_FINAL_SAMPLES),
            window(samples.size),
        )
    }

    @Test fun routingKeepsThePaddedOnsetWhenTheSpeechThresholdExceedsHalfASecond() = runBlocking<Unit> {
        val gate = SpeechGate(minimumSpeechMs = 700)
        val samples = FloatArray(24_576)
        samples.fillTone(8_000, samples.size, 0.04f)
        val input = Channel<FloatArray>(6)
        for (start in samples.indices step 4_096) input.send(samples.copyOfRange(start, start + 4_096))
        input.close()

        val onset = gate.speechRange(samples, 16_000).audio.first
        val prefix = gate.readLanguagePrefix(16_000) { input.receiveCatching().getOrNull() }
        assertContentEquals(samples.copyOfRange(onset, samples.size), prefix)
    }

    @Test fun routingRejectsTooLittleAudioWithALargeThreshold() = runBlocking<Unit> {
        val brief = Channel<FloatArray>(1).apply {
            send(floatArrayOf(0.04f))
            close()
        }
        val longGate = SpeechGate(minimumSpeechMs = Int.MAX_VALUE)
        assertFailsWith<IllegalArgumentException> { longGate.readLanguagePrefix(16_000) { brief.receiveCatching().getOrNull() } }
    }
}
