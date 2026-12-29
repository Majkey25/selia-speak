package cz.localvoice.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelCatalogTest {
    @Test
    fun measuredMemoryBelongsToSpeechAndCleanupModelsInTheCatalog() {
        assertTrue(ModelCatalog.measuredMemoryKib.isNotEmpty())
        ModelCatalog.measuredMemoryKib.forEach { (id, kib) ->
            assertTrue(ModelCatalog.byId(id)?.role in setOf(ModelRole.ASR, ModelRole.SEMANTIC), id)
            assertTrue(kib in 1..4_000_000, id)
        }
        // Every cleanup model shows a measured figure, so none of their cards says the memory is unknown.
        assertTrue(ModelCatalog.semanticModels.all { it.id in ModelCatalog.measuredMemoryKib })
    }

    @Test
    fun slowLiveTextWarningsNameStreamingSpeechModelsSlowerThanSpeech() {
        assertTrue(ModelCatalog.slowLiveTextFactor.isNotEmpty())
        ModelCatalog.slowLiveTextFactor.forEach { (id, factor) ->
            val model = ModelCatalog.byId(id)
            assertTrue(model?.role == ModelRole.ASR && model.streaming, id)
            assertTrue(factor > 1.0, id)
        }
    }

    @Test
    fun benchmarkComparisonUsesACompatibleLanguageWithoutChangingThePrimaryChoice() {
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val parakeet = requireNotNull(ModelCatalog.byId("parakeet-tdt-v3-int8"))
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val whisper = requireNotNull(ModelCatalog.byId("whisper-base-int8"))
        val detector = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val automatic = RecognitionChoice(orukeet, null)
        val czech = RecognitionChoice(whisper, "cs")
        assertEquals(RecognitionChoice(parakeet, null), modelTrialComparison(automatic, parakeet))
        assertEquals(RecognitionChoice(english, "en"), modelTrialComparison(automatic, english))
        assertEquals(RecognitionChoice(parakeet, null), modelTrialComparison(czech, parakeet))
        assertEquals(RecognitionChoice(whisper, "en"), modelTrialComparison(RecognitionChoice(english, "en"), whisper))
        assertNull(modelTrialComparison(czech, english))
        assertNull(modelTrialComparison(automatic, orukeet))
        assertNull(modelTrialComparison(automatic, detector))
    }

    @Test
    fun voxLinguaUsesCanonicalLabelsAndTheDetectorRole() {
        val vox = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        assertTrue(vox in ModelCatalog.detectors && vox !in ModelCatalog.asrModels)
        assertTrue(setOf("cs", "sk", "en", "he").all(vox.languages::contains))
        assertFalse("iw" in vox.languages)
        assertEquals(107, vox.languages.size)
        assertEquals(26_602_818L, vox.totalBytes)
    }

    @Test
    fun onlyVoxLinguaAddsRealAudioAroundTheFinalRoutingWindow() {
        val vox = requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val whisper = ModelCatalog.byId("whisper-base-lid")
        val rate = AudioCapture.SAMPLE_RATE
        val audio = FloatArray(20 * rate)
        val padded = CapturedSpeech(audio, SpeechGate.Bounds(2 * rate until 8 * rate, 6 * rate))
        assertEquals(2 * rate until 8 * rate, padded.routingRange(whisper))
        assertEquals(19_200 until 140_800, padded.routingRange(vox))
        val separatedTail = padded.copy(bounds = padded.bounds.copy(routingEndLimit = 136_192))
        assertEquals(19_200 until 136_192, separatedTail.routingRange(vox))
        val capped = CapturedSpeech(audio, SpeechGate.Bounds(rate until 15 * rate, 14 * rate))
        assertEquals(rate until 11 * rate, capped.routingRange(vox))
        val atEdges = CapturedSpeech(FloatArray(3 * rate), SpeechGate.Bounds(320 until 3 * rate, 3 * rate - 320))
        assertEquals(atEdges.samples.indices, atEdges.routingRange(vox))
        val short = CapturedSpeech(audio, SpeechGate.Bounds(rate until 28_800, 12_800))
        assertEquals(rate until 28_800, short.routingRange(vox))
    }

    @Test
    fun constrainedMemoryDefersLargeEditorForHeavyPreviewModels() {
        val nemotron = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        val unified = requireNotNull(ModelCatalog.byId("parakeet-unified-en-560ms-int8"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val large = requireNotNull(ModelCatalog.byId("qwen3-17b-editing"))
        val small = requireNotNull(ModelCatalog.byId("qwen3-06b-editing"))
        val installed = setOf(nemotron.id, zipformer.id)
        val configuration = SpeakConfig(activeModelId = zipformer.id, language = "en", routingEnabled = true,
            detectorModelId = "whisper-base-lid", routes = mapOf("cs" to nemotron.id, "en" to zipformer.id))
        val huaweiRam = 5_765_952L * 1_024
        val czech = SpeakSettings.selectModel(configuration, "cs", installed)
        val english = SpeakSettings.selectModel(configuration, "en", installed)

        assertFalse(ModelCatalog.allowsLiveCleanup(czech, large, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(czech, small, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(english, large, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(czech, large, 6L * 1_024 * 1_024 * 1_024))
        assertFalse(ModelCatalog.allowsLiveCleanup(unified, large, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(unified, small, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(unified, large, 6L * 1_024 * 1_024 * 1_024))
        assertFalse(ModelCatalog.allowsLiveCleanup(orukeet, large, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(orukeet, small, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(orukeet, large, 6L * 1_024 * 1_024 * 1_024))
        // Gemma 4 E2B reached the same process memory as Qwen3 1.7B on the Huawei.
        val gemma = requireNotNull(ModelCatalog.byId(ModelCatalog.GEMMA_E2B_MODEL_ID))
        assertFalse(ModelCatalog.allowsLiveCleanup(orukeet, gemma, huaweiRam))
        assertTrue(ModelCatalog.allowsLiveCleanup(english, gemma, huaweiRam))
    }

    @Test
    fun catalogPreservesRareLanguagesAndWritingVariantsWithoutInventedMeasurements() {
        val omni = requireNotNull(ModelCatalog.byId("omnilingual-300m-int8"))
        assertEquals(1_650, omni.languages.size)
        assertEquals(1_672, omni.languageVariants.size)
        assertTrue("cs" in omni.languages && "aae" in omni.languages && "yue" in omni.languages)
        assertTrue("el-Grek-x-cypr1249" in omni.languageVariants)
        assertTrue("lld-Latn-x-gherd" in omni.languageVariants)
        assertFalse(omni.manualLanguage)
        assertEquals(99, ModelCatalog.whisperLanguages.size)
        assertTrue(ModelCatalog.models.all { it.minRamBytes == null })
        assertTrue(omni.benchmarks.isEmpty())
        val parakeet = requireNotNull(ModelCatalog.byId("parakeet-tdt-v3-int8"))
        assertTrue(parakeet.autoLanguage && !parakeet.manualLanguage && !parakeet.languageIdentification)
        assertEquals(25, parakeet.languages.size)
        assertTrue(setOf("cs", "en").all(parakeet.languages::contains))
        assertEquals(670_576_784L, parakeet.totalBytes)
        val publishedParakeet = parakeet.benchmarks.filter { it.sourceUrl.startsWith(parakeet.sourceUrl.replace("/tree/", "/blob/")) }
        assertEquals(setOf("de", "en", "es", "fr"), publishedParakeet.map { it.language }.toSet())
        val orukeet = requireNotNull(ModelCatalog.byId("orukeet-v0-1-0-int8"))
        assertEquals(ModelFamily.PARAKEET, orukeet.family)
        assertEquals(parakeet.languages, orukeet.languages)
        assertTrue(orukeet.autoLanguage && !orukeet.manualLanguage && !orukeet.languageIdentification && !orukeet.streaming)
        assertEquals(parakeet.files.map(ModelFile::name), orukeet.files.map(ModelFile::name))
        assertEquals(parakeet.files.last().sha256, orukeet.files.last().sha256)
        assertTrue(orukeet.files.all {
            it.url.startsWith("https://huggingface.co/oruk/orukeet/resolve/eac739d754bb171287930e6e63386f5b88f8179e/onnx/sherpa-v0.1.0-int8/")
        })
        assertEquals(671_476_984L, orukeet.totalBytes)
        assertEquals("CC-BY-SA-4.0", orukeet.license)
        assertEquals(setOf("cs", "en"), orukeet.benchmarks.map { it.language }.toSet())
        val czechComparison = comparableBenchmarks(listOf(parakeet, orukeet), "cs")
        assertEquals(setOf(parakeet.id, orukeet.id), czechComparison.keys)
        assertEquals(setOf("zipformer-en-streaming", "nemotron-3-5-streaming-560ms-int8", "parakeet-unified-en-560ms-int8"),
            ModelCatalog.models.filter { it.streaming }.map { it.id }.toSet())
        val nemotron = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        assertEquals(28, nemotron.languages.size)
        assertTrue(nemotron.languages.containsAll(listOf("cs", "en", "ja", "vi", "zh")))
        assertTrue(nemotron.autoLanguage && nemotron.manualLanguage && nemotron.streaming && !nemotron.languageIdentification)
        assertEquals(682_215_356L, nemotron.totalBytes)
        assertEquals("OpenMDW-1.1", nemotron.license)
        assertEquals(setOf("cs", "en"), nemotron.benchmarks.map { it.language }.toSet())
        assertTrue(nemotron.files.all {
            it.url.startsWith("https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11/resolve/ab43d895f5985b1bbab8b6eac8607fcdc05343f3/")
        })
        val parakeetV2 = requireNotNull(ModelCatalog.byId("parakeet-tdt-v2-int8"))
        assertEquals(ModelFamily.PARAKEET, parakeetV2.family)
        assertEquals(setOf("en"), parakeetV2.languages)
        assertTrue(!parakeetV2.autoLanguage && parakeetV2.manualLanguage && !parakeetV2.streaming)
        assertEquals(parakeet.files.map(ModelFile::name), parakeetV2.files.map(ModelFile::name))
        assertEquals(661_288_526L, parakeetV2.totalBytes)
        assertEquals("CC-BY-4.0", parakeetV2.license)
        // Both READMEs score the same English FLEURS clips with one harness, so the results rank together.
        val v2English = parakeetV2.benchmarks.single {
            it.sourceUrl.startsWith(parakeetV2.sourceUrl.replace("/tree/", "/blob/"))
        }
        val v3English = publishedParakeet.single { it.language == "en" }
        assertEquals(6.48, v2English.errorRate)
        assertEquals(v3English.copy(errorRate = v2English.errorRate, sourceUrl = v2English.sourceUrl), v2English)
        for (size in listOf("tiny", "base", "small")) {
            val detector = requireNotNull(ModelCatalog.byId("whisper-$size-lid"))
            val recognizer = requireNotNull(ModelCatalog.byId("whisper-$size-int8"))
            assertEquals(ModelRole.LANGUAGE_DETECTOR, detector.role)
            assertTrue(detector.languageIdentification)
            assertTrue(detector.benchmarks.isEmpty())
            assertEquals(recognizer.languages, detector.languages)
            assertEquals(recognizer.files, detector.files)
        }
    }

    @Test
    fun englishPacksExposeTheirSupportedModesAndCompleteDownloadSizes() {
        val unified = requireNotNull(ModelCatalog.byId("parakeet-unified-en-560ms-int8"))
        val moonshine = requireNotNull(ModelCatalog.byId("moonshine-tiny-en-quantized"))
        assertTrue(unified.streaming)
        assertFalse(moonshine.streaming)
        assertEquals(663_048_978L, unified.totalBytes)
        assertEquals(44_256_550L, moonshine.totalBytes)
        for (model in listOf(unified, moonshine)) {
            assertEquals(setOf("en"), model.languages)
            assertFalse(model.autoLanguage)
            assertFalse(model.languageIdentification)
            val config = SpeakConfig(activeModelId = model.id, language = "en")
            assertEquals(model, SpeakSettings.selectModel(config, null, setOf(model.id)))
            assertFailsWith<IllegalArgumentException> {
                SpeakSettings.selectModel(config.copy(language = "cs"), null, setOf(model.id))
            }
        }
    }

    @Test
    fun fastConformerIsFixedCzechAndOnlyAcceptsItsPinnedReleaseFiles() {
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        assertEquals(setOf("cs"), model.languages)
        assertFalse(model.autoLanguage)
        assertFalse(model.directLivePreview)
        val config = SpeakConfig(activeModelId = model.id, language = "cs")
        val installed = setOf(model.id)
        assertEquals(RecognitionChoice(model, "cs"), SpeakSettings.selectRecognition(config, null, installed))
        assertFailsWith<ModelIntegrityException> { SpeakSettings.selectRecognition(config, null, emptySet()) }
        assertNull(SpeakSettings.automaticFallbackModel(config))
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.selectRecognition(config.copy(language = "en"), null, installed)
        }

        assertEquals(21_061_633L, model.totalBytes)
        assertFailsWith<IllegalArgumentException> { model.copy(id = "other-ctc") }
        val graph = model.files.first()
        val tokens = model.files.last()
        assertFailsWith<IllegalArgumentException> { model.copy(files = listOf(graph.copy(url = tokens.url))) }
        val mutableUrl = graph.url.replaceBeforeLast('/', "https://github.com/Majkey25/selia-speak/releases/latest/download")
        assertFailsWith<IllegalArgumentException> { model.copy(files = listOf(graph.copy(url = mutableUrl))) }
    }

    @Test
    fun integrityMetadataRejectsTraversalMutableRevisionsAndInvalidSuffixes() {
        val model = ModelCatalog.asrModels.first()
        assertFailsWith<IllegalArgumentException> { model.copy(id = "../outside") }
        assertFailsWith<IllegalArgumentException> {
            model.copy(files = listOf(model.files.first().copy(name = "../outside")))
        }
        assertFailsWith<IllegalArgumentException> {
            model.copy(files = listOf(model.files.first().copy(url = model.files.first().url.replace(Regex("/resolve/[a-f0-9]{40}/"), "/resolve/main/"))))
        }
        assertFailsWith<IllegalArgumentException> {
            model.copy(files = listOf(model.files.first().copy(sha256 = model.files.first().sha256 + "junk")))
        }
        assertFailsWith<IllegalArgumentException> {
            model.copy(files = listOf(model.files.first().copy(url = model.files.first().url + "?revision=main")))
        }
    }

    @Test
    fun routingUsesOnlyExplicitInstalledAssignmentsAndNeverAnUnmappedFallback() {
        val config = SpeakConfig(
            activeModelId = "whisper-tiny-int8", routingEnabled = true, detectorModelId = "whisper-tiny-lid",
            routes = mapOf("cs" to "omnilingual-300m-int8", "en" to "zipformer-en-streaming"),
        )
        val installed = setOf("whisper-tiny-int8", "omnilingual-300m-int8", "zipformer-en-streaming")
        assertEquals("omnilingual-300m-int8", SpeakSettings.selectModel(config, "cs", installed).id)
        assertEquals("zipformer-en-streaming", SpeakSettings.selectModel(config, "en", installed).id)
        assertFailsWith<IllegalStateException> { SpeakSettings.selectModel(config, "de", installed) }
        assertFailsWith<IllegalStateException> { SpeakSettings.selectModel(config, "cs", installed - "omnilingual-300m-int8") }
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.selectModel(config.copy(routes = mapOf("cs" to "zipformer-en-streaming")), "cs", installed)
        }
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.selectModel(SpeakConfig(activeModelId = "omnilingual-300m-int8", language = "cs"), null, installed)
        }
    }

    @Test
    fun nemotronAcceptsSupportedManualLanguagesAndAutomaticModeWhileParakeetV2StaysEnglish() {
        val nemotron = "nemotron-3-5-streaming-560ms-int8"
        val installed = setOf(nemotron, "parakeet-tdt-v2-int8")
        for (language in listOf("cs", "en", "de", "ja", "vi", "zh", null)) {
            assertEquals(nemotron, SpeakSettings.selectModel(SpeakConfig(activeModelId = nemotron, language = language), null, installed).id)
        }
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.selectModel(SpeakConfig(activeModelId = nemotron, language = "el"), null, installed)
        }
        val routed = SpeakConfig(activeModelId = nemotron, routingEnabled = true, detectorModelId = "whisper-tiny-lid",
            routes = mapOf("cs" to nemotron, "en" to "parakeet-tdt-v2-int8"))
        assertEquals(nemotron, SpeakSettings.selectModel(routed, "cs", installed).id)
        assertEquals("parakeet-tdt-v2-int8", SpeakSettings.selectModel(routed, "en", installed).id)
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.selectModel(SpeakConfig(activeModelId = "parakeet-tdt-v2-int8"), null, installed)
        }
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.selectModel(routed.copy(routes = mapOf("cs" to "parakeet-tdt-v2-int8")), "cs", installed)
        }
    }
}
