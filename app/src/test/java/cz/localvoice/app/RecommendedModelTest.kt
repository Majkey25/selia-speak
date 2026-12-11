package cz.localvoice.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RecommendedModelTest {
    @Test
    fun recommendsTheLowestComparableHuaweiErrorForEachLanguage() {
        // Orukeet has the lowest Czech FLEURS WER (20.53%) and Parakeet v2 the lowest English WER (4.62%).
        assertEquals(ModelCatalog.ORUKEET_MODEL_ID, recommendedSpeechModel(ModelCatalog.models, "cs"))
        assertEquals(ModelCatalog.PARAKEET_V2_MODEL_ID, recommendedSpeechModel(ModelCatalog.models, "en"))
    }

    @Test
    fun recommendsTheBestRemainingModelWhenAFilterHidesTheOverallWinner() {
        // Parakeet v3 has the next lowest Czech FLEURS WER (26.84%).
        val withoutOrukeet = ModelCatalog.models.filter { it.id != ModelCatalog.ORUKEET_MODEL_ID }
        assertEquals(ModelCatalog.PARAKEET_V3_MODEL_ID, recommendedSpeechModel(withoutOrukeet, "cs"))
    }

    @Test
    fun recommendsNothingWithoutComparableMeasurements() {
        assertNull(recommendedSpeechModel(ModelCatalog.models, "xx"))
        assertNull(recommendedSpeechModel(ModelCatalog.models.filter { it.id == ModelCatalog.ORUKEET_MODEL_ID }, "cs"))
    }
}
