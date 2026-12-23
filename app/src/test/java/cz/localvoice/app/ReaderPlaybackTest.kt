package cz.localvoice.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [ReaderPlaybackTest.SpeechEngine::class, ReaderPlaybackTest.Track::class])
class ReaderPlaybackTest {
    @Test fun localVoicesAllocateWholeFloatFramesAboveTheDeviceMinimum() {
        assertEquals(5_513 * Float.SIZE_BYTES, readerBufferBytes(44_100, 4_096))
        assertEquals(3_000 * Float.SIZE_BYTES, readerBufferBytes(24_000, 4_096))
        assertEquals(32_772, readerBufferBytes(44_100, 32_769))
        assertEquals(4_500 * Float.SIZE_BYTES, readerBufferBytes(24_000, 4_096, 1.5f))
        assertEquals(3_000 * Float.SIZE_BYTES, readerBufferBytes(24_000, 4_096, .75f))
        assertEquals(10_242 * Float.SIZE_BYTES, readerBufferBytes(24_000, 32_769, 1.25f))
    }

    private val context get() = RuntimeEnvironment.getApplication()
    private val audio get() = shadowOf(checkNotNull(context.getSystemService(AudioManager::class.java)))

    @Before
    fun reset() {
        state = State()
    }

    @Test
    fun prefersSentencesThenWordsAndKeepsGraphemesIntact() {
        fun chunks(text: String, limit: Int) = readerChunks(text, Locale.US, limit).toList()
        assertEquals(listOf("One. Two.", "Three four", "five."), chunks("One. Two. Three four five.", 12))
        val joined = "a\u0301".repeat(12) + "😀".repeat(9)
        val parts = chunks(joined, 5)
        assertEquals(joined, parts.joinToString(""))
        assertTrue(parts.all { it.length in 1..5 && it.length % 2 == 0 })
        assertFailsWith<IllegalArgumentException> { chunks("😀", 1) }
        assertTrue(chunks("   \n   ", 2).isEmpty())
    }

    @Test
    fun theFirstChunkIsShortSoReadingStartsSoonerAndNeverSplitsASentence() {
        val sentence = "Twenty letters here. "
        val parts = readerChunks(sentence.repeat(20), Locale.US, 180).toList()
        assertEquals(listOf(3, 8, 8, 1), parts.map { (it.length + 1) / sentence.length })
        // One long sentence still stays whole when it fits the engine limit.
        val long = "word ".repeat(30).trim() + "."
        assertEquals(listOf(long, "End."), readerChunks("$long End.", Locale.US, 180).toList())
    }

    @Test
    fun onlyInstalledOfflineVoicesCanBeListedOrSelected() = runBlocking {
        assertEquals(listOf(ReaderVoice("local", "local", "cs-CZ")), ReaderPlayback.voices(context))
        for (voice in listOf("remote", "missing", "unknown")) {
            assertFailsWith<IllegalStateException> { speak(voice) }
        }
        assertEquals(0, state.selections)
        assertEquals(4, state.shutdowns)
        assertTrue(state.requests.tryReceive().isFailure)
    }

    @Test
    fun engineSubstitutionAndFocusDenialNeverSendText() = runBlocking {
        state.substitute = true
        assertFailsWith<IllegalStateException> { speak() }
        state.substitute = false
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertFailsWith<IllegalStateException> { speak() }
        assertEquals(1, state.selections)
        assertTrue(state.requests.tryReceive().isFailure)
    }

    @Test
    fun waitsForEachMatchingCompletionAndRechecksVoiceBeforeContinuing() = runBlocking<Unit> {
        withTimeout(5_000) {
            val speech = async {
                assertFailsWith<IllegalStateException> { speak(text = "Sentence. ".repeat(120)) }
            }
            val first = state.requests.receive()
            first.listener.onDone(first.id)
            val second = state.requests.receive()
            second.listener.onDone(first.id)
            assertFalse(speech.isCompleted)
            state.substitute = true
            second.listener.onDone(second.id)
            speech.await()
            assertTrue(state.requests.tryReceive().isFailure)
            assertEquals(1, state.stops)
            assertEquals(1, state.shutdowns)
        }
    }

    @Test
    fun synthesisFailureReleasesTheEngineWithoutSubmittingMoreText() = runBlocking<Unit> {
        withTimeout(5_000) {
            val speech = async {
                assertFailsWith<IllegalStateException> { speak(text = "Sentence. ".repeat(120)) }
            }
            val request = state.requests.receive()
            request.listener.onError(request.id, TextToSpeech.ERROR_NOT_INSTALLED_YET)
            speech.await()
            assertTrue(state.requests.tryReceive().isFailure)
            assertEquals(1, state.shutdowns)
            assertFalse(ReaderPlayback.busy)
        }
    }

    @Test
    fun losingFocusCancelsOnlyTheActiveReaderAndReleasesItsEngine() = runBlocking<Unit> {
        withTimeout(5_000) {
            val speech = async { speak() }
            val first = state.requests.receive()
            val focus = audio.lastAudioFocusRequest
            assertTrue(ReaderPlayback.busy)
            assertFailsWith<IllegalStateException> { speak() }
            assertEquals(1, state.selections)
            // A notification sound over the voice does not end the reading.
            focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            assertFalse(speech.isCancelled)
            focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
            assertFailsWith<CancellationException> { speech.await() }
            assertFalse(ReaderPlayback.busy)
            assertEquals(1, state.stops)
            assertEquals(1, state.shutdowns)
            assertSame(focus.audioFocusRequest, audio.lastAbandonedAudioFocusRequest)

            val next = async { speak() }
            val second = state.requests.receive()
            focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
            first.listener.onDone(first.id)
            second.listener.onDone(second.id)
            next.await()
            assertEquals(2, state.shutdowns)
        }
    }

