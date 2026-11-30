package cz.localvoice.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AccuracyGradeTest {
    @Test
    fun orukeetAndZipformerShareEnglishWerProtocolButDifferInDecodesPerClip() {
        val orukeet = requireNotNull(ModelCatalog.byId("orukeet-v0-1-0-int8"))
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val models = listOf(orukeet, zipformer)
        val accuracy = comparableBenchmarks(models, "en")
        val orukeetResult = accuracy.getValue(orukeet.id)
        val zipformerResult = accuracy.getValue(zipformer.id)
        assertEquals(AccuracyGrade.C, AccuracyGrade.of(orukeetResult))
        assertEquals(AccuracyGrade.E, AccuracyGrade.of(zipformerResult))
        assertEquals(2, requireNotNull(orukeetResult.decodeSpeed).decodesPerClip)
        assertEquals(1, requireNotNull(zipformerResult.decodeSpeed).decodesPerClip)
        assertEquals(emptyMap(), comparableDecodeBenchmarks(models, "en"))
    }

    private fun result(language: String, errorRate: Double) =
        ModelBenchmark(language, "WER", errorRate, "Test set", "Protocol", "https://example.org/eval")

    @Test
    fun gradesUseInclusiveUpperBoundsAndInsertionHeavyErrorsStayF() {
        val grades = listOf(0.0, 5.0, 5.01, 10.0, 20.0, 20.5, 30.0, 50.0, 50.01, 140.0)
            .map { AccuracyGrade.of(result("en", it)) }
        assertEquals("A A B B C D D E F F".split(' '), grades.map { it.name })
    }

    @Test
    fun languageFilterUsesOnlyThatLanguage() {
        val results = listOf(result("en", 11.16), result("de", 6.84))
        assertEquals("de", headlineBenchmark(results, "de", listOf("en"))?.language)
        assertNull(headlineBenchmark(results, "cs", listOf("en")))
        assertNull(headlineBenchmark(emptyList(), null, listOf("en")))
    }

    @Test
    fun withoutFilterPreferredLanguageWinsThenFirstPublishedResult() {
        val results = listOf(result("en", 11.16), result("de", 6.84))
        assertEquals("de", headlineBenchmark(results, null, listOf("cs", "de", "en"))?.language)
        assertEquals("en", headlineBenchmark(results, null, listOf("cs"))?.language)
    }

    @Test
    fun rankingUsesMatchingMeasurementsEvenIfOtherResultsAppearFirst() {
        val set = ModelCatalog.asrModels.first()
        val first = result("en", 6.0)
        val second = result("en", 12.0)
        val models = listOf(
            set.copy(id = "first", benchmarks = listOf(first.copy(methodology = "Different", errorRate = 1.0), first)),
            set.copy(id = "second", benchmarks = listOf(second)),
            set.copy(id = "third", benchmarks = listOf(result("en", 0.5).copy(metric = "CER"), result("cs", 5.0))),
        )
        assertEquals(mapOf("first" to first, "second" to second), comparableBenchmarks(models, "en"))
        assertEquals(emptyMap(), comparableBenchmarks(models, "cs"))
    }

    @Test
    fun decodeComparisonRequiresTheSameLanguageDeviceAndMethod() {
        val model = ModelCatalog.asrModels.first()
        val first = result("en", 8.0).copy(decodeSpeed = ModelDecodeSpeed(3.0, "Phone"))
        val second = first.copy(decodeSpeed = ModelDecodeSpeed(5.0, "Phone"))
        val models = listOf(
            model.copy(id = "first", benchmarks = listOf(first)),
            model.copy(id = "second", benchmarks = listOf(second)),
            model.copy(id = "another-device", benchmarks = listOf(first.copy(decodeSpeed = ModelDecodeSpeed(1.0, "GPU")))),
            model.copy(id = "another-method", benchmarks = listOf(first.copy(methodology = "Other protocol"))),
            model.copy(id = "accuracy-only", benchmarks = listOf(first.copy(decodeSpeed = null))),
            model.copy(id = "czech-only", benchmarks = listOf(first.copy(language = "cs"))),
        )
        assertEquals(mapOf("first" to first, "second" to second), comparableDecodeBenchmarks(models, "en"))
        assertEquals(emptyMap(), comparableDecodeBenchmarks(models, "cs"))
    }
}
