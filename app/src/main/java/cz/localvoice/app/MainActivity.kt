package cz.localvoice.app

import android.Manifest
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withStarted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToLong

class MainActivity : ComponentActivity() {
    private lateinit var repository: ModelRepository
    private var config by mutableStateOf(SpeakConfig())
    private var installedIds by mutableStateOf<Set<String>>(emptySet())
    private var libraryLoaded by mutableStateOf(false)
    private var libraryReadFailed by mutableStateOf(false)
    private var partialDownloads by mutableStateOf<Map<String, Long>>(emptyMap())
    private var modelErrors by mutableStateOf<Map<String, String>>(emptyMap())
    private var screen by mutableStateOf(Screen.WELCOME)
    private var introductionStep by mutableIntStateOf(0)
    private var microphoneGranted by mutableStateOf(false)
    private var microphoneDenials by mutableIntStateOf(0)
    private var accessibilityEnabled by mutableStateOf(false)
    private var disclosureAccepted by mutableStateOf(false)
    // Android 13+ blocks accessibility for apps installed from a file until App info allows restricted settings.
    private val restrictedSettingsPossible by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            packageManager.getInstallSourceInfo(packageName).installingPackageName != "com.android.vending"
    }
    private var settingsBusy by mutableStateOf(true)
    private var settingsLoaded by mutableStateOf(false)
    private var cloudEntries by mutableStateOf<Map<CloudTask, CloudSettings.Metadata>>(emptyMap())
    private var refreshingCloud by mutableStateOf(true)
    private var cloudRevision by mutableIntStateOf(0)
    private var cloudRead: Job? = null
    private val cloudListener: (CloudTask) -> Unit = { runOnUiThread { refreshCloudProfiles() } }
    private var message by mutableStateOf<String?>(null)
    private val downloads by viewModels<ModelDownloads>()
    private val readerTransfers by viewModels<ReaderTransfers>()
    private var preparingCleanupIds by mutableStateOf<Set<String>>(emptySet())
    private var libraryJob: Job? = null
    private var browserRole by mutableStateOf(ModelRole.ASR)
    private var browseLiveModels = false
    private var speechModelQueryOnOpen = ""
    private var starterLanguageOnOpen: String? = null
    private var showDisclosure by mutableStateOf(false)
    private var languageRequest by mutableStateOf<LanguageRequest?>(null)
    private var catalogSearch by mutableStateOf<ModelSearch?>(null)
    private val catalogLanguages = mutableMapOf<ModelRole, List<LanguageOption>>()
    private var setupLanguage by mutableStateOf<String?>(null)
    private var setupLanguages by mutableStateOf<List<LanguageOption>?>(null)
    private var totalRamBytes = 0L
    private var testMode by mutableStateOf(false)
    private var testModeObserver: AutoCloseable? = null
    private var practiceText by mutableStateOf("")
    private val trialCapture = AudioCapture(MODEL_TRIAL_SECONDS)
    private var trialChoice by mutableStateOf<RecognitionChoice?>(null)
    private var trialComparison by mutableStateOf<RecognitionChoice?>(null)
    private var trialState by mutableStateOf<ModelTrialState>(ModelTrialState.Ready)
    private var trialJob: Job? = null
    private var trialCaptureRelease: Job? = null

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        microphoneDenials = if (granted) 0 else (microphoneDenials + 1).coerceAtMost(2)
        UserSettings.saveMicrophoneDenials(this, microphoneDenials)
        refreshState()
        if (!granted && trialChoice != null) trialState = ModelTrialState.Failed(R.string.permission_denied_help)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        repository = ModelRepository(applicationContext)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                ModelRepository.libraryChanges.collect { refreshLibrary() }
            }
        }
        refreshSettings()
        testMode = UserSettings.testModeEnabled(this)
        screen = if (UserSettings.isOnboardingDone(this)) Screen.DASHBOARD else Screen.WELCOME
        savedInstanceState?.getString("screen")?.let { saved ->
            Screen.entries.firstOrNull { it.name == saved }?.let { screen = it }
        }
        introductionStep = savedInstanceState?.getInt("introduction_step", 0) ?: 0
        microphoneDenials = UserSettings.microphoneDenials(this)
        setupLanguage = savedInstanceState?.getString("setup_language")
        savedInstanceState?.getString("browser_role")?.let { saved ->
            ModelRole.entries.firstOrNull { it.name == saved }?.let { browserRole = it }
        }
        browseLiveModels = savedInstanceState?.getBoolean("browse_live_models") == true
        starterLanguageOnOpen = savedInstanceState?.getString("starter_language")
        val memory = ActivityManager.MemoryInfo()
        getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        totalRamBytes = memory.totalMem
        setContent {
            if (!settingsBusy && !refreshingCloud && downloads.pendingCleanupModels.isNotEmpty()) {
                LaunchedEffect(downloads.pendingCleanupModels) {
                    lifecycle.withStarted {
                        if (refreshingCloud || settingsBusy) return@withStarted
                        downloads.takeCleanupModels().firstOrNull { shouldPrepareCleanup(it) }
                            ?.let(::prepareCleanupModel)
                    }
                }
            }
            var appearance by remember { mutableStateOf(UserSettings.appearance(this@MainActivity)) }
            val dark = appearance.theme.isDark(isSystemInDarkTheme())
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).also { bars ->
                    bars.isAppearanceLightStatusBars = !dark
                    bars.isAppearanceLightNavigationBars = !dark
                }
            }
            SpeakTheme(appearance.theme) {
                val dashboardState = rememberSaveableStateHolder()
                val closePlacement = {
                    appearance = UserSettings.appearance(this@MainActivity)
                    screen = Screen.APPEARANCE
                }
                BackHandler(enabled = screen != Screen.DASHBOARD && screen != Screen.WELCOME && screen != Screen.PLACEMENT,
                    onBack = ::returnToDashboard)
                when (screen) {
                    Screen.WELCOME -> Introduction()
                    Screen.DASHBOARD -> dashboardState.SaveableStateProvider(Screen.DASHBOARD.name) { Dashboard() }
                    Screen.MODELS -> ModelBrowser()
                    Screen.READER, Screen.WELCOME_READER -> Page(getString(R.string.reader_settings_title), R.drawable.ic_read_aloud, back = true) {
                        ReaderSettingsScreen(readerTransfers, onAccess = ::reviewAccessibility, accessReady = floatingReady())
                    }
                    Screen.CLOUD -> Page(getString(R.string.cloud_settings), R.drawable.ic_cloud, back = true) {
                        CloudSettingsScreen(cloudRevision, ::openUrl)
                    }
                    Screen.PERMISSIONS -> Page(getString(R.string.permissions), R.drawable.ic_shield, back = true) { Permissions() }
                    Screen.PRACTICE -> Practice()
                    Screen.DEVELOPER_OPTIONS -> DeveloperOptions()
                    Screen.APPEARANCE -> Page(getString(R.string.appearance_title), R.drawable.ic_contrast, back = true) {
                        AppearanceSettings(appearance, onPlace = { screen = Screen.PLACEMENT }) { next ->
                            UserSettings.saveAppearance(this@MainActivity, next)
                            appearance = next
                        }
                    }
                    Screen.PLACEMENT -> MicrophonePlacement(this@MainActivity, floatingReady(),
                        onReviewAccess = ::reviewAccessibility, onClose = closePlacement)
                }
                if (showDisclosure) AccessibilityDisclosure()
                trialChoice?.let { choice -> ModelTrialDialog(choice) }
                languageRequest?.let { request -> LanguageDialog(request) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ServiceConnection.updateAppVisible(true)
        testModeObserver = UserSettings.observeTestMode(this, ::updateTestMode)
        CloudSettings.registerListener(cloudListener)
        refreshCloudProfiles()
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    override fun onPause() {
        if (trialState == ModelTrialState.Recording) closeModelTrial()
        super.onPause()
    }

    override fun onStop() {
        ServiceConnection.updateAppVisible(false)
        testModeObserver?.close()
        testModeObserver = null
        CloudSettings.unregisterListener(cloudListener)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("screen", screen.name)
        outState.putInt("introduction_step", introductionStep)
        outState.putString("setup_language", setupLanguage)
        outState.putString("browser_role", browserRole.name)
        outState.putBoolean("browse_live_models", browseLiveModels)
        outState.putString("starter_language", starterLanguageOnOpen)
        super.onSaveInstanceState(outState)
    }

    private fun refreshState() {
        if (!::repository.isInitialized) return
        microphoneGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (microphoneGranted && microphoneDenials != 0) {
            microphoneDenials = 0
            UserSettings.saveMicrophoneDenials(this, 0)
        }
        val component = ComponentName(this, VoiceAccessibilityService::class.java)
        accessibilityEnabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().splitToSequence(':').any { ComponentName.unflattenFromString(it) == component }
        disclosureAccepted = UserSettings.accessibilityDisclosureAccepted(this)
        if (!settingsBusy) refreshSettings()
    }

    private fun refreshSettings() {
        settingsBusy = true
        lifecycleScope.launch {
            try {
                config = withContext(Dispatchers.IO) { SpeakSettings.load(this@MainActivity) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                config = SpeakConfig()
                message = getString(R.string.settings_error)
            } finally {
                settingsLoaded = true
                settingsBusy = false
            }
        }
    }

    private fun returnToDashboard() {
        if (screen == Screen.READER || screen == Screen.WELCOME_READER) {
            readerTransfers.cancel()
            readerTransfers.clearFailure()
        }
        if (screen == Screen.CLOUD) refreshCloudProfiles()
        screen = if (screen == Screen.WELCOME_READER) Screen.WELCOME else Screen.DASHBOARD
    }

    private fun refreshCloudProfiles() {
        cloudRevision++
        cloudRead?.cancel()
        // Keep open editors mounted while checking whether the previous processing label is still valid.
        refreshingCloud = true
        cloudRead = lifecycleScope.launch {
            val wasCloudCleanup = cloudEntries[CloudTask.CLEANUP]?.active == true
            cloudEntries = withContext(Dispatchers.IO) {
                val store = CloudSettings(this@MainActivity)
                CloudTask.entries.associateWith(store::metadata)
            }
            refreshingCloud = false
            if (wasCloudCleanup) ModelCatalog.semanticModels.firstOrNull {
                it.id in installedIds && shouldPrepareCleanup(it)
            }?.let(::prepareCleanupModel)
        }
    }

    private fun refreshLibrary() {
        libraryJob?.cancel()
        libraryReadFailed = false
        libraryJob = lifecycleScope.launch {
            try {
                val (installed, partial) = withContext(Dispatchers.IO) {
                    val complete = mutableSetOf<String>()
                    val incomplete = mutableMapOf<String, Long>()
                    for (model in ModelCatalog.models) {
                        if (repository.isInstalled(model)) complete.add(model.id)
                        else {
                            val bytes = repository.partialDownloadBytes(model)
                            if (bytes > 0) incomplete[model.id] = bytes
                        }
                    }
                    complete to incomplete
                }
                installedIds = installed
                partialDownloads = partial
                libraryLoaded = true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Keep the last complete catalog. A failed scan cannot establish readiness.
                libraryLoaded = false
                libraryReadFailed = true
            }
        }
    }

    private fun persist(prepare: ModelSpec? = null, save: () -> SpeakConfig) {
        if (settingsBusy) return
        settingsBusy = true
        message = null
        lifecycleScope.launch {
            var reloadSettings = false
            try {
                config = withContext(Dispatchers.IO) { save() }
                if (prepare != null) prepareCleanupModel(prepare)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val changed = error is DictationSettingsChangedException
                reloadSettings = changed || error is InvalidDictationSettingsException
                message = getString(if (changed) R.string.settings_changed else R.string.settings_error)
            } finally {
                if (reloadSettings) {
                    refreshLibrary()
                    libraryJob?.join()
                    refreshSettings()
                } else settingsBusy = false
            }
        }
    }

    private fun openModels(
        role: ModelRole = ModelRole.ASR, liveOnly: Boolean = false, speechQuery: String = "",
        starterLanguage: String? = null,
    ) {
        starterLanguageOnOpen = starterLanguage
        browserRole = role
        browseLiveModels = liveOnly
        speechModelQueryOnOpen = speechQuery
        screen = Screen.MODELS
        message = null
        refreshLibrary()
    }

    private fun chooseModel(model: ModelSpec, direct: Boolean = false, starterLanguage: String? = null) {
        val displayed = config
        fun select(language: String?) = persist(prepare = model.takeIf { it.role == ModelRole.SEMANTIC }) {
            if (direct) SpeakSettings.useCatalogModelDirectly(this, displayed, model, language)
            else SpeakSettings.selectCatalogModel(this, model, language)
        }
        if (starterLanguage != null && !direct && displayed.activeModelId == null &&
            model.role == ModelRole.ASR && starterLanguage in model.languages) {
            persist { SpeakSettings.selectFirstModel(this, displayed, model, starterLanguage) }
        } else if (model.role == ModelRole.ASR && !model.autoLanguage &&
            SpeakSettings.suggestedModelLanguage(model, displayed.language) == null) {
            languageRequest = LanguageRequest(model.languages, null, false, onPick = ::select)
        } else {
            select(null)
        }
    }

    private fun openModelTrial(model: ModelSpec, language: String?) {
        val hint = (language ?: config.language).takeIf { model.manualLanguage && it in model.languages }
            ?: if (model.autoLanguage) null else model.languages.singleOrNull()
        if (!model.autoLanguage && hint == null) {
            languageRequest = LanguageRequest(model.languages, null, false, fromModelTrial = true) {
                trialChoice = RecognitionChoice(model, it)
            }
        } else trialChoice = RecognitionChoice(model, hint)
    }

    private fun startModelTrial(choice: RecognitionChoice) {
        if (trialChoice !== choice || trialState == ModelTrialState.Recording || trialState == ModelTrialState.Processing) return
        if (listOfNotNull(choice, trialComparison).any { !repository.isInstalled(it.model) }) {
            trialState = ModelTrialState.Failed(R.string.model_trial_verify_failed)
            refreshLibrary()
            return
        }
        if (!microphoneGranted) {
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (trialJob?.isCompleted == false || trialCaptureRelease?.isCompleted == false) {
            trialState = ModelTrialState.Failed(R.string.model_trial_finishing)
            return
        }
        try {
            trialCapture.start(this, lifecycleScope) { finishModelTrial(choice) }
            trialState = ModelTrialState.Recording
        } catch (_: MicrophoneInUseException) {
            trialState = ModelTrialState.Failed(R.string.model_trial_mic_busy)
        } catch (_: Exception) {
            trialState = ModelTrialState.Failed(R.string.dictation_microphone_failed)
        }
    }

    private fun finishModelTrial(choice: RecognitionChoice) {
        if (trialChoice !== choice || trialState != ModelTrialState.Recording) return
        val choices = listOfNotNull(choice, trialComparison)
        val stoppedAt = SystemClock.elapsedRealtime()
        trialState = ModelTrialState.Processing
        trialJob = lifecycleScope.launch {
            val result = try {
                val samples = trialCapture.stop()
                val speech = prepareModelTrial(this@MainActivity, samples)
                val outputs = choices.map { selected ->
                    val started = if (choices.size == 1) stoppedAt else SystemClock.elapsedRealtime()
                    selected to recognizeTrial(selected, speech, started)
                }
                val singleFailure = outputs.singleOrNull()?.second as? ModelTrialResult.Failed
                if (singleFailure != null) ModelTrialState.Failed(singleFailure.message)
                else ModelTrialState.Completed(samples.size * 1_000L / AudioCapture.SAMPLE_RATE, outputs)
            } catch (error: CancellationException) {
                throw error
            } catch (_: MicrophoneSilencedException) {
                ModelTrialState.Failed(R.string.microphone_silenced)
            } catch (_: IllegalArgumentException) {
                ModelTrialState.Failed(R.string.no_speech_detected)
            } catch (_: Exception) {
                ModelTrialState.Failed(R.string.model_trial_failed)
            }
            if (trialChoice === choice) trialState = result
        }
    }

    private suspend fun recognizeTrial(choice: RecognitionChoice, speech: CapturedSpeech, started: Long): ModelTrialResult =
        try {
            val text = transcribeModelTrial(this, choice, speech).text
            if (text.isBlank()) ModelTrialResult.Failed(R.string.dictation_no_words)
            else ModelTrialResult.Transcript(text, SystemClock.elapsedRealtime() - started)
        } catch (error: CancellationException) {
            throw error
        } catch (_: IllegalArgumentException) {
            ModelTrialResult.Failed(R.string.no_speech_detected)
        } catch (_: ModelIntegrityException) {
            refreshLibrary()
            ModelTrialResult.Failed(R.string.model_trial_verify_failed)
        } catch (_: Exception) {
            ModelTrialResult.Failed(R.string.model_trial_failed)
        }

    private fun closeModelTrial() {
        trialChoice = null
        trialComparison = null
        trialState = ModelTrialState.Ready
        if (languageRequest?.fromModelTrial == true) languageRequest = null
        trialJob?.cancel()
        trialCapture.cancel()?.let { trialCaptureRelease = it }
    }

    private fun updateTestMode(enabled: Boolean) {
        if (testMode == enabled) return
        testMode = enabled
        if (!enabled) {
            practiceText = ""
            if (screen == Screen.PRACTICE) screen = Screen.DASHBOARD
        }
    }

    private fun stopUsing(model: ModelSpec) = persist {
        SpeakSettings.stopUsingModel(this@MainActivity, model.id)
    }

    private fun download(model: ModelSpec) {
        modelErrors = modelErrors - model.id
        downloads.start(repository, model, partialDownloads[model.id] ?: 0L)
    }

    private fun downloadError(model: ModelSpec): String? {
        val failure = if (model.id in installedIds) null else downloads.failure(model.id)
        if (failure == null) return modelErrors[model.id]
        return failure.missingBytes?.let {
            getString(R.string.download_storage_error, model.name, (it + 999_999L) / 1_000_000L)
        } ?: getString(R.string.download_error, model.name)
    }

    private fun shouldPrepareCleanup(model: ModelSpec): Boolean =
        config.semanticEnabled && config.semanticModelId == model.id &&
            cloudEntries[CloudTask.CLEANUP]?.let { !it.active && !it.unreadable } == true

    // The first GPU initialization compiles kernels into the model cache. Gemma 4 E2B took about 60 s on
    // the Huawei, later starts about 6 s. Doing it here keeps that wait out of the first dictation.
    private fun prepareCleanupModel(model: ModelSpec) {
        if (model.id in preparingCleanupIds) return
        preparingCleanupIds = preparingCleanupIds + model.id
        lifecycleScope.launch {
            var failed = false
            try {
                // The dashboard can stop while waiting for the engine slot or the model hash, and a speech engine
                // that cannot share memory with this model can be open in split screen.
                while (true) {
                    lifecycle.withStarted {}
                    cloudRead?.join()
                    val seen = NativeModelGate.version
                    var blocked = false
                    val finished = SemanticEngine.processWork.withLock {
                        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@withLock false
                        if (refreshingCloud) return@withLock false
                        if (!shouldPrepareCleanup(model)) return@withLock true
                        val lease = repository.acquireVerified(model)
                        failed = lease == null
                        lease?.use {
                            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@withLock false
                            if (refreshingCloud) return@withLock false
                            if (!shouldPrepareCleanup(model)) return@withLock true
                            if (!NativeModelGate.tryReserveCleanup(model, totalRamBytes)) {
                                blocked = true
                                return@withLock false
                            }
                            try {
                                SemanticEngine(applicationContext, model).use { it.prepare() }
                            } finally {
                                NativeModelGate.releaseCleanup()
                            }
                        }
                        true
                    }
                    if (finished) break
                    if (blocked) NativeModelGate.awaitChangeFrom(seen)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
            } finally {
                preparingCleanupIds = preparingCleanupIds - model.id
                if (failed) {
                    modelErrors = modelErrors + (model.id to getString(R.string.cleanup_prepare_failed, model.name))
                    refreshLibrary()
                }
            }
        }
    }

    private fun remove(model: ModelSpec) {
        if (settingsBusy) return
        settingsBusy = true
        downloads.clearFailure(model.id)
        modelErrors = modelErrors - model.id
        lifecycleScope.launch {
            try {
                repository.delete(model)
                installedIds = installedIds - model.id
                partialDownloads = partialDownloads - model.id
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                modelErrors = modelErrors + (model.id to getString(R.string.remove_error))
            } finally {
                settingsBusy = false
                refreshLibrary()
            }
        }
    }

    @Composable
    private fun Introduction() {
        var animateStep by remember { mutableStateOf(false) }
        val back = {
            animateStep = true
            introductionStep = 0
        }
        BackHandler(enabled = introductionStep != 0, onBack = back)
        key(introductionStep) {
            Page(getString(R.string.app_name), R.drawable.ic_waveform) {
                val forward = introductionStep != 0
                val motion = if (animateStep) Modifier.setupStepEntrance(forward) else Modifier
                Column(motion.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (forward) IntroductionPermissions(back)
                    else {
                        Heading(getString(R.string.introduction_title), MaterialTheme.typography.headlineLarge)
                        Text(getString(R.string.introduction_body))
                        Text(getString(R.string.introduction_steps), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Primary(getString(R.string.continue_setup), R.drawable.ic_play) {
                            animateStep = true
                            introductionStep = 1
                        }
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        Heading(getString(R.string.reader_settings_title), icon = R.drawable.ic_read_aloud)
                        Text(getString(R.string.setup_reader_help), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Secondary(getString(R.string.setup_reader_action), R.drawable.ic_read_aloud) {
                            screen = Screen.WELCOME_READER
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun IntroductionPermissions(back: () -> Unit) {
        Heading(getString(R.string.setup_title), MaterialTheme.typography.headlineMedium)
        Permissions()
        val openDashboard: () -> Unit = openDashboard@{
            if (settingsBusy) return@openDashboard
            settingsBusy = true
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        UserSettings.save(this@MainActivity, UserSettings.load(this@MainActivity))
                    }
                    screen = Screen.DASHBOARD
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    message = getString(R.string.settings_error)
                } finally {
                    settingsBusy = false
                }
            }
        }
        // The filled button marks the next step: the dashboard only after setup is complete.
        if (microphoneGranted && floatingReady()) {
            Primary(getString(R.string.open_dashboard), R.drawable.ic_home, !settingsBusy, openDashboard)
        } else Secondary(getString(R.string.open_dashboard), R.drawable.ic_home, !settingsBusy, openDashboard)
        TextButton(onClick = back) { IconLabel(getString(R.string.back), R.drawable.ic_back) }
    }

    // Android can list the service as enabled while it is still unbound, so only the bound service counts as ready.
    @Composable
    private fun floatingReady(): Boolean {
        val serviceConnected by ServiceConnection.connected.collectAsState()
        return accessibilityEnabled && disclosureAccepted && serviceConnected
    }

    @Composable
    private fun readiness(): DictationReadiness? {
        val connected by ServiceConnection.connected.collectAsState()
        if (!libraryLoaded || !settingsLoaded || cloudEntries.isEmpty()) return null
        return dictationReadiness(config, installedIds, cloudEntries, microphoneGranted,
            accessibilityEnabled && disclosureAccepted, connected)
    }

    private fun followStep(state: DictationReadiness) {
        when (state.step) {
            DictationStep.CLOUD -> screen = Screen.CLOUD
            DictationStep.MODEL -> openModels()
            DictationStep.MICROPHONE -> requestMicrophone()
            DictationStep.ACCESS, DictationStep.DISCONNECTED -> reviewAccessibility()
            DictationStep.DETECTOR -> openModels(ModelRole.LANGUAGE_DETECTOR)
            DictationStep.ROUTE -> openModels(speechQuery = ModelCatalog.byId(state.missingRouteId)?.name.orEmpty())
            DictationStep.CLEANUP -> openModels(ModelRole.SEMANTIC)
            DictationStep.PAUSED -> persist { SpeakSettings.setDictationEnabled(this, true) }
            DictationStep.READY -> screen = Screen.PRACTICE
        }
    }

    private fun needsMicrophoneSettings() =
        microphoneDenials >= 2 && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)

    private fun requestMicrophone() {
        if (needsMicrophoneSettings()) openAppDetails() else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun stepAction(step: DictationStep): String =
        getString(if (step == DictationStep.MICROPHONE && needsMicrophoneSettings()) R.string.open_app_settings else step.action)

    private fun processingLabel(): String {
        if (refreshingCloud) return getString(R.string.setup_checking)
        val cloudSpeech = cloudEntries[CloudTask.TRANSCRIPTION]?.active == true
        val cloudCleanup = cloudEntries[CloudTask.CLEANUP]?.active == true
        return getString(when {
            cloudSpeech && cloudCleanup -> R.string.processing_cloud_both
            cloudSpeech -> R.string.processing_cloud_audio
            cloudCleanup -> R.string.processing_cloud_text
            else -> R.string.processing_local
        })
    }

    @Composable
    private fun SetupStatus() {
        if (libraryReadFailed) {
            Text(getString(R.string.library_read_error), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = ::refreshLibrary, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(getString(R.string.retry_library))
            }
        } else {
            Text(getString(R.string.setup_checking))
        }
    }

    @Composable
    private fun FirstModelSetup() {
        val code = (setupLanguage ?: config.language ?: resources.configuration.locales[0].language)
            .takeIf { it in ModelCatalog.languages }
        val model = remember(code, installedIds) { code?.let { starterModel(it, installedIds, totalRamBytes) } }
        FirstSpeechModel(
            language = code?.let(::languageName),
            model = model,
            installed = model != null && model.id in installedIds,
            progress = model?.let { downloads[it.id] },
            partial = model?.let { partialDownloads[it.id] },
            error = model?.let(::downloadError),
            enabled = !settingsBusy && !refreshingCloud,
            formatSize = ::size,
            onLanguage = {
                languageRequest = LanguageRequest(ModelCatalog.languages, code, false) { setupLanguage = it }
            },
            onDownload = ::download,
            onCancel = { downloads.cancel(it.id) },
            onSelect = { selected ->
                val displayed = config
                persist { SpeakSettings.selectFirstModel(this, displayed, selected, requireNotNull(code)) }
            },
            // A suggested device language is not a request to filter the entire catalog.
            onBrowse = { openModels(starterLanguage = setupLanguage) },
        )
        if (code != null && model != null) {
            if (model.benchmarks.none { it.language == code }) {
                Text(getString(R.string.starter_unmeasured), style = MaterialTheme.typography.bodySmall)
            }
            val measured = remember(code, totalRamBytes) { measuredStarter(code, totalRamBytes) }
            if (measured != null && measured.id != model.id && downloads[model.id] == null) {
                TextButton(onClick = { openModels(speechQuery = measured.name, starterLanguage = code) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(getString(R.string.measured_alternative, measured.name, size(measured.totalBytes)))
                }
            }
        }
    }

    @Composable
    private fun ReaderAction() {
        Secondary(getString(R.string.reader_settings_title), R.drawable.ic_read_aloud) { screen = Screen.READER }
    }

    @Composable
    private fun Dashboard() {
        val active = ModelCatalog.byId(config.activeModelId)
        val state = readiness()
        val cloudSpeech = cloudEntries[CloudTask.TRANSCRIPTION]?.activeProfile
        var advanced by rememberSaveable { mutableStateOf(false) }
        Page(getString(R.string.app_name), R.drawable.ic_waveform) {
            if (state == null) {
                SetupStatus()
                if (settingsLoaded && config.enabled) {
                    Secondary(getString(R.string.stop_dictation), R.drawable.ic_pause, !settingsBusy && !refreshingCloud) {
                        persist { SpeakSettings.setDictationEnabled(this@MainActivity, false) }
                    }
                }
                ReaderAction()
                Secondary(getString(R.string.permissions), R.drawable.ic_shield) { screen = Screen.PERMISSIONS }
                Secondary(getString(R.string.cloud_settings), R.drawable.ic_cloud) { screen = Screen.CLOUD }
                return@Page
            }
            val step = state.step
            val ready = step == DictationStep.READY
            val trial = active?.takeIf { cloudSpeech == null && it.id in installedIds &&
                (it.minRamBytes == null || it.minRamBytes <= totalRamBytes) }
            Section {
                DictationStatus(state, if (ready) processingLabel() else null)
                if (step == DictationStep.MODEL && active == null) FirstModelSetup()
                else Primary(stepAction(step), step.icon, !settingsBusy && !refreshingCloud) { followStep(state) }
                if (step == DictationStep.MICROPHONE && needsMicrophoneSettings()) {
                    Text(getString(R.string.permission_denied_help), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (step == DictationStep.ACCESS && !accessibilityEnabled && restrictedSettingsPossible) {
                    Text(getString(R.string.restricted_settings_help), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = ::openAppDetails, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(getString(R.string.open_app_settings))
                    }
                }
                if (trial != null && !state.floatingReady) LocalTrialAction(trial)
                if (testMode && !ready) {
                    Secondary(getString(R.string.open_practice), R.drawable.ic_keyboard) { screen = Screen.PRACTICE }
                }
                if (config.enabled && state.floatingReady) TextButton(
                    onClick = { persist { SpeakSettings.setDictationEnabled(this@MainActivity, false) } },
                    enabled = !settingsBusy && !refreshingCloud, modifier = Modifier.heightIn(min = 48.dp),
                ) { IconLabel(getString(R.string.stop_dictation), R.drawable.ic_pause) }
            }
            ReaderAction()
            SettingSwitch(R.string.writing_tools, R.string.writing_help, R.drawable.ic_edit, config.writingTools) {
                persist { SpeakSettings.setWritingTools(this@MainActivity, it) }
            }
            if (config.writingTools && config.semanticModelId !in installedIds) {
                Secondary(getString(R.string.install_semantic), R.drawable.ic_models) { openModels(ModelRole.SEMANTIC) }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextButton(onClick = { screen = Screen.PERMISSIONS }, modifier = Modifier.heightIn(min = 48.dp)) {
                    IconLabel(getString(R.string.permissions), R.drawable.ic_shield)
                }
                TextButton(onClick = { screen = Screen.APPEARANCE }, modifier = Modifier.heightIn(min = 48.dp)) {
                    IconLabel(getString(R.string.appearance_title), R.drawable.ic_contrast)
                }
            }
            if (cloudSpeech != null) Section {
                Heading(getString(R.string.cloud_transcription), icon = R.drawable.ic_waveform)
                Text(cloudSpeech.model, style = MaterialTheme.typography.titleLarge)
                Text(cloudSpeech.baseUrl)
            } else if (active != null) Section {
                val modelTitle = if (config.routingEnabled) R.string.default_speech_model else R.string.active_model
                Heading(getString(modelTitle), icon = R.drawable.ic_models)
                Text(active.name, style = MaterialTheme.typography.titleLarge)
                Text(if (config.routingEnabled) getString(R.string.routing_mode)
                    else config.language?.let(::languageName) ?: getString(R.string.automatic_language))
                val mode = modeText(active)
                Text(getString(mode), color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (mode) {
                    R.string.mode_batch -> {
                        if (config.routingEnabled) Text(getString(R.string.live_preview_route_needed),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { openModels(liveOnly = true) }) {
                            IconLabel(getString(R.string.browse_live_models), R.drawable.ic_waveform)
                        }
                    }
                    R.string.mode_live_off -> TextButton(
                        enabled = !settingsBusy,
                        onClick = { persist { SpeakSettings.setLivePreview(this@MainActivity, true) } },
                    ) { IconLabel(getString(R.string.enable_live_preview), R.drawable.ic_waveform) }
                }
                Text(getString(R.string.installed_count, installedIds.count { ModelCatalog.byId(it)?.role == ModelRole.ASR }),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                if (trial != null && state.floatingReady) LocalTrialAction(trial)
                if (config.routingEnabled || active.id in installedIds) {
                    val changeModel = if (config.routingEnabled) R.string.change_default_speech_model else R.string.change_model
                    Secondary(getString(changeModel), R.drawable.ic_models) { openModels() }
                }
            }
            val cloudCleanup = cloudEntries[CloudTask.CLEANUP]?.activeProfile
            if (cloudCleanup != null) Section {
                Heading(getString(R.string.cloud_cleanup), icon = R.drawable.ic_edit)
                Text(cloudCleanup.model, style = MaterialTheme.typography.titleLarge)
                Text(cloudCleanup.baseUrl)
            } else Section { TextCleanup() }
            if (step != DictationStep.CLOUD) {
                Secondary(getString(R.string.cloud_settings), R.drawable.ic_cloud) { screen = Screen.CLOUD }
            }
            Column {
                TextButton(onClick = { advanced = !advanced }, modifier = Modifier.heightIn(min = 48.dp)) {
                    IconLabel(getString(if (advanced) R.string.hide_advanced else R.string.advanced_settings),
                        if (advanced) R.drawable.ic_collapse else R.drawable.ic_settings)
                }
                ExpandDetails(advanced, 12.dp) { Section { AdvancedSettings(active) } }
            }
        }
    }

    @Composable
    private fun LocalTrialAction(model: ModelSpec) {
        TextButton(onClick = { openModelTrial(model, config.language) }, enabled = !settingsBusy,
            modifier = Modifier.heightIn(min = 48.dp)) {
            IconLabel(getString(R.string.try_local_model, model.name), R.drawable.ic_play)
        }
    }

    private fun supportsLivePreview(active: ModelSpec?): Boolean =
        if (config.routingEnabled) config.hasLivePreviewRoute { it.id in installedIds }
        else active?.directLivePreview == true

    private fun modeText(active: ModelSpec): Int =
        when {
            !supportsLivePreview(active) -> R.string.mode_batch
            !config.livePreview -> R.string.mode_live_off
            config.routingEnabled -> R.string.mode_routing_live
            active.id == ModelCatalog.ORUKEET_MODEL_ID -> R.string.mode_orukeet_preview
            else -> R.string.mode_live
        }

    @Composable
    private fun TextCleanup() {
        val installed = ModelCatalog.semanticModels.firstOrNull { it.id == config.semanticModelId && it.id in installedIds }
        var details by remember { mutableStateOf(false) }
        var cueInput by rememberSaveable { mutableStateOf<String?>(null) }
        Heading(getString(R.string.semantic_title), icon = R.drawable.ic_edit)
        if (installed != null) Text(installed.name, style = MaterialTheme.typography.titleMedium)
        if (config.semanticEnabled && config.semanticModelId == "qwen3-06b-editing") {
            Text(getString(R.string.semantic_small_limit), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall)
        }
        // A disabled switch states why it is disabled.
        SettingSwitch(R.string.enable_semantic,
            if (installed == null && !config.semanticEnabled) R.string.semantic_install_first else R.string.semantic_resource_help,
            R.drawable.ic_edit, config.semanticEnabled, installed != null || config.semanticEnabled) {
            persist(prepare = if (it) installed else null) { SpeakSettings.setTextCleanupEnabled(this, it) }
        }
        if (config.semanticEnabled && installed != null) {
            val speechIds = if (config.routingEnabled) {
                val fallback = if (config.routingAutomaticFallback) SpeakSettings.automaticFallbackModel(config) else null
                config.routes.values + listOfNotNull(fallback?.id)
            } else listOfNotNull(config.activeModelId)
            val defersCleanup = config.livePreview && speechIds.mapNotNull(ModelCatalog::byId).any { speech ->
                speech.id in installedIds && !ModelCatalog.allowsLiveCleanup(speech, installed, totalRamBytes)
            }
            Text(if (defersCleanup) getString(R.string.semantic_large_stream_after_stop, installed.name) else getString(R.string.semantic_mode),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        SettingSwitch(R.string.spoken_breaks, R.string.spoken_breaks_help, R.drawable.ic_edit,
            config.spokenLineBreaks) {
            persist { SpeakSettings.setSpokenLineBreaks(this, it) }
        }
        Secondary(getString(R.string.install_semantic), R.drawable.ic_models) { openModels(ModelRole.SEMANTIC) }
        Secondary(getString(if (config.correctionCue == null) R.string.correction_cue_off else R.string.correction_cue),
            R.drawable.ic_edit, !settingsBusy) { cueInput = config.correctionCue.orEmpty() }
        cueInput?.let { input ->
            var overLimit by rememberSaveable { mutableStateOf(false) }
            val cue = input.trim()
            val valid = !overLimit && (cue.isEmpty() || SpokenCorrectionCue.isValid(cue))
            AlertDialog(
                onDismissRequest = { cueInput = null },
                modifier = Modifier.dialogEntrance(),
                title = { Text(getString(R.string.correction_cue)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(getString(R.string.correction_cue_help))
                        OutlinedTextField(input, { next ->
                            // The IME can echo the unchanged text after we reject a long paste.
                            if (next != input) {
                                val candidate = if (next.length > SpokenCorrectionCue.MAX_LENGTH) next.trim() else next
                                overLimit = candidate.length > SpokenCorrectionCue.MAX_LENGTH
                                if (!overLimit) cueInput = candidate
                            }
                        },
                            Modifier.fillMaxWidth(), singleLine = true, isError = !valid,
                            label = { Text(getString(R.string.correction_cue_phrase)) },
                            placeholder = { Text(getString(R.string.correction_cue_example)) },
                            supportingText = if (valid) null else {
                                {
                                    val error = if (overLimit) R.string.correction_cue_too_long else R.string.correction_cue_invalid
                                    Text(getString(error, SpokenCorrectionCue.MAX_LENGTH))
                                }
                            })
                    }
                },
                confirmButton = {
                    TextButton(enabled = valid && !settingsBusy, onClick = {
                        cueInput = null
                        persist { SpeakSettings.setCorrectionCue(this, cue) }
                    }) { Text(getString(R.string.correction_cue_save)) }
                },
                dismissButton = { TextButton(onClick = { cueInput = null }) { Text(getString(R.string.cancel)) } },
            )
        }
        Column {
            TextButton(onClick = { details = !details }) {
                IconLabel(getString(if (details) R.string.hide_cleanup_details else R.string.show_cleanup_details),
                    if (details) R.drawable.ic_collapse else R.drawable.ic_info)
            }
            ExpandDetails(details, 12.dp) { Text(getString(R.string.semantic_help)) }
        }
    }

    @Composable
    private fun Practice() {
        val state = readiness()
        var overLimit by remember { mutableStateOf(false) }
        Page(getString(R.string.try_dictation), R.drawable.ic_mic, back = true) {
            if (state == null) {
                SetupStatus()
            } else if (state.step == DictationStep.READY) {
                Text(processingLabel(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(getString(R.string.practice_steps))
            } else {
                val step = state.step
                Heading(getString(step.title))
                Text(getString(step.detail))
                Primary(stepAction(step), step.icon, !settingsBusy && !refreshingCloud) { followStep(state) }
            }
            OutlinedTextField(practiceText, { next ->
                if (next.length > MAX_FIELD_CHARS) overLimit = true
                else if (next != practiceText) {
                    practiceText = next
                    overLimit = false
                }
            }, Modifier.fillMaxWidth(), enabled = state != null, minLines = 4, maxLines = 10, isError = overLimit,
                label = { Text(getString(R.string.dictation_field)) })
            if (overLimit) Text(getString(R.string.practice_too_long, MAX_FIELD_CHARS),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            Text(getString(R.string.practice_not_saved), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
            Secondary(getString(R.string.clear_test_text), R.drawable.ic_delete, practiceText.isNotEmpty()) {
                practiceText = ""
                overLimit = false
            }
            if (state?.step == DictationStep.READY) {
                if (cloudEntries[CloudTask.TRANSCRIPTION]?.active != true) {
                    ModelCatalog.byId(config.activeModelId)?.let {
                        Text(getString(modeText(it)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text(getString(R.string.practice_replace), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }

    @Composable
    private fun ModelTrialDialog(choice: RecognitionChoice) {
        val state = trialState
        val recording = state == ModelTrialState.Recording
        val processing = state == ModelTrialState.Processing
        val paired = trialComparison != null
        AlertDialog(
            modifier = Modifier.dialogEntrance(),
            onDismissRequest = ::closeModelTrial,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            icon = { SpeakIcon(R.drawable.ic_mic, 24.dp) },
            title = { Text(if (paired) getString(R.string.model_trial_comparison_title) else choice.model.name) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state !is ModelTrialState.Completed) Text(getString(
                        if (paired) R.string.model_trial_comparison_help else R.string.model_trial_help, MODEL_TRIAL_SECONDS,
                    ))
                    val label = choice.language?.let(::languageName) ?: getString(R.string.automatic_language)
                    if (choice.model.manualLanguage && (choice.model.languages.size > 1 || choice.model.autoLanguage)) {
                        TextButton(enabled = !recording && !processing, onClick = {
                            languageRequest = LanguageRequest(choice.model.languages, choice.language, choice.model.autoLanguage,
                                fromModelTrial = true) {
                                val updated = choice.copy(language = it)
                                trialChoice = updated
                                trialComparison = trialComparison?.model?.let { model -> modelTrialComparison(updated, model) }
                                trialState = ModelTrialState.Ready
                            }
                        }) { IconLabel(label, R.drawable.ic_language) }
                    } else Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    ModelTrialComparisonPicker(choice, enabled = !recording && !processing)
                    if (!microphoneGranted) {
                        TextButton(onClick = {
                            trialState = ModelTrialState.Ready
                            openAppDetails()
                        }) { IconLabel(getString(R.string.open_app_settings), R.drawable.ic_settings) }
                    }
                    when (state) {
                        ModelTrialState.Ready -> Unit
                        ModelTrialState.Recording, ModelTrialState.Processing -> {
                            Text(getString(if (recording) R.string.model_trial_listening else R.string.model_trial_processing),
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            if (processing) LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        is ModelTrialState.Completed -> ModelTrialResults(state)
                        is ModelTrialState.Failed -> Text(getString(state.message),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                if (!processing) Button(onClick = {
                    if (recording) finishModelTrial(choice) else startModelTrial(choice)
                }) {
                    IconLabel(getString(when {
                        recording -> R.string.model_trial_stop
                        !microphoneGranted -> R.string.allow_microphone
                        else -> R.string.model_trial_record
                    }), if (recording) R.drawable.ic_stop else R.drawable.ic_mic)
                }
            },
            dismissButton = {
                TextButton(onClick = ::closeModelTrial) {
                    Text(getString(if (recording || processing) R.string.cancel else R.string.model_trial_close))
                }
            },
        )
    }

    @Composable
    private fun ModelTrialComparisonPicker(choice: RecognitionChoice, enabled: Boolean) {
        val selected = trialComparison
        val compatible = ModelCatalog.asrModels.mapNotNull { model ->
            if (model.id in installedIds && (model.minRamBytes == null || model.minRamBytes <= totalRamBytes)) {
                modelTrialComparison(choice, model)
            } else null
        }
        if (selected == null && compatible.isEmpty()) return
        var selecting by remember(choice) { mutableStateOf(false) }
        fun select(option: RecognitionChoice?) {
            selecting = false
            trialComparison = option
            trialState = ModelTrialState.Ready
        }
        Box {
            Column {
                TextButton(enabled = enabled, onClick = { selecting = true }) {
                    IconLabel(selected?.let { getString(R.string.model_trial_compare_selected, it.model.name) }
                        ?: getString(R.string.model_trial_compare), R.drawable.ic_models)
                }
                selected?.language?.takeIf { it != choice.language }?.let {
                    Text(getString(R.string.model_trial_comparison_language, languageName(it)),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            DropdownMenu(expanded = selecting, onDismissRequest = { selecting = false }) {
                if (selected != null) DropdownMenuItem(
                    text = { Text(getString(R.string.model_trial_one_model)) }, onClick = { select(null) },
                )
                compatible.forEach { option ->
                    DropdownMenuItem(text = {
                        Column {
                            Text(option.model.name)
                            option.language?.takeIf { it != choice.language }?.let {
                                Text(languageName(it), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }, onClick = { select(option) })
                }
            }
        }
    }

    @Composable
    private fun ModelTrialResults(state: ModelTrialState.Completed) {
        val paired = state.outputs.size > 1
        if (paired) Text(getString(R.string.model_trial_recording_length, state.recordingMillis / 1_000.0),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        state.outputs.forEach { (choice, result) ->
            if (paired) {
                Heading(choice.model.name, MaterialTheme.typography.titleSmall)
                Text(choice.language?.let(::languageName) ?: getString(R.string.automatic_language),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when (result) {
                is ModelTrialResult.Transcript -> {
                    Text(result.text, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    val seconds = result.processingMillis / 1_000.0
                    val timing = if (paired) getString(R.string.model_trial_model_time, seconds)
                    else getString(R.string.model_trial_timing, state.recordingMillis / 1_000.0, seconds)
                    Text(timing, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                is ModelTrialResult.Failed -> Text(getString(result.message),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
        }
    }

    private fun reviewAccessibility() {
        if (disclosureAccepted) openIntent(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else showDisclosure = true
    }

    @Composable
    private fun Permissions() {
        val floatingReady = floatingReady()
        // Enabled in Android settings with the disclosure accepted, but not bound yet.
        val notRunning = accessibilityEnabled && disclosureAccepted && !floatingReady
        val reviewAccess: () -> Unit = ::reviewAccessibility
        Text(getString(R.string.permission_explanation))
        Status(getString(R.string.microphone_permission), R.drawable.ic_mic, microphoneGranted)
        if (!microphoneGranted) {
            Primary(stepAction(DictationStep.MICROPHONE), R.drawable.ic_mic, action = ::requestMicrophone)
            if (needsMicrophoneSettings()) Text(getString(R.string.permission_denied_help),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Status(getString(R.string.floating_microphone), R.drawable.ic_shield, floatingReady,
            missingText = if (notRunning) R.string.not_running else R.string.not_enabled)
        if (notRunning) Text(getString(R.string.status_service_disconnected_detail))
        // One filled button at a time: microphone first, then the floating microphone.
        if (microphoneGranted && !floatingReady) {
            Primary(getString(R.string.review_accessibility), R.drawable.ic_shield, action = reviewAccess)
        } else Secondary(getString(R.string.review_accessibility), R.drawable.ic_shield, action = reviewAccess)
        if (!accessibilityEnabled && restrictedSettingsPossible) Text(getString(R.string.restricted_settings_help),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        if (!needsMicrophoneSettings()) TextButton(onClick = ::openAppDetails) {
            IconLabel(getString(R.string.open_app_settings), R.drawable.ic_settings)
        }
    }

    @Composable
    private fun AccessibilityDisclosure() {
        var confirmed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showDisclosure = false },
            modifier = Modifier.dialogEntrance(),
            icon = { SpeakIcon(R.drawable.ic_shield, 24.dp) },
            title = { Text(getString(R.string.accessibility_disclosure_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(getString(R.string.accessibility_disclosure_field_access))
                    Text(getString(R.string.accessibility_disclosure_recording))
                    Text(getString(R.string.accessibility_disclosure_insertion))
                    Text(getString(R.string.writing_disclosure))
                    Text(getString(R.string.accessibility_disclosure_secure_fields))
                    Text(getString(R.string.reader_disclosure))
                    Text(getString(R.string.accessibility_disclosure_network))
                    // The whole row toggles, so the label is announced once and is part of the touch target.
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = confirmed, role = Role.Checkbox, onValueChange = { confirmed = it }),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(confirmed, null)
                        Text(getString(R.string.accessibility_disclosure_consent))
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = confirmed, onClick = {
                    UserSettings.acceptAccessibilityDisclosure(this)
                    disclosureAccepted = true
                    showDisclosure = false
                    openIntent(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }) { IconLabel(getString(R.string.accessibility_disclosure_continue), R.drawable.ic_check) }
            },
            dismissButton = { TextButton(onClick = { showDisclosure = false }) {
                IconLabel(getString(R.string.cancel), R.drawable.ic_close)
            } },
        )
    }

    @Composable
    private fun BilingualDictationSetup() {
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val installed = model.id in installedIds
        if (installed && config.activeModelId == model.id && !config.routingEnabled) return

        var displayed by remember { mutableStateOf<SpeakConfig?>(null) }
        val title = getString(R.string.bilingual_recording)
        Secondary(title, R.drawable.ic_language, !settingsBusy && !refreshingCloud) { displayed = config }
        displayed?.let { confirmed ->
            AlertDialog(
                onDismissRequest = { displayed = null },
                modifier = Modifier.dialogEntrance(),
                title = { Text(title) },
                text = {
                    Text(getString(if (installed) R.string.bilingual_recording_confirm else R.string.bilingual_recording_install),
                        modifier = Modifier.verticalScroll(rememberScrollState()))
                },
                confirmButton = {
                    TextButton(enabled = !settingsBusy && !refreshingCloud, onClick = {
                        displayed = null
                        if (installed) persist { SpeakSettings.useOrukeetForCzechAndEnglish(this@MainActivity, confirmed) }
                        else openModels(speechQuery = model.name)
                    }) { Text(getString(if (installed) R.string.bilingual_recording_use_orukeet else R.string.bilingual_recording_find_orukeet)) }
                },
                dismissButton = { TextButton(onClick = { displayed = null }) { Text(getString(R.string.cancel)) } },
            )
        }
    }

    @Composable
    private fun AdvancedSettings(active: ModelSpec?) {
        Heading(getString(R.string.language_mode), icon = R.drawable.ic_language)
        if (active != null) {
            Secondary(config.language?.let(::languageName) ?: getString(R.string.automatic_language), R.drawable.ic_language,
                !settingsBusy && !config.routingEnabled && active.manualLanguage) {
                languageRequest = LanguageRequest(active.languages, config.language, active.autoLanguage) { language ->
                    persist { SpeakSettings.setDictationLanguage(this, active.id, language) }
                }
            }
        } else Text(getString(R.string.choose_model_first))
        if (cloudEntries[CloudTask.TRANSCRIPTION]?.let { !it.active && !it.unreadable } == true) {
            BilingualDictationSetup()
        }
        val liveHelp = when {
            active == null || supportsLivePreview(active) -> R.string.live_preview_help
            config.routingEnabled -> R.string.live_preview_route_needed
            else -> R.string.live_preview_unsupported
        }
        SettingSwitch(R.string.live_preview, liveHelp,
            R.drawable.ic_eye, config.livePreview) { persist { SpeakSettings.setLivePreview(this, it) } }
        Secondary(getString(R.string.role_formatter), R.drawable.ic_edit) { openModels(ModelRole.FORMATTER) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Heading(getString(R.string.routing_title), icon = R.drawable.ic_route)
        Text(getString(R.string.routing_help))
        val detector = ModelCatalog.byId(config.detectorModelId)
        val detectorLanguages = detector?.takeIf { it.id in installedIds }?.languages.orEmpty()
        Text(detector?.name ?: getString(R.string.no_detector))
        Secondary(getString(R.string.choose_detector), R.drawable.ic_language) { openModels(ModelRole.LANGUAGE_DETECTOR) }
        val bilingual = SpeakSettings.czechEnglishPreset(config) { it.id in installedIds }
        if (bilingual != null) {
            Secondary(getString(R.string.add_czech_english_routes), R.drawable.ic_route, !settingsBusy) {
                persist {
                    SpeakSettings.applyCzechEnglishPreset(this@MainActivity, bilingual)
                }
            }
            Text(getString(R.string.czech_english_routes_help, bilingual.czech.name, bilingual.english.name, bilingual.detector.name),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        config.routes.toSortedMap().forEach { (language, modelId) ->
            val model = ModelCatalog.byId(modelId)
            val languageSupported = detector == null || language in detector.languages
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                    Text(getString(R.string.language_route, languageName(language), model?.name.orEmpty()))
                    if (!languageSupported) {
                        Text(getString(R.string.route_language_unsupported), color = MaterialTheme.colorScheme.error)
                    }
                    if (modelId !in installedIds) {
                        Text(getString(R.string.route_model_missing), color = MaterialTheme.colorScheme.error)
                    } else if (languageSupported) {
                        val timing = when {
                            config.livePreview && model?.streaming == true -> R.string.route_live_after_detection
                            config.livePreview && modelId == ModelCatalog.ORUKEET_MODEL_ID -> R.string.route_phrases_after_detection
                            else -> R.string.mode_after_stop
                        }
                        Text(getString(timing), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (!config.routingEnabled) {
                    TextButton(enabled = !settingsBusy,
                        onClick = { persist { SpeakSettings.editRoutes(this@MainActivity, removeLanguage = language) } }) {
                        ActionLabel(R.string.remove_route, languageName(language), R.drawable.ic_delete)
                    }
                }
            }
        }
        if (!config.routingEnabled) {
            ModelCatalog.asrModels.filter { it.id in installedIds }.forEach { model ->
                val languages = model.languages.intersect(detectorLanguages)
                if (languages.isNotEmpty()) TextButton(enabled = !settingsBusy, onClick = {
                    languageRequest = LanguageRequest(languages, null, false) { language ->
                        if (language != null) persist {
                            SpeakSettings.editRoutes(this@MainActivity, additions = mapOf(language to model.id))
                        }
                    }
                }) { IconLabel(getString(R.string.add_model_route, model.name), R.drawable.ic_add) }
            }
        }
        val canRoute = active != null && (!config.usesDefaultRoutingFallback || active.id in installedIds) &&
            config.routes.isNotEmpty() &&
            config.routes.all { (language, modelId) -> language in detectorLanguages && modelId in installedIds }
        val routingHelp = if (config.routingEnabled) R.string.routing_edit_help else R.string.routing_setup_help
        SettingSwitch(R.string.enable_routing, routingHelp, R.drawable.ic_route,
            config.routingEnabled, canRoute || config.routingEnabled) {
            persist { SpeakSettings.setRoutingEnabled(this@MainActivity, it) }
        }
        if (config.routingEnabled) RoutingFallbackSettings()
        TextButton(onClick = { screen = Screen.DEVELOPER_OPTIONS }, modifier = Modifier.heightIn(min = 48.dp)) {
            IconLabel(getString(R.string.developer_options), R.drawable.ic_settings)
        }
    }

    @Composable
    private fun RoutingFallbackSettings() {
        val fallbackId = config.routingFallbackModelId
        val fallbackEnabled = config.routingAutomaticFallback
        val fallback = SpeakSettings.automaticFallbackModel(config)
        val available = fallback != null && fallback.id in installedIds
        val options = ModelCatalog.asrModels.filter {
            it.autoLanguage && it.id in installedIds && (it.minRamBytes == null || it.minRamBytes <= totalRamBytes)
        }
        var selecting by remember { mutableStateOf(false) }
        if (available || fallbackEnabled) {
            SettingSwitch(R.string.routing_automatic_fallback, R.string.routing_automatic_fallback_help,
                R.drawable.ic_language, fallbackEnabled) { enabled ->
                persist {
                    SpeakSettings.setRoutingFallbackEnabled(this@MainActivity, enabled)
                }
            }
        }
        val canUseLanguageChangeFallback = fallback != null && available &&
            SpeakSettings.supportsLanguageChangeFallback(config, fallback) { it.id in installedIds }
        if (canUseLanguageChangeFallback || config.routingFallbackOnLanguageChange) {
            SettingSwitch(R.string.routing_fallback_on_language_change, R.string.routing_fallback_on_language_change_help,
                R.drawable.ic_language, config.routingFallbackOnLanguageChange) { enabled ->
                persist { SpeakSettings.setRoutingFallbackOnLanguageChange(this@MainActivity, enabled) }
            }
            if (!canUseLanguageChangeFallback) {
                Text(getString(R.string.routing_fallback_on_language_change_unavailable), color = MaterialTheme.colorScheme.error)
            }
        }
        if (fallback != null) {
            Text(getString(R.string.routing_selected_fallback_model, fallback.name))
            if (!available) Text(getString(R.string.route_model_missing), color = MaterialTheme.colorScheme.error)
        } else if (config.usesRoutingFallback) {
            Text(getString(R.string.routing_fallback_choose_automatic), color = MaterialTheme.colorScheme.error)
        }
        if (options.isNotEmpty() || fallbackId != null) Box {
            Secondary(getString(R.string.routing_choose_fallback_model), R.drawable.ic_models, !settingsBusy) {
                selecting = true
            }
            DropdownMenu(expanded = selecting, onDismissRequest = { selecting = false }) {
                (listOf(null) + options).forEach { model ->
                    val chosen = fallbackId == model?.id
                    DropdownMenuItem(
                        modifier = Modifier.semantics { selected = chosen },
                        text = { Text(model?.name ?: getString(R.string.routing_fallback_use_default)) },
                        trailingIcon = { if (chosen) SpeakIcon(R.drawable.ic_check) },
                        enabled = !settingsBusy,
                        onClick = {
                            selecting = false
                            persist {
                                SpeakSettings.setRoutingFallbackModel(this@MainActivity, model?.id)
                            }
                        },
                    )
                }
            }
        }
    }

    @Composable
    private fun DeveloperOptions() {
        Page(getString(R.string.developer_options), R.drawable.ic_settings, back = true) {
            Section {
                SettingSwitch(R.string.developer_test_mode, R.string.developer_test_mode_help, R.drawable.ic_mic, testMode) { enabled ->
                    UserSettings.setTestMode(this@MainActivity, enabled)
                }
            }
        }
    }

    @Composable
    private fun ModelBrowser() {
        // Keep the search on recreation, but clear hidden filters when switching roles.
        var query by rememberSaveable(browserRole) {
            mutableStateOf(if (browserRole == ModelRole.ASR) speechModelQueryOnOpen else "")
        }
        var languages by rememberSaveable(browserRole) {
            mutableStateOf(if (browserRole == ModelRole.ASR) setOfNotNull(starterLanguageOnOpen) else emptySet())
        }
        var showLanguageFilter by rememberSaveable(browserRole) { mutableStateOf(false) }
        val language = languages.singleOrNull()
        var maxBytes by rememberSaveable(browserRole) { mutableStateOf<Long?>(null) }
        var automaticOnly by rememberSaveable(browserRole) { mutableStateOf(false) }
        var streamingOnly by rememberSaveable(browserRole) { mutableStateOf(browseLiveModels && browserRole == ModelRole.ASR) }
        var compatibleOnly by rememberSaveable(browserRole) { mutableStateOf(false) }
        var measuredOnly by rememberSaveable(browserRole) { mutableStateOf(false) }
        var sort by rememberSaveable(browserRole) { mutableStateOf(ModelSort.SIZE) }
        var filtersExpanded by rememberSaveable(browserRole) { mutableStateOf(browseLiveModels && browserRole == ModelRole.ASR) }
        var installedOnly by rememberSaveable(browserRole) { mutableStateOf(false) }
        val search = query.trim()
        val preparingSearch = search.isNotEmpty() && catalogSearch == null
        if (preparingSearch) LaunchedEffect(Unit) {
            catalogSearch = withContext(Dispatchers.Default) {
                ModelSearch(ModelCatalog.models, resources.configuration.locales[0])
            }
        }
        val searchResults = remember(catalogSearch, search) {
            if (search.isEmpty()) null else catalogSearch?.matchingIds(search).orEmpty()
        }
        val matching = ModelCatalog.models.filter { model ->
            model.role == browserRole && languages.all { it in model.languages || it in model.languageVariants } &&
                (!installedOnly || model.id in installedIds) &&
                (maxBytes == null || model.totalBytes <= requireNotNull(maxBytes)) &&
                (!automaticOnly || model.autoLanguage) &&
                (!streamingOnly || model.directLivePreview) &&
                (!measuredOnly || model.benchmarks.any { languages.isEmpty() || it.language in languages }) &&
                (!compatibleOnly || model.minRamBytes == null || model.minRamBytes <= totalRamBytes) &&
                (searchResults == null || model.id in searchResults)
        }
        val errorComparison = language?.let { comparableBenchmarks(matching, it) }.orEmpty()
        val speedComparison = language?.let { comparableDecodeBenchmarks(matching, it) }.orEmpty()
        val effectiveSort = when {
            sort == ModelSort.ERROR && errorComparison.isNotEmpty() -> ModelSort.ERROR
            sort == ModelSort.SPEED && speedComparison.isNotEmpty() -> ModelSort.SPEED
            else -> ModelSort.SIZE
        }
        val ranking = if (effectiveSort == ModelSort.SPEED) speedComparison else errorComparison
        // Recommend for the filtered language, else the dictation language, else the phone language, among the
        // models the filters leave visible, so hiding the overall winner still recommends the best visible one.
        val recommendationLanguage = language ?: config.language ?: resources.configuration.locales[0].language
        val recommendedId = when (browserRole) {
            ModelRole.ASR -> recommendedSpeechModel(matching, recommendationLanguage)
            ModelRole.SEMANTIC -> ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID
            else -> null
        }
        val visible = when (effectiveSort) {
            ModelSort.SIZE -> matching.sortedBy(ModelSpec::totalBytes)
            ModelSort.ERROR -> matching.sortedBy { ranking[it.id]?.errorRate ?: Double.POSITIVE_INFINITY }
            ModelSort.SPEED ->
                matching.sortedBy { ranking[it.id]?.decodeSpeed?.secondsPer30Seconds ?: Double.POSITIVE_INFINITY }
        }
        if (showLanguageFilter) {
            CatalogLanguageDialog(browserRole, languages, onDismiss = { showLanguageFilter = false }) { selected ->
                languages = selected
                showLanguageFilter = false
            }
        }
        Scaffold { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).safeDrawingPadding()
                .readableWidth().padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { screen = Screen.DASHBOARD }) { IconLabel(getString(R.string.back), R.drawable.ic_back) }
                    val title = when (browserRole) {
                        ModelRole.LANGUAGE_DETECTOR -> R.string.choose_detector
                        ModelRole.FORMATTER -> R.string.role_formatter
                        else -> R.string.models
                    }
                    Heading(getString(title),
                        MaterialTheme.typography.headlineMedium, R.drawable.ic_models)
                } }
                // Lazy items stack their children without spacing, so the controls share one spaced column.
                item { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The two catalogs share one row; long labels wrap inside their half.
                    if (browserRole == ModelRole.ASR || browserRole == ModelRole.SEMANTIC) {
                        val roles = listOf(ModelRole.ASR, ModelRole.SEMANTIC)
                        // Both halves take the height of the taller label when large text wraps one of them.
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            roles.forEachIndexed { index, role ->
                                SegmentedButton(browserRole == role, onClick = {
                                    browserRole = role
                                    message = null
                                }, shape = SegmentedButtonDefaults.itemShape(index, roles.size), modifier = Modifier.fillMaxHeight(),
                                    // The fill marks the selected half; icons left too little room for the labels.
                                    icon = {}) {
                                    // The inset keeps a label that fills its half off the divider; longer labels wrap.
                                    Text(roleName(role), Modifier.padding(horizontal = 4.dp), textAlign = TextAlign.Center)
                                }
                            }
                        }
                    }
                    OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true,
                        leadingIcon = { SpeakIcon(R.drawable.ic_search) }, label = { Text(getString(R.string.search_models)) },
                        trailingIcon = if (query.isEmpty()) null else {{
                            IconButton(onClick = { query = "" }) {
                                Icon(painterResource(R.drawable.ic_close), getString(R.string.model_search_clear))
                            }
                        }})
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CatalogChip(getString(R.string.all_models), R.drawable.ic_models, !installedOnly) { installedOnly = false }
                        CatalogChip(getString(R.string.installed_filter), R.drawable.ic_check, installedOnly) { installedOnly = true }
                    }
                    Column {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (browserRole != ModelRole.SEMANTIC) {
                                val label = when (languages.size) {
                                    0 -> getString(R.string.all_languages)
                                    1 -> languageName(requireNotNull(language))
                                    else -> getString(R.string.language_count, languages.size)
                                }
                                TextButton(modifier = Modifier.weight(1f).semantics {
                                    if (languages.size > 1) stateDescription = languages.joinToString(", ", transform = ::languageName)
                                }, onClick = { showLanguageFilter = true }) { IconLabel(label, R.drawable.ic_language) }
                            }
                            TextButton(modifier = if (browserRole == ModelRole.SEMANTIC) Modifier else Modifier.weight(1f),
                                onClick = { filtersExpanded = !filtersExpanded }) {
                                IconLabel(getString(if (filtersExpanded) R.string.hide_model_filters else R.string.model_filters),
                                    if (filtersExpanded) R.drawable.ic_collapse else R.drawable.ic_settings)
                            }
                        }
                        ExpandDetails(filtersExpanded, 8.dp) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(null, 200_000_000L, 600_000_000L, 2_000_000_000L).forEach { limit ->
                                    CatalogChip(limit?.let { getString(R.string.up_to_size, size(it)) } ?: getString(R.string.any_size),
                                        R.drawable.ic_download, maxBytes == limit) { maxBytes = limit }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (browserRole == ModelRole.ASR) {
                                    if (ModelCatalog.asrModels.any { it.benchmarks.isNotEmpty() }) {
                                        CatalogChip(getString(R.string.measured_accuracy_filter), R.drawable.ic_check, measuredOnly) {
                                            measuredOnly = !measuredOnly
                                        }
                                    }
                                    CatalogChip(getString(R.string.automatic_filter), R.drawable.ic_language, automaticOnly) {
                                        automaticOnly = !automaticOnly
                                    }
                                    CatalogChip(getString(R.string.streaming_filter), R.drawable.ic_waveform, streamingOnly) {
                                        streamingOnly = !streamingOnly
                                    }
                                }
                                // The filter has no effect until a model in this role declares measured RAM.
                                if (ModelCatalog.models.any { it.role == browserRole && it.minRamBytes != null }) {
                                    CatalogChip(getString(R.string.compatible_filter), R.drawable.ic_shield, compatibleOnly) {
                                        compatibleOnly = !compatibleOnly
                                    }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CatalogChip(getString(R.string.sort_size), R.drawable.ic_sort, effectiveSort == ModelSort.SIZE) {
                                    sort = ModelSort.SIZE
                                }
                                if (browserRole == ModelRole.ASR) {
                                    CatalogChip(getString(R.string.sort_error), R.drawable.ic_sort, effectiveSort == ModelSort.ERROR,
                                        enabled = errorComparison.isNotEmpty()) { sort = ModelSort.ERROR }
                                    CatalogChip(getString(R.string.sort_speed), R.drawable.ic_sort, effectiveSort == ModelSort.SPEED,
                                        enabled = speedComparison.isNotEmpty()) { sort = ModelSort.SPEED }
                                }
                            }
                            if (browserRole == ModelRole.ASR) {
                                Text(getString(R.string.error_comparison_help),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                Text(getString(R.string.grade_scale_help),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    // The count sits right above the results and is announced when filters change it.
                    Text(if (preparingSearch) getString(R.string.preparing_model_search) else getString(R.string.model_results_count, visible.size),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    ErrorMessage()
                    if (visible.isEmpty() && !preparingSearch) Text(getString(when {
                        measuredOnly -> R.string.no_measured_matches
                        installedOnly -> R.string.no_installed_matches
                        else -> R.string.no_matching_models
                    }))
                } }
                val firstUnranked = if (effectiveSort != ModelSort.SIZE) visible.firstOrNull { it.id !in ranking }?.id else null
                items(visible, key = ModelSpec::id) { model ->
                    if (model.id == firstUnranked) {
                        Heading(getString(R.string.other_model_measurements), MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(12.dp))
                    }
                    ModelRow(model, languages, ranking[model.id], recommendation = when {
                        model.id != recommendedId -> null
                        model.role == ModelRole.SEMANTIC -> getString(R.string.recommended_cleanup)
                        else -> getString(R.string.recommended_for, languageName(recommendationLanguage))
                    })
                }
                item { PolicyLink() }
            }
        }
    }

    @Composable
    private fun ModelRow(model: ModelSpec, languages: Set<String>, comparisonResult: ModelBenchmark?, recommendation: String? = null) {
        val language = languages.singleOrNull()
        val installed = model.id in installedIds
        val selected = when (model.role) {
            ModelRole.ASR -> config.activeModelId == model.id
            ModelRole.LANGUAGE_DETECTOR -> config.detectorModelId == model.id
            ModelRole.SEMANTIC -> installed && config.semanticEnabled && config.semanticModelId == model.id
            ModelRole.FORMATTER -> installed
        }
        val used = config.references(model.id)
        val partial = partialDownloads[model.id]
        val progress = downloads[model.id]
        val memoryFits = model.minRamBytes == null || model.minRamBytes <= totalRamBytes
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HorizontalDivider()
            Heading(model.name, MaterialTheme.typography.titleMedium, roleIcon(model.role))
            if (recommendation != null) {
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primaryContainer) {
                    Text(recommendation, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.labelLarge)
                }
            }
            val results = model.benchmarks.filter { languages.isEmpty() || it.language in languages }
            if (model.role == ModelRole.ASR) {
                val appLanguage = resources.configuration.locales[0].toLanguageTag().substringBefore('-')
                val headlines = if (languages.size > 1) {
                    languages.mapNotNull { code -> headlineBenchmark(results.filter { it.language == code }, code, emptyList()) }
                } else listOfNotNull(comparisonResult ?: headlineBenchmark(results, language, listOfNotNull(config.language, appLanguage)))
                headlines.forEach { GradeLine(it) }
                if (headlines.isEmpty()) Text(getString(R.string.error_unmeasured), color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium)
            }
            val summary = buildList {
                add(getString(R.string.download_size, size(model.totalBytes)))
                val shownLanguage = language ?: model.languages.singleOrNull()
                if (shownLanguage != null) add(languageName(shownLanguage))
                else if (model.languages.isNotEmpty()) add(getString(R.string.language_count, model.languages.size))
                if (model.role == ModelRole.ASR) add(getString(when {
                    model.streaming -> R.string.streaming_filter
                    model.directLivePreview -> R.string.mode_phrase_preview
                    else -> R.string.mode_after_stop
                }))
            }
            Text(summary.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
            ModelCatalog.slowLiveTextFactor[model.id]?.let { factor ->
                Text(getString(R.string.live_text_too_slow,
                    String.format(resources.configuration.locales[0], "%.1f", factor), ModelCatalog.MEMORY_DEVICE),
                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            if (model.role == ModelRole.FORMATTER) Text(getString(R.string.formatter_help),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            if (model.id == "qwen3-06b-editing") Text(getString(R.string.semantic_small_limit),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            downloadError(model)?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
            if (!memoryFits) Text(getString(R.string.memory_incompatible), color = MaterialTheme.colorScheme.error)
            if (model.id in preparingCleanupIds) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(getString(R.string.preparing_cleanup_model), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (progress != null) {
                LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                Text(getString(R.string.download_progress, size(progress.complete), size(progress.total)), fontFamily = FontFamily.Monospace)
                OutlinedButton(onClick = { downloads.cancel(model.id) }) {
                    ActionLabel(R.string.cancel_download, model.name, R.drawable.ic_close)
                }
            } else if (installed) {
                val routedDefault = model.role == ModelRole.ASR && config.routingEnabled
                val selectLabel = when {
                    routedDefault && selected -> R.string.default_speech_model
                    routedDefault -> R.string.select_default_model
                    selected -> R.string.model_selected
                    else -> R.string.select_model
                }
                val select: @Composable (Modifier) -> Unit = { modifier ->
                    Button(onClick = {
                        chooseModel(model, starterLanguage = language?.takeIf { it == starterLanguageOnOpen })
                    }, enabled = !selected && !settingsBusy && memoryFits,
                        modifier = modifier.heightIn(min = 48.dp)) {
                        ActionLabel(selectLabel, model.name, R.drawable.ic_check)
                    }
                }
                val remove: @Composable (Modifier) -> Unit = { modifier ->
                    TextButton(onClick = { remove(model) }, enabled = !used && !settingsBusy && model.id !in preparingCleanupIds,
                        modifier = modifier.heightIn(min = 48.dp)) {
                        ActionLabel(R.string.remove_model, model.name, R.drawable.ic_delete)
                    }
                }
                if (model.role == ModelRole.FORMATTER) {
                    remove(Modifier.fillMaxWidth())
                } else BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth < 280.dp * LocalDensity.current.fontScale) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            select(Modifier.fillMaxWidth())
                            remove(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            select(Modifier.weight(1f))
                            remove(Modifier.weight(1f))
                        }
                    }
                }
                if (model.role == ModelRole.ASR) {
                    if (routedDefault && cloudEntries[CloudTask.TRANSCRIPTION]?.active != true) {
                        OutlinedButton(onClick = { chooseModel(model, direct = true) },
                            enabled = memoryFits && !settingsBusy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        ) {
                            ActionLabel(R.string.use_model_directly, model.name, R.drawable.ic_mic)
                        }
                    }
                    val focus = LocalFocusManager.current
                    val keyboard = LocalSoftwareKeyboardController.current
                    OutlinedButton(
                        onClick = {
                            focus.clearFocus(force = true)
                            keyboard?.hide()
                            openModelTrial(model, language)
                        },
                        enabled = memoryFits && !settingsBusy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        ActionLabel(R.string.model_trial_open, model.name, R.drawable.ic_play)
                    }
                }
            } else {
                if (partial != null) Text(getString(R.string.partial_download, size(partial), size(model.totalBytes)))
                val label = if (partial != null) R.string.resume_download else R.string.download_model
                Button(onClick = { download(model) }, enabled = memoryFits && !settingsBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    ActionLabel(label, model.name, R.drawable.ic_download)
                }
                if (partial != null) TextButton(onClick = { remove(model) }, enabled = !used && !settingsBusy) {
                    ActionLabel(R.string.discard_download, model.name, R.drawable.ic_delete)
                }
            }
            if (used) {
                Text(getString(if (model.role == ModelRole.ASR && config.routingEnabled) R.string.model_in_use
                    else R.string.model_selected_in_use),
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { stopUsing(model) }, enabled = !settingsBusy) {
                    ActionLabel(R.string.stop_using_model, model.name, R.drawable.ic_stop)
                }
            }
            if (results.isNotEmpty()) {
                var measurementsShown by rememberSaveable(model.id) { mutableStateOf(false) }
                Column {
                    TextButton(onClick = { measurementsShown = !measurementsShown }, modifier = Modifier.heightIn(min = 48.dp)) {
                        if (measurementsShown) ActionLabel(R.string.hide_measurements, model.name, R.drawable.ic_collapse)
                        else ActionLabel(R.string.show_measurements, model.name, R.drawable.ic_info)
                    }
                    ExpandDetails(measurementsShown, 12.dp) {
                        results.groupBy { it.sourceUrl to it.methodology }.forEach { (key, measurements) ->
                            measurements.forEach { result ->
                                Text(getString(R.string.benchmark_result, languageName(result.language), result.metric, result.errorRate,
                                    result.dataset), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                                result.decodeSpeed?.let { speed ->
                                    Text(decodeSpeedText(speed), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (measurements.any { it.decodeSpeed != null }) {
                                Text(getString(R.string.benchmark_speed_scope), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            Text(key.second, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { openUrl(key.first) }) {
                                val measurement = measurements.first()
                                val label = if (measurement.sourceIsDataset) R.string.benchmark_dataset else R.string.measurement_source
                                ActionLabel(label, "${model.name}, ${measurement.dataset}", R.drawable.ic_external)
                            }
                        }
                    }
                }
            }
            val measuredMemory = ModelCatalog.measuredMemoryKib[model.id]
            Text(when {
                model.minRamBytes != null -> getString(R.string.memory_requirement, size(model.minRamBytes))
                measuredMemory != null -> getString(
                    if (model.role == ModelRole.SEMANTIC) R.string.memory_measured_cleanup else R.string.memory_measured,
                    roughSize(measuredMemory * 1_024), ModelCatalog.MEMORY_DEVICE,
                )
                else -> getString(R.string.memory_unmeasured)
            }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            if (model.role == ModelRole.ASR) Text(getString(if (model.autoLanguage) R.string.automatic_supported else R.string.manual_language),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            if (model.role == ModelRole.SEMANTIC) Text(getString(R.string.semantic_mode),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Text(model.license, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { openUrl(model.sourceUrl) }) {
                ActionLabel(R.string.model_source, model.name, R.drawable.ic_document)
            }
        }
    }

    // The grade sits by the name; the line names the metric and language it came from, read as one phrase.
    @Composable
    private fun GradeLine(result: ModelBenchmark) {
        val grade = getString(R.string.grade_badge, AccuracyGrade.of(result).name)
        val metric = getString(if (result.metric == "CER") R.string.metric_cer else R.string.metric_wer)
        val measurement = getString(R.string.grade_measurement, metric, result.errorRate, languageName(result.language))
        val dataset = if (result.usesAudioFiles) getString(R.string.grade_audio_file_dataset, result.dataset) else result.dataset
        Column(Modifier.clearAndSetSemantics {
            contentDescription = getString(
                R.string.grade_description, grade, metric, result.errorRate, languageName(result.language), dataset,
            )
        }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                    Text(grade, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.labelLarge)
                }
                Text(measurement, style = MaterialTheme.typography.bodyMedium)
            }
            Text(dataset, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        result.decodeSpeed?.let { speed ->
            Text(decodeSpeedText(speed), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
    }

    private fun decodeSpeedText(speed: ModelDecodeSpeed): String =
        getString(R.string.benchmark_speed, speed.secondsPer30Seconds, speed.device)

    @Composable
    private fun CatalogLanguageDialog(
        role: ModelRole, current: Set<String>, onDismiss: () -> Unit, onApply: (Set<String>) -> Unit,
    ) {
        var query by rememberSaveable { mutableStateOf("") }
        var selected by rememberSaveable(current) { mutableStateOf(current) }
        var options by remember(role) { mutableStateOf(catalogLanguages[role]) }
        if (options == null) LaunchedEffect(role) {
            val locale = resources.configuration.locales[0]
            val prepared = withContext(Dispatchers.Default) {
                val codes = ModelCatalog.models.filter { it.role == role }
                    .flatMap { it.languages + it.languageVariants }.toSet()
                languageOptions(codes, locale)
            }
            catalogLanguages[role] = prepared
            options = prepared
        }
        val matching = remember(options, query) {
            val key = query.searchKey()
            options.orEmpty().filter { key in it.aliases }
        }
        val resultsState = key(query) { rememberLazyListState() }
        AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.safeDrawingPadding().dialogEntrance(),
            properties = DialogProperties(decorFitsSystemWindows = false),
            icon = { SpeakIcon(R.drawable.ic_language, 24.dp) },
            title = { Text(getString(R.string.catalog_choose_languages)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(getString(R.string.catalog_language_filter_help))
                    OutlinedTextField(query, { query = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true,
                        leadingIcon = { SpeakIcon(R.drawable.ic_search) }, label = { Text(getString(R.string.search_languages)) })
                    LazyColumn(Modifier.heightIn(max = 280.dp), state = resultsState) {
                        if (query.isBlank()) item {
                            TextButton(onClick = { selected = emptySet() }, enabled = selected.isNotEmpty(),
                                modifier = Modifier.fillMaxWidth()) { Text(getString(R.string.all_languages)) }
                        }
                        if (options == null) item { Text(getString(R.string.setup_languages_loading)) }
                        else if (matching.isEmpty()) item { Text(getString(R.string.reader_settings_no_languages)) }
                        items(matching, key = { it.code }) { (code, name) ->
                            val checked = code in selected
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox,
                                onValueChange = { selected = if (it) selected + code else selected - code }),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Checkbox(checked, onCheckedChange = null)
                                Text(name)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { onApply(selected) }) { Text(getString(R.string.catalog_apply_languages)) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(getString(R.string.cancel)) } },
        )
    }

    @Composable
    private fun LanguageDialog(request: LanguageRequest) {
        var query by remember(request) { mutableStateOf("") }
        val locale = resources.configuration.locales[0]
        // The first-use picker spans the entire catalog, including more than a thousand languages.
        val languageNames = if (request.languages === ModelCatalog.languages) {
            if (setupLanguages == null) LaunchedEffect(locale) {
                setupLanguages = withContext(Dispatchers.Default) { languageOptions(ModelCatalog.languages, locale) }
            }
            setupLanguages
        } else remember(request) {
            languageOptions(request.languages, locale)
        }
        val languages = remember(languageNames, query) {
            val key = query.searchKey()
            languageNames.orEmpty().filter { key in it.aliases }.sortedBy { it.code != key }
        }
        val pick: (String?) -> Unit = { language ->
            if (languageRequest === request) {
                languageRequest = null
                request.onPick(language)
            }
        }
        AlertDialog(onDismissRequest = { languageRequest = null }, modifier = Modifier.dialogEntrance(),
            title = { Text(getString(R.string.choose_language)) },
            icon = { SpeakIcon(R.drawable.ic_language, 24.dp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(query, { query = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true,
                        leadingIcon = { SpeakIcon(R.drawable.ic_search) }, label = { Text(getString(R.string.search_languages)) })
                    LazyColumn(Modifier.heightIn(max = 360.dp), state = key(query) { rememberLazyListState() }) {
                        if (languageNames == null) item { Text(getString(R.string.setup_languages_loading)) }
                        else if (languages.isEmpty()) item { Text(getString(R.string.reader_settings_no_languages)) }
                        if (request.allowAutomatic) item {
                            TextButton(onClick = { pick(null) },
                                modifier = Modifier.fillMaxWidth().semantics { selected = request.selected == null }) {
                                IconLabel(getString(R.string.automatic_language),
                                    if (request.selected == null) R.drawable.ic_check else R.drawable.ic_language)
                            }
                        }
                        items(languages, key = { it.code }) { (code, name) ->
                            TextButton(onClick = { pick(code) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { selected = code == request.selected }) {
                                if (code == request.selected) IconLabel(name, R.drawable.ic_check, fontWeight = FontWeight.Bold)
                                else Text(name)
                            }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { languageRequest = null }) {
                IconLabel(getString(R.string.cancel), R.drawable.ic_close)
            } })
    }

    @Composable
    private fun SettingSwitch(
        title: Int, detail: Int, @DrawableRes icon: Int, checked: Boolean,
        enabled: Boolean = true, onChange: (Boolean) -> Unit,
    ) {
        // The whole row toggles, so title and detail are announced with the switch and extend its touch target.
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled && !settingsBusy, role = Role.Switch, onValueChange = onChange),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SpeakIcon(icon)
            Column(Modifier.weight(1f)) {
                Text(getString(title), fontWeight = FontWeight.Medium)
                Text(getString(detail), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked, null, enabled = enabled && !settingsBusy)
        }
    }

    @Composable
    private fun Status(
        label: String, @DrawableRes icon: Int, ready: Boolean,
        readyText: Int = R.string.allowed, missingText: Int = R.string.not_enabled,
    ) {
        FlowRow(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.SpaceBetween) {
            IconLabel(label, icon, fontWeight = FontWeight.Medium)
            Text(getString(if (ready) readyText else missingText), fontWeight = FontWeight.Medium,
                color = if (ready) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    // A bordered surface groups one dashboard topic and lifts it off the page background.
    @Composable
    private fun Section(content: @Composable ColumnScope.() -> Unit) {
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }

    @Composable
    private fun Page(title: String, @DrawableRes icon: Int, back: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
        Scaffold { padding ->
            Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).safeDrawingPadding()
                .verticalScroll(rememberScrollState()).readableWidth().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (back) TextButton(onClick = ::returnToDashboard) { IconLabel(getString(R.string.back), R.drawable.ic_back) }
                Heading(title, MaterialTheme.typography.titleLarge, icon)
                content()
                ErrorMessage()
                PolicyLink()
            }
        }
    }

    @Composable
    private fun Heading(text: String, style: TextStyle = MaterialTheme.typography.titleMedium, @DrawableRes icon: Int? = null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) SpeakIcon(icon, 24.dp)
            Text(text, Modifier.semantics { heading() }, style = style)
        }
    }

    @Composable
    private fun ErrorMessage() {
        message?.let {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_warning), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            }
        }
    }

    @Composable
    private fun Primary(label: String, @DrawableRes icon: Int, enabled: Boolean = true, action: () -> Unit) {
        val interaction = remember { MutableInteractionSource() }
        Button(onClick = action, enabled = enabled, interactionSource = interaction,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            IconLabel(label, icon, Modifier.pressFeedback(interaction))
        }
    }

    @Composable
    private fun Secondary(label: String, @DrawableRes icon: Int, enabled: Boolean = true, action: () -> Unit) {
        val interaction = remember { MutableInteractionSource() }
        OutlinedButton(onClick = action, enabled = enabled, interactionSource = interaction,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            IconLabel(label, icon, Modifier.pressFeedback(interaction))
        }
    }

    @Composable
    private fun CatalogChip(label: String, @DrawableRes icon: Int, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
        FilterChip(selected, onClick, label = { Text(label) }, enabled = enabled,
            leadingIcon = { SpeakIcon(icon) })
    }

    @Composable
    private fun SpeakIcon(@DrawableRes icon: Int, size: Dp = 18.dp) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(size))
    }

    @Composable
    private fun IconLabel(label: String, @DrawableRes icon: Int, modifier: Modifier = Modifier, fontWeight: FontWeight? = null) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SpeakIcon(icon)
            Text(label, fontWeight = fontWeight)
        }
    }

    // Centers content and caps line length on tablets and in landscape.
    private fun Modifier.readableWidth(): Modifier = wrapContentWidth().widthIn(max = 600.dp).fillMaxWidth()

    @Composable
    private fun ActionLabel(action: Int, subject: String, @DrawableRes icon: Int) {
        val label = getString(action)
        IconLabel(label, icon, Modifier.clearAndSetSemantics {
            contentDescription = getString(R.string.action_for_subject, label, subject)
        })
    }

    @Composable
    private fun PolicyLink() {
        TextButton(onClick = { openUrl("https://majkey25.github.io/selia-speak/") }) {
            IconLabel(getString(R.string.privacy_terms), R.drawable.ic_shield)
        }
    }

    private fun openUrl(url: String) = openIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    private fun openAppDetails() = openIntent(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
    )

    private fun openIntent(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            message = getString(R.string.settings_unavailable)
        }
    }

    private fun languageName(code: String): String = Locale.forLanguageTag(code)
        .getDisplayName(resources.configuration.locales[0]).replaceFirstChar { it.titlecase(resources.configuration.locales[0]) }

    private fun roleName(role: ModelRole): String = getString(when (role) {
        ModelRole.ASR -> R.string.role_dictation
        ModelRole.LANGUAGE_DETECTOR -> R.string.role_language_detection
        ModelRole.SEMANTIC -> R.string.role_semantic
        ModelRole.FORMATTER -> R.string.role_formatter
    })

    @DrawableRes
    private fun roleIcon(role: ModelRole): Int = when (role) {
        ModelRole.ASR -> R.drawable.ic_waveform
        ModelRole.LANGUAGE_DETECTOR -> R.drawable.ic_language
        ModelRole.SEMANTIC -> R.drawable.ic_edit
        ModelRole.FORMATTER -> R.drawable.ic_edit
    }

    private fun size(bytes: Long): String = if (bytes >= 1_000_000_000L) {
        String.format(resources.configuration.locales[0], "%.2f GB", bytes / 1_000_000_000.0)
    } else String.format(resources.configuration.locales[0], "%.1f MB", bytes / 1_000_000.0)

    // Single measurements read better rounded to 10 MB.
    private fun roughSize(bytes: Long): String = resources.configuration.locales[0].let { locale ->
        if (bytes >= 995_000_000) String.format(locale, "%.1f GB", bytes / 1e9)
        else String.format(locale, "%d MB", (bytes / 10_000_000.0).roundToLong() * 10)
    }

    private data class LanguageRequest(
        val languages: Set<String>, val selected: String?, val allowAutomatic: Boolean,
        val fromModelTrial: Boolean = false, val onPick: (String?) -> Unit,
    )
    private enum class Screen { WELCOME, WELCOME_READER, DASHBOARD, MODELS, CLOUD, READER, PERMISSIONS, PRACTICE, APPEARANCE, PLACEMENT, DEVELOPER_OPTIONS }
    private enum class ModelSort { SIZE, ERROR, SPEED }

    private sealed interface ModelTrialState {
        data object Ready : ModelTrialState
        data object Recording : ModelTrialState
        data object Processing : ModelTrialState
        data class Completed(
            val recordingMillis: Long, val outputs: List<Pair<RecognitionChoice, ModelTrialResult>>,
        ) : ModelTrialState
        data class Failed(val message: Int) : ModelTrialState
    }

    private sealed interface ModelTrialResult {
        data class Transcript(val text: String, val processingMillis: Long) : ModelTrialResult
        data class Failed(@StringRes val message: Int) : ModelTrialResult
    }
}
