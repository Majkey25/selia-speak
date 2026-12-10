package cz.localvoice.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class NativeModelGateTest {
    private val smallPhone = 5_765_952L * 1_024
    private val largePhone = 8L * 1_024 * 1_024 * 1_024
    private val gemma = requireNotNull(ModelCatalog.byId(ModelCatalog.GEMMA_E2B_MODEL_ID))
    private val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
    private val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))

    @Test fun anOpenLargeSpeechEngineHoldsBackCleanupPreparationUntilItCloses() {
        assertTrue(NativeModelGate.tryRegisterSpeech(orukeet))
        try {
            assertFalse(NativeModelGate.tryReserveCleanup(gemma, smallPhone))
            assertEquals(null, NativeModelGate.preparingCleanup.value)
            // The same pair fits on a phone with 6 GiB or more.
            assertTrue(NativeModelGate.tryReserveCleanup(gemma, largePhone))
            NativeModelGate.releaseCleanup()
        } finally {
            NativeModelGate.releaseSpeech(orukeet)
        }
        assertTrue(NativeModelGate.tryReserveCleanup(gemma, smallPhone))
        NativeModelGate.releaseCleanup()
    }

    @Test fun cleanupPreparationHoldsBackOnlySpeechEnginesThatDoNotFitBesideIt() {
        assertTrue(NativeModelGate.tryReserveCleanup(gemma, smallPhone))
        try {
            assertEquals(gemma, NativeModelGate.preparingCleanup.value)
            assertFalse(NativeModelGate.tryRegisterSpeech(orukeet))
            assertTrue(NativeModelGate.tryRegisterSpeech(zipformer))
            NativeModelGate.releaseSpeech(zipformer)
            assertFailsWith<IllegalStateException> { NativeModelGate.tryReserveCleanup(gemma, smallPhone) }
        } finally {
            NativeModelGate.releaseCleanup()
        }
        assertTrue(NativeModelGate.tryRegisterSpeech(orukeet))
        NativeModelGate.releaseSpeech(orukeet)
    }

    @Test fun openingASpeechModelWaitsForCleanupPreparationInsteadOfFailing() = runBlocking<Unit> {
        var attempts = 0
        val recognition = DictationRecognition(RuntimeEnvironment.getApplication(), openRecognizer = { model, _ ->
            attempts++
            if (!NativeModelGate.tryRegisterSpeech(model)) throw CleanupPreparingException()
            NativeModelGate.releaseSpeech(model)
            error("opened")
        })
        assertTrue(NativeModelGate.tryReserveCleanup(gemma, smallPhone))
        val opening = try {
            async(start = CoroutineStart.UNDISPATCHED) {
                assertFailsWith<IllegalStateException> { recognition.openSpeechModel(RecognitionChoice(orukeet, null)) }
            }.also {
                repeat(3) { yield() }
                assertEquals(1, attempts)
                assertFalse(it.isCompleted)
            }
        } finally {
            NativeModelGate.releaseCleanup()
        }
        assertEquals("opened", opening.await().message)
        assertEquals(2, attempts)
    }
}
