package cz.localvoice.app

import org.junit.Assert.*
import org.junit.Test

class CloudProfileTest {
    private val custom = CloudProfile("custom", "https://example.test:9443/api/v1/", "vendor/model:1", true)

    @Test
    fun customEndpointRequiresUnambiguousHttpsDestination() {
        assertEquals("https://example.test:9443/api/v1", custom.validated(CloudTask.CLEANUP).baseUrl)
        for (invalid in listOf(
            "http://example.test", "https://user@example.test", "https://example.test/x?q=y",
            "https://example.test/x#fragment", "https://example.test/api/../other", "https://example.test/%0d",
            "https://example.test\r\nX-Header: test", "https://example.test:65536/v1",
        )) {
            assertThrows(IllegalArgumentException::class.java) { custom.copy(baseUrl = invalid).validated(CloudTask.CLEANUP) }
        }
    }

    @Test
    fun presetsRestrictDestinationAndSupportedTask() {
        for (provider in cloudProviders.filter { it.id != "custom" }) {
            val profile = custom.copy(providerId = provider.id, baseUrl = provider.baseUrl,
                model = provider.liveModel?.id ?: custom.model,
                targetLanguage = if (provider.liveModel == GeminiLiveModel.TRANSLATION) "cs" else null)
            for (task in CloudTask.entries) {
                val supported = if (task == CloudTask.CLEANUP) provider.supportsCleanup else provider.supportsTranscription
                if (supported) assertEquals(profile, profile.validated(task))
                else assertThrows(IllegalArgumentException::class.java) { profile.validated(task) }
                assertThrows(IllegalArgumentException::class.java) { profile.copy(baseUrl = custom.baseUrl).validated(task) }
            }
        }
        val longest = custom.copy(model = "x".repeat(256))
        assertEquals(longest.model, longest.validated(CloudTask.CLEANUP).model)
        for (invalid in listOf("", "model\r\n", "model name", longest.model + "x")) {
            assertThrows(IllegalArgumentException::class.java) { custom.copy(model = invalid).validated(CloudTask.CLEANUP) }
        }
    }

    @Test
    fun livePresetsPinTheModelAndOnlyTranslateToAdvertisedLanguages() {
        val model = GeminiLiveModel.TRANSLATION
        val profile = CloudProfile(model.id, GeminiLiveModel.BASE_URL, model.id, false, targetLanguage = "pt-BR")
        val task = CloudTask.TRANSCRIPTION
        assertEquals(profile, profile.validated(task))
        for (invalid in listOf(
            profile.copy(targetLanguage = null),
            profile.copy(targetLanguage = "invalid"),
            profile.copy(model = GeminiLiveModel.TRANSCRIPTION.id),
            custom.copy(targetLanguage = "en"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { invalid.validated(task) }
        }
    }
}
