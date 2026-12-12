package cz.localvoice.app

import android.Manifest
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], shadows = [AudioCaptureSilencingTest.RecordingMonitor::class])
class AudioCaptureSilencingTest {
    @Test fun anAlreadySilencedMicrophoneDoesNotReturnARecordingOfZeros() = checkCapture(Mute.AT_START)

    @Test fun silencingPreservesOnlyAcceptedAudioAndStopsExactlyOnce() = checkCapture(Mute.DURING_READ)

    @Test fun manualStopNoticesSilencingBeforeTheCallbackArrives() = checkCapture(Mute.BEFORE_STOP)

    @Test
    fun cancelDuringStopKeepsTheRecorderUntilTheLastPolicyQueryReturns() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val capture = AudioCapture(30) { 8_000 }
        lateinit var recorder: AudioRecord
        ShadowAudioRecord.setSourceProvider {
            recorder = it
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean) =
                    AudioRecord.ERROR_DEAD_OBJECT
            }
        }
        try {
            capture.start(context, scope) {}
            withTimeout(5_000) { while (capture.isRunning) yield() }
            val monitor = RecordingMonitor.of(recorder)
            var stateDuringQuery = -1
            monitor.onQuery = {
                capture.cancel()
                stateDuringQuery = recorder.state
            }
            assertFailsWith<CancellationException> { capture.stopDictation() }
            assertEquals(AudioRecord.STATE_INITIALIZED, stateDuringQuery)
            assertEquals(AudioRecord.STATE_UNINITIALIZED, recorder.state)
            assertNull(monitor.callback)
        } finally {
            capture.cancel()?.join()
            scope.cancel()
            ShadowAudioRecord.clearSource()
        }
    }

    private enum class Mute { AT_START, DURING_READ, BEFORE_STOP }

    private fun checkCapture(whenMuted: Mute) = runBlocking<Unit> {
        val initiallyMuted = whenMuted == Mute.AT_START
        val context = RuntimeEnvironment.getApplication()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val capture = AudioCapture(30) { 8_000 }
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        var finishes = 0
        var reads = 0
        lateinit var monitor: RecordingMonitor
        lateinit var muted: AudioRecordingConfiguration
        ShadowAudioRecord.setSourceProvider { record ->
            monitor = RecordingMonitor.of(record)
            muted = RecordingMonitor.muted(record)
            if (initiallyMuted) monitor.active = muted
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                    if (++reads == 1) {
                        data.fill(if (initiallyMuted) 0 else 1_000, offset, offset + size)
                    } else {
                        reading.countDown()
                        if (initiallyMuted) return AudioRecord.ERROR_DEAD_OBJECT
                        check(release.await(5, TimeUnit.SECONDS))
                        data.fill(0, offset, offset + size)
                    }
                    return size
                }
            }
        }
        try {
            capture.start(context, scope) { finishes++ }
            if (initiallyMuted) {
                withTimeout(5_000) { while (capture.isRunning) yield() }
                assertEquals(1, reads)
            } else {
                assertTrue(reading.await(5, TimeUnit.SECONDS))
                val callback = checkNotNull(monitor.callback)
                callback.onRecordingConfigChanged(emptyList())
                val otherSession = shadowOf(context.getSystemService(AudioManager::class.java))
                    .createActiveRecordingConfiguration(muted.clientAudioSessionId + 1, muted.clientAudioSource, context.packageName)
                ReflectionHelpers.setField(otherSession, "mClientSilenced", true)
                callback.onRecordingConfigChanged(listOf(otherSession))
                assertTrue(capture.isRunning)
                if (whenMuted == Mute.BEFORE_STOP) {
                    monitor.active = muted
                    val stop = scope.async(start = CoroutineStart.UNDISPATCHED) { capture.stop() }
                    release.countDown()
                    assertFailsWith<MicrophoneSilencedException> { stop.await() }
                    callback.onRecordingConfigChanged(listOf(muted))
                    shadowOf(Looper.getMainLooper()).idle()
                    assertEquals(0, finishes)
                    assertNull(monitor.callback)
                    return@runBlocking
                }
                repeat(2) { callback.onRecordingConfigChanged(listOf(muted)) }
                assertFalse(capture.isRunning)
                release.countDown()
            }
            withTimeout(5_000) {
                while (finishes == 0) {
                    shadowOf(Looper.getMainLooper()).idle()
                    yield()
                }
            }
            assertEquals(1, finishes)
            if (initiallyMuted) {
                assertFailsWith<MicrophoneSilencedException> { capture.stopDictation() }
            } else {
                val stopped = capture.stopDictation()
                assertTrue(stopped.interruption is MicrophoneSilencedException)
                assertEquals(4_096, stopped.samples.size)
                assertTrue(stopped.samples.all { it == 1_000 / 32_768f })
            }
            assertNull(monitor.callback)
        } finally {
            release.countDown()
            capture.cancel()?.join()
            scope.cancel()
            ShadowAudioRecord.clearSource()
        }
    }

    // Android 10 delegates each AudioRecord's policy notifications to this monitor.
    @Implements(className = "android.media.AudioRecordingMonitorImpl", isInAndroidSdk = false)
    class RecordingMonitor {
        var onQuery: (() -> Unit)? = null
        var active: AudioRecordingConfiguration? = null
        var callback: AudioManager.AudioRecordingCallback? = null

        @Implementation fun getActiveRecordingConfiguration(): AudioRecordingConfiguration? {
            onQuery?.invoke()
            return active
        }

        @Implementation fun registerAudioRecordingCallback(
            @Suppress("UNUSED_PARAMETER") executor: Executor, listener: AudioManager.AudioRecordingCallback,
        ) { callback = listener }

        @Implementation fun unregisterAudioRecordingCallback(listener: AudioManager.AudioRecordingCallback) {
            check(callback === listener)
            callback = null
        }

        companion object {
            fun of(record: AudioRecord): RecordingMonitor =
                Shadow.extract(ReflectionHelpers.getField<Any>(record, "mRecordingInfoImpl"))

            fun muted(record: AudioRecord): AudioRecordingConfiguration {
                val context = RuntimeEnvironment.getApplication()
                return shadowOf(context.getSystemService(AudioManager::class.java))
                    .createActiveRecordingConfiguration(record.audioSessionId, record.audioSource, context.packageName)
                    .also { ReflectionHelpers.setField(it, "mClientSilenced", true) }
            }
        }
    }
}
