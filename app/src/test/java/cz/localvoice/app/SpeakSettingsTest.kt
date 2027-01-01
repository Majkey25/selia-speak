package cz.localvoice.app

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SpeakSettingsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val fakeModelDirectories = mutableSetOf<File>()

    @After
    fun removeFakeModels() {
        // Robolectric can retain each sandbox until JVM exit. These fixtures use real model sizes.
        fakeModelDirectories.forEach { directory -> check(directory.deleteRecursively()) }
    }

    @Before
    fun resetSettings() {
        context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun previewHoldsWordsTheStreamingRecognizerRetracted() = runBlocking {
        val rate = AudioCapture.SAMPLE_RATE
        val hold = DictationRecognition.ContinuousPreviewHold("en", listOf("cs"))
        val speech = FloatArray(rate / 4) { if (it % 2 == 0) 0.04f else -0.04f }
        suspend fun feed(text: String, raw: String, language: String = "en") = hold.run {
            observe(speech)
            approve(RecognitionResult(text, "en"), raw) { language }
        }

        repeat(5) { assertNull(feed("Send four.", "send four")) }
        assertNull(feed("Send more.", "send more"))
        repeat(2) { assertNull(feed("Send more.", "send more")) }
        assertEquals(RecognitionResult("Send more.", "en"), feed("Send more today.", "send more today"))
        assertNull(feed("Send more today.", "send more today"))
        assertNull(feed("Send more today, please.", "send more today please"))
        assertEquals(RecognitionResult("Send more today.", "en"), feed("Send more today, please.", "send more today please"))
        repeat(2) { assertNull(feed("Send more today, please.", "send more today please")) }
        assertEquals(RecognitionResult("Send more today, please.", "en"),
            feed("Send more today, please. Call.", "send more today please call", "ko"))
    }

    @Test
    fun previewReleasesAnUnchangedVerifiedTailDuringAnAmbiguousLanguageCheck() = runBlocking {
        val rate = AudioCapture.SAMPLE_RATE
        val speech = FloatArray(rate / 4) { if (it % 2 == 0) 0.04f else -0.04f }
        for (retracted in listOf(false, true)) {
            val hold = DictationRecognition.ContinuousPreviewHold("en", listOf("cs"))
            suspend fun feed(text: String, raw: String, language: String = "en") = hold.run {
                observe(speech)
                approve(RecognitionResult(text, "en"), raw) { language }
            }

            repeat(4) { assertNull(feed("Send.", "send")) }
            assertNull(feed("Send later.", "send later"))
            assertEquals(RecognitionResult("Send.", "en"), feed("Send later.", "send later"))
            if (retracted) assertNull(feed("Send.", "send")) else assertNull(feed("Send later.", "send later"))
            assertNull(feed("Send later.", "send later"))
            val expected = if (retracted) null else RecognitionResult("Send later.", "en")
            assertEquals(expected, feed("Send later.", "send later", "ko"))
        }
    }

    @Test
    fun previewDoesNotCombineLanguageVotesAcrossSilence() = runBlocking {
        val samples = AudioCapture.SAMPLE_RATE * 3 / 2
        val hold = DictationRecognition.ContinuousPreviewHold("en", listOf("cs"))
        val speech = FloatArray(samples) { if (it % 2 == 0) 0.04f else -0.04f }
        val result = RecognitionResult("Send.", "en")
        hold.observe(speech)
        hold.approve(result, "send") { "cs" }
        assertFalse(hold.confirmedSwitch)
        assertEquals("cs", hold.lastVoicedLanguage)
        hold.observe(FloatArray(samples))
        hold.approve(result, "send") { error("Silence must not reach the detector") }
        assertEquals("cs", hold.lastVoicedLanguage)
        hold.observe(speech)
        hold.approve(result, "send") { "cs" }
        assertFalse(hold.confirmedSwitch)
    }

    @Test
    fun previewKeepsCheckingNewSpeechWhenEnglishStopsProducingWords() = runBlocking {
        val rate = AudioCapture.SAMPLE_RATE
        val hold = DictationRecognition.ContinuousPreviewHold("en", listOf("cs"))
        val speech = FloatArray(rate * 3 / 2) { if (it % 2 == 0) 0.04f else -0.04f }
        val result = RecognitionResult("Send.", "en")
        repeat(2) { index ->
            hold.observe(speech)
            assertEquals(if (index == 1) result else null, hold.approve(result, "send") { "en" })
        }
        assertEquals("en", hold.lastVoicedLanguage)

        val quarterSecond = speech.copyOf(rate / 4)
        var switchDetected = false
        repeat(20) {
            if (!switchDetected) {
                hold.observe(quarterSecond)
                val approved = hold.approve(result, "send") { "cs" }
                assertTrue(approved == null || approved == result)
                switchDetected = hold.confirmedSwitch
            }
        }
        assertTrue(switchDetected, "A new spoken language can leave the English hypothesis unchanged")
    }

    @Test fun spokenLineBreaksAreOptInAndDoNotChangeCleanupOrTheCorrectionCue() {
        val original = SpeakConfig(correctionCue = "opravit diktát")
        SpeakSettings.save(context, original)
        assertFalse(SpeakSettings.load(context).spokenLineBreaks)
        SpeakSettings.setSpokenLineBreaks(context, true)
        assertEquals(original.copy(spokenLineBreaks = true), SpeakSettings.load(context))
        SpeakSettings.setSpokenLineBreaks(context, false)
        assertEquals(original, SpeakSettings.load(context))
    }

    @Test fun correctionCuePersistsIndependentlyOfContextualCleanup() {
        val original = SpeakConfig(livePreview = false)
        SpeakSettings.save(context, original)
        assertNull(SpeakSettings.load(context).correctionCue)

        SpeakSettings.setCorrectionCue(context, " Oprava diktátu ")
        val configured = original.copy(correctionCue = "Oprava diktátu")
        assertEquals(configured, SpeakSettings.load(context))
        assertFailsWith<IllegalArgumentException> { SpeakSettings.setCorrectionCue(context, "Oprava. Jiná věta") }
        assertEquals(configured, SpeakSettings.load(context))

        SpeakSettings.setCorrectionCue(context, "")
        assertEquals(original, SpeakSettings.load(context))
    }

    @Test fun correctionCueProposesOnlyThePrecedingSentence() {
        val cue = "Oprava diktátu"
        val original = "Objednávka má číslo 17.\nSchůzka bude v úterý. OPRAVA DIKTÁTU. Schůzka bude ve čtvrtek. Zápis pošlu."
        assertEquals("Objednávka má číslo 17.\nSchůzka bude ve čtvrtek. Zápis pošlu.",
            SpokenCorrectionCue.proposal(original, cue))
        assertEquals("I'll check later. Please send six.", SpokenCorrectionCue.proposal(
            "I'll check later. Please send two. Dictation correction. Please send six.", "Dictation correction"))
    }

    @Test fun correctionCueIgnoresQuotationsAndIncompleteOrRepeatedCommands() {
        val cue = "Oprava diktátu"
        val inputs = listOf(
            "Ještě neplať 1 250 Kč. Promiň. Účet je zablokovaný.",
            "Petr řekl: „Pošli dvě kopie. Oprava diktátu. Pošli jednu kopii.“",
            "Napiš /stop a slova oprava diktátu. Vstup stojí 1 250 Kč.",
            "Oprava diktátu. Pošli jednu kopii.",
            "Pošli dvě kopie. Oprava diktátu.",
            "Pošli dvě kopie. Oprava diktátu. Pošli jednu kopii. Oprava diktátu. Pošli tři kopie.",
            "Pošli dvě kopie. Oprava diktátu. Oprava diktátu, pošli jednu kopii.",
            "Pošli dvě kopie. Oprava diktátu, prosím. Oprava diktátu. Pošli jednu kopii.",
        )
        inputs.forEach { assertNull(SpokenCorrectionCue.proposal(it, cue), it) }
        assertNull(SpokenCorrectionCue.proposal("Pošli dvě kopie. Oprava diktátu. Pošli jednu kopii.", null))
        assertTrue(SpokenCorrectionCue.occursIn("Citoval jsem „OPRAVA DIKTÁTU“.", cue))
        assertFalse(SpokenCorrectionCue.occursIn("This is incorrect.", "correct"))
        assertFalse(SpokenCorrectionCue.occursIn("Je to cafe\u0301.", "cafe"))
    }

    @Test fun correctionCueMatchesEquivalentAccentsWithoutRewritingTheRestOfTheTranscript() {
        val cue = "Oprava diktátu"
        val decomposed = "OPRAVA DIKTA\u0301TU"
        val opening = "Oprava diktátů počká.\nC\u030Císlo je 17. "
        val restatement = "Termín je ve str\u030Cedu."
        for ((configured, spoken) in listOf(cue to decomposed, decomposed to cue)) {
            val text = opening + "Termín je v úterý. " + spoken + ". " + restatement
            assertTrue(SpokenCorrectionCue.occursIn(text, configured))
            assertEquals(opening + restatement, SpokenCorrectionCue.proposal(text, configured))
        }
        assertFalse(SpokenCorrectionCue.occursIn("Oprava diktatu.", cue))
    }

    @Test fun recoveredPreviewDoesNotBypassTheFinalLanguageCheckOnShortSpeech() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id))
        val preview = SessionRecognition(RecognitionChoice(english, "en"), RecognitionResult("preview", "en"),
            languageContextSamples = ROUTING_PREVIEW_RETRY_SAMPLES, requiresFinalLanguageCheck = true)
        val audio = FloatArray(AudioCapture.SAMPLE_RATE / 2)
        val recognition = DictationRecognition(context)

        assertFailsWith<MissingLanguageRouteException> {
            recognition.finish(config, preview, false, audio, SpeechGate.Bounds(audio.indices, audio.size),
                verifyModel = { error("No speech model may be opened without a final language") },
                detectLanguage = { samples ->
                    assertEquals(audio.size, samples.size)
                    null
                },
                retireLiveCleanup = {})
        }
    }

    @Test fun anInstalledOrukeetRouteCanPreviewWithoutAStreamingRoute() {
        val czech = ModelCatalog.ORUKEET_MODEL_ID
        val english = "parakeet-tdt-v3-int8"
        val config = SpeakConfig(routes = mapOf("cs" to czech, "en" to english))

        assertTrue(config.hasLivePreviewRoute { it.id in setOf(czech, english) })
        assertFalse(config.hasStreamingRoute { it.id in setOf(czech, english) })
        assertFalse(config.hasLivePreviewRoute { it.id == english })
    }

    @Test fun retriesAnEmptyEnglishStreamOnlyWhenTheCaptureContainsSpeech() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id))
        val audio = FloatArray(AudioCapture.SAMPLE_RATE)
        val bounds = SpeechGate.Bounds(audio.indices, audio.size, ordinaryOnset = true)

        suspend fun finish(text: String, hasSpeech: Boolean,
            failure: Throwable = IllegalStateException("The recognizer is unavailable"),
        ): Pair<Int, List<ModelSpec>> {
            var speechChecks = 0
            val verified = mutableListOf<ModelSpec>()
            val recognition = DictationRecognition(context, confirmTailSpeech = { samples, span ->
                assertSame(audio, samples)
                assertEquals(bounds.audio, span)
                speechChecks++
                hasSpeech
            })
            val preview = SessionRecognition(RecognitionChoice(english, "en"),
                RecognitionResult(text, "en"), languageContextSamples = audio.size)
            val result = recognition.finish(config, preview, false, audio, bounds, verifyModel = { model ->
                verified.add(model)
                throw failure
            }, detectLanguage = { error("The established English route does not need another detection") },
                retireLiveCleanup = {})
            assertSame(preview, result)
            return speechChecks to verified
        }

        assertEquals(1 to listOf(english), finish(" ", hasSpeech = true))
        assertEquals(1 to emptyList<ModelSpec>(), finish("", hasSpeech = false))
        assertEquals(0 to emptyList<ModelSpec>(), finish("A complete sentence.", hasSpeech = true))
        assertEquals(1 to listOf(english), finish("", hasSpeech = true, failure = UnsatisfiedLinkError()))
        assertFailsWith<CancellationException> { finish("", hasSpeech = true, failure = CancellationException()) }
    }

    @Test fun anInstalledVoxLinguaOrukeetFallbackCanPreviewWithOnlyBatchRoutes() {
        val english = "parakeet-tdt-v2-int8"
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val config = SpeakConfig(activeModelId = english, routingEnabled = true, routes = mapOf("en" to english),
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routingAutomaticFallback = true, routingFallbackModelId = orukeet)
        val installed = setOf(english, orukeet, ModelCatalog.VOXLINGUA_MODEL_ID)

        assertTrue(config.hasLivePreviewRoute { it.id in installed })
        assertFalse(config.hasLivePreviewRoute { it.id in setOf(english, orukeet) })
        assertFalse(config.hasLivePreviewRoute { it.id == english })
        assertFalse(config.copy(routingAutomaticFallback = false).hasLivePreviewRoute { it.id in installed })
        assertFalse(config.copy(detectorModelId = "whisper-base-lid").hasLivePreviewRoute { true })
        assertFalse(config.copy(routingFallbackModelId = english).hasLivePreviewRoute { it.id in installed })
    }

    @Test fun anUnmatchedFinalOpeningRetriesOnNewSpeechBeforeUsingAutomaticFallback() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId("whisper-base-int8"))
        markModelInstalled(english.id)
        val czechMarker = markModelInstalled(czech.id)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech.id))
        val rate = AudioCapture.SAMPLE_RATE
        val audio = FloatArray(14 * rate) { if (it < ROUTING_FINAL_SAMPLES) 0.1f else 0.2f }
        val routingEnd = 13 * rate
        val bounds = SpeechGate.Bounds(audio.indices, audio.size, routingEndLimit = routingEnd)
        val tailSpeech = 10 * rate + 600 * rate / 1_000

        suspend fun finish(
            settings: SpeakConfig, vararg labels: String?, expectMissingCzech: Boolean = false, failOnCheck: Int = 0,
            afterPause: Boolean = false, checkedOpening: Pair<FloatArray, String?>? = null, expectReuse: Boolean = false,
        ): RecognitionChoice? {
            val input = if (afterPause) audio.copyOf().apply {
                for (i in tailSpeech until size) this[i] = if (i % 2 == 0) 0.2f else -0.2f
            } else audio
            val chosen = IllegalStateException("Reached selected speech model")
            var selection: RecognitionChoice? = null
            var calls = 0
            val recognizer = DictationRecognition(context) { model, language ->
                selection = RecognitionChoice(model, language)
                throw chosen
            }
            try {
                recognizer.finish(settings, null, false, input, bounds, verifyModel = {},
                    detectLanguage = { samples ->
                        val expected = when (calls + if (expectReuse) 1 else 0) {
                            0 -> input.copyOf(ROUTING_FINAL_SAMPLES)
                            1 -> input.copyOfRange(routingEnd - 4 * rate, routingEnd)
                            2 -> input.copyOfRange(routingEnd - 8 * rate, routingEnd)
                            3 -> input.copyOfRange(tailSpeech - 120 * rate / 1_000, routingEnd)
                            else -> error("Unexpected language check")
                        }
                        assertTrue(expected.contentEquals(samples))
                        assertTrue(calls < labels.size, "A resolved route must stop further checks")
                        val label = labels[calls++]
                        if (calls == failOnCheck) throw LanguageDetectorException(IllegalStateException("Detector unavailable"))
                        label
                    }, checkedOpening = checkedOpening, retireLiveCleanup = {})
                error("Expected a route selection or rejection")
            } catch (error: MissingLanguageRouteException) {
                assertNull(selection)
                if (expectMissingCzech) {
                    assertEquals("cs", error.detectedLanguage)
                    assertEquals(czech.id, error.configuredModelId)
                }
            } catch (error: IllegalStateException) {
                assertEquals(chosen.message, error.message)
            }
            assertEquals(labels.size, calls)
            return selection
        }

        val withFallback = config.copy(routingAutomaticFallback = true, routingFallbackModelId = czech.id)
        val opening = audio.copyOf(ROUTING_FINAL_SAMPLES)
        assertEquals(RecognitionChoice(czech, "cs"),
            finish(config, "cs", checkedOpening = opening to "pl", expectReuse = true))
        assertEquals(RecognitionChoice(czech, "cs"),
            finish(config, "hu", "cs", checkedOpening = opening to null, expectReuse = true))
        val changedOpening = opening.copyOf().apply { this[0] = 0.3f }
        assertEquals(RecognitionChoice(czech, "cs"), finish(config, "pl", "cs", checkedOpening = changedOpening to "en"))
        assertEquals(RecognitionChoice(czech, "cs"), finish(config, "pl", "cs"))
        assertEquals(RecognitionChoice(czech, "cs"), finish(withFallback, "pl", "cs"))
        assertEquals(RecognitionChoice(czech, "cs"), finish(withFallback, "pl", "hu", "cs"))
        assertEquals(RecognitionChoice(czech, "cs"), finish(withFallback, "pl", "hu", "sk", "cs", afterPause = true))
        assertEquals(RecognitionChoice(czech, null), finish(withFallback, "pl", "hu", "sk", "sk", afterPause = true))
        assertEquals(RecognitionChoice(czech, null), finish(withFallback, "pl", "hu", "sk", "cs",
            failOnCheck = 4, afterPause = true))
        assertEquals(RecognitionChoice(english, "en".takeIf { english.manualLanguage }),
            finish(config, "en"))
        assertNull(finish(config, "sk", "sl", "pl"))
        assertEquals(RecognitionChoice(czech, null), finish(withFallback, "sk", null, "sl"))
        assertEquals(RecognitionChoice(czech, null), finish(withFallback, "sk", null, failOnCheck = 2))
        assertNull(finish(config.copy(detectorModelId = "whisper-base-lid"), "pl"))
        assertTrue(czechMarker.delete())
        assertNull(finish(config, "cs"))
        val automaticFallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        markModelInstalled(automaticFallback.id)
        val withSeparateFallback = withFallback.copy(routingFallbackModelId = automaticFallback.id)
        assertNull(finish(withSeparateFallback, "pl", "cs", expectMissingCzech = true))
        assertNull(finish(withSeparateFallback, "cs", expectMissingCzech = true,
            checkedOpening = opening to "pl", expectReuse = true))
        assertNull(finish(config, "pl", "cs", expectMissingCzech = true))
        assertNull(finish(withSeparateFallback, "pl", "hu", "cs", expectMissingCzech = true))
        assertEquals(RecognitionChoice(automaticFallback, null), finish(withSeparateFallback, "pl", "sk", "sl"))
    }

    @Test fun preservesTwoConfiguredLanguagesWhenTheShortCombinedWindowIsUnassigned() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english, fallback).forEach { markModelInstalled(it.id) }
        val czechMarker = markModelInstalled(czech.id)
        val settings = SpeakConfig(activeModelId = english.id, livePreview = false, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech.id),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true, routingAutomaticFallback = false)
        val rate = AudioCapture.SAMPLE_RATE
        val audio = FloatArray(9 * rate) { index ->
            if (index in 4 * rate until 5 * rate) 0f
            else (if (index % 2 == 0) 0.1f else -0.1f) * if (index < 4 * rate) 1f else 2f
        }
        val bounds = SpeechGate.Bounds(audio.indices, audio.size)

        suspend fun choose(tail: String?, head: String? = "en", confirmed: Boolean = true,
            config: SpeakConfig = settings, missingModel: String? = null,
        ): RecognitionChoice? {
            var selection: RecognitionChoice? = null
            val selected = IllegalStateException("Selected model")
            val recognition = DictationRecognition(context, confirmTailSpeech = { _, _ -> confirmed }) { model, language ->
                selection = RecognitionChoice(model, language)
                throw selected
            }
            try {
                recognition.finish(config, null, false, audio, bounds, verifyModel = {},
                    detectLanguage = { window ->
                        if (window.contentEquals(audio)) "pl" else {
                            assertTrue(window.all { it == 0f || kotlin.math.abs(it) == 0.2f },
                                "The retry must exclude the first phrase")
                            tail
                        }
                    }, previewLanguage = head, retireLiveCleanup = {})
                error("Expected a route selection or rejection")
            } catch (error: MissingLanguageRouteException) {
                assertEquals(missingModel, error.configuredModelId)
                assertNull(selection)
            } catch (error: IllegalStateException) {
                if (selection == null || error.message != selected.message) throw error
            }
            return selection
        }

        assertEquals(RecognitionChoice(fallback, null), choose("cs"))
        assertNull(choose("sk"))
        assertNull(choose("en"))
        assertNull(choose("cs", head = null))
        assertNull(choose("cs", confirmed = false))
        assertNull(choose("cs", config = settings.copy(routingFallbackOnLanguageChange = false)))
        assertTrue(czechMarker.delete())
        assertNull(choose("cs", missingModel = czech.id))
    }

    @Test fun preservesBothLanguagesWhenTheCombinedWindowCannotConfirmTheSwitch() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english, czech, fallback).forEach { markModelInstalled(it.id) }
        val config = SpeakConfig(activeModelId = english.id, livePreview = false, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech.id),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true, routingAutomaticFallback = false)
        val rate = AudioCapture.SAMPLE_RATE
        val gap = 7 * rate until 15 * rate / 2
        val shortAudio = FloatArray(11 * rate) { index ->
            val level = when {
                index in gap -> 0f
                index < gap.first -> 0.1f
                else -> 0.2f
            }
            if (index % 2 == 0) level else -level
        }
        suspend fun choose(
            combined: String, prefix: String?, head: String = "cs", tail: String = "en",
            changeFallback: Boolean = true, rejectReusedSuffix: Boolean = false,
        ): RecognitionChoice {
            val audio = if (rejectReusedSuffix) shortAudio + FloatArray(rate / 2) else shortAudio
            val bounds = SpeechGate.Bounds(audio.indices, audio.size)
            val suffix = audio.size - 4 * rate until audio.size
            val selected = IllegalStateException("Selected model")
            lateinit var result: RecognitionChoice
            val recognition = DictationRecognition(context, confirmTailSpeech = { _, span ->
                !rejectReusedSuffix || span != suffix
            }) { model, language ->
                result = RecognitionChoice(model, language)
                throw selected
            }
            try {
                recognition.finish(config.copy(routingFallbackOnLanguageChange = changeFallback), null, false,
                    audio, bounds, verifyModel = {}, detectLanguage = { window ->
                        when {
                            window.size == ROUTING_FINAL_SAMPLES -> combined
                            window.size == 4 * rate && combined == "pl" -> "en"
                            window.any { kotlin.math.abs(it) == 0.2f } -> {
                                assertTrue(window.none { kotlin.math.abs(it) == 0.1f },
                                    "The pause-based ending must exclude the first phrase")
                                tail
                            }
                            else -> head
                        }
                    }, previewLanguage = prefix, retireLiveCleanup = {})
                error("Expected model selection")
            } catch (error: IllegalStateException) {
                if (error.message != selected.message) throw error
            }
            return result
        }

        assertEquals(RecognitionChoice(fallback, null), choose("pl", null))
        assertEquals(RecognitionChoice(fallback, null), choose("cs", "cs"))
        assertEquals(english.id, choose("pl", null, head = "sk").model.id)
        assertEquals(english.id, choose("pl", null, changeFallback = false).model.id)
        assertEquals(english.id, choose("pl", null, rejectReusedSuffix = true).model.id)
        assertEquals(czech.id, choose("cs", "cs", tail = "sl").model.id)
        assertEquals(czech.id, choose("cs", "cs", head = "sk").model.id)
    }

    @Test fun checksTheEndingWhenTheFinalOpeningRecoversAMissedPreviewRoute() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        markModelInstalled(english.id)
        markModelInstalled(orukeet.id)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to orukeet.id),
            routingFallbackModelId = orukeet.id, routingFallbackOnLanguageChange = true)
        val opening = FloatArray(ROUTING_FINAL_SAMPLES) { if (it % 2 == 0) 0.1f else -0.1f }
        val tail = FloatArray(2 * AudioCapture.SAMPLE_RATE) { if (it % 2 == 0) 0.2f else -0.2f }
        val audio = opening + tail
        val retry = audio.copyOfRange(audio.size - 8 * AudioCapture.SAMPLE_RATE, audio.size)
        val speech = CapturedSpeech(audio, SpeechGate.Bounds(audio.indices, audio.size))
        val recognition = DictationRecognition(context, confirmTailSpeech = { _, _ -> true })

        suspend fun prepare(
            settings: SpeakConfig, ending: String, expectTail: Boolean, openingLanguage: String = "en",
            expectRetry: Boolean = false,
        ): RecognitionChoice {
            val checked = mutableListOf<Int>()
            val prepared = recognition.prepareRoutedOrukeet(settings, null, { opening },
                verifyModel = { error("Preparation must leave the final decode to Stop") },
                detectLanguage = { samples ->
                    checked += samples.size
                    if (checked.size == 1) {
                        assertTrue(opening.contentEquals(samples))
                        openingLanguage
                    } else {
                        val expected = if (checked.size == 2) tail else retry
                        assertTrue(expected.contentEquals(samples))
                        ending
                    }
                },
                verifyCandidate = { error("A possible switch must be checked before opening a batch model") },
                finalAudio = { speech },
            )
            assertEquals(listOfNotNull(opening.size, tail.size.takeIf { expectTail }, retry.size.takeIf { expectRetry }), checked)
            return checkNotNull(prepared).choice
        }

        assertEquals(RecognitionChoice(orukeet, null), prepare(config, "cs", expectTail = true))
        assertEquals(RecognitionChoice(english, "en"), prepare(config, "en", expectTail = true))
        assertEquals(RecognitionChoice(english, "en"), prepare(config, "sk", expectTail = true, expectRetry = true))
        assertEquals(RecognitionChoice(english, "en"),
            prepare(config.copy(routingFallbackOnLanguageChange = false), "cs", expectTail = false))
        val noPreview = config.copy(livePreview = false)
        assertEquals(RecognitionChoice(orukeet, null), prepare(noPreview, "cs", expectTail = true))
        assertEquals(RecognitionChoice(english, "en"), prepare(noPreview, "en", expectTail = true))
        assertEquals(RecognitionChoice(english, "en"), prepare(noPreview, "sk", expectTail = true, expectRetry = true))
        val fastConformer = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        markModelInstalled(fastConformer)
        val fastCzech = noPreview.copy(routes = noPreview.routes + ("cs" to fastConformer))
        assertEquals(RecognitionChoice(orukeet, null),
            prepare(fastCzech, "en", expectTail = true, openingLanguage = "cs"))

        val nemotron = "nemotron-3-5-streaming-560ms-int8"
        val whisper = requireNotNull(ModelCatalog.byId("whisper-base-int8"))
        markModelInstalled(nemotron)
        markModelInstalled(whisper.id)
        val withJapanese = config.copy(routes = mapOf("cs" to orukeet.id, "ja" to nemotron),
            routingFallbackModelId = whisper.id)
        assertEquals(RecognitionChoice(whisper, null),
            prepare(withJapanese, "ja", expectTail = true, openingLanguage = "cs"))
        assertEquals(RecognitionChoice(orukeet, "cs"),
            prepare(withJapanese, "cs", expectTail = true, openingLanguage = "cs"))

        val parakeet = requireNotNull(ModelCatalog.byId("parakeet-tdt-v3-int8"))
        markModelInstalled(parakeet.id)
        val bilingualOpening = config.copy(routes = mapOf("cs" to parakeet.id, "en" to english.id),
            routingFallbackModelId = whisper.id)
        val bilingualWithJapanese = bilingualOpening.copy(routes = bilingualOpening.routes + ("ja" to nemotron))
        assertEquals(RecognitionChoice(parakeet, "cs"),
            prepare(bilingualWithJapanese, "en", expectTail = true, openingLanguage = "cs"))
        assertEquals(RecognitionChoice(parakeet, "cs"),
            prepare(bilingualWithJapanese, "sk", expectTail = true, openingLanguage = "cs"))
        assertEquals(RecognitionChoice(whisper, null),
            prepare(bilingualWithJapanese, "ja", expectTail = true, openingLanguage = "cs"))
        assertEquals(RecognitionChoice(parakeet, "cs"),
            prepare(bilingualOpening, "en", expectTail = false, openingLanguage = "cs"))
    }

    @Test fun anUnassignedLanguageAtTheEndKeepsTheConfirmedOpeningRoute() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val fallback = ModelCatalog.ORUKEET_MODEL_ID
        markModelInstalled(english.id)
        markModelInstalled(fallback)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to fallback),
            routingFallbackModelId = fallback, routingAutomaticFallback = true)
        val rate = AudioCapture.SAMPLE_RATE
        val preview = SessionRecognition(RecognitionChoice(english, "en"), RecognitionResult("confirmed", "en"))
        val recognition = DictationRecognition(context)

        suspend fun checkTail(
            detector: String, tailSamples: Int, expectedTail: Int?, enabled: Boolean = true, previewLanguage: String? = "en",
            expectedRetry: Int? = null,
        ) {
            val audio = FloatArray(10 * rate + tailSamples) { if (it % 2 == 0) 0.1f else -0.1f }
            val checked = mutableListOf<Int>()
            val result = recognition.finish(config.copy(detectorModelId = detector, routingFallbackOnLanguageChange = enabled),
                preview, false, audio, SpeechGate.Bounds(audio.indices, audio.size),
                verifyModel = { error("The confirmed English stream should be reused") },
                detectLanguage = { samples ->
                    checked += samples.size
                    if (checked.size == 1) "en" else "sk"
                },
                previewLanguage = previewLanguage, retireLiveCleanup = {})
            assertEquals(preview, result)
            assertEquals(listOfNotNull(10 * rate, expectedTail, expectedRetry), checked, "$detector with $tailSamples tail samples")
        }
        checkTail(ModelCatalog.VOXLINGUA_MODEL_ID, 6 * rate, null, enabled = false)
        checkTail(ModelCatalog.VOXLINGUA_MODEL_ID, 6 * rate, 6 * rate, expectedRetry = 8 * rate)
        checkTail(ModelCatalog.VOXLINGUA_MODEL_ID, 2 * rate - 1, null)
        checkTail(ModelCatalog.VOXLINGUA_MODEL_ID, 2 * rate, 2 * rate, expectedRetry = 8 * rate)
        checkTail(ModelCatalog.VOXLINGUA_MODEL_ID, 2 * rate, 2 * rate, previewLanguage = null, expectedRetry = 8 * rate)
        checkTail("whisper-base-lid", 2 * rate, null)
        checkTail("whisper-base-lid", 3 * rate, 3 * rate)
    }

    @Test fun retriesAMissedEndingWithoutReadingTheConfirmedPrefix() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val rate = AudioCapture.SAMPLE_RATE
        markModelInstalled(english.id)
        markModelInstalled(fallback.id)
        val config = SpeakConfig(activeModelId = english.id, livePreview = false, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to fallback.id),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val audio = FloatArray(15 * rate) { (if (it % 2 == 0) 1 else -1) * (0.02f + it.toFloat() / (16 * rate)) }
        val opening = audio.copyOf(10 * rate)
        val speech = CapturedSpeech(audio, SpeechGate.Bounds(audio.indices, audio.size))
        val recognition = DictationRecognition(context, confirmTailSpeech = { _, span ->
            assertEquals(10 * rate until audio.size, span)
            true
        })
        val windows = mutableListOf<FloatArray>()
        val result = checkNotNull(recognition.prepareRoutedOrukeet(config, null, { opening },
            verifyModel = { error("The selected fallback opens at Stop") },
            detectLanguage = { samples -> windows += samples; listOf("en", "sk", "cs")[windows.lastIndex] },
            verifyCandidate = { error("The selected fallback opens at Stop") },
            previewLanguage = "en",
            finalAudio = { speech },
        ))
        assertEquals(RecognitionChoice(fallback, null), result.choice)
        assertEquals(listOf(10 * rate, 5 * rate, 8 * rate), windows.map { it.size })
        assertTrue(windows.last().contentEquals(audio.copyOfRange(7 * rate, audio.size)))
    }

    @Test fun recognizesAShortSecondLanguageAfterAPauseInTheFinalSixSeconds() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, fallback.id).forEach { markModelInstalled(it) }
        val config = SpeakConfig(activeModelId = english.id, livePreview = false, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true, routingAutomaticFallback = false)
        val rate = AudioCapture.SAMPLE_RATE
        fun phrase(samples: Int, level: Float) = FloatArray(samples) { if (it % 2 == 0) level else -level }
        val first = phrase(13 * rate, 0.1f)
        class Selected(val model: ModelSpec) : RuntimeException()

        suspend fun choose(
            ending: String, gap: Int = rate / 2, endingSamples: Int = 3 * rate, enabled: Boolean = true,
            endingHasSpeech: Boolean = true, previewLanguage: String? = "en", streamed: Boolean = false,
        ): ModelSpec {
            val audio = first + FloatArray(gap) + phrase(endingSamples, 0.2f)
            val preview = if (streamed) SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate) else null
            val recognition = DictationRecognition(context, confirmTailSpeech = { samples, span ->
                endingHasSpeech || span.any { samples[it] == 0.1f }
            })
            return assertFailsWith<Selected> {
                recognition.finish(config.copy(routingFallbackOnLanguageChange = enabled, livePreview = streamed), preview, false,
                    audio, SpeechGate.Bounds(audio.indices, audio.size), verifyModel = { throw Selected(it) },
                    detectLanguage = { window ->
                        when {
                            window.any { it == 0.1f } -> "en"
                            window.any { it == 0.2f } -> ending
                            else -> null
                        }
                    }, previewLanguage = previewLanguage, retireLiveCleanup = {})
            }.model
        }

        assertEquals(english, choose("en"))
        assertEquals(english, choose("sk"))
        assertEquals(english, choose("cs", enabled = false))
        assertEquals(english, choose("cs", gap = 0))
        assertEquals(english, choose("cs", endingSamples = rate))
        assertEquals(english, choose("cs", endingHasSpeech = false))
        assertEquals(fallback, choose("cs"))
        assertEquals(fallback, choose("cs", previewLanguage = null))
        assertEquals(fallback, choose("cs", streamed = true))
    }

    @Test fun recoversTheLanguageAfterAPauseWhenTailTrimmingDropsItsOnset() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, fallback.id).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true, livePreview = false,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        fun phrase(samples: Int, level: Float) = FloatArray(samples) { if (it % 2 == 0) level else -level }
        val audio = phrase(8 * rate, 0.1f) + FloatArray(rate) +
            phrase(11 * rate / 10, 0.2f) + FloatArray(rate / 2) + phrase(8 * rate / 5, 0.2f) + FloatArray(rate / 2)
        val gate = SpeechGate()
        val bounds = gate.speechRange(audio, rate)
        val end = bounds.routingStart + bounds.routingSamples
        val tail = checkNotNull(gate.findSpeechRange(audio, rate, startInclusive = ROUTING_FINAL_SAMPLES, endExclusive = end))
        assertTrue(end - ROUTING_FINAL_SAMPLES >= 2 * rate)
        assertTrue(tail.routingSamples < 2 * rate)
        class Selected(val model: ModelSpec) : RuntimeException()

        suspend fun choose(streaming: Boolean, ending: String, previewLanguage: String?): ModelSpec {
            val preview = SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate).takeIf { streaming }
            val recognition = DictationRecognition(context, confirmTailSpeech = { _, _ -> true })
            return assertFailsWith<Selected> {
                recognition.finish(config.copy(livePreview = streaming), preview, false, audio, bounds,
                    verifyModel = { throw Selected(it) },
                    detectLanguage = { window -> if (window.any { it == 0.1f }) "en" else ending },
                    previewLanguage = previewLanguage, retireLiveCleanup = {})
            }.model
        }

        assertEquals(fallback, choose(streaming = false, "cs", "en"))
        assertEquals(fallback, choose(streaming = true, "cs", "en"))
        assertEquals(english, choose(streaming = true, "sk", "en"))
        assertEquals(fallback, choose(streaming = false, "cs", null))
        assertEquals(english, choose(streaming = false, "sk", null))
        assertEquals(english, choose(streaming = false, "en", null))
        assertEquals(english, choose(streaming = true, "cs", null))

        val speech = CapturedSpeech(audio, bounds)
        val opening = audio.copyOfRange(bounds.routingStart, bounds.routingStart + ROUTING_FINAL_SAMPLES)
        val prepared = DictationRecognition(context, confirmTailSpeech = { _, _ -> true }).prepareRoutedOrukeet(
            config, candidate = null, awaitWindow = { opening },
            verifyModel = { error("Recognition opens at Stop") },
            detectLanguage = { window -> if (window.any { it == 0.1f }) "en" else "cs" },
            verifyCandidate = { error("There is no provisional candidate") },
            finalAudio = { speech },
        )
        val handoff = checkNotNull(prepared?.confirmedSwitch)
        assertSame(speech, handoff.speech)
        assertEquals(RecognitionChoice(fallback, null), handoff.route.choice)
        val retry = checkNotNull(handoff.route.retryEnding)
        val (retryChoice, retrySpan, pause) = retry
        assertEquals(czech, retryChoice.model.id)
        assertEquals("cs", retryChoice.language)
        assertTrue(retrySpan.first <= 9 * rate)
        assertEquals(bounds.audio.last, retrySpan.last)
        assertTrue(pause < retrySpan.first)
        assertTrue(retry.matches(retrySpan))
        assertTrue(retry.matches(pause..retrySpan.last))
        assertFalse(retry.matches(pause - 1..retrySpan.last))
        assertFalse(retry.matches(pause..retrySpan.last - 1))
    }

    @Test fun restoresAPostPauseWindowShortenedByTheEnergyGate() = runBlocking<Unit> {
        val english = "zipformer-en-streaming"
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = ModelCatalog.ORUKEET_MODEL_ID
        listOf(english, czech, fallback).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english, livePreview = false, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english, "cs" to czech),
            routingFallbackModelId = fallback, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        fun phrase(samples: Int, level: Float) = FloatArray(samples) { if (it % 2 == 0) level else -level }
        val czechStart = 9 * rate + rate / 2
        val audio = phrase(9 * rate, 0.1f) + FloatArray(rate / 2) +
            phrase(4 * rate / 5, 0.0025f) + phrase(9 * rate / 5, 0.2f)
        val bounds = gate.speechRange(audio, rate)
        val end = bounds.routingStart + bounds.routingSamples
        val pause = checkNotNull(gate.languagePauseMidpoint(audio, rate, (end - 6 * rate) until end - 2 * rate) {})
        val cropped = checkNotNull(gate.findSpeechRange(audio, rate, startInclusive = pause, endExclusive = end))
        val restored = (czechStart + rate / 5) until end - rate / 20
        assertTrue(cropped.routingSamples < 2 * rate)
        assertTrue(restored.last - restored.first + 1 >= 2 * rate)
        assertTrue(restored.first in pause until cropped.audio.first)
        class Selected(val modelId: String) : RuntimeException()

        suspend fun choose(
            evidence: IntRange? = restored, endingLanguage: String = "cs", leadingSpeech: Boolean = true,
            preview: Boolean = false, ordinaryOnset: Boolean = true, prepare: Boolean = false,
        ): String {
            val recognition = DictationRecognition(context, confirmTailSpeech = { _, span ->
                leadingSpeech && span.last < czechStart
            }, restoreShortEnding = { _, span, cutoff ->
                assertEquals(pause until end, span)
                assertEquals(cropped.audio.first, cutoff)
                evidence
            })
            val detect: suspend (FloatArray) -> String? = { window ->
                if (window.any { it == 0.1f }) "en" else {
                    assertTrue(window.contentEquals(audio.copyOfRange(restored.first, restored.last + 1)))
                    endingLanguage
                }
            }
            if (prepare) {
                val prepared = recognition.prepareRoutedOrukeet(config, candidate = null,
                    awaitWindow = { audio.copyOfRange(bounds.routingStart, bounds.routingStart + ROUTING_FINAL_SAMPLES) },
                    verifyModel = { error("Recognition opens at Stop") }, detectLanguage = detect,
                    verifyCandidate = { error("There is no provisional candidate") },
                    finalAudio = { CapturedSpeech(audio, bounds) })
                val route = checkNotNull(prepared?.confirmedSwitch).route
                val (retry, span) = checkNotNull(route.retryEnding)
                assertEquals(czech, retry.model.id)
                assertEquals(restored.first..cropped.audio.last, span)
                return route.choice.model.id
            }
            return assertFailsWith<Selected> {
                recognition.finish(config.copy(livePreview = preview), null, false, audio,
                    bounds.copy(ordinaryOnset = ordinaryOnset), verifyModel = { throw Selected(it.id) },
                    detectLanguage = detect, retireLiveCleanup = {})
            }.modelId
        }

        assertEquals(fallback, choose())
        assertEquals(fallback, choose(prepare = true))
        assertEquals(english, choose(evidence = null))
        assertEquals(english, choose(endingLanguage = "en"))
        assertEquals(english, choose(leadingSpeech = false))
        assertEquals(english, choose(preview = true))
        assertEquals(english, choose(ordinaryOnset = false))
    }

    @Test fun anUnassignedTailCanOmitTheStartOfASecondLanguage() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, fallback.id).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english.id, livePreview = false, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true, routingAutomaticFallback = false)
        val rate = AudioCapture.SAMPLE_RATE
        fun phrase(samples: Int, level: Float) = FloatArray(samples) { if (it % 2 == 0) level else -level }
        val englishAudio = phrase(9 * rate, 0.1f)
        val czechAudio = phrase(rate / 4, 0.25f) + phrase(15 * rate / 4, 0.2f)
        class Selected(val model: ModelSpec) : RuntimeException()

        suspend fun choose(
            ending: String, prefix: FloatArray = englishAudio + FloatArray(rate / 2), speechConfirmed: Boolean = true,
        ): ModelSpec {
            val audio = prefix + czechAudio
            val bounds = SpeechGate().speechRange(audio, rate)
            val recognition = DictationRecognition(context, confirmTailSpeech = { samples, span ->
                speechConfirmed || span.any { samples[it] == 0.1f }
            })
            return assertFailsWith<Selected> {
                recognition.finish(config, null, false, audio, bounds, verifyModel = { throw Selected(it) },
                    detectLanguage = { window ->
                        when {
                            window.any { it == 0.1f } -> "en"
                            window.any { it == 0.3f } -> "sk"
                            window.any { it == 0.25f } -> ending
                            else -> "sk"
                        }
                    }, previewLanguage = "en", retireLiveCleanup = {})
            }.model
        }

        assertEquals(fallback, choose("cs"))
        assertEquals(english, choose("sk"))
        assertEquals(english, choose("cs", prefix = englishAudio))
        assertEquals(english, choose("cs", speechConfirmed = false))
        val twoPauses = englishAudio + FloatArray(3 * rate / 4) + phrase(rate, 0.3f) + FloatArray(2 * rate / 5)
        assertEquals(fallback, choose("cs", prefix = twoPauses))
    }

    @Test fun restoresAClippedEndingOnlyWhenSpeechStartsBeforeTheRejectedWindow() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, fallback.id).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true, livePreview = false,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech, "sk" to fallback.id),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        fun phrase(samples: Int, level: Float) = FloatArray(samples) { if (it % 2 == 0) level else -level }
        val head = phrase(9 * rate, 0.1f)
        class Selected(val model: ModelSpec) : RuntimeException()

        suspend fun choose(
            earlierSpeech: Boolean = true, expandedLanguage: String = "cs", leadSpeech: Boolean = true,
            preview: Boolean = false, narrowLanguage: String = "cs", prepare: Boolean = false,
            gap: Int = rate / 2, streaming: Boolean = false,
        ): ModelSpec {
            val czechStart = head.size + gap
            val audio = (head + FloatArray(gap) + phrase(4 * rate, 0.2f)).apply { this[czechStart + 7] = 0.22f }
            val bounds = gate.speechRange(audio, rate)
            val end = bounds.routingStart + bounds.routingSamples
            val narrow = checkNotNull(gate.findSpeechRange(audio, rate,
                startInclusive = bounds.routingStart + ROUTING_FINAL_SAMPLES, endExclusive = end)).audio
            if (gap == rate / 2) {
                assertTrue(narrow.first > czechStart)
            } else {
                val pause = checkNotNull(gate.languagePauseMidpoint(audio, rate, end - 6 * rate until end - 2 * rate) {})
                assertEquals(narrow, gate.findSpeechRange(audio, rate, startInclusive = pause, endExclusive = end)?.audio)
            }
            val recognition = DictationRecognition(context,
                confirmTailSpeech = { _, span -> leadSpeech && span.last < czechStart },
                confirmEarlierSpeech = { _, span, cutoff ->
                    assertEquals(narrow.first, cutoff)
                    assertTrue(czechStart in span)
                    assertEquals(narrow.last, span.last)
                    earlierSpeech
                })
            val detect: suspend (FloatArray) -> String? = { window ->
                when {
                    window.size == narrow.last - narrow.first + 1 -> narrowLanguage
                    window.size == 8 * rate -> "cs"
                    window.any { it == 0.1f } -> "en"
                    window.any { it == 0.22f } -> expandedLanguage
                    else -> "cs"
                }
            }
            if (prepare) {
                val prepared = recognition.prepareRoutedOrukeet(config, candidate = null,
                    awaitWindow = { audio.copyOfRange(bounds.routingStart, bounds.routingStart + ROUTING_FINAL_SAMPLES) },
                    verifyModel = { error("Recognition opens at Stop") }, detectLanguage = detect,
                    verifyCandidate = { error("There is no provisional candidate") },
                    finalAudio = { CapturedSpeech(audio, bounds) })
                val route = checkNotNull(prepared?.confirmedSwitch).route
                val (retry, span) = checkNotNull(route.retryEnding)
                assertEquals(RecognitionChoice(requireNotNull(ModelCatalog.byId(czech)), "cs"), retry)
                assertTrue(span.first < narrow.first)
                assertEquals(narrow.last, span.last)
                return route.choice.model
            }
            val streamed = SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate).takeIf { streaming }
            return assertFailsWith<Selected> {
                recognition.finish(config.copy(livePreview = preview), streamed, false, audio, bounds,
                    verifyModel = { throw Selected(it) }, detectLanguage = detect,
                    previewLanguage = "en".takeIf { streaming }, retireLiveCleanup = {})
            }.model
        }

        assertEquals(fallback, choose())
        assertEquals(fallback, choose(prepare = true))
        assertEquals(english, choose(earlierSpeech = false))
        assertEquals(english, choose(expandedLanguage = "sk"))
        assertEquals(english, choose(leadSpeech = false))
        assertEquals(english, choose(preview = true))
        assertEquals(english, choose(narrowLanguage = "cy"))
        val alignedGap = 3 * rate / 2 + rate / 50
        assertEquals(fallback, choose(gap = alignedGap, preview = true, streaming = true))
        assertEquals(english, choose(gap = alignedGap, preview = true, streaming = true, earlierSpeech = false))
        assertEquals(english, choose(gap = alignedGap, preview = true, streaming = true, expandedLanguage = "sk"))
    }

    @Test fun exactLiveSpeechCanRescueAClippedFinalConfirmation() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, fallback.id).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true, livePreview = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        fun phrase(samples: Int, level: Float) = FloatArray(samples) { if (it % 2 == 0) level else -level }
        val head = phrase(9 * rate, 0.1f)
        val czechStart = head.size + rate / 2
        val audio = (head + FloatArray(rate / 2) + phrase(4 * rate, 0.2f)).apply { this[czechStart + 7] = 0.22f }
        val bounds = SpeechGate().speechRange(audio, rate)
        val live = ConfirmedLiveEnding("cs", czechStart until czechStart + 2 * rate,
            audio.copyOfRange(czechStart, czechStart + 2 * rate))
        class Selected(val model: ModelSpec) : RuntimeException()

        suspend fun choose(
            evidence: ConfirmedLiveEnding? = live, ending: String = "cs", stale: Boolean = false,
            overflow: Boolean = false, leading: Boolean = true, expectRetry: Boolean = true,
        ): ModelSpec {
            val captured = if (stale) audio.copyOf().apply { this[czechStart + 7] = 0f } else audio
            val preview = SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate,
                confirmedLiveEnding = evidence)
            val recognition = DictationRecognition(context, confirmTailSpeech = { _, span ->
                // The clipped final window lost what the live speech check recognized.
                leading && span.last < czechStart
            })
            var confirmed: Pair<Int, IntRange?>? = null
            DictationRecognition.observeConfirmedPauseForTest = { pause, range, _ -> confirmed = pause to range }
            val selected = try {
                assertFailsWith<Selected> {
                    recognition.finish(config, preview, overflow, captured, bounds,
                        verifyModel = { throw Selected(it) },
                        detectLanguage = { window -> if (window.any { it == 0.1f }) "en" else ending },
                        previewLanguage = "en", retireLiveCleanup = {})
                }.model
            } finally {
                DictationRecognition.observeConfirmedPauseForTest = null
            }
            if (selected == fallback) {
                val (pause, range) = checkNotNull(confirmed)
                if (expectRetry) {
                    val completeEnding = checkNotNull(SpeechGate().findSpeechRange(captured, rate, startInclusive = pause))
                    assertEquals(completeEnding.audio, range)
                    assertTrue(completeEnding.audio.last > checkNotNull(evidence).span.last)
                } else assertNull(range)
            } else assertNull(confirmed)
            return selected
        }

        assertEquals(fallback, choose())
        assertEquals(english, choose(evidence = null))
        assertEquals(english, choose(stale = true))
        assertEquals(english, choose(overflow = true))
        assertEquals(english, choose(leading = false))
        assertEquals(english, choose(ending = "sk"))
        assertEquals(english, choose(evidence = live.copy(language = "sk")))
        assertEquals(english, choose(evidence = live.copy(span = (live.span.first + 2)..(live.span.last + 2))))
        assertEquals(english, choose(evidence = live.copy(span = audio.lastIndex until audio.lastIndex + live.samples.size)))
        val wrongSide = 8 * rate until ROUTING_FINAL_SAMPLES + rate / 5
        assertEquals(english, choose(evidence = live.copy(span = wrongSide,
            samples = audio.copyOfRange(wrongSide.first, wrongSide.last + 1))))
        val crossesEndingStart = czechStart - rate / 5 until czechStart - rate / 5 + live.samples.size
        assertEquals(fallback, choose(evidence = live.copy(span = crossesEndingStart,
            samples = audio.copyOfRange(crossesEndingStart.first, crossesEndingStart.last + 1)), expectRetry = false))
    }

    @Test fun anUnassignedStopTailCanReuseTheExactConfirmedSixSecondLiveWindow() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, fallback.id).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true, livePreview = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val czechStart = 11 * rate / 2
        val audio = FloatArray(14 * rate) { index ->
            when {
                index < 5 * rate -> if (index % 2 == 0) 0.1f else -0.1f
                index in czechStart until 11 * rate -> if (index % 2 == 0) 0.2f else -0.2f
                else -> 0f
            }
        }
        val span = czechStart until czechStart + ROUTING_PREVIEW_RETRY_SAMPLES
        val live = ConfirmedLiveEnding("cs", span, audio.copyOfRange(span.first, span.last + 1))
        val bounds = SpeechGate().speechRange(audio, rate)
        assertTrue(bounds.routingSamples in ROUTING_FINAL_SAMPLES + 1 until 12 * rate)
        assertTrue(bounds.audio.last < span.last)
        class Selected(val model: ModelSpec) : RuntimeException()

        suspend fun choose(
            evidence: ConfirmedLiveEnding? = live, captured: FloatArray = audio,
            ending: String = "sk", leading: String = "en", overflow: Boolean = false, leadingHasSpeech: Boolean = true,
        ): ModelSpec {
            val recognition = DictationRecognition(context, confirmTailSpeech = { _, checked ->
                leadingHasSpeech && checked.last < czechStart
            })
            val preview = SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate,
                confirmedLiveEnding = evidence)
            return assertFailsWith<Selected> {
                recognition.finish(config, preview, overflow, captured, SpeechGate().speechRange(captured, rate),
                    verifyModel = { throw Selected(it) }, detectLanguage = { window ->
                        when {
                            window.size == ROUTING_FINAL_SAMPLES -> "en"
                            window.any { it == 0.1f } -> leading
                            else -> ending
                        }
                    }, previewLanguage = "en", retireLiveCleanup = {})
            }.model
        }
        assertEquals(fallback, choose())
        assertEquals(english, choose(evidence = null))
        assertEquals(english, choose(ending = "en"))
        assertEquals(english, choose(leading = "sk"))
        assertEquals(english, choose(leadingHasSpeech = false))
        assertEquals(english, choose(overflow = true))
        assertEquals(english, choose(captured = audio.copyOf().apply { this[span.last] = 0.01f }))
        assertEquals(english, choose(captured = audio.copyOf().apply {
            for (index in span.last + 1 until lastIndex) this[index] = if (index % 2 == 0) 0.2f else -0.2f
        }))
        val padded = audio.copyOf().apply {
            for (index in 11 * rate..span.last) this[index] = if (index % 2 == 0) 0.2f else -0.2f
        }
        val throughLastWord = live.copy(samples = padded.copyOfRange(span.first, span.last + 1))
        assertTrue(SpeechGate().speechRange(padded, rate).audio.last > span.last)
        assertEquals(fallback, choose(evidence = throughLastWord, captured = padded))
        assertEquals(english, choose(evidence = throughLastWord, captured = padded.copyOf().apply {
            for (index in span.last + 1..span.last + rate / 50) this[index] = if (index % 2 == 0) 0.2f else -0.2f
        }))
    }

    @Test fun aNemotronSplitRequiresAPauseWithBothLanguagesConfirmed() = runBlocking<Unit> {
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val nemotron = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        markModelInstalled(orukeet)
        markModelInstalled(nemotron.id)
        val config = SpeakConfig(activeModelId = orukeet, routingEnabled = true, detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
            routes = mapOf("cs" to orukeet, "ja" to nemotron.id), routingFallbackModelId = nemotron.id,
            routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val pauseStart = 14 * rate
        val pauseEnd = pauseStart + rate * 2 / 5
        val recognition = DictationRecognition(context, confirmTailSpeech = { _, _ -> true })

        suspend fun prepare(paused: Boolean, vararg labels: String, offset: Float = 0f): Int? {
            val audio = FloatArray(pauseEnd + 6 * rate) { index ->
                val signal = if (paused && index in pauseStart until pauseEnd) 0f else if (index % 2 == 0) 0.1f else -0.1f
                signal + offset
            }
            val speech = CapturedSpeech(audio, SpeechGate.Bounds(audio.indices, audio.size))
            val detected = labels.iterator()
            val prepared = checkNotNull(recognition.prepareRoutedOrukeet(config, null, { audio.copyOf(ROUTING_FINAL_SAMPLES) },
                verifyModel = { error("The fallback is opened at Stop") },
                detectLanguage = { detected.next() },
                verifyCandidate = { error("The provisional Orukeet model must stay closed") },
                finalAudio = { speech },
            ))
            assertFalse(detected.hasNext())
            assertEquals(RecognitionChoice(nemotron, null), prepared.choice)
            return prepared.splitAt
        }

        assertEquals((pauseStart + pauseEnd) / 2, prepare(true, "cs", "ja", "cs", "ja"))
        assertEquals((pauseStart + pauseEnd) / 2, prepare(true, "cs", "ja", "cs", "ja", offset = 0.02f))
        assertNull(prepare(true, "cs", "ja", "cs", "cs"))
        assertNull(prepare(false, "cs", "ja", offset = 0.02f))
    }

    @Test fun preparedParakeetUsesConfirmedEdgesWhenThePauseIsInsideTheEndingLanguage() = runBlocking<Unit> {
        val parakeet = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val english = "zipformer-en-streaming"
        markModelInstalled(parakeet.id)
        markModelInstalled(english)
        val config = SpeakConfig(activeModelId = parakeet.id, livePreview = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to parakeet.id, "en" to english),
            routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val recognition = DictationRecognition(context)
        suspend fun prepare(
            tailLanguage: String?, localBefore: String? = "cs", edgeLanguage: String = "en", pauseSeconds: Int = 1,
            shortPauseLead: Boolean = false, shorterBefore: String? = null,
        ): SessionRecognition? {
            val audio = FloatArray((12 + pauseSeconds) * rate) { index ->
                val level = when {
                    shortPauseLead && index in 44 * rate / 10 until 53 * rate / 10 -> 0f
                    index < 4 * rate -> 0.1f
                    index < 7 * rate -> 0.2f
                    index < (7 + pauseSeconds) * rate -> 0f
                    else -> 0.3f
                }
                if (index % 2 == 0) level else -level
            }
            val speech = CapturedSpeech(audio, SpeechGate.Bounds(audio.indices, audio.size))
            val pause = (14 + pauseSeconds) * rate / 2
            return recognition.prepareRoutedOrukeet(config, null, { audio.copyOf(ROUTING_FINAL_SAMPLES) },
                verifyModel = { error("No recognizer is needed to prepare the route") },
                detectLanguage = { window ->
                    when {
                        window.contentEquals(audio.copyOfRange(0, ROUTING_FINAL_SAMPLES)) -> "cs"
                        window.contentEquals(audio.copyOfRange(pause - 6 * rate, pause)) -> "cs"
                        window.contentEquals(audio.copyOfRange(pause, minOf(audio.size, pause + 6 * rate))) ->
                            tailLanguage ?: throw LanguageDetectorException(IllegalStateException())
                        window.contentEquals(audio.copyOfRange(pause - 3 * rate, pause)) ->
                            localBefore ?: throw LanguageDetectorException(IllegalStateException())
                        window.contentEquals(audio.copyOfRange(pause - 2 * rate, pause)) ->
                            shorterBefore ?: throw LanguageDetectorException(IllegalStateException())
                        window.contentEquals(audio.copyOfRange(audio.size - 3 * rate, audio.size)) -> edgeLanguage
                        window.contentEquals(audio.copyOfRange(0, 3 * rate)) -> "cs"
                        else -> error("Unexpected language check")
                    }
                },
                verifyCandidate = { error("No speculative model is needed") },
                finalAudio = { speech },
            )
        }
        val original = SessionRecognition(RecognitionChoice(parakeet, "cs"), null, ROUTING_FINAL_SAMPLES)
        assertEquals(original, prepare(null))
        assertEquals(original, prepare("cs"))
        val split = original.copy(splitAt = 15 * rate / 2)
        assertEquals(split, prepare("en"))
        assertEquals(split, prepare("en", localBefore = "sk"))
        assertEquals(split, prepare("en", localBefore = null))
        assertEquals(split, prepare("en", localBefore = "en", edgeLanguage = "cs"))
        assertEquals(original.copy(splitAt = 19 * rate / 2), prepare("en", localBefore = "en", pauseSeconds = 5))
        val edges = original.copy(choice = RecognitionChoice(parakeet, null), bilingualLanguages = "cs" to "en")
        assertEquals(edges, prepare("en", localBefore = "en"))
        assertEquals(split, prepare("en", localBefore = "en", shortPauseLead = true, shorterBefore = "cs"))
        assertEquals(split, prepare("en", localBefore = "en", shortPauseLead = true))
        assertEquals(edges, prepare("en", localBefore = "en", shortPauseLead = true, shorterBefore = "en"))
    }

    @Test fun failedFirstSegmentGoesStraightToTheCompleteRecording() = runBlocking<Unit> {
        val span = 10..29
        val opening = 10..19
        val ending = 20..29
        val whole = RecognitionResult("Complete recording", "cs")
        val calls = mutableListOf<IntRange>()
        val result = transcribeRoutedAudio(span, 20) { range ->
            calls += range
            when (range) {
                opening -> RecognitionResult(" \n", null)
                ending -> RecognitionResult("Ending only", "ja")
                span -> whole
                else -> error("Unexpected audio span")
            }
        }
        assertEquals(whole, result)
        assertEquals(listOf(opening, span), calls)
    }

    @Test fun preparedParakeetRetriesAnEdgeOnlyWithTwoConfirmedRoutes() = runBlocking<Unit> {
        val parakeet = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val english = "zipformer-en-streaming"
        markModelInstalled(parakeet.id)
        val englishMarker = markModelInstalled(english)
        val config = SpeakConfig(activeModelId = parakeet.id, livePreview = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to parakeet.id, "en" to english),
            routingFallbackModelId = parakeet.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val audio = FloatArray(ROUTING_FINAL_SAMPLES) { index ->
            val level = if (index < 6 * rate) 0.1f else 0.2f
            if (index % 2 == 0) level else -level
        }
        val speech = CapturedSpeech(audio, SpeechGate.Bounds(audio.indices, audio.size))
        val recognition = DictationRecognition(context)

        suspend fun prepare(settings: SpeakConfig, ending: String): SessionRecognition? =
            recognition.prepareRoutedOrukeet(settings, null, { audio },
                verifyModel = { error("The recognizer must stay closed until Stop") },
                detectLanguage = { window ->
                    when {
                        window.contentEquals(audio) -> "cs"
                        window.contentEquals(audio.copyOfRange(7 * rate, 10 * rate)) -> ending
                        window.contentEquals(audio.copyOfRange(4 * rate, 10 * rate)) -> ending
                        window.contentEquals(audio.copyOfRange(0, 3 * rate)) -> "cs"
                        else -> error("Unexpected language window")
                    }
                },
                verifyCandidate = { error("No speculative model is needed") },
                finalAudio = { speech },
            )

        val ordinary = SessionRecognition(RecognitionChoice(parakeet, "cs"), null, ROUTING_FINAL_SAMPLES)
        assertEquals(ordinary.copy(choice = RecognitionChoice(parakeet, null), bilingualLanguages = "cs" to "en"),
            prepare(config, "en"))
        assertEquals(ordinary, prepare(config, "cs"))
        assertEquals(ordinary, prepare(config, "sk"))
        assertEquals(ordinary, prepare(config.copy(routingFallbackOnLanguageChange = false), "en"))
        assertTrue(englishMarker.delete())
        assertEquals(ordinary, prepare(config, "en"))
    }

    @Test fun parakeetRetriesOneLongUntranscribedEdgeBeyondTheTokenMargin() {
        val rate = AudioCapture.SAMPLE_RATE
        val count = 10 * rate
        val margin = rate * 120 / 1_000
        assertEquals(0 until 3 * rate - margin, parakeetUntranscribedEdge(count, floatArrayOf(3f, 9.8f)))
        assertEquals((7 * rate + margin) until count, parakeetUntranscribedEdge(count, floatArrayOf(0.1f, 7f)))
        for (timestamps in listOf(floatArrayOf(), floatArrayOf(2f, 8f), floatArrayOf(3f, 7f),
            floatArrayOf(Float.NaN, 7f), floatArrayOf(8f, 7f), floatArrayOf(3f, 10f))) {
            assertNull(parakeetUntranscribedEdge(count, timestamps))
        }
    }

    @Test fun aUsableLanguageSplitKeepsBothTranscripts() = runBlocking<Unit> {
        val calls = mutableListOf<IntRange>()
        val result = transcribeRoutedAudio(10..29, 20) { range ->
            calls += range
            when (range) {
                10..19 -> RecognitionResult(" Začátek. ", "cs")
                20..29 -> RecognitionResult(" 続き。 ", "ja")
                else -> error("Unexpected audio span")
            }
        }
        assertEquals(RecognitionResult("Začátek. 続き。", null), result)
        assertEquals(listOf(10..19, 20..29), calls)
    }

    @Test fun checksAShortEndingAfterAConfirmedBatchOpening() = runBlocking<Unit> {
        val english = "zipformer-en-streaming"
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val fallback = ModelCatalog.ORUKEET_MODEL_ID
        listOf(english, czech, fallback).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english, livePreview = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to czech, "en" to english),
            routingFallbackModelId = fallback, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val opening = FloatArray(4 * rate) { if (it % 2 == 0) 0.1f else -0.1f }
        val ending = FloatArray(3 * rate) { if (it % 2 == 0) 0.2f else -0.2f }
        val audio = opening + FloatArray(rate) + ending
        val overlapping = audio + ending
        val afterLongGap = audio + FloatArray(5 * rate) + ending.copyOf(rate / 20)
        class Selected(val modelId: String) : RuntimeException()

        suspend fun choose(
            endingLanguage: String = "en", previewLanguage: String? = "cs",
            fallbackEnabled: Boolean = true, confirmedSpeech: Boolean = true, previewEnabled: Boolean = true,
            detectorFailsOnEnding: Boolean = false, samples: FloatArray = audio,
            isolatedOpeningLanguage: String = "cs", confirmedOpeningSpeech: Boolean = true, detectorFailsOnOpening: Boolean = false,
            combinedLanguage: String = "cs",
        ): String {
            val bounds = SpeechGate().speechRange(samples, rate)
            val recognition = DictationRecognition(context, confirmTailSpeech = { captured, span ->
                confirmedSpeech && (confirmedOpeningSpeech || span.none { captured[it] == 0.1f })
            })
            return assertFailsWith<Selected> {
                recognition.finish(
                    config.copy(routingFallbackOnLanguageChange = fallbackEnabled, livePreview = previewEnabled),
                    null, false, samples, bounds,
                    verifyModel = { throw Selected(it.id) },
                    detectLanguage = { window ->
                        if (window.any { it == 0.1f }) {
                            when {
                                window.any { it == 0.2f } -> combinedLanguage
                                detectorFailsOnOpening -> throw LanguageDetectorException(IllegalStateException())
                                else -> isolatedOpeningLanguage
                            }
                        }
                        else if (detectorFailsOnEnding) throw LanguageDetectorException(IllegalStateException())
                        else endingLanguage
                    },
                    previewLanguage = previewLanguage, retireLiveCleanup = {},
                )
            }.modelId
        }

        assertEquals(fallback, choose())
        assertEquals(fallback, choose(isolatedOpeningLanguage = "sk"))
        assertEquals(fallback, choose(samples = overlapping))
        assertEquals(czech, choose(samples = overlapping, isolatedOpeningLanguage = "sk"))
        assertEquals(czech, choose(samples = overlapping, confirmedOpeningSpeech = false))
        assertEquals(czech, choose(samples = overlapping, detectorFailsOnOpening = true))
        assertEquals(czech, choose(samples = overlapping, endingLanguage = "cs"))
        assertEquals(czech, choose(samples = overlapping, previewLanguage = null))
        val lateAfterthought = opening + FloatArray(3 * rate / 5) + ending + ending.copyOf(3 * rate / 5) +
            FloatArray(8 * rate / 5) + ending.copyOf(6 * rate / 5)
        assertEquals(fallback, choose(samples = lateAfterthought))
        val afterLatePause = opening + FloatArray(rate / 2) + opening.copyOf(3 * rate) +
            FloatArray(rate) + ending
        assertEquals(fallback, choose(samples = afterLatePause))
        assertEquals(czech, choose(samples = afterLatePause, endingLanguage = "cs"))
        assertEquals(czech, choose(samples = afterLatePause, isolatedOpeningLanguage = "sk"))
        assertEquals(czech, choose(samples = afterLatePause, confirmedOpeningSpeech = false))
        assertEquals(czech, choose(samples = afterLatePause, fallbackEnabled = false))
        assertEquals(czech, choose(samples = opening + ending + ending + ending.copyOf(rate)))
        assertEquals(czech, choose(samples = afterLongGap))
        assertEquals(czech, choose(endingLanguage = "cs"))
        assertEquals(czech, choose(endingLanguage = "sk"))
        val continuous = opening + ending
        assertEquals(fallback, choose(samples = continuous))
        assertEquals(czech, choose(samples = continuous, endingLanguage = "cs"))
        assertEquals(czech, choose(samples = continuous, isolatedOpeningLanguage = "sk"))
        assertEquals(czech, choose(samples = continuous, confirmedSpeech = false))
        assertEquals(czech, choose(samples = continuous, previewLanguage = null))
        assertEquals(fallback, choose(previewLanguage = null))
        assertEquals(fallback, choose(previewLanguage = null, combinedLanguage = "en"))
        assertEquals(czech, choose(previewLanguage = null, isolatedOpeningLanguage = "sk"))
        assertEquals(czech, choose(previewLanguage = null, endingLanguage = "cs"))
        assertEquals(czech, choose(previewLanguage = null, confirmedOpeningSpeech = false))
        assertEquals(czech, choose(previewLanguage = null, detectorFailsOnOpening = true))
        assertEquals(czech, choose(previewLanguage = null, detectorFailsOnEnding = true))
        assertEquals(czech, choose(previewLanguage = null, previewEnabled = false))
        assertEquals(czech, choose(previewLanguage = null, fallbackEnabled = false))
        val parakeet = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        markModelInstalled(parakeet.id)
        val speech = CapturedSpeech(audio, SpeechGate().speechRange(audio, rate))
        val recognition = DictationRecognition(context, confirmTailSpeech = { _, _ -> true })
        val range = speech.routingRange(ModelCatalog.byId(config.detectorModelId))
        val split = recognition.chooseFinalRoute(
            config.copy(routes = mapOf("cs" to parakeet.id, "en" to english)), speech,
            range, previewLanguage = null,
            detectLanguage = { window -> if (window.any { it == 0.1f }) "cs" else "en" },
            checkShortPauseWithoutPreview = true,
        )
        assertEquals(RecognitionChoice(parakeet, "cs"), split.choice)
        assertTrue(checkNotNull(split.splitAt) in opening.size until opening.size + rate)
        val unrelatedWhole = recognition.chooseFinalRoute(
            config.copy(routes = config.routes + ("fr" to parakeet.id)), speech, range, previewLanguage = null,
            detectLanguage = { window ->
                when {
                    window.any { it == 0.1f } && window.any { it == 0.2f } -> "fr"
                    window.any { it == 0.1f } -> "cs"
                    else -> "en"
                }
            },
            checkShortPauseWithoutPreview = true,
        )
        assertEquals(RecognitionChoice(parakeet, "fr"), unrelatedWhole.choice)
        assertNull(unrelatedWhole.splitAt)
        assertEquals(czech, choose(fallbackEnabled = false))
        assertEquals(czech, choose(confirmedSpeech = false))
        assertEquals(czech, choose(previewEnabled = false))
        assertEquals(czech, choose(detectorFailsOnEnding = true))
        val englishModel = checkNotNull(ModelCatalog.byId(english))
        assertTrue(File(ModelRepository(context).directory(englishModel), "ready").delete())
        assertEquals(czech, choose())
        assertEquals(czech, choose(samples = overlapping))
        assertEquals(czech, choose(previewLanguage = null))
    }

    @Test fun shortNewLanguageCanOverlapTheFinalCheckAfterAStreamingOpening() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        markModelInstalled(english.id)
        markModelInstalled(fallback.id)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to fallback.id),
            routingFallbackModelId = fallback.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val preview = SessionRecognition(RecognitionChoice(english, "en"), RecognitionResult("preview", "en"),
            languageContextSamples = 3 * rate)
        val recovered = preview.copy(languageContextSamples = ROUTING_PREVIEW_RETRY_SAMPLES, requiresFinalLanguageCheck = true)
        val leading = FloatArray(8 * rate) { if (it % 2 == 0) 0.1f else -0.1f }
        val ending = FloatArray(3 * rate) { if (it % 2 == 0) 0.2f else -0.2f }
        val audio = leading + ending
        val bounds = SpeechGate.Bounds(audio.indices, audio.size)
        val selected = IllegalStateException("Selected the multilingual fallback")

        suspend fun finish(
            endingLanguage: String, expectEndingCheck: Boolean, enabled: Boolean = true, previewLanguage: String? = "en",
            overflow: Boolean = false, finalModel: ModelSpec = fallback, endingHasSpeech: Boolean = true,
        ): SessionRecognition {
            val recognition = DictationRecognition(context, confirmTailSpeech = { samples, span ->
                assertTrue(ending.contentEquals(samples.copyOfRange(span.first, span.last + 1)))
                endingHasSpeech
            })
            var calls = 0
            try {
                val openingPreview = when {
                    previewLanguage == null -> recovered
                    overflow -> preview.copy(result = null)
                    else -> preview
                }
                return recognition.finish(config.copy(routingFallbackOnLanguageChange = enabled), openingPreview, overflow, audio, bounds,
                    verifyModel = { model ->
                        assertEquals(finalModel, model)
                        throw selected
                    },
                    detectLanguage = { samples ->
                        if (++calls == 1) {
                            assertTrue(audio.copyOf(ROUTING_FINAL_SAMPLES).contentEquals(samples))
                            "en"
                        } else {
                            assertTrue(ending.contentEquals(samples))
                            endingLanguage
                        }
                    },
                    previewLanguage = previewLanguage,
                    retireLiveCleanup = {})
            } finally {
                assertEquals(if (expectEndingCheck) 2 else 1, calls)
            }
        }

        assertEquals(preview, finish("en", expectEndingCheck = true))
        assertEquals(preview, finish("sk", expectEndingCheck = true))
        assertEquals(preview, finish("cs", expectEndingCheck = false, enabled = false))
        assertEquals(recovered, finish("cs", expectEndingCheck = false, previewLanguage = null))
        assertEquals(preview, finish("cs", expectEndingCheck = true, endingHasSpeech = false))
        val failure = assertFailsWith<IllegalStateException> { finish("cs", expectEndingCheck = true) }
        assertEquals(selected.message, failure.message)
        for ((language, finalModel) in listOf("cs" to fallback, "en" to english)) {
            val verified = assertFailsWith<IllegalStateException> {
                finish(language, expectEndingCheck = true, overflow = true, finalModel = finalModel)
            }
            assertEquals(selected.message, verified.message)
        }
    }

    @Test fun matchingLiveEndingPreservesOrukeetRecoveryLanguagesAtStop() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val parakeet = requireNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        listOf(english, czech, orukeet, parakeet).forEach { markModelInstalled(it.id) }
        val config = SpeakConfig(activeModelId = english.id, livePreview = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech.id),
            routingFallbackModelId = orukeet.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(11 * rate) { if (it < 4 * rate) 0.1f else if (it < 8 * rate) 0.2f else 0f }
        val speech = CapturedSpeech(samples, SpeechGate.Bounds(0 until 8 * rate, 8 * rate, ordinaryOnset = true))
        val span = 4 * rate until 10 * rate
        val live = ConfirmedLiveEnding("cs", span, samples.copyOfRange(span.first, span.last + 1))
        val preview = SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate,
            requiresFinalLanguageCheck = true, confirmedLiveEnding = live)
        val recognition = DictationRecognition(context)
        val fallback = DictationRecognition.FinalRoute(RecognitionChoice(orukeet, null))

        suspend fun route(
            ending: ConfirmedLiveEnding?, detected: String = "cs", input: CapturedSpeech = speech,
            fallbackModel: ModelSpec = orukeet, opening: RecognitionChoice = preview.choice,
        ): DictationRecognition.FinalRoute =
            recognition.chooseFinalRoute(config.copy(routingFallbackModelId = fallbackModel.id),
                input, input.bounds.audio, "en", { detected },
                streamingPreview = preview.copy(choice = opening, confirmedLiveEnding = ending))

        assertEquals(fallback.copy(bilingualLanguages = "en" to "cs"), route(live))
        assertEquals(fallback, route(null))
        assertEquals(fallback, route(live.copy(language = "sk")))
        val differentAudio = live.samples.copyOf().also { it[0] = 0f }
        assertEquals(fallback, route(live.copy(samples = differentAudio)))
        val outside = 8 * rate until 10 * rate
        assertEquals(fallback, route(live.copy(span = outside, samples = samples.copyOfRange(outside.first, outside.last + 1))))
        val earlier = speech.copy(bounds = speech.bounds.copy(routingStart = span.first + 1, routingSamples = 4 * rate - 1))
        assertEquals(fallback, route(live, input = earlier))
        assertEquals(fallback, route(live, input = speech.copy(bounds = speech.bounds.copy(ordinaryOnset = false))))
        assertEquals(fallback, route(live, opening = RecognitionChoice(orukeet, "en")))
        assertEquals(fallback, route(live, opening = RecognitionChoice(english, null)))
        assertEquals(DictationRecognition.FinalRoute(RecognitionChoice(parakeet, null)), route(live, fallbackModel = parakeet))
        assertEquals(DictationRecognition.FinalRoute(RecognitionChoice(english, "en")), route(live, detected = "en"))

    }

    @Test fun matchingLiveCzechWindowSurvivesAConfirmedReturnToEnglish() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, orukeet.id).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true, livePreview = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech),
            routingFallbackModelId = orukeet.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val audio = FloatArray(21 * rate) { index ->
            val level = if (index in 10 * rate until 14 * rate) 0.2f else 0.1f
            if (index % 2 == 0) level else -level
        }
        val span = 10 * rate until 12 * rate
        val evidence = ConfirmedLiveEnding("cs", span, audio.copyOfRange(span.first, span.last + 1))
        val opening = RecognitionChoice(english, "en")
        val speech = CapturedSpeech(audio, SpeechGate().speechRange(audio, rate))
        val range = speech.routingRange(ModelCatalog.byId(config.detectorModelId))

        suspend fun route(
            window: ConfirmedLiveEnding?, tailHasSpeech: Boolean = true,
            tailLanguage: String = "en", afterLiveLanguage: String = "en",
        ) =
            DictationRecognition(context, confirmTailSpeech = { _, _ -> tailHasSpeech })
                .chooseFinalRoute(config, speech, range, "en",
                    { samples -> when (samples.size) {
                        range.last - range.first + 1 -> "en"
                        6 * rate -> tailLanguage
                        else -> afterLiveLanguage
                    } },
                    streamingPreview = SessionRecognition(opening, null, 2 * rate, confirmedLiveEnding = window))

        val fallback = DictationRecognition.FinalRoute(RecognitionChoice(orukeet, null))
        assertEquals(fallback, route(evidence))
        val unchanged = DictationRecognition.FinalRoute(opening)
        assertEquals(unchanged, route(null))
        assertEquals(unchanged, route(evidence, tailHasSpeech = false))
        assertEquals(unchanged, route(evidence, tailLanguage = "sk"))
        val altered = evidence.samples.copyOf().also { it[0] = 0f }
        assertEquals(unchanged, route(evidence.copy(samples = altered)))
        val overlap = 10 * rate until 16 * rate
        val overlapping = ConfirmedLiveEnding("cs", overlap, audio.copyOfRange(overlap.first, overlap.last + 1))
        assertEquals(fallback, route(overlapping))
        assertEquals(unchanged, route(overlapping, afterLiveLanguage = "cs"))
    }

    @Test fun confirmedContinuousChangeSurvivesAnUnconfiguredEndingLabel() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english.id, czech, orukeet.id).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english.id, routingEnabled = true, livePreview = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech),
            routingFallbackModelId = orukeet.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val audio = FloatArray(21 * rate / 2) { if (it % 2 == 0) 0.1f else -0.1f }
        val speech = CapturedSpeech(audio, SpeechGate().speechRange(audio, rate))
        val opening = RecognitionChoice(english, "en")
        val firstCheck = speech.routingRange(ModelCatalog.byId(config.detectorModelId))
        fun evidence(span: IntRange) = ConfirmedLiveEnding("cs", span, audio.copyOfRange(span.first, span.last + 1),
            continuousSpeech = true)
        val change = evidence(5 * rate until 13 * rate / 2)

        suspend fun route(window: ConfirmedLiveEnding?, tail: String = "ha", ordinaryOnset: Boolean = true) =
            DictationRecognition(context, confirmTailSpeech = { _, _ -> true })
                .chooseFinalRoute(config, speech.copy(bounds = speech.bounds.copy(ordinaryOnset = ordinaryOnset)),
                    firstCheck, "en", { if (it.size == firstCheck.count()) "en" else tail },
                    streamingPreview = SessionRecognition(opening, null, 3 * rate, confirmedLiveEnding = window))

        val unchanged = DictationRecognition.FinalRoute(opening)
        val switched = DictationRecognition.FinalRoute(RecognitionChoice(orukeet, null), bilingualLanguages = "en" to "cs")
        assertEquals(switched, route(change))
        assertEquals(unchanged, route(null))
        assertEquals(unchanged, route(change, tail = "en"))
        assertEquals(unchanged, route(change, ordinaryOnset = false))
        assertEquals(unchanged, route(change.copy(continuousSpeech = false)))
        assertEquals(unchanged, route(change.copy(language = "sk")))
        val differentAudio = change.samples.copyOf().also { it[0] = 0f }
        assertEquals(unchanged, route(change.copy(samples = differentAudio)))
        assertEquals(unchanged, route(evidence(2 * rate until 7 * rate / 2)))
    }

    @Test fun matchingBatchPreviewChangeSurvivesAReturnToCzech() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english, czech, orukeet).forEach { markModelInstalled(it.id) }
        val config = SpeakConfig(activeModelId = english.id, livePreview = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech.id),
            routingFallbackModelId = orukeet.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE
        val samples = FloatArray(13 * rate) { if (it in 5 * rate until 7 * rate) 0.2f else 0.1f }
        val speech = CapturedSpeech(samples, SpeechGate.Bounds(samples.indices, samples.size, ordinaryOnset = true))
        val span = 5 * rate until 7 * rate
        val change = ConfirmedLiveEnding("en", span, samples.copyOfRange(span.first, span.last + 1))
        val unchanged = DictationRecognition.FinalRoute(RecognitionChoice(czech, "cs"))

        suspend fun route(
            evidence: ConfirmedLiveEnding?, enabled: Boolean = true, hasSpeech: Boolean = true, openingLabel: String = "cs",
        ): DictationRecognition.FinalRoute {
            var checks = 0
            return DictationRecognition(context, confirmTailSpeech = { _, range -> hasSpeech && range == span })
                .chooseFinalRoute(config.copy(routingFallbackOnLanguageChange = enabled),
                    speech, speech.routingRange(ModelCatalog.byId(config.detectorModelId)), "cs",
                    { if (checks++ == 0) openingLabel else "cs" }, confirmedBatchChange = evidence)
        }

        val retained = DictationRecognition.FinalRoute(RecognitionChoice(orukeet, null), recoverOrukeetOpening = true)
        assertEquals(retained, route(change))
        // An unconfigured opening label recovers Czech from a later window; the English evidence still applies.
        assertEquals(retained, route(change, openingLabel = "sk"))
        assertEquals(unchanged, route(null, openingLabel = "sk"))
        assertEquals(unchanged, route(null))
        assertEquals(unchanged, route(change, enabled = false))
        assertEquals(unchanged, route(change, hasSpeech = false))
        val differentAudio = change.samples.copyOf().also { it[0] = 0f }
        assertEquals(unchanged, route(change.copy(samples = differentAudio)))

        class VerifiedModel(val model: ModelSpec) : RuntimeException()
        suspend fun coldStop(evidence: ConfirmedLiveEnding, overflow: Boolean = false): ModelSpec {
            val recognition = DictationRecognition(context, confirmTailSpeech = { _, range -> range == span })
            return assertFailsWith<VerifiedModel> {
                recognition.finish(config, null, overflow, samples, speech.bounds,
                    verifyModel = { throw VerifiedModel(it) }, detectLanguage = { "cs" }, previewLanguage = "cs",
                    confirmedBatchChange = evidence, retireLiveCleanup = {})
            }.model
        }

        assertEquals(orukeet, coldStop(change))
        assertEquals(czech, coldStop(change, overflow = true))
        assertEquals(czech, coldStop(change.copy(samples = differentAudio)))
    }

    @Test fun czechOpeningConfirmsAnEnglishPhraseBetweenTwoPausesAtStop() = runBlocking<Unit> {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        listOf(english, czech, orukeet).forEach { markModelInstalled(it.id) }
        val config = SpeakConfig(activeModelId = english.id, livePreview = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to czech.id),
            routingFallbackModelId = orukeet.id, routingFallbackOnLanguageChange = true)
        val rate = AudioCapture.SAMPLE_RATE

        suspend fun route(
            enabled: Boolean = true, onePause: Boolean = false, spoken: Boolean = true,
            middleLanguage: String = "en", suffixLanguage: String = middleLanguage,
            shortReturn: Boolean = false, returnLanguage: String = "cs",
        ): DictationRecognition.FinalRoute {
            val firstEnd = if (shortReturn) 3 * rate + rate / 4 else 4 * rate
            val middleStart = firstEnd + rate
            val middleEnd = middleStart + 4 * rate
            val returnStart = middleEnd + rate
            val end = returnStart + if (shortReturn) 5 * rate / 2 else 3 * rate
            val samples = FloatArray(end) { index ->
                val level = when {
                    index < firstEnd || onePause && index < middleStart -> 0.1f
                    index in middleStart until middleEnd -> 0.3f
                    index >= returnStart -> 0.2f
                    else -> 0f
                }
                if (index % 2 == 0) level else -level
            }
            val speech = CapturedSpeech(samples, SpeechGate().speechRange(samples, rate))
            return DictationRecognition(context, confirmTailSpeech = { _, _ -> spoken })
                .chooseFinalRoute(config.copy(routingFallbackOnLanguageChange = enabled),
                    speech, speech.routingRange(ModelCatalog.byId(config.detectorModelId)), "cs", { window ->
                        if (window.any { it == 0.1f }) {
                            // The mixed opening and the brief Czech windows agree, but the isolated opening does not.
                            if (shortReturn && window.size in (VOX_MIN_ROUTING_TAIL_SAMPLES + 1)..(4 * rate)) "sk" else "cs"
                        } else if (window.any { it == 0.2f }) returnLanguage
                        else if (window.size == VOX_MIN_ROUTING_TAIL_SAMPLES) suffixLanguage
                        else middleLanguage
                    })
        }

        val unchanged = DictationRecognition.FinalRoute(RecognitionChoice(czech, "cs"))
        val bilingual = DictationRecognition.FinalRoute(RecognitionChoice(orukeet, null), recoverOrukeetOpening = true)
        assertEquals(bilingual, route())
        assertEquals(unchanged, route(enabled = false))
        assertEquals(unchanged, route(onePause = true))
        assertEquals(unchanged, route(spoken = false))
        assertEquals(unchanged, route(middleLanguage = "cs"))
        assertEquals(unchanged, route(suffixLanguage = "cs"))
        assertEquals(bilingual, route(shortReturn = true, suffixLanguage = "kk"))
        assertEquals(unchanged, route(shortReturn = true, suffixLanguage = "kk", returnLanguage = "sk"))
    }

    @Test
    fun pausedConfigurationSurvivesReloadAndInvalidActivationDoesNotOverwriteIt() {
        val paused = SpeakConfig(livePreview = false)
        SpeakSettings.save(context, paused)
        assertEquals(paused, SpeakSettings.load(context))
        assertFailsWith<IllegalStateException> {
            SpeakSettings.save(context, paused.copy(activeModelId = "whisper-tiny-int8", enabled = true))
        }
        assertEquals(paused, SpeakSettings.load(context))
    }

    @Test
    fun routeEditsPreserveTheLatestDefaultSettingsAndOtherRoutes() {
        val first = "whisper-tiny-int8"
        val second = "whisper-base-int8"
        markModelInstalled(first)
        markModelInstalled(second)
        val initial = SpeakConfig(activeModelId = first, routes = mapOf("cs" to first))
        SpeakSettings.save(context, initial)
        val latest = initial.copy(activeModelId = second, livePreview = false, routes = initial.routes + ("de" to second))
        SpeakSettings.save(context, latest)

        val added = latest.copy(routes = latest.routes + ("en" to first))
        assertEquals(added, SpeakSettings.editRoutes(context, additions = mapOf("en" to first)))
        assertEquals(added, SpeakSettings.load(context))
        val removed = added.copy(routes = added.routes - "cs")
        assertEquals(removed, SpeakSettings.editRoutes(context, removeLanguage = "cs"))
        assertEquals(removed, SpeakSettings.load(context))
    }

    @Test
    fun bilingualPresetUsesTheCurrentInstalledDetectorAndPreservesExistingRoutes() {
        val vox = ModelCatalog.VOXLINGUA_MODEL_ID
        val base = "whisper-base-lid"
        val whisper = "whisper-base-int8"
        val omnilingual = "omnilingual-300m-int8"
        val voxMarker = markModelInstalled(vox)
        listOf(base, whisper, omnilingual, ModelCatalog.ORUKEET_MODEL_ID, "zipformer-en-streaming").forEach(::markModelInstalled)
        val original = SpeakConfig(activeModelId = whisper, livePreview = false, routes = mapOf("de" to whisper))
        val voxPreset = preset(ModelCatalog.ORUKEET_MODEL_ID, "zipformer-en-streaming", vox)
        val basePreset = voxPreset.copy(detector = checkNotNull(ModelCatalog.byId(base)))
        val expectedRoutes = original.routes + voxPreset.routes
        SpeakSettings.save(context, original)
        assertEquals(original.copy(routes = expectedRoutes, detectorModelId = vox),
            SpeakSettings.applyCzechEnglishPreset(context, voxPreset))

        val selected = original.copy(detectorModelId = base)
        SpeakSettings.save(context, selected)
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.applyCzechEnglishPreset(context, voxPreset) }
        assertEquals(selected, SpeakSettings.load(context))
        assertEquals(selected.copy(routes = expectedRoutes), SpeakSettings.applyCzechEnglishPreset(context, basePreset))

        val abkhaz = selected.copy(routes = original.routes + ("ab" to omnilingual))
        SpeakSettings.save(context, abkhaz)
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.applyCzechEnglishPreset(context, basePreset) }
        assertEquals(abkhaz, SpeakSettings.load(context))
        assertEquals(abkhaz.copy(routes = expectedRoutes + ("ab" to omnilingual), detectorModelId = vox),
            SpeakSettings.applyCzechEnglishPreset(context, voxPreset))

        SpeakSettings.save(context, original)
        assertTrue(voxMarker.delete())
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.applyCzechEnglishPreset(context, voxPreset) }
        assertEquals(original, SpeakSettings.load(context))
        assertEquals(original.copy(routes = expectedRoutes, detectorModelId = base),
            SpeakSettings.applyCzechEnglishPreset(context, basePreset))
    }

    @Test
    fun bilingualPresetPrefersTheMoreAccurateInstalledEnglishModel() {
        listOf(ModelCatalog.VOXLINGUA_MODEL_ID, ModelCatalog.ORUKEET_MODEL_ID, "zipformer-en-streaming").forEach(::markModelInstalled)
        val repository = ModelRepository(context)
        val config = SpeakConfig(activeModelId = "zipformer-en-streaming", language = "en")
        assertEquals("zipformer-en-streaming", SpeakSettings.czechEnglishPreset(config, repository::isInstalled)?.english?.id)

        markModelInstalled(ModelCatalog.PARAKEET_V2_MODEL_ID)
        assertEquals(ModelCatalog.PARAKEET_V2_MODEL_ID,
            SpeakSettings.czechEnglishPreset(config, repository::isInstalled)?.english?.id)
    }

    @Test
    fun bilingualPresetPreservesAUserSelectedCzechModel() {
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        val czech = ModelCatalog.PARAKEET_V3_MODEL_ID
        val english = "zipformer-en-streaming"
        val marker = markModelInstalled(czech)
        listOf(detector, english, ModelCatalog.ORUKEET_MODEL_ID, ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
            .forEach(::markModelInstalled)
        val original = SpeakConfig(activeModelId = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID, language = "cs",
            routes = mapOf("cs" to czech))
        SpeakSettings.save(context, original)

        val repository = ModelRepository(context)
        val displayed = preset(czech, english, detector)
        assertFailsWith<DictationSettingsChangedException> {
            SpeakSettings.applyCzechEnglishPreset(context, preset(ModelCatalog.ORUKEET_MODEL_ID, english, detector))
        }
        assertEquals(original, SpeakSettings.load(context))
        assertEquals(displayed, SpeakSettings.czechEnglishPreset(original, repository::isInstalled))
        val withGerman = SpeakSettings.editRoutes(context, additions = mapOf("de" to czech))
        assertEquals(withGerman.copy(routes = withGerman.routes + ("en" to english), detectorModelId = detector),
            SpeakSettings.applyCzechEnglishPreset(context, displayed))

        SpeakSettings.save(context, original)
        assertTrue(marker.delete())
        assertNull(SpeakSettings.czechEnglishPreset(original, repository::isInstalled))
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.applyCzechEnglishPreset(context, displayed) }
        assertEquals(original, SpeakSettings.load(context))
    }

    @Test
    fun bilingualPresetUsesInstalledAlternativesForMissingRoutes() {
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        val parakeet = ModelCatalog.PARAKEET_V3_MODEL_ID
        val english = "moonshine-tiny-en-quantized"
        listOf(detector, parakeet, english, ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID, "nemotron-3-5-streaming-560ms-int8")
            .forEach(::markModelInstalled)
        val repository = ModelRepository(context)
        val original = SpeakConfig(activeModelId = english, language = "en")
        SpeakSettings.save(context, original)

        val displayed = preset(parakeet, english, detector)
        assertEquals(displayed, SpeakSettings.czechEnglishPreset(original, repository::isInstalled))
        val saved = SpeakSettings.applyCzechEnglishPreset(context, displayed)
        assertEquals(original.copy(routes = displayed.routes, detectorModelId = detector), saved)
        assertNull(SpeakSettings.czechEnglishPreset(saved, repository::isInstalled))
        assertEquals(preset(parakeet, parakeet, detector), SpeakSettings.czechEnglishPreset(original) {
            it.id == parakeet || it.id == detector
        })
        markModelInstalled(ModelCatalog.ORUKEET_MODEL_ID)
        assertEquals(preset(ModelCatalog.ORUKEET_MODEL_ID, english, detector),
            SpeakSettings.czechEnglishPreset(original, repository::isInstalled))
    }

    @Test
    fun bilingualPresetCarriesAnExplicitFastConformerSelectionIntoTheMissingCzechRoute() {
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        val english = "zipformer-en-streaming"
        val fastConformer = ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val marker = markModelInstalled(fastConformer)
        listOf(detector, english, orukeet, ModelCatalog.PARAKEET_V3_MODEL_ID).forEach(::markModelInstalled)
        val original = SpeakConfig(activeModelId = english, language = "en")
        SpeakSettings.save(context, original)
        val repository = ModelRepository(context)
        val previousProposal = preset(orukeet, english, detector)
        assertEquals(previousProposal, SpeakSettings.czechEnglishPreset(original, repository::isInstalled))

        val selected = SpeakSettings.selectCatalogModel(context, checkNotNull(ModelCatalog.byId(fastConformer)))
        val displayed = preset(fastConformer, english, detector)
        assertEquals(displayed, SpeakSettings.czechEnglishPreset(selected, repository::isInstalled))
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.applyCzechEnglishPreset(context, previousProposal) }
        assertEquals(selected, SpeakSettings.load(context))
        assertEquals(selected.copy(routes = displayed.routes, detectorModelId = detector),
            SpeakSettings.applyCzechEnglishPreset(context, displayed))

        SpeakSettings.save(context, selected)
        assertTrue(marker.delete())
        assertEquals(previousProposal, SpeakSettings.czechEnglishPreset(selected, repository::isInstalled))
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.applyCzechEnglishPreset(context, displayed) }
        assertEquals(selected, SpeakSettings.load(context))
    }

    @Test
    fun enablingRoutingPreservesNewerRoutesAndDefaultModel() {
        val oldDefault = "whisper-tiny-int8"
        val newDefault = ModelCatalog.ORUKEET_MODEL_ID
        val english = "zipformer-en-streaming"
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        listOf(oldDefault, newDefault, english, detector).forEach(::markModelInstalled)
        val shown = SpeakConfig(activeModelId = oldDefault, detectorModelId = detector, routes = mapOf("en" to english))
        SpeakSettings.save(context, shown)
        val latest = shown.copy(activeModelId = newDefault, livePreview = false, routes = shown.routes + ("cs" to newDefault))
        SpeakSettings.save(context, latest)

        assertEquals(latest.copy(routingEnabled = true), SpeakSettings.setRoutingEnabled(context, true))
        assertEquals(latest.copy(routingEnabled = true), SpeakSettings.load(context))
        assertEquals(latest, SpeakSettings.setRoutingEnabled(context, false))
        assertEquals(latest, SpeakSettings.load(context))
    }

    @Test
    fun firstSelectionRequiresTheDownloadAndCannotOverwriteAConcurrentChoice() {
        val shown = SpeakSettings.load(context)
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        assertFailsWith<IllegalStateException> { SpeakSettings.selectFirstModel(context, shown, model, "cs") }
        assertEquals(shown, SpeakSettings.load(context))
        markModelInstalled(model.id)
        assertFailsWith<IllegalArgumentException> { SpeakSettings.selectFirstModel(context, shown, model, "en") }
        val selected = SpeakSettings.selectFirstModel(context, shown, model, "cs")
        assertEquals(shown.copy(activeModelId = model.id, language = "cs", enabled = true), selected)
        val paused = SpeakSettings.setDictationEnabled(context, false)
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.selectFirstModel(context, shown, model, "cs") }
        assertEquals(paused, SpeakSettings.load(context))
    }

    @Test
    fun firstSelectionUsesLanguageForMatchingOnlyWhenTheModelDetectsItAutomatically() {
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        markModelInstalled(model.id)
        val selected = SpeakSettings.selectFirstModel(context, SpeakSettings.load(context), model, "cs")
        assertEquals(model.id, selected.activeModelId)
        assertNull(selected.language)
    }

    @Test
    fun dashboardControlsKeepNewerRoutesAndModelSelection() {
        val english = "zipformer-en-streaming"
        val bilingual = ModelCatalog.ORUKEET_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        val cleanup = "qwen3-06b-editing"
        listOf(english, bilingual, detector, cleanup).forEach(::markModelInstalled)
        val shown = SpeakConfig(activeModelId = english, language = "en", detectorModelId = detector, enabled = true)
        SpeakSettings.save(context, shown)
        val latest = shown.copy(
            activeModelId = bilingual,
            language = null,
            routes = mapOf("cs" to bilingual, "en" to english),
            routingEnabled = true,
            semanticModelId = cleanup,
        )
        SpeakSettings.save(context, latest)

        val previewOff = latest.copy(livePreview = false)
        assertEquals(previewOff, SpeakSettings.setLivePreview(context, false))
        val paused = previewOff.copy(enabled = false)
        assertEquals(paused, SpeakSettings.setDictationEnabled(context, false))
        val cleaned = paused.copy(semanticEnabled = true)
        assertEquals(cleaned, SpeakSettings.setTextCleanupEnabled(context, true))
        assertEquals(cleaned.copy(enabled = true), SpeakSettings.setDictationEnabled(context, true))
        assertEquals(cleaned.copy(enabled = true), SpeakSettings.load(context))
    }

    @Test
    fun aStaleLanguagePickerCannotRestoreThePreviousModel() {
        val whisper = "whisper-base-int8"
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        listOf(whisper, orukeet, detector).forEach(::markModelInstalled)
        val shown = SpeakConfig(activeModelId = whisper, language = "en", detectorModelId = detector,
            routes = mapOf("cs" to orukeet))
        SpeakSettings.save(context, shown)
        val latest = SpeakSettings.selectCatalogModel(context, checkNotNull(ModelCatalog.byId(orukeet)))

        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.setDictationLanguage(context, whisper, "cs") }
        assertEquals(latest, SpeakSettings.load(context))

        SpeakSettings.save(context, shown)
        val routed = SpeakSettings.setRoutingEnabled(context, true)
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.setDictationLanguage(context, whisper, "cs") }
        assertEquals(routed, SpeakSettings.load(context))
        SpeakSettings.setRoutingEnabled(context, false)
        assertEquals(shown.copy(language = "cs"), SpeakSettings.setDictationLanguage(context, whisper, "cs"))
        assertEquals(shown.copy(language = null), SpeakSettings.setDictationLanguage(context, whisper, null))
    }

    @Test
    fun firstBilingualModelSelectionEnablesDictation() {
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        markModelInstalled(orukeet)
        val initial = SpeakConfig()
        val expected = initial.copy(activeModelId = orukeet, enabled = true)

        assertEquals(expected, SpeakSettings.useOrukeetForCzechAndEnglish(context, initial))
        assertEquals(expected, SpeakSettings.load(context))
    }

    @Test
    fun bilingualRecordingUsesOrukeetAndRetainsTheLatestRoutingSettings() {
        val english = "zipformer-en-streaming"
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        listOf(english, detector).forEach(::markModelInstalled)
        val marker = markModelInstalled(orukeet)
        val shown = SpeakConfig(activeModelId = english, language = "en", routingEnabled = true,
            detectorModelId = detector, routes = mapOf("cs" to orukeet, "en" to english),
            routingFallbackModelId = orukeet, routingAutomaticFallback = true,
            routingFallbackOnLanguageChange = true)
        SpeakSettings.save(context, shown)
        val latest = shown.copy(livePreview = false, routes = shown.routes + ("fr" to orukeet))
        SpeakSettings.save(context, latest)

        val direct = latest.copy(activeModelId = orukeet, language = null, routingEnabled = false)
        assertEquals(direct, SpeakSettings.useOrukeetForCzechAndEnglish(context, shown))
        assertEquals(direct, SpeakSettings.load(context))
        assertEquals(RecognitionChoice(checkNotNull(ModelCatalog.byId(orukeet)), null),
            SpeakSettings.selectRecognition(direct, "en", setOf(english, orukeet)))
        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.useOrukeetForCzechAndEnglish(context, shown) }
        val routedAgain = SpeakSettings.setRoutingEnabled(context, true)
        assertEquals(direct.copy(routingEnabled = true), routedAgain)

        assertTrue(marker.delete())
        assertFailsWith<DictationSettingsChangedException> {
            SpeakSettings.useOrukeetForCzechAndEnglish(context, routedAgain)
        }
        assertEquals(routedAgain, SpeakSettings.load(context))
    }

    @Test
    fun bilingualRecordingKeepsThePreviousImplicitFallbackWhenRoutingReturns() {
        val english = "zipformer-en-streaming"
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val parakeet = ModelCatalog.PARAKEET_V3_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        val installed = setOf(english, orukeet, parakeet, detector)
        installed.forEach(::markModelInstalled)
        val routed = SpeakConfig(activeModelId = parakeet, enabled = true, routingEnabled = true,
            detectorModelId = detector, routes = mapOf("cs" to orukeet, "en" to english),
            routingAutomaticFallback = true, routingFallbackOnLanguageChange = true)
        SpeakSettings.save(context, routed)
        assertEquals(parakeet, SpeakSettings.selectRecognition(routed, "sk", installed).model.id)

        val direct = SpeakSettings.useOrukeetForCzechAndEnglish(context, routed)
        assertEquals(routed.copy(activeModelId = orukeet, routingEnabled = false,
            routingFallbackModelId = parakeet), direct)
        assertEquals(orukeet, SpeakSettings.selectRecognition(direct, "sk", installed).model.id)

        val restored = SpeakSettings.setRoutingEnabled(context, true)
        assertEquals(routed.routes, restored.routes)
        assertEquals(parakeet, SpeakSettings.selectRecognition(restored, "sk", installed).model.id)
        val handoff = SpeakSettings.selectRecognition(restored, "cs", previewLanguage = "en") { it.id in installed }
        assertEquals(parakeet, handoff.model.id)
        assertNull(handoff.language)
    }

    @Test
    fun usingACatalogModelDirectlyPreservesThePreviousRoutingFallback() {
        val english = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        listOf(english.id, detector).forEach(::markModelInstalled)
        val fallbackMarker = markModelInstalled(orukeet)
        val routed = SpeakConfig(activeModelId = orukeet, enabled = true, routingEnabled = true,
            detectorModelId = detector, routes = mapOf("en" to english.id), routingAutomaticFallback = true)
        SpeakSettings.save(context, routed)
        val direct = routed.copy(activeModelId = english.id, language = "en", routingEnabled = false,
            routingFallbackModelId = orukeet)
        val first = SpeakSettings.useCatalogModelDirectly(context, routed, english, null)
        assertEquals(direct, first)
        assertEquals(direct.copy(routingEnabled = true), SpeakSettings.setRoutingEnabled(context, true))
        assertEquals(orukeet, SpeakSettings.selectRecognition(SpeakSettings.load(context), "cs", setOf(orukeet, english.id)).model.id)

        assertFailsWith<DictationSettingsChangedException> { SpeakSettings.useCatalogModelDirectly(context, routed, english, null) }
        val paused = routed.copy(enabled = false)
        SpeakSettings.save(context, paused)
        assertTrue(fallbackMarker.delete())
        assertFailsWith<DictationSettingsChangedException> {
            SpeakSettings.useCatalogModelDirectly(context, paused, checkNotNull(ModelCatalog.byId(orukeet)), null)
        }
        assertEquals(paused, SpeakSettings.load(context))
        assertEquals(direct.copy(enabled = false), SpeakSettings.useCatalogModelDirectly(context, paused, english, null))
        assertEquals(direct.copy(enabled = false), SpeakSettings.load(context))
    }

    @Test
    fun aDirectSwitchDoesNotMakeAnUnusableImplicitFallbackActive() {
        val orukeet = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val english = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        listOf(orukeet.id, english.id, detector).forEach(::markModelInstalled)
        val routed = SpeakConfig(activeModelId = orukeet.id, enabled = true, routingEnabled = true,
            detectorModelId = detector, routes = mapOf("en" to english.id), routingAutomaticFallback = true)
        SpeakSettings.save(context, routed)
        SpeakSettings.setRoutingEnabled(context, false)
        SpeakSettings.selectCatalogModel(context, english)
        val unavailable = SpeakSettings.setRoutingEnabled(context, true)
        assertEquals(null, SpeakSettings.automaticFallbackModel(unavailable))

        val direct = SpeakSettings.useCatalogModelDirectly(context, unavailable, orukeet, null)
        assertEquals(unavailable.copy(activeModelId = orukeet.id, language = null, routingEnabled = false,
            routingAutomaticFallback = false), direct)
        val restored = SpeakSettings.setRoutingEnabled(context, true)
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(restored, "cs", setOf(orukeet.id, english.id))
        }
    }

    @Test
    fun missingSavedRouteAllowsPausingAndDisablingRoutingButBlocksActivation() {
        markModelInstalled("whisper-tiny-int8")
        markModelInstalled("whisper-tiny-lid")
        val routeMarker = markModelInstalled("zipformer-en-streaming")
        val routed = SpeakConfig(
            activeModelId = "whisper-tiny-int8", enabled = true, routingEnabled = true,
            detectorModelId = "whisper-tiny-lid", routes = mapOf("en" to "zipformer-en-streaming"),
        )
        SpeakSettings.save(context, routed)
        assertTrue(routeMarker.delete())

        val paused = routed.copy(enabled = false)
        assertEquals(paused, SpeakSettings.setDictationEnabled(context, false))
        assertEquals(paused, SpeakSettings.load(context))
        assertFailsWith<IllegalStateException> { SpeakSettings.save(context, routed) }
        assertEquals(paused, SpeakSettings.load(context))

        val direct = paused.copy(routingEnabled = false)
        SpeakSettings.save(context, direct)
        assertEquals(direct, SpeakSettings.load(context))
        assertFailsWith<IllegalStateException> { SpeakSettings.save(context, paused) }
        assertFailsWith<IllegalStateException> {
            SpeakSettings.save(context, direct.copy(routes = direct.routes + ("cs" to "whisper-base-int8")))
        }
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.save(context, direct.copy(routes = mapOf("cs" to "zipformer-en-streaming")))
        }
        assertEquals(direct, SpeakSettings.load(context))

        val enabledDirect = direct.copy(enabled = true)
        SpeakSettings.save(context, enabledDirect)
        assertEquals(enabledDirect, SpeakSettings.load(context))
    }

    @Test
    fun missingUnusedDefaultAllowsRoutedDictationToResume() {
        val default = "whisper-tiny-int8"
        val english = "zipformer-en-streaming"
        val czech = ModelCatalog.ORUKEET_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        val fallback = "parakeet-tdt-v3-int8"
        val defaultMarker = markModelInstalled(default)
        listOf(english, czech, detector, fallback).forEach(::markModelInstalled)
        val direct = SpeakConfig(activeModelId = default, enabled = true,
            detectorModelId = detector, routes = mapOf("en" to english, "cs" to czech))
        SpeakSettings.save(context, direct)
        assertTrue(defaultMarker.delete())

        val routed = direct.copy(routingEnabled = true)
        assertEquals(routed, SpeakSettings.setRoutingEnabled(context, true))
        assertEquals(routed.copy(enabled = false), SpeakSettings.setDictationEnabled(context, false))
        assertEquals(routed, SpeakSettings.setDictationEnabled(context, true))
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackEnabled(context, true) }
        val separateFallback = SpeakSettings.setRoutingFallbackModel(context, fallback)
        assertEquals(separateFallback.copy(routingAutomaticFallback = true),
            SpeakSettings.setRoutingFallbackEnabled(context, true))
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackModel(context, null) }
        SpeakSettings.setRoutingFallbackEnabled(context, false)
        assertEquals(separateFallback.copy(routingFallbackOnLanguageChange = true),
            SpeakSettings.setRoutingFallbackOnLanguageChange(context, true))
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackModel(context, null) }
        assertEquals(routed, SpeakSettings.stopUsingModel(context, fallback))

        val pausedDirect = routed.copy(routingEnabled = false, enabled = false)
        assertEquals(pausedDirect, SpeakSettings.setRoutingEnabled(context, false))
        assertFailsWith<IllegalStateException> { SpeakSettings.setDictationEnabled(context, true) }
        assertEquals(pausedDirect, SpeakSettings.load(context))

        for (fallbackId in listOf(null, default)) {
            val restoredMarker = markModelInstalled(default)
            val pausedFallback = routed.copy(enabled = false, routingAutomaticFallback = true, routingFallbackModelId = fallbackId)
            SpeakSettings.save(context, pausedFallback)
            assertTrue(restoredMarker.delete())
            assertFailsWith<IllegalStateException> { SpeakSettings.setDictationEnabled(context, true) }
            assertEquals(pausedFallback, SpeakSettings.load(context))
            assertEquals(pausedFallback.copy(routingAutomaticFallback = false),
                SpeakSettings.setRoutingFallbackEnabled(context, false))
        }
    }

    @Test
    fun missingSavedActiveModelAndDetectorDoNotPreventPausingAndClearing() {
        val activeMarker = markModelInstalled("whisper-tiny-int8")
        val detectorMarker = markModelInstalled("whisper-tiny-lid")
        val routed = SpeakConfig(
            activeModelId = "whisper-tiny-int8", enabled = true, routingEnabled = true,
            detectorModelId = "whisper-tiny-lid", routes = mapOf("cs" to "whisper-tiny-int8"),
        )
        SpeakSettings.save(context, routed)
        assertTrue(activeMarker.delete())
        assertTrue(detectorMarker.delete())

        val paused = routed.copy(enabled = false)
        SpeakSettings.save(context, paused)
        assertEquals(paused, SpeakSettings.load(context))
        val cleared = paused.copy(activeModelId = null, routingEnabled = false, detectorModelId = null)
        SpeakSettings.save(context, cleared)
        assertEquals(cleared, SpeakSettings.load(context))
    }

    @Test
    fun missingSavedCleanupAndRouteAllowRecoveryButPreventResumingWithCleanup() {
        markModelInstalled("whisper-tiny-int8")
        markModelInstalled("whisper-tiny-lid")
        val routeMarker = markModelInstalled("zipformer-en-streaming")
        val cleanup = requireNotNull(ModelCatalog.byId("qwen3-06b-editing"))
        markModelInstalled(cleanup.id)
        val cleanupAsset = ModelRepository(context).file(cleanup, cleanup.files.single().name)
        val routed = SpeakConfig(
            activeModelId = "whisper-tiny-int8", enabled = true, routingEnabled = true,
            detectorModelId = "whisper-tiny-lid", routes = mapOf("en" to "zipformer-en-streaming"),
            semanticEnabled = true, semanticModelId = cleanup.id,
        )
        SpeakSettings.save(context, routed)
        assertTrue(routeMarker.delete())
        assertTrue(cleanupAsset.delete())

        val direct = routed.copy(routingEnabled = false)
        SpeakSettings.save(context, direct)
        val paused = direct.copy(enabled = false)
        SpeakSettings.save(context, paused)
        assertEquals(paused, SpeakSettings.load(context))
        assertFailsWith<IllegalStateException> { SpeakSettings.save(context, direct) }
        assertFailsWith<IllegalStateException> {
            SpeakSettings.save(context, paused.copy(semanticModelId = "qwen3-17b-editing"))
        }
        assertEquals(paused, SpeakSettings.load(context))

        val cleanupOff = paused.copy(semanticEnabled = false)
        SpeakSettings.save(context, cleanupOff)
        assertFailsWith<IllegalStateException> { SpeakSettings.save(context, paused) }
        assertEquals(cleanupOff, SpeakSettings.load(context))
        val resumed = cleanupOff.copy(enabled = true)
        SpeakSettings.save(context, resumed)
        assertEquals(resumed, SpeakSettings.load(context))
    }

    @Test
    fun parakeetAcceptsAutomaticAndRoutedSelectionButRejectsManualLanguage() {
        val modelId = "parakeet-tdt-v3-int8"
        val direct = SpeakConfig(activeModelId = modelId)
        val routed = direct.copy(
            routingEnabled = true, detectorModelId = "whisper-tiny-lid", routes = mapOf("cs" to modelId),
        )
        val installed = setOf(modelId)
        assertEquals(modelId, SpeakSettings.selectModel(direct, null, installed).id)
        assertEquals(modelId, SpeakSettings.selectModel(routed, "cs", installed).id)
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.selectModel(direct.copy(language = "cs"), null, installed)
        }
        val noLanguage = assertFailsWith<MissingLanguageRouteException> { SpeakSettings.selectModel(routed, null, installed) }
        assertEquals(null, noLanguage.detectedLanguage)
        val unknownLabel = assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectModel(routed, "unsupported", installed)
        }
        assertEquals(null, unknownLabel.detectedLanguage)
        val missingRoute = assertFailsWith<MissingLanguageRouteException> { SpeakSettings.selectModel(routed, "en", installed) }
        assertEquals("en", missingRoute.detectedLanguage)
        assertEquals(null, missingRoute.configuredModelId)
        val missingModel = assertFailsWith<MissingLanguageRouteException> { SpeakSettings.selectModel(routed, "cs", emptySet()) }
        assertEquals("cs", missingModel.detectedLanguage)
        assertEquals(modelId, missingModel.configuredModelId)
        val directMissing = assertFailsWith<IllegalStateException> {
            SpeakSettings.selectModel(direct, null, emptySet())
        }
        assertFalse(directMissing is MissingLanguageRouteException)
    }

    @Test
    fun automaticFallbackAppliesOnlyToUnmatchedFinalLanguageWithACompatibleInstalledModel() {
        val automatic = requireNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val config = SpeakConfig(
            activeModelId = automatic.id, language = "cs", routingEnabled = true, routingAutomaticFallback = true,
            detectorModelId = "whisper-tiny-lid", routes = mapOf("en" to english.id),
        )
        val installed = setOf(automatic.id, english.id)
        assertEquals(RecognitionChoice(english, "en"), SpeakSettings.selectRecognition(config, "en", installed))
        assertEquals(RecognitionChoice(automatic, null), SpeakSettings.selectRecognition(config, "sk", installed))
        assertEquals(RecognitionChoice(automatic, null), SpeakSettings.selectRecognition(config, null, installed))
        assertEquals(RecognitionChoice(automatic, "cs"),
            SpeakSettings.selectRecognition(config.copy(routingEnabled = false), "sk", installed))
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(config, "sk", installed, allowAutomaticFallback = false)
        }
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(config, "en", setOf(automatic.id))
        }
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(config, "sk", setOf(english.id))
        }
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(config.copy(activeModelId = english.id), "sk", installed)
        }
    }

    @Test
    fun readinessChecksOnlyTheRecognizersEligibleForTheDecision() {
        val automatic = ModelCatalog.ORUKEET_MODEL_ID
        val english = "zipformer-en-streaming"
        val config = SpeakConfig(
            activeModelId = automatic, routingEnabled = true, routingAutomaticFallback = true,
            detectorModelId = "whisper-tiny-lid", routes = mapOf("en" to english, "cs" to automatic),
        )
        val checked = mutableListOf<String>()
        fun select(language: String, installed: Set<String>, fallback: Boolean = true): RecognitionChoice {
            checked.clear()
            return SpeakSettings.selectRecognition(config, language, allowAutomaticFallback = fallback) { model ->
                checked += model.id
                model.id in installed
            }
        }

        assertEquals(english, select("en", setOf(automatic, english)).model.id)
        assertEquals(listOf(english), checked)
        assertFailsWith<MissingLanguageRouteException> { select("en", setOf(automatic)) }
        assertEquals(listOf(english), checked)
        assertEquals(automatic, select("sk", setOf(automatic)).model.id)
        assertEquals(listOf(automatic), checked)
        assertFailsWith<MissingLanguageRouteException> { select("sk", setOf(automatic), fallback = false) }
        assertTrue(checked.isEmpty())
    }

    @Test
    fun anUnavailableAutomaticFallbackNamesTheModelWithoutChangingRoutePrecedence() {
        val english = "zipformer-en-streaming"
        val fallback = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(
            activeModelId = english, routingEnabled = true, routingAutomaticFallback = true,
            routingFallbackModelId = fallback.id, detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
            routes = mapOf("en" to english),
        )
        for ((detected, expectedLanguage) in listOf("sk" to "sk", null to null, "und" to null)) {
            val failure = assertFailsWith<MissingLanguageRouteException> {
                SpeakSettings.selectRecognition(config, detected, setOf(english))
            }
            assertEquals(expectedLanguage, failure.detectedLanguage)
            assertNull(failure.configuredModelId)
            assertEquals(fallback.id, failure.fallbackModelId)
            assertEquals(RecognitionChoice(fallback, null),
                SpeakSettings.selectRecognition(config, detected, setOf(english, fallback.id)))
        }
        assertEquals(english, SpeakSettings.selectRecognition(config, "en", setOf(english)).model.id)
        val missingRoute = assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(config, "en", setOf(fallback.id))
        }
        assertEquals(english, missingRoute.configuredModelId)
        assertNull(missingRoute.fallbackModelId)
        val fallbackDisabled = assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(config.copy(routingAutomaticFallback = false), "sk", setOf(english))
        }
        assertNull(fallbackDisabled.fallbackModelId)
    }

    private fun preset(czech: String, english: String, detector: String) = CzechEnglishPreset(
        checkNotNull(ModelCatalog.byId(czech)), checkNotNull(ModelCatalog.byId(english)), checkNotNull(ModelCatalog.byId(detector)),
    )

    private fun markModelInstalled(id: String): File {
        val repository = ModelRepository(context)
        val model = requireNotNull(ModelCatalog.byId(id))
        val directory = repository.directory(model)
        check(directory.isDirectory || directory.mkdirs())
        fakeModelDirectories += directory
        model.files.forEach { asset ->
            RandomAccessFile(repository.file(model, asset.name), "rw").use { it.setLength(asset.size) }
        }
        val marker = File(directory, "ready")
        val stamp = model.files.joinToString("\n", prefix = "$id\n") { "${it.name}:${it.size}:${it.sha256}" }
        marker.writeText(stamp, Charsets.US_ASCII)
        assertTrue(repository.isInstalled(model))
        return marker
    }

    @Test
    fun corruptSuffixFailsWithoutExposingPrivateSavedPayload() {
        SpeakSettings.save(context, SpeakConfig())
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = preferences.all.keys.single()
        preferences.edit().putString(key, preferences.getString(key, "") + "PRIVATE_SETTINGS_SENTINEL").commit()
        val error = assertFailsWith<IllegalArgumentException> { SpeakSettings.load(context) }
        assertFalse(error.message.orEmpty().contains("PRIVATE_SETTINGS_SENTINEL"))
    }

    @Test
    fun selectingAnInstalledModelCanRecoverInvalidSettings() {
        val model = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        check(preferences.edit().putString(key, "{").commit())

        assertFailsWith<InvalidDictationSettingsException> { SpeakSettings.setLivePreview(context, false) }
        assertFailsWith<IllegalStateException> { SpeakSettings.selectCatalogModel(context, model) }
        assertEquals("{", preferences.getString(key, null))

        markModelInstalled(model.id)
        val recovered = SpeakConfig(activeModelId = model.id, language = "en", enabled = true)
        assertEquals(recovered, SpeakSettings.selectCatalogModel(context, model))
        assertEquals(recovered, SpeakSettings.load(context))
    }

    @Test
    fun disablingAutomaticCleanupDoesNotReleaseTheWritingToolsModel() {
        val model = "qwen3-06b-editing"
        markModelInstalled(model)
        SpeakSettings.save(context, SpeakConfig(semanticModelId = model, semanticEnabled = true, writingTools = true))
        val manual = SpeakSettings.setTextCleanupEnabled(context, false)
        assertTrue(manual.writingTools && manual.references(model))
        assertFalse(manual.references(ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID))
        val stopped = SpeakSettings.stopUsingModel(context, model)
        assertFalse(stopped.writingTools || stopped.references(model))
        assertEquals(stopped, SpeakSettings.load(context))
    }

    @Test
    fun cleanupSelectionSurvivesReloadAndLegacySettingsKeepTheirOriginalModel() {
        val selected = SpeakConfig(semanticModelId = "qwen3-17b-editing")
        assertEquals("gemma-4-e2b-editing", SpeakSettings.load(context).semanticModelId)
        SpeakSettings.save(context, selected)
        assertEquals(selected, SpeakSettings.load(context))
        assertEquals(selected.semanticModelId, SpeakSettings.semanticModel(selected).id)
        assertTrue(selected.copy(semanticEnabled = true).references(selected.semanticModelId))
        assertFalse(selected.copy(semanticEnabled = true).references("qwen3-06b-editing"))
        assertFailsWith<IllegalArgumentException> {
            SpeakSettings.save(context, selected.copy(semanticModelId = "zipformer-en-streaming"))
        }
        assertEquals(selected, SpeakSettings.load(context))

        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = preferences.all.keys.single()
        val legacy = JSONObject(requireNotNull(preferences.getString(key, null))).apply { remove("semantic_model") }
        preferences.edit().putString(key, legacy.toString()).commit()
        assertEquals("qwen3-06b-editing", SpeakSettings.load(context).semanticModelId)
    }

    @Test
    fun automaticFallbackIsOptInAndSurvivesReload() {
        val default = SpeakConfig()
        assertFalse(SpeakSettings.load(context).routingAutomaticFallback)
        val enabled = default.copy(routingAutomaticFallback = true)
        SpeakSettings.save(context, enabled)
        assertEquals(enabled, SpeakSettings.load(context))
        SpeakSettings.save(context, default)
        assertEquals(default, SpeakSettings.load(context))

        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = preferences.all.keys.single()
        val saved = JSONObject(requireNotNull(preferences.getString(key, null)))
        assertFalse(saved.has("routing_automatic_fallback"))
        saved.put("routing_automatic_fallback", "true")
        preferences.edit().putString(key, saved.toString()).commit()
        assertFailsWith<IllegalArgumentException> { SpeakSettings.load(context) }
    }

    @Test
    fun separateFallbackPreservesTheDefaultAndRunsOnlyForAnUnmatchedFinalRoute() {
        val english = "zipformer-en-streaming"
        val fallback = ModelCatalog.ORUKEET_MODEL_ID
        val detector = "voxlingua107-ecapa-int8-lid"
        listOf(english, detector).forEach(::markModelInstalled)
        val config = SpeakConfig(activeModelId = english, language = "en", routingEnabled = true,
            detectorModelId = detector, routes = mapOf("en" to english))
        SpeakSettings.save(context, config)
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackModel(context, fallback) }
        assertFailsWith<IllegalArgumentException> { SpeakSettings.setRoutingFallbackModel(context, english) }
        val marker = markModelInstalled(fallback)
        val chosen = SpeakSettings.setRoutingFallbackModel(context, fallback)
        assertEquals(config.copy(routingFallbackModelId = fallback), chosen)
        assertFalse(chosen.references(fallback))
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(chosen, "sk", setOf(english, fallback))
        }
        val enabled = SpeakSettings.setRoutingFallbackEnabled(context, true)
        assertEquals(chosen.copy(routingAutomaticFallback = true), SpeakSettings.load(context))
        assertTrue(enabled.references(fallback))
        val installed = setOf(english, fallback)
        assertEquals(RecognitionChoice(requireNotNull(ModelCatalog.byId(fallback)), null),
            SpeakSettings.selectRecognition(enabled, "sk", installed))
        assertEquals(english, SpeakSettings.selectRecognition(enabled, "en", installed).model.id)
        assertEquals(english, SpeakSettings.selectRecognition(enabled.copy(routingEnabled = false), "sk", installed).model.id)
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(enabled, "sk", installed, allowAutomaticFallback = false)
        }
        assertFailsWith<MissingLanguageRouteException> {
            SpeakSettings.selectRecognition(enabled, "en", setOf(fallback))
        }
        assertTrue(marker.delete())
        val disabled = SpeakSettings.setRoutingFallbackEnabled(context, false)
        assertFalse(disabled.references(fallback))
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackEnabled(context, true) }
        markModelInstalled(fallback)
        assertEquals(enabled, SpeakSettings.setRoutingFallbackEnabled(context, true))
        assertEquals(config, SpeakSettings.stopUsingModel(context, fallback))
        assertEquals(config, SpeakSettings.load(context))
    }

    @Test
    fun languageChangeFallbackIsOptInAndRequiresTwoKnownRoutes() {
        val english = "zipformer-en-streaming"
        val czech = "parakeet-tdt-v3-int8"
        val fallback = ModelCatalog.ORUKEET_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        listOf(english, detector).forEach(::markModelInstalled)
        val czechMarker = markModelInstalled(czech)
        val fallbackMarker = markModelInstalled(fallback)
        val config = SpeakConfig(activeModelId = english, language = "en", enabled = true, routingEnabled = true,
            detectorModelId = detector, routes = mapOf("cs" to czech, "en" to english), routingFallbackModelId = fallback)
        SpeakSettings.save(context, config)
        assertFalse(SpeakSettings.load(context).routingFallbackOnLanguageChange)

        val installed = setOf(english, czech, fallback)
        fun select(settings: SpeakConfig, prefix: String?, final: String?, available: Set<String> = installed) =
            SpeakSettings.selectRecognition(settings, final, previewLanguage = prefix) { it.id in available }

        val assigned = RecognitionChoice(requireNotNull(ModelCatalog.byId(english)), "en")
        val automatic = RecognitionChoice(requireNotNull(ModelCatalog.byId(fallback)), null)
        assertEquals(assigned, select(config, "cs", "en"))
        val enabled = SpeakSettings.setRoutingFallbackOnLanguageChange(context, true)
        assertEquals(config.copy(routingFallbackOnLanguageChange = true), SpeakSettings.load(context))
        assertTrue(enabled.references(fallback))
        assertEquals(automatic, select(enabled, "cs", "en"))
        assertEquals(automatic, select(enabled, "en", "cs"))
        for (prefix in listOf(null, "en", "sk")) assertEquals(assigned, select(enabled, prefix, "en"))
        assertEquals(assigned, select(enabled, "cs", "en", installed - fallback))
        assertEquals(assigned, select(enabled, "cs", "en", installed - czech))
        assertFailsWith<MissingLanguageRouteException> { select(enabled, "cs", "en", installed - english) }
        assertFailsWith<MissingLanguageRouteException> { select(enabled, "cs", "sk") }
        assertEquals(automatic, select(enabled.copy(routingAutomaticFallback = true), "cs", "sk"))
        val whisper = requireNotNull(ModelCatalog.byId("whisper-base-int8"))
        val arabic = enabled.copy(routes = enabled.routes + ("ar" to whisper.id))
        assertEquals(RecognitionChoice(whisper, "ar"), select(arabic, "cs", "ar", installed + whisper.id))
        val batchPair = enabled.copy(routes = enabled.routes + ("sk" to czech))
        val assignedSlovak = RecognitionChoice(requireNotNull(ModelCatalog.byId(czech)), "sk")
        assertEquals(assignedSlovak, select(batchPair, "cs", "sk", installed - english))

        assertTrue(czechMarker.delete())
        assertFailsWith<IllegalStateException> { SpeakSettings.save(context, config.copy(livePreview = false)) }
        assertEquals(config, SpeakSettings.setRoutingFallbackOnLanguageChange(context, false))
        assertEquals(config, SpeakSettings.load(context))
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackOnLanguageChange(context, true) }
        markModelInstalled(czech)
        assertEquals(enabled, SpeakSettings.setRoutingFallbackOnLanguageChange(context, true))
        assertTrue(fallbackMarker.delete())
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackEnabled(context, true) }
        assertEquals(enabled, SpeakSettings.load(context))
        assertEquals(config.copy(routingFallbackModelId = null), SpeakSettings.stopUsingModel(context, fallback))
        assertFailsWith<IllegalStateException> { SpeakSettings.setRoutingFallbackOnLanguageChange(context, true) }
    }
}
