package cz.localvoice.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.Annotation
import android.text.InputType
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.CharacterStyle
import android.text.style.ForegroundColorSpan
import android.text.style.ParagraphStyle
import android.text.style.SuggestionSpan
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.job
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

class VoiceAccessibilityService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val capture = AudioCapture()
    private val speechGate = SpeechGate()
    private lateinit var windowManager: WindowManager
    private lateinit var bubble: BubbleView
    private lateinit var cancelBubble: BubbleView
    private lateinit var undoBubble: BubbleView
    private lateinit var rawBubble: BubbleView
    private lateinit var resizeBubble: BubbleView
    private lateinit var pencil: BubbleView
    private lateinit var pencilParams: WindowManager.LayoutParams
    private var pencilAttached = false
    private var writingPanel: WritingPanel? = null
    private var writingJob: Job? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var cancelParams: WindowManager.LayoutParams
    private lateinit var undoParams: WindowManager.LayoutParams
    private lateinit var rawParams: WindowManager.LayoutParams
    private lateinit var resizeParams: WindowManager.LayoutParams
    private var overlayAttached = false
    private var cancelAttached = false
    private var undoAttached = false
    private var rawAttached = false
        set(value) {
            field = value
            subscribeToEditorEvents()
        }
    private var resizeAttached = false
    private var undoHideJob: Job? = null
        set(value) {
            field = value
            subscribeToEditorEvents()
        }
    private var copyDialog: AlertDialog? = null
    private var copyHideJob: Job? = null
    private var processingJob: Job? = null
    private class PendingStart(val job: Job, val target: FieldSnapshot)
    private var pendingStart: PendingStart? = null
        set(value) {
            field = value
            subscribeToEditorEvents()
        }
    private var rollbackJob: Job? = null
    private var cancelledRecordingRefresh: Job? = null
    private var refreshAfterCancellation = false
    private var cleanupDrain: Job? = null
    private var placementObserver: Job? = null
    private var reader: ScreenReader? = null
    private var readerConfig: ReaderConfig? = null
    private var subscribedEditorEvents: Int? = null
    private var editorKeyboardVisible = false
    private val dictationRecognition = DictationRecognition(this)
    private val cloudSettings by lazy { CloudSettings(this) }
    private val cloudDictation by lazy { CloudDictation(this) }
    private val cloudListener: (CloudTask) -> Unit = { task ->
        scope.launch {
            cancelPendingStart()
            val running = session
            if (running != null && running.profile(task) != null && running.profile(task) != cloudSettings.active(task)) {
                cancelSession()
                resetTargetState()
            }
        }
    }
    private var state = State.HIDDEN
    private var configuration: SpeakConfig? = null
    private var session: DictationSession? = null
        set(value) {
            field = value
            subscribeToEditorEvents()
        }
    private var undo: UndoSnapshot? = null
    private var appearance = AppearancePreferences()
    private var orientation = BubbleOrientation.PORTRAIT
    private var microphonePosition: BubblePosition? = null
    private var resizeDraft: Int? = null
    private val bubbleDrag by lazy { DragListener() }
    private val resizeDrag by lazy { ResizeListener() }
    private val placementActions = mutableListOf<Int>()
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { store, _ ->
        scope.launch {
            if (placementObserver == null) return@launch
            if (store === getSharedPreferences(ReaderSettings.PREFERENCES, MODE_PRIVATE)) {
                updateReader()
                return@launch
            }
            if (store === getSharedPreferences(PREFERENCES, MODE_PRIVATE)) {
                updateReader()
                val updated = UserSettings.appearance(this@VoiceAccessibilityService)
                val iconChanged = appearance.microphoneIcon != updated.microphoneIcon
                appearance = updated
                if (::bubble.isInitialized && iconChanged && (state == State.READY || state == State.PLACING)) showMicrophone()
                microphonePosition = UserSettings.bubblePosition(this@VoiceAccessibilityService, orientation)
            } else {
                cancelPendingStart()
                closeWritingPanel()
                configuration = runCatching { SpeakSettings.load(this@VoiceAccessibilityService) }.getOrNull()
            }
            refreshTarget()
        }
    }

    private fun settingsStores() = listOf(SpeakSettings.PREFERENCES, PREFERENCES, ReaderSettings.PREFERENCES)
        .map { getSharedPreferences(it, MODE_PRIVATE) }

    private fun updateReader() {
        val next = ReaderSettings.load(this).takeIf { it.enabled && UserSettings.accessibilityDisclosureAccepted(this) }
        if (next != readerConfig) {
            reader?.close()
            readerConfig = next
            reader = next?.let {
                ScreenReader(this, scope, it, canRead = {
                    !ServiceConnection.appVisible.value && !ServiceConnection.placementOpen.value &&
                        pendingStart == null && session == null && writingPanel == null && rollbackJob?.isActive != true &&
                        cleanupDrain?.isCompleted != false && retiredServiceScope?.isCompleted != false &&
                        (state == State.READY || state == State.HIDDEN)
                }, excluded = ::excludedPackages)
            }
        }
        reader?.refresh()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        subscribedEditorEvents = null
        settingsStores().forEach { it.registerOnSharedPreferenceChangeListener(settingsListener) }
        CloudSettings.registerListener(cloudListener)
        configuration = runCatching { SpeakSettings.load(this) }.getOrNull()
        createOverlay()
        ServiceConnection.update(true)
        placementObserver?.cancel()
        // The first state arrives synchronously. Publish the binding before collecting it.
        placementObserver = scope.launch(start = CoroutineStart.LAZY) {
            launch { ServiceConnection.appVisible.collect { reader?.refresh() } }
            ServiceConnection.placementOpen.collect { refreshTarget() }
        }
        placementObserver?.start()
        updateReader()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) reader?.refresh()
        if (session == null && pendingStart == null && writingPanel == null && undoHideJob == null && !rawAttached &&
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) return
        refreshTarget()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::bubble.isInitialized) return
        reader?.resize()
        closeWritingPanel()
        val next = BubbleOrientation.from(newConfig)
        if (next != orientation) {
            bubbleDrag.cancelGesture()
            resizeDrag.cancel()
            orientation = next
            microphonePosition = UserSettings.bubblePosition(this, orientation)
        }
        applyBubblePreferences()
    }

    override fun onInterrupt() {
        reader?.cancel()
        // Android can interrupt feedback while the user is still dictating or reviewing an edit.
        dismissCopy()
        if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "accessibility feedback interrupted")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    private fun disconnect() {
        SpeechEngineCache.shared.releaseSoon()
        reader?.close()
        reader = null
        readerConfig = null
        placementObserver?.cancel()
        placementObserver = null
        settingsStores().forEach { it.unregisterOnSharedPreferenceChangeListener(settingsListener) }
        CloudSettings.unregisterListener(cloudListener)
        configuration = null
        ServiceConnection.update(false)
        dismissCopy()
        refreshAfterCancellation = false
        cancelSession()
        hideUndo(clearSnapshot = true)
        state = State.HIDDEN
        detachOverlay()
    }

    override fun onDestroy() {
        if (placementObserver != null) disconnect() else dismissCopy()
        // A replacement service in this process must wait for the old native workers to release.
        if (retiredServiceScope?.isCompleted != false) retiredServiceScope = scope.coroutineContext.job
        // A recognizer that was still open closes, and would stay loaded, only after its worker finishes.
        scope.coroutineContext.job.invokeOnCompletion { SpeechEngineCache.shared.releaseSoon() }
        scope.cancel()
        super.onDestroy()
    }

    private fun createOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        appearance = UserSettings.appearance(this)
        orientation = BubbleOrientation.from(resources.configuration)
        microphonePosition = UserSettings.bubblePosition(this, orientation)
        val bubbleSize = appearance.bubble.diameterPx(resources.displayMetrics.density)
        params = WindowManager.LayoutParams(
            bubbleSize,
            bubbleSize,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = BUBBLE_GRAVITY }
        bubble = BubbleView(this).apply {
            showReady(appearance.microphoneIcon)
            elevation = dp(8).toFloat()
            setOnClickListener { handleBubbleClick() }
            setOnTouchListener(bubbleDrag)
        }
        cancelParams = WindowManager.LayoutParams(
            dp(48),
            dp(48),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = BUBBLE_GRAVITY }
        cancelBubble = BubbleView(this).apply {
            show(R.drawable.ic_close, Color.rgb(65, 65, 65), R.string.cancel_recording)
            setOnClickListener { cancelRecording() }
        }
        pencilParams = WindowManager.LayoutParams().apply { copyFrom(cancelParams) }
        pencil = BubbleView(this).apply {
            show(R.drawable.ic_edit, Color.rgb(32, 54, 95), R.string.writing_tools)
            tooltipText = contentDescription
            setOnClickListener { openWritingPanel() }
        }
        undoParams = WindowManager.LayoutParams(
            dp(48),
            dp(48),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = BUBBLE_GRAVITY }
        undoBubble = BubbleView(this).apply {
            show(R.drawable.ic_undo, Color.rgb(17, 17, 17), R.string.undo_last_insertion)
            elevation = dp(8).toFloat()
            setOnClickListener { restoreLastEdit(useRaw = false) }
        }
        rawParams = WindowManager.LayoutParams().apply { copyFrom(undoParams) }
        rawBubble = BubbleView(this).apply {
            elevation = dp(8).toFloat()
            setOnClickListener {
                if (state == State.PROCESSING) {
                    val running = session ?: return@setOnClickListener
                    if (running.keepOriginal?.complete(Unit) == true) {
                        if (BuildConfig.DEBUG && running.config.routingEnabled) {
                            Log.d("SeliaSpeakRouting", "original transcript chosen")
                        }
                        running.cleanupVerificationJob?.cancel()
                        hideRawBubble()
                        scope.launch { cancelCleanupForOriginal(running) }
                    }
                } else restoreLastEdit(useRaw = true)
            }
        }
        resizeParams = WindowManager.LayoutParams().apply { copyFrom(cancelParams) }
        resizeBubble = BubbleView(this).apply {
            show(R.drawable.ic_resize, Color.rgb(65, 65, 65), R.string.appearance_resize_microphone)
            isClickable = false
            accessibilityDelegate = resizeDrag
            setOnTouchListener(resizeDrag)
        }
        applyBubblePreferences()
    }

    private fun handleBubbleClick() {
        when (state) {
            State.HIDDEN, State.PLACING -> Unit
            State.READY -> startRecording()
            State.LISTENING, State.RECORDED -> stopAndProcess()
            State.PROCESSING -> toast(getString(R.string.dictation_processing))
        }
    }

    private fun cancelPendingStart() {
        val pending = pendingStart ?: return
        pendingStart = null
        pending.job.cancel()
    }

    private fun startRecording() = startRecording(null, null)

    private fun startRecording(local: LocalRecording?, target: FieldSnapshot?) {
        closeWritingPanel()
        reader?.cancel()
        if (pendingStart != null) {
            cancelPendingStart()
            return
        }
        if (ServiceConnection.placementOpen.value) return
        if (rollbackJob?.isActive == true || cleanupDrain?.isCompleted == false ||
            retiredServiceScope?.isCompleted == false) {
            toast(getString(R.string.dictation_processing))
            return
        }
        cleanupDrain = null
        retiredServiceScope = null
        dismissCopy()
        val saved = runCatching { SpeakSettings.load(this) }.getOrElse {
            toast(getString(R.string.dictation_settings_invalid))
            return
        }
        if (local != null && !saved.writingTools) return
        val config = local?.config(saved) ?: saved
        if (!config.enabled || !UserSettings.accessibilityDisclosureAccepted(this)) return
        val activeWindows = windows
        if (!keyboardVisible(activeWindows)) return
        val node = focusedEditable(activeWindows)
        if (isMicrophonePlacementField(node)) return
        val facts = node?.toFacts(excludedPackages())
        if (facts == null) {
            toast(getString(R.string.unsupported_field))
            resetTargetState()
            return
        }
        val original = FieldSnapshot.from(facts)
        if (target != null && !FieldTargetPolicy.isFresh(target, facts)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                // The same tap stops reading aloud and starts dictation once the voice is released.
                if (!ReaderPlayback.awaitIdle()) {
                    toast(getString(R.string.dictation_processing))
                    return@launch
                }
                // Keystore access and model installation checks can wait on storage or another download.
                val setup = withContext(Dispatchers.IO) { recordingSetup(config, local) }
                if (state != State.READY || !overlayAttached || ServiceConnection.placementOpen.value ||
                    !UserSettings.accessibilityDisclosureAccepted(this@VoiceAccessibilityService) ||
                    SpeakSettings.load(this@VoiceAccessibilityService) != saved) return@launch
                val current = dictationField()?.takeUnless { isMicrophonePlacementField(it) }
                    ?.toFacts(excludedPackages()) ?: return@launch
                if (!FieldTargetPolicy.isFresh(original, current)) return@launch
                if (local != null && local != LocalRecording.VERBATIM && SpeakSettings.semanticModel(config) !in setup.installed) {
                    toast(getString(R.string.writing_missing))
                    return@launch
                }
                beginCapture(config, original, setup, saved, local)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                reportDictationFailure(error)
            } finally {
                if (pendingStart?.job === coroutineContext.job) pendingStart = null
            }
        }
        pendingStart = PendingStart(job, original)
        job.start()
    }

    private class RecordingSetup(
        val repository: ModelRepository,
        val transcription: CloudProfile?,
        val cleanup: CloudProfile?,
        val installed: Set<ModelSpec>,
    )

    private fun recordingSetup(config: SpeakConfig, local: LocalRecording?): RecordingSetup {
        val repository = ModelRepository(this)
        val transcription = if (local == null) cloudSettings.active(CloudTask.TRANSCRIPTION) else null
        val cleanup = if (local == null) cloudSettings.active(CloudTask.CLEANUP) else null
        val candidates = buildSet<ModelSpec> {
            if (transcription != null) return@buildSet
            if (local == null || local == LocalRecording.NATURAL) add(ModelCatalog.formatter)
            if (local != null && local != LocalRecording.VERBATIM) add(SpeakSettings.semanticModel(config))
            if (config.routingEnabled) {
                config.routes.values.mapNotNullTo(this, ModelCatalog::byId)
                ModelCatalog.byId(config.detectorModelId)?.let(::add)
                if (config.usesRoutingFallback) SpeakSettings.automaticFallbackModel(config)?.let(::add)
            } else ModelCatalog.byId(config.activeModelId)?.let(::add)
        }
        return RecordingSetup(repository, transcription, cleanup, candidates.filterTo(mutableSetOf(), repository::isInstalled))
    }

    private fun beginCapture(
        config: SpeakConfig, original: FieldSnapshot, setup: RecordingSetup, saved: SpeakConfig, local: LocalRecording?,
    ) {
        val selected = ModelCatalog.byId(config.activeModelId)
        val transcription = setup.transcription
        val cleanup = setup.cleanup
        val repository = setup.repository
        // Routed dictation verifies the files for the model selected after detection.
        if (transcription == null && (selected == null || !config.routingEnabled && selected !in setup.installed)) {
            toast(getString(R.string.dictation_model_required))
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            toast(getString(R.string.dictation_microphone_required))
            return
        }
        // A cleanup model loading in the app does not fit beside a large recognizer on a small phone. Speech engines
        // also wait at open, so this only spares the user a recording that would stall until preparation ends.
        val preparingCleanup = NativeModelGate.preparingCleanup.value
        if (transcription == null && preparingCleanup != null) {
            val memory = ActivityManager.MemoryInfo().also(getSystemService(ActivityManager::class.java)::getMemoryInfo)
            // Routing reaches only installed routes and, when enabled, the automatic fallback.
            val speech = if (config.routingEnabled) {
                val fallback = SpeakSettings.automaticFallbackModel(config)
                    ?.takeIf { config.routingAutomaticFallback || config.routingFallbackOnLanguageChange }
                (config.routes.values.mapNotNull(ModelCatalog::byId) + listOfNotNull(fallback)).filter(setup.installed::contains)
            } else listOfNotNull(selected)
            if (speech.any { !ModelCatalog.allowsLiveCleanup(it, preparingCleanup, memory.totalMem) }) {
                toast(getString(R.string.dictation_cleanup_preparing))
                return
            }
        }
        val livePreviewRequested = transcription == null && config.livePreview && !original.facts.copyOnly && original.selectedText.isEmpty()
        val previewNeeded = livePreviewRequested &&
            (if (config.routingEnabled) config.hasLivePreviewRoute(setup.installed::contains) else selected?.streaming == true)
        // Load a directly selected model while the user speaks, so Stop only has to decode.
        val directBatch = transcription == null && !config.routingEnabled && !previewNeeded
        val directOrukeet = directBatch && selected?.id == ModelCatalog.ORUKEET_MODEL_ID
        val orukeetPreview = livePreviewRequested && directOrukeet
        val routedOrukeet = transcription == null && config.routingEnabled && original.selectedText.isEmpty() &&
            (ModelCatalog.ORUKEET_MODEL_ID in config.routes.values ||
                livePreviewRequested && config.routingAutomaticFallback &&
                    SpeakSettings.automaticFallbackModel(config)?.id == ModelCatalog.ORUKEET_MODEL_ID)
        val routedBatch = routedOrukeet || transcription == null && original.selectedText.isEmpty() &&
            canPrepareRoutedBatch(config)
        val warmOrukeet = previewNeeded && config.routingEnabled && config.routingFallbackOnLanguageChange &&
            !config.semanticEnabled && cleanup == null &&
            SpeakSettings.automaticFallbackModel(config)?.id == ModelCatalog.ORUKEET_MODEL_ID
        val batchAudio = if (directBatch || routedBatch || warmOrukeet) {
            CompletableDeferred<CapturedSpeech>()
        } else null
        val running = DictationSession(
            config, FieldDraft(original), DictationModelFiles(repository::acquireVerified),
            batchAudio, orukeetPreview, if (ModelCatalog.formatter in setup.installed) {
                SessionTextFormatting(this, repository)
            } else null, transcription, cleanup,
            // Loading a directly selected model shows nothing in the editor, and the next dictation
            // waits for the same native work, so the microphone need not.
            awaitsRecognition = batchAudio != null && (!directBatch || directOrukeet),
            saved = saved, local = local,
        )
        if (BuildConfig.DEBUG && livePreviewRequested) {
            running.formatterInputForTest = nextFormatterInputForTest.getAndSet(null)
        }
        session = running
        hideUndo(clearSnapshot = true)
        try {
            if ((previewNeeded || orukeetPreview) && config.semanticEnabled && cleanup == null) startLiveCleanup(running)
            if (previewNeeded || routedBatch) {
                running.recognition = scope.async(Dispatchers.Default) {
                    if (previewNeeded) dictationRecognition.nativeWork.withLock {
                        recognizeWhileRecording(running, previewNeeded = true, finishUncertainPreview = routedBatch)
                    } else recognizeWhileRecording(running, previewNeeded = false)
                }
                running.recognition?.invokeOnCompletion { error ->
                    if (error != null && error !is CancellationException) scope.launch {
                        finishCaptureAutomatically(running)
                    }
                }
            } else if (batchAudio != null) {
                running.recognition = scope.async(Dispatchers.Default) {
                    recognizeDirectBatch(running, batchAudio, orukeetPreview)
                }
            }
            capture.start(this, scope, onPcm16 = if (previewNeeded || batchAudio != null) running::offerSamples else null,
                shouldDeliverSamples = running::needsPreviewSamples,
                replayPcm16ForTest = if (BuildConfig.DEBUG) nextReplayPcm16ForTest.getAndSet(null) else null,
                durationLimitSeconds = if (transcription != null) CloudDictation.MAX_AUDIO_SECONDS else AudioCapture.DEFAULT_LIMIT_SECONDS,
                onLimit = { finishCaptureAutomatically(running) })
            setState(State.LISTENING)
            if (local == LocalRecording.INSTRUCTION) toast(getString(R.string.writing_instruction))
            if ((previewNeeded || orukeetPreview) && !running.localCleanup &&
                running.formatting != null && supportsFormatting(config.language)) {
                running.formatterPreparation = scope.launch { running.formatting.prepare() }
            }
            if (directOrukeet) running.recognition?.invokeOnCompletion { error ->
                if (error is Exception && error !is CancellationException) scope.launch {
                    if (session === running && state == State.LISTENING) {
                        cancelSession()
                        reportDictationFailure(error)
                        resetTargetState()
                    }
                }
            }
        } catch (_: RuntimeException) {
            cancelSession()
            toast(getString(R.string.dictation_microphone_failed))
            resetTargetState()
        }
    }

    private fun startLiveCleanup(running: DictationSession) {
        val measure = BuildConfig.DEBUG && measureNextLiveCleanupForTest.getAndSet(false)
        val started = if (measure) SystemClock.elapsedRealtime() else 0L
        val worker = scope.async {
            SemanticEngine.processWork.withLock {
                val model = SpeakSettings.semanticModel(running.config)
                val engine = SemanticEngine(this@VoiceAccessibilityService, model, running.local == LocalRecording.NATURAL)
                var verification: Result<Unit>? = null
                try {
                    running.cleanup.run(
                        edit = { text, language, checkpoint ->
                            val editStarted = if (measure) SystemClock.elapsedRealtime() else 0L
                            engine.editSession(text, language, checkpoint).also {
                                if (measure) Log.i("SeliaSpeakQA", "live_cleanup_edit " +
                                    "start_ms=${editStarted - started} edit_ms=${SystemClock.elapsedRealtime() - editStarted}")
                            }
                        },
                        publish = { applyPreview(running) },
                        prepare = {
                            val verificationStarted = if (measure) SystemClock.elapsedRealtime() else 0L
                            val verified = verification ?: runCatching { verifyModel(running, model) }.also {
                                coroutineContext.ensureActive()
                                verification = it
                            }
                            verified.getOrThrow()
                            val prepareStarted = if (measure) SystemClock.elapsedRealtime() else 0L
                            engine.prepare()
                            if (measure) Log.i("SeliaSpeakQA", "live_cleanup_prepare " +
                                "start_ms=${verificationStarted - started} verify_ms=${prepareStarted - verificationStarted} " +
                                "initialize_ms=${SystemClock.elapsedRealtime() - prepareStarted}")
                        },
                    )
                } finally {
                    try {
                        if (BuildConfig.DEBUG) beforeLiveCleanupCloseForTest.getAndSet(null)?.invoke()
                    } finally {
                        val closingAt = if (measure) SystemClock.elapsedRealtime() else 0L
                        engine.close()
                        if (measure) Log.i("SeliaSpeakQA", "live_cleanup_close close_ms=${SystemClock.elapsedRealtime() - closingAt}")
                    }
                }
            }
        }
        running.cleanup.worker = worker
        worker.invokeOnCompletion { error ->
            if (error != null && error !is CancellationException) scope.launch {
                finishCaptureAutomatically(running)
            }
        }
    }

    private fun finishCaptureAutomatically(running: DictationSession) {
        if (session !== running || state != State.LISTENING) return
        if (!running.usesCloud) {
            stopAndProcess()
            return
        }
        // A system stop never authorizes a cloud request, even with per-send prompts off.
        setState(State.RECORDED)
        val captureResult = scope.async {
            capture.stopDictation().also { running.input.close() }
        }
        running.stoppedCapture = captureResult
        running.awaitingFinish = scope.launch {
            val stopped = try {
                captureResult.await()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (session === running && state == State.RECORDED) {
                    cancelSession()
                    resetTargetState()
                    if (error is IllegalArgumentException) toast(getString(R.string.no_speech_detected))
                    else reportDictationFailure(error)
                }
                return@launch
            }
            if (session !== running || state != State.RECORDED) return@launch
            toast(getString(when {
                !editorKeyboardVisible -> R.string.cloud_recording_hidden
                stopped.interruption is MicrophoneSilencedException -> R.string.cloud_recording_silenced
                else -> R.string.cloud_recording_stopped
            }))
            delay(CLOUD_REVIEW_TIMEOUT_MS)
            if (session === running && state == State.RECORDED) cancelRecording()
        }
    }

    private fun stopAndProcess() {
        if (state != State.LISTENING && state != State.RECORDED) return
        val running = session ?: return
        running.awaitingFinish?.cancel()
        if (BuildConfig.DEBUG && running.phrasePreview) {
            batchPhraseEventForTest.get()?.invoke("stop", SystemClock.elapsedRealtimeNanos())
        }
        val cancelledPreview = running.cleanup.stopPreviews()
        val measure = BuildConfig.DEBUG && running.config.semanticEnabled && measureNextFinalCleanupForTest.get()
        if (measure) {
            Log.i("SeliaSpeakQA", "routed_cleanup stage=stop stale_preview_cancelled=$cancelledPreview")
        }
        setState(State.PROCESSING)
        if (running.phrasePreview) running.stopPreviewInput()
        processingJob = scope.launch {
            var rawText: String? = null
            var instruction: String? = null
            var committed = false
            try {
                if (running.cleanupEnabled) {
                    running.keepOriginal = CompletableDeferred()
                    showRawBubble()
                }
                val stopped: AudioCapture.StoppedDictation
                val reusePreview: Boolean
                val range = try {
                    stopped = running.stoppedCapture?.await() ?: capture.stopDictation()
                    val samples = stopped.samples
                    running.input.close()
                    val ordinary = withContext(Dispatchers.Default) {
                        speechGate.findCapturedSpeechRange(samples)
                    }
                    // A failed preview callback may have missed samples already saved by capture.
                    reusePreview = ordinary != null && !stopped.interrupted
                    if (!reusePreview) {
                        val preview = running.recognition
                        if (preview != null) {
                            // Let the editor acknowledge any write already in flight before cancelling.
                            running.fieldWork.withLock { preview.cancel() }
                            if (running.awaitsRecognition) preview.join()
                        }
                    }
                    ordinary ?: withContext(Dispatchers.Default) { recoverQuietSpeech(this@VoiceAccessibilityService, samples) }
                        ?: run {
                            if (stopped.interruption is MicrophoneSilencedException) throw stopped.interruption
                            throw IllegalArgumentException("No speech detected")
                        }
                } catch (_: IllegalArgumentException) {
                    toast(getString(R.string.no_speech_detected))
                    restoreSessionDraft(running)
                    return@launch
                }
                if (stopped.interruption is MicrophoneSilencedException) {
                    if (running.stoppedCapture == null) toast(getString(R.string.dictation_capture_silenced))
                } else if (stopped.interrupted) toast(getString(R.string.dictation_capture_interrupted))
                val cloudSpeech = running.transcription
                if (cloudSpeech?.askBeforeSending == true) {
                    requireCurrentDictation(running)
                    val duration = (range.audio.last - range.audio.first + 1).toDouble() / AudioCapture.SAMPLE_RATE
                    val message = cloudSpeech.targetLanguage?.let { tag ->
                        val language = Locale.forLanguageTag(tag).getDisplayName(resources.configuration.locales[0])
                        getString(R.string.cloud_review_audio_translation, cloudSpeech.baseUrl, duration, language)
                    } ?: getString(R.string.cloud_review_audio, cloudSpeech.baseUrl, duration)
                    val localOption = if (withContext(Dispatchers.IO) { canTranscribeOnDevice(running.config) }) {
                        R.string.cloud_review_on_device to OverlayDecision.ON_DEVICE
                    } else null
                    requireCurrentDictation(running)
                    when (confirmOverlayAction(message, R.string.cloud_review_send_audio, R.string.cancel, null, localOption)) {
                        OverlayDecision.DECLINE -> {
                            restoreSessionDraft(running)
                            return@launch
                        }
                        OverlayDecision.ON_DEVICE -> running.cloudBypassed = true
                        else -> Unit
                    }
                }
                val cloudResult = if (cloudSpeech != null && !running.cloudBypassed) {
                    requireCurrentDictation(running)
                    try {
                        val text = running.transport(cloudDictation).transcribe(cloudSpeech, stopped.samples, range.audio)
                        requireCurrentDictation(running)
                        RecognitionResult(text, cloudSpeech.targetLanguage)
                    } catch (error: CloudRequestException) {
                        requireCurrentDictation(running)
                        if (!withContext(Dispatchers.IO) { canTranscribeOnDevice(running.config) }) throw error
                        requireCurrentDictation(running)
                        val title = if (error.rateLimited) R.string.cloud_recover_rate_limit_title
                            else R.string.cloud_recover_title
                        val recovery = confirmOverlayAction(getString(R.string.cloud_recover_audio),
                            R.string.cloud_transcribe_on_device, R.string.cancel, null, title = title)
                        if (recovery != OverlayDecision.ACCEPT) {
                            restoreSessionDraft(running)
                            return@launch
                        }
                        running.cloudBypassed = true
                        null
                    }
                } else null
                val result = cloudResult ?: run {
                    if (cloudSpeech != null) requireCurrentDictation(running)
                    val recognition = try {
                        finishRecognition(running, stopped.samples, range, reusePreview)
                    } catch (error: MissingLanguageRouteException) {
                        retryUnmatchedRoute(running, stopped.samples, range, error) ?: return@launch
                    }
                    if (BuildConfig.DEBUG && running.config.routingEnabled) {
                        DictationRecognition.observeRoutedRecognitionChoiceForTest?.invoke(recognition.choice)
                        Log.d("SeliaSpeakRouting", "final model=${recognition.choice.model.id} language=${recognition.choice.language}")
                    }
                    val recognized = checkNotNull(recognition.result)
                    recognized.copy(language = recognized.language ?: recognition.choice.language)
                }
                val transcript = if (BuildConfig.DEBUG && blankNextFinalRecognitionForTest.getAndSet(false)) ""
                    else result.text.trim()
                if (transcript.isEmpty()) {
                    restoreSessionDraft(running)
                    if (session === running && !offerPartialPreview(running)) {
                        toast(getString(R.string.dictation_no_words))
                    }
                    return@launch
                }
                if (running.local == LocalRecording.INSTRUCTION) {
                    instruction = transcript
                    return@launch
                }
                rawText = transcript
                val language = result.language.orEmpty()
                val cueSpoken = SpokenCorrectionCue.occursIn(transcript, running.config.correctionCue)
                if (!cueSpoken && running.transcription == null && running.cloudCleanup == null &&
                    running.config.semanticEnabled && running.config.livePreview && !running.previewWritesBlocked &&
                    !running.draft.original.facts.copyOnly && running.draft.original.selectedText.isEmpty()) {
                    // Finish the preview with the loaded formatter before starting final cleanup.
                    val keepOriginal = checkNotNull(running.keepOriginal)
                    val formatted = if (!keepOriginal.isCompleted && running.formatting != null &&
                        running.cleanup.previewText(transcript, language) == null) {
                        coroutineScope {
                            val formatting = async {
                                formatTranscript(running, transcript, language, finished = true, prepareIfNeeded = false)
                            }
                            select {
                                keepOriginal.onAwait {
                                    formatting.cancel()
                                    transcript
                                }
                                formatting.onAwait { it }
                            }
                        }
                    } else transcript
                    val previewWrite = running.fieldWork.withLock {
                        if (session !== running || running.keepOriginal?.isCompleted == true) return@withLock null
                        val edited = running.cleanup.previewText(transcript, language)
                        val preview = edited ?: formatted
                        if (preview.isBlank()) null else applyDraft(running, preview,
                            lengthFallback = transcript.takeUnless { it == preview })
                    }
                    coroutineContext.ensureActive()
                    if (measure) Log.i("SeliaSpeakQA", "routed_cleanup stage=post_stop_write result=$previewWrite")
                    if (previewWrite == DraftWrite.TIMED_OUT) {
                        restoreSessionDraft(running)
                        if (session === running) {
                            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "post-Stop draft timed out; offering original transcript")
                            offerCopy(transcript)
                        }
                        return@launch
                    }
                }
                val finalText = if (cueSpoken) {
                    cancelCleanupForOriginal(running)
                    if (running.keepOriginal?.isCompleted != true) {
                        running.shortenedEdit = SpokenCorrectionCue.proposal(transcript, running.config.correctionCue)
                    }
                    transcript
                } else if (running.cleanupEnabled) {
                    running.formatterPreparation?.cancel()
                    running.formatting?.close()
                    finishCleanup(running, transcript, language, measure)
                } else {
                    val formatted = formatTranscript(running, transcript, language, finished = true)
                    if (running.config.spokenLineBreaks && !running.usesCloud) {
                        SpokenLineBreaks.apply(formatted, running.draft.original.facts)
                    } else formatted
                }
                coroutineContext.ensureActive()
                if (session !== running) return@launch
                if (running.usesCloud) requireCurrentDictation(running)
                val raw = transcript.takeUnless { it == finalText }
                val shortened = running.shortenedEdit?.takeIf { it.isNotBlank() && it != finalText }
                val applied = running.fieldWork.withLock {
                    applyDraft(running, finalText, final = true, alternative = shortened ?: raw,
                        alternativeIsShortened = shortened != null,
                        lengthFallback = raw.takeUnless { running.cleanupEnabled })
                }
                if (measure) Log.i("SeliaSpeakQA", "routed_cleanup stage=final_write result=$applied empty=${finalText.isBlank()}")
                committed = applied == DraftWrite.APPLIED
                if (!committed) {
                    restoreSessionDraft(running)
                    if (session === running && finalText.isNotBlank()) {
                        offerCopy(shortened ?: finalText, originalTranscript =
                            if (shortened != null) transcript else raw.takeIf { running.cleanupEnabled })
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (session !== running) return@launch
                if (measure) Log.i("SeliaSpeakQA", "routed_cleanup stage=dictation_failed error=${error.javaClass.simpleName} " +
                    "original_available=${rawText != null}")
                restoreSessionDraft(running)
                if (session !== running) return@launch
                reportDictationFailure(error, rawText != null && running.cleanupEnabled)
                if (rawText != null) offerCopy(rawText)
                else offerPartialPreview(running)
            } finally {
                if (running.keepOriginal != null && session === running) hideRawBubble()
                running.keepOriginal = null
                running.input.close()
                running.recognition?.cancel()
                running.cleanup.cancel()
                if (!committed) running.cleanup.worker?.cancel()
                running.cleanupVerificationJob?.cancel()
                running.models.close()
                running.formatterPreparation?.cancel()
                running.formatting?.close()
                if (session === running && running.awaitsRecognition) running.recognition?.join()
                if (session === running) running.cleanupVerificationJob?.join()
                val editing = running.cleanup.worker
                if (session === running && committed && editing?.isCompleted == false) {
                    // The acknowledged text can be undone while native teardown still blocks recording.
                    cleanupDrain = editing
                }
                if (session === running && editing !== cleanupDrain) editing?.join()
                if (session === running) {
                    session = null
                    if (committed) {
                        setState(State.READY)
                        showUndo()
                    } else {
                        resetTargetState()
                        instruction?.let { openWritingPanel(running.draft.original, it) }
                    }
                }
            }
        }
    }

    private suspend fun finishCleanup(running: DictationSession, transcript: String, language: String, measure: Boolean): String {
        val keepOriginal = checkNotNull(running.keepOriginal)
        suspend fun originalTranscript(): String {
            cancelCleanupForOriginal(running)
            return transcript
        }
        try {
            if (keepOriginal.isCompleted) {
                if (BuildConfig.DEBUG && running.config.routingEnabled) {
                    Log.d("SeliaSpeakRouting", "cleanup skipped before final edit")
                }
                return originalTranscript()
            }
            if (BuildConfig.DEBUG && failNextFinalCleanupForTest.getAndSet(false)) {
                Log.d("SeliaSpeakRouting", "injected cleanup failure")
                error("Injected final cleanup failure")
            }
            if (BuildConfig.DEBUG) {
                shortenedFinalCleanupForTest.getAndSet(null)?.let { throw ShortenedDictation(it) }
            }
            val cloud = running.cloudCleanup?.takeUnless { running.cloudBypassed }
            var cloudLanguage = cloud?.cleanupLanguage(language)
            if (cloud?.askBeforeSending == true) {
                requireCurrentDictation(running)
                val destination = cloudLanguage?.let {
                    getString(R.string.cloud_review_text_language, cloud.baseUrl, it)
                } ?: getString(R.string.cloud_review_text, cloud.baseUrl)
                val withLanguage = (R.string.cloud_review_send_text_with_language to OverlayDecision.WITH_LANGUAGE)
                    .takeIf { cloudLanguage != null }
                val decision = confirmOverlayAction("$destination\n\n$transcript", R.string.cloud_review_send_text,
                    R.string.use_raw_transcript, keepOriginal, withLanguage)
                if (decision == OverlayDecision.DECLINE) return originalTranscript()
                if (decision == OverlayDecision.ACCEPT) cloudLanguage = null
            }
            val editing = running.cleanup.finishOrStart(transcript, language) { publishFinal ->
                if (cloud != null) return@finishOrStart scope.async {
                    requireCurrentDictation(running)
                    val edited = running.transport(cloudDictation).clean(cloud, transcript, cloudLanguage)
                    requireCurrentDictation(running)
                    if (SemanticDraft.substantiallyShortened(transcript, edited)) throw ShortenedDictation(edited)
                    edited
                }
                scope.async(Dispatchers.Default) {
                    SemanticEngine.processWork.withLock {
                        val model = SpeakSettings.semanticModel(running.config)
                        val measure = BuildConfig.DEBUG && measureNextFinalCleanupForTest.getAndSet(false)
                        val started = if (measure) SystemClock.elapsedRealtime() else 0L
                        verifyModel(running, model)
                        val verifiedAt = if (measure) SystemClock.elapsedRealtime() else 0L
                        SemanticEngine(this@VoiceAccessibilityService, model, running.local == LocalRecording.NATURAL).use { engine ->
                            if (measure) engine.prepare()
                            val initializedAt = if (measure) SystemClock.elapsedRealtime() else 0L
                            engine.editSession(transcript, language).also {
                                if (measure) Log.i("SeliaSpeakQA", "contextual_cleanup_phases " +
                                    "verify_ms=${verifiedAt - started} initialize_ms=${initializedAt - verifiedAt} " +
                                    "edit_ms=${SystemClock.elapsedRealtime() - initializedAt}")
                                publishFinal(it)
                            }
                        }
                    }
                }
            }
            return select {
                keepOriginal.onAwait { originalTranscript() }
                editing.onAwait { it }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: ShortenedDictation) {
            coroutineContext.ensureActive()
            running.shortenedEdit = error.proposal
            return transcript
        } catch (error: Exception) {
            coroutineContext.ensureActive()
            val canOffer = running.fieldWork.withLock {
                if (session !== running || !rawAttached) return@withLock false
                val node = dictationField()?.takeIf { it.refresh() } ?: return@withLock false
                val current = node.toFacts(excludedPackages()) ?: return@withLock false
                if (current.copyOnly || !current.supportsSetText) return@withLock false
                val replacement = running.draft.replacement(transcript, current, final = true) ?: return@withLock false
                node.maxTextLength < 0 || replacement.text.length <= node.maxTextLength
            }
            if (!keepOriginal.isCompleted) {
                if (measure) Log.i("SeliaSpeakQA", "routed_cleanup stage=edit_failed error=${error.javaClass.simpleName} " +
                    "can_insert_original=$canOffer")
                if (!canOffer) throw error
                val offer = if (error is CloudRequestException && error.rateLimited) {
                    R.string.cloud_cleanup_rate_limit_offer
                } else R.string.dictation_cleanup_original_offer
                toast(getString(offer))
                if (withTimeoutOrNull(dictationActionTimeoutMillis()) { keepOriginal.await() } == null) throw error
            }
            return originalTranscript()
        } finally {
            running.keepOriginal = null
            if (session === running) hideRawBubble()
        }
    }

    private suspend fun cancelCleanupForOriginal(running: DictationSession) {
        // Stop blocks new preview writes. Let an accepted write finish before cancelling its worker.
        running.fieldWork.withLock {
            if (session !== running) return
            val editing = running.cleanup.worker
            editing?.cancel()
            cleanupDrain = editing?.takeUnless { it.isCompleted }
        }
    }

    private fun canTranscribeOnDevice(config: SpeakConfig): Boolean {
        val selected = ModelCatalog.byId(config.activeModelId) ?: return false
        val repository = ModelRepository(this)
        if (!config.routingEnabled) return repository.isInstalled(selected)
        val detector = ModelCatalog.byId(config.detectorModelId) ?: return false
        return repository.isInstalled(detector) && (
            config.routes.values.any { ModelCatalog.byId(it)?.let(repository::isInstalled) == true } ||
                config.routingAutomaticFallback &&
                SpeakSettings.automaticFallbackModel(config)?.let(repository::isInstalled) == true
            )
    }

    private enum class OverlayDecision { DECLINE, ACCEPT, WITH_LANGUAGE, ON_DEVICE }

    private suspend fun confirmOverlayAction(
        message: String, @StringRes accept: Int, @StringRes decline: Int, keepOriginal: Deferred<Unit>?,
        alternative: Pair<Int, OverlayDecision>? = null, @StringRes title: Int = R.string.cloud_review_title,
    ): OverlayDecision {
        val decision = CompletableDeferred<OverlayDecision>()
        val dialog = AlertDialog.Builder(dialogContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(accept) { _, _ -> decision.complete(OverlayDecision.ACCEPT) }
            .setNegativeButton(decline) { _, _ -> decision.complete(OverlayDecision.DECLINE) }
            .apply {
                alternative?.let { (label, choice) ->
                    setNeutralButton(label) { _, _ -> decision.complete(choice) }
                }
            }
            .create()
        dialog.setOnDismissListener { decision.complete(OverlayDecision.DECLINE) }
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            // Confirmation must leave input focus on the same editor for the final field check.
            addFlags(WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        try {
            dialog.show()
            return withTimeoutOrNull(CLOUD_REVIEW_TIMEOUT_MS) {
                select {
                    keepOriginal?.onAwait { OverlayDecision.DECLINE }
                    decision.onAwait { it }
                }
            } ?: OverlayDecision.DECLINE
        } finally {
            dialog.dismiss()
        }
    }

    private fun requireCurrentDictation(running: DictationSession) {
        val current = dictationField()?.takeIf { it.refresh() }?.toFacts(excludedPackages())
        if (session === running && state == State.PROCESSING && current != null && running.accepts(current) &&
            UserSettings.accessibilityDisclosureAccepted(this) && SpeakSettings.load(this) == running.saved &&
            CloudTask.entries.all { running.profile(it) == null || running.profile(it) == cloudSettings.active(it) }) return
        if (session === running) {
            cancelSession()
            resetTargetState()
        }
        throw CancellationException("Dictation changed")
    }

    private fun reportDictationFailure(error: Exception, cleanupFailed: Boolean = false) = toast(when (error) {
        is MicrophoneSilencedException -> getString(R.string.microphone_silenced)
        is ModelIntegrityException -> getString(R.string.dictation_model_invalid)
        is LanguageDetectorException -> getString(R.string.dictation_detector_failed)
        is MissingLanguageRouteException -> routeFailureMessage(error)
        is CloudRequestException -> getString(when {
            error.rateLimited -> R.string.cloud_rate_limited
            cleanupFailed -> R.string.cloud_cleanup_failed
            else -> R.string.cloud_transcription_failed
        })
        else -> getString(if (cleanupFailed) R.string.dictation_semantic_failed else R.string.dictation_failed)
    })

    private fun routeFailureMessage(error: MissingLanguageRouteException): String {
        ModelCatalog.byId(error.fallbackModelId)?.let {
            return getString(R.string.dictation_route_fallback_missing, it.name)
        }
        val tag = error.detectedLanguage ?: return getString(R.string.dictation_route_failed)
        val language = Locale.forLanguageTag(tag).getDisplayLanguage(resources.configuration.locales[0])
            .takeIf { it.isNotBlank() && it != tag } ?: return getString(R.string.dictation_route_failed)
        val model = ModelCatalog.byId(error.configuredModelId)
        return if (model == null) getString(R.string.dictation_route_unconfigured, language)
        else getString(R.string.dictation_route_model_missing, model.name, language)
    }

    private fun cancelRecording() {
        if (state != State.LISTENING && state != State.RECORDED && state != State.PROCESSING) return
        if (BuildConfig.DEBUG && session?.phrasePreview == true) {
            batchPhraseEventForTest.get()?.invoke("cancel", SystemClock.elapsedRealtimeNanos())
        }
        cancelSession()
        toast(getString(R.string.recording_cancelled))
        val rollback = rollbackJob
        if (rollback?.isActive == true) {
            cancelledRecordingRefresh = scope.launch {
                rollback.join()
                cancelledRecordingRefresh = null
                if (refreshAfterCancellation) {
                    refreshAfterCancellation = false
                    refreshTarget()
                }
            }
        }
        resetTargetState()
    }

    private fun supportsFormatting(language: String?): Boolean =
        language.isNullOrEmpty() || language in ModelCatalog.formatter.languages

    private suspend fun formatTranscript(
        running: DictationSession, transcript: String, language: String?, finished: Boolean,
        prepareIfNeeded: Boolean = true,
    ): String {
        val input = if (BuildConfig.DEBUG) running.formatterInputForTest?.invoke(transcript, finished) ?: transcript
        else transcript
        return if (supportsFormatting(language)) running.formatting?.format(input, finished, prepareIfNeeded) ?: input
        else input
    }

    private suspend fun applyPreview(
        running: DictationSession, transcript: String? = null, cleanupLanguage: String? = null,
        language: String? = running.config.language,
    ) {
        if (session !== running || state != State.LISTENING || running.previewWritesBlocked) return
        val formatted = if (transcript != null && cleanupLanguage == null) {
            formatTranscript(running, transcript, language, finished = false)
        } else null
        running.fieldWork.withLock {
            if (session !== running || state != State.LISTENING || running.previewWritesBlocked) return
            // A cleanup result can wait behind a raw write, which may have changed the hypothesis.
            val preview: String
            val original: String
            if (transcript == null) {
                val latest = running.cleanup.currentPreview() ?: return
                preview = latest.corrected
                original = latest.transcript
            } else {
                preview = cleanupLanguage?.let { running.cleanup.previewText(transcript, it) } ?: formatted ?: transcript
                original = transcript
            }
            val cueSpoken = SpokenCorrectionCue.occursIn(original, running.config.correctionCue)
            if (cueSpoken && transcript != null && cleanupLanguage != null) running.cleanup.discardPreview()
            val displayed = if (cueSpoken) original else preview
            val applied = applyDraft(running, displayed, lengthFallback = original.takeUnless { it == displayed })
            if (session !== running || state != State.LISTENING) return
            if (applied == DraftWrite.REFUSED || applied == DraftWrite.PREVIEW_SETTLED_LATE) {
                val current = dictationField()?.takeIf { it.refresh() }?.toFacts(excludedPackages())
                if (current != null && running.draft.canRestore(current)) {
                    running.previewWritesBlocked = true
                    running.cleanup.stopPreviews()
                    if (running.phrasePreview) running.stopPreviewInput()
                    return
                }
            }
            when (applied) {
                DraftWrite.PREVIEW_TOO_LONG -> if (running.phrasePreview) running.stopPreviewInput()
                DraftWrite.REFUSED, DraftWrite.REJECTED, DraftWrite.TIMED_OUT, DraftWrite.PREVIEW_SETTLED_LATE -> {
                    if (dictationField() == null) {
                        refreshTarget()
                    } else {
                        cancelSession()
                        resetTargetState()
                        toast(getString(R.string.target_lost))
                    }
                    return
                }
                DraftWrite.APPLIED -> Unit
            }
            // Cleanup can still shorten recognition that did not fit the editor.
            if (!cueSpoken && transcript != null && cleanupLanguage != null) running.cleanup.offer(transcript, cleanupLanguage)
        }
    }

    private enum class DraftWrite { APPLIED, REFUSED, REJECTED, PREVIEW_TOO_LONG, TIMED_OUT, PREVIEW_SETTLED_LATE }
    private enum class AckTimeout { REJECT, DICTATION, SETTLE_FOR_ROLLBACK }

    private suspend fun applyDraft(
        running: DictationSession, text: String, final: Boolean = false, alternative: String? = null,
        alternativeIsShortened: Boolean = false,
        lengthFallback: String? = null,
    ): DraftWrite {
        val draft = running.draft
        val node = dictationField() ?: return DraftWrite.REJECTED
        val excluded = excludedPackages()
        if (!node.refresh()) return DraftWrite.REJECTED
        val current = node.toFacts(excluded) ?: return DraftWrite.REJECTED
        val insertion = if (final) text else draft.previewWithinLimit(text, lengthFallback, node.maxTextLength)
            ?: return if (draft.canRestore(current)) DraftWrite.PREVIEW_TOO_LONG else DraftWrite.REJECTED
        val proposed = draft.replacement(insertion, current, final)
        val result = if (final && lengthFallback != null &&
            (proposed == null || node.maxTextLength >= 0 && proposed.text.length > node.maxTextLength)) {
            draft.replacement(lengthFallback, current, final)
        } else proposed
        if (result == null) return DraftWrite.REJECTED
        val write = PendingFieldWrite(draft, result.text, result.cursor, result.cursor)
        val status = applyFieldWrite(write, node, current, excluded, running, ::dictationField, AckTimeout.DICTATION)
        if (status != DraftWrite.APPLIED && status != DraftWrite.PREVIEW_SETTLED_LATE) return status
        draft.acknowledge(result)
        if (!final) running.lastAcknowledgedPreview = insertion.takeIf { it.isNotBlank() }
        val raw = alternative?.let { draft.originalRecovery(it, result, node.maxTextLength) }
        undo = UndoSnapshot(after = draft.expected, before = draft.original, raw = raw, shortened = alternativeIsShortened)
        return status
    }

    internal fun setField(
        node: AccessibilityNodeInfo, text: String, start: Int, end: Int,
        excluded: Set<String>, draft: FieldDraft? = null,
    ): Boolean {
        if (!node.refresh()) return false
        val current = node.toFacts(excluded) ?: return false
        val write = PendingFieldWrite(draft ?: FieldDraft(FieldSnapshot.from(current)), text, start, end)
        return requestWrite(write, node, current) &&
            observeWrite(write, node, excluded, immediate = true) == WriteStatus.APPLIED
    }

    private suspend fun applyFieldWrite(
        write: PendingFieldWrite,
        node: AccessibilityNodeInfo,
        current: FieldFacts,
        excluded: Set<String>,
        running: DictationSession?,
        focusedField: () -> AccessibilityNodeInfo?,
        timeout: AckTimeout = AckTimeout.REJECT,
        onAccepted: (() -> Unit)? = null,
    ): DraftWrite {
        if (!requestWrite(write, node, current)) return DraftWrite.REFUSED
        onAccepted?.invoke()
        running?.pendingWrite = write
        return try {
            val applied = withTimeoutOrNull(FIELD_ACK_TIMEOUT_MS) {
                var status = observeWrite(write, node, excluded, immediate = true)
                while (status == WriteStatus.WAITING) {
                    awaitFrame()
                    if (session !== running) return@withTimeoutOrNull false
                    val focused = focusedField() ?: return@withTimeoutOrNull false
                    status = observeWrite(write, focused, excludedPackages(), immediate = false)
                }
                status == WriteStatus.APPLIED
            }
            if (applied == null && timeout != AckTimeout.REJECT) {
                val livePreview = timeout == AckTimeout.DICTATION && running != null && state == State.LISTENING
                if (settlePendingWrite(write, owner = running, finishPreview = livePreview)) {
                    return DraftWrite.PREVIEW_SETTLED_LATE
                }
            }
            when (applied) {
                true -> DraftWrite.APPLIED
                false -> DraftWrite.REJECTED
                null -> DraftWrite.TIMED_OUT
            }
        } finally {
            running?.pendingWrite = null
        }
    }

    private fun requestWrite(write: PendingFieldWrite, node: AccessibilityNodeInfo, current: FieldFacts): Boolean {
        if (current.copyOnly) return false
        if (current.text != write.destination.facts.text) return node.writeText(write.destination.facts.text)
        if (FieldTargetPolicy.isFresh(write.destination, current)) return true
        write.selectionRequested = true
        return node.writeSelection(write.start, write.end)
    }

    private fun AccessibilityNodeInfo.writeText(value: String): Boolean {
        if (value.length > MAX_FIELD_CHARS) return false
        if (maxTextLength >= 0 && value.length > maxTextLength) return false
        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                value,
            )
        }
        return performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private fun AccessibilityNodeInfo.writeSelection(start: Int, end: Int): Boolean = performAction(
        AccessibilityNodeInfo.ACTION_SET_SELECTION,
        Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
        },
    )

    internal enum class WriteStatus { APPLIED, WAITING, REJECTED }

    internal class PendingFieldWrite(val draft: FieldDraft, text: String, val start: Int, val end: Int) {
        val destination = FieldSnapshot.from(draft.original.facts.copy(text = text, selectionStart = start, selectionEnd = end))
        val textAtEnd = FieldSnapshot.from(destination.facts.copy(selectionStart = text.length, selectionEnd = text.length))
        var selectionRequested = false

        fun accepts(facts: FieldFacts): Boolean = FieldTargetPolicy.isFresh(draft.expected, facts) ||
            FieldTargetPolicy.isFresh(destination, facts) || !selectionRequested && FieldTargetPolicy.isFresh(textAtEnd, facts)
    }

    internal fun observeWrite(
        write: PendingFieldWrite, node: AccessibilityNodeInfo, excluded: Set<String>, immediate: Boolean,
    ): WriteStatus {
        val current = node.takeIf { it.refresh() }?.toFacts(excluded) ?: return WriteStatus.REJECTED
        if (FieldTargetPolicy.isFresh(write.destination, current)) return WriteStatus.APPLIED
        if (FieldTargetPolicy.isFresh(write.draft.expected, current)) return WriteStatus.WAITING
        if (write.selectionRequested || (!immediate && !FieldTargetPolicy.isFresh(write.textAtEnd, current)) ||
            !write.draft.acknowledgeTextWrite(write.destination.facts.text, current)) return WriteStatus.REJECTED
        write.selectionRequested = true
        if (!node.writeSelection(write.start, write.end)) return WriteStatus.REJECTED
        return observeWrite(write, node, excluded, immediate = false)
    }

    private fun dictationField(): AccessibilityNodeInfo? {
        val activeWindows = windows
        return if (state == State.PROCESSING || keyboardVisible(activeWindows)) focusedEditable(activeWindows) else null
    }

    private suspend fun restoreSessionDraft(running: DictationSession) = running.fieldWork.withLock {
        if (session === running) restoreDraft(running.draft)
    }

    private fun offerPartialPreview(running: DictationSession): Boolean {
        val preview = running.lastAcknowledgedPreview ?: return false
        val restored = dictationField()?.takeIf { it.refresh() }?.toFacts(excludedPackages()) ?: return false
        if (!FieldTargetPolicy.isFresh(running.draft.original, restored)) return false
        offerCopy(preview, message = R.string.copy_partial_result_message)
        return true
    }

    private suspend fun restoreDraft(draft: FieldDraft) {
        val running = session
        if (draft.expected == draft.original) return
        val node = focusedEditable() ?: return
        if (!node.refresh()) return
        val excluded = excludedPackages()
        val facts = node.toFacts(excluded) ?: return
        if (draft.canRestore(facts)) {
            val original = draft.original.facts
            val write = PendingFieldWrite(draft, original.text, original.selectionStart, original.selectionEnd)
            if (applyFieldWrite(write, node, facts, excluded, running, { focusedEditable() }) == DraftWrite.APPLIED) {
                draft.acknowledgeTextWrite(original.text, original)
            } else {
                toast(getString(R.string.dictation_undo_failed))
            }
        }
        hideUndo(clearSnapshot = true)
    }

    private fun cancelSession() {
        cancelPendingStart()
        val running = session
        val pending = running?.pendingWrite
        val liveCleanup = running?.cleanup?.worker
        val processing = processingJob
        session = null
        running?.awaitingFinish?.cancel()
        if (running?.keepOriginal != null) hideRawBubble()
        val captureRelease = capture.cancel()
        running?.input?.close()
        running?.recognition?.cancel()
        running?.formatterPreparation?.cancel()
        running?.cleanup?.cancel()
        liveCleanup?.cancel()
        running?.cleanupVerificationJob?.cancel()
        processing?.cancel()
        processingJob = null
        running?.models?.close()
        if (running != null) rollbackJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (pending != null) settlePendingWrite(pending)
                if (session == null) restoreDraft(running.draft)
            } finally {
                running.formatting?.close()
                captureRelease?.join()
                liveCleanup?.join()
                running.cleanupVerificationJob?.join()
                if (running.awaitsRecognition) running.recognition?.join()
                running.stoppedCapture?.join()
                if (running.cleanupEnabled || running.usesCloud) processing?.join()
            }
        }
    }

    // Continue a late preview only after the editor confirms both its text and caret.
    private suspend fun settlePendingWrite(
        write: PendingFieldWrite, owner: DictationSession? = null, finishPreview: Boolean = false,
    ): Boolean = withTimeoutOrNull(FIELD_ACK_TIMEOUT_MS) {
        while (session === owner) {
            val activeWindows = windows
            val node = focusedEditable(activeWindows) ?: return@withTimeoutOrNull false
            if (!node.refresh()) return@withTimeoutOrNull false
            val excluded = excludedPackages()
            val current = node.toFacts(excluded) ?: return@withTimeoutOrNull false
            if (!write.accepts(current)) return@withTimeoutOrNull false
            val settled = FieldTargetPolicy.isFresh(write.destination, current) ||
                !write.selectionRequested && FieldTargetPolicy.isFresh(write.textAtEnd, current)
            if (settled) {
                if (!finishPreview || state != State.LISTENING || !keyboardVisible(activeWindows)) {
                    write.draft.acknowledgeTextWrite(current.text, current)
                    return@withTimeoutOrNull false
                }
                when (observeWrite(write, node, excluded, immediate = false)) {
                    WriteStatus.APPLIED -> return@withTimeoutOrNull true
                    WriteStatus.REJECTED -> return@withTimeoutOrNull false
                    WriteStatus.WAITING -> Unit
                }
            }
            awaitFrame()
        }
        false
    } ?: false

    private suspend fun verifyModel(
        running: DictationSession, model: ModelSpec, invalidateOnMismatch: Boolean = true,
    ) =
        withContext(Dispatchers.Main.immediate) {
            if (session !== running) throw CancellationException()
            if (invalidateOnMismatch) {
                running.models.verify(model)
            } else {
                running.models.verify(model) {
                    ModelRepository(this@VoiceAccessibilityService).acquireVerified(it, invalidateOnMismatch = false)
                }
            }
        }

    private suspend fun detectLanguage(
        running: DictationSession, samples: FloatArray, provisional: Boolean = false,
        openModel: LocalRecognizer? = null,
        openingDetector: SpeechLanguageDetector? = null,
    ): String? {
        val detector = requireNotNull(ModelCatalog.byId(running.config.detectorModelId))
        return withLanguageDetectorErrors {
            val language = if (openingDetector != null) openingDetector.detect(samples) else {
                verifyModel(running, detector, invalidateOnMismatch = !provisional)
                if (openModel != null) openModel.checkLanguageWithVoxLingua(detector, samples)
                else SpeechLanguageDetector(this, detector).use { it.detect(samples) }
            }
            coroutineContext.ensureActive()
            language
        }
    }

    private suspend fun finishRecognition(
        running: DictationSession,
        samples: FloatArray,
        bounds: SpeechGate.Bounds,
        reusePreview: Boolean,
        config: SpeakConfig = running.config,
    ): SessionRecognition {
        running.batchAudio?.complete(CapturedSpeech(samples, bounds))
        val preview = if (reusePreview) running.recognition?.await() else null
        // A prepared batch result used the full recording and the exact final route.
        if (running.batchAudio != null && preview?.result != null &&
            preview.choice.model.supportsPreparedBatchRouting) return preview
        val measure = BuildConfig.DEBUG && running.config.semanticEnabled && measureNextFinalCleanupForTest.get()
        return dictationRecognition.finish(
            config, preview, running.overflow, samples, bounds,
            verifyModel = {
                val started = if (measure) SystemClock.elapsedRealtime() else 0L
                verifyModel(running, it)
                if (measure && it.role == ModelRole.ASR) Log.i("SeliaSpeakQA", "routed_cleanup stage=verify_speech " +
                    "verify_ms=${SystemClock.elapsedRealtime() - started}")
            },
            previewLanguage = running.previewRouteLanguage.takeIf { reusePreview },
            quietWindow = running.quietWindow.takeIf { reusePreview },
            checkedOpening = running.checkedUnmatchedOpening.takeIf { reusePreview },
            confirmedBatchChange = running.confirmedBatchChange.takeIf { reusePreview },
        ) {
            val started = if (measure) SystemClock.elapsedRealtime() else 0L
            withContext(Dispatchers.Main.immediate) {
                running.fieldWork.withLock { running.cleanup.retireWorker() }
            }
            if (measure) Log.i("SeliaSpeakQA", "routed_cleanup stage=retire_live " +
                "retire_ms=${SystemClock.elapsedRealtime() - started}")
        }
    }

    private suspend fun retryUnmatchedRoute(
        running: DictationSession, samples: FloatArray, bounds: SpeechGate.Bounds, error: MissingLanguageRouteException,
    ): SessionRecognition? {
        if (running.config.routingAutomaticFallback || error.configuredModelId != null) throw error
        val model = SpeakSettings.automaticFallbackModel(running.config) ?: throw error
        if (!withContext(Dispatchers.IO) { ModelRepository(this@VoiceAccessibilityService).isInstalled(model) }) throw error
        restoreSessionDraft(running)
        requireCurrentDictation(running)
        val retry = confirmOverlayAction(getString(R.string.dictation_route_retry_message, model.name),
            R.string.dictation_route_retry, R.string.cancel, null, title = R.string.dictation_route_retry_title)
        if (retry != OverlayDecision.ACCEPT) return null
        requireCurrentDictation(running)
        running.cloudBypassed = true
        val config = running.config.copy(activeModelId = model.id, language = null, routingEnabled = false)
        return finishRecognition(running, samples, bounds, reusePreview = false, config = config).also {
            requireCurrentDictation(running)
        }
    }

    // The model starts loading with the recording. If the user says nothing, it stays ready for the next attempt.
    private suspend fun recognizeDirectBatch(
        running: DictationSession,
        finalAudio: CompletableDeferred<CapturedSpeech>,
        preview: Boolean,
    ): SessionRecognition? = coroutineScope {
        val rate = AudioCapture.SAMPLE_RATE
        val phrases = if (preview) speechGate.PreviewPhrases(rate) else null
        val clauses = if (preview) OrukeetPreviewClauses() else null
        val choice = dictationRecognition.selectModel(running.config, null)
        if (!preview) running.stopPreviewInput()
        try {
            dictationRecognition.recognizeBatch(choice, { verifyModel(running, it) }) { recognizer ->
                var phrase: FloatArray? = null
                while (phrases != null && !phrases.hasSpeech && phrase == null) {
                    // Stop ends the preview. The loaded model still decodes the whole recording.
                    val chunk = running.nextPreviewSamples() ?: break
                    clauses?.accept(chunk)
                    phrase = phrases.accept(chunk)
                }
                if (running.localCleanup && !(BuildConfig.DEBUG && deferCleanupVerificationForTest.get())) {
                    withContext(Dispatchers.Main.immediate) {
                        if (session === running && state == State.LISTENING) {
                            // The session owns this job so the recognizer can return the raw draft independently.
                            running.cleanupVerificationJob = scope.launch {
                                val measure = BuildConfig.DEBUG && measureNextFinalCleanupForTest.get()
                                val started = if (measure) SystemClock.elapsedRealtime() else 0L
                                try {
                                    verifyModel(running, SpeakSettings.semanticModel(running.config), invalidateOnMismatch = false)
                                    if (measure) Log.i("SeliaSpeakQA", "contextual_cleanup_preverified " +
                                        "verify_ms=${SystemClock.elapsedRealtime() - started}")
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    // Check again for final cleanup, which reports errors after publishing the raw draft.
                                }
                            }
                        }
                    }
                }
                if (phrases != null) {
                    publishBatchPhrases(running, recognizer, phrases, phrase, directClauses = clauses)
                    running.stopPreviewInput()
                }
                if (running.overflow) null else finalAudio.await()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (choice.model.id == ModelCatalog.ORUKEET_MODEL_ID) throw error
            // Early loading is optional. Keep recording and let Stop try again and report the reason.
            null
        } finally {
            running.stopPreviewInput()
        }
    }

    private suspend fun publishBatchPhrases(
        running: DictationSession,
        recognizer: LocalRecognizer,
        phrases: SpeechGate.PreviewPhrases,
        firstPhrase: FloatArray?,
        routeLanguage: String? = null,
        quietWindow: IntRange? = null,
        firstOnly: Boolean = false,
        checkedCzechOpening: FloatArray? = null,
        onTailLanguageChange: ((String, FloatArray, Int?) -> Unit)? = null,
        directClauses: OrukeetPreviewClauses? = null,
    ): Boolean {
        var phrase = firstPhrase
        val text = StringBuilder()
        val liveCleanup = running.cleanup.worker != null &&
            dictationRecognition.allowsLiveCleanup(running.config, recognizer.spec)
        var detectedLanguage: String? = null
        while (running.needsPreviewSamples()) {
            if (phrase == null) {
                val chunk = running.nextPreviewSamples() ?: break
                directClauses?.accept(chunk)
                phrase = phrases.accept(chunk)
            }
            var audio = phrase ?: continue
            phrase = null
            if (!running.needsPreviewSamples()) break
            if (quietWindow != null) {
                val speech = try {
                    findConfirmedQuietSpeech(this, audio)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: RuntimeException) {
                    return false
                } ?: continue
                audio = speech.trim(audio)
                audio.amplifyQuietAudio()
            }
            if (checkedCzechOpening != null && audio.size > checkedCzechOpening.size) {
                val tail = audio.copyOfRange(audio.size - checkedCzechOpening.size, audio.size)
                val czechTail = try {
                    dictationRecognition.canCheckVoxLinguaWithBatchModel() && withLanguageDetectorErrors {
                        val detector = checkNotNull(ModelCatalog.byId(running.config.detectorModelId))
                        verifyModel(running, detector, invalidateOnMismatch = false)
                        recognizer.withVoxLinguaDetector(detector) { detect ->
                            val label = detect(tail)
                            coroutineContext.ensureActive()
                            if (onTailLanguageChange != null && label != null && label != "cs" &&
                                label in running.config.routes && tail.size > VOX_MIN_ROUTING_TAIL_SAMPLES) {
                                val suffix = tail.copyOfRange(tail.size - VOX_MIN_ROUTING_TAIL_SAMPLES, tail.size)
                                val shorterLabel = detect(suffix)
                                coroutineContext.ensureActive()
                                if (shorterLabel == label) {
                                    val start = phrases.lastSpan?.let { it.last + 1 - suffix.size }
                                    onTailLanguageChange(label, suffix, start)
                                }
                                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting",
                                    "Czech preview ending language=$label shorter=$shorterLabel")
                            }
                            label == "cs"
                        }
                    }
                } catch (_: LanguageDetectorException) {
                    false
                } catch (_: ModelIntegrityException) {
                    false
                }
                if (!czechTail) audio = checkedCzechOpening
                if (!running.needsPreviewSamples()) break
            }
            val probe = if (BuildConfig.DEBUG && firstOnly &&
                (recognizer.spec.id == ModelCatalog.PARAKEET_V3_MODEL_ID || checkedCzechOpening != null)) {
                batchPhraseEventForTest.get()
            } else null
            val result = try {
                probe?.invoke("decode", SystemClock.elapsedRealtimeNanos())
                previewBatchPhrase(recognizer, audio)
            } finally {
                probe?.invoke("decoded", SystemClock.elapsedRealtimeNanos())
            } ?: return false
            val part = result.text
            detectedLanguage = detectedLanguage ?: result.language
            if (part.isEmpty()) {
                if (firstOnly) break
                continue
            }
            val separator = if (text.isEmpty()) "" else " "
            if (part.length + separator.length > LocalRecognizer.MAX_TRANSCRIPT_CHARS - text.length) break
            text.append(separator).append(part)
            val cleanupLanguage = if (liveCleanup) (detectedLanguage ?: routeLanguage).orEmpty() else null
            withContext(Dispatchers.Main.immediate) {
                if (!running.needsPreviewSamples()) return@withContext
                if (state == State.LISTENING && session === running) running.quietWindow = quietWindow
                applyPreview(running, text.toString(), cleanupLanguage, detectedLanguage ?: routeLanguage)
            }
            if (firstOnly) break
            if (directClauses != null && running.needsPreviewSamples()) {
                try {
                    recognizer.prepareOrukeetClause(directClauses, running::needsPreviewSamples)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: RuntimeException) {
                    // Stop can decode this clause from the full recording.
                }
            }
        }
        return true
    }

    private suspend fun previewBatchPhrase(recognizer: LocalRecognizer, audio: FloatArray): RecognitionResult? = try {
        recognizer.transcribe(
            audio, splitOrukeetAtPauses = true, recoverOrukeetOmissions = false,
            rememberOrukeetPreview = recognizer.spec.id == ModelCatalog.ORUKEET_MODEL_ID,
        )
    } catch (error: CancellationException) {
        throw error
    } catch (_: RuntimeException) {
        null // A failed preview can still leave a usable full recording.
    }

    private suspend fun recognizeWhileRecording(
        running: DictationSession, previewNeeded: Boolean, finishUncertainPreview: Boolean = false,
    ): SessionRecognition? {
        suspend fun stillListening() = withContext(Dispatchers.Main.immediate) {
            session === running && state == State.LISTENING
        }
        fun selectPreviewModel(language: String?, allowAutomaticFallback: Boolean = false): RecognitionChoice? = try {
            dictationRecognition.selectModel(running.config, language, allowAutomaticFallback = allowAutomaticFallback)
        } catch (_: MissingLanguageRouteException) {
            null
        }
        var openingDetector: SpeechLanguageDetector? = null
        fun closeOpeningDetector() {
            val detector = openingDetector
            openingDetector = null
            detector?.close()
        }
        var earlyOrukeet: LocalRecognizer? = null
        fun closeEarlyOrukeet() {
            val recognizer = earlyOrukeet
            earlyOrukeet = null
            recognizer?.close()
        }
        try {
            if (running.overflow) return null
            var quietChoice: RecognitionChoice? = null
            var quietOpening: FloatArray? = null
            var shortChoice: RecognitionChoice? = null
            val preparesOpening = previewNeeded && running.config.routingEnabled &&
                running.config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID
            val shortRoute = if (preparesOpening && !running.config.routingFallbackOnLanguageChange) {
                selectPreviewModel("en")?.takeIf { it.model.id == "zipformer-en-streaming" }
            } else null
            suspend fun prepareOpening() {
                if (running.overflow || !stillListening()) return
                try {
                    val spec = checkNotNull(ModelCatalog.byId(running.config.detectorModelId))
                    verifyModel(running, spec, invalidateOnMismatch = false)
                    if (running.overflow || !stillListening()) return
                    val detector = SpeechLanguageDetector(this, spec)
                    openingDetector = detector
                    detector.prepareVoxLingua()
                    if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "preview detector prepared")
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    closeOpeningDetector()
                } catch (_: LinkageError) {
                    closeOpeningDetector()
                }
            }
            val shortOpening: (suspend (FloatArray) -> Boolean)? = shortRoute?.let { route ->
                shortOpening@{ audio ->
                    val detector = openingDetector ?: return@shortOpening false
                    if (running.overflow || !stillListening()) return@shortOpening false
                    try {
                        val label = detectLanguage(running, audio, provisional = true, openingDetector = detector)
                        if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "short preview language=$label")
                        if (label == route.language && !running.overflow && stillListening()) shortChoice = route
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        closeOpeningDetector()
                    } catch (_: LinkageError) {
                        closeOpeningDetector()
                    }
                    shortChoice != null
                }
            }
            var routedPrefix = if (!running.config.routingEnabled) null else {
                val checkQuiet: (suspend (FloatArray) -> SpeechGate.Bounds?)? =
                    if (BuildConfig.DEBUG && quietRoutePreviewForTest.get() && previewNeeded) {
                        { audio ->
                            try {
                                val recovered = findConfirmedQuietSpeech(this, audio)
                                if (BuildConfig.DEBUG && recovered == null) {
                                    Log.d("SeliaSpeakRouting", "quiet preview rejected by VAD")
                                }
                                if (recovered == null || !stillListening()) null else {
                                    val boosted = audio.copyOf().apply { amplifyQuietAudio() }
                                    val samples = boosted.copyOfRange(recovered.routingStart, boosted.size)
                                    quietChoice = selectPreviewModel(detectLanguage(running, samples, provisional = true))
                                        ?.takeIf { it.model.directLivePreview }
                                    when {
                                        quietChoice?.model?.streaming == true -> boosted.copyInto(audio)
                                        quietChoice != null -> quietOpening = recovered.trim(boosted)
                                    }
                                    recovered.takeIf { quietChoice != null }
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                null
                            }
                        }
                    } else null
                try {
                    speechGate.readRoutedPrefix(
                        AudioCapture.SAMPLE_RATE, checkQuiet,
                        prepareOpening = if (preparesOpening) ::prepareOpening else null,
                        acceptShortOpening = shortOpening, nextChunk = running::nextPreviewSamples,
                    )
                } catch (error: IllegalArgumentException) {
                    if (!running.overflow) throw error
                    return null
                }
            }
            if (running.overflow) return null
            var prefix = routedPrefix?.takeUnless { it.quiet }?.languageAudio()
            if (!previewNeeded) {
                return prefix?.let {
                    prepareRoutedBatchFromPrefix(running, it, ::stillListening) ?: prepareRoutedOrukeet(running, it)
                }
            }
            if (routedPrefix?.quiet == true && !stillListening()) return null
            if (BuildConfig.DEBUG && routedPrefix?.quiet == true) {
                Log.d("SeliaSpeakRouting", "quiet preview route language=${quietChoice?.language}")
            }
            suspend fun detectPreviewLanguage(
                audio: FloatArray, retry: Boolean = false, openOrukeet: LocalRecognizer? = null,
            ): String? {
                val started = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
                val label = detectLanguage(
                    running, audio, provisional = true, openModel = openOrukeet, openingDetector = openingDetector,
                )
                if (BuildConfig.DEBUG) {
                    val phase = if (retry) "retry" else "prefix samples=${audio.size}"
                    Log.d("SeliaSpeakRouting", "preview $phase language=$label detect_ms=${SystemClock.elapsedRealtime() - started}")
                }
                return label
            }
            fun selectOrukeetFallback(language: String?): RecognitionChoice? {
                if (!running.config.routingAutomaticFallback) return null
                return selectPreviewModel(language, allowAutomaticFallback = true)?.takeIf {
                    it.model.id == ModelCatalog.ORUKEET_MODEL_ID && it.language == null
                }
            }
            var previewChoice = quietChoice
            var checkedLongerWindow = false
            try {
                if (prefix != null) {
                    // Early Stop uses the trimmed final recording for language detection.
                    if (!stillListening()) return null
                    val label = if (shortChoice == null) detectPreviewLanguage(prefix) else null
                    previewChoice = shortChoice ?: selectPreviewModel(label)
                    if (previewChoice == null && running.config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID) {
                        val opening = checkNotNull(routedPrefix)
                        val fallback = label?.let(::selectOrukeetFallback)?.model?.takeIf { label in it.languages }
                        val earlyFallback = fallback?.takeIf {
                            !running.config.semanticEnabled && it == soleRoutedOrukeet(running.config) &&
                                dictationRecognition.canCheckVoxLinguaWithBatchModel(it)
                        }
                        val (extended, audio, selected) = coroutineScope {
                            suspend fun extend() = opening.extendLanguageWindow(
                                ROUTING_PREVIEW_RETRY_SAMPLES, running::nextPreviewSamples,
                            )
                            val openingWindow = earlyFallback?.let { async { extend() } }
                            // Hash an eligible fallback while gathering the longer window. The retry still chooses the model.
                            val verification = fallback?.takeIf { earlyFallback == null }?.let { model ->
                                launch {
                                    val started = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
                                    try {
                                        verifyModel(running, model, invalidateOnMismatch = false)
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        return@launch // The selected route verifies again if this check failed.
                                    }
                                    if (BuildConfig.DEBUG) {
                                        Log.d("SeliaSpeakRouting", "preview fallback verified verify_ms=${SystemClock.elapsedRealtime() - started}")
                                    }
                                }
                            }
                            try {
                                if (earlyFallback != null) {
                                    closeOpeningDetector()
                                    try {
                                        verifyModel(running, earlyFallback, invalidateOnMismatch = false)
                                        if (stillListening() && running.needsPreviewSamples() &&
                                            dictationRecognition.canCheckVoxLinguaWithBatchModel(earlyFallback)) {
                                            coroutineContext.ensureActive()
                                            if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "preview fallback opening")
                                            earlyOrukeet = dictationRecognition.openSpeechModel(RecognitionChoice(earlyFallback, null))
                                        }
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        // Retry through the usual detector and route when opening fails.
                                    }
                                }
                                val extendedPrefix = (if (openingWindow == null) extend() else openingWindow.await())
                                    ?: return@coroutineScope null
                                if (running.overflow || !stillListening()) return@coroutineScope null
                                val retryAudio = extendedPrefix.languageAudio()
                                suspend fun retryLanguage(): String? {
                                    val recognizer = earlyOrukeet
                                    if (recognizer != null && dictationRecognition.canCheckVoxLinguaWithBatchModel()) {
                                        try {
                                            return detectPreviewLanguage(retryAudio, retry = true, openOrukeet = recognizer)
                                        } catch (_: LanguageDetectorException) {
                                            // Retry after releasing Orukeet's native slot.
                                        }
                                    }
                                    closeEarlyOrukeet()
                                    return detectPreviewLanguage(retryAudio, retry = true)
                                }
                                val retryChoice = try {
                                    val retryLabel = retryLanguage()
                                    (selectPreviewModel(retryLabel) ?: selectOrukeetFallback(retryLabel))
                                        ?.takeIf {
                                            it.model.directLivePreview || (ModelCatalog.supportsRoutedBatchPreparation(it.model.id) &&
                                                canPrepareRoutedBatch(running.config))
                                        }
                                } catch (error: Exception) {
                                    if (error !is LanguageDetectorException && error !is ModelIntegrityException) throw error
                                    null
                                }
                                if (retryChoice?.model == fallback) verification?.join()
                                Triple(extendedPrefix, retryAudio, retryChoice)
                            } finally {
                                verification?.cancel()
                            }
                        } ?: return earlyOrukeet?.let { finishRoutedOrukeetPreview(running, it) }
                        routedPrefix = extended
                        prefix = audio
                        checkedLongerWindow = true
                        previewChoice = selected
                    }
                } else if (previewChoice == null) {
                    previewChoice = selectPreviewModel(null)
                }
            } catch (error: Exception) {
                if (error !is LanguageDetectorException && error !is ModelIntegrityException) throw error
                // Preview is optional. Stop can retry detection with the saved audio.
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "preview detector deferred until Stop")
                return null
            } finally {
                closeOpeningDetector()
            }
            val choice = previewChoice
            if (choice?.model != earlyOrukeet?.spec) closeEarlyOrukeet()
            // A recovered preview does not qualify as the initial route for bilingual fallback.
            running.previewRouteLanguage = choice?.language?.takeUnless { checkedLongerWindow || shortChoice != null }
            if (choice != null && ModelCatalog.supportsRoutedBatchPreparation(choice.model.id) &&
                canPrepareRoutedBatch(running.config)) {
                val parakeet = choice.model.id == ModelCatalog.PARAKEET_V3_MODEL_ID
                val bilingualPhrases = parakeet && !running.cleanupEnabled && choice.language != null &&
                    running.config.routingFallbackOnLanguageChange &&
                    SpeakSettings.automaticFallbackModel(running.config)?.id == choice.model.id
                val czechOpeningPhrase = choice.model.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID &&
                    running.previewRouteLanguage == "cs" && running.config.routingFallbackOnLanguageChange &&
                    !running.cleanupEnabled
                val probe = BuildConfig.DEBUG && parakeetPhraseProbeForTest.get() && parakeet
                val previewOpening = routedPrefix?.previewAudio.takeIf { bilingualPhrases || czechOpeningPhrase || probe }
                return prepareRoutedBatch(running, choice, ::stillListening, previewOpening,
                    firstPreviewPhraseOnly = !bilingualPhrases, checkedCzechOpening = prefix.takeIf { czechOpeningPhrase },
                    previewCaptureOffset = routedPrefix?.captureOffset.takeIf { czechOpeningPhrase })
            }
            if (choice?.model?.id == ModelCatalog.ORUKEET_MODEL_ID && routedPrefix != null) {
                val listening = withContext(Dispatchers.Main.immediate) {
                    val active = session === running && state == State.LISTENING && running.needsPreviewSamples()
                    if (active) running.phrasePreview = true
                    active
                }
                if (!listening) return earlyOrukeet?.let { finishRoutedOrukeetPreview(running, it) }
                val recognizer = earlyOrukeet ?: try {
                    val started = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
                    verifyModel(running, choice.model, invalidateOnMismatch = false)
                    if (!running.needsPreviewSamples()) return null
                    val verified = if (BuildConfig.DEBUG) SystemClock.elapsedRealtime() else 0L
                    dictationRecognition.openSpeechModel(choice).also {
                        if (BuildConfig.DEBUG) {
                            Log.d("SeliaSpeakRouting", "preview Orukeet setup verify_ms=${verified - started} " +
                                "open_ms=${SystemClock.elapsedRealtime() - verified}")
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    return null // Stop still verifies and transcribes the full recording.
                }
                earlyOrukeet = null // The use block now owns the early recognizer as well.
                recognizer.use {
                    if (BuildConfig.DEBUG) {
                        Log.d("SeliaSpeakRouting", "preview model=${choice.model.id} language=${choice.language}")
                    }
                    // The routing check already confirmed this opening. Do not wait for a phrase boundary to show it.
                    quietOpening?.let { opening ->
                        val text = previewBatchPhrase(it, opening)?.text.orEmpty()
                        if (BuildConfig.DEBUG) {
                            Log.d("SeliaSpeakRouting", "quiet Orukeet opening samples=${opening.size} chars=${text.length}")
                        }
                        if (text.isNotBlank()) withContext(Dispatchers.Main.immediate) {
                            if (session === running && state == State.LISTENING) running.quietWindow = routedPrefix.quietWindow
                            val cleanupLanguage = choice.language.orEmpty().takeIf {
                                running.cleanup.worker != null && dictationRecognition.allowsLiveCleanup(running.config, choice.model)
                            }
                            applyPreview(running, text, cleanupLanguage, choice.language)
                        }
                    }
                    val phraseGate = if (routedPrefix.quiet) SpeechGate(minimumRms = QUIET_SPEECH_RMS) else speechGate
                    val phrases = phraseGate.PreviewPhrases(AudioCapture.SAMPLE_RATE)
                    if (!publishBatchPhrases(
                            running, it, phrases, phrases.accept(routedPrefix.previewAudio), choice.language, routedPrefix.quietWindow,
                        ) || routedPrefix.quiet) return null
                    return finishRoutedOrukeetPreview(running, it)
                }
            }
            if (choice == null || !running.config.livePreview || !choice.model.streaming ||
                running.draft.original.selectedText.isNotEmpty()) {
                if (prefix != null && choice == null) {
                    return prepareRoutedOrukeet(running, prefix, previewPrepared = true)
                }
                if (BuildConfig.DEBUG && choice != null && !choice.model.streaming) {
                    Log.d("SeliaSpeakRouting", "preview batch route language=${choice.language}")
                }
                // A route that cannot preview leaves the decision to the final audio.
                return null
            }
            val liveCleanup = running.cleanup.worker != null && dictationRecognition.allowsLiveCleanup(running.config, choice.model)
            var lastText = ""
            val finishDeferred: (suspend (LocalRecognizer, SessionRecognition) -> SessionRecognition)? =
                running.batchAudio?.takeIf { finishUncertainPreview && choice.model.id == "zipformer-en-streaming" }?.let { finalAudio ->
                    { recognizer, deferred ->
                        dictationRecognition.finishWithOpenModel(
                            running.config, recognizer, finalAudio.await(), running.previewRouteLanguage,
                            checkedOpening = running.checkedUnmatchedOpening,
                            verifyDetector = { verifyModel(running, it) }, streamingPreview = deferred,
                        )
                    }
                }
            val preview = dictationRecognition.recognizeStreamingPreview(
                choice, routedPrefix, running.input, { running.overflow },
                { verifyModel(running, it, invalidateOnMismatch = routedPrefix == null) },
                config = running.config,
                // An alternate opening window is provisional until Stop checks the whole recording.
                requiresFinalLanguageCheck = checkedLongerWindow || shortChoice != null,
                finishDeferred = finishDeferred,
                stillListening = ::stillListening,
                stopPreviewAfterHandoff = (running::stopPreviewInput).takeUnless { running.cleanupEnabled },
            ) { partial ->
                if (partial.text.isNotBlank() && partial.text != lastText) {
                    withContext(Dispatchers.Main.immediate) {
                        if (session === running && state == State.LISTENING) {
                            val cleanupLanguage = if (liveCleanup) partial.language ?: choice.language.orEmpty() else null
                            running.quietWindow = routedPrefix?.quietWindow
                            applyPreview(running, partial.text, cleanupLanguage, partial.language ?: choice.language)
                        }
                    }
                    lastText = partial.text
                }
            }.takeUnless { routedPrefix?.quiet == true }
            val warmFallback = preview?.warmFallback ?: return preview
            if (running.cleanupEnabled || running.quietWindow != null) return preview
            // The streaming recognizer is closed and the capture retains all remaining samples.
            running.stopPreviewInput()
            return prepareRoutedBatch(running, warmFallback, ::stillListening,
                streamingPreview = preview) ?: preview
        } finally {
            try {
                try {
                    closeOpeningDetector()
                } finally {
                    closeEarlyOrukeet()
                }
            } finally {
                running.stopPreviewInput()
            }
        }
    }

    private suspend fun finishRoutedOrukeetPreview(
        running: DictationSession,
        recognizer: LocalRecognizer,
        checkedOpening: Pair<FloatArray, String?>? = null,
    ): SessionRecognition? {
        if (running.overflow || running.config.detectorModelId != ModelCatalog.VOXLINGUA_MODEL_ID) return null
        val stopping = withContext(Dispatchers.Main.immediate) { session === running && state == State.PROCESSING }
        if (!stopping) return null
        val speech = running.batchAudio?.await() ?: return null
        return try {
            dictationRecognition.finishWithOpenModel(
                running.config, recognizer, speech, running.previewRouteLanguage, checkedOpening,
                verifyDetector = { verifyModel(running, it) },
            )
        } catch (_: LanguageDetectorException) {
            null // Check both final windows with the primary slot after Orukeet closes.
        }
    }

    private fun canPrepareRoutedBatch(config: SpeakConfig): Boolean = config.routingEnabled &&
        !config.semanticEnabled && config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID &&
        config.routes.values.any(ModelCatalog::supportsRoutedBatchPreparation)

    private suspend fun prepareRoutedBatchFromPrefix(
        running: DictationSession, prefix: FloatArray, stillListening: suspend () -> Boolean,
    ): SessionRecognition? {
        if (!canPrepareRoutedBatch(running.config)) return null
        val work = dictationRecognition.nativeWork
        if (!work.tryLock()) return null
        try {
            if (running.overflow || !stillListening()) return null
            val fallbackLanguages = if (!running.config.livePreview && running.config.routingFallbackOnLanguageChange) {
                SpeakSettings.automaticFallbackModel(running.config)?.languages.orEmpty()
            } else emptySet()
            val choice = try {
                val detected = detectLanguage(running, prefix, provisional = true)
                if (detected !in fallbackLanguages &&
                    !ModelCatalog.supportsRoutedBatchPreparation(running.config.routes[detected])) return null
                dictationRecognition.selectModel(running.config, detected, allowAutomaticFallback = false)
            } catch (_: LanguageDetectorException) {
                return null
            } catch (_: ModelIntegrityException) {
                return null
            } catch (_: MissingLanguageRouteException) {
                return null
            }
            if (choice.language in fallbackLanguages) {
                // A matched streaming route can supply the opening language without a preview worker.
                running.previewRouteLanguage = choice.language
            }
            if (!ModelCatalog.supportsRoutedBatchPreparation(choice.model.id)) return null
            return prepareRoutedBatch(running, choice, stillListening)
        } finally {
            work.unlock()
        }
    }

    // Callers own nativeWork before opening a batch recognizer.
    private suspend fun prepareRoutedBatch(
        running: DictationSession, choice: RecognitionChoice, stillListening: suspend () -> Boolean,
        previewOpening: FloatArray? = null,
        firstPreviewPhraseOnly: Boolean = true,
        streamingPreview: SessionRecognition? = null,
        checkedCzechOpening: FloatArray? = null,
        previewCaptureOffset: Int? = null,
    ): SessionRecognition? {
        val finalAudio = running.batchAudio ?: return null
        try {
            if (running.overflow || !stillListening()) return null
            if (!dictationRecognition.canCheckVoxLinguaWithBatchModel(choice.model)) return null
            verifyModel(running, choice.model, invalidateOnMismatch = false)
            if (running.overflow || !stillListening() ||
                !dictationRecognition.canCheckVoxLinguaWithBatchModel(choice.model)) return null
            // The full capture continues after the prefix reader closes.
            if (previewOpening == null) running.stopPreviewInput()
            if (running.overflow) return null
            val observeWarmup = if (BuildConfig.DEBUG && streamingPreview != null) orukeetWarmupForTest.get() else null
            var endingRetry: DictationRecognition.EndingRetry? = null
            var warmFallback: RecognitionChoice? = null
            val czechFallback = checkedCzechOpening?.let { SpeakSettings.automaticFallbackModel(running.config) }
                ?.takeIf { it.id == ModelCatalog.ORUKEET_MODEL_ID }
            observeWarmup?.invoke(false)
            coroutineContext.ensureActive()
            if (BuildConfig.DEBUG && streamingPreview != null) {
                Log.d("SeliaSpeakRouting", "opening model=${choice.model.id} after live language change")
            }
            val primary = dictationRecognition.openSpeechModel(choice).use { recognizer ->
                if (!dictationRecognition.canCheckVoxLinguaWithBatchModel()) return null
                if (BuildConfig.DEBUG && stillListening()) {
                    Log.d("SeliaSpeakRouting", "prepared model=${choice.model.id} language=${choice.language}")
                }
                if (previewOpening != null) {
                    val listening = withContext(Dispatchers.Main.immediate) {
                        val active = session === running && state == State.LISTENING && running.needsPreviewSamples()
                        if (active) running.phrasePreview = true
                        active
                    }
                    if (listening) {
                        val phrases = speechGate.PreviewPhrases(AudioCapture.SAMPLE_RATE)
                        publishBatchPhrases(running, recognizer, phrases, phrases.accept(previewOpening), choice.language,
                            firstOnly = firstPreviewPhraseOnly, checkedCzechOpening = checkedCzechOpening,
                            onTailLanguageChange = czechFallback?.let { fallback -> { language, window, start ->
                                warmFallback = try {
                                    dictationRecognition.selectModel(running.config, language, previewLanguage = choice.language)
                                        .takeIf { it.model == fallback && it.language == null }
                                } catch (_: MissingLanguageRouteException) {
                                    null
                                }
                                if (previewCaptureOffset != null && start != null && warmFallback != null) {
                                    val from = previewCaptureOffset + start
                                    running.confirmedBatchChange = ConfirmedLiveEnding(language, from until from + window.size, window)
                                    if (BuildConfig.DEBUG) {
                                        batchPhraseEventForTest.get()?.invoke("batch_change_confirmed", SystemClock.elapsedRealtimeNanos())
                                    }
                                }
                            } })
                    }
                    running.stopPreviewInput()
                    if (running.overflow) return null
                }
                val alternate = warmFallback
                if (alternate != null && stillListening() &&
                    dictationRecognition.canCheckVoxLinguaWithBatchModel(alternate.model)) return@use null
                dictationRecognition.finishWithOpenModel(running.config, recognizer, finalAudio.await(), running.previewRouteLanguage,
                    checkedOpening = running.checkedUnmatchedOpening.takeIf { streamingPreview != null },
                    verifyDetector = { verifyModel(running, it) }, preparedParakeetLanguage = choice.language,
                    streamingPreview = streamingPreview,
                    confirmedBatchChange = running.confirmedBatchChange,
                    captureEndingRetry = if (streamingPreview != null) { retry -> endingRetry = retry } else null)
            }
            if (primary == null) {
                val alternate = checkNotNull(warmFallback)
                // FastConformer has released the native slot. Stop still routes the full recording.
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "preparing model=${alternate.model.id} after Czech preview")
                if (BuildConfig.DEBUG) {
                    batchPhraseEventForTest.get()?.invoke("batch_change_handoff", SystemClock.elapsedRealtimeNanos())
                }
                return prepareRoutedBatch(running, alternate, stillListening)
            }
            if (primary.result != null) observeWarmup?.invoke(true)
            return dictationRecognition.recoverEmptyEnding(primary, endingRetry) { verifyModel(running, it) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: MissingLanguageRouteException) {
            throw error // The full recording has already been checked.
        } catch (_: Exception) {
            return null // Stop checks the complete recording with the ordinary routing path.
        }
    }

    private suspend fun prepareOnlyRoutedOrukeet(
        running: DictationSession,
        finalAudio: CompletableDeferred<CapturedSpeech>,
        model: ModelSpec,
        stillListening: suspend () -> Boolean,
        window: Deferred<FloatArray?>,
    ): SessionRecognition? {
        val work = dictationRecognition.nativeWork
        if (!dictationRecognition.canCheckVoxLinguaWithBatchModel(model) || !work.tryLock()) return null
        try {
            val recognizer = try {
                if (!stillListening()) return null
                verifyModel(running, model, invalidateOnMismatch = false)
                if (!stillListening() || !dictationRecognition.canCheckVoxLinguaWithBatchModel(model)) return null
                if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "batch route files verified model=${model.id}")
                if (running.overflow) return null
                coroutineContext.ensureActive()
                dictationRecognition.openSpeechModel(RecognitionChoice(model, null))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Stop owns errors if speculative verification or loading fails.
                return null
            }
            return recognizer.use {
                if (!dictationRecognition.canCheckVoxLinguaWithBatchModel()) return null
                if (BuildConfig.DEBUG && stillListening()) {
                    Log.d("SeliaSpeakRouting", "prepared model=${model.id} language=pending")
                }
                // Long recordings already have the complete opening window before Stop.
                val opening = window.await()
                if (running.overflow) return null
                val checkedOpening = if (opening != null && stillListening() &&
                    dictationRecognition.canCheckVoxLinguaWithBatchModel()) {
                    try {
                        val language = detectLanguage(running, opening, provisional = true, openModel = recognizer)
                        if (BuildConfig.DEBUG) Log.d("SeliaSpeakRouting", "prepared VoxLingua with Orukeet open language=$language")
                        opening to language
                    } catch (_: LanguageDetectorException) {
                        null
                    } catch (_: ModelIntegrityException) {
                        null
                    }
                } else null
                // Stop applies the route from the full capture, reusing only an identical window.
                finalAudio.await()
                finishRoutedOrukeetPreview(running, recognizer, checkedOpening)
            }
        } finally {
            work.unlock()
        }
    }

    private suspend fun prepareRoutedOrukeet(
        running: DictationSession, prefix: FloatArray,
        previewPrepared: Boolean = false,
    ): SessionRecognition? {
        val finalAudio = running.batchAudio ?: return null
        val config = running.config
        if (ModelCatalog.ORUKEET_MODEL_ID !in config.routes.values &&
            !(config.routingAutomaticFallback && SpeakSettings.automaticFallbackModel(config)?.id == ModelCatalog.ORUKEET_MODEL_ID)
        ) return null
        suspend fun stillListening() = withContext(Dispatchers.Main.immediate) {
            session === running && state == State.LISTENING && !running.overflow
        }
        suspend fun readWindow() = speechGate.readFinalLanguageWindow(
            prefix, AudioCapture.SAMPLE_RATE, ROUTING_FINAL_SAMPLES, running::nextPreviewSamples,
        )?.takeIf { stillListening() }?.also { running.stopPreviewInput() }

        suspend fun prepare(awaitWindow: suspend () -> FloatArray?) = dictationRecognition.prepareRoutedOrukeet(
            config, candidate = null,
            awaitWindow = awaitWindow,
            verifyModel = { verifyModel(running, it) },
            detectLanguage = { audio ->
                detectLanguage(running, audio, provisional = true).also { language ->
                    if (running.config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID &&
                        audio.size == ROUTING_FINAL_SAMPLES && language !in running.config.routes) {
                        running.checkedUnmatchedOpening = audio to language
                    }
                }
            },
            verifyCandidate = { verifyModel(running, it, invalidateOnMismatch = false) },
            previewLanguage = running.previewRouteLanguage.takeUnless { config.livePreview },
            previewPrepared = if (previewPrepared) { recognizer, window ->
                val listening = withContext(Dispatchers.Main.immediate) {
                    session === running && state == State.LISTENING
                }
                if (listening) {
                    val result = previewBatchPhrase(recognizer, window)
                    if (result != null && result.text.isNotBlank()) withContext(Dispatchers.Main.immediate) {
                        val cleanupLanguage = if (running.cleanup.worker != null &&
                            dictationRecognition.allowsLiveCleanup(running.config, recognizer.spec)
                        ) result.language.orEmpty() else null
                        applyPreview(running, result.text, cleanupLanguage, result.language)
                        if (BuildConfig.DEBUG && session === running && state == State.LISTENING) {
                            Log.d("SeliaSpeakRouting", "prepared phrase preview published")
                        }
                    }
                }
            } else null,
            finalAudio = finalAudio::await,
        )
        // The live preview worker already owns nativeWork.
        if (previewPrepared) return prepare(::readWindow)

        return coroutineScope {
            val soleModel = soleRoutedOrukeet(config)
            // The input must keep draining while the native recognizer is initialized.
            val opening = async { readWindow() }
            if (soleModel != null && !config.semanticEnabled && config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID) {
                val prepared = prepareOnlyRoutedOrukeet(running, finalAudio, soleModel, ::stillListening, opening)
                if (prepared != null) return@coroutineScope prepared
            }
            val verification = if (soleModel != null) launch {
                if (!stillListening()) return@launch
                try {
                    verifyModel(running, soleModel, invalidateOnMismatch = false)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Preparation and Stop still verify the eventual route.
                    return@launch
                }
                if (BuildConfig.DEBUG && stillListening()) {
                    Log.d("SeliaSpeakRouting", "batch route files verified model=${soleModel.id}")
                }
            } else null
            // Collect audio and verify any sole candidate without taking the native recognition slot.
            val window = opening.await()
            if (window == null) {
                verification?.cancel()
                return@coroutineScope null
            }
            dictationRecognition.nativeWork.withLock {
                if (stillListening()) prepare { window } else {
                    verification?.cancel()
                    null
                }
            }
        }
    }

    private fun soleRoutedOrukeet(config: SpeakConfig): ModelSpec? =
        ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID)?.takeIf { model ->
            config.routes.values.all { it == model.id } &&
                (!config.routingAutomaticFallback || SpeakSettings.automaticFallbackModel(config)?.id == model.id)
        }

    private fun openWritingPanel(expected: FieldSnapshot? = null, instruction: String? = null) {
        if (state != State.READY || configuration?.writingTools != true || pendingStart != null ||
            rollbackJob?.isActive == true || !UserSettings.accessibilityDisclosureAccepted(this)) return
        if (writingPanel != null) return closeWritingPanel()
        val current = dictationField()?.takeIf { it.refresh() }?.toFacts(excludedPackages()) ?: return
        if (expected != null && !FieldTargetPolicy.isFresh(expected, current)) return
        reader?.cancel()
        dismissCopy()
        val target = FieldSnapshot.from(current)
        val dark = appearance.theme.isDark(resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES)
        val panel = WritingPanel(this, dark, target, ::closeWritingPanel,
            onRecord = { startRecording(it, target) },
            onRewrite = { rewrite(it) },
            onReplace = ::replaceWriting,
        )
        writingPanel = panel
        subscribeToEditorEvents()
        try {
            panel.show()
        } catch (_: WindowManager.BadTokenException) {
            return closeWritingPanel()
        } catch (_: WindowManager.InvalidDisplayException) {
            return closeWritingPanel()
        }
        if (instruction != null) rewrite(WritingAction.VOICE, instruction)
    }

    private fun closeWritingPanel() {
        val panel = writingPanel ?: return
        writingPanel = null
        writingJob?.let {
            if (!it.isCompleted) {
                cleanupDrain = it
                it.cancel()
            }
        }
        writingJob = null
        panel.dismiss()
        subscribeToEditorEvents()
        // The last window event can arrive before native cancellation frees the reading voice.
        if (reader != null) scope.launch {
            cleanupDrain?.join()
            reader?.refresh()
        }
    }

    private fun rewrite(action: WritingAction, spoken: String? = null) {
        val panel = writingPanel ?: return
        val config = configuration ?: return
        val source = panel.target.writingSource.trim()
        if (writingJob?.isActive == true) return
        if (cleanupDrain?.isCompleted == false || retiredServiceScope?.isCompleted == false) {
            return panel.menu(R.string.dictation_local_processing)
        }
        if (runCatching { action.request(source, spoken) }.isFailure) return panel.menu(R.string.writing_long)
        panel.working()
        writingJob = scope.launch {
            try {
                if (!ReaderPlayback.awaitIdle()) return@launch panel.menu(R.string.writing_error)
                val model = SpeakSettings.semanticModel(config)
                val proposal = withContext(Dispatchers.Default) {
                    SemanticEngine.processWork.withLock {
                        val repository = ModelRepository(this@VoiceAccessibilityService)
                        if (!repository.isInstalled(model)) return@withLock null
                        val lease = repository.acquireVerified(model) ?: throw ModelIntegrityException()
                        lease.use {
                            val memory = ActivityManager.MemoryInfo().also(getSystemService(ActivityManager::class.java)::getMemoryInfo)
                            SpeechEngineCache.shared.release { ModelCatalog.allowsLiveCleanup(it, model, memory.totalMem) }
                            if (!NativeModelGate.tryReserveCleanup(model, memory.totalMem)) throw CleanupPreparingException()
                            try {
                                SemanticEngine(this@VoiceAccessibilityService, model).use { engine ->
                                    engine.rewrite(action, source, spoken)
                                }
                            } finally {
                                NativeModelGate.releaseCleanup()
                            }
                        }
                    }
                }
                if (writingPanel !== panel) return@launch
                val current = dictationField()?.takeIf { it.refresh() }?.toFacts(excludedPackages())
                if (current == null || !FieldTargetPolicy.isFresh(panel.target, current)) return@launch closeWritingPanel()
                if (proposal == null) panel.menu(R.string.writing_missing)
                else panel.review(proposal, proofread = action == WritingAction.PROOFREAD)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (writingPanel === panel) panel.menu(when (error) {
                    is ModelIntegrityException -> R.string.dictation_model_invalid
                    is CleanupPreparingException -> R.string.dictation_processing
                    else -> R.string.writing_error
                })
            }
        }
    }

    private fun replaceWriting(proposal: String) {
        val target = writingPanel?.target ?: return
        closeWritingPanel()
        if (state != State.READY || rollbackJob?.isActive == true || pendingStart != null ||
            !UserSettings.accessibilityDisclosureAccepted(this)) return
        val saved = runCatching { SpeakSettings.load(this) }.getOrNull()
        if (saved != configuration || saved?.enabled != true || !saved.writingTools) return
        val node = dictationField()?.takeIf { it.refresh() } ?: return
        val excluded = excludedPackages()
        val current = node.toFacts(excluded) ?: return
        val result = target.writingReplacement(proposal, current) ?: return toast(getString(R.string.writing_failed))
        val write = PendingFieldWrite(FieldDraft(target), result.text, result.cursor, result.cursor)
        rollbackJob = scope.launch {
            val status = applyFieldWrite(write, node, current, excluded, null, ::dictationField, AckTimeout.SETTLE_FOR_ROLLBACK)
            if (status != DraftWrite.APPLIED) {
                // Some editors accept the text but refuse to move the caret. Restore only our own write.
                restoreDraft(write.draft)
                // A filter can also truncate the rest of the field. Never overwrite an unknown change.
                val active = dictationField()?.takeIf { it.refresh() }?.toFacts(excludedPackages())
                if (state == State.READY && configuration == saved && active != null &&
                    active.node == current.node && active.windowId == current.windowId &&
                    active.packageName == current.packageName && active.viewId == current.viewId) {
                    offerCopy(proposal, target.facts.text, R.string.writing_recover, R.string.writing_recover_title)
                } else toast(getString(R.string.writing_failed))
            } else if (state == State.READY && configuration == saved) {
                undo = UndoSnapshot(write.destination, target, null, false)
                showUndo()
            }
        }
    }

    private fun restoreLastEdit(useRaw: Boolean) {
        val saved = undo ?: return hideUndo(clearSnapshot = true)
        val raw = if (useRaw) saved.raw ?: return else null
        val node = focusedEditable()?.takeIf { it.refresh() }
        val excluded = excludedPackages()
        val current = node?.toFacts(excluded)
        if (current == null || !FieldTargetPolicy.isFresh(saved.after, current)) {
            toast(getString(if (useRaw) R.string.target_lost else R.string.dictation_undo_blocked))
            hideUndo(clearSnapshot = true)
            hideCancel()
            return resetTargetState()
        }
        val replacement = when (raw) {
            is OriginalTranscriptRecovery.Copy -> {
                if (!copy(raw.transcript)) return
                undo = saved.copy(raw = null)
                hideRawBubble()
                return
            }
            is OriginalTranscriptRecovery.Reinsert -> raw.result
            null -> null
        }
        val before = saved.before.facts
        val write = PendingFieldWrite(FieldDraft(saved.after), replacement?.text ?: before.text,
            replacement?.cursor ?: before.selectionStart, replacement?.cursor ?: before.selectionEnd)
        if (useRaw) hideUndo(clearSnapshot = true)
        rollbackJob = scope.launch {
            val fresh = node.takeIf { it.refresh() }?.toFacts(excluded)
            if (fresh == null || !FieldTargetPolicy.isFresh(saved.after, fresh)) {
                resetTargetState()
                return@launch
            }
            val timeout = if (useRaw) AckTimeout.SETTLE_FOR_ROLLBACK else AckTimeout.REJECT
            val applied = applyFieldWrite(write, node, fresh, excluded, null, { focusedEditable() }, timeout) {
                // A refusal leaves the same Undo available until its original deadline.
                if (!useRaw) hideUndo(clearSnapshot = true)
            } == DraftWrite.APPLIED
            if (!applied) {
                if (useRaw) restoreDraft(write.draft)
                toast(getString(when {
                    useRaw && saved.shortened -> R.string.dictation_shortened_failed
                    useRaw -> R.string.dictation_raw_failed
                    else -> R.string.dictation_undo_failed
                }))
            }
            resetTargetState()
            if (useRaw && state == State.READY) {
                val after = if (applied) write.destination else saved.after
                val finalField = dictationField()?.takeIf { it.refresh() }?.toFacts(excludedPackages())
                if (finalField != null && FieldTargetPolicy.isFresh(after, finalField)) {
                    val copyOriginal = if (!applied && raw is OriginalTranscriptRecovery.Reinsert) {
                        OriginalTranscriptRecovery.Copy(raw.transcript)
                    } else null
                    undo = saved.copy(after = after, raw = copyOriginal)
                    showUndo()
                }
            }
        }
    }

    private fun focusedEditable(activeWindows: List<AccessibilityWindowInfo> = windows): AccessibilityNodeInfo? {
        // Only the input-focused window can receive dictation. Querying keyboard nodes can block the UI thread.
        val window = activeWindows.firstOrNull {
            it.isFocused && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
        } ?: return null
        return window.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
    }

    internal fun AccessibilityNodeInfo.toFacts(excluded: Set<String>): FieldFacts? {
        val metadata = fieldMetadata(excluded) ?: return null
        val hint = isShowingHintText
        val value = if (hint) "" else text ?: ""
        if (value.length > MAX_ACCESSIBILITY_TEXT_CHARS) return null
        // A nonzero caret in an apparently empty field means the full text is unavailable.
        if (!hint && value.isEmpty() && (textSelectionStart > 0 || textSelectionEnd > 0)) return null
        val mayBeClipped = value.length > MAX_FIELD_CHARS
        // Compose text fields can report no caret at all, even after a write. Dictation appends to their end.
        // An unknown caret in any other non-empty field still blocks dictation.
        val composeWithoutCaret = textSelectionStart < 0 && textSelectionEnd < 0 &&
            metadata.inputType == InputType.TYPE_NULL && metadata.className == "android.widget.EditText" &&
            metadata.supportsSetText && !metadata.copyOnly
        // Empty editors can omit selection metadata; zero is their only valid position.
        val anchor = if (value.isEmpty() || composeWithoutCaret) value.length else textSelectionStart
        val focus = if (value.isEmpty() || composeWithoutCaret) value.length else textSelectionEnd
        if (anchor < 0 || focus < 0 || !mayBeClipped && maxOf(anchor, focus) > value.length) return null
        return metadata.copy(
            text = value.toString(),
            selectionStart = minOf(anchor, focus),
            selectionEnd = maxOf(anchor, focus),
            copyOnly = metadata.copyOnly || mayBeClipped || value.splitsSurrogatePair(anchor) ||
                value.splitsSurrogatePair(focus) || value is Spanned && value.hasDocumentSpans(
                    metadata.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
                        extras.containsKey("AccessibilityNodeInfo.chromeRole"),
                ),
        )
    }

    private fun CharSequence.splitsSurrogatePair(index: Int): Boolean =
        index in 1 until length && Character.isSurrogatePair(this[index - 1], this[index])

    private fun Spanned.hasDocumentSpans(typedChromiumInput: Boolean): Boolean = getSpans(0, length, Any::class.java).any { span ->
        val start = getSpanStart(span)
        val end = getSpanEnd(span)
        // Chromium exposes an HTML input's CSS colors as spans over its entire plain value.
        if (typedChromiumInput && start == 0 && end == length &&
            (span is ForegroundColorSpan || span is BackgroundColorSpan)) return@any false
        // A whole-field plain-text write erases document spans, including those outside the dictation.
        start < end && getSpanFlags(span) and Spanned.SPAN_COMPOSING == 0 &&
            (span is Annotation || span is ParagraphStyle || span is CharacterStyle && span !is SuggestionSpan)
    }

    private fun AccessibilityNodeInfo.fieldMetadata(excluded: Set<String>): FieldFacts? {
        val bounds = Rect().also(::getBoundsInScreen)
        val metadata = FieldFacts(
            packageName = packageName?.toString().orEmpty(),
            windowId = windowId,
            viewId = viewIdResourceName,
            left = bounds.left,
            top = bounds.top,
            right = bounds.right,
            bottom = bounds.bottom,
            text = "",
            selectionStart = 0,
            selectionEnd = 0,
            editable = isEditable,
            enabled = isEnabled,
            visible = isVisibleToUser,
            password = isPassword,
            inputType = inputType,
            className = className?.toString(),
            supportsSetText = actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT },
            node = this,
            // Chromium can expose contenteditable and textarea with identical untyped node metadata.
            // Replacing a contenteditable value can delete formatting even when the action succeeds.
            copyOnly = inputType == InputType.TYPE_NULL && extras.containsKey("AccessibilityNodeInfo.chromeRole"),
        )
        return metadata.takeIf { FieldTargetPolicy.isSupported(it, excluded) }
    }

    private fun refreshTarget() {
        if (placementObserver == null) return
        val config = configuration
        val placementOpen = ServiceConnection.placementOpen.value
        if (!UserSettings.accessibilityDisclosureAccepted(this) || config?.enabled != true && !placementOpen) {
            editorKeyboardVisible = false
            deactivateTarget()
            subscribeToEditorEvents(false)
            return
        }
        val activeWindows = windows
        val hasKeyboard = keyboardVisible(activeWindows)
        editorKeyboardVisible = hasKeyboard
        subscribeToEditorEvents(config?.enabled == true)
        if (placementOpen) {
            val placementFieldFocused = hasKeyboard && isMicrophonePlacementField(focusedEditable(activeWindows))
            if (!placementFieldFocused) {
                deactivateTarget()
            } else if (state != State.PLACING) {
                cancelSession()
                hideUndo(clearSnapshot = true)
                attachOverlay()
                setState(State.PLACING)
            }
            if (placementFieldFocused) applyBubblePreferences()
            return
        }
        if (state == State.PLACING) setState(State.HIDDEN)
        if (cancelledRecordingRefresh != null) {
            refreshAfterCancellation = true
            detachOverlay()
            return
        }
        val running = session
        val recoveryTarget = undo?.after?.takeIf { undoHideJob != null }
        if (!hasKeyboard && running == null && recoveryTarget == null) {
            hideUndo(clearSnapshot = true)
            setState(State.HIDDEN)
            return
        }
        applyBubblePreferences()
        // A hidden keyboard can leave the same editor focused. Check it before retaining cloud-bound audio.
        val checkEditor = hasKeyboard || running?.usesCloud == true || state == State.PROCESSING || recoveryTarget != null
        val node = if (checkEditor) focusedEditable(activeWindows) else null
        if (isMicrophonePlacementField(node)) {
            deactivateTarget()
            return
        }
        val excluded = excludedPackages()
        writingPanel?.let { panel ->
            val current = node?.takeIf { it.refresh() }?.toFacts(excluded)
            if (!hasKeyboard || current == null || !FieldTargetPolicy.isFresh(panel.target, current)) closeWritingPanel()
        }
        pendingStart?.let { pending ->
            // A focus change followed by a return to the same field must also revoke the earlier tap.
            val current = node?.toFacts(excluded)
            if (current == null || !FieldTargetPolicy.isFresh(pending.target, current)) cancelPendingStart()
        }
        if (recoveryTarget != null) {
            val current = node?.takeIf { it.refresh() }?.toFacts(excluded)
            if (current == null || !FieldTargetPolicy.isFresh(recoveryTarget, current)) hideUndo(clearSnapshot = true)
        }
        val facts = if (running != null && node != null) {
            val cached = node.toFacts(excluded)
            if (cached != null && running.accepts(cached)) cached
            else if (node.refresh()) node.toFacts(excluded) else null
        } else null
        val supported = if (running != null) facts != null else node?.fieldMetadata(excluded) != null
        val targetLost = running != null && (facts == null || !running.accepts(facts))
        // Only local speech or a dictation the user already finished can proceed without a visible field.
        val fieldGone = node == null && (state == State.PROCESSING || state == State.LISTENING && running?.usesCloud != true)
        if (running != null && running.saved != config || targetLost && (!fieldGone || running.local == LocalRecording.INSTRUCTION)) {
            cancelSession()
            toast(getString(R.string.target_lost))
            state = State.HIDDEN
        } else if (running != null && state == State.LISTENING && (!hasKeyboard || targetLost)) {
            finishCaptureAutomatically(running)
            if (!running.usesCloud) toast(getString(R.string.target_lost_transcribing))
        }
        if (!supported) {
            hideUndo(clearSnapshot = true)
            if (session == null) state = State.HIDDEN
            detachOverlay()
            return
        }
        if (!hasKeyboard) {
            removeUndoView()
            if (session == null) state = State.HIDDEN
            detachOverlay()
            return
        }
        val reattaching = !overlayAttached
        attachOverlay()
        if (state == State.HIDDEN) setState(State.READY)
        if (reattaching && (state == State.PROCESSING || state == State.RECORDED)) {
            showCancel()
            if (session?.keepOriginal?.isCompleted == false) showRawBubble()
        }
        if (state == State.READY && undoHideJob != null) attachUndoView()
        updatePencil()
    }

    private fun subscribeToEditorEvents(
        enabled: Boolean = configuration?.enabled == true && UserSettings.accessibilityDisclosureAccepted(this),
    ) {
        val textChanged = AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        val selectionChanged = AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        val requested = when {
            !enabled -> 0
            session != null || pendingStart != null || writingPanel != null || rawAttached || undoHideJob != null ->
                textChanged or selectionChanged
            editorKeyboardVisible -> textChanged
            else -> 0
        }
        if (subscribedEditorEvents == requested) return
        val info = serviceInfo ?: return
        val eventTypes = (info.eventTypes and (textChanged or selectionChanged).inv()) or requested
        if (eventTypes != info.eventTypes) {
            info.eventTypes = eventTypes
            serviceInfo = info
        }
        subscribedEditorEvents = requested
    }

    private fun resetTargetState() {
        state = State.HIDDEN
        refreshTarget()
    }

    private fun deactivateTarget() {
        cancelSession()
        hideUndo(clearSnapshot = true)
        setState(State.HIDDEN)
    }

    private fun keyboardVisible(activeWindows: List<AccessibilityWindowInfo>): Boolean = activeWindows.any { window ->
        window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
            !Rect().also(window::getBoundsInScreen).isEmpty
    }

    private fun attachOverlay() {
        if (overlayAttached || !::bubble.isInitialized) return
        try {
            windowManager.addView(bubble, params)
        } catch (_: WindowManager.BadTokenException) {
            return
        } catch (_: WindowManager.InvalidDisplayException) {
            return
        }
        overlayAttached = true
    }

    private fun detachOverlay() {
        closeWritingPanel()
        hidePencil()
        cancelPendingStart()
        hideCancel()
        hideResize()
        if (!overlayAttached || !::bubble.isInitialized) return
        // Removing the window does not guarantee ACTION_CANCEL for an unfinished press or drag.
        if (state != State.LISTENING) bubbleDrag.cancelGesture()
        runCatching { windowManager.removeView(bubble) }
        overlayAttached = false
    }

    private fun hidePencil() {
        if (!pencilAttached) return
        pencilAttached = false
        windowManager.removeView(pencil)
    }

    private fun updatePencil() {
        if (!overlayAttached || state != State.READY || configuration?.writingTools != true || undoAttached) {
            hidePencil()
            return
        }
        if (pencilAttached) return
        positionActionBubble(pencilParams)
        try {
            windowManager.addView(pencil, pencilParams)
            pencilAttached = true
        } catch (_: WindowManager.BadTokenException) {
            return
        } catch (_: WindowManager.InvalidDisplayException) {
            return
        }
    }

    private fun showCancel() {
        if (cancelAttached || !overlayAttached || !::cancelBubble.isInitialized) return
        positionActionBubble(cancelParams)
        windowManager.addView(cancelBubble, cancelParams)
        cancelAttached = true
    }

    private fun hideCancel() {
        if (!cancelAttached || !::cancelBubble.isInitialized) return
        runCatching { windowManager.removeView(cancelBubble) }
        cancelAttached = false
    }

    private fun showResize() {
        if (resizeAttached || !overlayAttached) return
        describeResize(appearance.bubble.sizePercent)
        positionActionBubble(resizeParams)
        windowManager.addView(resizeBubble, resizeParams)
        resizeAttached = true
        addPlacementAction(R.string.appearance_move_left, -0.1f, 0f)
        addPlacementAction(R.string.appearance_move_right, 0.1f, 0f)
        addPlacementAction(R.string.appearance_move_up, 0f, -0.1f)
        addPlacementAction(R.string.appearance_move_down, 0f, 0.1f)
    }

    private fun describeResize(percent: Int) {
        resizeBubble.contentDescription = getString(R.string.action_for_subject,
            getString(R.string.appearance_resize_microphone), getString(R.string.appearance_size_value, percent))
    }

    private fun addPlacementAction(@StringRes label: Int, dx: Float, dy: Float) {
        placementActions += ViewCompat.addAccessibilityAction(bubble, getString(label)) { _, _ ->
            if (state != State.PLACING) return@addAccessibilityAction false
            val metrics = resources.displayMetrics
            val position = BubblePosition.fromPixels(
                params.x, params.y, metrics.widthPixels - params.width, metrics.heightPixels - params.height,
            )
            UserSettings.saveBubblePosition(this, orientation, BubblePosition(
                (position.horizontal + dx).coerceIn(0f, 1f),
                (position.vertical + dy).coerceIn(0f, 1f),
            ))
            true
        }
    }

    private fun hideResize() {
        if (!resizeAttached) return
        resizeDrag.cancel()
        placementActions.forEach { ViewCompat.removeAccessibilityAction(bubble, it) }
        placementActions.clear()
        runCatching { windowManager.removeView(resizeBubble) }
        resizeAttached = false
    }

    private fun positionActionBubble(action: WindowManager.LayoutParams) {
        val left = params.x - action.width - dp(8)
        action.x = if (left >= 0) left else {
            (params.x + params.width + dp(8)).coerceAtMost(
                (resources.displayMetrics.widthPixels - action.width).coerceAtLeast(0),
            )
        }
        action.y = (params.y + (params.height - action.height) / 2)
            .coerceIn(0, (resources.displayMetrics.heightPixels - action.height).coerceAtLeast(0))
    }

    private fun updateAttachedBubbleLayouts() {
        if (overlayAttached) windowManager.updateViewLayout(bubble, params)
        if (pencilAttached) {
            positionActionBubble(pencilParams)
            windowManager.updateViewLayout(pencil, pencilParams)
        }
        if (cancelAttached) {
            positionActionBubble(cancelParams)
            windowManager.updateViewLayout(cancelBubble, cancelParams)
        }
        if (undoAttached) {
            positionActionBubble(undoParams)
            windowManager.updateViewLayout(undoBubble, undoParams)
        }
        if (rawAttached) {
            positionRawBubble()
            windowManager.updateViewLayout(rawBubble, rawParams)
        }
        if (resizeAttached) {
            positionActionBubble(resizeParams)
            windowManager.updateViewLayout(resizeBubble, resizeParams)
        }
    }

    private fun showUndo() {
        if (undo == null || !::undoBubble.isInitialized) return
        hideUndo(clearSnapshot = false)
        attachUndoView()
        undoHideJob = scope.launch {
            delay(dictationActionTimeoutMillis())
            undoHideJob = null
            removeUndoView()
            undo = null
            updatePencil()
        }
    }

    private fun attachUndoView() {
        if (!overlayAttached || undoAttached || undo == null) return
        hidePencil()
        positionActionBubble(undoParams)
        windowManager.addView(undoBubble, undoParams)
        undoAttached = true
        if (undo?.raw != null) showRawBubble()
    }

    private fun hideUndo(clearSnapshot: Boolean) {
        undoHideJob?.cancel()
        undoHideJob = null
        removeUndoView()
        if (clearSnapshot) undo = null
    }

    private fun removeUndoView() {
        hideRawBubble()
        if (!undoAttached || !::undoBubble.isInitialized) return
        runCatching { windowManager.removeView(undoBubble) }
        undoAttached = false
    }

    private fun showRawBubble() {
        if (rawAttached || !overlayAttached || !::rawBubble.isInitialized) return
        val recovery = undo.takeIf { state == State.READY }
        val copies = recovery?.raw is OriginalTranscriptRecovery.Copy
        rawBubble.show(
            if (copies) R.drawable.ic_copy else R.drawable.ic_document,
            Color.rgb(17, 17, 17),
            when {
                recovery?.shortened == true && copies -> R.string.copy_edited_result
                recovery?.shortened == true -> R.string.use_shortened_edit
                copies -> R.string.copy_original_transcript
                else -> R.string.use_raw_transcript
            },
        )
        rawBubble.tooltipText = rawBubble.contentDescription
        positionRawBubble()
        try {
            windowManager.addView(rawBubble, rawParams)
        } catch (_: WindowManager.BadTokenException) {
            return
        } catch (_: WindowManager.InvalidDisplayException) {
            return
        }
        rawAttached = true
    }

    private fun hideRawBubble() {
        if (!rawAttached) return
        runCatching { windowManager.removeView(rawBubble) }
        rawAttached = false
    }

    private fun positionRawBubble() {
        val anchor = if (state == State.PROCESSING) cancelParams else undoParams
        val step = rawParams.height + dp(8)
        rawParams.x = anchor.x
        rawParams.y = (if (anchor.y >= step) anchor.y - step else anchor.y + step)
            .coerceIn(0, (resources.displayMetrics.heightPixels - rawParams.height).coerceAtLeast(0))
    }

    private fun applyBubblePreferences() {
        if (!::bubble.isInitialized) return
        val preferences = resizeDraft?.let { appearance.bubble.copy(sizePercent = it) } ?: appearance.bubble
        val metrics = resources.displayMetrics
        val size = preferences.diameterPx(metrics.density)
        val maxX = (metrics.widthPixels - size).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - size).coerceAtLeast(0)
        val x = if (bubbleDrag.isDragging) params.x else microphonePosition?.x(maxX) ?: (metrics.widthPixels - dp(80))
        val y = if (bubbleDrag.isDragging) params.y else microphonePosition?.y(maxY) ?: (metrics.heightPixels / 2)
        val left = x.coerceIn(0, maxX)
        val top = y.coerceIn(0, maxY)
        val changed = params.width != size || params.height != size || params.x != left || params.y != top
        if (resizeAttached && params.width != size) describeResize(preferences.sizePercent)
        params.width = size
        params.height = size
        params.x = left
        params.y = top
        bubble.applyAppearance(preferences)
        if (changed) updateAttachedBubbleLayouts()
    }

    private fun excludedPackages(): Set<String> = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
        .getStringSet(EXCLUDED_PACKAGES, emptySet())
        .orEmpty()

    private fun setState(value: State) {
        val previous = state
        state = value
        if (previous != value) reader?.refresh()
        if (!::bubble.isInitialized) return
        if (value != State.READY) {
            closeWritingPanel()
            hidePencil()
        }
        bubble.keepScreenOn = value == State.LISTENING
        // A release can only finish the action that was pressed. Hold to dictate spans Ready and Listening.
        if (value != previous && value != State.LISTENING) bubbleDrag.cancelGesture()
        // A short tick confirms that the microphone started or stopped.
        if (value == State.LISTENING && previous != State.LISTENING ||
            previous == State.LISTENING && (value == State.PROCESSING || value == State.RECORDED)) {
            bubble.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
        when (value) {
            State.HIDDEN -> {
                hideCancel()
                detachOverlay()
            }
            State.READY -> {
                hideCancel()
                hideResize()
                showMicrophone()
            }
            State.PLACING -> {
                hideCancel()
                showMicrophone()
                showResize()
            }
            State.LISTENING -> {
                bubble.showListening()
                showCancel()
            }
            State.RECORDED -> {
                bubble.show(R.drawable.ic_check, Color.rgb(36, 91, 219), R.string.cloud_finish_pending)
                showCancel()
            }
            State.PROCESSING -> {
                val label = if (session?.usesCloud == true) R.string.dictation_processing else R.string.dictation_local_processing
                bubble.show(R.drawable.ic_processing, Color.rgb(80, 80, 80), label)
                showCancel()
            }
        }
    }

    private fun showMicrophone() {
        bubble.showReady(appearance.microphoneIcon)
        bubble.isClickable = state != State.PLACING
        if (state == State.PLACING) bubble.contentDescription = getString(R.string.appearance_move_microphone)
    }

    // Overlay dialogs follow the app's light, dark or system theme.
    private fun dialogContext() = ContextThemeWrapper(this,
        if (appearance.theme.isDark(resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)) {
            android.R.style.Theme_Material_Dialog_Alert
        } else android.R.style.Theme_Material_Light_Dialog_Alert)

    internal fun offerCopy(
        text: String, originalTranscript: String? = null, @StringRes message: Int = R.string.copy_result_message,
        @StringRes title: Int = R.string.copy_result_title,
    ) {
        dismissCopy()
        val original = originalTranscript?.takeIf { it.isNotBlank() && it != text }
        val dialog = AlertDialog.Builder(dialogContext())
            .setTitle(title)
            .setMessage(getString(message) + "\n\n" + text)
            .setIcon(R.drawable.ic_copy)
            .setPositiveButton(if (original == null) R.string.copy_result else R.string.copy_edited_result, null)
            .setNegativeButton(android.R.string.cancel, null)
            .apply {
                if (original != null) {
                    setNeutralButton(R.string.copy_original_transcript, null)
                }
            }
            .create()
        dialog.setCanceledOnTouchOutside(false)
        copyDialog = dialog
        dialog.setOnDismissListener {
            if (copyDialog === dialog) {
                copyHideJob?.cancel()
                copyHideJob = null
                copyDialog = null
            }
        }
        dialog.window?.apply {
            setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
            addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.show()
        // A refused clipboard write must leave the result available until the original timeout.
        fun bindCopy(button: Int, value: String) {
            dialog.getButton(button).setOnClickListener {
                if (copyDialog === dialog && dialog.isShowing && copy(value)) dialog.dismiss()
            }
        }
        bindCopy(AlertDialog.BUTTON_POSITIVE, text)
        if (original != null) bindCopy(AlertDialog.BUTTON_NEUTRAL, original)
        copyHideJob = scope.launch {
            delay(COPY_PREVIEW_TIMEOUT_MS)
            dialog.dismiss()
        }
    }

    private fun dismissCopy() {
        copyHideJob?.cancel()
        copyHideJob = null
        copyDialog?.dismiss()
        copyDialog = null
    }

    private fun copy(text: String): Boolean {
        val clip = ClipData.newPlainText(getString(R.string.app_name), text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean("android.content.extra.IS_SENSITIVE", true)
            }
        }
        return try {
            checkNotNull(getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
            true
        } catch (_: RuntimeException) {
            toast(getString(R.string.copy_failed))
            false
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class DragListener : View.OnTouchListener {
        private val gesture = BubbleGesture(dp(6))
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var activeView: View? = null
        var isDragging = false
            private set
        private val holdAction = Runnable {
            if (state == State.READY && gesture.hold() == BubbleGesture.Action.HOLD_START) startRecording()
        }

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    gesture.down()
                    isDragging = false
                    activeView = view
                    if (state == State.READY) {
                        view.postDelayed(holdAction, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    val deltaX = (event.rawX - downX).toInt()
                    val deltaY = (event.rawY - downY).toInt()
                    if (gesture.move(deltaX, deltaY) == BubbleGesture.Action.DRAG) {
                        isDragging = true
                        view.removeCallbacks(holdAction)
                        params.x = (startX + deltaX).coerceIn(
                            0,
                            (resources.displayMetrics.widthPixels - params.width).coerceAtLeast(0),
                        )
                        params.y = (startY + deltaY).coerceIn(
                            0,
                            (resources.displayMetrics.heightPixels - params.height).coerceAtLeast(0),
                        )
                        updateAttachedBubbleLayouts()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(holdAction)
                    isDragging = false
                    when (gesture.up()) {
                        BubbleGesture.Action.TAP -> view.performClick()
                        BubbleGesture.Action.HOLD_END -> if (state == State.LISTENING) stopAndProcess() else cancelPendingStart()
                        BubbleGesture.Action.DRAG_END -> {
                            val metrics = resources.displayMetrics
                            val position = BubblePosition.fromPixels(
                                params.x, params.y, metrics.widthPixels - params.width, metrics.heightPixels - params.height,
                            )
                            microphonePosition = position
                            UserSettings.saveBubblePosition(this@VoiceAccessibilityService, orientation, position)
                        }
                        else -> Unit
                    }
                    activeView = null
                }
                MotionEvent.ACTION_CANCEL -> if (cancelGesture()) applyBubblePreferences()
            }
            return true
        }

        fun cancelGesture(): Boolean {
            activeView?.removeCallbacks(holdAction)
            activeView = null
            val dragged = isDragging
            isDragging = false
            if (gesture.up() == BubbleGesture.Action.HOLD_END) {
                if (state == State.LISTENING) cancelRecording() else cancelPendingStart()
            }
            return dragged
        }
    }

    private inner class ResizeListener : View.AccessibilityDelegate(), View.OnTouchListener {
        private var origin: Float? = null
        private var sizeIndex = 0
        private var direction = 1

        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            if (state != State.PLACING || host !== resizeBubble) return
            val size = resizeDraft ?: appearance.bubble.sizePercent
            info.isScrollable = true
            if (size < BubblePreferences.sizes.last()) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, getString(R.string.appearance_make_larger),
            ))
            if (size > BubblePreferences.sizes.first()) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, getString(R.string.appearance_make_smaller),
            ))
        }

        override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
            val step = when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> 1
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -1
                else -> return super.performAccessibilityAction(host, action, args)
            }
            if (state != State.PLACING || !resizeAttached || host !== resizeBubble || origin != null) return false
            val current = UserSettings.bubble(host.context)
            val sizes = BubblePreferences.sizes
            val size = sizes.getOrNull(sizes.indexOf(current.sizePercent) + step) ?: return false
            UserSettings.saveBubble(host.context, current.copy(sizePercent = size))
            host.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
            return true
        }

        override fun onTouch(view: View, event: MotionEvent): Boolean {
            if (state != State.PLACING) return false
            val sizes = BubblePreferences.sizes
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    origin = event.rawX
                    sizeIndex = sizes.indexOf(appearance.bubble.sizePercent)
                    direction = if (resizeParams.x < params.x) -1 else 1
                }
                MotionEvent.ACTION_MOVE -> origin?.let { start ->
                    val steps = ((event.rawX - start) * direction / dp(18)).toInt()
                    val size = sizes[(sizeIndex + steps).coerceIn(0, sizes.lastIndex)]
                    if (size != (resizeDraft ?: appearance.bubble.sizePercent)) {
                        resizeDraft = size
                        applyBubblePreferences()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    origin = null
                    val size = resizeDraft ?: return true
                    resizeDraft = null
                    UserSettings.saveBubble(this@VoiceAccessibilityService, appearance.bubble.copy(sizePercent = size))
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancel()
                    applyBubblePreferences()
                }
            }
            return true
        }

        fun cancel() {
            origin = null
            resizeDraft = null
        }
    }

    private enum class State { HIDDEN, READY, PLACING, LISTENING, RECORDED, PROCESSING }

    private enum class PreviewInput { OPEN, STOPPED, OVERFLOW }

    private data class UndoSnapshot(
        val after: FieldSnapshot, val before: FieldSnapshot, val raw: OriginalTranscriptRecovery?,
        val shortened: Boolean,
    )

    private class DictationSession(
        val config: SpeakConfig,
        val draft: FieldDraft,
        val models: DictationModelFiles,
        val batchAudio: CompletableDeferred<CapturedSpeech>?,
        var phrasePreview: Boolean,
        val formatting: SessionTextFormatting?,
        val transcription: CloudProfile?,
        val cloudCleanup: CloudProfile?,
        val awaitsRecognition: Boolean,
        val saved: SpeakConfig,
        val local: LocalRecording?,
    ) {
        var cloudBypassed = false
        val cleanupEnabled get() = if (cloudCleanup == null) config.semanticEnabled else !cloudBypassed
        val localCleanup get() = config.semanticEnabled && cloudCleanup == null
        val usesCloud get() = transcription != null || cloudCleanup != null
        var stoppedCapture: Deferred<AudioCapture.StoppedDictation>? = null
        var awaitingFinish: Job? = null
        private val testTransport = if (BuildConfig.DEBUG && usesCloud) nextCloudTransportForTest.getAndSet(null) else null
        fun transport(default: CloudDictation) = testTransport ?: default
        fun profile(task: CloudTask) = when (task) {
            CloudTask.TRANSCRIPTION -> transcription
            CloudTask.CLEANUP -> cloudCleanup
        }
        val fieldWork = Mutex()
        var pendingWrite: PendingFieldWrite? = null
        var lastAcknowledgedPreview: String? = null
        var previewWritesBlocked = local == LocalRecording.INSTRUCTION
        var formatterPreparation: Job? = null
        var formatterInputForTest: ((String, Boolean) -> String)? = null
        fun accepts(facts: FieldFacts): Boolean = pendingWrite?.accepts(facts) ?: draft.canRestore(facts)
        val input = Channel<ShortArray>(64)
        private val previewInput = AtomicReference(PreviewInput.OPEN)
        val overflow: Boolean get() = previewInput.get() == PreviewInput.OVERFLOW
        var recognition: Deferred<SessionRecognition?>? = null
        var previewRouteLanguage: String? = null
        var confirmedBatchChange: ConfirmedLiveEnding? = null
        var checkedUnmatchedOpening: Pair<FloatArray, String?>? = null
        var quietWindow: IntRange? = null
        val cleanup = LiveTextCleanup()
        var cleanupVerificationJob: Job? = null
        var keepOriginal: CompletableDeferred<Unit>? = null
        var shortenedEdit: String? = null

        fun needsPreviewSamples(): Boolean = previewInput.get() == PreviewInput.OPEN

        fun stopPreviewInput() {
            previewInput.compareAndSet(PreviewInput.OPEN, PreviewInput.STOPPED)
            input.cancel()
        }

        suspend fun nextPreviewSamples(): FloatArray? = input.receiveCatching().getOrNull()?.normalizedPcm16()

        fun offerSamples(samples: ShortArray) {
            if (needsPreviewSamples() && input.trySend(samples).isFailure &&
                previewInput.compareAndSet(PreviewInput.OPEN, PreviewInput.OVERFLOW)) {
                input.close()
            }
        }
    }

    companion object {
        internal val nextReplayPcm16ForTest = AtomicReference<((ShortArray) -> Unit)?>(null)
        internal val nextCloudTransportForTest = AtomicReference<CloudDictation?>(null)
        internal val nextFormatterInputForTest = AtomicReference<((String, Boolean) -> String)?>(null)
        internal val quietRoutePreviewForTest = AtomicBoolean(false)
        internal val parakeetPhraseProbeForTest = AtomicBoolean(false)
        internal val batchPhraseEventForTest = AtomicReference<((String, Long) -> Unit)?>(null)
        internal val orukeetWarmupForTest = AtomicReference<((decoded: Boolean) -> Unit)?>(null)
        internal val measureNextFinalCleanupForTest = AtomicBoolean(false)
        internal val failNextFinalCleanupForTest = AtomicBoolean(false)
        internal val blankNextFinalRecognitionForTest = AtomicBoolean(false)
        internal val shortenedFinalCleanupForTest = AtomicReference<String?>(null)
        internal val measureNextLiveCleanupForTest = AtomicBoolean(false)
        internal val beforeLiveCleanupCloseForTest = AtomicReference<(suspend () -> Unit)?>(null)
        internal val deferCleanupVerificationForTest = AtomicBoolean(false)
        private var retiredServiceScope: Job? = null
        private const val FIELD_ACK_TIMEOUT_MS = 1_000L
        const val PREFERENCES = "local_voice"
        private const val EXCLUDED_PACKAGES = "excluded_packages"
        private const val COPY_PREVIEW_TIMEOUT_MS = 60_000L
        private const val CLOUD_REVIEW_TIMEOUT_MS = 60_000L
        // Drag deltas and the placement setting both measure from the physical left.
        @Suppress("RtlHardcoded")
        private const val BUBBLE_GRAVITY = Gravity.TOP or Gravity.LEFT
    }
}

