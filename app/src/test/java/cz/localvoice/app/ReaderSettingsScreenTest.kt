package cz.localvoice.app

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSettingsScreenTest {
    @Test fun languageFilterFindsNativeLocalizedAndRegionalNamesWithOrWithoutAccents() {
        val choices = readerLanguages(listOf("cs", "cs-CZ", "cs-CZ", "en-US", "en-GB"), Locale.ENGLISH)
        assertEquals(listOf("cs", "en"), choices.map { it.code })
        val czech = choices.single { it.code == "cs" }
        for (query in listOf("Czech", "Čeština", " cestina ", "CS_cz", "cs-CZ", "")) {
            assertTrue(query, czech.matches(query))
        }
        assertFalse(czech.matches("en-GB"))
        val english = choices.single { it.code == "en" }
        assertTrue(english.matches("United States"))
        assertTrue(english.matches("en-GB"))
        assertTrue(readerLanguages(listOf("en-US"), Locale.forLanguageTag("cs")).single().matches("anglictina"))
    }

    @Test fun previewsFollowTheVoiceLanguageAndUseOnlyFixedText() {
        assertEquals(readerSample("cs"), readerSample("cs-CZ"))
        assertTrue(readerSample("cs-CZ").startsWith("Dobrý den"))
        assertTrue(readerSample("en-AU").startsWith("Hello"))
        val fallback = Locale.forLanguageTag("is-IS")
        assertEquals(readerLanguageName("is-IS", fallback), readerSample("is-IS"))
    }
}