    @Test
    fun handlesShortWritesSkipsSilentPhrasesAndWaitsForPlaybackToDrain() = runBlocking<Unit> {
        withTimeout(5_000) {
            val speech = async {
                ReaderPlayback.playSamples(24_000, sequenceOf("one", "unspeakable", "two")) {
                    when (it) {
                        "one" -> FloatArray(50) { 0.1f }
                        "two" -> FloatArray(30) { 0.2f }
                        else -> FloatArray(0)
                    }
                }
            }
            state.draining.await()
            assertFalse(state.released.isCompleted)
            assertEquals(List(50) { 0.1f } + List(30) { 0.2f }, state.samples.take(80))
            state.played = 80
            speech.await()
            assertTrue(state.released.isCompleted)
        }
    }

    @Test
    fun cancellationReleasesAudioWhileWaitingForTheNativeCallToExit() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val speech = async {
            ReaderPlayback.playSamples(24_000, sequenceOf("one", "two", "three")) {
                if (it == "two") {
                    started.complete(Unit)
                    // Simulate native inference that cannot return until the current batch finishes.
                    try {
                        check(finish.await(10, TimeUnit.SECONDS))
                    } catch (_: InterruptedException) {
                        check(finish.await(10, TimeUnit.SECONDS))
                    }
                }
                check(it != "three")
                floatArrayOf(0.1f)
            }
        }
        try {
            withTimeout(5_000) {
                started.await()
                state.written.await()
                speech.cancel()
                state.released.await()
                assertFalse(speech.isCompleted)
            }
        } finally {
            finish.countDown()
        }
        assertFailsWith<CancellationException> { speech.await() }
        assertEquals(listOf(0.1f), state.samples)
    }

    private suspend fun speak(voice: String = "local", text: String = "Přečti mi to.") =
        ReaderPlayback.speak(context, text, "cs-CZ", voice, null, 0, 1f)

    private data class Request(val id: String, val listener: UtteranceProgressListener)

    private class State {
        val requests = Channel<Request>(Channel.UNLIMITED)
        var selections = 0
        var stops = 0
        var shutdowns = 0
        @Volatile var substitute = false
        val samples = mutableListOf<Float>()
        val written = CompletableDeferred<Unit>()
        val draining = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()
        @Volatile var played = 0
    }

    companion object {
        private lateinit var state: State
    }

    @Suppress("UNUSED_PARAMETER")
    @Implements(TextToSpeech::class)
    class SpeechEngine {
        private val locale = Locale.forLanguageTag("cs-CZ")
        private val local = Voice("local", locale, 300, 300, false, emptySet())
        private val remote = Voice("remote", locale, 500, 300, true, emptySet())
        private val missing = Voice("missing", locale, 500, 300, false, setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
        private lateinit var listener: UtteranceProgressListener

        // Android 10 routes the public overloads through this constructor.
        @Implementation fun __constructor__(
            context: Context, listener: TextToSpeech.OnInitListener, engine: String?,
            packageName: String?, useFallback: Boolean,
        ) {
            listener.onInit(TextToSpeech.SUCCESS)
        }
        @Implementation fun getVoices() = setOf(local, remote, missing)
        @Implementation fun setVoice(voice: Voice): Int {
            state.selections++
            return if (voice == local) TextToSpeech.SUCCESS else TextToSpeech.ERROR
        }
        @Implementation fun getVoice() = if (state.substitute) remote else local
        @Implementation fun setSpeechRate(rate: Float) = TextToSpeech.SUCCESS
        @Implementation fun setAudioAttributes(attributes: AudioAttributes) = TextToSpeech.SUCCESS
        @Implementation fun setOnUtteranceProgressListener(value: UtteranceProgressListener): Int {
            listener = value
            return TextToSpeech.SUCCESS
        }
        @Implementation fun speak(text: CharSequence, mode: Int, parameters: Bundle?, id: String): Int {
            state.requests.trySend(Request(id, listener)).getOrThrow()
            return TextToSpeech.SUCCESS
        }
        @Implementation fun stop(): Int {
            state.stops++
            return TextToSpeech.SUCCESS
        }
        @Implementation fun shutdown() { state.shutdowns++ }
    }

    @Implements(AudioTrack::class)
    class Track : ShadowAudioTrack() {
        @Implementation fun write(samples: FloatArray, offset: Int, length: Int, mode: Int): Int {
            check(mode == AudioTrack.WRITE_NON_BLOCKING)
            val count = minOf(length, 31)
            state.samples.addAll(samples.slice(offset until offset + count))
            state.written.complete(Unit)
            return count
        }
        @Implementation override fun getPlaybackHeadPosition(): Int {
            state.draining.complete(Unit)
            return state.played
        }
        @Implementation fun release() { state.released.complete(Unit) }
    }
}
