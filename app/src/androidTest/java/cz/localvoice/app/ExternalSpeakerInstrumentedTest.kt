package cz.localvoice.app

import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

@RunWith(AndroidJUnit4::class)
class ExternalSpeakerInstrumentedTest {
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
