package cz.localvoice.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.ComparisonFailure
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.model.MultipleFailureException
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

@RunWith(AndroidJUnit4::class)
class DashboardInstrumentedTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>(
        effectContext = object : MotionDurationScale {
            override val scaleFactor = 1f
        },
    )
    private var previousTestMode: Boolean? = null

    @After fun restoreTestMode() {
        previousTestMode?.let { UserSettings.setTestMode(ui.activity, it) }
    }

    @Test fun placementKeepsItsEditingOrientationAndReturnsToTheEntryRotationAfterRecreation() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("placementRecreation") == "true")
        assertTrue("Placement test requires completed onboarding", UserSettings.isOnboardingDone(ui.activity))
        @Suppress("DEPRECATION") // WindowManager also provides display rotation on Android 9.
        fun rotation(): Int = ui.activity.windowManager.defaultDisplay.rotation
        fun keyboardVisible(): Boolean = ViewCompat.getRootWindowInsets(ui.activity.window.decorView)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true

        val entry = requireNotNull(arguments.getString("placementEntryRotation")).toInt()
        ui.waitUntil(8_000) { rotation() == entry }
        val entryPolicy = ui.activity.requestedOrientation
        val entrySoftInput = ui.activity.window.attributes.softInputMode
        val wasPortrait = ui.activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val editingOrientation = if (wasPortrait) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        val editingChoice = if (wasPortrait) R.string.appearance_landscape else R.string.appearance_portrait
        ui.onNodeWithText(text(R.string.appearance_title)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.appearance_placement)).performScrollTo().performClick()
        ui.waitUntil(8_000) { keyboardVisible() }
        ui.onNodeWithText(text(editingChoice)).performClick()
        ui.waitUntil(8_000) {
            ui.activity.resources.configuration.orientation == editingOrientation && keyboardVisible()
        }
        val editing = rotation()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText(text(R.string.appearance_placement_title)).assertIsDisplayed()
        Log.i("SeliaSpeakQA", "placement_recreation entry=$entry editing=$editing recreated=${rotation()}")
        ui.waitUntil(8_000) { rotation() == editing && keyboardVisible() }
        ui.onNodeWithText(text(R.string.appearance_placement_done)).performClick()
        ui.waitUntil(8_000) { rotation() == entry && !keyboardVisible() }
        ui.onNodeWithText(text(R.string.appearance_placement)).performScrollTo().assertIsDisplayed()
        assertEquals(entryPolicy, ui.activity.requestedOrientation)
        assertEquals(entrySoftInput, ui.activity.window.attributes.softInputMode)
        Log.i("SeliaSpeakQA", "placement_recreation entry=$entry restored=${rotation()} keyboard_hidden=true policy=$entryPolicy soft_input=$entrySoftInput")
    }

    @Test fun practiceTextSurvivesNavigationAndClearsWithoutBeingSavedOnRecreation() {
        prepareTestMode(false)
        openDashboard()
        ui.onNode(practiceAction()).assertDoesNotExist()
        openDeveloperOptions()
        testModeSwitch().assertIsOff().performClick().assertIsOn()
        ui.activityRule.scenario.recreate()
        testModeSwitch().assertIsOn()
        goBack()
        val needsSetup = ui.onAllNodesWithText(text(R.string.open_practice)).fetchSemanticsNodes().isNotEmpty()
        openPractice()
        if (needsSetup) {
            ui.onNode((hasText(text(R.string.choose_model)) or hasText(text(R.string.review_permissions)) or
                hasText(text(R.string.resume_dictation)) or hasText(text(R.string.choose_detector)) or
                hasText(text(R.string.install_semantic))) and hasClickAction()).assertExists()
        }
        ui.onNodeWithText(text(R.string.clear_test_text)).assertIsNotEnabled()
        val draft = "word ".repeat(2_000) + "end"
        ui.onNode(hasSetTextAction()).performTextReplacement(draft)
        ui.onNode(hasSetTextAction()).assertTextContains(draft)
        ui.onNode(hasSetTextAction()).performTextReplacement("x".repeat(MAX_FIELD_CHARS + 1))
        ui.onNode(hasSetTextAction()).assertTextContains(draft)
        val limitMessage = ui.activity.getString(R.string.practice_too_long, MAX_FIELD_CHARS)
        ui.onNodeWithText(limitMessage).assertExists()
        ui.onNode(hasSetTextAction()).performTextReplacement(draft)
        ui.onNodeWithText(limitMessage).assertExists()
        ui.onNodeWithText(text(R.string.back)).performScrollTo().performClick()
        openPractice()
        ui.onNode(hasSetTextAction()).assertTextContains(draft)
        ui.onNodeWithText(text(R.string.clear_test_text)).performScrollTo().performClick()
        assertEmptyPractice()
        ui.onNode(hasSetTextAction()).performTextReplacement("Do not save this draft")
        ui.activityRule.scenario.recreate()
        assertEmptyPractice()
        ui.onNode(hasSetTextAction()).performTextReplacement("Discard when Test mode is disabled")
        val activity = ui.activity
        ui.runOnIdle { UserSettings.setTestMode(activity, false) }
        ui.onNode(hasSetTextAction()).assertDoesNotExist()
        ui.runOnIdle { UserSettings.setTestMode(activity, true) }
        openPractice()
        assertEmptyPractice()
    }

    @Test fun installedLibraryUsesStoredModelsAndResetsWhenChangingRoles() {
        openDashboard()
        val installed = ModelCatalog.asrModels.count(ModelRepository(ui.activity)::isInstalled)
        openLibrary()
        ui.onNodeWithText(text(R.string.role_language_detection)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.installed_filter)).performScrollTo().performClick()
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText(ui.activity.getString(R.string.model_results_count, installed))
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(text(R.string.installed_filter)).assertIsSelected()
        ui.onNodeWithText(text(R.string.role_semantic)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.all_models)).assertIsSelected()
        ui.onNodeWithText(ui.activity.getString(R.string.model_results_count, ModelCatalog.semanticModels.size))
            .assertExists()
    }

    @Test fun returningFromTheModelLibraryKeepsAdvancedSettingsExpanded() {
        openDashboard()
        ui.onNodeWithText(text(R.string.advanced_settings)).performScrollTo().performClick()
        openLibrary()
        ui.onNodeWithText(text(R.string.back)).performClick()
        ui.onNodeWithText(text(R.string.hide_advanced)).assertExists()
        ui.onNodeWithText(text(R.string.routing_title)).assertExists()
    }

    @Test fun geminiLivePresetsShowTheirOwnQuotaAndLeaveAudioSharingOff() {
        assumeTrue(UserSettings.isOnboardingDone(ui.activity))
        assumeTrue(CloudSettings(ui.activity).profile(CloudTask.TRANSCRIPTION) == null)
        openDashboard()
        ui.onNodeWithText(text(R.string.cloud_settings)).performScrollTo().performClick()
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText(text(R.string.cloud_configure)).fetchSemanticsNodes().size == 2
        }
        ui.onAllNodesWithText(text(R.string.cloud_configure))[0].performScrollTo().performClick()
        val context = ui.activity
        var current = "OpenAI"
        for ((preset, limit) in listOf("Gemini 4 Live" to 65_000, "Gemini 4 Live Translate" to 20_000)) {
            ui.onNodeWithText(context.getString(R.string.cloud_provider, current)).performScrollTo().performClick()
            ui.onNodeWithText(preset).performScrollTo().performClick()
            ui.onNodeWithText(context.getString(R.string.cloud_gemini_free_limit, limit))
                .performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(text(R.string.cloud_gemini_free_data)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(text(R.string.cloud_gemini_project_quota)).performScrollTo().assert(hasClickAction())
            ui.onNodeWithText(text(R.string.cloud_audio_consent)).performScrollTo().assertIsOff().assertIsNotEnabled()
            ui.onNodeWithText(text(R.string.cloud_ask_each_time)).performScrollTo().assertIsOn()
            current = preset
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val quotaLink = instrumentation.addMonitor(IntentFilter(Intent.ACTION_VIEW).apply {
            addDataScheme("https")
            addDataAuthority("aistudio.google.com", null)
            addDataPath("/rate-limit", android.os.PatternMatcher.PATTERN_LITERAL)
        }, null, true)
        try {
            ui.onNodeWithText(text(R.string.cloud_gemini_project_quota)).performScrollTo().performClick()
            ui.runOnIdle { assertEquals(1, quotaLink.hits) }
        } finally {
            instrumentation.removeMonitor(quotaLink)
        }
    }

    @Test fun manualModelSelectionsDictateIntoAnExternalEditor() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("manualModelsExternal") == "true")
        val acoustic = args.getString("manualModelsMicrophone") == "true"
        val afterWord = args.getString("manualModelsAfterWord") == "true"
        val webInput = args.getString("manualModelsWebInput") == "true"
        val auditOrukeet = args.getString("manualModelsOrukeetAudit") == "true"
        val tailAudit = args.getString("manualModelsTailAudit") == "true"
        val fromRouting = args.getString("manualModelsFromRouting") == "true"
        val replaceEnglishRoute = args.getString("manualModelsReplaceRoute") == "true"
        val releaseSmoke = args.getString("manualModelsReleaseSmoke") == "true"
        require(!auditOrukeet || acoustic)
        require(!tailAudit || auditOrukeet)
        require(!fromRouting || !auditOrukeet)
        require(!replaceEnglishRoute || webInput && !fromRouting && !auditOrukeet)
        require(!webInput || !afterWord) { "The WebView fixture inserts between two words" }
        val rounds = args.getString("manualModelsAuditRounds", "1").toInt()
        require(rounds in 1..3 && (rounds == 1 || auditOrukeet))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val owner = instrumentation.context.packageName
        check(owner != context.packageName)
        if (releaseSmoke) {
            require(acoustic && !auditOrukeet)
            check(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) {
                "The release smoke test requires a non-debuggable app"
            }
        }
        check(UserSettings.isOnboardingDone(context) && UserSettings.accessibilityDisclosureAccepted(context))
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val cloud = CloudSettings(context)
        check(CloudTask.entries.none { cloud.active(it) != null }) { "Turn off cloud dictation for the local model switch test" }
        if (acoustic) requireAudibleMicrophoneFixture()
        val repository = ModelRepository(context)
        val models = listOf(ModelCatalog.ORUKEET_MODEL_ID, "zipformer-en-streaming").map {
            checkNotNull(ModelCatalog.byId(it)).also { model -> check(repository.isInstalled(model)) { "Install ${model.name}" } }
        }
        val czech = ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)?.takeIf { replaceEnglishRoute }
        if (czech != null) check(repository.isInstalled(czech)) { "Install ${czech.name}" }
        val audio = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czechAudio = czech?.let { pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256) }
        val auditTails = if (tailAudit) {
            val rate = AudioCapture.SAMPLE_RATE
            val noise = kotlin.random.Random(42)
            listOf(
                "quiet" to FloatArray(12 * rate),
                "noise" to (FloatArray(4 * rate) + FloatArray(8 * rate) { (noise.nextFloat() * 2f - 1f) * 0.045f }),
            )
        } else emptyList()
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = prefs.getString(key, null)
        val editor = Intent().setClassName(owner, ExternalEditorActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply {
                if (webInput) putExtra(ExternalEditorActivity.WEB_EDITOR_KIND, "input")
                else putExtra(ExternalEditorActivity.APPEND_TO_WORD, afterWord)
            }
        val closeEditor = Intent(editor).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(ExternalEditorActivity.CLOSE_FIXTURE, true)
        val backgroundEditor = Intent(editor).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(ExternalEditorActivity.BACKGROUND_FIXTURE, true)
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID.takeIf { fromRouting || replaceEnglishRoute }
        val routed = detector?.let {
            check(repository.isInstalled(checkNotNull(ModelCatalog.byId(it)))) { "Install VoxLingua" }
            val orukeet = models.first().id
            SpeakConfig(activeModelId = orukeet, enabled = true, routingEnabled = true, detectorModelId = it,
                routes = mapOf("cs" to (czech?.id ?: orukeet), "en" to orukeet), routingAutomaticFallback = fromRouting,
                livePreview = !replaceEnglishRoute)
        }
        var webOpened = false
        try {
            SpeakSettings.save(context, routed ?: SpeakConfig(activeModelId = models.last().id, language = "en", enabled = true))
            ui.activityRule.scenario.recreate()
            openDashboard()
            if (routed == null) openLibrary()
            else if (fromRouting) ui.onNodeWithText(text(R.string.change_default_speech_model)).performScrollTo().performClick()
            val mismatches = mutableListOf<Throwable>()
            val selections = when {
                replaceEnglishRoute -> models + checkNotNull(czech)
                fromRouting -> models.reversed()
                else -> List(rounds * models.size + 1) { models[it % models.size] }
            }
            for ((take, model) in selections.withIndex()) {
                val tail = if (tailAudit) auditTails[take / models.size % auditTails.size] else null
                val restoreRoutes = fromRouting && take > 0
                if (replaceEnglishRoute) {
                    val originalRoute = checkNotNull(routed)
                    val replaced = originalRoute.copy(routes = originalRoute.routes + ("en" to models.last().id))
                    if (take == 1) {
                        expandAdvanced()
                        val routingSwitch = ui.onNodeWithText(text(R.string.enable_routing))
                        routingSwitch.performScrollTo().assertIsOn().performClick()
                        waitForSavedConfig(originalRoute.copy(routingEnabled = false))
                        addLanguageRoute(model, "en")
                        waitForSavedConfig(replaced.copy(routingEnabled = false))
                        routingSwitch.performScrollTo().assertIsOff().performClick()
                    }
                    waitForSavedConfig(if (take == 0) originalRoute else replaced)
                } else if (routed != null) {
                    val direct = routed.copy(activeModelId = models.last().id, language = "en", routingEnabled = false,
                        routingFallbackModelId = models.first().id)
                    if (restoreRoutes) {
                        backFromLibrary()
                        expandAdvanced()
                        ui.onNodeWithText(text(R.string.enable_routing)).performScrollTo().performClick()
                    } else selectInstalledModel(model, R.string.use_model_directly)
                    waitForSavedConfig(direct.copy(routingEnabled = restoreRoutes))
                } else {
                    selectInstalledModel(model)
                    ui.waitUntil(5_000) { SpeakSettings.load(context).activeModelId == model.id }
                    val selected = SpeakSettings.load(context)
                    check(selected.enabled && !selected.routingEnabled && !selected.semanticEnabled)
                }
                context.startActivity(Intent(editor).addFlags(
                    if (webOpened) Intent.FLAG_ACTIVITY_REORDER_TO_FRONT else Intent.FLAG_ACTIVITY_CLEAR_TASK,
                ))
                webOpened = webInput
                val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
                val info = automation.serviceInfo
                val flags = info.flags
                try {
                    info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                        AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                    automation.serviceInfo = info
                    Log.i("SeliaSpeakQA", "manual_external stage=waiting_for_service take=${take + 1} model=${model.id}")
                    runBlocking(Dispatchers.Default) {
                        if (webInput) {
                            if (take > 0) {
                                automation.awaitWebFixtureNode(owner, webFixtureCheckResult(take))
                            }
                            automation.tap(automation.awaitWebFixtureNode(owner, "the editable field") { it.isEditable && !it.isPassword })
                            val focused = automation.awaitWebFixtureNode(owner, "the focused editable field") {
                                it.isEditable && !it.isPassword && it.isFocused
                            }
                            check(focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 7)
                            })) { "The WebView could not place the caret between the fixture words" }
                        }
                        val czechTake = model == czech
                        exerciseExternalModel(automation, context, owner, model, if (czechTake) checkNotNull(czechAudio) else audio,
                            acoustic, afterWord, auditOrukeet && model.id == ModelCatalog.ORUKEET_MODEL_ID,
                            detector.takeIf { restoreRoutes || replaceEnglishRoute }, webInput, tail,
                            expectedRouteLanguage = (if (czechTake) "cs" else "en").takeIf { replaceEnglishRoute },
                            referenceText = if (czechTake) CZECH_REFERENCE else ENGLISH_REFERENCE,
                            releaseSmoke = releaseSmoke)
                        if (webInput) {
                            automation.tap(automation.awaitWebFixtureNode(owner, "Check fixture"))
                            automation.awaitWebFixtureNode(owner, webFixtureCheckResult(take + 1))
                            Log.i("SeliaSpeakQA", "manual_web reuse=${take > 0} model=${model.id} dom_restored=true")
                        }
                    }
                } catch (failure: ComparisonFailure) {
                    if (!auditOrukeet || rounds == 1) throw failure
                    mismatches += failure
                    Log.i("SeliaSpeakQA", "manual_external stage=transcript_mismatch take=${take + 1} model=${model.id}")
                } finally {
                    info.flags = flags
                    automation.serviceInfo = info
                    context.startActivity(if (webInput) backgroundEditor else closeEditor)
                    ui.waitUntil(10_000) { ui.activityRule.scenario.state == Lifecycle.State.RESUMED }
                }
            }
            MultipleFailureException.assertEmpty(mismatches)
        } finally {
            if (webOpened) context.startActivity(closeEditor)
            val writes = ui.activity.lifecycleScope.coroutineContext.job
            ui.activityRule.scenario.close()
            runBlocking { writes.join() }
            check(prefs.edit().putString(key, original).commit() && prefs.getString(key, null) == original)
        }
    }

    private fun webFixtureCheckResult(inspection: Int): String =
        if (inspection == 1) "Fixture unchanged" else "Fixture unchanged $inspection"

    @Test fun productionBuildCommitsBothLanguageOrdersIntoAnExternalEditor() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val corpus = arguments.getString("mixedEditorShortCorpus") == "true"
        assumeTrue(corpus || arguments.getString("releaseMixedEditor") == "true")
        val context = instrumentation.targetContext
        val owner = instrumentation.context.packageName
        val releaseSmoke = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0
        val acoustic = arguments.getString("routedPcmReplay") != "true"
        val auditStop = arguments.getString("mixedEditorStopAudit") == "true"
        val compareDirect = arguments.getString("mixedEditorCompareDirect") == "true"
        val compareReference = compareDirect && !corpus
        val retainTail = arguments.getString("mixedEditorRetainedTail") == "true"
        val replaceSelection = arguments.getString("mixedEditorSelection") == "true"
        val postSpeechMs = arguments.getString("mixedEditorPostSpeechMs")?.toInt()
        check(corpus || releaseSmoke || compareReference)
        check(acoustic || !releaseSmoke)
        require(!auditStop || acoustic)
        require(!compareDirect || auditStop && !releaseSmoke)
        require(!retainTail || corpus && !acoustic)
        require(!replaceSelection || corpus && !compareDirect)
        require(postSpeechMs == null || corpus && postSpeechMs in 1_500..4_000)
        check(owner != context.packageName)
        check(UserSettings.isOnboardingDone(context) && UserSettings.accessibilityDisclosureAccepted(context))
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val cloud = CloudSettings(context)
        check(CloudTask.entries.none { cloud.active(it) != null }) { "Turn off cloud dictation for the bilingual test" }
        if (acoustic) requireAudibleMicrophoneFixture()

        val config = SpeakConfig(
            activeModelId = "zipformer-en-streaming", enabled = true, livePreview = true,
            routingEnabled = true, detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
            routes = mapOf("en" to "zipformer-en-streaming", "cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID),
            routingFallbackModelId = ModelCatalog.ORUKEET_MODEL_ID, routingFallbackOnLanguageChange = true,
        )
        val repository = ModelRepository(context)
        val fallback = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        for (id in config.routes.values + listOfNotNull(config.detectorModelId, config.routingFallbackModelId)) {
            check(repository.isInstalled(checkNotNull(ModelCatalog.byId(id)))) { "Install $id before the bilingual test" }
        }
        val parakeetComparison = if (compareReference) {
            checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID)).also {
                check(repository.isInstalled(it)) { "Install ${it.id} before comparing the reference recordings" }
            }
        } else null
        val rate = AudioCapture.SAMPLE_RATE
        val pairs = if (corpus) {
            loadPinnedShortBilingualPairs(File(context.filesDir, "short-full-routing"))
        } else {
            val trim = SpeechGate(paddingMs = 20)
            val english = trim.trim(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256), rate)
            val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
            val czech = trim.trim(FloatArray(rate * 88 / 10) { source[it] * CZECH_LOOPBACK_GAIN }, rate)
            listOf(
                BenchmarkCase("en", "parakeet-en.wav", ENGLISH_REFERENCE.wordsOnly().split(' '), english) to
                    BenchmarkCase("cs", "parakeet-cs.wav", CZECH_REFERENCE.wordsOnly().split(' '), czech),
            )
        }
        val selectedPairs = arguments.getString("mixedEditorCorpusPair")?.let { row ->
            require(corpus)
            val czechControls = pairs.last().second to pairs[1].second
            listOf(pairs[row.toInt() - 1], czechControls)
        } ?: if (compareReference) List(3) { pairs.single() } else pairs
        val gap = FloatArray(rate)
        val endingSilence = FloatArray(rate * (postSpeechMs ?: 1_500) / 1_000)
        val editor = Intent().setClassName(owner, ExternalEditorActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = prefs.getString(key, null)
        val failures = mutableListOf<Throwable>()
        try {
            SpeakSettings.save(context, config)
            val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            val info = automation.serviceInfo
            val flags = info.flags
            try {
                info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                    AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                automation.serviceInfo = info
                context.startActivity(editor)
                Log.i("SeliaSpeakQA", "manual_external stage=waiting_for_service")
                runBlocking(Dispatchers.Default) {
                    data class Recorded(val first: BenchmarkCase, val last: BenchmarkCase, val capture: EditorAudioAudit)
                    val recordings = mutableListOf<Recorded>()
                    for ((english, czech) in selectedPairs) {
                        for ((first, last) in listOf(english to czech, czech to english)) {
                            check(SpeakSettings.load(context) == config)
                            val case = "${first.name}+${last.name}"
                            val reference = (first.reference + last.reference).joinToString(" ")
                            Log.i("SeliaSpeakQA", "release_mixed order=${first.language}_${last.language} " +
                                "case=$case ref_words=${first.reference.size + last.reference.size} reference=$reference")
                            val recordForDirect: ((EditorAudioAudit) -> Unit)? = if (compareDirect) {
                                { recordings += Recorded(first, last, it) }
                            } else null
                            try {
                                exerciseExternalModel(
                                    automation, context, owner, fallback, first.samples + gap + last.samples + endingSilence,
                                    acoustic = acoustic, afterWord = false, auditOrukeet = false, detector = config.detectorModelId,
                                    webInput = false, tail = null, referenceText = reference, releaseSmoke = releaseSmoke,
                                    wordEditLimit = 2, auditStop = auditStop, retainTail = retainTail,
                                    replaceSelection = replaceSelection,
                                    onAcousticCapture = recordForDirect,
                                )
                            } catch (failure: AssertionError) {
                                failures += AssertionError("Bilingual dictation $case", failure)
                                val field = automation.windows.focusedTestEditor(owner)
                                if (field?.text?.toString() != "Before After" ||
                                    field.textSelectionStart != 7 || field.textSelectionEnd != 7) {
                                    context.startActivity(editor)
                                }
                            }
                        }
                    }
                    if (compareDirect) {
                        assertEquals("Available microphone captures", selectedPairs.size * 2, recordings.size)
                        val recognition = DictationRecognition(context)
                        DictationModelFiles({ repository.acquireVerified(it, invalidateOnMismatch = false) }).use { files ->
                            for ((first, last, capture) in recordings) {
                                val case = "${first.name}+${last.name}"
                                val reference = (first.reference + last.reference).joinToString(" ")
                                val speech = capture.speech
                                val routedSpeech = capture.orukeetBounds?.takeIf { it != speech.bounds }
                                    ?.let { speech.copy(bounds = it) }
                                for ((mode, input) in listOfNotNull("direct" to speech, routedSpeech?.let { "routed_span" to it })) {
                                    val result = recognition.recognizeBatch(
                                        RecognitionChoice(fallback, null), { files.verify(it) },
                                    ) { input }
                                    val words = checkNotNull(result.result).text.wordsOnly()
                                    val edits = wordEdits(reference.wordsOnly(), words)
                                    Log.i("SeliaSpeakQA", "mixed_${mode}_result case=$case model=${result.choice.model.id} " +
                                        "samples=${input.samples.size} span=${input.bounds.audio} " +
                                        "edits=$edits text=$words")
                                }
                                if (first.language != last.language && capture.orukeetBounds != null) {
                                    compareOrukeetClauses(context, recognition, files, fallback, first, last, gap, capture,
                                        parakeetComparison)
                                }
                            }
                        }
                    }
                }
            } finally {
                info.flags = flags
                automation.serviceInfo = info
                context.startActivity(Intent(editor).putExtra(ExternalEditorActivity.CLOSE_FIXTURE, true))
                ui.waitUntil(10_000) { ui.activityRule.scenario.state == Lifecycle.State.RESUMED }
            }
            MultipleFailureException.assertEmpty(failures)
        } finally {
            val writes = ui.activity.lifecycleScope.coroutineContext.job
            ui.activityRule.scenario.close()
            runBlocking { writes.join() }
            check(prefs.edit().putString(key, original).commit() && prefs.getString(key, null) == original)
        }
    }

    private data class EditorAudioAudit(
        val speech: CapturedSpeech,
        val orukeetBounds: SpeechGate.Bounds?,
        val clauses: List<Pair<IntRange, Boolean>>,
        val committedWords: String?,
    )

    private suspend fun compareOrukeetClauses(
        context: Context, recognition: DictationRecognition, files: DictationModelFiles, orukeet: ModelSpec,
        first: BenchmarkCase, last: BenchmarkCase, gap: FloatArray, capture: EditorAudioAudit,
        parakeetComparison: ModelSpec?,
    ) = recognition.nativeWork.withLock {
        val samples = capture.speech.samples
        val span = orukeetDecodeSpan(capture.speech.copy(bounds = checkNotNull(capture.orukeetBounds)))
        val case = "${first.name}+${last.name}"
        val rate = AudioCapture.SAMPLE_RATE
        val seam = alignedAcousticFixtureCut(first.samples + gap + last.samples, first.samples.size + gap.size, samples)
        val searchStart = maxOf(span.first + 2 * rate, seam?.minus(gap.size + rate / 4) ?: span.first)
        val searchEnd = minOf(span.last + 1 - 2 * rate, seam?.plus(rate / 4) ?: span.last + 1)
        val pause = SpeechGate().languagePauseMidpoint(samples, rate, searchStart until searchEnd) {}
        val split = if (parakeetComparison != null) {
            capture.clauses.takeIf { clauses ->
                clauses.size == 2 && clauses.none { it.second } && clauses[0].first.first == span.first &&
                    clauses[1].first.last == span.last && clauses[0].first.last + 1 == clauses[1].first.first
            }?.last()?.first?.first?.takeIf { it in searchStart until searchEnd }
        } else pause ?: seam?.minus(gap.size / 2)?.takeIf { it in searchStart until searchEnd }
        Log.i("SeliaSpeakQA", "mixed_native_clauses case=$case span=$span clauses=${capture.clauses} " +
            "aligned_ending=$seam energy_pause=$pause cut=$split")
        if (split == null) return@withLock

        val sides = listOf(span.first until split, split..span.last)
        val detectorModel = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        files.verify(detectorModel)
        val labels = SpeechLanguageDetector(context, detectorModel).use { detector ->
            listOf(detector.detect(samples.copyOfRange(maxOf(span.first, split - 3 * rate), split)),
                detector.detect(samples.copyOfRange(split, minOf(span.last + 1, split + 3 * rate))))
        }
        files.verify(orukeet)
        recognition.openSpeechModel(RecognitionChoice(orukeet, null)).use { engine ->
            val replay = engine.transcribe(samples, splitOrukeetAtPauses = true, span = span).text.wordsOnly()
            Log.i("SeliaSpeakQA", "mixed_clause_replay case=$case labels=$labels matches_editor=${replay == capture.committedWords}")
            for ((clip, side) in listOf(first, last).zip(sides)) {
                val words = engine.transcribe(samples, splitOrukeetAtPauses = false, span = side).text.wordsOnly()
                Log.i("SeliaSpeakQA", "mixed_clause_side case=$case expected=${clip.language} model=${orukeet.id} " +
                    "span=$side edits=${wordEdits(clip.reference.joinToString(" "), words)} text=$words")
            }
        }
        val czech = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val index = if (first.language == "cs") 0 else 1
        val side = sides[index]
        val clip = listOf(first, last)[index]
        for (model in listOfNotNull(czech, parakeetComparison)) {
            files.verify(model)
            recognition.openSpeechModel(RecognitionChoice(model, "cs".takeIf { model.manualLanguage })).use { engine ->
                val words = engine.transcribe(samples, splitOrukeetAtPauses = false, span = side).text.wordsOnly()
                Log.i("SeliaSpeakQA", "mixed_clause_side case=$case expected=cs model=${model.id} " +
                    "span=$side edits=${wordEdits(clip.reference.joinToString(" "), words)} text=$words")
            }
        }
    }

    private suspend fun exerciseExternalModel(
        automation: UiAutomation, context: Context, owner: String, model: ModelSpec, audio: FloatArray,
        acoustic: Boolean, afterWord: Boolean, auditOrukeet: Boolean, detector: String?, webInput: Boolean,
        tail: Pair<String, FloatArray>?, expectedRouteLanguage: String? = null, referenceText: String = ENGLISH_REFERENCE,
        releaseSmoke: Boolean = false, wordEditLimit: Int = 0, auditStop: Boolean = false, retainTail: Boolean = false,
        replaceSelection: Boolean = false,
        onAcousticCapture: ((EditorAudioAudit) -> Unit)? = null,
    ) {
        val start = context.getString(R.string.dictation_start)
        val undo = context.getString(R.string.undo_last_insertion)
        val original = if (afterWord) "Before" else "Before After"
        val suffix = if (afterWord || replaceSelection) "" else " After"
        val caret = if (afterWord) original.length else original.indexOf("After")
        val selectionEnd = if (replaceSelection) original.length else caret
        fun restored(field: AccessibilityNodeInfo) = field.text.toString() == original &&
            field.textSelectionStart == caret && field.textSelectionEnd == selectionEnd
        val editorId = if (webInput) null else "android:id/custom"
        if (replaceSelection) {
            automation.awaitControl(start, 120_000L, editorOwner = owner, editorId = editorId,
                editorMatches = { it.text.toString() == original })
            val editor = checkNotNull(automation.windows.focusedTestEditor(owner, editorId))
            check(editor.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, selectionEnd)
            })) { "Could not select the fixture suffix" }
        }
        val ready = automation.awaitControl(start, 120_000L, editorOwner = owner, editorId = editorId, editorMatches = ::restored)
        val verified = ConcurrentLinkedQueue<String>()
        val observe: (ModelSpec, Boolean) -> Unit = { spec, _ ->
            if (spec.role == ModelRole.ASR || spec.role == ModelRole.LANGUAGE_DETECTOR) verified.add(spec.id)
        }
        val pcm = publicFixturePcm16(audio).let { if (retainTail) withRetainedTestTail(it) else it }
        val finished = CompletableDeferred<Unit>()
        var offset = 0
        val supply: (ShortArray) -> Unit = { chunk ->
            val count = minOf(chunk.size, pcm.size - offset)
            pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
            chunk.fill(0, fromIndex = count)
            offset += count
            if (offset == pcm.size) finished.complete(Unit)
        }
        val acousticChunks = if (auditStop && !releaseSmoke) ConcurrentLinkedQueue<ShortArray>() else null
        val sampleCallback: ((ShortArray) -> Unit)? = if (!acoustic) supply else acousticChunks?.let { chunks ->
            { chunk -> chunks.add(chunk) }
        }
        val captured = if (!releaseSmoke && (auditStop || auditOrukeet || expectedRouteLanguage != null)) {
            CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
        } else null
        val stopClauses = if (onAcousticCapture != null) ConcurrentLinkedQueue<Pair<IntRange, Boolean>>() else null
        var committedWords: String? = null
        if (captured != null) check(DictationRecognition.observeBatchAudioForTest == null)
        if (stopClauses != null) check(LocalRecognizer.observeOrukeetClauseForTest == null)
        if (!releaseSmoke) {
            check(ModelRepository.observeVerificationForTest == null)
            ModelRepository.observeVerificationForTest = observe
        }
        try {
            if (captured != null) {
                DictationRecognition.observeBatchAudioForTest = { choice, speech -> captured.complete(choice to speech) }
            }
            if (sampleCallback != null) check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, sampleCallback))
            automation.tap(ready)
            val stop = context.getString(R.string.dictation_finish)
            automation.awaitControl(stop, editorOwner = owner, editorId = editorId)
            if (acoustic) playPublicFixture(audio)
            else withTimeout(pcm.size * 1_000L / AudioCapture.SAMPLE_RATE + 5_000) { finished.await() }
            val preview = tail?.let { (_, samples) ->
                playPublicFixture(samples)
                checkNotNull(automation.windows.focusedTestEditor(owner, editorId)).text.toString()
                    .removePrefix("Before").removeSuffix(suffix).wordsOnly()
            }
            val stopControl = automation.awaitControl(stop, editorOwner = owner, editorId = editorId)
            val mixedPreview = if (wordEditLimit > 0) {
                val editor = checkNotNull(automation.windows.focusedTestEditor(owner, editorId))
                if (replaceSelection) {
                    check(restored(editor)) { "The text or selection changed before Stop" }
                    ""
                } else editor.text.toString().removePrefix("Before").removeSuffix(suffix).wordsOnly()
            } else null
            if (auditStop) {
                automation.setOnAccessibilityEventListener { event ->
                    if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                        event.packageName?.toString() == context.packageName &&
                        event.className?.toString() == "android.widget.Toast") {
                        Log.i("SeliaSpeakQA", "mixed_stop_toast text=${event.text.joinToString(" ")}")
                    }
                }
            }
            if (stopClauses != null) LocalRecognizer.observeOrukeetClauseForTest = { range, blank ->
                stopClauses.add(range to blank)
            }
            val stopped = SystemClock.elapsedRealtime()
            automation.tap(stopControl)
            val revert = if (mixedPreview == null) {
                automation.awaitControl(undo, editorOwner = owner, editorId = editorId)
            } else {
                val title = context.getString(R.string.dictation_route_retry_title)
                val cancel = context.getString(R.string.cancel)
                var previousControls = emptyList<String>()
                withTimeoutOrNull(30_000L) {
                    var result: AccessibilityNodeInfo?
                    do {
                        val windows = automation.windows
                        val field = windows.focusedTestEditor(owner, editorId)
                        val overlays = windows.asSequence()
                            .filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                            .mapNotNull { it.root }
                            .filter { it.packageName?.toString() == context.packageName && it.isVisibleToUser }
                            .toList()
                        val routeDialog = overlays.firstOrNull { it.findAccessibilityNodeInfosByText(title).isNotEmpty() }
                        val cancelButton = routeDialog?.findAccessibilityNodeInfosByText(cancel)?.firstOrNull {
                            it.isVisibleToUser && it.isClickable && it.text?.toString().equals(cancel, ignoreCase = true)
                        }
                        if (auditStop) {
                            val controls = overlays.map { root ->
                                if (root == routeDialog) "route_dialog cancel_id=${cancelButton?.viewIdResourceName} cancel_text=${cancelButton?.text}"
                                else root.contentDescription?.toString() ?: root.className.toString()
                            }
                            if (controls != previousControls) {
                                Log.i("SeliaSpeakQA", "mixed_stop_controls elapsed_ms=${SystemClock.elapsedRealtime() - stopped} controls=$controls")
                                previousControls = controls
                            }
                        }
                        if (cancelButton != null) {
                            automation.tap(cancelButton)
                            Log.i("SeliaSpeakQA", "mixed_editor_unmatched_route cancelled=true")
                            return@withTimeoutOrNull null
                        }
                        // The Start control can appear before the Undo window and editor update are visible.
                        result = overlays.firstOrNull { it.isClickable && it.contentDescription?.toString() == undo }
                            ?.takeIf { field != null }
                        if (result == null) delay(100)
                    } while (result == null)
                    result
                }
            }
            val stopToEditorMs = SystemClock.elapsedRealtime() - stopped
            if (revert == null) {
                try {
                    automation.awaitControl(start, timeoutMs = 5_000L, without = undo, editorOwner = owner, editorId = editorId,
                        editorMatches = ::restored)
                } catch (failure: IllegalStateException) {
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    val remaining = automation.windows.focusedTestEditor(owner, editorId)
                    Log.i("SeliaSpeakQA", "release_mixed_result outcome=unsettled verified=${verified.toSet()} " +
                        "preview=$mixedPreview editor=${remaining?.text} " +
                        "caret=${remaining?.textSelectionStart}..${remaining?.textSelectionEnd}")
                    throw AssertionError("Bilingual dictation did not return to an undoable insertion or a ready editor", failure)
                }
                Log.i("SeliaSpeakQA", "release_mixed_result outcome=no_commit stop_to_editor_ms=$stopToEditorMs " +
                    "editor_restored=true verified=${verified.toSet()} preview=$mixedPreview")
                throw AssertionError("Bilingual dictation produced no committed text")
            }
            val field = checkNotNull(automation.windows.focusedTestEditor(owner, editorId))
            val actual = field.text.toString()
            val selectionStart = field.textSelectionStart
            val committedSelectionEnd = field.textSelectionEnd
            val words = actual.removePrefix("Before ").removeSuffix(suffix).wordsOnly()
            committedWords = words
            val reference = referenceText.wordsOnly()
            automation.tap(revert)
            try {
                automation.awaitControl(start, editorOwner = owner, editorId = editorId, editorMatches = ::restored)
            } catch (failure: IllegalStateException) {
                if (mixedPreview == null || failure is kotlinx.coroutines.CancellationException) throw failure
                val afterUndo = automation.windows.focusedTestEditor(owner, editorId)
                Log.i("SeliaSpeakQA", "release_mixed_result edits=${wordEdits(reference, words)} " +
                    "stop_to_editor_ms=$stopToEditorMs undo=false verified=${verified.toSet()} " +
                    "preview=$mixedPreview text=$words")
                Log.i("SeliaSpeakQA", "mixed_editor_undo text=${afterUndo?.text} " +
                    "caret=${afterUndo?.textSelectionStart}..${afterUndo?.textSelectionEnd}")
                throw AssertionError("Undo did not restore the bilingual fixture", failure)
            }
            assertTrue("${model.name} must separate the preceding word from dictation: '$actual'", actual.startsWith("Before "))
            assertTrue("${model.name} must preserve the text after the caret: '$actual'", actual.endsWith(suffix))
            assertEquals(actual.length - suffix.length, selectionStart)
            assertEquals(selectionStart, committedSelectionEnd)
            if (!releaseSmoke && wordEditLimit == 0) {
                val expectedFiles = setOfNotNull(model.id, detector)
                if (expectedRouteLanguage == null) {
                    assertEquals("Verified speech and detector files during this recording", expectedFiles, verified.toSet())
                } else {
                    assertTrue("Verify the final routed model and detector files", verified.containsAll(expectedFiles))
                }
            }
            if (tail != null && preview != null) {
                Log.i("SeliaSpeakQA", "manual_tail model=${model.id} tail=${tail.first} " +
                    "preview_edits=${wordEdits(reference, preview)} final_edits=${wordEdits(reference, words)} " +
                    "preview_matches_final=${preview == words} undo=true")
            }
            if (captured != null && (auditOrukeet || expectedRouteLanguage != null)) {
                val (choice, speech) = withTimeout(1_000) { captured.await() }
                assertEquals(model, choice.model)
                if (expectedRouteLanguage != null) assertEquals(expectedRouteLanguage, choice.language)
                if (auditOrukeet) auditManualOrukeet(context, choice, speech, words)
            }
            if (mixedPreview == null) {
                assertEquals(reference, words)
            } else {
                val edits = wordEdits(reference, words)
                Log.i("SeliaSpeakQA", "release_mixed_result edits=$edits stop_to_editor_ms=$stopToEditorMs " +
                    "undo=true verified=${verified.toSet()} preview=$mixedPreview text=$words")
                assertTrue("Expected at most $wordEditLimit word edits, got $edits", edits <= wordEditLimit)
            }
            if (preview != null) assertEquals(reference, preview)
            Log.i("SeliaSpeakQA", "manual_external model=${model.id} detector=$detector acoustic=$acoustic " +
                "after_word=$afterWord words=${words.split(' ').size} undo=true release_smoke=$releaseSmoke")
        } finally {
            if (auditStop) automation.setOnAccessibilityEventListener(null)
            if (sampleCallback != null) VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(sampleCallback, null)
            if (captured != null) DictationRecognition.observeBatchAudioForTest = null
            if (stopClauses != null) LocalRecognizer.observeOrukeetClauseForTest = null
            if (!releaseSmoke) ModelRepository.observeVerificationForTest = null
            if (acousticChunks != null) {
                val chunks = acousticChunks.toList()
                val samples = FloatArray(chunks.sumOf { it.size })
                var position = 0
                for (chunk in chunks) {
                    chunk.writeNormalizedPcm16(samples, position)
                    position += chunk.size
                }
                val gated = SpeechGate().findCapturedSpeechRange(samples)
                val batch = if (captured?.isCompleted == true) captured.await() else null
                val sameAudio = batch?.second?.samples?.contentEquals(samples)
                Log.i("SeliaSpeakQA", "mixed_stop_audio samples=${samples.size} energy_span=${gated?.audio} " +
                    "batch_model=${batch?.first?.model?.id} batch_span=${batch?.second?.bounds?.audio} batch_pcm_match=$sameAudio")
                if (onAcousticCapture != null && gated != null) {
                    val routedBounds = batch?.takeIf {
                        sameAudio == true && it.first.model.id == ModelCatalog.ORUKEET_MODEL_ID
                    }?.second?.bounds
                    onAcousticCapture(EditorAudioAudit(CapturedSpeech(samples, gated), routedBounds,
                        checkNotNull(stopClauses).toList(), committedWords))
                }
            }
        }
    }

    private suspend fun auditManualOrukeet(context: Context, choice: RecognitionChoice, speech: CapturedSpeech, words: String) {
        val span = orukeetDecodeSpan(speech)
        val reference = ENGLISH_REFERENCE.wordsOnly()
        val recoveries = mutableListOf<String>()
        DictationRecognition(context).openSpeechModel(choice).use { recognizer ->
            val replay = recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = span,
                onOrukeetRecoveryForTest = recoveries::add).text.wordsOnly()
            val primary = recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true, span = span,
                recoverOrukeetOmissions = false).text.wordsOnly()
            Log.i("SeliaSpeakQA", "manual_orukeet_audit editor_edits=${wordEdits(reference, words)} " +
                "replay_matches_editor=${replay == words} replay_edits=${wordEdits(reference, replay)} " +
                "primary_edits=${wordEdits(reference, primary)} recoveries=${recoveries.joinToString(",")} " +
                "start=${span.first} end=${span.last + 1} samples=${speech.samples.size}")
            assertEquals(words, replay)
        }
    }

    @Test fun savedModelSelectionsAndLanguageRoutesDriveNativeDictation() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("savedRoutingCheck") == "true")
        val microphoneLoopback = arguments.getString("savedRoutingMicrophone") == "true"
        val context = ui.activity.applicationContext
        check(UserSettings.isOnboardingDone(context)) { "Finish onboarding before running this replay" }
        if (microphoneLoopback) requireAudibleMicrophoneFixture()
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = preferences.getString(key, null)
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czechRoute = requireNotNull(ModelCatalog.byId(arguments.getString("savedCzechRouteModel", orukeet.id)))
        check(czechRoute.role == ModelRole.ASR && "cs" in czechRoute.languages)
        val requestedDetector = arguments.getString("savedRoutingDetector")
        val detector = requireNotNull(ModelCatalog.byId(requestedDetector ?: ModelCatalog.VOXLINGUA_MODEL_ID))
        check(detector.role == ModelRole.LANGUAGE_DETECTOR)
        val repository = ModelRepository(context)
        if (arguments.getString("savedRoutingInstallCzechModel") == "true") {
            runBlocking { repository.download(czechRoute) { _, _ -> } }
        }
        check(listOf(orukeet, zipformer, czechRoute, detector).all(repository::isInstalled)) {
            "Install Orukeet, Zipformer, ${czechRoute.name} and ${detector.name} first"
        }
        check(!ServiceConnection.connected.value) { "Disable the floating microphone before running this replay" }
        val recognition = DictationRecognition(context)
        val microphoneFailures = mutableListOf<Throwable>()
        suspend fun verify(language: String, model: ModelSpec) {
            try {
                verifyPinnedDictation(context, recognition, SpeakSettings.load(context), language, model.id, microphoneLoopback)
            } catch (failure: AssertionError) {
                if (!microphoneLoopback) throw failure
                microphoneFailures += failure
            }
        }
        try {
            val baseline = SpeakConfig(activeModelId = zipformer.id, language = "en")
            SpeakSettings.save(context, baseline)
            ui.activityRule.scenario.recreate()
            openDashboard()
            openLibrary()
            // A separate settings action can save a route while the catalog is already open.
            val withFrenchRoute = SpeakSettings.editRoutes(context, mapOf("fr" to orukeet.id))
            val directCzech = if (czechRoute.languages == setOf("cs")) czechRoute else orukeet
            selectInstalledModel(directCzech)
            val czech = withFrenchRoute.copy(activeModelId = directCzech.id,
                language = if (directCzech.manualLanguage && !directCzech.autoLanguage) "cs" else null)
            ui.waitUntil(5_000) { SpeakSettings.load(context).activeModelId == directCzech.id }
            assertEquals("Selecting a model must preserve the newer language route", czech, SpeakSettings.load(context))
            runBlocking(Dispatchers.Default) {
                verify("cs", directCzech)
            }

            selectInstalledModel(zipformer)
            waitForSavedConfig(withFrenchRoute)
            runBlocking(Dispatchers.Default) {
                verify("en", zipformer)
            }

            backFromLibrary()
            expandAdvanced()
            ui.onNodeWithText(text(R.string.choose_detector)).performScrollTo().performClick()
            selectInstalledModel(detector)
            val withDetector = withFrenchRoute.copy(detectorModelId = detector.id)
            waitForSavedConfig(withDetector)
            backFromLibrary()

            addLanguageRoute(orukeet, "de")
            val germanRoute = withDetector.copy(routes = withDetector.routes + ("de" to orukeet.id))
            waitForSavedConfig(germanRoute)
            val beforePreset = if (requestedDetector == null) germanRoute.copy(detectorModelId = null) else germanRoute
            if (requestedDetector == null) {
                SpeakSettings.save(context, beforePreset)
                ui.activityRule.scenario.recreate()
                expandAdvanced()
            }
            fun confirmPresetPreview(czech: ModelSpec) {
                val help = ui.activity.getString(R.string.czech_english_routes_help, czech.name, zipformer.name, detector.name)
                ui.waitUntil(5_000) { ui.onAllNodesWithText(help).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(help).performScrollTo().assertIsDisplayed()
            }
            val presetButton = ui.onNodeWithText(text(R.string.add_czech_english_routes))
            confirmPresetPreview(orukeet)
            val configured = if (czechRoute == orukeet) beforePreset else {
                // Simulate a manual assignment saved after this activity had already displayed a proposal.
                val current = SpeakSettings.editRoutes(context, additions = mapOf("cs" to czechRoute.id))
                presetButton.performScrollTo().performClick()
                confirmPresetPreview(czechRoute)
                assertEquals("Refreshing a stale proposal must preserve the newer route", current, SpeakSettings.load(context))
                current
            }
            presetButton.performScrollTo().performClick()
            val allRoutes = configured.copy(detectorModelId = detector.id,
                routes = configured.routes + mapOf("cs" to czechRoute.id, "en" to zipformer.id))
            ui.waitUntil(5_000) { SpeakSettings.load(context).routes == allRoutes.routes }
            assertEquals("Bilingual preset must save the expected detector and preserve other settings",
                allRoutes, SpeakSettings.load(context))
            fun assertRouteTiming(language: String, model: ModelSpec, timing: Int) {
                val locale = ui.activity.resources.configuration.locales[0]
                val label = Locale.forLanguageTag(language).getDisplayLanguage(locale)
                    .replaceFirstChar { it.titlecase(locale) }
                val route = ui.activity.getString(R.string.language_route, label, model.name)
                ui.onNode(hasText(route) and hasText(text(timing)))
                    .performScrollTo().assertIsDisplayed()
            }
            assertRouteTiming("cs", czechRoute,
                if (czechRoute == orukeet) R.string.route_phrases_after_detection else R.string.mode_after_stop)
            assertRouteTiming("en", zipformer, R.string.route_live_after_detection)
            val addOrukeetRoute = ui.activity.getString(R.string.add_model_route, orukeet.name)
            ui.onNodeWithText(addOrukeetRoute).assertExists()
            val beforeEnabling = if (czechRoute == orukeet) allRoutes else {
                val withItalian = SpeakSettings.editRoutes(context, additions = mapOf("it" to orukeet.id))
                ui.onNodeWithText(text(R.string.live_preview)).performScrollTo().assertIsOn().performClick()
                waitForSavedConfig(withItalian.copy(livePreview = false))
                assertRouteTiming("en", zipformer, R.string.mode_after_stop)
                SpeakSettings.editRoutes(context, additions = mapOf("es" to orukeet.id))
            }
            ui.onNodeWithText(text(R.string.enable_routing)).performScrollTo().assertIsOff().performClick()
            val routed = beforeEnabling.copy(routingEnabled = true)
            waitForSavedConfig(routed)
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText(text(R.string.routing_mode)).performScrollTo().assertExists()
            ui.onNodeWithText(text(R.string.default_speech_model)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(text(R.string.change_default_speech_model)).performScrollTo().assertIsDisplayed()
            expandAdvanced()
            ui.onNodeWithText(addOrukeetRoute).assertDoesNotExist()
            ui.onNodeWithText(text(R.string.routing_edit_help)).performScrollTo().assertIsDisplayed()
            assertRouteTiming("cs", czechRoute,
                if (routed.livePreview && czechRoute == orukeet) R.string.route_phrases_after_detection
                else R.string.mode_after_stop)
            assertRouteTiming("en", zipformer,
                if (routed.livePreview) R.string.route_live_after_detection else R.string.mode_after_stop)
            ui.onNodeWithText(text(R.string.routing_automatic_fallback)).assertDoesNotExist()
            ui.onNodeWithText(text(R.string.routing_choose_fallback_model)).performScrollTo().performClick()
            ui.onNodeWithText(orukeet.name).performClick()
            val withFallbackModel = routed.copy(routingFallbackModelId = orukeet.id)
            waitForSavedConfig(withFallbackModel)
            ui.onNodeWithText(text(R.string.routing_automatic_fallback_help)).performScrollTo().assertIsDisplayed()
            val fallback = text(R.string.routing_automatic_fallback)
            ui.onNodeWithText(fallback).performScrollTo().assertIsOff().performClick()
            val withUnmatchedFallback = withFallbackModel.copy(routingAutomaticFallback = true)
            waitForSavedConfig(withUnmatchedFallback)
            val languageChange = text(R.string.routing_fallback_on_language_change)
            ui.onNodeWithText(languageChange).performScrollTo().assertIsOff().performClick()
            val withFallback = withUnmatchedFallback.copy(routingFallbackOnLanguageChange = true)
            waitForSavedConfig(withFallback)
            ui.activityRule.scenario.recreate()
            expandAdvanced()
            ui.onNodeWithText(fallback).performScrollTo().assertIsOn()
            ui.onNodeWithText(languageChange).performScrollTo().assertIsOn()
            waitForSavedConfig(withFallback)
            runBlocking(Dispatchers.Default) {
                for ((language, model) in listOf("cs" to czechRoute, "en" to zipformer, "cs" to czechRoute)) {
                    verify(language, model)
                }
            }
            if (czechRoute != orukeet) {
                val whisper = checkNotNull(ModelCatalog.byId("whisper-base-int8"))
                check(repository.isInstalled(whisper)) { "Install Whisper Base to test its language picker" }
                SpeakSettings.save(context, withFallback.copy(activeModelId = whisper.id, language = "en", routingEnabled = false))
                ui.activityRule.scenario.recreate()
                expandAdvanced()
                val locale = ui.activity.resources.configuration.locales[0]
                val english = Locale.ENGLISH.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
                ui.onNode(hasText(english) and hasClickAction()).performScrollTo().performClick()
                ui.onNodeWithText(text(R.string.choose_language)).assertIsDisplayed()

                val newer = SpeakSettings.selectCatalogModel(context, orukeet)
                ui.onNodeWithText(text(R.string.automatic_language)).performClick()
                ui.waitUntil(5_000) { ui.onAllNodesWithText(orukeet.name).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(text(R.string.settings_changed)).assertExists()
                assertEquals("An open language picker must leave the newly selected model and routes intact",
                    newer, SpeakSettings.load(context))
            }
            MultipleFailureException.assertEmpty(microphoneFailures)
        } finally {
            // Drain pending UI saves before restoring the exact value, including a missing key.
            val writes = ui.activity.lifecycleScope.coroutineContext.job
            ui.activityRule.scenario.close()
            runBlocking { writes.join() }
            check(preferences.edit().putString(key, original).commit()) { "Could not restore dictation settings" }
            check(preferences.getString(key, null) == original) { "Dictation settings were not restored" }
        }
    }

    @Test fun bilingualPresetKeepsTheSelectedFastConformerForCzech() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fastConformerPresetCheck") == "true")
        val context = ui.activity.applicationContext
        check(UserSettings.isOnboardingDone(context))
        check(!ServiceConnection.connected.value) { "Disable the floating microphone before running this check" }
        val microphoneLoopback = arguments.getString("savedRoutingMicrophone") == "true"
        if (microphoneLoopback) requireAudibleMicrophoneFixture()
        val repository = ModelRepository(context)
        val czech = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val english = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val parakeet = checkNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V3_MODEL_ID))
        val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
        val orukeet = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        check(listOf(czech, english, parakeet, detector).all(repository::isInstalled))
        check(!repository.isInstalled(orukeet)) { "This check requires Orukeet to be unavailable" }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = preferences.getString(key, null)
        try {
            val initial = SpeakConfig(activeModelId = english.id, language = "en", routes = mapOf("fr" to parakeet.id))
            SpeakSettings.save(context, initial)
            ui.activityRule.scenario.recreate()
            openDashboard()
            expandAdvanced()
            fun assertProposal(model: ModelSpec) {
                val help = ui.activity.getString(R.string.czech_english_routes_help, model.name, english.name, detector.name)
                ui.waitUntil(5_000) { ui.onAllNodesWithText(help).fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithText(help).performScrollTo().assertIsDisplayed()
            }
            assertProposal(parakeet)
            openLibrary()
            selectInstalledModel(czech)
            val selected = initial.copy(activeModelId = czech.id, language = "cs")
            waitForSavedConfig(selected)
            backFromLibrary()
            expandAdvanced()
            assertProposal(czech)
            ui.onNodeWithText(text(R.string.add_czech_english_routes)).performScrollTo().performClick()
            val configured = selected.copy(detectorModelId = detector.id,
                routes = selected.routes + mapOf("cs" to czech.id, "en" to english.id))
            waitForSavedConfig(configured)
            ui.onNodeWithText(text(R.string.enable_routing)).performScrollTo().assertIsOff().performClick()
            waitForSavedConfig(configured.copy(routingEnabled = true))
            val saved = SpeakSettings.load(context)
            Log.i("SeliaSpeakQA", "preset_routes cs=${saved.routes["cs"]} en=${saved.routes["en"]} fr=${saved.routes["fr"]}")
            val recognition = DictationRecognition(context)
            runBlocking(Dispatchers.Default) {
                verifyPinnedDictation(context, recognition, saved, "cs", czech.id, microphoneLoopback)
                verifyPinnedDictation(context, recognition, saved, "en", english.id, microphoneLoopback)
            }
        } finally {
            val writes = ui.activity.lifecycleScope.coroutineContext.job
            ui.activityRule.scenario.close()
            runBlocking { writes.join() }
            check(preferences.edit().putString(key, original).commit() && preferences.getString(key, null) == original)
        }
    }

    @Test fun routedLiveModelBrowserIncludesOrukeetPhrasePreviews() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("routedLiveBrowser") == "true")
        val context = ui.activity.applicationContext
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = preferences.getString(key, null)
        val batch = "parakeet-tdt-v3-int8"
        val routed = SpeakConfig(activeModelId = batch, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to batch))
        try {
            SpeakSettings.save(context, routed)
            ui.activityRule.scenario.recreate()
            openDashboard()
            ui.onNodeWithText(text(R.string.browse_live_models)).performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.streaming_filter)).assertIsSelected()
            val search = ui.onNode(hasSetTextAction())
            search.performTextReplacement(batch)
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(text(R.string.no_matching_models)).fetchSemanticsNodes().isNotEmpty()
            }
            val orukeet = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
            search.performTextReplacement(orukeet.id)
            ui.waitUntil(5_000) {
                ui.onAllNodesWithText(ui.activity.getString(R.string.model_results_count, 1)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNode(hasScrollToIndexAction()).performScrollToKey(orukeet.id)
            ui.onNodeWithText(orukeet.name).assertIsDisplayed()
        } finally {
            synchronized(ModelRepository.mutationLock) {
                if (SpeakSettings.load(context) == routed) check(preferences.edit().putString(key, original).commit())
            }
        }
    }

    @Test fun describesOrukeetTimingWhenTheStreamingRouteIsUnavailable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("unavailableStreamingRoute") == "true")
        val context = ui.activity.applicationContext
        check(UserSettings.isOnboardingDone(context)) { "Finish onboarding before running this check" }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val original = preferences.getString(SpeakSettings.CONFIGURATION_KEY, null)
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val czech = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val config = SpeakConfig(activeModelId = czech.id, enabled = true, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to czech.id, "en" to english.id))
        var applied: String? = null
        try {
            synchronized(ModelRepository.mutationLock) {
                check(preferences.getString(SpeakSettings.CONFIGURATION_KEY, null) == original)
                SpeakSettings.save(context, config)
                applied = checkNotNull(preferences.getString(SpeakSettings.CONFIGURATION_KEY, null))
            }
            ui.activityRule.scenario.recreate()
            ui.waitUntil(8_000) { ui.onAllNodesWithText(text(R.string.mode_routing_live)).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(text(R.string.mode_routing_live)).performScrollTo().assertIsDisplayed()
            temporarilyHideModelReadiness(context, english).use {
                ui.activityRule.scenario.recreate()
                expandAdvanced()
                val locale = ui.activity.resources.configuration.locales[0]
                val czechName = Locale.forLanguageTag("cs").getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
                val route = ui.activity.getString(R.string.language_route, czechName, czech.name)
                val czechTiming = hasText(route) and hasText(text(R.string.route_phrases_after_detection))
                ui.waitUntil(8_000) { ui.onAllNodes(czechTiming).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(czechTiming).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText(text(R.string.mode_routing_live)).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText(text(R.string.route_model_missing)).performScrollTo().assertIsDisplayed()
                assertEquals(config, SpeakSettings.load(context))
            }
        } finally {
            synchronized(ModelRepository.mutationLock) {
                if (applied != null && preferences.getString(SpeakSettings.CONFIGURATION_KEY, null) == applied) {
                    check(preferences.edit().putString(SpeakSettings.CONFIGURATION_KEY, original).commit())
                }
            }
        }
    }

    @Test fun resumesRoutingWithTheUnusedDefaultUnavailable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("unavailableRoutedDefault") == "true")
        checkRoutedDashboardWithMissingDefault(implicitFallback = false)
    }

    @Test fun activeRoutingShowsReadyWhenTheImplicitFallbackIsUnavailable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("missingImplicitFallback") == "true")
        checkRoutedDashboardWithMissingDefault(implicitFallback = true)
    }

    private fun checkRoutedDashboardWithMissingDefault(implicitFallback: Boolean) {
        val context = ui.activity.applicationContext
        check(UserSettings.isOnboardingDone(context)) { "Finish onboarding before running this check" }
        check(UserSettings.accessibilityDisclosureAccepted(context)) { "Accept the accessibility disclosure" }
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        if (implicitFallback) Log.i("SeliaSpeakQA", "implicit_fallback_dashboard stage=waiting_for_service")
        ui.waitUntil(30_000) { ServiceConnection.connected.value }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = preferences.getString(key, null)
        val defaultId = if (implicitFallback) ModelCatalog.ORUKEET_MODEL_ID else "moonshine-tiny-en-quantized"
        val model = requireNotNull(ModelCatalog.byId(defaultId))
        val paused = SpeakConfig(activeModelId = model.id, language = "en".takeUnless { implicitFallback },
            routingEnabled = true, routingAutomaticFallback = implicitFallback,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
            routes = mapOf("cs" to "parakeet-tdt-v3-int8", "en" to "zipformer-en-streaming"))
        val enabled = paused.copy(enabled = true)
        try {
            SpeakSettings.save(context, if (implicitFallback) enabled else paused)
            temporarilyHideModelReadiness(context, model).use {
                ui.activityRule.scenario.recreate()
                val ready = ui.onNodeWithText(text(R.string.status_ready))
                if (implicitFallback) {
                    ui.waitUntil(8_000) { ready.isDisplayed() }
                    val pause = ui.onNode(hasText(text(R.string.stop_dictation)) and hasClickAction())
                    pause.performScrollTo().performClick()
                    waitForSavedConfig(paused)
                    ui.onNodeWithText(text(R.string.status_choose_model)).assertIsDisplayed()
                } else {
                    val resume = ui.onNode(hasText(text(R.string.resume_dictation)) and hasClickAction())
                    ui.waitUntil(8_000) { resume.isDisplayed() }
                    resume.performClick()
                    waitForSavedConfig(enabled)
                    ready.assertIsDisplayed()
                    ui.onNodeWithText(text(R.string.change_default_speech_model)).performScrollTo().assertIsDisplayed()
                }
            }
        } finally {
            val writes = ui.activity.lifecycleScope.coroutineContext.job
            ui.activityRule.scenario.close()
            runBlocking { writes.join() }
            synchronized(ModelRepository.mutationLock) {
                if (SpeakSettings.load(context) in setOf(paused, enabled)) {
                    check(preferences.edit().putString(key, original).commit())
                }
            }
        }
    }

    @Test fun bilingualSetupDrivesOneRecordingAndKeepsSavedRoutes() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("bilingualSetup") == "true")
        val context = ui.activity.applicationContext
        check(UserSettings.isOnboardingDone(context)) { "Finish onboarding before running this replay" }
        requireAudibleMicrophoneFixture()
        check(!ServiceConnection.connected.value) { "Disable the floating microphone before running this replay" }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = preferences.getString(key, null)
        val orukeet = ModelCatalog.ORUKEET_MODEL_ID
        val english = "zipformer-en-streaming"
        val fallback = ModelCatalog.PARAKEET_V3_MODEL_ID
        val detector = ModelCatalog.VOXLINGUA_MODEL_ID
        val repository = ModelRepository(context)
        check(listOf(orukeet, english, fallback, detector).all { repository.isInstalled(checkNotNull(ModelCatalog.byId(it))) })
        val routed = SpeakConfig(activeModelId = fallback, enabled = true, routingEnabled = true,
            detectorModelId = detector, routes = mapOf("cs" to orukeet, "en" to english), routingAutomaticFallback = true)
        val bilingual = ui.onNode(hasText(text(R.string.bilingual_recording)) and hasClickAction())
        try {
            SpeakSettings.save(context, routed)
            ui.activityRule.scenario.recreate()
            openDashboard()
            expandAdvanced()
            bilingual.performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.bilingual_recording_confirm)).assertIsDisplayed()
            ui.onNodeWithText(text(R.string.cancel)).performClick()
            waitForSavedConfig(routed)

            bilingual.performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.bilingual_recording_use_orukeet)).performClick()
            val direct = routed.copy(activeModelId = orukeet, routingEnabled = false, routingFallbackModelId = fallback)
            waitForSavedConfig(direct)
            ui.activityRule.scenario.recreate()
            waitForSavedConfig(direct)
            expandAdvanced()
            ui.onNodeWithText(text(R.string.enable_routing)).performScrollTo().assertIsOff()
            bilingual.assertDoesNotExist()

            runBlocking(Dispatchers.Default) {
                val englishAudio = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                val czechAudio = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
                val rate = AudioCapture.SAMPLE_RATE
                val playback = englishAudio + FloatArray(rate * 13 / 10) +
                    FloatArray(czechAudio.size) { czechAudio[it] * CZECH_LOOPBACK_GAIN }
                val pcm = recordPublicFixture(context, playback)
                val bounds = SpeechGate().speechRange(pcm, rate)
                val config = SpeakSettings.load(context)
                val result = DictationModelFiles(repository::acquireVerified).use { files ->
                    DictationRecognition(context).finish(config, null, false, pcm, bounds, files::verify,
                        detectLanguage = { error("Direct bilingual dictation must use Orukeet's own language selection") },
                        retireLiveCleanup = { error("This recording has no text cleanup") })
                }
                assertEquals(RecognitionChoice(checkNotNull(ModelCatalog.byId(orukeet)), null), result.choice)
                val words = checkNotNull(result.result).text.wordsOnly()
                val edits = wordEdits("$ENGLISH_REFERENCE $CZECH_REFERENCE".wordsOnly(), words)
                Log.i("SeliaSpeakQA", "bilingual_setup microphone=true model=$orukeet word_edits=$edits")
                assertTrue("The English opening must be present", words.startsWith("ask not what your country"))
                assertTrue("The Czech clause must be present", "kácení bylo" in words && words.endsWith("rozhodnutí soudu"))
                assertTrue("Combined transcript word edits: $edits", edits <= 3)
            }

            ui.onNodeWithText(text(R.string.enable_routing)).performScrollTo().performClick()
            val restored = direct.copy(routingEnabled = true)
            waitForSavedConfig(restored)
            val choice = SpeakSettings.selectRecognition(SpeakSettings.load(context), "sk", isInstalled = repository::isInstalled)
            assertEquals(RecognitionChoice(checkNotNull(ModelCatalog.byId(fallback)), null), choice)
        } finally {
            val writes = ui.activity.lifecycleScope.coroutineContext.job
            ui.activityRule.scenario.close()
            runBlocking { writes.join() }
            check(preferences.edit().putString(key, original).commit()) { "Could not restore dictation settings" }
            check(preferences.getString(key, null) == original) { "Dictation settings were not restored" }
        }
    }

    @Test fun measuredAccuracyFilterShowsModelsWithPublishedResultsAndNamesTheirActions() {
        openDashboard()
        openLibrary()
        ui.onNodeWithText(text(R.string.model_filters)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.measured_accuracy_filter)).performScrollTo().performClick()
        val measured = ModelCatalog.asrModels.filter { it.benchmarks.isNotEmpty() }
        // TalkBack announces the count when a filter changes it.
        ui.onNodeWithText(ui.activity.getString(R.string.model_results_count, measured.size))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        val model = measured.first()
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(model.id)
        val source = ui.activity.getString(R.string.action_for_subject, text(R.string.model_source), model.name)
        ui.onNodeWithContentDescription(source)
            .assert(hasClickAction())
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
    }

    @Test fun catalogFiltersCanReverseDuringExpansion() {
        openDashboard()
        openLibrary()
        val modelCount = ui.onNodeWithText(ui.activity.getString(R.string.model_results_count, ModelCatalog.asrModels.size))
        val show = ui.onNodeWithText(text(R.string.model_filters))
        val hide = ui.onNodeWithText(text(R.string.hide_model_filters))
        ui.waitUntil(5_000) { modelCount.isDisplayed() }
        val collapsed = modelCount.getUnclippedBoundsInRoot().top

        show.performClick()
        val expanded = modelCount.getUnclippedBoundsInRoot().top
        assertTrue(expanded > collapsed)
        hide.performClick()
        ui.waitForIdle()

        ui.mainClock.autoAdvance = false
        try {
            show.performClick()
            ui.mainClock.advanceTimeBy(64)
            val inProgress = modelCount.getUnclippedBoundsInRoot().top
            assertTrue(inProgress > collapsed && inProgress < expanded)
            hide.performClick()
            ui.mainClock.advanceTimeByFrame()
            ui.onNodeWithText(text(R.string.measured_accuracy_filter)).assertDoesNotExist()
            ui.mainClock.advanceTimeBy(250)
            assertEquals(collapsed, modelCount.getUnclippedBoundsInRoot().top)
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test fun orukeetShowsTheGradeAndDecodeSpeedForTheFilteredLanguage() {
        openDashboard()
        openLibrary()
        ui.onNodeWithText(text(R.string.all_languages)).performScrollTo().performClick()
        val locale = ui.activity.resources.configuration.locales[0]
        val english = Locale.ENGLISH.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
        ui.onNode(hasSetTextAction() and hasText(text(R.string.search_languages))).performTextReplacement(english)
        ui.onNode(hasText(english) and hasClickAction() and !hasSetTextAction()).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.catalog_apply_languages)).performClick()
        val model = requireNotNull(ModelCatalog.byId("orukeet-v0-1-0-int8"))
        val result = model.benchmarks.single { it.language == "en" && it.sourceUrl.contains("/datasets/google/fleurs/") }
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(model.id)
        val grade = ui.activity.getString(R.string.grade_badge, AccuracyGrade.of(result).name)
        val description = ui.activity.getString(
            R.string.grade_description, grade, text(R.string.metric_wer), result.errorRate, english,
            ui.activity.getString(R.string.grade_audio_file_dataset, result.dataset),
        )
        ui.onNodeWithContentDescription(description).assertExists()
        val speed = requireNotNull(result.decodeSpeed)
        ui.onNodeWithText(ui.activity.getString(R.string.benchmark_speed, speed.secondsPer30Seconds, speed.device))
            .assertExists()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        ui.onNodeWithText(text(R.string.model_filters)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.sort_speed)).performScrollTo().performClick().assertIsSelected()
    }

    @Test fun catalogMatchesEverySelectedLanguageAndCancelKeepsTheFilter() {
        openDashboard()
        openLibrary()
        ui.onNodeWithText(text(R.string.all_languages)).performScrollTo().performClick()
        val locale = ui.activity.resources.configuration.locales[0]
        val search = ui.onNode(hasSetTextAction() and hasText(text(R.string.search_languages)))
        fun findLanguage(code: String): SemanticsNodeInteraction {
            val name = Locale.forLanguageTag(code).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
            search.performTextReplacement(name)
            return ui.onNode(hasText(name) and hasClickAction() and !hasSetTextAction())
        }
        findLanguage("cs").assertIsDisplayed().performClick().assertIsOn()
        findLanguage("en").assertIsDisplayed().performClick().assertIsOn()
        ui.onNodeWithText(text(R.string.catalog_apply_languages)).performClick()

        val expected = ModelCatalog.asrModels.count { "en" in it.languages && "cs" in it.languages }
        val results = ui.onNodeWithText(ui.activity.getString(R.string.model_results_count, expected))
        assertTrue(expected in 1 until ModelCatalog.asrModels.size)
        results.assertExists()
        val applied = ui.onNodeWithText(ui.activity.getString(R.string.language_count, 2))
        applied.performScrollTo().performClick()
        findLanguage("en").performScrollTo().assertIsOn().performClick().assertIsOff()
        ui.onNodeWithText(text(R.string.cancel)).performClick()
        results.assertExists()
        applied.assertExists()

        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(orukeet.id)
        for (code in listOf("cs", "en")) {
            val benchmark = orukeet.benchmarks.single { it.language == code && it.sourceIsDataset }
            val language = Locale.forLanguageTag(code).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
            val grade = ui.activity.getString(R.string.grade_badge, AccuracyGrade.of(benchmark).name)
            ui.onNodeWithContentDescription(ui.activity.getString(
                R.string.grade_description, grade, text(R.string.metric_wer), benchmark.errorRate, language,
                ui.activity.getString(R.string.grade_audio_file_dataset, benchmark.dataset),
            )).assertExists()
        }
    }

    @Test fun tryingAnInstalledModelDoesNotChangeDictationSettings() {
        prepareTestMode(false)
        openDashboard()
        ui.onNode(practiceAction()).assertDoesNotExist()
        val before = SpeakSettings.load(ui.activity)
        val repository = ModelRepository(ui.activity)
        val arguments = InstrumentationRegistry.getArguments()
        val useMicrophone = arguments.getString("trialMicrophone") == "true"
        val otherModels = ModelCatalog.asrModels.filter {
            it.id != before.activeModelId && repository.isInstalled(it)
        }
        val candidate = otherModels.firstOrNull { it.id == ModelCatalog.ORUKEET_MODEL_ID }
            ?: otherModels.firstOrNull { it.id == "moonshine-tiny-en-quantized" }
            ?: otherModels.firstOrNull { it.autoLanguage }
        if (!useMicrophone) assumeNotNull(candidate)
        val model = requireNotNull(candidate) { "Install a second speech model to test it without switching" }
        openLibrary()
        openModelBenchmark(model)
        ui.onNodeWithText(ui.activity.getString(R.string.model_trial_help, MODEL_TRIAL_SECONDS)).assertExists()
        if (useMicrophone) {
            val sample = acousticTrialFixture()
            runBlocking { recordVisibleTrial(sample, pauseAfterStop = arguments.getString("trialPauseResume") == "true") }
        }
        ui.onNodeWithText(text(R.string.model_trial_close)).performClick()
        assertEquals(before, SpeakSettings.load(ui.activity))
        assertEquals(false, UserSettings.testModeEnabled(ui.activity))
    }

    @Test fun measuresVisibleOrukeetTrialAgainstSpeakerAndIdle() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("powerAcoustic") == "true")
        val context = ui.activity.applicationContext
        val original = SpeakSettings.load(context)
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        check(ModelRepository(context).isInstalled(model)) { "Install Orukeet first" }
        val sample = acousticTrialFixture()
        prepareTestMode(true)
        ui.activityRule.scenario.onActivity { it.window.prepareForPowerBenchmark() }
        openDashboard()
        openLibrary()
        openModelBenchmark(model)
        val meter = DictationPowerMeter(context, arguments.getString("powerBatteryOnly") == "true")
        runBlocking {
            meter.runPhases {
                val idle: suspend () -> Unit = {}
                val speaker: suspend () -> Unit = { playTrialFixture(sample) }
                val dictate: suspend () -> Unit = { recordVisibleTrial(sample) }
                val workloads = listOf("idle_dialog" to idle, "speaker_only" to speaker, "orukeet_visible_ui" to dictate)
                repeat(2) { round ->
                    for ((phase, work) in if (round == 0) workloads else workloads.asReversed()) {
                        meter.measure(round, phase, work)
                        if (work === dictate) {
                            ui.onNodeWithText(text(R.string.model_trial_close)).performClick()
                            openModelBenchmark(model)
                        }
                    }
                }
                ui.onNodeWithText(text(R.string.model_trial_close)).performClick()
                assertEquals(original, SpeakSettings.load(context))
            }
        }
    }

    @Test fun comparesInstalledModelsOnOneRecordingWithoutChangingDictation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("compareModelsMicrophone") == "true")
        assertTrue("Comparison requires completed onboarding", UserSettings.isOnboardingDone(ui.activity))
        requireAudibleMicrophoneFixture()
        prepareTestMode(false)
        openDashboard()
        val before = SpeakSettings.load(ui.activity)
        val primary = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val other = requireNotNull(ModelCatalog.byId("parakeet-tdt-v3-int8"))
        val repository = ModelRepository(ui.activity)
        assertTrue(listOf(primary, other).all(repository::isInstalled))
        val sample = pinnedFixture(ui.activity, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
            for (index in indices) this[index] *= 3.1622777f // +10 dB for the public Czech clip.
        }
        openLibrary()
        openModelBenchmark(primary)
        ui.onNodeWithText(text(R.string.model_trial_compare)).performScrollTo().performClick()
        ui.onNode(hasText(other.name) and hasClickAction()).performClick()
        ui.onNodeWithText(text(R.string.model_trial_comparison_title)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.model_trial_comparison_help, MODEL_TRIAL_SECONDS)).assertIsDisplayed()
        val heard = ConcurrentLinkedQueue<Pair<RecognitionChoice, CapturedSpeech>>()
        check(DictationRecognition.observeBatchAudioForTest == null)
        DictationRecognition.observeBatchAudioForTest = { choice, speech ->
            heard.add(choice to speech.copy(samples = speech.samples.copyOf()))
        }
        try {
            runBlocking { recordTrialInput(sample) }
            val dialog = hasAnyAncestor(isDialog())
            val transcript = dialog and hasText("kácení", substring = true, ignoreCase = true) and
                hasText("rozhodnutí", substring = true, ignoreCase = true)
            val timing = dialog and hasText(text(R.string.model_trial_model_time).substringBefore('%').trimEnd(), substring = true)
            ui.waitUntil(60_000) { ui.onAllNodes(timing).fetchSemanticsNodes().size == 2 }
            assertEquals(2, ui.onAllNodes(transcript).fetchSemanticsNodes().size)
            repeat(2) { ui.onAllNodes(transcript)[it].performScrollTo().assertIsDisplayed() }
            ui.onNode(dialog and hasText(primary.name)).performScrollTo().assertIsDisplayed()
            ui.onNode(dialog and hasText(other.name)).performScrollTo().assertIsDisplayed()
            val inputs = heard.toList()
            assertEquals(listOf(primary.id, other.id), inputs.map { it.first.model.id })
            assertEquals(inputs[0].second.bounds, inputs[1].second.bounds)
            assertTrue(inputs[0].second.samples.contentEquals(inputs[1].second.samples))
            Log.i("SeliaSpeakQA", "paired_model_trial models=2 identical_pcm=true samples=${inputs[0].second.samples.size}")
            DictationRecognition.observeBatchAudioForTest = { choice, _ ->
                check(choice.model != other) { "Synthetic second-model transcription failure" }
            }
            runBlocking { recordTrialInput(sample) }
            val failure = dialog and hasText(text(R.string.model_trial_failed))
            ui.waitUntil(60_000) { ui.onAllNodes(failure).fetchSemanticsNodes().size == 1 }
            ui.onNode(failure).performScrollTo().assertIsDisplayed()
            ui.onNode(transcript).performScrollTo().assertIsDisplayed()
            ui.onNode(timing).assertExists()
            Log.i("SeliaSpeakQA", "paired_model_trial second_failure=true first_result_visible=true")
            val compareSelected = ui.activity.getString(R.string.model_trial_compare_selected, other.name)
            ui.onNodeWithText(compareSelected).performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.model_trial_one_model)).performClick()
            ui.onNode(timing).assertDoesNotExist()
            ui.onNodeWithText(text(R.string.model_trial_close)).performClick()
        } finally {
            DictationRecognition.observeBatchAudioForTest = null
        }
        assertEquals(before, SpeakSettings.load(ui.activity))
        assertEquals(false, UserSettings.testModeEnabled(ui.activity))
    }

    private fun openModelBenchmark(model: ModelSpec) {
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(model.id)
        val action = ui.activity.getString(R.string.action_for_subject, text(R.string.model_trial_open), model.name)
        ui.onNodeWithContentDescription(action).performScrollTo().performClick()
        val granted = ui.activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ui.onNodeWithText(text(if (granted) R.string.model_trial_record else R.string.allow_microphone)).assertExists()
    }

    private fun requireAudibleMicrophoneFixture() {
        val activity = ui.activity
        assertEquals(PackageManager.PERMISSION_GRANTED, activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO))
        val sound = activity.getSystemService(AudioManager::class.java)
        assertTrue("The public fixture requires audible speaker playback",
            !sound.isStreamMute(AudioManager.STREAM_MUSIC) && sound.getStreamVolume(AudioManager.STREAM_MUSIC) > 0)
    }

    private fun acousticTrialFixture(): FloatArray {
        requireAudibleMicrophoneFixture()
        return pinnedFixture(ui.activity, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
    }

    private suspend fun playTrialFixture(sample: FloatArray) =
        withTimeout(sample.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000) { playPublicFixture(sample) }

    private suspend fun recordTrialInput(sample: FloatArray) {
        ui.onNodeWithText(text(R.string.model_trial_record)).performClick()
        ui.onNodeWithText(text(R.string.model_trial_listening)).assertExists()
        playTrialFixture(sample)
        ui.onNodeWithText(text(R.string.model_trial_stop)).performClick()
    }

    private suspend fun recordVisibleTrial(sample: FloatArray, pauseAfterStop: Boolean = false) {
        recordTrialInput(sample)
        val transcript = hasText("country can do for you", substring = true, ignoreCase = true) and
            hasText("do for your country", substring = true, ignoreCase = true)
        if (pauseAfterStop) {
            val processing = hasText(text(R.string.model_trial_processing))
            ui.onNode(processing).assertExists()
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            ui.onNode(processing or transcript).assertExists()
        }
        ui.waitUntil(timeoutMillis = 30_000) { ui.onAllNodes(transcript).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("The trial transcript must be visible", ui.onNode(transcript).isDisplayed())
        val timingPrefix = text(R.string.model_trial_timing).substringBefore('%').trimEnd()
        ui.onNodeWithText(timingPrefix, substring = true).assertExists()
    }

    @Test fun appearancePersistsAcrossActivityRecreation() {
        openDashboard()
        val before = UserSettings.appearance(ui.activity)
        val label = if (before.theme == AppThemeMode.DARK) R.string.appearance_light else R.string.appearance_dark
        val theme = if (label == R.string.appearance_dark) AppThemeMode.DARK else AppThemeMode.LIGHT
        try {
            ui.onNodeWithText(text(R.string.appearance_title)).performScrollTo().performClick()
            ui.onNodeWithText(text(label)).performScrollTo().performClick().assertIsSelected()
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText(text(label)).performScrollTo().assertIsSelected()
            assertEquals(before.copy(theme = theme), UserSettings.appearance(ui.activity))
        } finally {
            UserSettings.saveAppearance(ui.activity, before)
        }
    }

    @Test fun permissionsDoNotReportAnUnboundFloatingMicrophoneAsReady() {
        val connected = ServiceConnection.connected.value
        ServiceConnection.update(false)
        try {
            openDashboard()
            ui.onNode(hasText(text(R.string.permissions)) and hasClickAction()).performScrollTo().performClick()
            ui.onNode(hasText(text(R.string.floating_microphone)) and hasText(text(R.string.allowed))).assertDoesNotExist()
            // Android settings can list the service as on while it is unbound; that state names its recovery.
            val service = ComponentName(ui.activity, VoiceAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(ui.activity.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == service }
            if (enabled && UserSettings.accessibilityDisclosureAccepted(ui.activity)) {
                ui.onNode(hasText(text(R.string.floating_microphone)) and hasText(text(R.string.not_running))).assertExists()
                ui.onNodeWithText(text(R.string.status_service_disconnected_detail)).assertExists()
            }
        } finally {
            ServiceConnection.update(connected)
        }
    }

    private fun openLibrary() = ui.onNode(
        (hasText(text(R.string.choose_model)) or hasText(text(R.string.change_model))) and hasClickAction(),
    ).performScrollTo().performClick()

    private fun openDashboard() {
        if (ui.onAllNodesWithText(text(R.string.continue_setup)).fetchSemanticsNodes().isNotEmpty()) {
            ui.onNodeWithText(text(R.string.continue_setup)).performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.open_dashboard)).performScrollTo().performClick()
        }
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText(text(R.string.appearance_title)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun prepareTestMode(enabled: Boolean) {
        previousTestMode = UserSettings.testModeEnabled(ui.activity)
        UserSettings.setTestMode(ui.activity, enabled)
        ui.activityRule.scenario.recreate()
    }

    private fun openDeveloperOptions() {
        expandAdvanced()
        ui.onNodeWithText(text(R.string.developer_options)).performScrollTo().performClick()
    }

    private fun expandAdvanced() {
        if (ui.onAllNodesWithText(text(R.string.hide_advanced)).fetchSemanticsNodes().isEmpty()) {
            ui.onNodeWithText(text(R.string.advanced_settings)).performScrollTo().performClick()
        }
    }

    private fun selectInstalledModel(model: ModelSpec, label: Int = R.string.select_model) {
        ui.onNode(hasScrollToIndexAction()).performScrollToKey(model.id)
        val action = ui.activity.getString(R.string.action_for_subject, text(label), model.name)
        ui.onNodeWithContentDescription(action).performScrollTo().performClick()
    }

    private fun addLanguageRoute(model: ModelSpec, code: String) {
        ui.onNodeWithText(ui.activity.getString(R.string.add_model_route, model.name)).performScrollTo().performClick()
        val locale = ui.activity.resources.configuration.locales[0]
        val name = Locale.forLanguageTag(code).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
        ui.onNode(hasSetTextAction() and hasText(text(R.string.search_languages))).performTextReplacement(name)
        ui.onNode(hasText(name) and hasClickAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
            .performScrollTo().performClick()
    }

    private fun waitForSavedConfig(expected: SpeakConfig) {
        val context = ui.activity.applicationContext
        ui.waitUntil(5_000) { SpeakSettings.load(context) == expected }
    }

    private fun testModeSwitch() = ui.onNode(hasText(text(R.string.developer_test_mode)) and hasClickAction())

    private fun goBack() = ui.onNodeWithText(text(R.string.back)).performClick()

    private fun backFromLibrary() {
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        goBack()
    }

    private fun practiceAction() = (hasText(text(R.string.try_dictation)) or hasText(text(R.string.open_practice))) and hasClickAction()

    private fun openPractice() = ui.onNode(practiceAction()).performScrollTo().performClick()

    private fun assertEmptyPractice() {
        ui.onNode(hasSetTextAction()).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")),
        )
    }

    private fun text(id: Int): String = ui.activity.getString(id)
}
