package cz.localvoice.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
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
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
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
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
        val ready = ui.onAllNodesWithText(text(R.string.status_ready)).fetchSemanticsNodes().isNotEmpty()
        if (ready) {
            openPractice()
            ui.onNodeWithText(text(R.string.practice_steps)).assertExists()
            assertEmptyPractice()
            goBack()
        } else ui.onNode(practiceAction()).assertDoesNotExist()
        openDeveloperOptions()
        testModeSwitch().assertIsOff().performClick().assertIsOn()
        ui.activityRule.scenario.recreate()
        testModeSwitch().assertIsOn()
        goBack()
        val needsSetup = ui.onAllNodesWithText(text(R.string.open_practice)).fetchSemanticsNodes().isNotEmpty()
        openPractice()
        if (needsSetup) {
            ui.onNode((hasText(text(R.string.choose_model)) or hasText(text(R.string.allow_microphone)) or
                hasText(text(R.string.open_app_settings)) or hasText(text(R.string.review_accessibility)) or
                hasText(text(R.string.resume_dictation)) or
                hasText(text(R.string.choose_detector)) or hasText(text(R.string.cloud_settings)) or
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

    @Test fun readAloudOpensWithoutChangingDictationOrAcceptingAccessAndReturnsToTheSameEntry() {
        val context = ui.activity.applicationContext
        val onboarded = UserSettings.isOnboardingDone(context)
        val consent = UserSettings.accessibilityDisclosureAccepted(context)
        val before = SpeakSettings.load(context)
        val reader = ReaderSettings.load(context)
        val action = text(if (onboarded) R.string.reader_settings_title else R.string.setup_reader_action)
        val open = hasText(action) and hasClickAction()
        ui.waitUntil(5_000) { ui.onAllNodes(open).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(open).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.reader_settings_switch)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.allow_microphone)).assertDoesNotExist()
        goBack()
        ui.onNode(open).assertExists()
        assertEquals(onboarded, UserSettings.isOnboardingDone(context))
        assertEquals(consent, UserSettings.accessibilityDisclosureAccepted(context))
        assertEquals(before, SpeakSettings.load(context))
        assertEquals(reader, ReaderSettings.load(context))
    }

    @Test fun setupLanguageFiltersTheFirstModelWithoutDownloadingOrChangingSettings() {
        val context = ui.activity.applicationContext
        val before = SpeakSettings.load(context)
        assumeTrue(before.activeModelId == null && CloudSettings(context).active(CloudTask.TRANSCRIPTION) == null)
        openDashboard()
        val picker = hasText(text(R.string.setup_language).substringBefore('%').trim(), substring = true) or
            hasText(text(R.string.choose_language))
        ui.onNode(picker and hasClickAction()).performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("cestina")
        val display = context.resources.configuration.locales[0]
        val language = Locale.forLanguageTag("cs").getDisplayName(display).replaceFirstChar { it.titlecase(display) }
        val choose = hasText(language) and hasClickAction()
        ui.waitUntil(15_000) { ui.onAllNodes(choose).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(choose).performScrollTo().performClick()
        val selected = context.getString(R.string.setup_language, language)
        ui.onNodeWithText(selected).performScrollTo().assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        openDashboard()
        ui.onNodeWithText(selected).performScrollTo().assertIsDisplayed()
        val installed = ModelCatalog.asrModels.filter(ModelRepository(context)::isInstalled).map { it.id }.toSet()
        val model = checkNotNull(starterModel("cs", installed, Long.MAX_VALUE))
        ui.onNodeWithText(model.name).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.choose_model)).performScrollTo().performClick()
        ui.onNode(choose).performScrollTo().assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        ui.onNode(choose).performScrollTo().assertIsDisplayed()
        assertEquals(before, SpeakSettings.load(context))
    }

    @Test fun firstModelCanResumeAndNeedsExplicitSelectionBeforeDictationIsReady() {
        val model = checkNotNull(starterModel("cs", emptySet(), 4_000_000_000L))
        val display = ui.activity.resources.configuration.locales[0]
        val language = Locale.forLanguageTag("cs").getDisplayName(display).replaceFirstChar { it.titlecase(display) }
        var progress by mutableStateOf<ModelDownloads.Progress?>(null)
        var installed by mutableStateOf(false)
        var config by mutableStateOf(SpeakConfig())
        val partial = model.totalBytes / 2
        val before = SpeakSettings.load(ui.activity)
        val processing = text(R.string.processing_local)
        ui.runOnUiThread {
            ui.activity.setContent {
                SpeakTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        val state = dictationReadiness(config, if (installed) setOf(model.id) else emptySet(),
                            emptyMap(), microphoneGranted = true, accessGranted = true, connected = true)
                        DictationStatus(state, processing)
                        if (state.step == DictationStep.MODEL) FirstSpeechModel(
                            language, model, installed, progress, partial, null, enabled = true,
                            formatSize = { "$it B" },
                            onLanguage = { error("Language should be locked during transfer") },
                            onDownload = { progress = ModelDownloads.Progress(partial, it.totalBytes) },
                            onCancel = { progress = null },
                            onSelect = { config = SpeakConfig(activeModelId = it.id, language = "cs", enabled = true) },
                            onBrowse = { error("No catalog needed for first use") },
                        )
                    }
                }
            }
        }
        ui.onNodeWithText(ui.activity.getString(R.string.setup_progress, 2)).assertExists()
        ui.onNodeWithText(model.name).performScrollTo().assertIsDisplayed()
        val resume = ui.onNodeWithText(text(R.string.resume_download))
        resume.performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.setup_language, language)).assertIsNotEnabled()
        ui.onNodeWithText(text(R.string.cancel_download)).performScrollTo().performClick()
        resume.performScrollTo().performClick()
        ui.runOnIdle { installed = true; progress = null }
        ui.onNodeWithText(text(R.string.status_ready)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.setup_installed)).assertExists()
        ui.onNodeWithText(text(R.string.setup_use_model)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.status_ready)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.processing_local)).assertExists()
        assertEquals(before, SpeakSettings.load(ui.activity))
    }

    @Test fun downloadFailureWhileStoppedStillShowsRequiredSpaceAfterRecreation() {
        openDashboard()
        openLibrary()
        val context = ui.activity.applicationContext
        val library = ModelRepository(context)
        val model = ModelCatalog.asrModels.firstOrNull { !library.isInstalled(it) && it.totalBytes > 2_000_000 }
        assumeNotNull(model)
        requireNotNull(model)
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "missing-space").toFile()
        try {
            val repository = ModelRepository(root, listOf(model), { SpeakConfig() },
                usableSpace = { model.totalBytes - 1_500_000L }, storageBlockSize = { 4096L },
                openConnection = { error("Storage must be checked before transfer") })
            val scenario = ui.activityRule.scenario
            val before = ModelRepository.libraryChanges.value
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.onActivity { activity ->
                ViewModelProvider(activity)[ModelDownloads::class.java].start(repository, model, 0)
            }
            ui.waitUntil(5_000) { ModelRepository.libraryChanges.value > before }
            scenario.moveToState(Lifecycle.State.RESUMED)
            fun assertMissingSpace() {
                val reason = ui.activity.getString(R.string.download_storage_error, model.name, 2L)
                ui.onNode(hasScrollToIndexAction()).performScrollToKey(model.id)
                ui.onNodeWithText(reason).performScrollTo().assertIsDisplayed()
            }
            assertMissingSpace()
            scenario.recreate()
            assertMissingSpace()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun dictatingLineBreaksCanBeEnabledWithoutAnEditingModelAndSurvivesRecreation() {
        openDashboard()
        val context = ui.activity.applicationContext
        val original = SpeakSettings.load(context)
        assumeTrue(!original.semanticEnabled && !original.spokenLineBreaks)
        fun toggle() = ui.onNodeWithText(text(R.string.spoken_breaks)).performScrollTo()
        try {
            toggle().assertIsOff().performClick()
            ui.waitUntil(5_000) { SpeakSettings.load(context).spokenLineBreaks }
            ui.activityRule.scenario.recreate()
            openDashboard()
            toggle().assertIsOn().performClick()
            ui.waitUntil(5_000) { !SpeakSettings.load(context).spokenLineBreaks }
            assertEquals(original, SpeakSettings.load(context))
        } finally {
            if (SpeakSettings.load(context).spokenLineBreaks) SpeakSettings.setSpokenLineBreaks(context, false)
        }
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
        val query = ModelCatalog.ORUKEET_MODEL_ID
        ui.onNode(hasSetTextAction()).performTextReplacement(query)
        ui.activityRule.scenario.recreate()
        ui.onNode(hasSetTextAction()).assertTextContains(query)
        ui.onNodeWithText(text(R.string.installed_filter)).assertIsSelected()
        ui.onNodeWithContentDescription(text(R.string.model_search_clear)).performScrollTo().performClick()
        ui.onNodeWithContentDescription(text(R.string.model_search_clear)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.installed_filter)).assertIsSelected()
        ui.onNodeWithText(text(R.string.all_models)).performScrollTo().performClick().assertIsSelected()
        val bilingual = "parakeet cestina"
        ui.onNode(hasSetTextAction()).performScrollTo().performTextReplacement(bilingual)
        ui.onNode(hasSetTextAction()).assertTextContains(bilingual)
        ui.waitUntil(30_000) {
            ui.onAllNodesWithText(text(R.string.preparing_model_search)).fetchSemanticsNodes().isEmpty()
        }
        val count = ui.activity.getString(R.string.model_results_count, 2)
        ui.onNodeWithText(count).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.role_semantic)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.all_models)).assertIsSelected()
        ui.onNodeWithText(ui.activity.getString(R.string.model_results_count, ModelCatalog.semanticModels.size))
            .assertExists()
    }

    @Test fun defersCleanupWarmupWhenTheDashboardLeavesDuringVerification() = runBlocking<Unit> {
        assumeTrue(InstrumentationRegistry.getArguments().getString("cleanupWarmupVisibility") == "true")
        val context = ui.activity.applicationContext
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.GEMMA_E2B_MODEL_ID))
        val repository = ModelRepository(context)
        check(repository.isInstalled(model)) { "Install Gemma before testing cleanup warm-up" }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = preferences.getString(key, null)
        val disabledCleanup = SpeakSettings.load(context).copy(semanticEnabled = false)
        val verifying = CompletableDeferred<Unit>()
        val resumeVerification = CountDownLatch(1)
        val preparing = async(Dispatchers.Main.immediate, start = CoroutineStart.UNDISPATCHED) {
            NativeModelGate.preparingCleanup.first { it == model }
        }
        check(ModelRepository.observeVerificationForTest == null)
        try {
            SpeakSettings.save(context, disabledCleanup)
            ui.activityRule.scenario.recreate()
            openDashboard()
            ui.onNodeWithText(text(R.string.install_semantic)).performScrollTo().performClick()
            repository.forgetRecentVerificationForTest(model)
            ModelRepository.observeVerificationForTest = { spec, reused ->
                if (spec == model && !reused && verifying.complete(Unit)) {
                    check(resumeVerification.await(30, TimeUnit.SECONDS)) { "Verification was not released" }
                }
            }
            selectInstalledModel(model)
            withTimeout(10_000) { verifying.await() }
            ui.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            resumeVerification.countDown()
            withTimeout(90_000) { SemanticEngine.processWork.withLock {} }
            check(!preparing.isCompleted) { "Cleanup began while the dashboard was stopped" }

            ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            withTimeout(90_000) { preparing.await() }
            withTimeout(90_000) { SemanticEngine.processWork.withLock {} }
            ui.onNodeWithText(context.getString(R.string.cleanup_prepare_failed, model.name)).assertDoesNotExist()
        } finally {
            resumeVerification.countDown()
            preparing.cancel()
            ModelRepository.observeVerificationForTest = null
            ui.activityRule.scenario.close()
            check(preferences.edit().putString(key, original).commit())
        }
    }

    @Test fun returningFromTheModelLibraryKeepsAdvancedSettingsExpanded() {
        openDashboard()
        ui.onNodeWithText(text(R.string.advanced_settings)).performScrollTo().performClick()
        openLibrary()
        ui.onNodeWithText(text(R.string.back)).performClick()
        ui.onNodeWithText(text(R.string.hide_advanced)).assertExists()
        ui.onNodeWithText(text(R.string.routing_title)).assertExists()
    }

    private fun openCloudTranscription() {
        openDashboard()
        ui.onNodeWithText(text(R.string.cloud_settings)).performScrollTo().performClick()
        fun configure(title: Int) = ui.activity.getString(R.string.action_for_subject, text(R.string.cloud_configure), text(title))
        val audio = configure(R.string.cloud_transcription)
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasContentDescription(audio)).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithContentDescription(configure(R.string.cloud_cleanup)).assert(hasClickAction())
        ui.onNodeWithContentDescription(audio).performScrollTo().performClick()
    }

    @Test fun aCloudDraftSurvivesRecreationButCancelDiscardsIt() {
        val store = CloudSettings(ui.activity)
        val task = CloudTask.TRANSCRIPTION
        assumeTrue(store.profile(task) == null)
        openCloudTranscription()
        val modelField = hasSetTextAction() and hasText(text(R.string.cloud_model))
        val consent = text(R.string.cloud_audio_consent)
        val ask = text(R.string.cloud_ask_each_time)
        ui.onNode(modelField).performScrollTo().performTextReplacement("draft-model")
        ui.onNode(hasSetTextAction() and hasText(text(R.string.cloud_key)))
            .performScrollTo().performTextReplacement("draft-only-input")
        ui.onNodeWithText(consent).performScrollTo().assertIsOff().performClick().assertIsOn()
        ui.onNodeWithText(ask).performScrollTo().assertIsOn().performClick().assertIsOff()

        ui.activityRule.scenario.recreate()
        ui.onNode(modelField and hasText("draft-model")).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(ask).performScrollTo().assertIsOff()
        check(store.active(task) == null)
        // A valid key is required to enable the switch. Never read or log its value.
        ui.onNodeWithText(consent).performScrollTo().assertIsOn().performClick().assertIsOff().assertIsEnabled()
        ui.onNodeWithText(text(R.string.cancel)).performClick()
        ui.activityRule.scenario.recreate()
        val configure = ui.activity.getString(R.string.action_for_subject, text(R.string.cloud_configure),
            text(R.string.cloud_transcription))
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasContentDescription(configure)).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(modelField).assertDoesNotExist()
        ui.onNodeWithContentDescription(configure).performScrollTo().performClick()
        ui.onNode(modelField).performScrollTo().performTextReplacement("next-model")
        ui.onNodeWithText(consent).performScrollTo().assertIsNotEnabled().assertIsOff()
        ui.onNodeWithText(ask).performScrollTo().assertIsOn()
        check(store.profile(task) == null && !store.hasKey(task))
    }

    @Test fun aCloudSaveCompletedDuringRecreationClosesTheDraft() {
        val store = CloudSettings(ui.activity)
        val task = CloudTask.TRANSCRIPTION
        assumeTrue(store.metadata(task) == CloudSettings.Metadata(null, false))
        val model = "offline-draft-${java.util.UUID.randomUUID()}"
        val written = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val onWrite: (CloudTask) -> Unit = {
            if (it == task && store.profile(task)?.model == model) {
                written.countDown()
                check(resume.await(30, TimeUnit.SECONDS))
            }
        }
        openCloudTranscription()
        val modelField = hasSetTextAction() and hasText(text(R.string.cloud_model))
        ui.onNode(modelField).performScrollTo().performTextReplacement(model)
        val save = text(R.string.cloud_save)
        CloudSettings.registerListener(onWrite)
        try {
            ui.onNodeWithText(save).performClick()
            check(written.await(10, TimeUnit.SECONDS))
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText(save).assertIsNotEnabled()
            resume.countDown()
            ui.waitUntil(5_000) {
                ui.onAllNodes(modelField).fetchSemanticsNodes().isEmpty() &&
                    ui.onAllNodesWithText(model).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(null, store.active(task))
            assertTrue(!store.hasKey(task))
        } finally {
            resume.countDown()
            CloudSettings.unregisterListener(onWrite)
            store.profile(task)?.takeIf { it.model == model }?.let { store.remove(task, it.revision) }
        }
    }

    @Test fun malformedCloudKeyBlocksSavingAndKeepsTheDraftEditable() {
        val store = CloudSettings(ui.activity)
        assumeTrue(store.profile(CloudTask.TRANSCRIPTION) == null)
        openCloudTranscription()
        val model = ui.onNode(hasSetTextAction() and hasText(text(R.string.cloud_model)))
        val key = ui.onNode(hasSetTextAction() and hasText(text(R.string.cloud_key)))
        val consent = ui.onNodeWithText(text(R.string.cloud_audio_consent))
        val save = ui.onNodeWithText(text(R.string.cloud_save))
        val invalidModel = ui.activity.getString(R.string.cloud_invalid_model, MAX_CLOUD_MODEL_LENGTH)
        val modelWarning = ui.onNodeWithText(invalidModel)
        modelWarning.assertDoesNotExist()
        model.performScrollTo().performTextReplacement("invalid model")
        modelWarning.performScrollTo().assertIsDisplayed()
        save.assertIsNotEnabled()
        model.performTextReplacement("")
        model.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, invalidModel))
        save.assertIsNotEnabled()
        model.performScrollTo().performTextReplacement("test-model")
        model.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Error))
        modelWarning.assertDoesNotExist()
        key.performScrollTo().performTextReplacement("test-input")
        consent.performScrollTo().assertIsOff().performClick().assertIsOn()
        key.performScrollTo().performTextReplacement("test input")
        val warning = ui.onNodeWithText(ui.activity.getString(R.string.cloud_invalid_key, MAX_CLOUD_KEY_LENGTH))
        warning.performScrollTo().assertIsDisplayed()
        key.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error,
            ui.activity.getString(R.string.cloud_invalid_key, MAX_CLOUD_KEY_LENGTH)))
        consent.assertIsOff().assertIsNotEnabled()
        save.assertIsNotEnabled()
        key.performTextReplacement("test-input")
        warning.assertDoesNotExist()
        model.assertTextContains("test-model")
        consent.assertIsOff().assertIsEnabled()
        ui.onNodeWithText(text(R.string.cloud_ask_each_time)).assertHeightIsAtLeast(48.dp).assertIsOn()
        save.assertIsEnabled()
        ui.onNodeWithText(ui.activity.getString(R.string.cloud_provider, "OpenAI")).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.cloud_custom)).performScrollTo().performClick()
        val endpoint = ui.onNode(hasSetTextAction() and hasText(text(R.string.cloud_url)))
        endpoint.performScrollTo().performTextReplacement("https://example.test?wrong")
        model.performScrollTo().performTextReplacement("test-model")
        val urlWarning = ui.onNodeWithText(text(R.string.cloud_invalid_url))
        urlWarning.performScrollTo().assertIsDisplayed()
        save.assertIsNotEnabled()
        endpoint.performTextReplacement("")
        endpoint.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, text(R.string.cloud_invalid_url)))
        save.assertIsNotEnabled()
        endpoint.performScrollTo().performTextReplacement("https://example.test/v1")
        urlWarning.assertDoesNotExist()
        consent.assertIsOff().assertIsNotEnabled()
        save.assertIsEnabled()
        ui.onNodeWithText(text(R.string.cancel)).performClick()
        assertEquals(null, store.profile(CloudTask.TRANSCRIPTION))
    }

    private fun isolatedCloudScreen(directory: File): CloudSettings {
        val isolated = object : ContextWrapper(ui.activity) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
        ui.runOnUiThread {
            ui.activity.setContent {
                SpeakTheme {
                    CompositionLocalProvider(LocalContext provides isolated) {
                        Column(Modifier.verticalScroll(rememberScrollState())) { CloudSettingsScreen(0) {} }
                    }
                }
            }
        }
        return CloudSettings(isolated)
    }

    @Test fun unreadableCloudSettingsRequireExplicitRecovery() {
        val directory = File.createTempFile("cloud-read-", ".tmp", ui.activity.cacheDir)
        check(directory.delete() && directory.mkdir())
        val damaged = File(directory, "cloud-TRANSCRIPTION.bin")
        val title = text(R.string.cloud_transcription)
        fun action(label: Int) = ui.activity.getString(R.string.action_for_subject, text(label), title)
        val configure = action(R.string.cloud_configure)
        val remove = action(R.string.cloud_remove)
        val cleanup = text(R.string.cloud_cleanup)
        val retryCleanup = ui.activity.getString(R.string.action_for_subject, text(R.string.cloud_retry_read), cleanup)
        val configureCleanup = ui.activity.getString(R.string.action_for_subject, text(R.string.cloud_configure), cleanup)
        try {
            damaged.writeBytes(byteArrayOf(1, 2, 3))
            val temporary = File(directory, "cloud-CLEANUP.bin")
            temporary.writeBytes(byteArrayOf(4, 5))
            val store = isolatedCloudScreen(directory)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            check(temporary.delete())
            ui.onNodeWithContentDescription(retryCleanup).performScrollTo().performClick()
            ui.waitUntil(5_000) { ui.onAllNodes(hasContentDescription(configureCleanup)).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(text(R.string.cloud_unreadable)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithContentDescription(configure).assertDoesNotExist()
            ui.onNodeWithContentDescription(remove).performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.cancel)).performClick()
            assertTrue(damaged.exists())
            ui.onNodeWithContentDescription(remove).performScrollTo().performClick()
            ui.onNode(hasAnyAncestor(isDialog()) and hasClickAction() and hasText(text(R.string.cloud_remove))).performClick()
            ui.waitUntil(5_000) { ui.onAllNodes(hasContentDescription(configure)).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(!damaged.exists())
            assertEquals(null, store.active(CloudTask.TRANSCRIPTION))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun dashboardUsesTheRecoveredCloudStatusAfterGoingBack() {
        openDashboard()
        val directory = ui.activity.noBackupFilesDir
        val file = File(directory, "cloud-CLEANUP.bin")
        assumeTrue(!File(directory, "cloud-CLEANUP.bin.bak").exists() && file.createNewFile())
        try {
            ui.activityRule.scenario.recreate()
            val warning = text(R.string.status_cloud_unreadable)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(warning).fetchSemanticsNodes().isNotEmpty() }
            val configure = ui.activity.getString(R.string.action_for_subject, text(R.string.cloud_configure), text(R.string.cloud_cleanup))
            check(file.length() == 0L && file.delete())
            ui.onNodeWithText(text(R.string.cloud_settings)).performScrollTo().performClick()
            ui.waitUntil(5_000) { ui.onAllNodes(hasContentDescription(configure)).fetchSemanticsNodes().isNotEmpty() }
            goBack()
            openDashboard()
            ui.waitUntil(5_000) { ui.onAllNodesWithText(warning).fetchSemanticsNodes().isEmpty() }
        } finally {
            if (file.length() == 0L) file.delete()
        }
    }

    @Test fun failedCloudSaveKeepsTheDraftForRetry() {
        val activity = ui.activity
        // A regular file in place of the private directory forces an actual write failure.
        val directory = File.createTempFile("cloud-save-", ".tmp", activity.cacheDir)
        val store = isolatedCloudScreen(directory)
        val task = CloudTask.TRANSCRIPTION
        val configure = activity.getString(R.string.action_for_subject, text(R.string.cloud_configure), text(R.string.cloud_transcription))
        val save = ui.onNodeWithText(text(R.string.cloud_save))
        val model = ui.onNode(hasSetTextAction() and hasText(text(R.string.cloud_model)))
        val consent = ui.onNodeWithText(text(R.string.cloud_audio_consent))
        try {
            ui.waitUntil(5_000) { ui.onAllNodes(hasContentDescription(configure)).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription(configure).performScrollTo().performClick()
            model.performScrollTo().performTextReplacement("fixture-model")
            ui.onNode(hasSetTextAction() and hasText(text(R.string.cloud_key))).performScrollTo().performTextReplacement("fixture-key")
            consent.performScrollTo().performClick().assertIsOn()
            save.performClick()
            val message = activity.getString(R.string.cloud_save_failed, text(R.string.cloud_disabled))
            ui.waitUntil(5_000) { ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(message).assertIsDisplayed()
            model.assertTextContains("fixture-model")
            consent.assertIsOn()
            assertEquals(null, store.profile(task))

            check(directory.delete() && directory.mkdir())
            save.assertIsEnabled().performClick()
            ui.waitUntil(5_000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            val saved = requireNotNull(store.active(task))
            assertEquals("fixture-model", saved.model)
            assertTrue(store.authorizedKey(task, saved) == "fixture-key")
            assertTrue(saved.askBeforeSending)

            ui.waitUntil(5_000) { ui.onAllNodesWithText(saved.model).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription(configure).performScrollTo().performClick()
            model.performScrollTo().performTextReplacement("stale-draft")
            store.save(task, saved.copy(model = "newer-model"), null, saved.revision)
            save.performClick()
            val conflict = text(R.string.cloud_settings_changed)
            ui.waitUntil(5_000) { ui.onAllNodesWithText(conflict).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(conflict).assertIsDisplayed()
            save.assertIsNotEnabled()
            model.assertTextContains("stale-draft")
            ui.onNodeWithText(text(R.string.cancel)).performClick()
            ui.onNodeWithContentDescription(configure).performScrollTo().performClick()
            model.assertTextContains("newer-model")
            ui.onNodeWithText(text(R.string.cancel)).performClick()
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun geminiLivePresetsShowTheirOwnQuotaAndLeaveAudioSharingOff() {
        assumeTrue(UserSettings.isOnboardingDone(ui.activity))
        assumeTrue(CloudSettings(ui.activity).profile(CloudTask.TRANSCRIPTION) == null)
        openCloudTranscription()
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
                        try {
                            exerciseExternalModel(automation, context, owner, model, if (czechTake) checkNotNull(czechAudio) else audio,
                                acoustic, afterWord, auditOrukeet && model.id == ModelCatalog.ORUKEET_MODEL_ID,
                                detector.takeIf { restoreRoutes || replaceEnglishRoute }, webInput, tail,
                                expectedRouteLanguage = (if (czechTake) "cs" else "en").takeIf { replaceEnglishRoute },
                                referenceText = if (czechTake) CZECH_REFERENCE else ENGLISH_REFERENCE,
                                releaseSmoke = releaseSmoke,
                                cpuProfileCase = if (replaceEnglishRoute && acoustic) "take${take + 1}/${model.id}" else null)
                        } catch (failure: ComparisonFailure) {
                            if (!releaseSmoke || !replaceEnglishRoute) throw failure
                            mismatches += failure
                        }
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
        val cancelPrepared = arguments.getString("mixedEditorCancelPrepared") == "true"
        val returnToCzech = arguments.getString("mixedEditorReturnToCzech") == "true"
        val stopAtBatchChange = arguments.getString("mixedEditorStopAtBatchChange") == "true"
        val returnToEnglish = arguments.getString("mixedEditorReturnToEnglish") == "true"
        val routeMatrix = arguments.getString("mixedEditorRouteMatrix") == "true"
        val matrixRows = arguments.getString("mixedEditorMatrixRows")?.split(',')?.map(String::toInt)
        val voxPopuliCorpus = arguments.getString("mixedEditorVoxPopuliCorpus")?.also {
            require(it.matches(Regex("paused-return-[a-f0-9]{32}-voxpopuli")))
        }
        val heldOutArm = arguments.getString("mixedEditorHeldOutArm")?.also {
            require(it in setOf("off", "on_1", "direct"))
        }
        val auditPausedWindows = arguments.getString("mixedEditorAuditPausedWindows") == "true"
        val auditInstalledDetectors = arguments.getString("mixedEditorAuditInstalledDetectors") == "true"
        val retryUnmatched = arguments.getString("mixedEditorRetryUnmatched") == "true"
        val profileCpu = arguments.getString("mixedEditorProfileCpu") == "true"
        val orukeetLengthMode = arguments.getString("orukeetLengthProbe")
        val orukeetSpanProbe = orukeetLengthMode == "spans"
        val orukeetLengthProbe = orukeetLengthMode == "true" || orukeetSpanProbe
        val nemotronLengthProbe = arguments.getString("nemotronLengthProbe") == "true"
        require(!(orukeetLengthProbe && nemotronLengthProbe))
        val junctionMs = arguments.getString("parakeetJunctionMs", "1000").toInt()
        val postSpeechMs = arguments.getString("mixedEditorPostSpeechMs")?.toInt()
        check(corpus || releaseSmoke || compareReference || !acoustic)
        check(acoustic || !releaseSmoke)
        require(!auditStop || acoustic || routeMatrix && matrixRows != null && !auditPausedWindows)
        require(!compareDirect || auditStop && !releaseSmoke)
        require(!retainTail || corpus && !acoustic)
        require(!replaceSelection || corpus && !compareDirect)
        require(listOf(cancelPrepared, returnToCzech, returnToEnglish, routeMatrix).count { it } <= 1)
        require(!routeMatrix || corpus && (!acoustic || voxPopuliCorpus != null) && junctionMs == 1_000 &&
            !retainTail && !replaceSelection && postSpeechMs == null)
        require(matrixRows == null || routeMatrix && matrixRows.size == matrixRows.toSet().size)
        require(voxPopuliCorpus == null || routeMatrix &&
            (matrixRows == null || acoustic && !releaseSmoke) && !auditPausedWindows && !retryUnmatched && !profileCpu)
        require(heldOutArm == null || voxPopuliCorpus != null && matrixRows == null && !auditStop &&
            (!acoustic || releaseSmoke && heldOutArm != "off"))
        require(!auditPausedWindows || routeMatrix && matrixRows != null)
        require(!auditInstalledDetectors || auditPausedWindows)
        require(!retryUnmatched || matrixRows?.size == 1 && !auditPausedWindows)
        require(!profileCpu || routeMatrix && matrixRows != null && !auditPausedWindows && !auditStop && !retryUnmatched)
        require(!(orukeetLengthProbe || nemotronLengthProbe) || corpus && !acoustic &&
            !routeMatrix && !cancelPrepared && !returnToCzech && !returnToEnglish && !retainTail && !replaceSelection)
        require(!cancelPrepared || junctionMs == 0)
        require(!stopAtBatchChange || returnToCzech && junctionMs == 0)
        require(!(cancelPrepared || returnToCzech) || corpus && !acoustic &&
            !auditStop && !retainTail && !replaceSelection && arguments.containsKey("mixedEditorCorpusPair"))
        require(!returnToEnglish || corpus && junctionMs == 1_000 &&
            !auditStop && !retainTail && !replaceSelection)
        require(junctionMs in 0..1_000)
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
        val selectedPairs = (arguments.getString("mixedEditorCorpusPair")?.let { row ->
            require(corpus)
            val czechControls = pairs.last().second to pairs[1].second
            listOf(pairs[row.toInt() - 1], czechControls)
        } ?: if (compareReference) List(3) { pairs.single() } else pairs).let { selected ->
            if (junctionMs != 0 && !returnToCzech) selected else {
                val trim = SpeechGate(paddingMs = 20)
                selected.map { (first, last) ->
                    first.copy(samples = trim.trim(first.samples, rate)) to last.copy(samples = trim.trim(last.samples, rate))
                }
            }
        }
        val gap = FloatArray(rate * junctionMs / 1_000)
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
                    if (orukeetLengthProbe || nemotronLengthProbe) {
                        val model = if (nemotronLengthProbe) {
                            checkNotNull(ModelCatalog.byId("nemotron-3-5-streaming-560ms-int8"))
                        } else fallback
                        val direct = if (nemotronLengthProbe) {
                            SpeakSettings.useCatalogModelDirectly(context, config, model, null)
                        } else SpeakSettings.useOrukeetForCzechAndEnglish(context, config)
                        check(!direct.routingEnabled && direct.activeModelId == model.id && direct.language == null)
                        val clips = pairs.flatMap { (english, czech) -> listOf(english, czech) }
                        val singleTake = orukeetSpanProbe || nemotronLengthProbe
                        val lengths = if (singleTake) listOf(20) else listOf(4, 10, 20)
                        val decoder = if (nemotronLengthProbe) "nemotron" else "orukeet"
                        for ((index, count) in lengths.withIndex()) {
                            val playlist = List(count) { clips[it % clips.size] }
                            val audio = editorMatrixAudio(playlist, 1_000)
                            val reference = playlist.joinToString(" | ") { it.reference.joinToString(" ") }
                            val modes = when {
                                singleTake -> listOf(true)
                                index % 2 == 0 -> listOf(false, true)
                                else -> listOf(true, false)
                            }
                            for (livePreview in modes) {
                                check(SpeakSettings.setLivePreview(context, livePreview) == direct.copy(livePreview = livePreview))
                                val case = "$decoder-$count-$livePreview"
                                Log.i("SeliaSpeakQA", "${decoder}_length case=$case samples=${audio.size} " +
                                    "clips=${playlist.joinToString(",") { it.name }} reference=$reference")
                                exerciseExternalModel(
                                    automation, context, owner, model, audio,
                                    acoustic = false, afterWord = false, auditOrukeet = false, detector = null, webInput = false,
                                    tail = null, referenceText = reference, wordEditLimit = Int.MAX_VALUE,
                                    cpuProfileCase = case, profileMemory = true, auditPreviewSpans = orukeetSpanProbe,
                                )
                            }
                        }
                        Log.i("SeliaSpeakQA", "${decoder}_length_done takes=${if (singleTake) 1 else 6}")
                        return@runBlocking
                    }
                    if (routeMatrix) {
                        recordEditorRouteMatrix(automation, context, owner, config, fallback, pairs, matrixRows,
                            auditPausedWindows, auditStop, auditInstalledDetectors, retryUnmatched, profileCpu,
                            voxPopuliCorpus?.let { File(context.cacheDir, it) }, acoustic, releaseSmoke, compareDirect, heldOutArm)
                        return@runBlocking
                    }
                    if (returnToEnglish) {
                        val quote = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                        val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
                        val trim = SpeechGate(paddingMs = 20)
                        val first = pairs[1].first
                        val last = pairs[2].first
                        val opening = trim.trim(first.samples, rate) + gap + trim.trim(quote, rate)
                        val middle = trim.trim(FloatArray(rate * 88 / 10) { czech[it] * CZECH_LOOPBACK_GAIN }, rate)
                        val ending = trim.trim(last.samples, rate) + endingSilence
                        val openingReference = "${first.reference.joinToString(" ")} $ENGLISH_REFERENCE"
                        val endingReference = last.reference.joinToString(" ")
                        val since = System.currentTimeMillis()
                        val auditMicrophone = acoustic && !releaseSmoke
                        var microphonePcmMatched = false
                        try {
                            exerciseExternalModel(
                                automation, context, owner, fallback, opening + gap + middle + gap + ending,
                                acoustic = acoustic, afterWord = false, auditOrukeet = false, auditStop = auditMicrophone,
                                detector = config.detectorModelId, webInput = false, tail = null,
                                referenceText = "$openingReference $CZECH_REFERENCE $endingReference", wordEditLimit = 8,
                                releaseSmoke = releaseSmoke,
                                onAcousticCapture = if (auditMicrophone) {
                                    { capture -> microphonePcmMatched = capture.orukeetBounds != null }
                                } else null,
                            )
                        } catch (failure: AssertionError) {
                            failures += failure
                        }
                        if (!releaseSmoke) {
                            automation.awaitRoutingLog(since, "confirmed live ending language=cs", matchPrefix = true)
                            automation.awaitRoutingLog(since, "retained live streaming language=cs", matchPrefix = true)
                            automation.awaitRoutingLog(since, "final model=${fallback.id} language=null")
                            check(!auditMicrophone || microphonePcmMatched) { "Orukeet did not decode the captured microphone PCM" }
                        }
                        val english = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
                        val controlStart = System.currentTimeMillis()
                        exerciseExternalModel(
                            automation, context, owner, english, opening + gap + ending,
                            acoustic = acoustic, afterWord = false, auditOrukeet = false,
                            detector = config.detectorModelId, webInput = false, tail = null,
                            referenceText = "$openingReference $endingReference", wordEditLimit = 8,
                            releaseSmoke = releaseSmoke,
                        )
                        if (!releaseSmoke) automation.awaitRoutingLog(controlStart, "final model=${english.id} language=en")
                        return@runBlocking
                    }
                    if (returnToCzech) {
                        val (english, first) = selectedPairs.first()
                        val last = selectedPairs.last().second
                        val reference = (first.reference + english.reference + last.reference).joinToString(" ")
                        val audio = first.samples + gap + english.samples + FloatArray(rate) + last.samples + endingSilence
                        val checkpoints = if (stopAtBatchChange) listOf("batch_change_confirmed", "batch_change_handoff")
                            else listOf(null)
                        for (checkpoint in checkpoints) {
                            val since = System.currentTimeMillis()
                            try {
                                exerciseExternalModel(
                                    automation, context, owner, fallback, audio,
                                    acoustic = false, afterWord = false, auditOrukeet = false,
                                    detector = config.detectorModelId, webInput = false, tail = null,
                                    referenceText = reference, wordEditLimit = if (checkpoint == null) 10 else Int.MAX_VALUE,
                                    stopAtBatchCheckpoint = checkpoint,
                                )
                                if (checkpoint == null) {
                                    if (junctionMs == 0) {
                                        automation.awaitRoutingLog(since, "prepared model=${fallback.id} language=null")
                                        automation.awaitRoutingLog(since, "retained live batch language=en", matchPrefix = true)
                                    } else {
                                        automation.awaitRoutingLog(since, "confirmed batch middle language=en", matchPrefix = true)
                                    }
                                } else {
                                    assertTrue("Stop at $checkpoint discarded the confirmed model change",
                                        automation.awaitRoutingLog(since, "final model=${fallback.id} language=null",
                                            timeoutMs = 1_000L, required = false))
                                    assertTrue("Stop at $checkpoint did not use the confirmed language window",
                                        automation.awaitRoutingLog(since, "retained live batch language=en",
                                            timeoutMs = 1_000L, matchPrefix = true, required = false))
                                    assertTrue("Orukeet should open after Stop at $checkpoint",
                                        !automation.awaitRoutingLog(since, "prepared model=${fallback.id} language=null",
                                            timeoutMs = 500L, required = false))
                                }
                                automation.awaitRoutingLog(since, "final model=${fallback.id} language=null")
                            } catch (failure: AssertionError) {
                                failures += failure
                            }
                        }
                        val czechModel = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
                        val controlStart = System.currentTimeMillis()
                        exerciseExternalModel(
                            automation, context, owner, czechModel,
                            first.samples + FloatArray(rate) + last.samples + endingSilence,
                            acoustic = false, afterWord = false, auditOrukeet = false,
                            detector = config.detectorModelId, webInput = false, tail = null,
                            referenceText = (first.reference + last.reference).joinToString(" "), wordEditLimit = 8,
                        )
                        automation.awaitRoutingLog(controlStart, "final model=${czechModel.id} language=cs")
                        return@runBlocking
                    }
                    if (cancelPrepared) {
                        val (english, czech) = selectedPairs.first()
                        val control = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
                            for (index in indices) this[index] *= CZECH_LOOPBACK_GAIN
                        }
                        val czechModel = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
                        exerciseExternalModel(
                            automation, context, owner, fallback, czech.samples + english.samples + endingSilence,
                            acoustic = false, afterWord = false, auditOrukeet = false,
                            detector = config.detectorModelId, webInput = false, tail = null,
                            cancelPrepared = true,
                        )
                        exerciseExternalModel(
                            automation, context, owner, czechModel, control,
                            acoustic = false, afterWord = false, auditOrukeet = false,
                            detector = config.detectorModelId, webInput = false, tail = null,
                            expectedRouteLanguage = "cs", referenceText = CZECH_REFERENCE,
                        )
                        return@runBlocking
                    }
                    data class Recorded(val first: BenchmarkCase, val last: BenchmarkCase, val capture: EditorAudioAudit)
                    val recordings = mutableListOf<Recorded>()
                    for ((english, czech) in selectedPairs) {
                        for ((first, last) in listOf(english to czech, czech to english)) {
                            check(SpeakSettings.load(context) == config)
                            val case = "${first.name}+${last.name}"
                            val reference = (first.reference + last.reference).joinToString(" ")
                            Log.i("SeliaSpeakQA", "release_mixed order=${first.language}_${last.language} " +
                                "case=$case opening_samples=${first.samples.size} gap_ms=$junctionMs " +
                                "ref_words=${first.reference.size + last.reference.size} reference=$reference")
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
                                    requiredPreviewPrefix = if ((releaseSmoke || !acoustic) && !corpus &&
                                        !replaceSelection && first.language == "cs") {
                                        first.reference.take(if (acoustic) 3 else first.reference.size)
                                    } else emptyList(),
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

    private suspend fun recordEditorRouteMatrix(
        automation: UiAutomation, context: Context, owner: String, config: SpeakConfig,
        fallback: ModelSpec, pairs: List<Pair<BenchmarkCase, BenchmarkCase>>, selectedRows: List<Int>?,
        auditPausedWindows: Boolean, auditStop: Boolean, auditInstalledDetectors: Boolean, retryUnmatched: Boolean,
        profileCpu: Boolean,
        voxPopuliCorpus: File?, acoustic: Boolean, releaseSmoke: Boolean, compareDirect: Boolean, heldOutArm: String?,
    ) {
        val rate = AudioCapture.SAMPLE_RATE
        val trim = SpeechGate(paddingMs = 20)
        fun BenchmarkCase.trimmed() = copy(samples = trim.trim(samples, rate))
        val quote = BenchmarkCase("en", "parakeet-en.wav", ENGLISH_REFERENCE.wordsOnly().split(' '),
            pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)).trimmed()
        val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
        val czech = BenchmarkCase("cs", "parakeet-cs.wav", CZECH_REFERENCE.wordsOnly().split(' '),
            FloatArray(rate * 88 / 10) { source[it] * CZECH_LOOPBACK_GAIN }).trimmed()
        val cases = loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing")).associateBy { it.name }
        fun clip(name: String) = cases.getValue(name).leveledShortRoutingFixture().trimmed()
        val pinned = pairs.map { (en, cs) -> en.trimmed() to cs.trimmed() }
        val alternatePairs = listOf(
            clip("en-18352318493708579158.wav") to clip("cs-14629680071068666837.wav"),
            clip("en-5013644788394205460.wav") to clip("cs-193624626168378395.wav"),
        )
        val voxPairs = voxPopuliCorpus?.let { directory ->
            val fixtures = if (heldOutArm == null) {
                assertEquals("Pinned VoxPopuli manifest", "d93df0621804120c52a16b50b03d3217ed00cdac4e9a0238fe388e5dd98efb0e",
                    sha256(File(directory, "cases.tsv")))
                val czech = loadCases(directory, mapOf("cs" to 12)).sortedBy { it.name }.take(4)
                val english = cases.values.filter { it.language == "en" }.sortedBy { it.name }.take(4)
                english + czech
            } else {
                assertEquals("Frozen bilingual acceptance manifest",
                    "a6bafa38aa0aef733822d83cc63a27876ebefdf1f53d8c9e0a227eb0697efa9b", sha256(File(directory, "cases.tsv")))
                loadCases(directory, mapOf("cs" to 8, "en" to 8))
            }
            val (english, czech) = fixtures.sortedBy { it.name }.partition { it.language == "en" }
            val gate = SpeechGate()
            english.zip(czech).map { (en, cs) ->
                val leveledEnglish = en.leveledShortRoutingFixture()
                val leveledCzech = cs.leveledShortRoutingFixture()
                leveledEnglish.copy(samples = gate.trim(leveledEnglish.samples, rate)) to
                    leveledCzech.copy(samples = gate.trim(leveledCzech.samples, rate))
            }
        }
        val controls = if (heldOutArm != null) {
            val pairs = checkNotNull(voxPairs)
            val english = pairs.map { it.first }
            val czech = pairs.map { it.second }
            listOf(english, czech).flatMap { language ->
                language.map { listOf(it) to 1_000 } + language.chunked(2).map { it to 1_000 }
            }
        } else if (voxPairs != null) {
            val (en1, cs1) = voxPairs[0]
            val (en2, cs2) = voxPairs[1]
            listOf(listOf(cs1, cs2) to 1_000, listOf(en1, en2) to 1_000, listOf(cs1) to 1_000, listOf(en1) to 1_000)
        } else buildList {
            for (index in pinned.indices) {
                val next = pinned[(index + 1) % pinned.size]
                add(listOf(pinned[index].second, czech, next.second) to 1_000)
                add(listOf(pinned[index].first, quote, next.first) to 1_000)
            }
            add(listOf(quote) to 1_000)
            add(listOf(czech) to 1_000)
        }
        val mixed = if (voxPairs != null) {
            voxPairs.flatMapIndexed { index, (en, cs) ->
                val gap = if (heldOutArm != null) {
                    if (index < voxPairs.size / 2) 0 else 1_000
                } else if (index == voxPairs.lastIndex) 0 else 1_000
                listOf(listOf(en, cs) to gap, listOf(cs, en) to gap)
            }
        } else buildList {
            for ((en, cs) in pinned + alternatePairs) {
                for (gap in listOf(0, 1_000)) {
                    add(listOf(en, cs) to gap)
                    add(listOf(cs, en) to gap)
                }
            }
            for ((en, cs) in pinned) {
                for (gap in listOf(0, 1_000)) add(listOf(cs, en, pinned[1].second) to gap)
            }
            add(listOf(pinned[1].first, quote, czech, pinned[2].first) to 1_000)
        }
        val extraControl = if (voxPairs == null) {
            check(controls.size == 10 && mixed.size == 33)
            listOf(listOf(pinned.last().second, pinned.first().second, czech) to 1_000)
        } else emptyList()
        val fixtures = controls + mixed + extraControl
        require(selectedRows == null || selectedRows.all { it in 1..fixtures.size })
        val rows = fixtures.withIndex().filter { selectedRows?.contains(it.index + 1) ?: (it.index < controls.size + mixed.size) }
        if (auditPausedWindows) {
            val (before, english) = rows.first().value.first
            val czechReturn = pinned[1].second
            val shortEnglish = pinned[1].first
            val slovak = clip("sk-13716526718627139682.wav")
            val slovene = clip("sl-8275927053613591507.wav")
            val auditCases = rows.map { (index, fixture) -> "${index + 1}" to fixture } + listOf(
                "sk_middle" to (listOf(before, slovak, czechReturn) to 1_000),
                "sk_return" to (listOf(before, english, slovak) to 1_000),
                "sl_return" to (listOf(before, english, slovene) to 1_000),
                "short_sk_return" to (listOf(czechReturn, shortEnglish, slovak) to 1_000),
            )
            val primary = checkNotNull(ModelCatalog.byId(config.detectorModelId))
            val alternatives = if (auditInstalledDetectors) {
                val repository = ModelRepository(context)
                ModelCatalog.detectors.filter { it != primary && repository.isInstalled(it) }
            } else emptyList()
            val detectors = listOf(primary) + alternatives
            for (detector in detectors) {
                auditEditorPausedWindows(context, config.copy(detectorModelId = detector.id), auditCases)
            }
            Log.i("SeliaSpeakQA", "paused_window_audit_done cases=${auditCases.size} detectors=${detectors.joinToString(",") { it.id }}")
            return
        }
        val arms = when {
            heldOutArm != null -> listOf(heldOutArm to (heldOutArm == "on_1"))
            acoustic -> listOf("on_1" to true)
            voxPairs != null -> listOf("off" to false, "on_1" to true)
            else -> listOf("off" to false, "on_1" to true, "on_2" to true)
        }
        val measureCpu = profileCpu || heldOutArm != null
        for ((arm, enabled) in arms) {
            val routing = config.copy(routingFallbackOnLanguageChange = enabled)
            SpeakSettings.save(context, routing)
            val settings = if (arm == "direct") SpeakSettings.useOrukeetForCzechAndEnglish(context, routing) else routing
            if (measureCpu) {
                automation.awaitControl(context.getString(R.string.dictation_start), editorOwner = owner, editorId = "android:id/custom")
                logEditorCpu(arm, "idle_start")
                delay(10_000)
                logEditorCpu(arm, "idle_end")
            }
            for ((index, fixture) in rows) {
                check(SpeakSettings.load(context) == settings)
                val (clips, firstGap) = fixture
                val audio = editorMatrixAudio(clips, firstGap)
                val reference = clips.joinToString(" | ") { it.reference.joinToString(" ") }
                val control = index < controls.size || index >= controls.size + mixed.size
                Log.i("SeliaSpeakQA", "route_matrix arm=$arm row=${index + 1} control=$control " +
                    "gap_ms=$firstGap clips=${clips.joinToString(",") { it.name }} reference=$reference")
                val since = if (retryUnmatched) System.currentTimeMillis() else 0
                if (compareDirect) check(acoustic && selectedRows != null && clips.size == 2)
                var microphoneCapture: EditorAudioAudit? = null
                val observeCapture: ((EditorAudioAudit) -> Unit)? = if (compareDirect) {
                    { capture -> microphoneCapture = capture }
                } else null
                exerciseExternalModel(
                    automation, context, owner, fallback, audio,
                    acoustic = acoustic, afterWord = false, auditOrukeet = false,
                    detector = settings.detectorModelId, webInput = false, tail = null,
                    releaseSmoke = releaseSmoke,
                    referenceText = reference, wordEditLimit = Int.MAX_VALUE, recordNoCommit = true, auditStop = auditStop,
                    retryUnmatched = retryUnmatched, cpuProfileCase = if (measureCpu) "$arm/${index + 1}" else null,
                    onAcousticCapture = observeCapture,
                )
                if (compareDirect) {
                    val capture = checkNotNull(microphoneCapture)
                    val repository = ModelRepository(context)
                    DictationModelFiles({ repository.acquireVerified(it, invalidateOnMismatch = false) }).use { files ->
                        compareOrukeetClauses(context, DictationRecognition(context), files, fallback,
                            clips[0], clips[1], FloatArray(rate * firstGap / 1_000),
                            capture.copy(orukeetBounds = capture.orukeetBounds ?: capture.speech.bounds), null)
                    }
                }
                if (retryUnmatched) automation.awaitRoutingLog(since, "final model=${fallback.id} language=null")
            }
            Log.i("SeliaSpeakQA", "route_matrix_done arm=$arm rows=${rows.size}")
        }
    }

    private fun logEditorCpu(case: String, phase: String, profileMemory: Boolean = false) {
        Log.i("SeliaSpeakQA", "editor_cpu case=$case phase=$phase " +
            "epoch_ms=${System.currentTimeMillis()} cpu_ms=${Process.getElapsedCpuTime()}")
        if (profileMemory) {
            val rss = File("/proc/self/status").useLines { lines ->
                lines.first { it.startsWith("VmRSS:") }.substringAfter(':').trim().substringBefore(' ').substringBefore('\t')
            }
            Log.i("SeliaSpeakQA", "editor_memory case=$case phase=$phase rss_kib=$rss")
        }
    }

    private suspend fun auditEditorPausedWindows(
        context: Context, config: SpeakConfig, cases: List<Pair<String, Pair<List<BenchmarkCase>, Int>>>,
    ) {
        val spec = checkNotNull(ModelCatalog.byId(config.detectorModelId))
        val caller = currentCoroutineContext()
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val recognition = DictationRecognition(context)
        checkNotNull(ModelRepository(context).acquireVerified(spec, reuseRecent = false, invalidateOnMismatch = false)).use {
            val openStart = SystemClock.elapsedRealtime()
            SpeechLanguageDetector(context, spec).use { detector ->
                if (spec.family == ModelFamily.VOXLINGUA) detector.prepareVoxLingua()
                Log.i("SeliaSpeakQA", "paused_window_detector model=${spec.id} open_ms=${SystemClock.elapsedRealtime() - openStart}")
                for ((name, fixture) in cases) {
                    val (clips, gap) = fixture
                    check(gap == 1_000 && clips.size == 3 && clips.first().language == "cs")
                    val pcm = publicFixturePcm16(editorMatrixAudio(clips, gap)).normalizedPcm16()
                    val speech = CapturedSpeech(pcm, gate.speechRange(pcm, rate))
                    val openingRange = speech.routingRange(spec)
                    var scores = ""
                    check(VoxLinguaDetector.observeScoresForTest == null)
                    VoxLinguaDetector.observeScoresForTest = { labels, values, _ ->
                        val top = values.indices.sortedByDescending { values[it] }.take(3)
                        scores = (top + listOf("cs", "en", "sk", "sl", "pl").map(labels::indexOf)).distinct()
                            .joinToString(",") { "${labels[it]}:${values[it]}" }
                    }
                    try {
                        val route = try {
                            recognition.chooseFinalRoute(config, speech, openingRange, "cs", { window ->
                                detector.detect(window).also { label ->
                                    Log.i("SeliaSpeakQA", "paused_window case=$name phase=baseline samples=${window.size} " +
                                        "label=$label scores=$scores detector=${spec.id}")
                                }
                            }).choice.model.id
                        } catch (_: MissingLanguageRouteException) {
                            "refused"
                        }
                        val end = speech.bounds.routingStart + speech.bounds.routingSamples
                        val firstCut = clips[0].samples.size + rate
                        val secondCut = firstCut + clips[1].samples.size + rate
                        val cuts = listOf(speech.bounds.routingStart, firstCut, secondCut, end)
                        val search = speech.bounds.routingStart + 2 * rate until end - 2 * rate
                        val anchor = gate.languagePauseMidpoint(pcm, rate, search, caller::ensureActive)
                        val before = anchor?.let { gate.languagePauseMidpoint(pcm, rate, search.first until it - 2 * rate, caller::ensureActive) }
                        val after = anchor?.let { gate.languagePauseMidpoint(pcm, rate, it + 2 * rate..search.last, caller::ensureActive) }
                        Log.i("SeliaSpeakQA", "paused_window case=$name route=$route extent=${speech.bounds.routingSamples} " +
                            "cuts=$firstCut,$secondCut detected_pauses=$before,$anchor,$after detector=${spec.id}")
                        for ((index, span) in cuts.zipWithNext { start, stop -> start until stop }.withIndex()) {
                            val part = checkNotNull(gate.findSpeechRange(pcm, rate, startInclusive = span.first,
                                endExclusive = span.last + 1, checkpoint = caller::ensureActive))
                            val voiced = supportsSpeechRetry(context.assets, pcm, part.audio, requireValidScore = true,
                                requireSustainedSpeech = true, checkpoint = caller::ensureActive)
                            val start = part.audio.first
                            val stop = part.audio.last + 1
                            for ((window, range) in listOf("full" to part.audio,
                                "head" to (start until minOf(start + 2 * rate, stop)),
                                "tail" to (maxOf(start, stop - 2 * rate) until stop),
                                "head_3s" to (start until minOf(start + 3 * rate, stop)))) {
                                val input = pcm.copyOfRange(range.first, range.last + 1)
                                val detectStart = SystemClock.elapsedRealtime()
                                val label = detector.detect(input)
                                Log.i("SeliaSpeakQA", "paused_window case=$name phase=isolated part=${index + 1} " +
                                    "expected=${clips[index].language} window=$window span=$range voiced=$voiced label=$label " +
                                    "scores=$scores detector=${spec.id} detect_ms=${SystemClock.elapsedRealtime() - detectStart}")
                            }
                        }
                    } finally {
                        VoxLinguaDetector.observeScoresForTest = null
                    }
                }
            }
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
            val edits = wordEdits((first.reference + last.reference).joinToString(" "), replay)
            Log.i("SeliaSpeakQA", "mixed_clause_replay case=$case labels=$labels matches_editor=${replay == capture.committedWords} " +
                "edits=$edits text=$replay")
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
        requiredPreviewPrefix: List<String> = emptyList(),
        onAcousticCapture: ((EditorAudioAudit) -> Unit)? = null,
        cancelPrepared: Boolean = false,
        recordNoCommit: Boolean = false,
        retryUnmatched: Boolean = false,
        cpuProfileCase: String? = null,
        profileMemory: Boolean = false,
        auditPreviewSpans: Boolean = false,
        stopAtBatchCheckpoint: String? = null,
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
        val observe: (ModelSpec, Boolean) -> Unit = { spec, reused ->
            if (spec.role == ModelRole.ASR || spec.role == ModelRole.LANGUAGE_DETECTOR) {
                verified.add(spec.id)
                if (auditStop) Log.i("SeliaSpeakQA", "editor_model_verification model=${spec.id} reused=$reused")
            }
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
        val acousticChunks = if (acoustic && auditStop && !releaseSmoke) ConcurrentLinkedQueue<ShortArray>() else null
        val sampleCallback: ((ShortArray) -> Unit)? = if (!acoustic) supply else acousticChunks?.let { chunks ->
            { chunk -> chunks.add(chunk) }
        }
        val captured = if (!releaseSmoke && (acoustic && auditStop || auditOrukeet || expectedRouteLanguage != null ||
                cancelPrepared || auditPreviewSpans)) {
            CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
        } else null
        val stopClauses = if (onAcousticCapture != null) ConcurrentLinkedQueue<Pair<IntRange, Boolean>>() else null
        val observeStopClauses = stopClauses != null || auditStop && !acoustic
        val batchChangeReached = stopAtBatchCheckpoint?.let { CompletableDeferred<Unit>() }
        val releaseBatchChange = stopAtBatchCheckpoint?.let { CountDownLatch(1) }
        var committedWords: String? = null
        if (captured != null) check(DictationRecognition.observeBatchAudioForTest == null)
        if (observeStopClauses || auditPreviewSpans) check(LocalRecognizer.observeOrukeetClauseForTest == null)
        if (auditStop && !releaseSmoke) check(DictationRecognition.observeFinalTailForTest == null)
        if (!releaseSmoke) {
            check(ModelRepository.observeVerificationForTest == null)
            ModelRepository.observeVerificationForTest = observe
        }
        try {
            if (stopAtBatchCheckpoint != null) {
                check(VoiceAccessibilityService.batchPhraseEventForTest.compareAndSet(null) { phase, _ ->
                    when (phase) {
                        stopAtBatchCheckpoint -> {
                            Log.i("SeliaSpeakQA", "editor_batch_change held=$phase")
                            checkNotNull(batchChangeReached).complete(Unit)
                            check(checkNotNull(releaseBatchChange).await(20, TimeUnit.SECONDS)) {
                                "Stop did not release the batch change"
                            }
                        }
                        "stop" -> {
                            Log.i("SeliaSpeakQA", "editor_batch_change released=$stopAtBatchCheckpoint")
                            checkNotNull(releaseBatchChange).countDown()
                        }
                    }
                })
            }
            if (auditStop && !releaseSmoke) DictationRecognition.observeFinalTailForTest = { _, _ -> }
            if (captured != null) {
                DictationRecognition.observeBatchAudioForTest = { choice, speech -> captured.complete(choice to speech) }
            }
            if (auditPreviewSpans) {
                LocalRecognizer.observeOrukeetClauseForTest = { range, blank ->
                    val phase = if (checkNotNull(captured).isCompleted) "stop" else "preview"
                    Log.i("SeliaSpeakQA", "orukeet_length_clause phase=$phase span=$range " +
                        "samples=${range.last + 1 - range.first} blank=$blank")
                }
            }
            if (sampleCallback != null) check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, sampleCallback))
            val logStart = if (cancelPrepared) System.currentTimeMillis() else 0L
            cpuProfileCase?.let { logEditorCpu(it, "record", profileMemory) }
            automation.tap(ready)
            val stop = context.getString(R.string.dictation_finish)
            automation.awaitControl(stop, editorOwner = owner, editorId = editorId)
            if (acoustic) playPublicFixture(audio)
            else withTimeout(pcm.size * 1_000L / AudioCapture.SAMPLE_RATE + 5_000) { finished.await() }
            if (batchChangeReached != null) withTimeout(5_000) { batchChangeReached.await() }
            if (cancelPrepared) {
                automation.awaitRoutingLog(logStart, "preparing model=${model.id} after Czech preview")
                automation.awaitRoutingLog(logStart, "prepared model=${model.id} language=null")
                val cancel = automation.awaitControl(context.getString(R.string.cancel_recording),
                    editorOwner = owner, editorId = editorId, editorMatches = { it.text.toString() != original })
                val cancelledAt = SystemClock.elapsedRealtime()
                automation.tap(cancel)
                automation.awaitControl(start, without = undo, editorOwner = owner, editorId = editorId, editorMatches = ::restored)
                check(captured?.isCompleted == false) { "A cancelled recording continued into final decoding" }
                Log.i("SeliaSpeakQA", "prepared_czech_fallback_cancel restored=true " +
                    "cancel_to_ready_ms=${SystemClock.elapsedRealtime() - cancelledAt}")
                return
            }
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
            if (observeStopClauses) LocalRecognizer.observeOrukeetClauseForTest = { range, blank ->
                if (!acoustic) Log.i("SeliaSpeakQA", "mixed_stop_clause span=$range blank=$blank")
                stopClauses?.add(range to blank)
            }
            val stopped = SystemClock.elapsedRealtime()
            cpuProfileCase?.let { logEditorCpu(it, "stop", profileMemory) }
            automation.tap(stopControl)
            var retried = false
            val revert = if (mixedPreview == null) {
                automation.awaitControl(undo, editorOwner = owner, editorId = editorId)
            } else {
                val title = context.getString(R.string.dictation_route_retry_title)
                val action = context.getString(if (retryUnmatched) R.string.dictation_route_retry else R.string.cancel)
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
                        val actionButton = routeDialog?.findAccessibilityNodeInfosByText(action)?.firstOrNull {
                            it.isVisibleToUser && it.isClickable && it.text?.toString().equals(action, ignoreCase = true)
                        }
                        if (auditStop) {
                            val controls = overlays.map { root ->
                                if (root == routeDialog) "route_dialog action_id=${actionButton?.viewIdResourceName} action_text=${actionButton?.text}"
                                else root.contentDescription?.toString() ?: root.className.toString()
                            }
                            if (controls != previousControls) {
                                Log.i("SeliaSpeakQA", "mixed_stop_controls elapsed_ms=${SystemClock.elapsedRealtime() - stopped} controls=$controls")
                                previousControls = controls
                            }
                        }
                        if (actionButton != null && !retried) {
                            automation.tap(actionButton)
                            if (!retryUnmatched) {
                                Log.i("SeliaSpeakQA", "mixed_editor_unmatched_route cancelled=true")
                                return@withTimeoutOrNull null
                            }
                            retried = true
                            Log.i("SeliaSpeakQA", "mixed_editor_unmatched_route retried=true")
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
            cpuProfileCase?.let { logEditorCpu(it, "editor", profileMemory) }
            if (retryUnmatched) {
                assertTrue("The fallback confirmation must appear", retried)
                assertTrue("The explicit fallback must insert an undoable transcript", revert != null)
            }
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
                if (recordNoCommit) return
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
            if (captured != null && (auditOrukeet || expectedRouteLanguage != null || auditPreviewSpans)) {
                val (choice, speech) = withTimeout(1_000) { captured.await() }
                assertEquals(model, choice.model)
                if (expectedRouteLanguage != null) assertEquals(expectedRouteLanguage, choice.language)
                if (auditOrukeet) auditManualOrukeet(context, choice, speech, words)
                if (auditPreviewSpans) {
                    check(speech.samples.size >= pcm.size && pcm.indices.all { speech.samples[it] == pcm[it] / 32_768f } &&
                        (pcm.size until speech.samples.size).all { speech.samples[it] == 0f }) {
                        "Stop did not use the replayed PCM with a silent tail"
                    }
                    Log.i("SeliaSpeakQA", "orukeet_length_pcm_match samples=${pcm.size} tail=${speech.samples.size - pcm.size}")
                }
            }
            if (mixedPreview == null) {
                if (cpuProfileCase != null) {
                    Log.i("SeliaSpeakQA", "editor_route_result case=$cpuProfileCase " +
                        "edits=${wordEdits(reference, words)} reference_words=${reference.split(' ').size} " +
                        "stop_to_editor_ms=$stopToEditorMs undo=true")
                }
                assertEquals(reference, words)
            } else {
                val edits = wordEdits(reference, words)
                Log.i("SeliaSpeakQA", "release_mixed_result edits=$edits stop_to_editor_ms=$stopToEditorMs " +
                    "undo=true verified=${verified.toSet()} preview=$mixedPreview text=$words")
                assertTrue("Expected at most $wordEditLimit word edits, got $edits", edits <= wordEditLimit)
                assertEquals("Required opening in the editor before Stop", requiredPreviewPrefix,
                    mixedPreview.split(' ').take(requiredPreviewPrefix.size))
            }
            if (preview != null) assertEquals(reference, preview)
            Log.i("SeliaSpeakQA", "manual_external model=${model.id} detector=$detector acoustic=$acoustic " +
                "after_word=$afterWord words=${words.split(' ').size} undo=true release_smoke=$releaseSmoke")
        } finally {
            if (releaseBatchChange != null) {
                releaseBatchChange.countDown()
                VoiceAccessibilityService.batchPhraseEventForTest.set(null)
            }
            if (auditStop) automation.setOnAccessibilityEventListener(null)
            if (auditStop && !releaseSmoke) DictationRecognition.observeFinalTailForTest = null
            if (sampleCallback != null) VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(sampleCallback, null)
            if (captured != null) DictationRecognition.observeBatchAudioForTest = null
            if (observeStopClauses || auditPreviewSpans) LocalRecognizer.observeOrukeetClauseForTest = null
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
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText(text(R.string.measured_accuracy_filter)).performScrollTo().assertIsSelected()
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
        val englishOption = hasText(english) and hasClickAction() and !hasSetTextAction()
        ui.waitUntil(15_000) { ui.onAllNodes(englishOption).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(englishOption).performScrollTo().performClick()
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
        search.performTextReplacement("no-such-language")
        val noMatches = hasText(text(R.string.reader_settings_no_languages))
        ui.waitUntil(15_000) { ui.onAllNodes(noMatches).fetchSemanticsNodes().isNotEmpty() }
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
        ui.activityRule.scenario.recreate()
        val english = Locale.forLanguageTag("en").getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
        ui.onNode(hasSetTextAction() and hasText(text(R.string.search_languages))).assertTextContains(english)
        val englishOption = hasText(english) and hasClickAction() and !hasSetTextAction()
        ui.waitUntil(15_000) { ui.onAllNodes(englishOption).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(englishOption).assertIsOff()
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
        ui.onNodeWithText(text(R.string.open_practice)).assertDoesNotExist()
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

    @Test fun pastedCueCannotBeSavedAsOnlyItsFirstWordOrAsDisabled() {
        openDashboard()
        val before = SpeakSettings.load(ui.activity)
        openCorrectionCue()
        val input = ui.onNode(hasSetTextAction() and hasText(text(R.string.correction_cue_phrase)))
        val save = ui.onNodeWithText(text(R.string.correction_cue_save))
        val max = SpokenCorrectionCue.MAX_LENGTH
        input.performTextReplacement("My correction")
        input.assertTextContains("My correction")
        input.performTextReplacement("a".repeat(max) + " second")
        input.assertTextContains("My correction")
        save.assertIsNotEnabled()
        ui.onNodeWithText(ui.activity.getString(R.string.correction_cue_too_long, max),
            useUnmergedTree = true).assertIsDisplayed()
        input.performTextReplacement(" ".repeat(max + 1) + "first second")
        save.assertIsEnabled()
        input.assertTextContains("first second")
        input.performTextReplacement("a".repeat(max))
        save.assertIsEnabled()
        ui.onNodeWithText(text(R.string.cancel)).performClick()
        assertEquals(before, SpeakSettings.load(ui.activity))
    }

    @Test fun correctionCueEntryRemainsReachableInLandscape() {
        openDashboard()
        val entry = ui.activity.requestedOrientation
        try {
            ui.runOnUiThread { ui.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            ui.waitUntil(8_000) {
                ui.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            openCorrectionCue()
            val input = ui.onNode(hasSetTextAction() and hasText(text(R.string.correction_cue_phrase)))
            input.performTextReplacement("Invalid!")
            input.performScrollTo().assertIsDisplayed()
            val height = input.fetchSemanticsNode().boundsInWindow.height / ui.activity.resources.displayMetrics.density
            assertTrue("Only $height dp of the cue field is reachable", height >= 48f)
            val invalid = ui.onNodeWithText(ui.activity.getString(R.string.correction_cue_invalid, SpokenCorrectionCue.MAX_LENGTH),
                useUnmergedTree = true)
            invalid.performScrollTo().assertIsDisplayed()
            input.performTextReplacement("First second")
            ui.onNodeWithText(text(R.string.correction_cue_save)).assertIsEnabled()
            ui.onNodeWithText(text(R.string.cancel)).performClick()
        } finally {
            ui.runOnUiThread { ui.activity.requestedOrientation = entry }
        }
    }

    private fun openCorrectionCue() {
        val open = hasClickAction() and
            (hasText(text(R.string.correction_cue_off)) or hasText(text(R.string.correction_cue)))
        ui.waitUntil(5_000) { ui.onAllNodes(open).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(open).performScrollTo().performClick()
    }

    @Test fun permissionsDoNotReportAnUnboundFloatingMicrophoneAsReady() {
        val connected = ServiceConnection.connected.value
        ServiceConnection.update(false)
        try {
            openDashboard()
            ui.onNode(hasText(text(R.string.permissions)) and hasClickAction()).performScrollTo().performClick()
            ui.onNode(hasText(text(R.string.floating_microphone)) and hasText(text(R.string.allowed))).assertDoesNotExist()
            if (ui.activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                val microphoneAction = if (UserSettings.microphoneDenials(ui.activity) >= 2 &&
                    !ui.activity.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
                ) R.string.open_app_settings else R.string.allow_microphone
                ui.onNode(hasText(text(microphoneAction)) and hasClickAction()).performScrollTo().assertIsEnabled()
            }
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

    // With language routing on, the same button reads "Change default speech model".
    private fun openLibrary() = ui.onNode(
        (hasText(text(R.string.choose_model)) or hasText(text(R.string.change_model)) or
            hasText(text(R.string.change_default_speech_model))) and hasClickAction(),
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
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText(text(R.string.appearance_title)).fetchSemanticsNodes().isNotEmpty()
        }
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
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString("")),
        )
    }

    private fun text(id: Int): String = ui.activity.getString(id)
}
