package cz.localvoice.app

import android.Manifest
import android.media.AudioRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AudioCaptureOwnershipTest {
    @Test
    fun shortRecordingReportsInvalidSpeechAndStillReleasesTheMicrophone() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val capture = AudioCapture(120) { 8_000 }
        val recorder = AtomicReference<AudioRecord?>()
        val readEntered = CountDownLatch(1)
        val releaseRead = CountDownLatch(1)
        ShadowAudioRecord.setSourceProvider { source ->
            recorder.set(source)
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                    readEntered.countDown()
                    check(releaseRead.await(5, TimeUnit.SECONDS))
                    return 3_000
                }
            }
        }
        try {
            capture.start(context, scope) {}
            assertTrue(readEntered.await(5, TimeUnit.SECONDS))
            val stopped = scope.async(start = CoroutineStart.UNDISPATCHED) { capture.stop() }
            releaseRead.countDown()
            assertFailsWith<IllegalArgumentException> { stopped.await() }
            assertFalse(capture.isRunning)
            assertEquals(AudioRecord.STATE_UNINITIALIZED, recorder.get()?.state)
        } finally {
            releaseRead.countDown()
            capture.cancel()
            scope.cancel()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun cancellationKeepsTheSlotUntilReaderExitAndAllowsReuse() = verifyCancelledCapture(cancelScope = false)

    @Test
    fun scopeCancellationDiscardsTheRecordingAndAllowsReuse() = verifyCancelledCapture(cancelScope = true)

    @Test
    fun interruptedDictationReturnsAcceptedSamplesAndReleasesTheMicrophone() =
        verifyReadFailure(acceptedAudio = true, throws = false, recover = true)

    @Test
    fun unexpectedReadExceptionAlsoCompletesInterruptedDictation() =
        verifyReadFailure(acceptedAudio = true, throws = true, recover = true)

    @Test
    fun anInterruptionWithoutAcceptedAudioStillFails() =
        verifyReadFailure(acceptedAudio = false, throws = false, recover = true)

    @Test
    fun strictModelTrialsStillRejectInterruptedCaptures() =
        verifyReadFailure(acceptedAudio = true, throws = false, recover = false)

    private fun verifyReadFailure(acceptedAudio: Boolean, throws: Boolean, recover: Boolean) = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val capture = AudioCapture(30) { 8_000 }
        val recorder = AtomicReference<AudioRecord?>()
        val hasRead = AtomicBoolean(!acceptedAudio)
        var accepted = 0
        ShadowAudioRecord.setSourceProvider { audioRecord ->
            recorder.set(audioRecord)
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                    if (hasRead.getAndSet(true)) {
                        if (throws) throw IllegalStateException("Recorder disappeared")
                        return AudioRecord.ERROR_DEAD_OBJECT
                    }
                    audioData.fill(1_000.toShort(), offsetInShorts, offsetInShorts + sizeInShorts)
                    accepted = sizeInShorts
                    return sizeInShorts
                }
            }
        }
        try {
            capture.start(context, scope) {}
            withTimeout(5_000) { while (capture.isRunning) yield() }
            if (recover && acceptedAudio) {
                val stopped = capture.stopDictation()
                assertTrue(stopped.interrupted)
                assertEquals(accepted, stopped.samples.size)
                assertTrue(stopped.samples.all { it == 1_000 / 32_768f })
            } else {
                val error = assertFailsWith<IllegalStateException> {
                    if (recover) capture.stopDictation() else capture.stop()
                }
                assertEquals("Microphone audio could not be read", error.message)
            }
            assertEquals(AudioRecord.STATE_UNINITIALIZED, recorder.get()?.state)
        } finally {
            capture.cancel()
            scope.cancel()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun endingThePreviewLeavesLaterAudioAvailableAtStop() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val capture = AudioCapture(120) { 8_000 }
        val preview = AtomicBoolean(true)
        val delivered = mutableListOf<ShortArray>()
        val finalReadEntered = CountDownLatch(1)
        val releaseFinalRead = CountDownLatch(1)
        val source = object : ShadowAudioRecord.AudioRecordSource {
            private var reads = 0

            override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                val chunk = ++reads
                if (chunk > 2) {
                    finalReadEntered.countDown()
                    check(releaseFinalRead.await(5, TimeUnit.SECONDS))
                    return 0
                }
                audioData.fill((1_000 * chunk).toShort(), offsetInShorts, offsetInShorts + sizeInShorts)
                return sizeInShorts
            }
        }
        ShadowAudioRecord.setSourceProvider { source }
        try {
            capture.start(context, scope, onPcm16 = { samples ->
                delivered += samples
                preview.set(false)
            }, shouldDeliverSamples = preview::get, onLimit = {})
            assertTrue(finalReadEntered.await(5, TimeUnit.SECONDS))
            val stopped = scope.async(start = CoroutineStart.UNDISPATCHED) { capture.stop() }
            releaseFinalRead.countDown()
            val full = withTimeout(5_000) { stopped.await() }
            assertEquals(1, delivered.size)
            assertEquals(delivered.single().size * 2, full.size)
            assertTrue(delivered.single().all { it == 1_000.toShort() })
            assertTrue(full.take(delivered.single().size).all { it == 1_000 / 32_768f })
            assertTrue(full.drop(delivered.single().size).all { it == 2_000 / 32_768f })
        } finally {
            releaseFinalRead.countDown()
            capture.cancel()
            scope.cancel()
            ShadowAudioRecord.clearSource()
        }
    }

    private fun verifyCancelledCapture(cancelScope: Boolean) = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val capture = AudioCapture(120) { 8_000 }
        val successor = AudioCapture(30) { 8_000 }
        val nextCapture = if (cancelScope) capture else successor
        val firstRecorder = AtomicReference<AudioRecord?>()
        val firstReadEntered = CountDownLatch(1)
        val allowFirstRead = CountDownLatch(1)
        val nextChunkCaptured = CountDownLatch(1)
        val allowNextChunk = CountDownLatch(1)
        ShadowAudioRecord.setSourceProvider { recorder ->
            val first = firstRecorder.compareAndSet(null, recorder) || firstRecorder.get() === recorder
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                    if (first) {
                        firstReadEntered.countDown()
                        check(allowFirstRead.await(5, TimeUnit.SECONDS))
                    }
                    audioData.fill(if (first) 1_000 else 2_000, offsetInShorts, offsetInShorts + sizeInShorts)
                    return sizeInShorts
                }
            }
        }
        try {
            capture.start(context, scope) {}
            assertTrue(firstReadEntered.await(5, TimeUnit.SECONDS))
            val oldStop = async(start = CoroutineStart.UNDISPATCHED) { capture.stop() }
            assertFalse(capture.isRunning)
            assertFailsWith<IllegalStateException> { capture.start(context, scope) {} }
            if (cancelScope) scope.cancel() else capture.cancel()
            assertFailsWith<IllegalStateException> { capture.start(context, this) {} }
            assertFailsWith<MicrophoneInUseException> { successor.start(context, this) {} }

            allowFirstRead.countDown()
            withTimeout(5_000) { assertFailsWith<CancellationException> { oldStop.await() } }
            assertEquals(AudioRecord.STATE_UNINITIALIZED, firstRecorder.get()?.state)

            nextCapture.start(context, this, onPcm16 = {
                nextChunkCaptured.countDown()
                check(allowNextChunk.await(5, TimeUnit.SECONDS))
            }, onLimit = {})
            assertTrue(nextChunkCaptured.await(5, TimeUnit.SECONDS))
            assertTrue(nextCapture.isRunning)
            val nextStop = async(start = CoroutineStart.UNDISPATCHED) { nextCapture.stop() }
            allowNextChunk.countDown()
            val samples = withTimeout(5_000) { nextStop.await() }
            assertTrue(samples.size > AudioCapture.SAMPLE_RATE / 4)
            assertTrue(samples.all { it == 2_000 / 32_768f })
            assertFalse(nextCapture.isRunning)
        } finally {
            allowFirstRead.countDown()
            allowNextChunk.countDown()
            capture.cancel()
            successor.cancel()
            scope.cancel()
            ShadowAudioRecord.clearSource()
        }
    }
}
