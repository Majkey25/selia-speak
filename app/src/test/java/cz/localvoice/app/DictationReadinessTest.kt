package cz.localvoice.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DictationReadinessTest {
    private val english = "moonshine-tiny-en-quantized"
    private val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
    private val detector = ModelCatalog.VOXLINGUA_MODEL_ID
    private val direct = SpeakConfig(activeModelId = english, language = "en", enabled = true)
    private val routed = SpeakConfig(activeModelId = ModelCatalog.ORUKEET_MODEL_ID, enabled = true,
        routingEnabled = true, detectorModelId = detector, routes = mapOf("cs" to czech, "en" to english))

    @Test fun firstModelStaysInTheRequestedLanguageAndReusesDownloadsBeforeOfferingSmallerFiles() {
        val memory = 4_000_000_000L
        assertEquals(english, starterModel("en", setOf(czech), memory)?.id)
        assertEquals(czech, starterModel("cs", emptySet(), memory)?.id)
        assertEquals(ModelCatalog.ORUKEET_MODEL_ID, starterModel("cs", setOf(ModelCatalog.ORUKEET_MODEL_ID), memory)?.id)
        assertNull(starterModel("not-a-language", emptySet(), memory))
        assertEquals(ModelCatalog.ORUKEET_MODEL_ID, measuredStarter("cs", memory)?.id)
        assertNull(measuredStarter("not-a-language", memory))
        for (language in listOf("de", "fr", "es")) {
            assertEquals(ModelCatalog.PARAKEET_V3_MODEL_ID, measuredStarter(language, 8_000_000_000L)?.id)
        }
    }

    @Test fun accessRequiresBothConsentAndBindingAndNeverOverridesPause() {
        fun check(mic: Boolean, access: Boolean, connected: Boolean, config: SpeakConfig = direct) =
            dictationReadiness(config, setOf(english), emptyMap(), mic, access, connected)
        assertEquals(DictationStep.MICROPHONE, check(false, false, false).step)
        assertEquals(DictationStep.ACCESS, check(true, false, true).step)
        val disconnected = check(true, true, false)
        assertEquals(DictationStep.DISCONNECTED, disconnected.step)
        assertEquals(2, disconnected.completed)
        assertFalse(disconnected.floatingReady)
        assertEquals(DictationStep.PAUSED, check(true, true, true, direct.copy(enabled = false)).step)
        assertEquals(DictationStep.READY, check(true, true, true).step)
    }

    @Test fun routingRespectsRequiredFallbackOnResumeAndIdentifiesTheMissingAssignment() {
        fun status(installed: Set<String>, config: SpeakConfig = routed) =
            dictationReadiness(config, installed, emptyMap(), true, true, true)
        assertEquals(DictationStep.DETECTOR, status(setOf(czech, english)).step)
        val missing = status(setOf(detector, english))
        assertEquals(DictationStep.ROUTE, missing.step)
        assertEquals(czech, missing.missingRouteId)
        assertFalse(missing.speechReady)
        val routes = setOf(detector, czech, english)
        assertEquals(DictationStep.READY, status(routes).step)
        assertEquals(DictationStep.PAUSED, status(routes, routed.copy(enabled = false)).step)
        val fallback = routed.copy(routingAutomaticFallback = true)
        assertEquals(DictationStep.READY, status(routes, fallback).step)
        assertEquals(DictationStep.MODEL, status(routes, fallback.copy(enabled = false)).step)
    }

    @Test fun eachCloudTaskOnlyReplacesItsOwnFilesAndUnreadableProfilesBlockReadiness() {
        val active = CloudSettings.Metadata(CloudProfile("test", "https://example.invalid", "test", true), true)
        val config = routed.copy(semanticEnabled = true)
        fun status(vararg entries: Pair<CloudTask, CloudSettings.Metadata>) =
            dictationReadiness(config, emptySet(), mapOf(*entries), true, true, true)
        val transcription = CloudTask.TRANSCRIPTION to active
        val cleanup = CloudTask.CLEANUP to active
        // A cleanup provider cannot transcribe. The local prerequisite depends on the chosen mode.
        assertEquals(DictationStep.DETECTOR, status(cleanup).step)
        assertFalse(status(cleanup).speechReady)
        val singleModel = dictationReadiness(
            direct.copy(semanticEnabled = true), emptySet(), mapOf(cleanup), true, true, true,
        )
        assertEquals(DictationStep.MODEL, singleModel.step)
        assertFalse(singleModel.speechReady)
        assertEquals(DictationStep.CLEANUP, status(transcription).step)
        assertTrue(status(transcription).speechReady)
        assertEquals(DictationStep.READY, status(transcription, cleanup).step)
        assertEquals(DictationStep.CLOUD, status(transcription, CloudTask.CLEANUP to active.copy(unreadable = true)).step)
    }
}
