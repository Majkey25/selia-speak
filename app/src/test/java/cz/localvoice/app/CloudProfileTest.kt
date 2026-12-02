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
            val profile = custom.copy(providerId = provider.id, baseUrl = provider.baseUrl)
            assertEquals(profile, profile.validated(CloudTask.CLEANUP))
            assertThrows(IllegalArgumentException::class.java) { profile.copy(baseUrl = custom.baseUrl).validated(CloudTask.CLEANUP) }
            if (provider.supportsTranscription) assertEquals(profile, profile.validated(CloudTask.TRANSCRIPTION))
            else assertThrows(IllegalArgumentException::class.java) { profile.validated(CloudTask.TRANSCRIPTION) }
        }
        assertThrows(IllegalArgumentException::class.java) { custom.copy(model = "model\r\n").validated(CloudTask.CLEANUP) }
    }
}
