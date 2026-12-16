package cz.localvoice.app

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSearchTest {
    @Test fun languagePickersKeepTheExactTagsWhileMatchingNativeNamesAndRegionCodes() {
        val languages = languageOptions(listOf("en-GB", "en-US", "cs"), Locale.ENGLISH)
        fun find(text: String) = languages.filter { text.searchKey() in it.aliases }.map { it.code }
        assertEquals(listOf("cs"), find(" CESTINA "))
        assertEquals(listOf("en-GB"), find("en_GB"))
        assertEquals(listOf("cs"), find("Czech"))
    }

    @Test fun modelAndLanguageTermsCanBeMixedInAnyOrderAcrossLocales() {
        val search = ModelSearch(ModelCatalog.asrModels, Locale.ENGLISH)
        val bilingual = setOf(ModelCatalog.PARAKEET_V3_MODEL_ID, ModelCatalog.ORUKEET_MODEL_ID)
        for (query in listOf("parakeet cestina", "Čeština   PARAKEET", "  cs en parakeet ", "parakeet Czech")) {
            assertEquals(query, bilingual, search.matchingIds(query))
        }
        val czech = ModelSearch(ModelCatalog.asrModels, Locale.forLanguageTag("cs-CZ"))
        assertEquals(bilingual, czech.matchingIds("parakeet anglictina Czech"))
    }

    @Test fun shortLanguageCodesCannotMatchLettersInsideUnrelatedModelNames() {
        val search = ModelSearch(ModelCatalog.asrModels, Locale.ENGLISH)
        assertTrue(search.matchingIds("parakeet ar").isEmpty())
        assertTrue(search.matchingIds("zipformer cs").isEmpty())
        assertEquals(setOf(ModelCatalog.PARAKEET_V2_MODEL_ID), search.matchingIds("en v2 parakeet"))
    }

    @Test fun clearingTheQueryAndUsingFullNamesIdsOrVariantTagsRemainSupported() {
        val models = ModelCatalog.models
        val search = ModelSearch(models, Locale.ENGLISH)
        assertEquals(models.map { it.id }.toSet(), search.matchingIds("   "))
        for (model in models) {
            assertTrue(model.id, model.id in search.matchingIds(model.id))
            assertTrue(model.name, model.id in search.matchingIds(model.name))
        }
        val omni = models.single { it.family == ModelFamily.OMNILINGUAL }
        val variant = omni.languageVariants.first { '-' in it }
        assertEquals(setOf(omni.id), search.matchingIds("omnilingual $variant"))
    }
}