internal fun Context.dictationActionTimeoutMillis(): Long {
    val defaultTimeout = 8_000
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return defaultTimeout.toLong()
    return getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(
        defaultTimeout, AccessibilityManager.FLAG_CONTENT_CONTROLS or AccessibilityManager.FLAG_CONTENT_ICONS,
    ).toLong()
}

internal class BubbleView(context: Context) : ImageButton(context) {
    private val circle = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setStroke(resources.displayMetrics.density.toInt(), Color.WHITE)
    }
    private var visualInset = 0

    init {
        background = circle
        setPadding(0, 0, 0, 0)
        scaleType = ImageView.ScaleType.CENTER
        imageTintList = ColorStateList.valueOf(Color.WHITE)
    }

    fun showReady(icon: MicrophoneIcon) = show(icon.drawable, Color.rgb(36, 91, 219), R.string.dictation_start)

    fun showListening() = show(R.drawable.ic_stop, Color.rgb(179, 38, 30), R.string.dictation_finish)

    fun applyAppearance(preferences: BubblePreferences) {
        val opacity = preferences.opacityPercent / 100f
        if (alpha != opacity) alpha = opacity
        val density = resources.displayMetrics.density
        val inset = (preferences.diameterPx(density) - preferences.visualDiameterPx(density)) / 2
        if (inset == visualInset) return
        visualInset = inset
        background = if (inset == 0) circle else InsetDrawable(circle, inset)
        setPadding(0, 0, 0, 0)
    }

    fun show(@DrawableRes icon: Int, color: Int, @StringRes description: Int) {
        setImageResource(icon)
        circle.setColor(color)
        contentDescription = context.getString(description)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
