package cz.localvoice.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioChunksTest {
    @Test
    fun orukeetGapRecoveryAddsWordsWithoutReplacingOriginalText() {
        val primary = "Platí už 128 Kč a jeden podpis. Ask what we can do."
        val retry = "Platí už 120 Kč a jeden podpis. Přines doklad. Ask what we can do."
        assertEquals(
            "Platí už 128 Kč a jeden podpis. Přines doklad. Ask what we can do.",
            addOrukeetInteriorWords(primary, retry),
        )
        assertNull(addOrukeetInteriorWords(primary, retry.replace("jeden podpis", "dva podpisy")))
        assertNull(addOrukeetInteriorWords(primary, primary.replace("Ask what", "Ask what. Ask what")))
        assertNull(addOrukeetInteriorWords(primary, "$primary Další věta."))
        assertNull(addOrukeetInteriorWords(primary, "Nová věta. $primary"))
    }

    @Test
    fun coversLongAudioWithoutOverlapOrLoss() {
        assertEquals(
            listOf(0..28, 29..57, 58..60),
            AudioChunks.ranges(totalSamples = 61, maxSamples = 29),
        )
        assertEquals(emptyList(), AudioChunks.ranges(totalSamples = 0, maxSamples = 29))
    }

    @Test
    fun parakeetSplitsLongAudioAtAQuietWindowAndLeavesShortClipsWhole() {
        val second = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(second * 27).apply { fillActivity(0, size) }
        val silenceStart = second * 16
        val silenceEnd = silenceStart + second / 50
        samples.fill(0f, silenceStart, silenceEnd)
        val split = (silenceStart + silenceEnd) / 2
        assertEquals(listOf(0 until split, split until samples.size), parakeetRanges(samples).toList())
        assertEquals(listOf(0 until second), parakeetRanges(FloatArray(second)).toList())
    }

    @Test
    fun parakeetKeepsThePauseWhenItsDcOffsetExceedsVoicedFrameEnergy() {
        val second = AudioCapture.SAMPLE_RATE
        val frame = second / 50
        val pause = second * 16
        val samples = FloatArray(second * 27) { if (it % 2 == 0) 0.01f else -0.01f }
        val split = pause + frame / 2
        for (bias in listOf(0f, 0.03f, -0.03f)) {
            samples.fill(bias, pause, pause + frame)
            assertEquals(listOf(0 until split, split until samples.size), parakeetRanges(samples).toList())
        }
    }

    @Test
    fun decodingASpanUsesTheSameBoundariesAsDecodingItsCopy() {
        val second = AudioCapture.SAMPLE_RATE
        val start = 137
        val span = start until start + second * 27 + 53
        val samples = FloatArray(span.last + 205).apply { fillActivity(0, size) }
        samples.fill(0f, start + second * 2, start + second * 3)
        samples.fill(0f, start + second * 18, start + second * 18 + second / 50)
        val copy = samples.copyOfRange(span.first, span.last + 1)
        fun relative(ranges: Sequence<IntRange>) = ranges.map { (it.first - start)..(it.last - start) }.toList()

        assertEquals(parakeetRanges(copy).toList(), relative(parakeetRanges(samples, span)))
        for (tolerateClicks in listOf(false, true)) {
            assertEquals(orukeetRanges(copy, tolerateClicks).toList(), relative(orukeetRanges(samples, tolerateClicks, span)))
        }
    }

    @Test
    fun cachedAudioRequiresTheSameSamplesAcrossTheEntireSpan() {
        val recording = floatArrayOf(0.9f, -0.5f, 0f, 0.25f, 0.8f)
        val cache = recording.copyOfRange(1, 4)
        assertTrue(cache.matchesPcm(recording, 1..3))
        assertTrue(cache.matchesPcm(cache.copyOf(), cache.indices))
        assertFalse(cache.matchesPcm(recording, 1..2))
        assertFalse(cache.matchesPcm(recording, 1..4))
        assertFalse(cache.matchesPcm(recording, 3..5))
        recording[2] = -0f
        assertFalse(cache.matchesPcm(recording, 1..3))
        recording[2] = 0f
        recording[3] += 1f / 32_768
        assertFalse(cache.matchesPcm(recording, 1..3))
    }

    @Test
    fun audioValidationReadsOnlyTheSelectedSpan() {
        val samples = floatArrayOf(Float.NaN, -1f, 0f, 1f, Float.POSITIVE_INFINITY)
        validateAudio(samples, 3, 1..3)
        for (span in listOf(0..2, 2..4, 1..4, 3..2, -1..1, 2..5)) {
            assertFailsWith<IllegalArgumentException> { validateAudio(samples, 3, span) }
        }
        assertFailsWith<IllegalArgumentException> { validateAudio(samples, 2, 1..3) }
    }

    @Test
    fun orukeetDoesNotCountSamplesAfterAnIncompleteFinalFrame() {
        val start = 137
        val span = start until start + 8_000 + 14_400 + 7_999
        val samples = FloatArray(span.last + 2).apply { fillActivity(0, size) }
        samples.fill(0f, start + 8_000, start + 22_400)

        assertEquals(listOf(span), orukeetRanges(samples, span = span).toList())
        assertEquals(2, orukeetRanges(samples, span = span.first..samples.lastIndex).count())
    }

    @Test
    fun orukeetSplitsOnlyAfterAQuietGapWithActivityOnBothSides() {
        val frame = AudioCapture.SAMPLE_RATE / 50
        val samples = FloatArray(frame * 290)
        samples.fillActivity(frame * 10, frame * 45)
        samples.fillActivity(frame * 95, frame * 130)
        samples.fillActivity(frame * 170, frame * 200)
        samples.fillActivity(frame * 252, frame * 255)
        val split = frame * 70
        assertEquals(listOf(0 until split, split until samples.size), orukeetRanges(samples).toList())
    }

    @Test
    fun orukeetKeepsTheLanguageBoundaryWithAConstantMicrophoneOffset() {
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(3 * rate) { index ->
            if (index in rate until 2 * rate) 0f else if (index % 2 == 0) 0.05f else -0.05f
        }
        val split = rate * 3 / 2
        val ranges = listOf(0 until split, split until samples.size)
        assertEquals(ranges, orukeetRanges(samples).toList())
        for (bias in listOf(0.03f, -0.03f)) {
            val biased = FloatArray(samples.size) { samples[it] + bias }
            assertEquals(ranges, orukeetRanges(biased).toList())
        }
    }

    @Test
    fun orukeetRetryCountsSpeechButIgnoresConstantMicrophoneOffset() {
        val rate = AudioCapture.SAMPLE_RATE
        val range = 137 until 137 + rate
        val activitySamples = rate * 600 / 1_000
        for (bias in listOf(0f, 0.03f, -0.03f)) {
            val samples = FloatArray(range.last + 2) { bias }
            assertFalse(hasOrukeetEdgeActivity(samples, range), "Constant offset $bias must not request recovery")
            for (index in range.first until range.first + activitySamples) {
                samples[index] += if (index % 2 == 0) 0.01f else -0.01f
            }
            assertTrue(hasOrukeetEdgeActivity(samples, range), "Speech activity must survive offset $bias")
            assertFalse(hasOrukeetEdgeActivity(samples, range.first until range.first + activitySamples - 1))
        }
    }

    @Test
    fun orukeetDoesNotAddABoundaryInsideAnAlreadyBoundedQuietGap() {
        val second = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(second * 42)
        samples.fillActivity(0, second)
        samples.fillActivity(second * 41, samples.size)
        assertEquals(parakeetRanges(samples).toList(), orukeetRanges(samples).toList())
    }

    @Test
    fun orukeetKeepsAPauseAcrossAtMostTwoNoisyFrames() {
        val frame = AudioCapture.SAMPLE_RATE / 50
        val samples = FloatArray(frame * 150)
        samples.fillActivity(0, frame * 50)
        samples.fillActivity(frame * 100, samples.size)
        samples.fillActivity(frame * 65, frame * 67)
        val split = frame * 75
        assertEquals(listOf(0 until split, split until samples.size), orukeetRanges(samples).toList())
        samples.fillActivity(frame * 67, frame * 68)
        assertEquals(listOf(samples.indices), orukeetRanges(samples).toList())

        val shorterPause = FloatArray(frame * 144)
        shorterPause.fillActivity(0, frame * 50)
        shorterPause.fillActivity(frame * 94, shorterPause.size)
        assertEquals(listOf(shorterPause.indices), orukeetRanges(shorterPause).toList())

        samples.fill(0f, frame * 65, frame * 68)
        samples.fillActivity(frame * 93, frame * 94)
        assertEquals(listOf(samples.indices), orukeetRanges(samples).toList())
    }

    @Test
    fun orukeetUsesCleanPausesBeforeConsideringClickTolerance() {
        val frame = AudioCapture.SAMPLE_RATE / 50
        val samples = FloatArray(frame * 250)
        samples.fillActivity(0, frame * 50)
        samples.fillActivity(frame * 75, frame * 76)
        samples.fillActivity(frame * 100, frame * 150)
        samples.fillActivity(frame * 200, samples.size)
        val cleanSplit = frame * 175
        assertEquals(listOf(0 until cleanSplit, cleanSplit until samples.size), orukeetRanges(samples).toList())
    }

    @Test
    fun orukeetMergesOnlyTheFirstPauseWhenTheOpeningHasNoSpeech() {
        val second = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(5 * second)
        samples.fillActivity(0, second)
        samples.fillActivity(2 * second, 3 * second)
        samples.fillActivity(4 * second, samples.size)
        val original = orukeetRanges(samples).toList()
        assertEquals(3, original.size)
        val checked = mutableListOf<IntRange>()
        val merged = orukeetRanges(samples, checkLeadingSpeech = { opening ->
            checked += opening
            false
        }).toList()
        assertEquals(listOf(original.first()), checked)
        assertEquals(listOf(0..original[1].last, original.last()), merged)
        assertEquals(original, orukeetRanges(samples, checkLeadingSpeech = { true }).toList())
    }

    @Test
    fun preparesOnlyClosedInteriorClausesAcrossUnalignedChunks() {
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(33 * rate).apply {
            for (start in indices step 3 * rate) fillActivity(start, start + 2 * rate)
        }
        val expected = orukeetRanges(samples).toList().drop(1).dropLast(1)
        val clauses = OrukeetPreviewClauses()
        val prepared = mutableListOf<IntRange>()
        val phrases = SpeechGate().PreviewPhrases(rate)
        for (start in samples.indices step 4_096) {
            val chunk = samples.copyOfRange(start, minOf(samples.size, start + 4_096))
            clauses.accept(chunk)
            if (phrases.accept(chunk) == null) continue
            val (range, audio) = clauses.next() ?: continue
            assertTrue(samples.copyOfRange(range.first, range.last + 1).contentEquals(audio))
            prepared += range
            assertNull(clauses.next())
        }
        assertEquals(expected, prepared)
    }

    @Test
    fun limitsRetainedClauseAudioDuringLongRecordings() {
        val rate = AudioCapture.SAMPLE_RATE
        val phrase = FloatArray(3 * rate).apply { fillActivity(0, 2 * rate) }
        val clauses = OrukeetPreviewClauses()
        var retained = 0
        repeat(AudioCapture.DEFAULT_LIMIT_SECONDS / 3) {
            clauses.accept(phrase)
            retained += clauses.next()?.second?.size ?: 0
        }
        assertEquals(120 * rate, retained)
    }

    @Test
    fun skipsUnconfirmedPausesAndLongSpeculativeDecodes() {
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(12 * rate).apply {
            fillActivity(0, rate)
            fillActivity(2 * rate, 9 * rate)
            fillActivity(10 * rate, size)
        }
        val clauses = OrukeetPreviewClauses()
        clauses.accept(samples)
        assertNull(clauses.next())
        val short = OrukeetPreviewClauses()
        short.accept(samples.copyOfRange(0, 4 * rate) + FloatArray(rate) + samples.copyOfRange(0, rate / 2 - 1))
        assertNull(short.next())
        short.accept(floatArrayOf(-0.1f))
        assertEquals(rate * 3 / 2 until rate * 9 / 2, short.next()?.first)
    }

    private fun FloatArray.fillActivity(from: Int, to: Int) {
        for (index in from until to) this[index] = if (index % 2 == 0) 0.1f else -0.1f
    }
}
