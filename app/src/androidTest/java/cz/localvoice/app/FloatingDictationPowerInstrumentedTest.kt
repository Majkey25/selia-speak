package cz.localvoice.app

import android.Manifest
import android.app.ActivityManager
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.media.AudioManager
import android.net.TrafficStats
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.util.AtomicFile
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.annotation.RequiresApi
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

private const val LOOPBACK_ENGLISH_REFERENCE =
    "ask not what your country can do for you ask what you can do for your country"

@RunWith(AndroidJUnit4::class)
class FloatingDictationPowerInstrumentedTest {
    private enum class RawWriteFailure { REJECTED, DELAYED }

    @Test
    @Suppress("DEPRECATION") // Android 9–12 pool accessibility events.
    fun keepsTheExternalFieldWhenRecognitionReturnsNoWords() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("emptyRecognitionOverlay") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val owner = instrumentation.context.packageName
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val intent = Intent().setClassName(owner, ExternalEditorActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        val noSpeech = context.getString(R.string.no_speech_detected)
        val noWords = context.getString(R.string.dictation_no_words)
        val technicalError = context.getString(R.string.dictation_failed)
        val rate = AudioCapture.SAMPLE_RATE
        val knownSpeech = publicFixturePcm16(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256))
        val tone = publicFixturePcm16(FloatArray(4 * rate) { (0.03 * sin(2 * PI * 180 * it / rate)).toFloat() })
        check(SpeechGate().findSpeechRange(tone.normalizedPcm16(), rate) != null)
        check(UserSettings.accessibilityDisclosureAccepted(context)) { "Read and accept the accessibility disclosure" }
        check(CloudTask.entries.none { CloudSettings(context).active(it) != null })
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val (originalConfig, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = preferences.getString(SpeakSettings.CONFIGURATION_KEY, null)
            SpeakSettings.save(context, SpeakSettings.load(context).copy(
                activeModelId = ModelCatalog.ORUKEET_MODEL_ID, language = null, enabled = true, livePreview = false,
                routingEnabled = false, semanticEnabled = false, correctionCue = null,
            ))
            stored to checkNotNull(preferences.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        var expectedSettings = testSettings
        fun unchanged(editor: AccessibilityNodeInfo) = editor.text.toString() == "Before After" &&
            editor.textSelectionStart == 7 && editor.textSelectionEnd == 7
        suspend fun record(
            pcm: ShortArray,
            editorMatches: (AccessibilityNodeInfo) -> Boolean = { true },
            finish: suspend (AccessibilityNodeInfo) -> Unit,
        ) {
            val replayed = CompletableDeferred<Unit>()
            var offset = 0
            val supply: (ShortArray) -> Unit = { chunk ->
                val count = minOf(chunk.size, pcm.size - offset)
                pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                chunk.fill(0, fromIndex = count)
                offset += count
                if (offset == pcm.size) replayed.complete(Unit)
            }
            val ready = automation.awaitControl(start, without = undo, editorOwner = owner, editorMatches = ::unchanged)
            check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, supply))
            try {
                automation.tap(ready)
                withTimeout(15_000) { replayed.await() }
                finish(automation.awaitControl(stop, editorOwner = owner, editorMatches = editorMatches))
            } finally {
                VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(supply, null)
            }
        }
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(intent)
            Log.i("SeliaSpeakQA", "empty_recognition stage=waiting_for_service")
            for ((pcm, expected) in listOf(ShortArray(rate) to noSpeech, tone to noWords)) {
                record(pcm) { stopButton ->
                    val notice = automation.executeAndWaitForEvent({ automation.tap(stopButton) }, { event ->
                        event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                            event.packageName?.toString() == context.packageName &&
                            event.text.any { it.toString() in listOf(noSpeech, noWords, technicalError) }
                    }, 20_000)
                    try {
                        check(notice.text.any { it.toString() == expected }) {
                            "Expected the distinct recognition message, observed ${notice.text}"
                        }
                    } finally {
                        notice.recycle()
                    }
                }
                automation.awaitControl(start, without = undo, editorOwner = owner, editorMatches = ::unchanged)
            }
            synchronized(ModelRepository.mutationLock) {
                SpeakSettings.save(context, SpeakSettings.load(context).copy(livePreview = true))
                expectedSettings = checkNotNull(preferences.getString(SpeakSettings.CONFIGURATION_KEY, null))
            }
            var preview = ""
            record(knownSpeech, editorMatches = { editor ->
                preview = editor.text.toString().removePrefix("Before ").removeSuffix(" After")
                preview.wordsOnly().startsWith("ask not what your country")
            }) { stopButton ->
                Log.i("SeliaSpeakQA", "empty_recognition stage=preview_before_blank words=${preview.wordsOnly().split(' ').size}")
                check(VoiceAccessibilityService.blankNextFinalRecognitionForTest.compareAndSet(false, true))
                try {
                    automation.tap(stopButton)
                    val dialog = automation.awaitOverlayDialog(context.getString(R.string.copy_result_title), 20_000)
                    val expected = context.getString(R.string.copy_partial_result_message) + "\n\n" + preview
                    check(dialog.findAccessibilityNodeInfosByText(preview).any { it.text.toString() == expected }) {
                        "The copy dialog did not offer the exact preview without the surrounding editor text"
                    }
                    automation.tap(dialog.findAccessibilityNodeInfosByViewId("android:id/button2").single())
                } finally {
                    VoiceAccessibilityService.blankNextFinalRecognitionForTest.set(false)
                }
            }
            automation.awaitControl(start, without = undo, editorOwner = owner, editorMatches = ::unchanged)
            Log.i("SeliaSpeakQA", "empty_recognition stage=partial_offered editor_restored=true")
            record(knownSpeech) { automation.tap(it) }
            val undoButton = automation.awaitControl(undo, editorOwner = owner, editorMatches = { editor ->
                editor.text.toString().wordsOnly() == "before $LOOPBACK_ENGLISH_REFERENCE after" &&
                    editor.textSelectionStart == editor.textSelectionEnd &&
                    editor.textSelectionEnd == editor.text.toString().lastIndexOf(" After")
            })
            automation.tap(undoButton)
            automation.awaitControl(start, without = undo, editorOwner = owner, editorMatches = ::unchanged)
        } finally {
            context.startActivity(Intent(intent).putExtra(ExternalEditorActivity.CLOSE_FIXTURE, true))
            info.flags = flags
            automation.serviceInfo = info
            synchronized(ModelRepository.mutationLock) {
                if (preferences.getString(SpeakSettings.CONFIGURATION_KEY, null) == expectedSettings) {
                    check(preferences.edit().putString(SpeakSettings.CONFIGURATION_KEY, originalConfig).commit())
                }
            }
        }
    }

    @Test
    @Suppress("DEPRECATION") // The notification event is pooled on the physical test device.
    fun keepsCapturedSpeechWhenRecordingIsInterrupted() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        val mode = arguments.getString("interruptedCaptureOverlay")
        assumeTrue(mode in setOf("baseline", "candidate", "feedback", "cancel-hold"))
        val feedbackOnly = mode == "feedback"
        val manualFinish = feedbackOnly || mode == "cancel-hold"
        val talkBack = arguments.getString("talkBackOverlay") == "true"
        require(!talkBack || feedbackOnly)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val rate = AudioCapture.SAMPLE_RATE
        val fixture = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val pcm = publicFixturePcm16(FloatArray(rate / 2) + fixture + FloatArray(rate / 2))
        val replayed = CompletableDeferred<Unit>()
        var offset = 0
        val replay: (ShortArray) -> Unit = { chunk ->
            check(manualFinish || offset < pcm.size) { "Injected interruption after the complete fixture" }
            val count = minOf(chunk.size, pcm.size - offset)
            pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
            chunk.fill(0, fromIndex = count)
            offset += count
            if (manualFinish && offset == pcm.size) replayed.complete(Unit)
        }
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val (originalConfig, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = prefs.getString(SpeakSettings.CONFIGURATION_KEY, null)
            SpeakSettings.save(context, SpeakSettings.load(context).copy(
                activeModelId = "zipformer-en-streaming", language = "en", enabled = true, livePreview = false,
                routingEnabled = true, detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, semanticEnabled = false,
                routes = mapOf("en" to "zipformer-en-streaming", "cs" to "parakeet-tdt-v3-int8"),
                routingAutomaticFallback = false, routingFallbackOnLanguageChange = false,
            ))
            stored to checkNotNull(prefs.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        val start = context.getString(R.string.dictation_start)
        val undo = context.getString(R.string.undo_last_insertion)
        val original = "Before selected After"
        val intent = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fun restored(field: AccessibilityNodeInfo) = field.text.toString() == original &&
            field.textSelectionStart == 7 && field.textSelectionEnd == 15
        suspend fun interruptFeedback() {
            val requestedAt = System.currentTimeMillis()
            context.getSystemService(AccessibilityManager::class.java).interrupt()
            automation.awaitRoutingLog(requestedAt, "accessibility feedback interrupted")
        }
        suspend fun activate(control: AccessibilityNodeInfo) {
            if (!talkBack) {
                automation.tap(control)
                return
            }
            val accessibility = context.getSystemService(AccessibilityManager::class.java)
            check(accessibility.isTouchExplorationEnabled && accessibility
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_SPOKEN)
                .any { it.resolveInfo.serviceInfo.packageName == "com.google.android.marvin.talkback" }) {
                "TalkBack must be enabled with touch exploration"
            }
            val label = control.contentDescription.toString()
            if (!control.isAccessibilityFocused) {
                check(control.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)) {
                    "Could not set accessibility focus on $label"
                }
            }
            val focused = withTimeout(3_000) {
                var node = automation.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                while (node?.windowId != control.windowId || node.contentDescription?.toString() != label) {
                    delay(50)
                    node = automation.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                }
                checkNotNull(node)
            }
            check(focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not activate $label" }
            Log.i("SeliaSpeakQA", "talkback_overlay focused_and_clicked=$label")
        }
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(intent)
            Log.i("SeliaSpeakQA", "interrupted_capture mode=$mode stage=waiting_for_service")
            automation.awaitControl(start, 120_000L)
            val field = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
            check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, original)
            }))
            automation.awaitControl(start, editorMatches = { it.text.toString() == original })
            checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                .also { editor ->
                    check(editor.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 15)
                    }))
                }
            val ready = automation.awaitControl(start, without = undo, editorMatches = ::restored)
            check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, replay))
            val expectedToast = context.getString(if (mode == "baseline") R.string.dictation_failed
                else R.string.dictation_capture_interrupted)
            val logStart = System.currentTimeMillis()
            if (manualFinish) {
                activate(ready)
                withTimeout(15_000) { replayed.await() }
                if (feedbackOnly) {
                    interruptFeedback()
                } else {
                    val finish = automation.awaitControl(context.getString(R.string.dictation_finish),
                        editorMatches = ::restored)
                    val bounds = Rect().also(finish::getBoundsInScreen)
                    check(!bounds.isEmpty)
                    val down = SystemClock.uptimeMillis()
                    automation.sendTouch(down, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
                    try {
                        delay(ViewConfiguration.getLongPressTimeout().toLong())
                        instrumentation.waitForIdleSync()
                    } finally {
                        automation.sendTouch(down, MotionEvent.ACTION_CANCEL, bounds.exactCenterX(), bounds.exactCenterY())
                    }
                }
                activate(automation.awaitControl(context.getString(R.string.dictation_finish), 5_000L,
                    editorMatches = ::restored))
            } else {
                automation.executeAndWaitForEvent({ automation.tap(ready) }, { event ->
                    event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                        event.packageName?.toString() == context.packageName &&
                        event.text.any { it.toString() == expectedToast }
                }, 25_000).recycle()
            }
            if (mode != "baseline") {
                val inserted = "before $LOOPBACK_ENGLISH_REFERENCE after"
                fun insertedAtCaret(field: AccessibilityNodeInfo) = field.text.toString().wordsOnly() == inserted &&
                    field.textSelectionStart == field.textSelectionEnd &&
                    field.textSelectionEnd == field.text.toString().lastIndexOf(" After")
                val undoAction = automation.awaitControl(undo, 30_000L, editorMatches = ::insertedAtCaret)
                automation.awaitRoutingLog(logStart, "final model=zipformer-en-streaming language=en")
                if (feedbackOnly) {
                    interruptFeedback()
                    activate(automation.awaitControl(undo, 5_000L, editorMatches = ::insertedAtCaret))
                } else automation.tap(undoAction)
            }
            automation.awaitControl(start, without = undo, editorMatches = ::restored)
            Log.i("SeliaSpeakQA", "interrupted_capture mode=$mode stage=finished editor_restored=true")
        } finally {
            VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replay, null)
            context.startActivity(Intent(intent).putExtra(OverlayPowerEditorActivity.CLOSE, true))
            info.flags = flags
            automation.serviceInfo = info
            synchronized(ModelRepository.mutationLock) {
                if (prefs.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                    check(prefs.edit().putString(SpeakSettings.CONFIGURATION_KEY, originalConfig).commit())
                }
            }
        }
    }

    @Test
    fun routesDictationIntoALocalWebEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("webDictation") == "true")
        val language = args.getString("webDictationLanguage", "en")
        require(language == "en" || language == "cs")
        val kind = args.getString("webDictationEditor", "input")
        require(kind in setOf("input", "textarea", "rich", "textbox"))
        val retryReplay = args.getString("webDictationRetryReplay") == "true"
        require(!retryReplay || kind == "input")
        val copyOriginal = args.getString("webDictationCopyOriginal") == "true"
        require(!copyOriginal || (kind == "rich" && language == "en"))
        val cueMode = args.getString("webDictationCue")
        require(cueMode == null || cueMode in setOf("baseline", "candidate") &&
            kind == "input" && language == "en" && !retryReplay)
        val copyOnly = kind != "input"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val owner = instrumentation.context.packageName
        check(owner != context.packageName)
        val editor = Intent().setClassName(owner, ExternalEditorActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(ExternalEditorActivity.WEB_EDITOR_KIND, kind)
        check(UserSettings.accessibilityDisclosureAccepted(context)) { "Read and accept the accessibility disclosure" }
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val englishModel = if (cueMode != null) ModelCatalog.ORUKEET_MODEL_ID else "zipformer-en-streaming"
        val cleanupModel = if (cueMode != null) "qwen3-06b-editing" else ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID
        val czech = language == "cs"
        val model = if (czech) ModelCatalog.ORUKEET_MODEL_ID else englishModel
        val stopLabel = context.getString(R.string.dictation_finish)
        val ready = context.getString(R.string.dictation_start)
        val undo = context.getString(R.string.undo_last_insertion)
        val fixture = when {
            copyOriginal -> pinnedFixture(context, "raw-english-restart.wav",
                "c628b25a5ddf337480328f513d91b06a669382a2e09e91950bd7b8d243a6abab")
            !retryReplay -> pinnedFixture(context, "parakeet-$language.wav", if (czech) PARAKEET_CZECH_SHA256 else PARAKEET_ENGLISH_SHA256)
            czech -> pinnedFixture(context, "retry-cs.wav", "a5aa8122ec9a41826e34ed9a8ebc8954db1f36fe75aed1cfb86dd22c44bc7588")
            else -> pinnedFixture(context, "retry-en.wav", "f0a382fce7658e5fa519a36e9def206e9b38bef00d21356239fe8adbbb6c0c4e")
        }
        val playback = when {
            copyOriginal -> FloatArray(AudioCapture.SAMPLE_RATE / 2) + fixture + FloatArray(AudioCapture.SAMPLE_RATE)
            czech && !retryReplay -> FloatArray(fixture.size) { (fixture[it] * CZECH_LOOPBACK_GAIN).coerceIn(-1f, 1f) }
            else -> fixture
        }
        val replayFinished = CompletableDeferred<Unit>()
        val replay = if (retryReplay || copyOriginal) {
            val pcm = if (copyOriginal) publicFixturePcm16(playback)
            else ShortArray(fixture.size) { (fixture[it] * 32768f).toInt().coerceIn(-32768, 32767).toShort() }
            var offset = 0
            val deliver: (ShortArray) -> Unit = { chunk ->
                val count = minOf(chunk.size, pcm.size - offset)
                pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                chunk.fill(0, fromIndex = count)
                offset += count
                if (offset == pcm.size) replayFinished.complete(Unit)
            }
            deliver
        } else null
        val cleanupVerified = CompletableDeferred<Unit>()
        if (cueMode != null) {
            check(CloudTask.entries.none { CloudSettings(context).active(it) != null })
            check(ModelRepository.observeVerificationForTest == null)
            check(ModelRepository(context).isInstalled(checkNotNull(ModelCatalog.byId(cleanupModel))))
        }
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val (original, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = prefs.getString(SpeakSettings.CONFIGURATION_KEY, null)
            val current = SpeakSettings.load(context)
            SpeakSettings.save(context, current.copy(
                enabled = true, livePreview = true, activeModelId = englishModel, language = null,
                semanticEnabled = copyOriginal || cueMode != null,
                semanticModelId = if (copyOriginal || cueMode != null) cleanupModel else current.semanticModelId,
                correctionCue = if (cueMode != null) "Ask" else current.correctionCue,
                routingEnabled = true, detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
                routes = mapOf("en" to englishModel, "cs" to ModelCatalog.ORUKEET_MODEL_ID),
                routingAutomaticFallback = false, routingFallbackOnLanguageChange = false,
            ))
            stored to checkNotNull(prefs.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(editor)
            Log.i("SeliaSpeakQA", "web_dictation stage=waiting_for_service")
            withTimeout(120_000) { ServiceConnection.connected.first { it } }
            automation.tap(automation.awaitWebFixtureNode(owner, "the editable field") { it.isEditable && !it.isPassword })
            fun restored(node: AccessibilityNodeInfo) = node.text?.toString() == "Before After" &&
                node.textSelectionStart == 7 && node.textSelectionEnd == 7
            val button = automation.awaitControl(ready, editorOwner = owner, editorId = null, editorMatches = ::restored)
            if (cueMode != null) ModelRepository.observeVerificationForTest = { spec, _ ->
                if (spec.role == ModelRole.SEMANTIC) cleanupVerified.complete(Unit)
            }
            if (replay != null) check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, replay))
            val started = SystemClock.elapsedRealtime()
            val logSince = System.currentTimeMillis()
            automation.tap(button)
            automation.awaitControl(stopLabel, editorOwner = owner, editorId = null)
            // Read the retry event while the long fixture is still playing, before logcat rotates it out.
            val retryLog = if (retryReplay) async {
                try {
                    automation.awaitRoutingLog(logSince, "preview retry language=$language", timeoutMs = 12_000,
                        matchPrefix = true)
                    true
                } catch (_: IllegalStateException) {
                    false
                }
            } else null
            withTimeout(playback.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000L) {
                if (replay != null) replayFinished.await() else playPublicFixture(playback)
            }
            fun inserted(node: AccessibilityNodeInfo): String {
                val text = node.text?.toString().orEmpty()
                val caret = node.textSelectionEnd
                if (caret !in 8..text.length || node.textSelectionStart != caret ||
                    !text.startsWith("Before ") || text.substring(caret) != " After") return ""
                return text.substring(7, caret).wordsOnly()
            }
            var previewFailure: IllegalStateException? = null
            val stop = try {
                automation.awaitControl(stopLabel, editorOwner = owner, editorId = null, editorMatches = {
                    when {
                        copyOnly -> restored(it)
                        cueMode != null -> inserted(it).startsWith("ask ")
                        else -> inserted(it).isNotBlank()
                    }
                })
            } catch (error: IllegalStateException) {
                if (copyOnly) throw error
                // Still exercise Stop and Undo so a routing miss can be distinguished from an editor failure.
                previewFailure = error
                automation.awaitControl(stopLabel, editorOwner = owner, editorId = null)
            }
            val previewMs = if (copyOnly || previewFailure != null) null else SystemClock.elapsedRealtime() - started
            if (cueMode == "baseline") withTimeout(15_000) { cleanupVerified.await() }
            val stopped = SystemClock.elapsedRealtime()
            automation.tap(stop)
            val finalRoute = "final model=$model language=$language"
            // Read the route before native cleanup can rotate the log buffer.
            if (copyOriginal) automation.awaitRoutingLog(logSince, finalRoute, timeoutMs = 20_000)
            val (words, resultAt) = if (copyOnly) {
                val dialog = automation.awaitOverlayDialog(context.getString(R.string.copy_result_title),
                    if (copyOriginal) 60_000 else 30_000)
                val shown = SystemClock.elapsedRealtime()
                val message = dialog.findAccessibilityNodeInfosByViewId("android:id/message").single().text.toString()
                if (copyOriginal) {
                    fun checkCopyButton(id: String, label: Int) {
                        val button = dialog.findAccessibilityNodeInfosByViewId(id).single()
                        val expected = context.getString(label)
                        check(button.isVisibleToUser && expected.equals(button.text?.toString(), ignoreCase = true)) {
                            "Expected visible copy action '$expected', found '${button.text}' (visible=${button.isVisibleToUser})"
                        }
                    }
                    checkCopyButton("android:id/button1", R.string.copy_edited_result)
                    checkCopyButton("android:id/button3", R.string.copy_original_transcript)
                }
                automation.tap(dialog.findAccessibilityNodeInfosByViewId("android:id/button2").single())
                message.substringAfter("\n\n", "").wordsOnly() to shown
            } else {
                val undoButton = automation.awaitControl(undo, editorOwner = owner, editorId = null,
                    editorMatches = { inserted(it).isNotBlank() })
                val shown = SystemClock.elapsedRealtime()
                val result = inserted(checkNotNull(automation.windows.focusedTestEditor(owner, null)))
                automation.tap(undoButton)
                automation.awaitControl(ready, without = undo, editorOwner = owner, editorId = null, editorMatches = ::restored)
                result to shown
            }
            if (!copyOriginal) automation.awaitRoutingLog(logSince, finalRoute)
            val reference = when {
                copyOriginal -> "cancel the appointment"
                retryReplay && czech -> "Epocha tří království byla jednou z nejkrvavějších epoch v historii starověké Číny, kdy zemřelo tisíce lidí v boji o získání trůnu ve velkém paláci v Si-anu.".wordsOnly()
                retryReplay -> "Since 1966 the Sundarbans have been a wildlife sanctuary, and it is estimated that there are now 400 Royal Bengal tigers and about 30,000 spotted deer in the area.".wordsOnly()
                czech -> CZECH_REFERENCE.wordsOnly()
                else -> LOOPBACK_ENGLISH_REFERENCE
            }
            val edits = wordEdits(reference, words)
            automation.tap(automation.awaitWebFixtureNode(owner, "Check fixture"))
            automation.awaitWebFixtureNode(owner, "Fixture unchanged")
            automation.tap(automation.awaitWebFixtureNode(owner, "the editable field") { it.isEditable && !it.isPassword })
            automation.awaitControl(ready, editorOwner = owner, editorId = null, editorMatches = {
                !it.isPassword && it.text?.toString() == "Before After"
            })
            automation.tap(automation.awaitWebFixtureNode(owner, "the password field") { it.isPassword })
            automation.awaitHiddenControl(owner, editorIsPassword = true, editorId = null)
            Log.i("SeliaSpeakQA", "web_dictation language=$language editor=$kind edits=$edits preview_ms=$previewMs " +
                "stop_ms=${resultAt - stopped} copy_only=$copyOnly preserved=true password_blocked=true")
            previewFailure?.let { throw AssertionError("Final dictation completed without a live preview", it) }
            if (retryReplay) {
                check(retryLog?.await() == true) { "No preview route was recovered in the retry window" }
                // These two fixtures reproduce routing misses. Use the original build's word edits as the quality ceiling.
                check(edits <= if (czech) 8 else 18) { "Retry increased the final word edit count: $edits" }
            } else if (copyOriginal || cueMode != null) {
                check(edits == 0) { "Expected the exact words in the editor result" }
                if (cueMode != null) {
                    Log.i("SeliaSpeakQA", "web_dictation_cue mode=$cueMode cleanup_verified=${cleanupVerified.isCompleted}")
                    check(cleanupVerified.isCompleted == (cueMode == "baseline"))
                }
            } else {
                check(edits <= if (czech) 2 else 1) { "Unexpected word edit count: $edits" }
            }
        } finally {
            if (cueMode != null) ModelRepository.observeVerificationForTest = null
            if (replay != null) VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replay, null)
            try {
                context.startActivity(Intent(editor).putExtra(ExternalEditorActivity.CLOSE_FIXTURE, true))
            } finally {
                info.flags = flags
                automation.serviceInfo = info
                synchronized(ModelRepository.mutationLock) {
                    if (prefs.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                        check(prefs.edit().putString(SpeakSettings.CONFIGURATION_KEY, original).commit())
                    }
                }
            }
        }
    }

    @Test
    fun offersTheDictationWhenTheTargetDisappearsWhileRecording() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("targetLostDictation") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = checkNotNull(instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val serviceInfo = automation.serviceInfo
        val previousFlags = serviceInfo.flags
        check(SpeakSettings.load(context).enabled) { "Enable dictation before testing a lost target" }
        val speech = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        // The editor runs in its own process, like a field in another app.
        val intent = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        serviceInfo.flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = serviceInfo
        try {
            context.startActivity(intent)
            Log.i("SeliaSpeakQA", "target_lost_dictation stage=waiting_for_service")
            automation.tap(automation.awaitControl(context.getString(R.string.dictation_start), 120_000L))
            automation.awaitControl(context.getString(R.string.dictation_finish))
            playPublicFixture(speech)
            // Leaving the app removes the target. The recording stops and the result is offered to copy.
            check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
            val dialog = automation.awaitOverlayDialog(context.getString(R.string.copy_result_title), 60_000)
            val message = dialog.findAccessibilityNodeInfosByViewId("android:id/message").single().text.toString()
            val text = message.substringAfter("\n\n", "")
            val edits = wordEdits(ENGLISH_REFERENCE.wordsOnly(), text.wordsOnly())
            Log.i("SeliaSpeakQA", "target_lost_dictation edits=$edits words=${ENGLISH_REFERENCE.wordsOnly().split(' ').size}")
            dialog.findAccessibilityNodeInfosByViewId("android:id/button2").single().click()
            check(edits <= 2) { "Leaving the app lost or damaged the dictation: $edits word edits" }
        } finally {
            context.startActivity(Intent(intent).putExtra(OverlayPowerEditorActivity.CLOSE, true))
            serviceInfo.flags = previousFlags
            automation.serviceInfo = serviceInfo
        }
    }

    /**
     * Dictates the pinned English clip at the end of the focused field of `-e realAppPackage`, then
     * checks the inserted words and Undo. Focus the field with adb after `real_app stage=waiting_for_field`.
     * Set Android's Time to take action to 30 seconds for `-e realAppExtendedUndo true`.
     */
    @Test
    fun dictatesIntoAFieldOfAnInstalledApp() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        val owner = arguments.getString("realAppPackage")
        assumeTrue("Real app dictation is opt-in", owner != null)
        checkNotNull(owner)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val extendedUndo = arguments.getString("realAppExtendedUndo") == "true"
        if (extendedUndo) {
            check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            val accessibility = context.getSystemService(AccessibilityManager::class.java)
            check(accessibility.getRecommendedTimeoutMillis(8_000, AccessibilityManager.FLAG_CONTENT_CONTROLS) >= 30_000) {
                "Set Android's Time to take action to at least 30 seconds"
            }
        }
        val automation = checkNotNull(instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val serviceInfo = automation.serviceInfo
        val previousFlags = serviceInfo.flags
        val speechModel = arguments.getString("realAppSpeechModel") ?: "zipformer-en-streaming"
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        val audio = FloatArray(AudioCapture.SAMPLE_RATE / 2) +
            pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256) + FloatArray(AudioCapture.SAMPLE_RATE)
        val samples = publicFixturePcm16(audio)
        val complete = CompletableDeferred<Unit>()
        var offset = 0
        val deliver: (ShortArray) -> Unit = { chunk ->
            val count = minOf(chunk.size, samples.size - offset)
            samples.copyInto(chunk, startIndex = offset, endIndex = offset + count)
            chunk.fill(0, fromIndex = count)
            offset += count
            if (offset == samples.size) complete.complete(Unit)
        }
        fun field() = automation.windows.focusedTestEditor(owner, editorId = null)
        fun text(node: AccessibilityNodeInfo?) = if (node == null || node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val settings = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val (original, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = settings.getString(SpeakSettings.CONFIGURATION_KEY, null)
            SpeakSettings.save(context, SpeakSettings.load(context).copy(activeModelId = speechModel, language = "en",
                enabled = true, livePreview = true, routingEnabled = false, semanticEnabled = false))
            stored to checkNotNull(settings.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        serviceInfo.flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = serviceInfo
        var temporaryService: AutoCloseable? = null
        try {
            if (arguments.getString("realAppTemporaryService") == "true") {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) error("Temporary service setup requires Android 10 or later")
                temporaryService = enableExternalEditorTestService(context, automation)
            }
            Log.i("SeliaSpeakQA", "real_app stage=waiting_for_field owner=$owner model=$speechModel")
            val startControl = automation.awaitControl(start, 180_000L, editorOwner = owner, editorId = null)
            field()?.let {
                Log.i("SeliaSpeakQA", "real_app field class=${it.className} text=[${it.text}] hint=[${it.hintText}] " +
                    "showing_hint=${it.isShowingHintText} selection=${it.textSelectionStart}..${it.textSelectionEnd} " +
                    "input_type=${it.inputType} set_text=${it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_SET_TEXT }}")
            }
            // Existing text must stay in front of the dictation; fields without a caret append to their end.
            val before = text(field())
            check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, deliver))
            // `-e realAppTrace true` logs every text or selection change the field reports.
            val trace = if (arguments.getString("realAppTrace") == "true") launch {
                var last = ""
                while (true) {
                    val node = field()
                    val state = "text=[${text(node)}] selection=${node?.textSelectionStart}..${node?.textSelectionEnd}"
                    if (state != last) Log.i("SeliaSpeakQA", "real_app_trace $state")
                    last = state
                    delay(50)
                }
            } else null
            automation.tap(startControl)
            automation.awaitControl(stop, editorOwner = owner, editorId = null)
            try {
                withTimeout(audio.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000L) { complete.await() }
            } finally {
                trace?.cancel()
            }
            val live = text(field())
            val stopped = SystemClock.elapsedRealtime()
            automation.tap(automation.awaitControl(stop, editorOwner = owner, editorId = null))
            automation.awaitControl(undo, 30_000L, editorOwner = owner, editorId = null)
            val after = text(field())
            check(after.startsWith(before)) { "The dictation changed the existing text: $after" }
            val inserted = after.removePrefix(before)
            val reference = ENGLISH_REFERENCE.wordsOnly()
            val edits = wordEdits(reference, inserted.wordsOnly())
            Log.i("SeliaSpeakQA", "real_app owner=$owner class=${field()?.className} live_words=${live.wordsOnly().split(' ').size} " +
                "edits=$edits words=${reference.split(' ').size} stop_to_undo_ms=${SystemClock.elapsedRealtime() - stopped}")
            val undoShown = SystemClock.elapsedRealtime()
            if (extendedUndo) delay(10_000) // Cross the former eight-second deadline before tapping Undo.
            automation.tap(automation.awaitControl(undo, editorOwner = owner, editorId = null))
            val undoAge = SystemClock.elapsedRealtime() - undoShown
            val restored = withTimeoutOrNull(10_000L) {
                while (text(field()) != before) delay(100)
            } != null
            Log.i("SeliaSpeakQA", "real_app owner=$owner before_chars=${before.length} undo_restored=$restored undo_age_ms=$undoAge")
            check(edits <= 2) { "The app received $edits word edits: $inserted" }
            check(restored) { "Undo did not restore the original field" }
        } finally {
            try {
                VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(deliver, null)
                serviceInfo.flags = previousFlags
                automation.serviceInfo = serviceInfo
                synchronized(ModelRepository.mutationLock) {
                    if (settings.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                        check(settings.edit().putString(SpeakSettings.CONFIGURATION_KEY, original).commit())
                    }
                }
            } finally {
                temporaryService?.close()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun enableExternalEditorTestService(context: Context, automation: UiAutomation): AutoCloseable {
        check(UserSettings.accessibilityDisclosureAccepted(context)) { "Accept the disclosure on the test device first" }
        val resolver = context.contentResolver
        val setting = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val original = Settings.Secure.getString(resolver, setting)
        val service = ComponentName(context, VoiceAccessibilityService::class.java)
        val enabled = original.orEmpty().split(':').filter(String::isNotEmpty)
        check(enabled.none { ComponentName.unflattenFromString(it) == service }) {
            "Turn off the Selia Speak accessibility service before starting the test"
        }
        val temporary = (enabled + service.flattenToString()).joinToString(":")
        fun writeServices(value: String?) {
            automation.adoptShellPermissionIdentity(Manifest.permission.WRITE_SECURE_SETTINGS)
            try {
                check(Settings.Secure.putString(resolver, setting, value)) { "Could not update the test service setting" }
            } finally {
                automation.dropShellPermissionIdentity()
            }
        }
        writeServices(temporary)
        return AutoCloseable {
            if (Settings.Secure.getString(resolver, setting) == temporary) writeServices(original)
        }
    }

    @Test
    fun pausedDictationUnsubscribesFromTextAndResumingRestoresTheMicrophone() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("idleTextRefreshCheck") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = checkNotNull(instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES))
        val serviceInfo = automation.serviceInfo
        val previousFlags = serviceInfo.flags
        val startLabel = context.getString(R.string.dictation_start)
        val stopLabel = context.getString(R.string.dictation_finish)
        val config = SpeakSettings.load(context)
        check(config.enabled) { "Enable dictation before testing pause and resume" }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val saved = preferences.getString(SpeakSettings.CONFIGURATION_KEY, null)
        val accessibility = context.getSystemService(AccessibilityManager::class.java)
        val textChanged = AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        val textEvents = textChanged or AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        fun restoreDictation() {
            check(preferences.edit().putString(SpeakSettings.CONFIGURATION_KEY, saved).commit())
        }
        suspend fun awaitSubscription(expected: Int) {
            checkNotNull(withTimeoutOrNull(10_000) {
                while (true) {
                    val info = accessibility.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                        .firstOrNull { it.resolveInfo.serviceInfo.name == VoiceAccessibilityService::class.java.name &&
                            it.resolveInfo.serviceInfo.packageName == context.packageName }
                    if (info != null && (info.eventTypes and textEvents) == expected) break
                    delay(100)
                }
            }) { "Android did not report the expected editor event mask: $expected" }
        }
        serviceInfo.flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = serviceInfo
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    val editor = EditText(activity).apply {
                        id = android.R.id.custom
                        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                        setSingleLine(true)
                    }
                    activity.setContentView(editor)
                    editor.requestFocus()
                    editor.post { activity.getSystemService(InputMethodManager::class.java).showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
                }
                Log.i("SeliaSpeakQA", "idle_text_ready run=${arguments.getString("idleTextRunId", "manual")}")
                automation.awaitControl(startLabel, 60_000)
                awaitSubscription(textChanged)
                scenario.onActivity { activity ->
                    val editor = activity.findViewById<EditText>(android.R.id.custom)
                    activity.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(editor.windowToken, 0)
                }
                automation.awaitHiddenControl(context.packageName, editorIsPassword = false, keyboardVisible = false)
                awaitSubscription(0)
                automation.tap(checkNotNull(automation.windows.focusedTestEditor(context.packageName)))
                automation.awaitControl(startLabel)
                awaitSubscription(textChanged)
                SpeakSettings.save(context, config.copy(enabled = false))
                awaitSubscription(0)
                automation.awaitHiddenControl(context.packageName, editorIsPassword = false)
                check(ServiceConnection.connected.value) { "Pausing dictation disconnected the service" }
                restoreDictation()
                awaitSubscription(textChanged)
                automation.awaitControl(startLabel)
                automation.verifyPasswordTransition(scenario, context.packageName, startLabel)
                val existing = "a".repeat(24)
                scenario.onActivity { activity ->
                    val editor = activity.findViewById<EditText>(android.R.id.custom)
                    for (length in 1..existing.length) editor.setText(existing.take(length))
                    editor.setSelection(existing.length)
                }
                automation.tap(automation.awaitControl(startLabel, editorMatches = {
                    it.text?.toString() == existing && it.textSelectionStart == existing.length &&
                        it.textSelectionEnd == existing.length
                }))
                automation.awaitControl(stopLabel)
                awaitSubscription(textEvents)
                scenario.onActivity { activity -> activity.findViewById<EditText>(android.R.id.custom).setSelection(0) }
                val ready = automation.awaitControl(startLabel, editorMatches = {
                    it.text?.toString() == existing && it.textSelectionStart == 0 && it.textSelectionEnd == 0
                })
                awaitSubscription(textChanged)
                automation.tap(ready)
                automation.awaitControl(stopLabel)
                automation.verifyPasswordTransition(scenario, context.packageName, startLabel)
                awaitSubscription(textChanged)
                Log.i("SeliaSpeakQA", "idle_text_selection keyboard_closed=0 ready=$textChanged recording=$textEvents " +
                    "paused=0 keyboard_reopened=true caret_change_cancelled=true")
            }
        } finally {
            try {
                restoreDictation()
            } finally {
                serviceInfo.flags = previousFlags
                automation.serviceInfo = serviceInfo
            }
        }
    }

    @Test
    fun measureBatteryThroughTheKeyboardAndFloatingMicrophone() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Floating microphone power benchmark is opt-in", arguments.getString("powerOverlay") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val requestedDetectorId = arguments.getString("powerOverlayCompareDetector")
        val requestedCzechId = arguments.getString("powerOverlayCompareCzechModel")
        val batteryOnly = arguments.getString("powerBatteryOnly") == "true"
        val compareIdle = arguments.getString("powerOverlayCompareIdle") == "true"
        val compareMixed = arguments.getString("powerOverlayCompareMixed") == "true"
        val reuseVerification = arguments.getString("powerOverlayRecentVerification") == "true"
        val auditMixedStop = arguments.getString("powerOverlayAuditMixedStop") == "true"
        val assertLocalTraffic = arguments.getString("powerOverlayAssertLocalTraffic") == "true"
        val auditEnding = arguments.getString("routedCzechEndingAudit") == "true"
        require(!auditEnding || !batteryOnly && requestedCzechId != null) {
            "The ending audit is a USB diagnostic with a routed Czech fixture"
        }
        require(!reuseVerification || requestedDetectorId != null) {
            "Recent file verification requires a paired direct and routed comparison"
        }
        require(!auditMixedStop || compareMixed && !reuseVerification && !batteryOnly) {
            "The mixed Stop audit requires the USB mixed benchmark with full file verification"
        }
        val reportPrefix = when {
            compareMixed -> "floating-dictation-bilingual-mixed"
            requestedCzechId != null -> "floating-dictation-bilingual"
            compareIdle && requestedDetectorId != null -> "floating-dictation-idle-routing"
            compareIdle -> "floating-dictation-idle-control"
            requestedDetectorId != null -> "floating-dictation-routing"
            else -> "floating-dictation"
        }
        val verificationSuffix = if (reuseVerification) "-recent" else ""
        val trafficSuffix = if (assertLocalTraffic) "-local" else ""
        val mode = when {
            batteryOnly -> "discharge"
            auditEnding -> "ending-audit-power"
            else -> "power"
        }
        val reportName = "$reportPrefix$verificationSuffix$trafficSuffix-$mode.txt"
        // A preflight failure must not leave the previous run's completed report at this path.
        val report = AtomicFile(File(context.cacheDir, reportName)).apply { delete() }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = preferences.getString(key, null)
        val current = SpeakSettings.load(context)
        val repository = ModelRepository(context)
        val requestedModelId = arguments.getString("powerOverlayModel")
        val model = ModelCatalog.byId(requestedModelId ?: current.activeModelId)
        check(model != null && model.role == ModelRole.ASR && "en" in model.languages &&
            repository.isInstalled(model)) {
            "Select an installed speech model that supports English or pass its ID with powerOverlayModel"
        }
        val requestedConfig = if (requestedModelId == null) current else current.copy(
            activeModelId = model.id, language = "en".takeIf { model.manualLanguage }, enabled = true,
            routingEnabled = false, semanticEnabled = false,
        )
        check(requestedConfig.enabled) { "Enable dictation before the benchmark" }
        check(!requestedConfig.routingEnabled && !requestedConfig.semanticEnabled) {
            "Turn off routing and text cleanup for a single-model power run"
        }
        val cloud = CloudSettings(context)
        check(CloudTask.entries.none { cloud.active(it) != null }) {
            "Turn off cloud transcription and cleanup before measuring local dictation"
        }
        val detector = requestedDetectorId?.let { id ->
            val spec = requireNotNull(ModelCatalog.byId(id)) { "Select an installed English language detector" }
            require(spec.role == ModelRole.LANGUAGE_DETECTOR && "en" in spec.languages) {
                "Select a language detector that supports English"
            }
            check(repository.isInstalled(spec)) { "Install the selected language detector" }
            spec
        }
        val czechModel = requestedCzechId?.let { id ->
            require(detector != null && "cs" in detector.languages) {
                "The bilingual power run needs a detector for Czech and English"
            }
            val spec = requireNotNull(ModelCatalog.byId(id)) { "Select an installed Czech speech model" }
            require(spec.role == ModelRole.ASR && "cs" in spec.languages && spec.id != model.id) {
                "Select a distinct speech model that supports Czech"
            }
            check(repository.isInstalled(spec)) { "Install the selected Czech speech model" }
            spec
        }
        val mixedFallback = if (compareMixed) {
            require(compareIdle && !auditEnding && model.id == "zipformer-en-streaming" &&
                detector?.id == ModelCatalog.VOXLINGUA_MODEL_ID &&
                czechModel?.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID) {
                "The mixed power comparison requires idle stages, Zipformer English, VoxLingua and FastConformer Czech"
            }
            requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID)).also {
                check(repository.isInstalled(it)) { "Install Orukeet for the mixed power comparison" }
            }
        } else null
        val replayModel = if (auditEnding) {
            require(!checkNotNull(czechModel).streaming) { "The ending audit requires a batch Czech model" }
            arguments.getString("routedCzechReplayModel")?.let { id ->
                requireNotNull(ModelCatalog.byId(id)).also { spec ->
                    require(!spec.streaming && spec.role == ModelRole.ASR && "cs" in spec.languages && spec != czechModel)
                    check(repository.isInstalled(spec)) { "Install the Czech comparison model" }
                }
            }
        } else null
        val config = requestedConfig.copy(
            language = if (detector == null) requestedConfig.language else "en".takeIf { model.manualLanguage },
            livePreview = compareMixed || requestedConfig.livePreview,
            routingAutomaticFallback = false,
            routingFallbackModelId = null,
            routingFallbackOnLanguageChange = false,
        )
        val routedConfig = detector?.let {
            val routes = if (czechModel == null) mapOf("en" to model.id) else mapOf("en" to model.id, "cs" to czechModel.id)
            config.copy(routingEnabled = true, detectorModelId = it.id, routes = routes)
        }
        check(UserSettings.accessibilityDisclosureAccepted(context)) { "Read and accept the accessibility disclosure" }
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            "Allow microphone access before starting the test"
        }
        val audio = context.getSystemService(AudioManager::class.java)
        check(!audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0) {
            "Set an audible media volume for the public loopback clip"
        }
        val fixture = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czechFixture = czechModel?.let {
            pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
                for (index in indices) this[index] = (this[index] * CZECH_LOOPBACK_GAIN).coerceIn(-1f, 1f)
            }
        }
        val mixedFixture = if (compareMixed) {
            val rate = AudioCapture.SAMPLE_RATE
            val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
            val czech = FloatArray(rate * 88 / 10) { source[it] * CZECH_LOOPBACK_GAIN }
            val trim = SpeechGate(paddingMs = 20)
            trim.trim(fixture, rate) + FloatArray(rate) + trim.trim(czech, rate) + FloatArray(rate * 3 / 2)
        } else null
        val mixedPlaybackMs = mixedFixture?.let { publicFixturePcm16(it).size * 1_000L / AudioCapture.SAMPLE_RATE }
        val automation = checkNotNull(instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)) {
            "Run overlay instrumentation with -w so Android provides UI automation"
        }
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        }
        val startLabel = context.getString(R.string.dictation_start)
        val stopLabel = context.getString(R.string.dictation_finish)
        val undoLabel = context.getString(R.string.undo_last_insertion)
        val meter = DictationPowerMeter(context, batteryOnly, fixedWorkWindow = true, report = report)
        val editorIntent = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val uid = Process.myUid()
        val initialTraffic = if (assertLocalTraffic) {
            check(uid == context.applicationInfo.uid) { "Read traffic counters from the app's own process" }
            val sent = TrafficStats.getUidTxBytes(uid)
            val received = TrafficStats.getUidRxBytes(uid)
            check(sent >= 0L && received >= 0L) { "Android did not supply the app's network traffic counters" }
            sent to received
        } else null
        var applied = original
        var editorOpened = false
        fun applyConfiguration(target: SpeakConfig) = synchronized(ModelRepository.mutationLock) {
            check(preferences.getString(key, null) == applied) { "Dictation settings changed before the measurement" }
            if (SpeakSettings.load(context) == target) return@synchronized
            try {
                SpeakSettings.save(context, target)
            } finally {
                applied = preferences.getString(key, null)
            }
        }
        suspend fun awaitPhaseEditor(phaseConfig: SpeakConfig, without: String? = null) {
            if (phaseConfig.enabled) {
                automation.awaitControl(startLabel, without = without)
            } else {
                automation.awaitHiddenControl(context.packageName, editorIsPassword = false)
                check(ServiceConnection.connected.value) { "The paused accessibility service disconnected" }
            }
        }
        try {
            context.startActivity(editorIntent)
            editorOpened = true
            Log.i("SeliaSpeakPower", "overlay_waiting enable the accessibility service and return to the test editor")
            if (batteryOnly) {
                // Set up the editor before disconnecting USB, without changing dictation preferences.
                checkNotNull(withTimeoutOrNull(120_000) {
                    while (true) {
                        val windows = automation.windows
                        if (ServiceConnection.connected.value && windows.hasKeyboard() &&
                            windows.focusedTestEditor(context.packageName) != null) break
                        delay(100)
                    }
                    true
                }) { "Enable the accessibility service and focus the test editor with the keyboard open" }
            }
            meter.runPhases {
                applyConfiguration(config)
                automation.awaitControl(startLabel, 120_000)
                Log.i("SeliaSpeakPower", "overlay_ready model=${model.id} live_preview=${config.livePreview}")
                meter.recordOverlayConditions(config.livePreview, audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                    audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), mixedPlaybackMs)
                var mixedTranscriptsMatched = true
                val mixedStops = mutableListOf<OrukeetPauseStop>()
                suspend fun play(samples: FloatArray) {
                    withTimeout(samples.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000) {
                        playPublicFixture(samples)
                    }
                }
                suspend fun dictate(
                    samples: FloatArray, language: String, onCommitted: ((String) -> Unit)? = null,
                    stopEvidence: OrukeetPauseStop? = null,
                ) {
                    val start = automation.awaitControl(startLabel)
                    val before = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    check(before.isShowingHintText || before.text.isNullOrEmpty()) {
                        "The test editor must be empty before each recording"
                    }
                    val beforeStart = before.textSelectionStart
                    val beforeEnd = before.textSelectionEnd
                    val startMs = SystemClock.elapsedRealtime()
                    val startCpuMs = Process.getElapsedCpuTime()
                    start.click()
                    automation.awaitControl(stopLabel)
                    play(samples)
                    val stop = if (stopEvidence == null) automation.awaitControl(stopLabel)
                    else automation.awaitControl(stopLabel, editorMatches = { field ->
                        if (!field.isShowingHintText) stopEvidence.preview = field.text?.toString()
                        true
                    })
                    val stopMs = SystemClock.elapsedRealtime()
                    if (stopEvidence != null) stopEvidence.stopAt = stopMs
                    val stopCpuMs = Process.getElapsedCpuTime()
                    stop.click()
                    val undoControl = automation.awaitControl(undoLabel)
                    automation.awaitControl(startLabel)
                    val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    val commitMs = SystemClock.elapsedRealtime()
                    val commitCpuMs = Process.getElapsedCpuTime()
                    val text = editor.text.toString().wordsOnly()
                    if (stopEvidence != null) stopEvidence.committed = text
                    onCommitted?.invoke(text)
                    val reference = when (language) {
                        "cs" -> CZECH_REFERENCE.wordsOnly()
                        "en-cs" -> "$LOOPBACK_ENGLISH_REFERENCE ${CZECH_REFERENCE.wordsOnly()}"
                        else -> LOOPBACK_ENGLISH_REFERENCE
                    }
                    val edits = wordEdits(reference, text)
                    meter.recordDictationTranscript(language, reference.count { it == ' ' } + 1, edits,
                        firstWordMatches = text.substringBefore(' ') == reference.substringBefore(' '),
                        lastWordMatches = text.substringAfterLast(' ') == reference.substringAfterLast(' '))
                    val expected = when {
                        language == "en-cs" -> edits <= 2 && text.startsWith("$LOOPBACK_ENGLISH_REFERENCE ")
                        language == "cs" -> edits <= 1
                        routedConfig != null -> text == reference
                        else -> "country can do for you" in text && "do for your country" in text
                    }
                    undoControl.click()
                    automation.awaitControl(startLabel, without = undoLabel, editorMatches = { restored ->
                        (restored.isShowingHintText || restored.text.isNullOrEmpty()) &&
                            restored.textSelectionStart == beforeStart && restored.textSelectionEnd == beforeEnd
                    })
                    if (language == "en-cs") {
                        mixedTranscriptsMatched = mixedTranscriptsMatched && expected
                    } else {
                        check(expected) { "The real editor did not receive the expected final dictation" }
                    }
                    meter.recordDictationTiming(stopMs - startMs, stopCpuMs - startCpuMs,
                        commitMs - stopMs, commitCpuMs - stopCpuMs, undoVerified = true)
                }
                val idle: suspend () -> Unit = { }
                val speaker: suspend () -> Unit = { play(fixture) }
                val speakerCzech: suspend () -> Unit = { play(checkNotNull(czechFixture)) }
                val speakerMixed: suspend () -> Unit = { play(checkNotNull(mixedFixture)) }
                val dictateEnglish: suspend () -> Unit = { dictate(fixture, "en") }
                val dictateCzech: suspend () -> Unit = { dictate(checkNotNull(czechFixture), "cs") }
                val dictateMixed: suspend () -> Unit = {
                    dictate(checkNotNull(mixedFixture), "en-cs", stopEvidence = mixedStops.lastOrNull())
                }
                val phases = buildList {
                    if (compareIdle) add(Triple("overlay_idle_paused", config.copy(enabled = false), idle))
                    add(Triple("overlay_idle_keyboard", config, idle))
                    add(Triple("overlay_speaker_only", config, speaker))
                    add(Triple("overlay_dictation_${model.id}", config, dictateEnglish))
                    routedConfig?.let {
                        add(Triple("overlay_routed_${it.detectorModelId}_${model.id}", it, dictateEnglish))
                        if (czechModel != null) {
                            add(Triple("overlay_speaker_only_cs", config, speakerCzech))
                            add(Triple("overlay_routed_${it.detectorModelId}_${czechModel.id}", it, dictateCzech))
                        }
                        if (mixedFallback != null) {
                            add(Triple("overlay_speaker_only_en_cs", config, speakerMixed))
                            add(Triple("overlay_routed_en_cs", it.copy(
                                routingFallbackModelId = mixedFallback.id, routingFallbackOnLanguageChange = true,
                            ), dictateMixed))
                        }
                    }
                }
                repeat(2) { round ->
                    var englishFormatterVerified: Boolean? = null
                    for ((phase, phaseConfig, work) in if (round == 0) phases else phases.asReversed()) {
                        applyConfiguration(phaseConfig)
                        awaitPhaseEditor(phaseConfig, without = undoLabel)
                        check(SpeakSettings.load(context) == phaseConfig) { "Dictation settings changed before $phase" }
                        val stageStarted = System.currentTimeMillis()
                        val mixedChoices = if (work === dictateMixed) ConcurrentLinkedQueue<RecognitionChoice>() else null
                        val speech = when (work) {
                            dictateEnglish -> model
                            dictateCzech -> czechModel
                            else -> null
                        }
                        val checks = when {
                            work === dictateMixed -> listOfNotNull(model, detector, czechModel, mixedFallback)
                            speech != null && routedConfig != null ->
                                listOfNotNull(speech, detector.takeIf { phaseConfig.routingEnabled })
                            else -> emptyList()
                        }
                        val mixedStop = if (auditMixedStop && mixedChoices != null) {
                            OrukeetPauseStop(checks).also(mixedStops::add)
                        } else null
                        if (checks.isEmpty()) meter.measure(round, phase, work) else {
                            // Equalize each first verification. The system page cache can remain warm.
                            checks.forEach(repository::forgetRecentVerificationForTest)
                            repository.forgetRecentVerificationForTest(ModelCatalog.formatter)
                            if (reuseVerification) {
                                val formatter = ModelCatalog.formatter.takeIf(repository::isInstalled)
                                for (spec in checks + listOfNotNull(formatter)) {
                                    // Prime the real verification cache outside the measured window.
                                    checkNotNull(repository.acquireVerified(spec, invalidateOnMismatch = false)).close()
                                }
                            }
                            val firstVerificationReused = ConcurrentHashMap<String, Boolean>()
                            suspend fun measure(workload: suspend () -> Unit) {
                                check(ModelRepository.observeVerificationForTest == null)
                                if (mixedChoices != null) {
                                    check(DictationRecognition.observeRoutedRecognitionChoiceForTest == null)
                                    DictationRecognition.observeRoutedRecognitionChoiceForTest = { mixedChoices.add(it) }
                                }
                                ModelRepository.observeVerificationForTest = { spec, reused ->
                                    firstVerificationReused.putIfAbsent(spec.id, reused)
                                    mixedStop?.verifications?.putIfAbsent(spec.id, reused to SystemClock.elapsedRealtime())
                                }
                                try {
                                    if (mixedStop == null) meter.measure(round, phase, workload)
                                    else observeOrukeetPauseDecode(mixedStop) { meter.measure(round, phase, workload) }
                                } finally {
                                    ModelRepository.observeVerificationForTest = null
                                    if (mixedChoices != null) DictationRecognition.observeRoutedRecognitionChoiceForTest = null
                                }
                            }
                            if (auditEnding && work === dictateCzech) {
                                auditRoutedCzechEnding(context, round + 1, CZECH_REFERENCE.wordsOnly(), replayModel) { observe ->
                                    measure { dictate(checkNotNull(czechFixture), "cs", observe) }
                                }
                            } else {
                                measure(work)
                            }
                            check(checks.all { it.id in firstVerificationReused.keys } &&
                                firstVerificationReused.values.all { it == reuseVerification }) {
                                "The first file verification for each measured model must match the benchmark mode"
                            }
                            if (work === dictateEnglish) {
                                val verified = ModelCatalog.formatter.id in firstVerificationReused.keys
                                check(englishFormatterVerified == null || englishFormatterVerified == verified) {
                                    "Both English modes must agree on whether the formatter was verified"
                                }
                                englishFormatterVerified = verified
                            }
                            meter.recordModelVerification(firstVerificationReused.keys, reuseVerification)
                        }
                        if (mixedChoices != null) {
                            val opening = RecognitionChoice(model, "en")
                            val resumed = RecognitionChoice(checkNotNull(czechModel), "cs")
                            val final = RecognitionChoice(checkNotNull(mixedFallback), null)
                            check(mixedChoices.toList() == listOf(opening, resumed, final)) {
                                "Mixed dictation must open on Zipformer, resume on FastConformer and finish on Orukeet"
                            }
                            meter.recordVerifiedRoute(final.model.id, "auto", opening.model.id to resumed.model.id)
                            if (mixedStop != null && mixedStop.clauses.any { it.third }) {
                                mixedStop.emptyEndingRecovered = automation.awaitRoutingLog(stageStarted,
                                    "recovered empty ending model=${ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID}",
                                    timeoutMs = 800, required = false)
                            }
                        } else if (phaseConfig.routingEnabled) {
                            val language = if (work === dictateCzech) "cs" else "en"
                            val selected = phaseConfig.routes.getValue(language)
                            automation.awaitRoutingLog(stageStarted, "final model=$selected language=$language")
                            meter.recordVerifiedRoute(selected, language)
                        }
                        awaitPhaseEditor(phaseConfig)
                        check(SpeakSettings.load(context) == phaseConfig) { "Dictation settings changed during $phase" }
                    }
                }
                initialTraffic?.let { (sent, received) ->
                    meter.recordLocalTraffic(TrafficStats.getUidTxBytes(uid) - sent,
                        TrafficStats.getUidRxBytes(uid) - received)
                }
                // Replay after both rounds so decoder work cannot change a measured phase.
                for ((index, stopEvidence) in mixedStops.withIndex()) {
                    val reference = "$LOOPBACK_ENGLISH_REFERENCE ${CZECH_REFERENCE.wordsOnly()}"
                    replayOrukeetPauseStop(context, stopEvidence)
                    check(auditOrukeetPauseStop(context, index + 1, reference, stopEvidence))
                }
                check(mixedTranscriptsMatched) { "The mixed editor transcript missed its accuracy target" }
            }
        } finally {
            try {
                if (editorOpened) context.startActivity(editorIntent.putExtra(OverlayPowerEditorActivity.CLOSE, true))
            } finally {
                synchronized(ModelRepository.mutationLock) {
                    if (applied != original && preferences.getString(key, null) == applied) {
                        check(preferences.edit().putString(key, original).commit()) { "Could not restore dictation settings" }
                    }
                }
            }
        }
    }

    @Test
    fun previewsEnglishAndCzechThroughTheFloatingMicrophone() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Orukeet overlay preview is opt-in", arguments.getString("orukeetOverlayPreview") == "true")
        checkDictationOverlay()
    }

    @Test
    fun formatsLiveCzechInAnExternalEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("liveFormatterOverlay")
        assumeTrue(mode != null)
        require(mode in setOf("baseline", "candidate"))
        val candidate = mode == "candidate"
        val replay = args.getString("routedPcmReplay") == "true"
        val longReplay = args.getString("longFormatterOverlay") == "true"
        val cleanupHandoff = args.getString("formatterCleanupHandoff") == "true"
        require(!longReplay || candidate && replay)
        require(!cleanupHandoff || candidate && replay && !longReplay)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = ModelRepository(context)
        if (cleanupHandoff) {
            val cleanup = requireNotNull(ModelCatalog.byId(ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID))
            val speech = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
            val memory = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
            check(repository.isInstalled(cleanup) && !ModelCatalog.allowsLiveCleanup(speech, cleanup, memory.totalMem)) {
                "This check needs Orukeet to defer the installed cleanup model until Stop."
            }
        }
        if (candidate && args.getString("installFormatterFixture") == "true") {
            check(ModelCatalog.formatter.files.all { repository.file(ModelCatalog.formatter, it.name).length() == it.size }) {
                "Stage the pinned formatter files before local fixture installation."
            }
            repository.download(ModelCatalog.formatter) { _, _ -> }
        }
        check(repository.isInstalled(ModelCatalog.formatter) == candidate) {
            "The candidate requires an installed formatter. The baseline requires its absence."
        }
        val owner = instrumentation.context.packageName
        check(owner != context.packageName)
        check(UserSettings.accessibilityDisclosureAccepted(context))
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val editor = Intent().setClassName(owner, ExternalEditorActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val fixture = pinnedFixture(context, "context-cleanup/cs-weekday.wav",
            "08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a")
        val phraseAudio = FloatArray(AudioCapture.SAMPLE_RATE / 2) + fixture + FloatArray(AudioCapture.SAMPLE_RATE)
        val settings = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val cancel = context.getString(R.string.cancel_recording)
        val undo = context.getString(R.string.undo_last_insertion)
        val originalAction = context.getString(R.string.use_raw_transcript)
        val pssBefore = Debug.getPss()
        fun restored(field: AccessibilityNodeInfo) = field.text.toString() == "Before After" &&
            field.textSelectionStart == 7 && field.textSelectionEnd == 7
        fun containsAtCaret(field: AccessibilityNodeInfo, text: String) =
            field.text.toString() == "Before $text After" &&
                field.textSelectionStart == 7 + text.length && field.textSelectionEnd == 7 + text.length
        val (original, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = settings.getString(SpeakSettings.CONFIGURATION_KEY, null)
            val config = SpeakSettings.load(context)
            SpeakSettings.save(context, config.copy(
                activeModelId = ModelCatalog.ORUKEET_MODEL_ID, language = null, enabled = true,
                livePreview = true, routingEnabled = false, semanticEnabled = cleanupHandoff,
                semanticModelId = if (cleanupHandoff) ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID else config.semanticModelId,
            ))
            stored to checkNotNull(settings.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        try {
            val pssReady = Debug.getPss()
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(editor)
            Log.i("SeliaSpeakQA", "live_formatter stage=waiting_for_service mode=$mode")
            for (cancelTake in if (cleanupHandoff) listOf(false) else listOf(false, true)) {
                val longTake = longReplay && !cancelTake
                val audio = if (longTake) FloatArray(8 * phraseAudio.size) { phraseAudio[it % phraseAudio.size] }
                    else phraseAudio
                val audioMs = audio.size * 1_000L / AudioCapture.SAMPLE_RATE
                val preview = AtomicReference<String?>(null)
                val final = AtomicReference<String?>(null)
                val finalOriginal = AtomicReference<String?>(null)
                fun matchesFormat(field: AccessibilityNodeInfo, expected: String?, finished: Boolean): Boolean {
                    if (expected == null) return false
                    if (!longTake) return containsAtCaret(field, expected)
                    val actual = field.text.toString().removePrefix("Before ").removeSuffix(" After")
                    return containsAtCaret(field, actual) && actual.wordsOnly() == expected.wordsOnly() &&
                        actual.firstOrNull()?.isUpperCase() == true && actual.endsWith(".") == finished
                }
                val transform: (String, Boolean) -> String = { transcript, finished ->
                    // Lowercase the first letter to model a raw hypothesis before capitalization.
                    val source = transcript.replaceFirstChar { it.lowercaseChar() }.trimEnd('.')
                    val words = source.wordsOnly()
                    if ((!longTake || source.length > 200) && words.startsWith("kácení ") &&
                        "napalovan" in words && "úter" in words) {
                        val expected = if (candidate) source.replaceFirstChar { it.uppercaseChar() }.let {
                            if (finished) "$it." else it
                        } else source
                        if (finished) {
                            finalOriginal.set(transcript)
                            final.set(expected)
                        } else preview.set(expected)
                    }
                    source
                }
                val complete = CompletableDeferred<Unit>()
                val samples = if (replay) publicFixturePcm16(audio) else null
                var offset = 0
                val deliver: (ShortArray) -> Unit = { chunk ->
                    val pcm = checkNotNull(samples)
                    val count = minOf(chunk.size, pcm.size - offset)
                    pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                    chunk.fill(0, fromIndex = count)
                    offset += count
                    if (offset == pcm.size) complete.complete(Unit)
                }
                try {
                    val ready = automation.awaitControl(start, 120_000L, editorOwner = owner, editorMatches = ::restored)
                    check(VoiceAccessibilityService.nextFormatterInputForTest.compareAndSet(null, transform))
                    if (replay) check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, deliver))
                    val started = SystemClock.elapsedRealtime()
                    automation.tap(ready)
                    automation.awaitControl(stop, editorOwner = owner)
                    val (listening, previewLatency) = coroutineScope {
                        val observation = async {
                            val control = automation.awaitControl(stop, maxOf(12_000L, audioMs + 8_000L),
                                editorOwner = owner, editorMatches = { field ->
                                matchesFormat(field, preview.get(), finished = false)
                            })
                            control to (SystemClock.elapsedRealtime() - started)
                        }
                        withTimeout(audioMs + 4_000L) {
                            if (replay) complete.await() else playPublicFixture(audio)
                        }
                        observation.await()
                    }
                    Log.i("SeliaSpeakQA", "live_formatter stage=preview mode=$mode cancel=$cancelTake " +
                        "preview_ms=$previewLatency long=$longTake chars=${preview.get()?.length} " +
                        "before_pss=$pssBefore ready_pss=$pssReady preview_pss=${Debug.getPss()}")
                    if (cancelTake) {
                        automation.tap(automation.awaitControl(cancel, editorOwner = owner))
                    } else {
                        val stoppedAt = SystemClock.elapsedRealtime()
                        automation.tap(listening)
                        if (cleanupHandoff) {
                            val useOriginal = automation.awaitControl(originalAction, 12_000L, editorOwner = owner,
                                editorMatches = { field -> matchesFormat(field, final.get(), finished = true) })
                            Log.i("SeliaSpeakQA", "live_formatter stage=formatted_while_cleanup_pending " +
                                "stop_to_formatted_ms=${SystemClock.elapsedRealtime() - stoppedAt}")
                            automation.tap(useOriginal)
                        }
                        val revert = automation.awaitControl(undo, 15_000L, editorOwner = owner, editorMatches = { field ->
                            if (cleanupHandoff) finalOriginal.get()?.let { containsAtCaret(field, it) } == true
                            else matchesFormat(field, final.get(), finished = true)
                        })
                        automation.tap(revert)
                    }
                    automation.awaitControl(start, editorOwner = owner, editorMatches = ::restored)
                    val other = automation.windows.asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                        .mapNotNull { it.root }.filter { it.packageName?.toString() == owner }
                        .flatMap { it.findAccessibilityNodeInfosByViewId("android:id/input").asSequence() }.firstOrNull()
                    check(other?.text?.toString() == "Unrelated field")
                    Log.i("SeliaSpeakQA", "live_formatter stage=restored mode=$mode cancel=$cancelTake")
                } finally {
                    VoiceAccessibilityService.nextFormatterInputForTest.compareAndSet(transform, null)
                    if (replay) VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(deliver, null)
                }
            }
        } finally {
            context.startActivity(Intent(editor).putExtra(ExternalEditorActivity.CLOSE_FIXTURE, true))
            info.flags = flags
            automation.serviceInfo = info
            synchronized(ModelRepository.mutationLock) {
                if (settings.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                    check(settings.edit().putString(SpeakSettings.CONFIGURATION_KEY, original).commit())
                }
            }
        }
    }

    @Test
    fun revisesAnExternalEditorBeforeStop() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("externalLiveCleanup") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val replay = args.getString("routedPcmReplay") == "true"
        val compactMode = args.getString("externalCompactCzech")
        val czech = compactMode != null
        val compact = compactMode == "live"
        require(compactMode == null || compactMode in setOf("baseline", "live"))
        val measure = args.getString("externalCleanupTiming") == "true" || czech
        // The compact Czech context experiment applies only to Qwen3 1.7B.
        val cleanupModel = args.getString("semanticModel")
            ?: if (czech) ModelCatalog.QWEN_17B_MODEL_ID else ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID
        val speechModel = if (czech) ModelCatalog.ORUKEET_MODEL_ID else
            args.getString("externalSpeechModel") ?: "zipformer-en-streaming"
        val editsAfterStop = args.getString("externalCleanupAfterStop") == "true" || compactMode == "baseline"
        val measureText = args.getString("externalCleanupTextTiming") == "true"
        require(!measureText || measure && editsAfterStop)
        val verifyUndoDuringClose = args.getString("externalCleanupUndoDuringClose") == "true"
        require(!verifyUndoDuringClose || measureText && replay)
        val closeReached = CompletableDeferred<Unit>()
        val allowClose = CompletableDeferred<Unit>()
        val beforeClose: suspend () -> Unit = {
            closeReached.complete(Unit)
            allowClose.await()
        }
        // `true` replays the English retraction and `cs` the Czech one.
        val czechNeverMind = args.getString("externalNeverMind") == "cs"
        val neverMind = args.getString("externalNeverMind") == "true" || czechNeverMind
        // Both fixtures discard what was said first and keep only the requested words.
        val scratchDraft = args.getString("externalScratchDraft") == "true" || neverMind
        val keepOriginalWithPendingEdit = args.getString("externalPendingCleanupWrite") == "true"
        val cleanupFailure = args.getString("externalCleanupFailure")
        require(cleanupFailure == null || cleanupFailure in setOf("insert", "copy", "move") &&
            !keepOriginalWithPendingEdit && !editsAfterStop && !scratchDraft)
        require(!keepOriginalWithPendingEdit || !editsAfterStop && !scratchDraft)
        require(!czech || replay && cleanupModel == ModelCatalog.QWEN_17B_MODEL_ID &&
            !scratchDraft && !keepOriginalWithPendingEdit && cleanupFailure == null &&
            (!compact || !editsAfterStop))
        require(speechModel == "zipformer-en-streaming" || speechModel == ModelCatalog.ORUKEET_MODEL_ID)
        require(ModelCatalog.byId(cleanupModel)?.role == ModelRole.SEMANTIC)
        if (czech) {
            val memory = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
            check(!ModelCatalog.allowsLiveCleanup(requireNotNull(ModelCatalog.byId(speechModel)),
                requireNotNull(ModelCatalog.byId(cleanupModel)), memory.totalMem)) {
                "The control must defer cleanup on this device"
            }
        }
        val owner = instrumentation.context.packageName
        val editor = Intent().setClassName(owner, ExternalEditorActivity::class.java.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(ExternalEditorActivity.DEFER_CLEANED_TEXT, keepOriginalWithPendingEdit)
        check(owner != context.packageName)
        check(UserSettings.accessibilityDisclosureAccepted(context))
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val fixture = if (czech) pinnedFixture(context, "context-cleanup/cs-restart.wav",
            "b4575a298c01a12a7ef62c8e706032adabd116db96fd34a6352131ddce084669")
        // Microsoft Jakub (WinRT) reading "Napiš mu, že přijdu pozdě. Vlastně nic, napiš jen OK."
        else if (czechNeverMind) pinnedFixture(context, "raw-czech-never-mind.wav",
            "62fd029266963a442bb17629f801cd3e85ebee1e1bd5e9f2d523f737305ce0fa")
        else if (neverMind) pinnedFixture(context, "raw-english-never-mind.wav",
            "a422737c4fd4a9f3968a3c2bfa9da32d586efe9b943b22071ed034d02c575dfe")
        else if (scratchDraft) pinnedFixture(context, "raw-english-scratch.wav",
            "f8c5a7885abfb5daa6b4d2fc04c6634a69c84e5dd7452af32d78bddd4da5bfa7")
        else pinnedFixture(context, "raw-english-restart.wav",
            "c628b25a5ddf337480328f513d91b06a669382a2e09e91950bd7b8d243a6abab")
        val audio = FloatArray(AudioCapture.SAMPLE_RATE / 2) + fixture + FloatArray(AudioCapture.SAMPLE_RATE)
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val automation = InstrumentationRegistry.getInstrumentation().getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val previousFlags = info.flags
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        val raw = context.getString(R.string.use_raw_transcript)
        fun restored(field: AccessibilityNodeInfo) = field.text.toString() == "Before After" &&
            field.textSelectionStart == 7 && field.textSelectionEnd == 7
        fun insertedText(field: AccessibilityNodeInfo): String {
            val text = field.text.toString()
            val cursor = field.textSelectionEnd
            if (cursor !in 8..text.length || field.textSelectionStart != cursor ||
                !text.startsWith("Before ") || text.substring(cursor) != " After") return ""
            return text.substring(7, cursor)
        }
        fun inserted(field: AccessibilityNodeInfo): String = insertedText(field).wordsOnly()
        val complete = CompletableDeferred<Unit>()
        val samples = if (replay) publicFixturePcm16(audio) else null
        var offset = 0
        val deliver: (ShortArray) -> Unit = { chunk ->
            val pcm = checkNotNull(samples)
            val count = minOf(chunk.size, pcm.size - offset)
            pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
            chunk.fill(0, fromIndex = count)
            offset += count
            if (offset == pcm.size) complete.complete(Unit)
        }
        val (original, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = prefs.getString(SpeakSettings.CONFIGURATION_KEY, null)
            SpeakSettings.save(context, SpeakSettings.load(context).copy(
                activeModelId = speechModel, language = "en".takeUnless { speechModel == ModelCatalog.ORUKEET_MODEL_ID },
                enabled = true, livePreview = true,
                routingEnabled = false, semanticEnabled = true, semanticModelId = cleanupModel,
            ))
            stored to checkNotNull(prefs.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        try {
            if (compact) check(SemanticEngine.compactContextForTest.compareAndSet(false, true))
            info.flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(editor)
            Log.i("SeliaSpeakQA", "external_live_cleanup stage=waiting_for_service model=$cleanupModel")
            val ready = automation.awaitControl(start, 120_000L, editorOwner = owner, editorMatches = ::restored)
            if (replay) check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, deliver))
            if (measure) check(VoiceAccessibilityService.measureNextLiveCleanupForTest.compareAndSet(false, true))
            if (verifyUndoDuringClose) {
                check(VoiceAccessibilityService.beforeLiveCleanupCloseForTest.compareAndSet(null, beforeClose))
            }
            val started = SystemClock.elapsedRealtime()
            automation.tap(ready)
            automation.awaitControl(stop, editorOwner = owner)
            withTimeout(audio.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000L) {
                if (replay) complete.await() else playPublicFixture(audio)
            }
            val rawPreview = automation.awaitControl(stop, editorOwner = owner, editorMatches = {
                val words = inserted(it)
                when {
                    czech -> "zítra pošlu zprávu" in words && "napiš jen" in words
                    // Orukeet's live phrases misheard the Czech ending; the decode after Stop is checked below.
                    czechNeverMind -> "pozdě" in words.split(' ')
                    neverMind -> "late" in words.split(' ') && "mind" in words.split(' ')
                    scratchDraft -> "report" in words.split(' ') && "tomorrow" in words.split(' ')
                    else -> "exactly the words" in words && words.endsWith("cancel the appointment")
                }
            })
            Log.i("SeliaSpeakQA", "external_live_cleanup stage=raw_before_stop preview_ms=${SystemClock.elapsedRealtime() - started}")
            fun corrected(field: AccessibilityNodeInfo): Boolean =
                if (czech) insertedText(field).trim() == "OK"
                else if (neverMind) inserted(field) in setOf("ok", "okay")
                else inserted(field) == if (scratchDraft) "ready" else "cancel the appointment"
            fun logCzechEditor(stage: String) {
                val value = automation.windows.focusedTestEditor(owner)?.let(::insertedText).orEmpty().trim()
                val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                Log.i("SeliaSpeakQA", "compact_czech_cleanup mode=$compactMode editor_stage=$stage " +
                    "text_sha256=$digest exact=${value == "OK"} normalized=${value.wordsOnly() == "ok"} chars=${value.length}")
            }
            if (czech) logCzechEditor("raw")
            var stoppedAt = 0L
            var stoppedCpu = 0L
            var czechLiveMatches = !compact
            var originalWords = ""
            if (cleanupFailure != null) {
                originalWords = inserted(checkNotNull(automation.windows.focusedTestEditor(owner)))
                check("exactly the words" in originalWords && originalWords.endsWith("cancel the appointment"))
                val since = System.currentTimeMillis()
                check(VoiceAccessibilityService.failNextFinalCleanupForTest.compareAndSet(false, true))
                automation.tap(rawPreview)
                automation.awaitRoutingLog(since, "injected cleanup failure")
                val useOriginal = automation.awaitControl(raw, timeoutMs = 5_000, editorOwner = owner)
                if (cleanupFailure == "copy") {
                    val dialog = automation.awaitOverlayDialog(context.getString(R.string.copy_result_title), 20_000)
                    val elapsed = System.currentTimeMillis() - since
                    val message = dialog.findAccessibilityNodeInfosByViewId("android:id/message").single().text.toString()
                    check(message.substringAfter("\n\n", "").wordsOnly() == originalWords)
                    dialog.findAccessibilityNodeInfosByViewId("android:id/button2").single().click()
                    automation.awaitControl(start, without = raw, editorOwner = owner, editorMatches = ::restored)
                    Log.i("SeliaSpeakQA", "cleanup_failure copy_available=true original_editor_restored=true elapsed_ms=$elapsed")
                    return@runBlocking
                }
                if (cleanupFailure == "move") {
                    val field = checkNotNull(automation.windows.focusedTestEditor(owner))
                    val unchanged = field.text.toString()
                    check(field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 0)
                    }))
                    automation.awaitControl(start, without = raw, editorOwner = owner, editorMatches = {
                        it.text?.toString() == unchanged && it.textSelectionStart == 0 && it.textSelectionEnd == 0
                    })
                    Log.i("SeliaSpeakQA", "cleanup_failure changed_caret_preserved=true original_offer_closed=true")
                    return@runBlocking
                }
                automation.tap(useOriginal)
            } else if (keepOriginalWithPendingEdit) {
                val pending = automation.awaitControl(stop, 45_000L, editorOwner = owner, editorMatches = {
                    it.contentDescription?.toString() == ExternalEditorActivity.CLEANED_TEXT_PENDING &&
                        "exactly the words" in inserted(it)
                })
                originalWords = inserted(checkNotNull(automation.windows.focusedTestEditor(owner)))
                check(originalWords.endsWith("cancel the appointment"))
                pending.click()
                automation.awaitControl(raw, editorOwner = owner).click()
                Log.i("SeliaSpeakQA", "external_live_cleanup stage=keep_original_pending_write")
                val focus = checkNotNull(automation.windows.focusedTestEditor(owner))
                val release = focus.actionList.single { it.label?.toString() == PendingCleanupWrite.RELEASE_LABEL }
                check(focus.performAction(release.id)) { "The editor did not release its pending correction" }
            } else if (editsAfterStop) {
                stoppedAt = SystemClock.elapsedRealtime()
                if (measure) stoppedCpu = Process.getElapsedCpuTime()
                automation.tap(rawPreview)
            } else {
                val revised = try {
                    automation.awaitControl(stop, 45_000L, editorOwner = owner, editorMatches = {
                        if (czech) inserted(it) == "ok" else corrected(it)
                    })
                } catch (error: IllegalStateException) {
                    if (czech) logCzechEditor("no_live_correction")
                    throw error
                }
                Log.i("SeliaSpeakQA", "external_live_cleanup stage=revised_before_stop elapsed_ms=${SystemClock.elapsedRealtime() - started}")
                if (compact) {
                    czechLiveMatches = automation.windows.focusedTestEditor(owner)?.let(::corrected) == true
                    logCzechEditor("live")
                }
                stoppedAt = SystemClock.elapsedRealtime()
                if (measure) stoppedCpu = Process.getElapsedCpuTime()
                automation.tap(revised)
            }
            if (measureText) {
                withTimeout(90_000L) {
                    while (automation.windows.focusedTestEditor(owner)?.let(::corrected) != true) delay(25)
                }
                Log.i("SeliaSpeakQA", "external_live_cleanup stage=corrected_text " +
                    "stop_to_text_ms=${SystemClock.elapsedRealtime() - stoppedAt}")
            }
            var observedOriginal = false
            if (verifyUndoDuringClose) withTimeout(5_000) { closeReached.await() }
            val cancel = context.getString(R.string.cancel_recording)
            val revert = automation.awaitControl(undo, if (verifyUndoDuringClose) 5_000L else 90_000L,
                without = cancel.takeIf { verifyUndoDuringClose }, editorOwner = owner, editorMatches = {
                if (keepOriginalWithPendingEdit) {
                    val restoredRaw = it.contentDescription?.toString() == ExternalEditorActivity.CLEANED_TEXT_RELEASED &&
                        inserted(it) == originalWords
                    if (restoredRaw && !observedOriginal) {
                        observedOriginal = true
                        Log.i("SeliaSpeakQA", "external_live_cleanup stage=original_after_editor_ack")
                    }
                    restoredRaw
                } else if (czech) insertedText(it).isNotBlank()
                else if (cleanupFailure != null) inserted(it) == originalWords
                else corrected(it)
            })
            val czechMatches = !czech || automation.windows.focusedTestEditor(owner)?.let(::corrected) == true
            if (measure && stoppedAt > 0) {
                Log.i("SeliaSpeakQA", "external_live_cleanup stage=commit model=$cleanupModel " +
                    "speech=$speechModel stop_to_commit_ms=${SystemClock.elapsedRealtime() - stoppedAt} " +
                    "stop_cpu_ms=${Process.getElapsedCpuTime() - stoppedCpu}")
            }
            if (czech) {
                logCzechEditor("committed")
                Log.i("SeliaSpeakQA", "compact_czech_cleanup mode=$compactMode stop_to_commit_ms=${SystemClock.elapsedRealtime() - stoppedAt}")
            }
            if (verifyUndoDuringClose) {
                val unexpectedRecording: (ShortArray) -> Unit = {}
                check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, unexpectedRecording))
                try {
                    automation.tap(automation.awaitControl(start, editorOwner = owner, editorMatches = ::corrected))
                    instrumentation.waitForIdleSync()
                    check(VoiceAccessibilityService.nextReplayPcm16ForTest.get() === unexpectedRecording) {
                        "A new recording started while the cleanup engine was open"
                    }
                } finally {
                    VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(unexpectedRecording, null)
                }
            }
            automation.tap(revert)
            automation.awaitControl(start, without = raw, editorOwner = owner, editorMatches = ::restored)
            if (verifyUndoDuringClose) {
                Log.i("SeliaSpeakQA", "external_live_cleanup stage=undo_during_close")
                val since = System.currentTimeMillis()
                allowClose.complete(Unit)
                automation.awaitRoutingLog(since, "live_cleanup_close", tag = "SeliaSpeakQA", matchPrefix = true)
                instrumentation.waitForIdleSync()
                automation.tap(automation.awaitControl(start, editorOwner = owner, editorMatches = ::restored))
                automation.awaitControl(stop, editorOwner = owner)
                automation.tap(automation.awaitControl(cancel, editorOwner = owner))
                automation.awaitControl(start, without = cancel, editorOwner = owner, editorMatches = ::restored)
                Log.i("SeliaSpeakQA", "external_live_cleanup stage=restarted_after_close")
            }
            val other = automation.windows.asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .mapNotNull { it.root }.filter { it.packageName?.toString() == owner }
                .flatMap { it.findAccessibilityNodeInfosByViewId("android:id/input").asSequence() }.firstOrNull()
            check(other?.text?.toString() == "Unrelated field") { "Dictation changed the second field" }
            Log.i("SeliaSpeakQA", "external_live_cleanup committed=true undo_restored=true editor=$owner")
            check(czechMatches && czechLiveMatches) { "The Czech spoken restart did not produce exactly OK" }
        } finally {
            if (verifyUndoDuringClose) {
                allowClose.complete(Unit)
                VoiceAccessibilityService.beforeLiveCleanupCloseForTest.compareAndSet(beforeClose, null)
            }
            if (compact) SemanticEngine.compactContextForTest.set(false)
            if (replay) VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(deliver, null)
            if (measure) VoiceAccessibilityService.measureNextLiveCleanupForTest.set(false)
            if (cleanupFailure != null) VoiceAccessibilityService.failNextFinalCleanupForTest.set(false)
            info.flags = previousFlags
            automation.serviceInfo = info
            synchronized(ModelRepository.mutationLock) {
                if (prefs.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                    check(prefs.edit().putString(SpeakSettings.CONFIGURATION_KEY, original).commit())
                }
            }
            if (czech || keepOriginalWithPendingEdit || cleanupFailure != null) context.startActivity(Intent(editor)
                .putExtra(ExternalEditorActivity.CLOSE_FIXTURE, true))
        }
    }

    @Test
    fun transcribesBothLanguageOrdersWithoutAnInsertedPause() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("continuousBilingualOverlay") == "true")
        val modelId = InstrumentationRegistry.getArguments().getString("continuousBilingualModel", ModelCatalog.ORUKEET_MODEL_ID)
        require(modelId == ModelCatalog.ORUKEET_MODEL_ID || modelId == "nemotron-3-5-streaming-560ms-int8")
        checkConfiguredOverlay(directModelId = modelId)
    }

    @Test
    fun routesCzechAndEnglishThroughTheFloatingMicrophone() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Routed overlay dictation is opt-in", arguments.getString("routedOverlay") == "true")
        val czechId = arguments.getString("routedCzechModel", ModelCatalog.ORUKEET_MODEL_ID)
        val czechModel = requireNotNull(ModelCatalog.byId(czechId))
        require(czechModel.role == ModelRole.ASR && "cs" in czechModel.languages) { "Select a Czech speech model" }
        val englishId = arguments.getString("routedEnglishModel", "zipformer-en-streaming")
        val englishModel = requireNotNull(ModelCatalog.byId(englishId))
        require(englishModel.role == ModelRole.ASR && "en" in englishModel.languages) { "Select an English speech model" }
        require(arguments.getString("routedCzechShorterTail") != "true" || arguments.getString("routedCzechEndingAudit") == "true")
        if (arguments.getString("routedCzechEndingAudit") == "true") {
            require(!czechModel.streaming) { "The ending audit requires a batch Czech speech model" }
        }
        val corpusFallback = arguments.getString("routedCorpusFallback") == "true"
        require(!corpusFallback || arguments.getString("routedOverlayCorpus") == "true")
        val englishFinal = arguments.getString("routedEnglishFinal")
        require(englishFinal == null || englishFinal in setOf("baseline", "parakeet") &&
            arguments.getString("routedOverlayCorpus") == "true" && englishId == "zipformer-en-streaming")
        if (englishFinal == "parakeet") {
            val parakeet = requireNotNull(ModelCatalog.byId(ModelCatalog.PARAKEET_V2_MODEL_ID))
            check(ModelRepository(InstrumentationRegistry.getInstrumentation().targetContext).isInstalled(parakeet))
        }
        val unavailableDefault = arguments.getString("unavailableRoutedDefault") == "true"
        val defaultModelId = "moonshine-tiny-en-quantized"
        require(!unavailableDefault || defaultModelId !in setOf(czechId, englishId))
        val phraseProbe = arguments.getString("parakeetPhraseProbe")
        require(phraseProbe == null || phraseProbe in setOf("baseline", "candidate", "interrupt") &&
            arguments.getString("routedPcmReplay") == "true" && czechId == ModelCatalog.PARAKEET_V3_MODEL_ID)
        val fastPhraseInterrupt = arguments.getString("fastConformerPhraseInterrupt") == "true"
        require(!fastPhraseInterrupt || phraseProbe == null &&
            arguments.getString("routedPcmReplay") == "true" && czechId == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
        val enablePhrase = phraseProbe == "candidate" || phraseProbe == "interrupt"
        if (enablePhrase) check(VoiceAccessibilityService.parakeetPhraseProbeForTest.compareAndSet(false, true))
        if (englishFinal == "parakeet") DictationRecognition.parakeetEnglishFinalForTest = true
        try {
            checkConfiguredOverlay(routes = mapOf("cs" to czechId, "en" to englishId),
                fallbackModelId = ModelCatalog.ORUKEET_MODEL_ID.takeIf { corpusFallback },
                unavailableModelId = defaultModelId.takeIf { unavailableDefault })
        } finally {
            if (englishFinal == "parakeet") DictationRecognition.parakeetEnglishFinalForTest = false
            if (enablePhrase || fastPhraseInterrupt) VoiceAccessibilityService.batchPhraseEventForTest.set(null)
            if (enablePhrase) VoiceAccessibilityService.parakeetPhraseProbeForTest.set(false)
        }
    }

    @Test
    fun finalRouteReplacesThePreviewInTheEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("routeHandoffOverlay") == "true")
        val czechId = arguments.getString("handoffCzechModel", ModelCatalog.ORUKEET_MODEL_ID)
        require(czechId == ModelCatalog.ORUKEET_MODEL_ID || czechId == "nemotron-3-5-streaming-560ms-int8")
        checkConfiguredOverlay(
            routes = mapOf("cs" to czechId, "en" to "zipformer-en-streaming"),
            finalRouteChange = true,
        )
    }

    @Test
    fun finalEnglishRouteReplacesTheOrukeetPreviewInTheEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("reverseRouteHandoffOverlay") == "true")
        val czechModel = arguments.getString("routedCzechModel", ModelCatalog.ORUKEET_MODEL_ID)
        require(czechModel == ModelCatalog.ORUKEET_MODEL_ID || czechModel == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
        val livePreview = arguments.getString("handoffPreviewDisabled") != "true"
        require(livePreview || czechModel == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
        checkConfiguredOverlay(
            routes = mapOf("cs" to czechModel, "en" to "zipformer-en-streaming"),
            fallbackModelId = ModelCatalog.ORUKEET_MODEL_ID.takeIf {
                arguments.getString("handoffUnmatchedFallback") == "true"
            },
            reverseRouteChange = true,
            livePreview = livePreview,
        )
    }

    private data class CapturedEnding(val name: String, val language: String, val reference: String, val pcm: ShortArray)

    @Test
    fun comparesTheSameCapturedEndingsWithAndWithoutLivePreview() = runBlocking<Unit>(Dispatchers.Default) {
        val digest = InstrumentationRegistry.getArguments().getString("endingEditorCorpusSha256")
        assumeTrue("The captured editor corpus is opt-in", digest != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "short-full-routing")
        check(sha256(File(directory, "cases.tsv")) == digest)
        val names = setOf("cs-3881166977906690356.wav", "cs-17601571562489382698.wav", "cs-6672510053332439564.wav",
            "cs-12893857618241686520.wav", "sl-8780872039787251091.wav")
        val cases = loadCases(directory, listOf("cs", "en", "sk", "sl").associateWith { 6 }).filter { it.name in names }
        check(cases.size == names.size)
        val rate = AudioCapture.SAMPLE_RATE
        val quote = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val opening = quote + FloatArray(rate / 2) + quote + FloatArray(rate * 690 / 1_000)
        val openingWords = "$LOOPBACK_ENGLISH_REFERENCE $LOOPBACK_ENGLISH_REFERENCE"
        val gain = 10f.pow(-3f / 20f)
        val inputs = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            cases.map { case ->
                val playback = opening + FloatArray(case.samples.size) { case.samples[it] * gain }
                val samples = recordPublicFixture(context, playback)
                val pcm = ShortArray(samples.size) { (samples[it] * 32_768f).toInt().toShort() }
                check(pcm.indices.all { i -> samples[i] == pcm[i] / 32_768f })
                Log.i("SeliaSpeakQA", "ending_editor_capture fixture=${case.name} samples=${pcm.size}")
                CapturedEnding(case.name, case.language, "$openingWords ${case.reference.joinToString(" ")}", pcm)
            }
        }
        for (livePreview in listOf(false, true)) {
            checkConfiguredOverlay(
                routes = mapOf("cs" to ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID, "en" to "zipformer-en-streaming"),
                reverseRouteChange = true, livePreview = livePreview, capturedEndings = inputs,
            )
        }
    }

    @Test
    fun keepsBothLanguagesAcrossAParakeetPauseInTheEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("parakeetSplitOverlay") == "true")
        val fastConformerPreview = arguments.getString("requireFastConformerPausePreview") == "true"
        require(arguments.getString("orukeetPauseHandoff") != "true" || fastConformerPreview)
        val czech = if (fastConformerPreview) {
            ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID
        } else ModelCatalog.PARAKEET_V3_MODEL_ID
        checkConfiguredOverlay(routes = mapOf("cs" to czech, "en" to "zipformer-en-streaming"))
    }

    @Test
    fun keepsEnglishOnItsAssignedRouteInTheEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("englishRoutingEditor") == "true")
        val englishModel = arguments.getString("englishEditorModel", "zipformer-en-streaming")
        val model = requireNotNull(ModelCatalog.byId(englishModel))
        require(model.role == ModelRole.ASR && "en" in model.languages) { "Select an English speech model" }
        val routes = mapOf("cs" to ModelCatalog.ORUKEET_MODEL_ID, "en" to englishModel)
        val extraRoutes = if (arguments.getString("englishTailAudit") == "configured") {
            mapOf("cy" to "whisper-base-int8", "nn" to "whisper-base-int8")
        } else emptyMap()
        checkConfiguredOverlay(routes = routes + extraRoutes)
    }

    @Test
    fun transcribesLongCzechDictationWithOnlyABatchRoute() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("batchRoutePreparation") == "true")
        val unavailable = arguments.getString("unavailableStreamingRoute") == "true"
        val batchRoutes = mapOf("cs" to ModelCatalog.ORUKEET_MODEL_ID)
        checkConfiguredOverlay(routes = if (unavailable) batchRoutes + ("en" to "zipformer-en-streaming") else batchRoutes,
            unavailableModelId = "zipformer-en-streaming".takeIf { unavailable }, livePreview = false)
    }

    @Test
    fun verifiesTheOnlyBatchRouteDuringShortDictation() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("shortBatchRoute") == "true")
        checkConfiguredOverlay(routes = mapOf("cs" to ModelCatalog.ORUKEET_MODEL_ID), livePreview = false)
    }

    @Test
    fun rechecksTheShortBatchRouteAtStopWhenAnotherRouteStreams() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("shortMixedBatch") == "true")
        checkConfiguredOverlay(routes = mapOf("cs" to "nemotron-3-5-streaming-560ms-int8", "en" to "parakeet-tdt-v3-int8"))
    }

    @Test
    fun previewsQuietSpeechBeforeStopInARoutedEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("quietRoutedOverlay") == "true")
        val expectPreview = args.getString("quietRoutedBaseline") != "true"
        val gapNoise = args.getString("quietRoutedGapNoise") == "true"
        val mixed = gapNoise || args.getString("quietRoutedMixed") == "true"
        val noise = args.getString("quietRoutedNoise") == "true"
        val microphoneDb = args.getString("quietRoutedMicDb")?.toInt()
        val language = args.getString("quietRoutedLanguage", "en")
        require(language == "en" || language == "cs" && !gapNoise && !noise && expectPreview)
        require(!(mixed && noise))
        require(microphoneDb == null || microphoneDb in -60..-1 && !mixed && !noise && expectPreview)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val rate = AudioCapture.SAMPLE_RATE
        val czech = language == "cs"
        val fixture = pinnedFixture(context, "parakeet-$language.wav", if (czech) PARAKEET_CZECH_SHA256 else PARAKEET_ENGLISH_SHA256)
        val quiet = FloatArray(fixture.size) { fixture[it] * 0.02f }
        val seed = kotlin.random.Random(42)
        val noiseGap = if (gapNoise) rate else 0
        val quietAudio = if (noise) {
            FloatArray(6 * rate) { (seed.nextFloat() - 0.5f) * 0.002f }
        } else if (gapNoise) {
            FloatArray(rate / 2) + quiet + FloatArray(noiseGap) +
                FloatArray(4 * rate) { (seed.nextFloat() - 0.5f) * 0.002f }
        } else FloatArray(rate / 2) + quiet + FloatArray(if (mixed) 4 * rate else rate)
        check(runCatching { SpeechGate().trim(quietAudio, rate) }.exceptionOrNull() is IllegalArgumentException) {
            "The quiet fixture reached the ordinary speech gate"
        }
        val audio = if (mixed || noise) quietAudio + fixture + FloatArray(rate) else quietAudio
        val ordinaryStarted = java.util.concurrent.atomic.AtomicBoolean()
        val pcm = publicFixturePcm16(audio)
        val noiseStart = rate + quiet.size + noiseGap
        val noisePreserved = CompletableDeferred<Boolean>()
        val observeNoise: (RecognitionChoice, CapturedSpeech) -> Unit = { _, speech ->
            if (gapNoise) {
                val unchanged = (noiseStart until noiseStart + 4 * rate).all { index ->
                    speech.samples[index] == pcm[index].toFloat() / 32_768f
                }
                noisePreserved.complete(unchanged)
            } else {
                val amplified = (rate until rate + quiet.size).count { index ->
                    speech.samples[index] != pcm[index].toFloat() / 32_768f
                }
                Log.i("SeliaSpeakQA", "quiet_route stage=gain samples=$amplified first=${speech.bounds.audio.first}")
            }
        }
        val playbackDone = CompletableDeferred<Unit>()
        var offset = 0
        val replay: (ShortArray) -> Unit = { chunk ->
            val count = minOf(chunk.size, pcm.size - offset)
            pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
            chunk.fill(0, fromIndex = count)
            offset += count
            if ((mixed || noise) && offset > quietAudio.size) ordinaryStarted.set(true)
            if (offset == pcm.size) playbackDone.complete(Unit)
        }
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val editor = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val (original, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = prefs.getString(SpeakSettings.CONFIGURATION_KEY, null)
            SpeakSettings.save(context, SpeakSettings.load(context).copy(
                activeModelId = "moonshine-tiny-en-quantized", enabled = true, language = "en",
                livePreview = true, routingEnabled = true, semanticEnabled = false,
                detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID,
                routes = if (czech) mapOf("cs" to ModelCatalog.ORUKEET_MODEL_ID)
                    else mapOf("cs" to ModelCatalog.ORUKEET_MODEL_ID, "en" to "zipformer-en-streaming"),
                routingAutomaticFallback = false, routingFallbackOnLanguageChange = false,
            ))
            stored to checkNotNull(prefs.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        var enabledQuietProbe = false
        var noiseObserverInstalled = false
        fun restored(node: AccessibilityNodeInfo) = node.text.toString() == "Before After" &&
            node.textSelectionStart == 7 && node.textSelectionEnd == 7
        fun inserted(node: AccessibilityNodeInfo): String {
            val text = node.text.toString()
            val caret = node.textSelectionEnd
            if (caret !in 8..text.length || node.textSelectionStart != caret ||
                !text.startsWith("Before ") || text.substring(caret) != " After") return ""
            return text.substring(7, caret).wordsOnly()
        }
        fun hasPreview(node: AccessibilityNodeInfo): Boolean {
            val words = inserted(node)
            return if (czech) "kácení" in words || "na úterý" in words || "rozhodnutí soudu" in words
            else "country" in words
        }
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(editor)
            Log.i("SeliaSpeakQA", "routed_overlay stage=waiting_for_service")
            automation.awaitControl(start, 120_000L)
            val field = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
            check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Before After")
            }))
            automation.awaitControl(start, editorMatches = { it.text.toString() == "Before After" })
            val populated = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
            check(populated.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 7)
            }))
            val button = automation.awaitControl(start, editorMatches = ::restored)
            if (expectPreview) {
                check(VoiceAccessibilityService.quietRoutePreviewForTest.compareAndSet(false, true))
                enabledQuietProbe = true
            }
            if (gapNoise || czech && mixed) {
                check(DictationRecognition.observeBatchAudioForTest == null)
                DictationRecognition.observeBatchAudioForTest = observeNoise
                noiseObserverInstalled = true
            }
            if (microphoneDb == null) {
                check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, replay))
            }
            val logSince = System.currentTimeMillis()
            val started = SystemClock.elapsedRealtime()
            button.click()
            automation.awaitControl(stop)
            if (microphoneDb != null) {
                val gain = 10f.pow(microphoneDb / 20f) * if (czech) CZECH_LOOPBACK_GAIN else 1f
                withTimeout(fixture.size * 1_000L / rate + 4_000L) {
                    playPublicFixture(FloatArray(fixture.size) { fixture[it] * gain })
                }
            }
            if (noise) {
                automation.awaitRoutingLog(logSince, "quiet preview rejected by VAD")
                automation.awaitControl(stop, editorMatches = ::restored)
                check(!ordinaryStarted.get()) { "The test did not verify the editor during noise" }
            }
            if (expectPreview) {
                automation.awaitControl(stop, editorMatches = ::hasPreview)
                if (microphoneDb != null || czech) {
                    automation.awaitRoutingLog(logSince, "quiet preview route language=$language")
                }
                check(ordinaryStarted.get() == noise) { "The editor preview did not match the audio phase" }
                Log.i("SeliaSpeakQA", "quiet_route stage=preview mixed=$mixed noise=$noise elapsed_ms=${SystemClock.elapsedRealtime() - started}")
            }
            if (microphoneDb == null) {
                withTimeout(audio.size * 1_000L / rate + 4_000L) { playbackDone.await() }
            }
            val stopButton = automation.awaitControl(stop, editorMatches = if (expectPreview) ::hasPreview else ::restored)
            val stopped = SystemClock.elapsedRealtime()
            stopButton.click()
            val undoButton = automation.awaitControl(undo, editorMatches = { inserted(it).isNotBlank() })
            if (czech) automation.awaitRoutingLog(logSince, "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=cs")
            val words = inserted(checkNotNull(automation.windows.focusedTestEditor(context.packageName)))
            val sentence = if (czech) CZECH_REFERENCE.wordsOnly() else LOOPBACK_ENGLISH_REFERENCE
            val reference = if (mixed) "$sentence $sentence" else sentence
            val edits = wordEdits(reference, words)
            Log.i("SeliaSpeakQA", "quiet_route stage=commit mixed=$mixed noise=$noise edits=$edits stop_ms=${SystemClock.elapsedRealtime() - stopped}")
            undoButton.click()
            automation.awaitControl(start, without = undo, editorMatches = ::restored)
            check(edits <= if (mixed) 4 else 2) { "Unexpected final quiet transcript error count $edits" }
            if (gapNoise) {
                val preserved = withTimeout(1_000L) { noisePreserved.await() }
                Log.i("SeliaSpeakQA", "quiet_route stage=gap noise_preserved=$preserved")
                check(preserved) { "The decoder amplified unrelated noise between the two sentences" }
            }
        } finally {
            VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replay, null)
            if (enabledQuietProbe) VoiceAccessibilityService.quietRoutePreviewForTest.set(false)
            if (noiseObserverInstalled) DictationRecognition.observeBatchAudioForTest = null
            context.startActivity(Intent(editor).putExtra(OverlayPowerEditorActivity.CLOSE, true))
            info.flags = flags
            automation.serviceInfo = info
            synchronized(ModelRepository.mutationLock) {
                if (prefs.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                    check(prefs.edit().putString(SpeakSettings.CONFIGURATION_KEY, original).commit())
                }
            }
        }
    }

    @Test
    fun cancelReleasesThePreparedBatchRouteAndRestartsDictation() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("batchRouteCancel") == "true")
        val model = arguments.getString("routedCzechModel", ModelCatalog.ORUKEET_MODEL_ID)
        require(model == ModelCatalog.ORUKEET_MODEL_ID || model == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
        checkConfiguredOverlay(routes = mapOf("cs" to model), livePreview = false)
    }

    @Test
    fun aBusyDetectorLeavesTheRecordingRunningUntilStop() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("busyRoutedDetector") == "true")
        checkConfiguredOverlay(routes = mapOf("en" to "zipformer-en-streaming"), busyPreviewDetector = true)
    }

    @Test
    fun explainsAnUnmatchedRouteAndKeepsTheEditorReady() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Unmatched overlay dictation is opt-in", arguments.getString("unmatchedOverlay") == "true")
        val recovery = arguments.getString("unmatchedOverlayRecovery")
        require(recovery == null || recovery in setOf("baseline", "candidate"))
        checkConfiguredOverlay(routes = mapOf("en" to "zipformer-en-streaming"))
    }

    @Test
    fun namesTheUnavailableFallbackAndKeepsTheAssignedRouteReady() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("missingFallbackOverlay") == "true")
        val fallback = ModelCatalog.ORUKEET_MODEL_ID
        checkConfiguredOverlay(routes = mapOf("en" to "zipformer-en-streaming"), fallbackModelId = fallback,
            unavailableModelId = fallback, implicitFallback = arguments.getString("missingImplicitFallback") == "true")
    }

    @Test
    fun reportsTheMissingEndingModelAndKeepsTheEditorReady() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("missingEndingOverlay") == "true")
        val microphone = arguments.getString("missingEndingMicrophone") == "true"
        val amplifiedPcm = arguments.getString("missingEndingAmplifiedPcm") == "true"
        val shortEnding = arguments.getString("missingEndingAfterPause") == "true"
        val openingReuse = arguments.getString("missingEndingOpeningReuse")
        val preservePreview = arguments.getString("missingEndingPreview") == "true"
        require(openingReuse == null || openingReuse in setOf("baseline", "candidate") && !shortEnding)
        require(listOf(microphone, amplifiedPcm, shortEnding).count { it } <= 1)
        require(!preservePreview || !microphone && !amplifiedPcm && !shortEnding && openingReuse == null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cloud = CloudSettings(context)
        check(CloudTask.entries.none { cloud.active(it) != null }) { "Turn off cloud dictation for the local routing test" }
        val missing = requireNotNull(ModelCatalog.byId("omnilingual-300m-int8"))
        check(!ModelRepository(context).isInstalled(missing)) { "Leave the Czech Omnilingual model uninstalled" }
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = SpeakSettings.CONFIGURATION_KEY
        val original = prefs.getString(key, null)
        var applied: String? = null
        try {
            synchronized(ModelRepository.mutationLock) {
                check(prefs.getString(key, null) == original)
                val fallback = ModelCatalog.ORUKEET_MODEL_ID
                val routes = if (openingReuse == null) mapOf("cs" to fallback) else mapOf("cs" to fallback, "de" to fallback)
                val config = SpeakSettings.load(context).copy(activeModelId = fallback, language = null, enabled = true,
                    livePreview = preservePreview, semanticEnabled = false, routingEnabled = true,
                    detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = routes,
                    routingAutomaticFallback = true, routingFallbackModelId = fallback, routingFallbackOnLanguageChange = false)
                SpeakSettings.save(context, config)
                val valid = checkNotNull(prefs.getString(key, null))
                applied = valid
                // Recreate a saved assignment whose files are now absent, without touching model files.
                val stored = JSONObject(valid).apply { getJSONObject("routes").put("cs", missing.id) }.toString()
                check(prefs.edit().putString(key, stored).commit())
                applied = stored
                check(SpeakSettings.load(context) == config.copy(routes = routes + ("cs" to missing.id)))
            }
            exerciseMissingEndingModel(context, missing, microphone, amplifiedPcm, shortEnding, openingReuse, preservePreview)
        } finally {
            synchronized(ModelRepository.mutationLock) {
                if (applied != null && prefs.getString(key, null) == applied) {
                    check(prefs.edit().putString(key, original).commit())
                }
            }
        }
    }

    @Suppress("DEPRECATION") // The Huawei reports toast text through pooled accessibility events.
    private suspend fun exerciseMissingEndingModel(
        context: Context, missing: ModelSpec, microphone: Boolean, amplifiedPcm: Boolean, shortEnding: Boolean,
        openingReuse: String?, preservePreview: Boolean,
    ) {
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val czech = if (shortEnding) {
            pinnedFixture(context, "short-czech-endings/cs-18396573793589802425.wav",
                "0f6d8f3eff7fe7a10fc90556d507e879533d5b37456d0213988f66da315e39b6")
                .copyOf(3 * AudioCapture.SAMPLE_RATE)
        } else pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
            if (microphone || amplifiedPcm) {
                for (index in indices) this[index] = (this[index] * CZECH_LOOPBACK_GAIN).coerceIn(-1f, 1f)
            }
        }
        val gap = FloatArray(AudioCapture.SAMPLE_RATE / 2)
        val automation = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        val suffix = if (preservePreview) "EditorSuffixMarker" else "After"
        val original = "Before $suffix"
        val caret = original.indexOf(suffix)
        val editor = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fun restored(field: AccessibilityNodeInfo) = field.text.toString() == original &&
            field.textSelectionStart == caret && field.textSelectionEnd == caret
        suspend fun record(
            samples: FloatArray, editorMatches: (AccessibilityNodeInfo) -> Boolean = ::restored,
        ): AccessibilityNodeInfo {
            val ready = automation.awaitControl(start, without = undo, editorMatches = ::restored)
            val timeout = samples.size * 1_000L / AudioCapture.SAMPLE_RATE + 5_000
            if (microphone) {
                check(VoiceAccessibilityService.nextReplayPcm16ForTest.get() == null)
                automation.tap(ready)
                automation.awaitControl(stop, editorMatches = ::restored)
                withTimeout(timeout) { playPublicFixture(samples) }
                return automation.awaitControl(stop, editorMatches = editorMatches)
            }
            val pcm = publicFixturePcm16(samples)
            var offset = 0
            val finished = CompletableDeferred<Unit>()
            val supply: (ShortArray) -> Unit = { chunk ->
                val count = minOf(chunk.size, pcm.size - offset)
                pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                chunk.fill(0, fromIndex = count)
                offset += count
                if (offset == pcm.size) finished.complete(Unit)
            }
            check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, supply))
            try {
                automation.tap(ready)
                withTimeout(timeout) { finished.await() }
                return automation.awaitControl(stop, editorMatches = editorMatches)
            } finally {
                VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(supply, null)
            }
        }
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(editor)
            Log.i("SeliaSpeakQA", "routed_overlay stage=waiting_for_service")
            automation.awaitControl(start, 120_000L)
            fun field() = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
            check(field().performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, original)
            }))
            automation.awaitControl(start, editorMatches = { it.text.toString() == original })
            check(field().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
            }))
            val mixed = english + gap + english + gap + english + gap + czech
            val language = Locale.forLanguageTag("cs").getDisplayLanguage(context.resources.configuration.locales[0])
            val message = context.getString(R.string.dictation_route_model_missing, missing.name, language)
            val openingCalls = AtomicInteger()
            val observed = CompletableDeferred<Unit>()
            if (openingReuse != null) {
                check(VoxLinguaDetector.observeScoresForTest == null)
                VoxLinguaDetector.observeScoresForTest = { _, _, samples ->
                    if (samples == ROUTING_FINAL_SAMPLES) {
                        openingCalls.incrementAndGet()
                        observed.complete(Unit)
                    }
                }
            }
            val since = try {
                val samples = if (amplifiedPcm || shortEnding) mixed + gap else mixed
                val mixedStop = if (preservePreview) record(samples) { editor ->
                    editor.text.toString().wordsOnly().startsWith("before $LOOPBACK_ENGLISH_REFERENCE")
                } else record(samples)
                if (preservePreview) Log.i("SeliaSpeakQA", "missing_ending_preview stage=visible")
                if (openingReuse != null) {
                    withTimeout(5_000) { observed.await() }
                    check(openingCalls.get() == 1) { "Expected one opening check before Stop" }
                }
                val since = System.currentTimeMillis()
                val stopStart = SystemClock.elapsedRealtime()
                automation.executeAndWaitForEvent({ automation.tap(mixedStop) }, { event ->
                    event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                        event.packageName?.toString() == context.packageName && event.text.any { it.toString() == message }
                }, 30_000).recycle()
                if (openingReuse != null) {
                    Log.i("SeliaSpeakQA", "missing_ending_opening mode=$openingReuse calls=${openingCalls.get()} " +
                        "stop_to_toast_ms=${SystemClock.elapsedRealtime() - stopStart}")
                    check(openingCalls.get() == if (openingReuse == "baseline") 2 else 1) { "Unexpected number of opening checks" }
                }
                since
            } finally {
                if (openingReuse != null) VoxLinguaDetector.observeScoresForTest = null
            }
            val czechRetry = "unmatched route retry language=cs opening=en"
            val expectedWindow = when {
                shortEnding -> "after_pause"
                amplifiedPcm -> "window_s=8"
                else -> "window_s=4"
            }
            automation.awaitRoutingLog(since, "$czechRetry $expectedWindow",
                alternative = "$czechRetry window_s=8".takeIf { microphone })
            if (preservePreview) {
                val dialog = automation.awaitOverlayDialog(context.getString(R.string.copy_result_title), 8_000)
                val text = dialog.findAccessibilityNodeInfosByViewId("android:id/message").single().text.toString()
                val explanation = context.getString(R.string.copy_partial_result_message) + "\n\n"
                val offered = text.removePrefix(explanation)
                check(text.startsWith(explanation) && offered.wordsOnly().startsWith(LOOPBACK_ENGLISH_REFERENCE)) {
                    "The dialog did not offer the partial preview"
                }
                check(suffix !in offered) { "The dialog included existing editor text" }
                automation.tap(dialog.findAccessibilityNodeInfosByViewId("android:id/button2").single())
                automation.awaitControl(start, without = undo, editorMatches = ::restored)
                Log.i("SeliaSpeakQA", "missing_ending_preview stage=partial_offered editor_restored=true")
            }
            val englishStop = if (preservePreview) record(english) { true } else record(english)
            val controlSince = System.currentTimeMillis()
            automation.tap(englishStop)
            val inserted = "before $LOOPBACK_ENGLISH_REFERENCE $suffix".wordsOnly()
            val undoAction = automation.awaitControl(undo, 30_000L, editorMatches = {
                it.text.toString().wordsOnly() == inserted && it.textSelectionStart == it.textSelectionEnd &&
                    it.textSelectionEnd == it.text.toString().lastIndexOf(" $suffix")
            })
            automation.awaitRoutingLog(controlSince, "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=null")
            automation.tap(undoAction)
            automation.awaitControl(start, without = undo, editorMatches = ::restored)
        } finally {
            context.startActivity(Intent(editor).putExtra(OverlayPowerEditorActivity.CLOSE, true))
            info.flags = flags
            automation.serviceInfo = info
        }
    }

    @Test
    fun recoversAnUnmatchedRouteWithTheSeparateFallback() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Overlay fallback is opt-in", arguments.getString("unmatchedOverlayFallback") == "true")
        val soleModel = arguments.getString("soleOrukeetFallback")
        require(soleModel == null || soleModel in setOf("baseline", "candidate"))
        val competing = arguments.getString("fallbackCompetingRoute") == "true"
        val batchRoute = arguments.getString("fallbackAfterBatchRoute") == "true"
        require(!(competing || soleModel != null) || !batchRoute)
        require(!competing || soleModel == null)
        val english = when {
            batchRoute -> "parakeet-tdt-v2-int8"
            soleModel != null -> ModelCatalog.ORUKEET_MODEL_ID
            else -> "zipformer-en-streaming"
        }
        val routes = mapOf("en" to english)
        checkConfiguredOverlay(
            routes = if (competing) routes + ("sk" to "whisper-base-int8") else routes,
            fallbackModelId = ModelCatalog.ORUKEET_MODEL_ID,
        )
    }

    @Test
    fun cleansCzechRecognitionErrorsAfterStop() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Contextual cleanup through the overlay is opt-in", arguments.getString("contextualOverlay") == "true")
        val measure = arguments.getString("contextualOverlayPhases") == "true"
        val deferVerification = arguments.getString("contextualOverlayDeferVerification") == "true"
        if (measure) {
            check(VoiceAccessibilityService.measureNextFinalCleanupForTest.compareAndSet(false, true))
            check(VoiceAccessibilityService.measureNextLiveCleanupForTest.compareAndSet(false, true))
        }
        if (deferVerification) VoiceAccessibilityService.deferCleanupVerificationForTest.set(true)
        try {
            checkConfiguredOverlay()
        } finally {
            if (measure) {
                VoiceAccessibilityService.measureNextFinalCleanupForTest.set(false)
                VoiceAccessibilityService.measureNextLiveCleanupForTest.set(false)
            }
            if (deferVerification) VoiceAccessibilityService.deferCleanupVerificationForTest.set(false)
        }
    }

    @Test
    fun restoresOriginalTranscriptAfterCleanupAndKeepsUndo() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Raw transcript recovery through the overlay is opt-in", arguments.getString("rawRecoveryOverlay") == "true")
        checkConfiguredOverlay(recoverRaw = true)
    }

    @Test
    fun offersOriginalCopyWhenOnlyTheCleanedTextFits() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("rawRecoveryOversize") == "true")
        checkTranscriptAlternative(shortened = false)
    }

    @Test
    fun keepsFullTranscriptUntilTheUserChoosesTheShorterEdit() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("shortenedCleanupOverlay") == "true")
        checkTranscriptAlternative(shortened = true)
    }

    @Test
    fun offersLastSentenceCorrectionOnlyWithTheConfiguredCue() = runBlocking<Unit>(Dispatchers.Default) {
        val mode = InstrumentationRegistry.getArguments().getString("correctionCueOverlay")
        assumeTrue(mode in setOf("enabled", "disabled", "withCleanup"))
        checkTranscriptAlternative(shortened = false, correctionCue = mode != "disabled", cueWithCleanup = mode == "withCleanup")
    }

    @Test
    fun offersACzechCorrectionThenSwitchesToEnglishInTheSameEditor() = runBlocking<Unit>(Dispatchers.Default) {
        val args = InstrumentationRegistry.getArguments()
        val czechSha = args.getString("routedCorrectionCzechSha256")
        assumeTrue("Routed Czech cue is opt-in", czechSha != null)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val czech = pinnedFixture(context, "correction-cs.wav", checkNotNull(czechSha))
        val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
        val captured = if (args.getString("routedCorrectionOnsetAudit") == "true") {
            check(DictationRecognition.observeBatchAudioForTest == null)
            CompletableDeferred<CapturedSpeech>()
        } else null
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val routes = mapOf("cs" to ModelCatalog.ORUKEET_MODEL_ID, "en" to "zipformer-en-streaming")
        val (originalConfig, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = prefs.getString(SpeakSettings.CONFIGURATION_KEY, null)
            SpeakSettings.save(context, SpeakSettings.load(context).copy(
                activeModelId = ModelCatalog.ORUKEET_MODEL_ID, language = null, enabled = true, livePreview = true,
                routingEnabled = true, detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = routes,
                routingAutomaticFallback = false, routingFallbackOnLanguageChange = false, routingFallbackModelId = null,
                semanticEnabled = false, correctionCue = "Oprava diktátu",
            ))
            stored to checkNotNull(prefs.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        val useCorrection = context.getString(R.string.use_shortened_edit)
        val czechWords = "faktura je zaplacená schůzka bude v úterý oprava diktátu schůzka bude ve čtvrtek"
        val original = "Before selected After"
        val intent = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(OverlayPowerEditorActivity.MAX_TEXT_LENGTH, 200)
        fun restored(field: AccessibilityNodeInfo) = field.text.toString() == original &&
            field.textSelectionStart == 7 && field.textSelectionEnd == 15
        fun matches(field: AccessibilityNodeInfo, expected: String): Boolean {
            val text = field.text.toString()
            val end = text.lastIndexOf(" After")
            return text.wordsOnly() == "before $expected after" && end >= 0 &&
                field.textSelectionStart == end && field.textSelectionEnd == end
        }
        suspend fun record(samples: FloatArray): Pair<Long, Long> {
            val button = automation.awaitControl(start, editorMatches = ::restored)
            val logSince = System.currentTimeMillis()
            automation.tap(button)
            automation.awaitControl(stop)
            withTimeout(samples.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000L) { playPublicFixture(samples) }
            val stopControl = automation.awaitControl(stop)
            val stopped = SystemClock.elapsedRealtime()
            automation.tap(stopControl)
            return stopped to logSince
        }
        try {
            if (captured != null) {
                DictationRecognition.observeBatchAudioForTest = { choice, speech ->
                    if (choice.model.id == ModelCatalog.ORUKEET_MODEL_ID && choice.language == "cs") captured.complete(speech)
                }
            }
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(intent)
            Log.i("SeliaSpeakQA", "routed_correction_cue stage=waiting_for_service")
            automation.awaitControl(start, 120_000L)
            check(checkNotNull(automation.windows.focusedTestEditor(context.packageName)).performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, original)
                }))
            automation.awaitControl(start, editorMatches = { it.text.toString() == original })
            check(checkNotNull(automation.windows.focusedTestEditor(context.packageName)).performAction(
                AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 15)
                }))
            val (czechStop, czechLog) = record(czech)
            automation.awaitControl(undo)
            automation.awaitRoutingLog(czechLog, "final model=${routes.getValue("cs")} language=cs")
            val raw = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
            val czechMatches = matches(raw, czechWords)
            check(captured == null || captured.isCompleted) { "No Czech batch audio was observed" }
            if (!czechMatches && captured != null) auditCzechCueOnset(context, captured.await(), czech, czechWords)
            check(czechMatches) { "Unexpected Czech fixture words or caret" }
            val rawText = raw.text.toString()
            val oldSentenceStart = rawText.indexOf("Schůzka bude v úterý", ignoreCase = true)
            val restatementStart = rawText.indexOf("Schůzka bude ve čtvrtek", ignoreCase = true)
            check(oldSentenceStart > 7 && restatementStart > oldSentenceStart)
            val correctedText = rawText.removeRange(oldSentenceStart, restatementStart)
            val correction = automation.awaitControl(useCorrection, 5_000L)
            val czechMs = SystemClock.elapsedRealtime() - czechStop
            automation.tap(correction)
            automation.tap(automation.awaitControl(undo, editorMatches = {
                it.text.toString() == correctedText && matches(it, "faktura je zaplacená schůzka bude ve čtvrtek")
            }))
            automation.awaitControl(start, without = undo, editorMatches = ::restored)
            Log.i("SeliaSpeakQA", "routed_correction_cue stage=cs stop_ms=$czechMs undo_restored=true")

            val (englishStop, englishLog) = record(english)
            val englishUndo = automation.awaitControl(undo, without = useCorrection,
                editorMatches = { matches(it, LOOPBACK_ENGLISH_REFERENCE) })
            val englishMs = SystemClock.elapsedRealtime() - englishStop
            automation.awaitRoutingLog(englishLog, "final model=${routes.getValue("en")} language=en")
            automation.tap(englishUndo)
            automation.awaitControl(start, without = undo, editorMatches = ::restored)
            Log.i("SeliaSpeakQA", "routed_correction_cue stage=en stop_ms=$englishMs undo_restored=true")
            check(prefs.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings)
            if (captured != null) auditCzechCueOnset(context, captured.await(), czech, czechWords)
        } finally {
            if (captured != null) DictationRecognition.observeBatchAudioForTest = null
            context.startActivity(Intent(intent).putExtra(OverlayPowerEditorActivity.CLOSE, true))
            info.flags = flags
            automation.serviceInfo = info
            synchronized(ModelRepository.mutationLock) {
                if (prefs.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                    check(prefs.edit().putString(SpeakSettings.CONFIGURATION_KEY, originalConfig).commit())
                }
            }
        }
    }

    private suspend fun auditCzechCueOnset(context: Context, speech: CapturedSpeech, fixture: FloatArray, reference: String) {
        val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val digital = publicFixturePcm16(fixture).normalizedPcm16()
        val digitalBounds = SpeechGate().speechRange(digital, AudioCapture.SAMPLE_RATE)
        val recognition = DictationRecognition(context)
        DictationModelFiles(ModelRepository(context)::acquireVerified).use { models ->
            for ((source, input) in listOf(
                "mic_trimmed" to speech,
                "mic_full" to speech.copy(bounds = speech.bounds.copy(audio = speech.samples.indices)),
                "digital_trimmed" to CapturedSpeech(digital, digitalBounds),
                "digital_keep_onset" to CapturedSpeech(digital, digitalBounds.copy(audio = 0..digitalBounds.audio.last)),
                "digital_full" to CapturedSpeech(digital, digitalBounds.copy(audio = digital.indices)),
            )) {
                // Replay the specified range without the final decoder's opening adjustment.
                val control = input.copy(bounds = input.bounds.copy(ordinaryOnset = false))
                val result = checkNotNull(recognition.recognizeBatch(RecognitionChoice(model, "cs"), models::verify) {
                    control
                }.result).text.wordsOnly()
                Log.i("SeliaSpeakQA", "routed_correction_onset input=$source " +
                    "first_word=${result.substringBefore(' ') == reference.substringBefore(' ')} " +
                    "edits=${wordEdits(reference, result)} audio_start=${input.bounds.audio.first} " +
                    "audio_end=${input.bounds.audio.last + 1} samples=${input.samples.size}")
            }
        }
    }

    private suspend fun checkTranscriptAlternative(
        shortened: Boolean, correctionCue: Boolean? = null, cueWithCleanup: Boolean = false,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val fixture = if (correctionCue != null) pinnedFixture(context, "correction-en.wav",
            "924a88f531f640d1645557430e82d5517d88386d11e95ec6e6c4517f93e52eca")
        else pinnedFixture(context, "raw-english-restart.wav",
            "c628b25a5ddf337480328f513d91b06a669382a2e09e91950bd7b8d243a6abab")
        val acoustic = correctionCue != null && InstrumentationRegistry.getArguments().getString("correctionCueMicrophone") == "true"
        val pcm = publicFixturePcm16(fixture + FloatArray(AudioCapture.SAMPLE_RATE))
        val complete = CompletableDeferred<Unit>()
        var offset = 0
        val replay: (ShortArray) -> Unit = { chunk ->
            val count = minOf(chunk.size, pcm.size - offset)
            pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
            chunk.fill(0, fromIndex = count)
            offset += count
            if (offset == pcm.size) complete.complete(Unit)
        }
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val (originalConfig, testSettings) = synchronized(ModelRepository.mutationLock) {
            val stored = prefs.getString(SpeakSettings.CONFIGURATION_KEY, null)
            SpeakSettings.save(context, SpeakSettings.load(context).copy(
                activeModelId = ModelCatalog.ORUKEET_MODEL_ID, language = null, enabled = true, livePreview = true,
                routingEnabled = false, semanticEnabled = correctionCue == null || cueWithCleanup,
                semanticModelId = ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID,
                correctionCue = "Dictation correction".takeIf { correctionCue == true },
            ))
            stored to checkNotNull(prefs.getString(SpeakSettings.CONFIGURATION_KEY, null))
        }
        val start = context.getString(R.string.dictation_start)
        val stop = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        val copyOriginal = context.getString(R.string.copy_original_transcript)
        val original = "Before selected After"
        val editorLimit = if (shortened || correctionCue != null) 200 else 40
        val intent = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(OverlayPowerEditorActivity.MAX_TEXT_LENGTH, editorLimit)
        fun restored(field: AccessibilityNodeInfo) = field.text.toString() == original &&
            field.textSelectionStart == 7 && field.textSelectionEnd == 15
        try {
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(intent)
            try {
                Log.i("SeliaSpeakQA", "oversize_original stage=waiting_for_service")
                automation.awaitControl(start, 120_000L)
                val field = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                check(field.maxTextLength == editorLimit)
                check(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, original)
                }))
                automation.awaitControl(start, editorMatches = { it.text.toString() == original })
                check(checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    .performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 15)
                    }))
                val ready = automation.awaitControl(start, editorMatches = ::restored)
                if (!acoustic) check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, replay))
                automation.tap(ready)
                automation.awaitControl(stop)
                withTimeout(pcm.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000L) {
                    if (acoustic) playPublicFixture(fixture) else complete.await()
                }
                if (shortened) {
                    check(VoiceAccessibilityService.shortenedFinalCleanupForTest.compareAndSet(null, "cancel the appointment"))
                }
                val stopControl = automation.awaitControl(stop)
                val stoppedAt = SystemClock.elapsedRealtime()
                automation.tap(stopControl)
                if (correctionCue != null) {
                    val useCorrection = context.getString(R.string.use_shortened_edit)
                    val originalWords = "before the invoice is paid the review starts at five dictation correction the review starts at six after"
                    val committed = automation.awaitControl(if (correctionCue) useCorrection else undo,
                        without = useCorrection.takeUnless { correctionCue }, editorMatches = {
                            it.text.toString().wordsOnly() == originalWords && it.textSelectionStart == it.textSelectionEnd
                        })
                    val stopMs = SystemClock.elapsedRealtime() - stoppedAt
                    val undoAction = if (correctionCue) {
                        automation.tap(committed)
                        automation.awaitControl(undo, editorMatches = {
                            it.text.toString().wordsOnly() == "before the invoice is paid the review starts at six after" &&
                                it.textSelectionStart == it.textSelectionEnd
                        })
                    } else committed
                    automation.tap(undoAction)
                    automation.awaitControl(start, without = undo, editorMatches = ::restored)
                    Log.i("SeliaSpeakQA", "correction_cue enabled=$correctionCue cleanup=$cueWithCleanup " +
                        "acoustic=$acoustic stop_ms=$stopMs undo_restored=true")
                    return
                }
                val expected = "before cancel the appointment after"
                if (shortened) {
                    val action = automation.awaitControl(context.getString(R.string.use_shortened_edit), 60_000L,
                        editorMatches = {
                            it.text.toString().wordsOnly() in setOf("before write exactly the words cancel the appointment after",
                                "before wr exactly the words cancel the appointment after") &&
                                it.textSelectionStart == it.textSelectionEnd
                        })
                    automation.tap(action)
                    val undoAction = automation.awaitControl(undo, editorMatches = { it.text.toString().wordsOnly() == expected })
                    automation.tap(undoAction)
                    automation.awaitControl(start, without = undo, editorMatches = ::restored)
                    Log.i("SeliaSpeakQA", "shortened_cleanup original_inserted=true edit_applied_on_tap=true undo_restored=true")
                    return
                }
                val undoAction = automation.awaitControl(undo, 60_000L, editorMatches = { it.text.toString().wordsOnly() == expected })
                Log.i("SeliaSpeakQA", "oversize_original stage=cleaned_committed editor_limit=$editorLimit")
                val offer = automation.awaitControl(copyOriginal, 5_000L, editorMatches = { it.text.toString().wordsOnly() == expected })
                val cleaned = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                val cleanedText = cleaned.text.toString()
                val caret = cleaned.textSelectionEnd
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                // Check the physical clipboard only if it is empty. Preserve any pre-existing clip.
                val checkClipboard = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !clipboard.hasPrimaryClip()
                val remainingUndo = if (checkClipboard) {
                    automation.tap(offer)
                    try {
                        automation.awaitControl(undo, without = copyOriginal, editorMatches = {
                            it.text.toString() == cleanedText && it.textSelectionStart == caret && it.textSelectionEnd == caret
                        })
                    } finally {
                        val clip = checkNotNull(clipboard.primaryClip) { "The original transcript was not copied" }
                        val description = clip.description
                        check(description.label.toString() == context.getString(R.string.app_name) &&
                            description.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
                        val words = clip.getItemAt(0).text.toString().wordsOnly()
                        // The Huawei Orukeet replay can recognize "write" as "wr".
                        check(words in setOf("write exactly the words cancel the appointment",
                            "wr exactly the words cancel the appointment")) { "Expected the original speech only" }
                        val current = clipboard.primaryClipDescription
                        if (current?.timestamp == description.timestamp && current.label == description.label) {
                            clipboard.clearPrimaryClip()
                        }
                    }
                } else undoAction
                automation.tap(remainingUndo)
                automation.awaitControl(start, without = undo, editorMatches = ::restored)
                Log.i("SeliaSpeakQA", "oversize_original stage=undo_restored clipboard_checked=$checkClipboard")
            } finally {
                context.startActivity(Intent(intent).putExtra(OverlayPowerEditorActivity.CLOSE, true))
            }
        } finally {
            VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replay, null)
            if (shortened) VoiceAccessibilityService.shortenedFinalCleanupForTest.set(null)
            info.flags = flags
            automation.serviceInfo = info
            synchronized(ModelRepository.mutationLock) {
                if (prefs.getString(SpeakSettings.CONFIGURATION_KEY, null) == testSettings) {
                    check(prefs.edit().putString(SpeakSettings.CONFIGURATION_KEY, originalConfig).commit())
                }
            }
        }
    }

    @Test
    fun showsBatchTranscriptWhileCleanupRuns() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("previewAfterStopOverlay") == "true")
        checkConfiguredOverlay(recoverRaw = true, previewAfterStop = true)
    }

    @Test
    fun restoresTheEditorWhenBatchPreviewAcknowledgementTimesOut() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("delayedStopPreviewOverlay") == "true")
        checkConfiguredOverlay(recoverRaw = true, previewAfterStop = true, delayPreviewWrite = true)
    }

    @Test
    fun keepsRecordingWhenTheEditorAcknowledgesALiveWriteLate() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("delayedLiveWriteOverlay") == "true")
        checkConfiguredOverlay(routes = mapOf("en" to "zipformer-en-streaming"), delayLiveWrite = true)
    }

    @Test
    fun rollsBackALateFinalWriteBeforeOfferingCopy() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("delayedFinalWriteOverlay") == "true")
        checkConfiguredOverlay(routes = mapOf("en" to ModelCatalog.ORUKEET_MODEL_ID), delayFinalWrite = true,
            livePreview = false)
    }

    @Test
    fun keepsStreamingWhenAnEditorCannotFitThePreview() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("limitedStreamingField") == "true")
        val limit = if (arguments.getString("appFieldLimit") == "true") MAX_ACCESSIBILITY_TEXT_CHARS else 12
        checkConfiguredOverlay(maxFieldLength = limit)
    }

    private suspend fun checkConfiguredOverlay(
        recoverRaw: Boolean = false,
        routes: Map<String, String>? = null,
        fallbackModelId: String? = null,
        previewAfterStop: Boolean = false,
        delayPreviewWrite: Boolean = false,
        finalRouteChange: Boolean = false,
        reverseRouteChange: Boolean = false,
        delayFinalWrite: Boolean = false,
        maxFieldLength: Int? = null,
        delayLiveWrite: Boolean = false,
        busyPreviewDetector: Boolean = false,
        unavailableModelId: String? = null,
        livePreview: Boolean = true,
        implicitFallback: Boolean = false,
        directModelId: String = ModelCatalog.ORUKEET_MODEL_ID,
        capturedEndings: List<CapturedEnding>? = null,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(UserSettings.accessibilityDisclosureAccepted(context)) { "Read and accept the accessibility disclosure" }
        val preferences = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val original = preferences.getString(SpeakSettings.CONFIGURATION_KEY, null)
        var applied: String? = null
        var readiness: AutoCloseable? = null
        try {
            checkDictationOverlay(recoverRaw, routed = routes != null, previewAfterStop = previewAfterStop,
                delayPreviewWrite = delayPreviewWrite, finalRouteChange = finalRouteChange, delayFinalWrite = delayFinalWrite,
                reverseRouteChange = reverseRouteChange,
                maxFieldLength = maxFieldLength, delayLiveWrite = delayLiveWrite,
                busyPreviewDetector = busyPreviewDetector, capturedEndings = capturedEndings) { cleanup ->
                synchronized(ModelRepository.mutationLock) {
                    check(preferences.getString(SpeakSettings.CONFIGURATION_KEY, null) == (applied ?: original))
                    val current = SpeakSettings.load(context)
                    val config = if (maxFieldLength != null) {
                        current.copy(activeModelId = "zipformer-en-streaming", enabled = true, language = "en",
                            livePreview = true, routingEnabled = false, semanticEnabled = false)
                    } else if (routes != null) {
                        // The direct choice is English-only and cannot provide a live preview.
                        val detector = if (finalRouteChange) {
                            InstrumentationRegistry.getArguments().getString("handoffDetector", "whisper-base-lid")
                        } else InstrumentationRegistry.getArguments().getString("routedDetector", ModelCatalog.VOXLINGUA_MODEL_ID)
                        val parakeetSplit = InstrumentationRegistry.getArguments().getString("parakeetSplitOverlay") == "true"
                        val englishTailFallback = when (InstrumentationRegistry.getArguments().getString("englishTailAudit")) {
                            "fallback" -> ModelCatalog.PARAKEET_V3_MODEL_ID
                            "orukeet" -> ModelCatalog.ORUKEET_MODEL_ID
                            "configured" -> "whisper-base-int8"
                            else -> null
                        }
                        val languageChangeFallback = capturedEndings != null || parakeetSplit || englishTailFallback != null ||
                            InstrumentationRegistry.getArguments().getString("fastConformerPhraseInterrupt") == "true" ||
                            (reverseRouteChange || finalRouteChange) &&
                            InstrumentationRegistry.getArguments().getString("handoffLanguageChangeFallback") == "true"
                        val retryUnmatched = InstrumentationRegistry.getArguments().getString("unmatchedOverlayRecovery") != null
                        val cleanupModelId = if (finalRouteChange) {
                            InstrumentationRegistry.getArguments().getString("semanticModel", "qwen3-17b-editing")
                        } else "qwen3-17b-editing"
                        current.copy(
                            activeModelId = if (implicitFallback) requireNotNull(fallbackModelId) else "moonshine-tiny-en-quantized",
                            enabled = true, language = "en".takeUnless { implicitFallback },
                            livePreview = livePreview, routingEnabled = true, semanticEnabled = cleanup,
                            semanticModelId = if (cleanup) cleanupModelId else current.semanticModelId,
                            detectorModelId = detector,
                            routingAutomaticFallback = fallbackModelId != null,
                            routingFallbackModelId = when {
                                parakeetSplit && (InstrumentationRegistry.getArguments().getString("orukeetBlankRecovery") == "true" ||
                                    InstrumentationRegistry.getArguments().getString("orukeetPauseHandoff") == "true") ->
                                    ModelCatalog.ORUKEET_MODEL_ID
                                parakeetSplit -> ModelCatalog.PARAKEET_V3_MODEL_ID
                                englishTailFallback != null -> englishTailFallback
                                reverseRouteChange || languageChangeFallback || retryUnmatched -> ModelCatalog.ORUKEET_MODEL_ID
                                else -> fallbackModelId.takeUnless { implicitFallback }
                            },
                            routingFallbackOnLanguageChange = languageChangeFallback,
                            routes = routes,
                        )
                    } else current.copy(
                        activeModelId = directModelId, enabled = true, language = null,
                        livePreview = true, routingEnabled = previewAfterStop, semanticEnabled = cleanup,
                        semanticModelId = "qwen3-17b-editing",
                        // A batch route keeps the editor unchanged before Stop in this test.
                        detectorModelId = if (previewAfterStop) "voxlingua107-ecapa-int8-lid" else current.detectorModelId,
                        routes = if (previewAfterStop) mapOf("en" to "parakeet-tdt-v3-int8") else current.routes,
                        routingAutomaticFallback = !previewAfterStop && current.routingAutomaticFallback,
                    )
                    SpeakSettings.save(context, config)
                    applied = checkNotNull(preferences.getString(SpeakSettings.CONFIGURATION_KEY, null))
                    if (unavailableModelId != null && readiness == null) {
                        val model = requireNotNull(ModelCatalog.byId(unavailableModelId))
                        readiness = temporarilyHideModelReadiness(context, model)
                    }
                    config
                }
            }
        } finally {
            try {
                readiness?.close()
            } finally {
                synchronized(ModelRepository.mutationLock) {
                    if (applied != null && preferences.getString(SpeakSettings.CONFIGURATION_KEY, null) == applied) {
                        check(preferences.edit().putString(SpeakSettings.CONFIGURATION_KEY, original).commit())
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION") // The debug editor signals when it accepts and releases the test write.
    private suspend fun checkDictationOverlay(
        recoverRaw: Boolean = false,
        routed: Boolean = false,
        previewAfterStop: Boolean = false,
        delayPreviewWrite: Boolean = false,
        finalRouteChange: Boolean = false,
        reverseRouteChange: Boolean = false,
        delayFinalWrite: Boolean = false,
        maxFieldLength: Int? = null,
        delayLiveWrite: Boolean = false,
        busyPreviewDetector: Boolean = false,
        capturedEndings: List<CapturedEnding>? = null,
        configure: ((Boolean) -> SpeakConfig)? = null,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val auditArguments = InstrumentationRegistry.getArguments()
        val lateLanguageChange = finalRouteChange && auditArguments.getString("lateLanguageChange") == "true"
        val rejectStopPreview = previewAfterStop && auditArguments.getString("rejectStopPreviewOverlay") == "true"
        require(!rejectStopPreview || !delayPreviewWrite)
        val routedSoak = auditArguments.getString("routedOverlaySoak") == "true"
        val routedCorpus = auditArguments.getString("routedOverlayCorpus") == "true"
        val englishFinal = auditArguments.getString("routedEnglishFinal")
        val phraseProbe = auditArguments.getString("parakeetPhraseProbe")
            ?: "interrupt".takeIf { auditArguments.getString("fastConformerPhraseInterrupt") == "true" }
        val englishRoutingEditor = routed && auditArguments.getString("englishRoutingEditor") == "true"
        val parakeetSplit = routed && auditArguments.getString("parakeetSplitOverlay") == "true"
        val continuousBilingual = auditArguments.getString("continuousBilingualOverlay") == "true"
        val continuousModel = auditArguments.getString("continuousBilingualModel", ModelCatalog.ORUKEET_MODEL_ID)
        val streamingBilingual = continuousBilingual && continuousModel != ModelCatalog.ORUKEET_MODEL_ID
        require(!continuousBilingual || !routed && !recoverRaw && !previewAfterStop && maxFieldLength == null)
        val replayRoutingAudio = auditArguments.getString("routedPcmReplay") == "true"
        val handoffTiming = auditArguments.getString("handoffTiming")
        require(handoffTiming == null || reverseRouteChange && handoffTiming in setOf("cold", "verified"))
        val shortMixedBatch = auditArguments.getString("shortMixedBatch") == "true"
        val shortBatchRoute = auditArguments.getString("shortBatchRoute") == "true"
        val cancelPreparedBatch = auditArguments.getString("batchRouteCancel") == "true"
        val fallbackPreviewProbe = auditArguments.getString("unmatchedFallbackPreview")
        require(fallbackPreviewProbe == null || fallbackPreviewProbe in setOf("baseline", "candidate"))
        val competingFallbackRoute = auditArguments.getString("fallbackCompetingRoute") == "true"
        val shortFallbackStop = auditArguments.getString("shortFallbackStop") == "true"
        val expectEarlyFallbackOpen = auditArguments.getString("soleOrukeetFallback") == "candidate"
        require(!(competingFallbackRoute || shortFallbackStop) || fallbackPreviewProbe == "candidate" && replayRoutingAudio)
        require(!competingFallbackRoute || !shortFallbackStop)
        val earlyOriginal = auditArguments.getString("routedEarlyOriginal") == "true"
        val contextualFixture = configure != null && !routed && maxFieldLength == null && !continuousBilingual
        val contextualReplay = contextualFixture && auditArguments.getString("contextualOverlay") == "true"
        require(!replayRoutingAudio || contextualReplay || continuousBilingual || routed &&
            (shortBatchRoute || cancelPreparedBatch || fallbackPreviewProbe != null ||
                auditArguments.getString("unmatchedOverlay") == "true" ||
                shortMixedBatch || finalRouteChange || reverseRouteChange || routedCorpus || parakeetSplit || phraseProbe != null ||
                auditArguments.getString("unavailableRoutedDefault") == "true" ||
            auditArguments.getString("routedOrukeetPreview") == "true"))
        val config = configure?.invoke(false) ?: SpeakSettings.load(context)
        if (routedCorpus) {
            require(routed && !routedSoak && !finalRouteChange && !reverseRouteChange &&
                config.routes.keys == setOf("cs", "en") && !config.semanticEnabled)
        }
        if (routedSoak) {
            require(routed && !replayRoutingAudio && config.routes.keys == setOf("cs", "en") &&
                config.routes.values.toSet().size == 2 && !config.semanticEnabled)
        }
        if (!routed && maxFieldLength == null) {
            val model = checkNotNull(ModelCatalog.byId(continuousModel.takeIf { continuousBilingual } ?: ModelCatalog.ORUKEET_MODEL_ID))
            check(config.enabled && config.activeModelId == model.id && config.language == null &&
                config.livePreview && config.routingEnabled == previewAfterStop && !config.semanticEnabled &&
                ModelRepository(context).isInstalled(model)) {
                "The test requires the installed ${model.name} in Automatic mode, live preview on, and cleanup off"
            }
        }
        check(!contextualFixture || config.semanticModelId == "qwen3-17b-editing" &&
            ModelRepository(context).isInstalled(SpeakSettings.semanticModel(config))) { "Select installed Qwen3 1.7B cleanup" }
        check(UserSettings.accessibilityDisclosureAccepted(context)) { "Read and accept the accessibility disclosure" }
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            "Allow microphone access before starting the test"
        }
        if (!replayRoutingAudio) {
            val audio = context.getSystemService(AudioManager::class.java)
            check(!audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0) {
                "Set an audible media volume for the public loopback clips"
            }
        }
        val automation = checkNotNull(instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)) {
            "Run overlay instrumentation with -w so Android provides UI automation"
        }
        val serviceInfo = automation.serviceInfo
        val previousFlags = serviceInfo.flags
        val startLabel = context.getString(R.string.dictation_start)
        val stopLabel = context.getString(R.string.dictation_finish)
        val processingLabel = context.getString(R.string.dictation_local_processing)
        val undoLabel = context.getString(R.string.undo_last_insertion)
        val rawLabel = context.getString(R.string.use_raw_transcript)
        val cancelLabel = context.getString(R.string.cancel_recording)
        val editorIntent = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val atSnapshotLimit = maxFieldLength == MAX_ACCESSIBILITY_TEXT_CHARS
        val auditEditorUpdates = auditArguments.getString("auditEditorUpdates") == "true" &&
            (parakeetSplit || streamingBilingual || englishFinal != null ||
                englishRoutingEditor && auditArguments.getString("englishTailAudit") != null)
        if (auditEditorUpdates) {
            editorIntent.putExtra(OverlayPowerEditorActivity.AUDIT_TEXT, true)
        }
        if (atSnapshotLimit) editorIntent.putExtra(OverlayPowerEditorActivity.MULTILINE, true)
        maxFieldLength?.takeUnless { atSnapshotLimit }
            ?.let { editorIntent.putExtra(OverlayPowerEditorActivity.MAX_TEXT_LENGTH, it) }
        val prefix = "Before "
        val suffix = "After"
        val selectedText = if (recoverRaw && !previewAfterStop) "selected" else ""
        val selectionEnd = prefix.length + selectedText.length
        val original = when {
            atSnapshotLimit -> {
                val filler = "Synthetic editor content.\n"
                val count = MAX_ACCESSIBILITY_TEXT_CHARS - prefix.length - suffix.length
                prefix + filler.repeat(count / filler.length + 1).take(count) + suffix
            }
            selectedText.isEmpty() -> prefix + suffix
            else -> "$prefix$selectedText $suffix"
        }
        val auditEnding = auditArguments.getString("routedCzechEndingAudit") == "true"
        val batchRouteOnly = shortBatchRoute || cancelPreparedBatch || auditArguments.getString("batchRoutePreparation") == "true"
        val routedMismatches = mutableListOf<String>()
        val power = if (routedSoak) context.getSystemService(PowerManager::class.java) else null
        var soakIndex = 0
        suspend fun recordSoak(english: suspend () -> Unit, czech: suspend () -> Unit) {
            repeat(10) {
                soakIndex++
                english()
                soakIndex++
                czech()
            }
        }
        val czechReference = "kácení bylo naplánováno na úterý ale tomu zabránilo mimořádné rozhodnutí soudu"
        val handoffEnglishOpening = " after early nightfall "
        val checkHandoffEnglish = finalRouteChange && !lateLanguageChange && config.routes["cs"] == ModelCatalog.ORUKEET_MODEL_ID

        fun auditReplayModel() = auditArguments.getString("routedCzechReplayModel")?.let { id ->
            requireNotNull(ModelCatalog.byId(id)).also { model ->
                require(model.role == ModelRole.ASR && "cs" in model.languages && id != config.routes["cs"])
            }
        }

        fun hasHandoffEnglishOpening(words: String): Boolean =
            words.startsWith(handoffEnglishOpening) && words.lastIndexOf(handoffEnglishOpening) == 0

        fun handoffCzechEdits(words: String): Int? = words.indexOf(" kácení bylo ").takeIf { it >= 0 }
            ?.let { wordEdits(czechReference, words.substring(it).trim()) }

        fun restored(editor: AccessibilityNodeInfo): Boolean = editor.text?.toString() == original &&
            editor.textSelectionStart == prefix.length && editor.textSelectionEnd == selectionEnd

        fun AccessibilityNodeInfo.select(start: Int, end: Int) {
            check(performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, end)
            })) { "The test editor rejected the selection change" }
        }

        fun insertedWords(editor: AccessibilityNodeInfo): String {
            val text = editor.text?.toString().orEmpty()
            val caret = editor.textSelectionEnd
            if (!text.startsWith(prefix) || caret !in (prefix.length + 1)..text.length ||
                editor.textSelectionStart != caret || text.substring(caret) != " $suffix") return ""
            return " ${text.substring(prefix.length, caret).wordsOnly()} "
        }

        fun captureEditorForAudit(fixture: String, stage: String) {
            if (auditArguments.getString("editorScreenshots") != "true") return
            val bitmap = checkNotNull(automation.takeScreenshot()) { "Android did not capture the test editor" }
            try {
                val destination = File(context.cacheDir, "selia-editor-$fixture-$stage.png")
                check(destination.createNewFile()) { "Editor audit screenshot already exists" }
                destination.outputStream().use { output ->
                    check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
                }
            } finally {
                bitmap.recycle()
            }
        }

        @Suppress("DEPRECATION") // The debug editor announces when a deliberately delayed write lands.
        suspend fun record(
            language: String,
            samples: FloatArray,
            endLabel: String,
            matches: (String) -> Boolean,
            matchesFinal: (String) -> Boolean = matches,
            cleanup: Boolean = false,
            previewExpected: Boolean = !recoverRaw,
            routedReference: String? = null,
            moveCaretAfterCleanup: Boolean = false,
            rawWriteFailure: RawWriteFailure? = null,
            cancelDuringCleanup: Boolean = false,
            keepOriginalDuringCleanup: Boolean = false,
            keepOriginalAfterCleanupFailure: Boolean = false,
            onCommittedWords: ((String) -> Unit)? = null,
            routingLogBeforeEnd: String? = null,
            alternativeRoutingLogBeforeEnd: String? = null,
            routingLogAfterEnd: String? = null,
            diagnosePreview: Boolean = false,
            keyboardDuringCleanup: String? = null,
            rejectLivePreview: Boolean = false,
            expectNoText: Boolean = false,
            expectedPreviewWords: String? = null,
            onPreviewWords: ((String) -> Unit)? = null,
            awaitBeforeEnd: (suspend () -> Unit)? = null,
            awaitAfterEnd: (suspend () -> Unit)? = null,
            replayPcm: ShortArray? = null,
        ) = coroutineScope {
            fun announcement(action: String, event: AccessibilityEvent): Boolean =
                event.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT && event.packageName == context.packageName &&
                    event.text.any { it.toString() == action }
            if (rejectLivePreview) {
                automation.executeAndWaitForEvent({
                    context.startActivity(Intent(editorIntent).putExtra(OverlayPowerEditorActivity.REJECT_WRITE, true))
                }, { announcement(OverlayPowerEditorActivity.REJECT_WRITE, it) }, 5_000).recycle()
            }
            val start = automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
            val started = SystemClock.elapsedRealtime()
            val auditBilingual = auditEditorUpdates && (parakeetSplit || streamingBilingual)
            val auditEnglish = auditEditorUpdates && englishRoutingEditor && diagnosePreview
            val measureCpu = routedCorpus || phraseProbe != null || auditBilingual || auditEnglish || handoffTiming != null
            val interruptPhrase = phraseProbe == "interrupt" && language == "cs"
            val decoding = if (interruptPhrase) CompletableDeferred<Long>() else null
            val decoded = if (interruptPhrase) CompletableDeferred<Long>() else null
            val actionAt = if (interruptPhrase) CompletableDeferred<Long>() else null
            val releasePreview = if (interruptPhrase && config.routes["cs"] == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID) {
                CountDownLatch(1)
            } else null
            val phraseLog = if (releasePreview != null) "fastconformer_phrase" else "parakeet_phrase"
            val previewHeld = if (releasePreview != null) CompletableDeferred<Unit>() else null
            val phraseAction = if (endLabel == stopLabel) "stop" else "cancel"
            if (interruptPhrase) {
                check(VoiceAccessibilityService.batchPhraseEventForTest.compareAndSet(null) { event, time ->
                    when (event) {
                        "decode" -> checkNotNull(decoding).complete(time)
                        "decoded" -> {
                            if (releasePreview != null) {
                                checkNotNull(previewHeld).complete(Unit)
                                check(releasePreview.await(15, TimeUnit.SECONDS)) {
                                    "The editor did not release the pending Czech preview"
                                }
                            }
                            checkNotNull(decoded).complete(if (releasePreview == null) time else SystemClock.elapsedRealtimeNanos())
                        }
                        phraseAction -> checkNotNull(actionAt).complete(time)
                        else -> Unit
                    }
                })
            }
            val initialCpu = if (fallbackPreviewProbe != null || measureCpu) Process.getElapsedCpuTime() else 0L
            val logStart = if (delayPreviewWrite || routingLogBeforeEnd != null || routingLogAfterEnd != null ||
                routed && keepOriginalDuringCleanup || keepOriginalAfterCleanupFailure) System.currentTimeMillis() else 0
            val replayFinished = CompletableDeferred<Unit>()
            val replayFixture = replayPcm ?: if (replayRoutingAudio) publicFixturePcm16(samples) else null
            val replayChunk = replayFixture?.let { fixture ->
                var offset = 0
                val replace: (ShortArray) -> Unit = { chunk ->
                    val count = minOf(chunk.size, fixture.size - offset)
                    fixture.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                    chunk.fill(0, fromIndex = count)
                    offset += count
                    if (offset == fixture.size) replayFinished.complete(Unit)
                }
                check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, replace))
                replace
            }
            try {
                if (rejectLivePreview) {
                    automation.executeAndWaitForEvent({ start.click() },
                        { announcement(OverlayPowerEditorActivity.WRITE_REJECTED, it) }, 20_000).recycle()
                    Log.i("SeliaSpeakQA", "editor refused a live preview write")
                    automation.awaitControl(stopLabel, timeoutMs = 5_000, editorMatches = ::restored)
                } else {
                    start.click()
                    automation.awaitControl(stopLabel)
                }
                check(replayChunk == null || VoiceAccessibilityService.nextReplayPcm16ForTest.get() !== replayChunk)
            } finally {
                if (replayChunk != null) VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replayChunk, null)
            }
            Log.i("SeliaSpeakOverlayPreview", "public_fixture=$language stage=listening")
            if (auditEditorUpdates) {
                Log.i("SeliaSpeakQA", "editor_listening fixture=$language elapsed_ms=${SystemClock.elapsedRealtime()}")
            }
            val interruptControl = if (interruptPhrase) automation.awaitControl(endLabel, editorMatches = ::restored) else null
            val playback = async {
                withTimeout((replayPcm?.size ?: samples.size) * 1_000L / AudioCapture.SAMPLE_RATE + 4_000) {
                    if (replayChunk == null) playPublicFixture(samples) else replayFinished.await()
                }
            }
            val hasPreview: (AccessibilityNodeInfo) -> Boolean = { !previewExpected || matches(insertedWords(it)) }
            val firstPhraseMs = if (phraseProbe == "candidate" && language == "cs") async {
                automation.awaitControl(stopLabel, editorMatches = hasPreview)
                SystemClock.elapsedRealtime() - started
            } else null
            val diagnoseAcousticPreview = diagnosePreview && !replayRoutingAudio
            // A long playback can evict the opening route from the device's log ring before Stop.
            val acousticRoute = if (diagnoseAcousticPreview && routingLogBeforeEnd != null) async {
                automation.awaitRoutingLog(logStart, routingLogBeforeEnd,
                    timeoutMs = samples.size * 1_000L / AudioCapture.SAMPLE_RATE + 5_000,
                    alternative = alternativeRoutingLogBeforeEnd, required = false)
            } else null
            if (previewExpected && !diagnoseAcousticPreview && !(phraseProbe != null && language == "cs")) {
                try {
                    automation.awaitControl(stopLabel, editorMatches = hasPreview)
                } catch (error: IllegalStateException) {
                    if (fallbackPreviewProbe == "candidate" && language.startsWith("cs")) {
                        val editor = automation.windows.focusedTestEditor(context.packageName)
                        val words = editor?.let(::insertedWords).orEmpty().trim()
                        Log.i("SeliaSpeakQA", "fallback_preview_missing fixture=$language " +
                            "words=${words.split(' ').count(String::isNotBlank)} " +
                            "word_edits=${wordEdits(czechReference, words)}")
                    }
                    throw error
                }
                Log.i("SeliaSpeakOverlayPreview", "public_fixture=$language preview_ms=${SystemClock.elapsedRealtime() - started}")
                if (fallbackPreviewProbe != null) {
                    Log.i("SeliaSpeakOverlayPreview", "public_fixture=$language preview_cpu_ms=${Process.getElapsedCpuTime() - initialCpu}")
                }
                if (contextualFixture) Log.i("SeliaSpeakQA", "contextual_overlay stage=raw_preview cleanup=$cleanup")
                if (routingLogBeforeEnd != null) automation.awaitRoutingLog(logStart, routingLogBeforeEnd,
                    alternative = alternativeRoutingLogBeforeEnd)
            }
            playback.await()
            awaitBeforeEnd?.invoke()
            if (firstPhraseMs != null) {
                Log.i("SeliaSpeakQA", "parakeet_phrase first_matching_preview_ms=${firstPhraseMs.await()}")
            }
            val checkBeforeFallbackStop = language == "cs_short_fallback" || competingFallbackRoute && language == "cs"
            if (!previewExpected && routingLogBeforeEnd != null) automation.awaitRoutingLog(logStart, routingLogBeforeEnd,
                alternative = alternativeRoutingLogBeforeEnd, matchPrefix = checkBeforeFallbackStop)
            // Observe matching editor text again while the service still exposes Stop.
            val stop = interruptControl ?: automation.awaitControl(stopLabel,
                editorMatches = when {
                    diagnosePreview -> { _ -> true }
                    rejectLivePreview || previewAfterStop || delayFinalWrite || batchRouteOnly ||
                        checkBeforeFallbackStop ||
                        fallbackPreviewProbe == "baseline" && language == "cs" ||
                        phraseProbe == "baseline" && language == "cs" ||
                        routed && language == "en" && !previewExpected && !routedSoak -> ::restored
                    else -> hasPreview
                })
            if (expectNoText) {
                check(restored(checkNotNull(automation.windows.focusedTestEditor(context.packageName))))
                captureEditorForAudit(language, "preview")
                stop.click()
                automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                captureEditorForAudit(language, "final")
                Log.i("SeliaSpeakQA", "silence_editor fixture=$language unchanged=true")
                return@coroutineScope
            }
            if (expectedPreviewWords != null || onPreviewWords != null || auditBilingual) {
                val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                val words = insertedWords(editor).trim()
                captureEditorForAudit(language, "preview")
                Log.i("SeliaSpeakQA", "public_fixture_preview fixture=$language text=$words")
                if (expectedPreviewWords != null && words != expectedPreviewWords) routedMismatches += "${language}_preview_words"
                onPreviewWords?.invoke(words)
            }
            if (diagnosePreview) {
                val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                val previewMatches = hasPreview(editor)
                val previewWords = insertedWords(editor).trim().split(' ').count(String::isNotBlank)
                if (englishRoutingEditor && previewWords > 0) {
                    captureEditorForAudit(language, "preview")
                    Log.i("SeliaSpeakQA", "public_fixture_preview fixture=$language " +
                        "text=${editor.text.toString().substring(prefix.length, editor.textSelectionEnd)}")
                }
                if (!previewMatches) routedMismatches += "${language}_preview"
                Log.i("SeliaSpeakQA", "routed_cleanup stage=before_stop preview_matched=$previewMatches " +
                    "fixture=$language words=$previewWords elapsed_ms=${SystemClock.elapsedRealtime() - started}")
                if (previewMatches && acousticRoute != null) {
                    check(acousticRoute.await()) { "Routing did not report '$routingLogBeforeEnd' during playback" }
                } else {
                    acousticRoute?.cancel()
                }
            }
            val provisionalWords = if (routedSoak || measureCpu) {
                automation.windows.focusedTestEditor(context.packageName)?.let(::insertedWords)
            } else null
            val previewHasEnglishOpening = if (finalRouteChange) {
                val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                val opening = hasHandoffEnglishOpening(insertedWords(editor))
                Log.i("SeliaSpeakQA", "routed_overlay stage=handoff_preview english_opening=$opening")
                opening
            } else false
            val end = if (interruptPhrase || endLabel == stopLabel) stop
            else automation.awaitControl(endLabel, editorMatches = hasPreview)
            val decodeStarted = decoding?.let { withTimeout(12_000) { it.await() } }
            val ending = SystemClock.elapsedRealtime()
            if (auditEditorUpdates) Log.i("SeliaSpeakQA", "editor_stop fixture=$language elapsed_ms=$ending")
            val stopCpu = if (measureCpu) Process.getElapsedCpuTime() else 0L
            if (delayPreviewWrite || delayFinalWrite) {
                automation.executeAndWaitForEvent({
                    // This simulated editor responds after Selia's one-second acknowledgement deadline.
                    context.startActivity(Intent(editorIntent).putExtra(OverlayPowerEditorActivity.DEFER_WRITE, true)
                        .putExtra(OverlayPowerEditorActivity.DEFER_WRITE_DELAY_MS, 1_300L))
                }, { announcement(OverlayPowerEditorActivity.DEFER_WRITE, it) }, 5_000).recycle()
                val title = context.getString(R.string.copy_result_title)
                val first = automation.executeAndWaitForEvent({ end.click() }, { event ->
                    announcement(OverlayPowerEditorActivity.RELEASE_WRITE, event) ||
                        event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                        event.packageName == context.packageName && event.text.any { it.toString() == title }
                }, 30_000)
                try {
                    check(announcement(OverlayPowerEditorActivity.RELEASE_WRITE, first)) {
                        "Copy was offered before the late write reached the editor"
                    }
                } finally {
                    first.recycle()
                }
                val stage = if (delayPreviewWrite) "late_preview" else "late_final"
                Log.i("SeliaSpeakQA", "routed_overlay stage=${stage}_released waiting_for_copy=true")
                val dialog = automation.awaitOverlayDialog(title, 5_000)
                if (delayPreviewWrite) automation.awaitRoutingLog(logStart, "post-Stop draft timed out; offering original transcript")
                val message = dialog.findAccessibilityNodeInfosByViewId("android:id/message").single().text.toString()
                check(matches(" ${message.substringAfter("\n\n", "").wordsOnly()} ")) { "Copy did not offer the recognized words" }
                val beforeDismiss = automation.windows.asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    .mapNotNull { it.root }.flatMap { it.findAccessibilityNodeInfosByViewId("android:id/custom").asSequence() }
                    .firstOrNull { it.isEditable && it.packageName == context.packageName }
                check(beforeDismiss != null && restored(beforeDismiss)) {
                    "Copy was offered before the editor text and selection were restored"
                }
                dialog.findAccessibilityNodeInfosByViewId("android:id/button2").single().click()
                automation.awaitControl(startLabel, 5_000, without = undoLabel)
                val after = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                check(restored(after)) { "Late write remained in the editor after Copy was offered" }
                Log.i("SeliaSpeakQA", "routed_overlay stage=${stage}_restored copy_available=true original_text_and_caret=true")
                return@coroutineScope
            }
            if (rejectStopPreview && cleanup) {
                automation.executeAndWaitForEvent({
                    context.startActivity(Intent(editorIntent).putExtra(OverlayPowerEditorActivity.REJECT_WRITE, true))
                }, { announcement(OverlayPowerEditorActivity.REJECT_WRITE, it) }, 5_000).recycle()
                automation.executeAndWaitForEvent({ end.click() },
                    { announcement(OverlayPowerEditorActivity.WRITE_REJECTED, it) }, 30_000).recycle()
            } else if (decodeStarted != null) {
                try {
                    if (previewHeld != null) withTimeout(5_000) { previewHeld.await() }
                    automation.tap(end)
                    if (releasePreview != null) {
                        withTimeout(5_000) { checkNotNull(actionAt).await() }
                        check(restored(checkNotNull(automation.windows.focusedTestEditor(context.packageName)))) {
                            "The pending Czech preview reached the editor during $phraseAction"
                        }
                    }
                } finally {
                    releasePreview?.countDown()
                }
                val readyAt = if (endLabel == cancelLabel) {
                    automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                    SystemClock.elapsedRealtimeNanos()
                } else null
                val (handled, decodeEnded) = withTimeout(5_000) {
                    checkNotNull(actionAt).await() to checkNotNull(decoded).await()
                }
                VoiceAccessibilityService.batchPhraseEventForTest.set(null)
                val duration = (decodeEnded - decodeStarted) / 1_000_000
                val remaining = (decodeEnded - handled) / 1_000_000
                if (releasePreview == null) {
                    Log.i("SeliaSpeakQA", "$phraseLog action=$phraseAction decode_ms=$duration decode_remaining_ms=$remaining")
                } else {
                    Log.i("SeliaSpeakQA", "$phraseLog action=$phraseAction held_before_publish=true work_remaining_ms=$remaining")
                }
                check(handled in decodeStarted until decodeEnded) { "The $phraseAction tap missed the preview decode" }
                check(readyAt == null || readyAt >= decodeEnded) { "Start dictation appeared during cancelled preview decoding" }
            } else end.click()
            awaitAfterEnd?.invoke()
            if (language == "cs_short_fallback") Log.i("SeliaSpeakQA", "short fallback Stop requested")
            if (keyboardDuringCleanup != null) {
                automation.awaitControl(processingLabel, editorMatches = { matchesFinal(insertedWords(it)) })
                fun keyboardVisible(visible: Boolean) {
                    context.startActivity(Intent(editorIntent)
                        .putExtra(OverlayPowerEditorActivity.KEYBOARD_VISIBLE, visible))
                }
                keyboardVisible(false)
                automation.awaitHiddenControl(context.packageName, editorIsPassword = false, keyboardVisible = false)
                val hiddenAt = System.currentTimeMillis()
                if (keyboardDuringCleanup == "moveCaret") {
                    val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    check(matchesFinal(insertedWords(editor))) { "The original transcript was lost when the keyboard hid" }
                    val text = editor.text.toString()
                    editor.select(0, 0)
                    keyboardVisible(true)
                    automation.awaitControl(startLabel, without = undoLabel, editorMatches = {
                        it.text?.toString() == text && it.textSelectionStart == 0 && it.textSelectionEnd == 0
                    })
                    Log.i("SeliaSpeakQA", "hidden_keyboard_cleanup changed_caret_preserved=true")
                    return@coroutineScope
                }
                automation.awaitRoutingLog(hiddenAt, "routed_cleanup stage=final_write result=APPLIED empty=false",
                    timeoutMs = 65_000, tag = "SeliaSpeakQA")
                val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                check(matchesFinal(insertedWords(editor))) { "The complete transcript did not reach the editor with the keyboard hidden" }
                automation.awaitHiddenControl(context.packageName, editorIsPassword = false, keyboardVisible = false)
                keyboardVisible(true)
                Log.i("SeliaSpeakQA", "hidden_keyboard_cleanup final_write=true original_caret=true")
            }
            if (keepOriginalDuringCleanup || keepOriginalAfterCleanupFailure) {
                if (keepOriginalAfterCleanupFailure) {
                    automation.awaitRoutingLog(logStart,
                        "routed_cleanup stage=edit_failed error=IllegalStateException can_insert_original=true",
                        timeoutMs = 45_000, tag = "SeliaSpeakQA")
                } else if (routed && !earlyOriginal) {
                    automation.awaitRoutingLog(logStart, "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=cs")
                }
                val originalAction = automation.awaitControl(rawLabel, without = undoLabel,
                    editorMatches = {
                        if (keepOriginalAfterCleanupFailure) matchesFinal(insertedWords(it))
                        else earlyOriginal || matches(insertedWords(it))
                    })
                val preview = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                val expectedText = preview.text.toString()
                val expectedCaret = preview.textSelectionEnd
                val chosen = SystemClock.elapsedRealtime()
                automation.tap(originalAction)
                val undo = automation.awaitControl(undoLabel, without = rawLabel, editorMatches = {
                    if (earlyOriginal) matches(insertedWords(it))
                    else it.text.toString() == expectedText && it.textSelectionStart == expectedCaret &&
                            it.textSelectionEnd == expectedCaret
                })
                val committed = SystemClock.elapsedRealtime()
                if (onCommittedWords != null) {
                    val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    onCommittedWords(insertedWords(editor).trim())
                }
                undo.click()
                automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                if (routingLogAfterEnd != null) automation.awaitRoutingLog(logStart, routingLogAfterEnd)
                Log.i("SeliaSpeakQA", "contextual_overlay stage=kept_original undo_restored=true " +
                    "stop_to_original_action_ms=${chosen - ending} tap_to_commit_ms=${committed - chosen} " +
                    "stop_to_commit_ms=${committed - ending}")
                if (earlyOriginal) automation.awaitRoutingLog(logStart, "cleanup skipped before final edit")
                return@coroutineScope
            }
            if (previewAfterStop && cleanup && !rejectStopPreview) {
                val hasRaw: (AccessibilityNodeInfo) -> Boolean = { matches(insertedWords(it)) }
                automation.awaitControl(processingLabel, editorMatches = hasRaw)
                Log.i("SeliaSpeakQA", "raw_recovery stage=processing_preview stop_to_preview_ms=${SystemClock.elapsedRealtime() - ending}")
                if (cancelDuringCleanup) {
                    automation.awaitControl(cancelLabel, editorMatches = hasRaw).click()
                    automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                    Log.i("SeliaSpeakQA", "raw_recovery stage=processing_cancel original_text_and_caret=true")
                    return@coroutineScope
                }
            }
            var validFinal = true
            if (endLabel == stopLabel) {
                var keptSpokenError = false
                var correctCzechWeekday = false
                if (routedReference != null) {
                    automation.awaitControl(startLabel, if (cleanup) 90_000 else 30_000)
                    val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    val words = insertedWords(editor)
                    if ((diagnoseAcousticPreview || routedCorpus) && restored(editor)) {
                        automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                        if (routedCorpus) {
                            Log.i("SeliaSpeakQA", "routed_corpus fixture=$language committed=false " +
                                "any_preview=${!provisionalWords.isNullOrBlank()} editor_preserved=true " +
                                "ref_words=${routedReference.split(' ').size} stop_ms=${SystemClock.elapsedRealtime() - ending}")
                        }
                        Log.i("SeliaSpeakQA", "routed_overlay stage=no_handoff_commit fixture=$language " +
                            "editor_unchanged=true stop_to_ready_ms=${SystemClock.elapsedRealtime() - ending}")
                        routedMismatches += language
                        return@coroutineScope
                    }
                    check(words.isNotBlank()) {
                        val text = editor.text?.toString().orEmpty()
                        val suffixStart = text.length - suffix.length
                        val beforeSuffix = if (suffixStart > prefix.length && text.endsWith(suffix)) {
                            text.codePointBefore(suffixStart).toString(16)
                        } else "none"
                        "The routed $language recording did not reach the editor with a valid caret. " +
                            "length=${text.length} selection=${editor.textSelectionStart}..${editor.textSelectionEnd} " +
                            "prefix=${text.startsWith(prefix)} suffix=${text.endsWith(suffix)} before_suffix=$beforeSuffix"
                    }
                    onCommittedWords?.invoke(words.trim())
                    if (parakeetSplit || streamingBilingual || englishRoutingEditor) {
                        captureEditorForAudit(language, "final")
                        val inserted = editor.text.toString().substring(prefix.length, editor.textSelectionEnd)
                        Log.i("SeliaSpeakQA", "public_fixture_text fixture=$language text=$inserted")
                    }
                    Log.i("SeliaSpeakQA", "routed_overlay language=$language word_edits=${wordEdits(routedReference, words.trim())} " +
                        "first_word_matches=${words.trim().substringBefore(' ') == routedReference.substringBefore(' ')} " +
                        "last_word_matches=${words.trim().substringAfterLast(' ') == routedReference.substringAfterLast(' ')} " +
                        "stop_to_ready_ms=${SystemClock.elapsedRealtime() - ending}")
                }
                val undo = automation.awaitControl(undoLabel, if (cleanup) 90_000L else 30_000L,
                    without = if (cleanup) null else rawLabel,
                    editorMatches = {
                        val words = insertedWords(it)
                        if (finalRouteChange) words.isNotBlank()
                        else if (contextualFixture || routedReference != null) {
                            validFinal = matchesFinal(words)
                            keptSpokenError = matches(words)
                            if (language == "cs_context") correctCzechWeekday = " na úterý " in words
                            words.isNotBlank()
                        } else matchesFinal(words)
                    })
                val commitMs = SystemClock.elapsedRealtime() - ending
                if (measureCpu) {
                    val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    val words = insertedWords(editor).trim()
                    val expected = checkNotNull(routedReference)
                    val commitCpu = Process.getElapsedCpuTime()
                    val row = when {
                        phraseProbe != null -> "parakeet_phrase mode=$phraseProbe"
                        auditBilingual -> "bilingual_preview"
                        auditEnglish -> "english_tail"
                        handoffTiming != null -> "handoff_timing verification=$handoffTiming"
                        else -> "routed_corpus"
                    }
                    Log.i("SeliaSpeakQA", "$row fixture=$language committed=true " +
                        "any_preview=${!provisionalWords.isNullOrBlank()} stop_ms=$commitMs " +
                        "ref_words=${expected.split(' ').size} edits=${wordEdits(expected, words)} " +
                        "recording_cpu_ms=${stopCpu - initialCpu} stop_cpu_ms=${commitCpu - stopCpu}")
                }
                if (finalRouteChange) {
                    val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    val words = insertedWords(editor)
                    validFinal = matchesFinal(words)
                    onCommittedWords?.invoke(words.trim())
                    Log.i("SeliaSpeakQA", "routed_overlay stage=handoff_commit matched=$validFinal " +
                        "english_opening=${hasHandoffEnglishOpening(words)} " +
                        "opening=${" kácení bylo " in words} ending=${words.endsWith(" rozhodnutí soudu ")} " +
                        "czech_word_edits=${handoffCzechEdits(words)} words=${words.trim().split(' ').size} stop_to_commit_ms=$commitMs")
                } else if (contextualFixture) {
                    val weekday = if (language == "cs_context") " correct_weekday=$correctCzechWeekday" else ""
                    Log.i("SeliaSpeakQA", "contextual_overlay stage=commit cleanup=$cleanup matched=$validFinal " +
                        "kept_spoken_error=$keptSpokenError$weekday stop_to_commit_ms=$commitMs")
                } else {
                    Log.i("SeliaSpeakOverlayPreview", "public_fixture=$language stop_to_commit_ms=$commitMs")
                }
                if (routedSoak) {
                    Log.i("SeliaSpeakQA", "routed_soak index=$soakIndex language=$language " +
                        "preview_before_stop=${provisionalWords?.let(matches) == true} " +
                        "stop_to_commit_ms=$commitMs matched=$validFinal " +
                        "any_preview_before_stop=${!provisionalWords.isNullOrBlank()}")
                }
                if (recoverRaw && cleanup && validFinal) {
                    val raw = automation.awaitControl(rawLabel, editorMatches = { matchesFinal(insertedWords(it)) })
                    if (moveCaretAfterCleanup) {
                        val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                        val cleanedText = editor.text.toString()
                        editor.select(0, 0)
                        val unchanged: (AccessibilityNodeInfo) -> Boolean = {
                            it.text.toString() == cleanedText && it.textSelectionStart == 0 && it.textSelectionEnd == 0
                        }
                        automation.awaitControl(startLabel, without = rawLabel, editorMatches = unchanged)
                        automation.awaitControl(startLabel, without = undoLabel, editorMatches = unchanged)
                        Log.i("SeliaSpeakQA", "raw_recovery stage=selection_changed recovery_hidden=true cleaned_text_unchanged=true")
                        return@coroutineScope
                    }
                    if (rawWriteFailure != null) {
                        val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                        val cleanedText = editor.text.toString()
                        val caret = editor.textSelectionEnd
                        val delayed = rawWriteFailure == RawWriteFailure.DELAYED
                        val arm = if (delayed) OverlayPowerEditorActivity.DEFER_WRITE else OverlayPowerEditorActivity.REJECT_WRITE
                        val outcome = if (delayed) OverlayPowerEditorActivity.RELEASE_WRITE
                            else OverlayPowerEditorActivity.WRITE_REJECTED
                        fun awaitEditorAnnouncement(label: String, action: () -> Unit) =
                            automation.executeAndWaitForEvent({ action() }, {
                                it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT &&
                                    it.packageName == context.packageName && it.text.any { text -> text.toString() == label }
                            }, 5_000).recycle()
                        awaitEditorAnnouncement(arm) {
                            context.startActivity(Intent(editorIntent)
                                .putExtra(arm, true)
                                .putExtra(OverlayPowerEditorActivity.DEFER_WRITE_DELAY_MS, 1_300L))
                        }
                        val armedRaw = automation.awaitControl(rawLabel, editorMatches = { matchesFinal(insertedWords(it)) })
                        awaitEditorAnnouncement(outcome) { automation.tap(armedRaw) }
                        val unchanged: (AccessibilityNodeInfo) -> Boolean = {
                            it.text.toString() == cleanedText && it.textSelectionStart == caret &&
                                it.textSelectionEnd == caret
                        }
                        val copyOriginal = context.getString(R.string.copy_original_transcript)
                        automation.awaitControl(copyOriginal, without = rawLabel, editorMatches = unchanged)
                        val remainingUndo = automation.awaitControl(undoLabel, editorMatches = unchanged)
                        remainingUndo.click()
                        automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                        Log.i("SeliaSpeakQA", "raw_recovery write_failure=${rawWriteFailure.name} " +
                            "copy_offered=true undo_restored_original_selection=true")
                        return@coroutineScope
                    }
                    automation.tap(raw)
                    Log.i("SeliaSpeakQA", "raw_recovery stage=tapped")
                    val rawUndo = automation.awaitControl(undoLabel, without = rawLabel,
                        editorMatches = { insertedWords(it).let { words -> words.isNotBlank() && !matchesFinal(words) } })
                    val recovered = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                    check(matches(insertedWords(recovered))) { "The restored words did not match the fixture" }
                    Log.i("SeliaSpeakQA", "raw_recovery stage=original_restored surrounding_text_and_caret=true")
                    rawUndo.click()
                } else undo.click()
            }
            automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
            if (interruptPhrase) Log.i("SeliaSpeakQA", "$phraseLog action=$phraseAction editor_restored=true " +
                "action_to_restored_ms=${SystemClock.elapsedRealtime() - ending}")
            if (routingLogAfterEnd != null) {
                val alternate = if (routedCorpus && config.routingAutomaticFallback) {
                    "final model=${config.routingFallbackModelId} language=null"
                } else null
                val matched = automation.awaitRoutingLog(logStart, routingLogAfterEnd,
                    timeoutMs = if (routedCorpus) 800 else 5_000, required = !routedCorpus, alternative = alternate)
                if (routedCorpus) {
                    Log.i("SeliaSpeakQA", "routed_corpus fixture=$language route_matched=$matched undo_restored=true")
                    if (!matched) routedMismatches += "${language}_route"
                }
            }
            if (language == "cs_short_fallback" && expectEarlyFallbackOpen) {
                automation.awaitRoutingLog(logStart, "final VoxLingua with Orukeet open language=cs")
            }
            if (routedSoak) {
                val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power?.currentThermalStatus else null
                Log.i("SeliaSpeakQA", "routed_soak index=$soakIndex undo_restored=true " +
                    "ready_pss_kib=${Debug.getPss()} thermal=${thermal ?: "unsupported"}")
                check(thermal == null || thermal < PowerManager.THERMAL_STATUS_SEVERE) { "Severe thermal status" }
            }
            if (finalRouteChange) Log.i("SeliaSpeakQA", "routed_overlay stage=handoff_undo original_text_and_caret=true")
            check(!checkHandoffEnglish || previewHasEnglishOpening) {
                "The live preview did not preserve the English opening"
            }
            if (routedReference != null && !validFinal) routedMismatches += language
            check(validFinal || routedReference != null) {
                if (checkHandoffEnglish) "The final route did not preserve the English opening and complete Czech clause"
                else if (finalRouteChange) "The final route did not write the complete Czech clause"
                else if (recoverRaw) "The finalized English field did not match the expected transcript"
                else if (cleanup) "The finalized Czech field did not contain the full contextual repair"
                else "The control's final recognition did not contain the spoken error"
            }
            Log.i("SeliaSpeakOverlayPreview", "public_fixture=$language " +
                "recording_ms=${ending - started} end_to_restore_ms=${SystemClock.elapsedRealtime() - ending}")
            if (fallbackPreviewProbe != null) {
                Log.i("SeliaSpeakOverlayPreview", "public_fixture=$language total_cpu_ms=${Process.getElapsedCpuTime() - initialCpu}")
            }
        }

        suspend fun recordContinuousBilingual() {
            val (english, czech) = continuousBilingualFixtures(context)
            val expectedChoice = RecognitionChoice(checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID)), null)
            for (czechFirst in listOf(false, true)) {
                val order = if (czechFirst) "cs_en" else "en_cs"
                val playback = if (czechFirst) czech + english else english + czech
                val reference = (if (czechFirst) "$CZECH_REFERENCE $ENGLISH_REFERENCE"
                    else "$ENGLISH_REFERENCE $CZECH_REFERENCE").wordsOnly()
                val capture = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                var committed = ""
                check(DictationRecognition.observeBatchAudioForTest == null)
                DictationRecognition.observeBatchAudioForTest = { choice, audio -> capture.complete(choice to audio) }
                try {
                    record("continuous_$order", playback, stopLabel,
                        matches = { " country " in it || " kácení " in it || " rozhodnutí " in it },
                        matchesFinal = { words ->
                            val englishStart = words.indexOf(" ask not what ")
                            val czechStart = words.indexOf(" kácení bylo ")
                            englishStart >= 0 && czechStart >= 0 && (czechStart < englishStart) == czechFirst &&
                                wordEdits(reference, words.trim()) <= 3
                        },
                        routedReference = reference, onCommittedWords = { committed = it })
                } finally {
                    DictationRecognition.observeBatchAudioForTest = null
                }
                val (choice, audio) = withTimeout(5_000) { capture.await() }
                check(choice == expectedChoice)
                auditContinuousBilingual(context, choice, audio, playback, reference, committed, order, !replayRoutingAudio)
            }
            check(routedMismatches.isEmpty()) { "Continuous bilingual transcription failed for $routedMismatches" }
        }

        suspend fun recordCapturedEndings(fixtures: List<CapturedEnding>) {
            val opening = "$LOOPBACK_ENGLISH_REFERENCE $LOOPBACK_ENGLISH_REFERENCE"
            for (fixture in fixtures) {
                var committed = ""
                val batchPcmMatches = AtomicReference<Boolean?>()
                val routes = ConcurrentLinkedQueue<RecognitionChoice>()
                check(DictationRecognition.observeRoutedRecognitionChoiceForTest == null)
                check(DictationRecognition.observeBatchAudioForTest == null)
                DictationRecognition.observeRoutedRecognitionChoiceForTest = { routes.add(it) }
                DictationRecognition.observeBatchAudioForTest = { _, speech ->
                    batchPcmMatches.set(fixture.pcm.size <= speech.samples.size && speech.samples.indices.all { i ->
                        speech.samples[i] == if (i < fixture.pcm.size) fixture.pcm[i] / 32_768f else 0f
                    })
                }
                try {
                    record(fixture.name, FloatArray(0), stopLabel, matches = { false },
                        matchesFinal = { it.isNotBlank() }, previewExpected = false, routedReference = fixture.reference,
                        diagnosePreview = true, onCommittedWords = { committed = it }, replayPcm = fixture.pcm)
                } finally {
                    DictationRecognition.observeBatchAudioForTest = null
                    DictationRecognition.observeRoutedRecognitionChoiceForTest = null
                }
                val exactBatchPcm = batchPcmMatches.get()
                check(exactBatchPcm != false) { "Batch input differed from the captured PCM followed by silence" }
                val final = routes.lastOrNull().takeIf { committed.isNotEmpty() }
                check(final != null || committed.isEmpty()) { "The editor committed without an observed local model" }
                check(SpeakSettings.load(context) == config) { "Dictation settings changed during the paired editor audit" }
                val exactOpening = committed == opening || committed.startsWith("$opening ")
                val endingEdits = if (exactOpening) {
                    wordEdits(fixture.reference.removePrefix("$opening "), committed.removePrefix(opening).trim())
                } else null
                Log.i("SeliaSpeakQA", "ending_editor_route fixture=${fixture.name} preview=${config.livePreview} " +
                    "expected_ending=${fixture.language} final=${final?.model?.id} language=${final?.language} " +
                    "batch_pcm_match=$exactBatchPcm committed=${committed.isNotEmpty()} opening_exact=$exactOpening " +
                    "ending_edits=$endingEdits total_edits=${wordEdits(fixture.reference, committed)} " +
                    "choices=${routes.joinToString(",") { "${it.model.id}/${it.language}" }}")
            }
        }

        suspend fun recordEnglishRouting() {
            check(!replayRoutingAudio) { "The English audit compares the same microphone samples" }
            val englishModel = config.routes.getValue("en")
            val tailAudit = auditArguments.getString("englishTailAudit")
            if (tailAudit != null) {
                require(tailAudit in setOf("assigned", "fallback", "orukeet", "configured"))
                require(config.routingFallbackOnLanguageChange == (tailAudit != "assigned"))
                val rate = AudioCapture.SAMPLE_RATE
                val quote = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                val seed = kotlin.random.Random(42)
                val silence = FloatArray(4 * rate)
                val noise = FloatArray(3 * rate) { (seed.nextFloat() * 2f - 1f) * 0.045f }
                val cases = listOf(
                    Triple("english_quote_hold", quote + silence, LOOPBACK_ENGLISH_REFERENCE),
                    Triple("english_quote_no_gap_noise", quote + noise, LOOPBACK_ENGLISH_REFERENCE),
                    Triple("english_quote_noise", quote + silence + noise, LOOPBACK_ENGLISH_REFERENCE),
                    Triple("english_quote_repeat_noise", quote + FloatArray(rate / 2) + quote + silence + noise,
                        "$LOOPBACK_ENGLISH_REFERENCE $LOOPBACK_ENGLISH_REFERENCE"),
                )
                var rejectedNoiseRoute = false
                check(DictationRecognition.observeFinalTailForTest == null)
                val editorWrite = Regex("editor_update elapsed_ms=(\\d+) text=${Regex.escape(prefix)}(.+) ${Regex.escape(suffix)}")
                DictationRecognition.observeFinalTailForTest = { _, _ -> }
                try {
                    for ((name, audio, reference) in cases) {
                        val referenceWords = reference.wordsOnly()
                        val since = System.currentTimeMillis()
                        val started = SystemClock.elapsedRealtime()
                        record(name, audio, stopLabel, matches = { " country can do for you " in it },
                            matchesFinal = { it.trim() == referenceWords },
                            routedReference = referenceWords, diagnosePreview = true,
                            routingLogAfterEnd = "final model=$englishModel language=en")
                        if (auditEditorUpdates) {
                            val expectedWords = referenceWords.count { it == ' ' } + 1
                            val observedWords = withContext(Dispatchers.IO) {
                                val log = automation.executeShellCommand("logcat -d -b main -v raw -s SeliaSpeakQA:I")
                                ParcelFileDescriptor.AutoCloseInputStream(log).bufferedReader().use { reader ->
                                    reader.lineSequence().mapNotNull(editorWrite::matchEntire)
                                        .filter { it.groupValues[1].toLong() >= started }
                                        .map { it.groupValues[2].wordsOnly() }
                                        .filter(String::isNotEmpty).maxOfOrNull { it.count { char -> char == ' ' } + 1 }
                                }
                            }
                            check(observedWords == expectedWords) { "$name editor wrote up to $observedWords words, expected $expectedWords" }
                            Log.i("SeliaSpeakQA", "english_tail_writes fixture=$name max_words=$observedWords")
                        }
                        if (tailAudit == "configured" && !rejectedNoiseRoute) {
                            rejectedNoiseRoute = automation.awaitRoutingLog(since, "late route rejected: no confirmed speech",
                                required = false, timeoutMs = 800)
                        }
                    }
                } finally {
                    DictationRecognition.observeFinalTailForTest = null
                }
                check(routedMismatches.isEmpty()) { "Unexpected English tail results: $routedMismatches" }
                check(tailAudit != "configured" || rejectedNoiseRoute) { "Noise never produced a competing route to reject" }
                return
            }
            val insertedDuringSilence = java.util.concurrent.atomic.AtomicBoolean()
            automation.setOnAccessibilityEventListener { event ->
                if (event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED && event.packageName == context.packageName &&
                    event.text.any { it.startsWith(prefix) && it.endsWith(" $suffix") && it.toString() != original }) {
                    insertedDuringSilence.set(true)
                }
            }
            try {
                record("english_silence", FloatArray(4 * AudioCapture.SAMPLE_RATE), stopLabel, matches = { false },
                    previewExpected = false, expectNoText = true)
                check(!insertedDuringSilence.get()) { "A transient preview appeared before speech" }
            } finally {
                automation.setOnAccessibilityEventListener(null)
            }
            val controls = listOf(
                Triple("parakeet-en.wav", PARAKEET_ENGLISH_SHA256, LOOPBACK_ENGLISH_REFERENCE),
                Triple("en-traffic.wav", "90a8eba6c057eb30b573922d95c303f2d276ba8f7501bbb1f64711a5f00946b6",
                    "Unfortunately, studying traffic flow is difficult because driver behavior cannot be predicted with one-hundred percent certainty."),
                Triple("en-research.wav", "eecacd023023857f4a8fb8b86a5815a06c972ac49584d34fec14d71640a9c684",
                    "Twentieth century research has shown that there are two pools of genetic variation: hidden and expressed."),
            )
            val comparison = checkNotNull(ModelCatalog.byId("parakeet-tdt-v2-int8"))
            val recognizer = DictationRecognition(context)
            for ((file, hash, text) in controls) {
                val fixture = pinnedFixture(context, file, hash)
                // This FLEURS input peaks below −45 dBFS at its source level.
                val samples = if (file == "en-research.wav") FloatArray(fixture.size) { fixture[it] * 80f } else fixture
                val chunks = java.util.concurrent.ConcurrentLinkedQueue<ShortArray>()
                val capture: (ShortArray) -> Unit = { chunks.add(it.copyOf()) }
                val before = System.currentTimeMillis()
                val reference = text.wordsOnly()
                check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, capture))
                try {
                    record(file, samples, stopLabel, matches = { false }, matchesFinal = { it.isNotBlank() },
                        routedReference = reference, previewExpected = false, diagnosePreview = true)
                } finally {
                    VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(capture, null)
                }
                val matched = automation.awaitRoutingLog(before, "final model=$englishModel language=en",
                    required = false, timeoutMs = 800)
                if (!matched) routedMismatches += "${file}_route"
                if (englishModel == comparison.id) continue
                val pcm = ShortArray(chunks.sumOf { it.size })
                var offset = 0
                for (chunk in chunks) {
                    chunk.copyInto(pcm, offset)
                    offset += chunk.size
                }
                val audio = pcm.normalizedPcm16()
                val bounds = SpeechGate().findSpeechRange(audio, AudioCapture.SAMPLE_RATE)
                if (bounds != null) {
                    DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
                        val started = SystemClock.elapsedRealtime()
                        val decoded = recognizer.recognizeBatch(RecognitionChoice(comparison, "en"), files::verify) {
                            CapturedSpeech(audio, bounds)
                        }
                        val result = checkNotNull(decoded.result)
                        Log.i("SeliaSpeakQA", "public_fixture_comparison fixture=$file model=${comparison.id} " +
                            "word_edits=${wordEdits(reference, result.text.wordsOnly())} " +
                            "batch_ms=${SystemClock.elapsedRealtime() - started} text=${result.text}")
                    }
                } else Log.i("SeliaSpeakQA", "public_fixture_comparison fixture=$file speech_admitted=false")
            }
            check(routedMismatches.isEmpty()) { "English dictation mismatches: $routedMismatches" }
        }

        suspend fun recordStreamingBilingual() {
            val (english, czech) = continuousBilingualFixtures(context)
            val cases = mutableListOf(
                Triple("nemotron_en_cs", english + czech, "$ENGLISH_REFERENCE $CZECH_REFERENCE"),
                Triple("nemotron_cs_en", czech + english, "$CZECH_REFERENCE $ENGLISH_REFERENCE"),
                Triple("nemotron_en", english, ENGLISH_REFERENCE),
                Triple("nemotron_cs", czech, CZECH_REFERENCE),
            )
            if (auditArguments.getString("nemotronHeldOut") == "true") {
                val (samples, transcript) = shortBilingualRecoveryFixture(context)
                cases.add(Triple("nemotron_held_out", samples, transcript))
            }
            for ((name, samples, transcript) in cases) {
                val reference = transcript.wordsOnly()
                record(name, samples, stopLabel, matches = { it.isNotBlank() }, previewExpected = false,
                    routedReference = reference, onPreviewWords = { words ->
                        Log.i("SeliaSpeakQA", "nemotron_live fixture=$name edits=${wordEdits(reference, words)}")
                    })
            }
            record("nemotron_silence", FloatArray(3 * AudioCapture.SAMPLE_RATE), stopLabel, matches = { false },
                previewExpected = false, expectNoText = true)
            check(routedMismatches.isEmpty()) { "Unexpected editor state: $routedMismatches" }
        }

        suspend fun recordParakeetBilingual() {
            val rate = AudioCapture.SAMPLE_RATE
            val unmatchedPause = auditArguments.getString("parakeetUnmatchedPause") == "true"
            val orukeetRecovery = auditArguments.getString("orukeetBlankRecovery") == "true"
            if (unmatchedPause || orukeetRecovery || auditArguments.getString("parakeetBlankRecovery") == "true") {
                check(replayRoutingAudio)
                val finalModel = if (orukeetRecovery) ModelCatalog.ORUKEET_MODEL_ID else ModelCatalog.PARAKEET_V3_MODEL_ID
                val (mixed, transcript) = if (unmatchedPause) {
                    val trim = SpeechGate(paddingMs = 20)
                    val english = trim.trim(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256), rate)
                    val clip = pinnedFixture(context, "cs-14629680071068666837.wav",
                        "b9c42a51d2035e9b89f8351e38c0f4bfa87238960d07ad9da08c7f86314aefb2")
                    val gain = minOf(CZECH_LOOPBACK_GAIN, 0.75f / clip.maxOf(::abs))
                    val czech = FloatArray(clip.size) { clip[it] * gain }
                    (english + FloatArray(rate) + czech + FloatArray(3 * rate / 2)) to
                        "$LOOPBACK_ENGLISH_REFERENCE pacient byl v Nigérii, kde se vyskytlo několik případů viru ebola."
                } else shortBilingualRecoveryFixture(context)
                val reference = transcript.wordsOnly()
                val preparedLog = "prepared model=$finalModel language=null"
                val cancelWarmOrukeet = orukeetRecovery && auditArguments.getString("cancelWarmOrukeet") == "true"
                if (cancelWarmOrukeet) {
                    record("orukeet_warm_cancel", mixed, cancelLabel, matches = String::isNotBlank, previewExpected = false,
                        routingLogBeforeEnd = preparedLog, onPreviewWords = {
                            val memory = ActivityManager.MemoryInfo()
                            context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
                            Log.i("SeliaSpeakQA", "orukeet_warm pss_kib=${Debug.getPss()} " +
                                "available_kib=${memory.availMem / 1024} low_memory=${memory.lowMemory}")
                        })
                }
                val failWarmDetector = orukeetRecovery && auditArguments.getString("failWarmDetector") == "true"
                val refuseDetection = AtomicBoolean()
                val detectorRefused = CompletableDeferred<Unit>()
                val preparedResult = AtomicReference<Boolean?>()
                val observed = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                check(DictationRecognition.observeBatchAudioForTest == null)
                check(DictationRecognition.observeFinalTailForTest == null)
                check(VoxLinguaDetector.observeScoresForTest == null)
                if (failWarmDetector) {
                    check(VoiceAccessibilityService.orukeetWarmupForTest.compareAndSet(null, preparedResult::set))
                    VoxLinguaDetector.observeScoresForTest = { _, _, _ ->
                        if (refuseDetection.getAndSet(false)) {
                            detectorRefused.complete(Unit)
                            error("Injected failure in the prepared language detector")
                        }
                    }
                }
                DictationRecognition.observeBatchAudioForTest = { choice, captured -> observed.complete(choice to captured) }
                if (auditEditorUpdates) DictationRecognition.observeFinalTailForTest = { _, _ -> }
                val logStart = System.currentTimeMillis()
                try {
                    val fixture = when {
                        unmatchedPause -> "parakeet_split_unmatched_pause"
                        orukeetRecovery -> "parakeet_split_orukeet_blank_recovery"
                        else -> "parakeet_split_blank_recovery"
                    }
                    val englishPreview = "built a wife i doorbell he said police as a body appeared to have been there for"
                    record(fixture, mixed, stopLabel, matches = { false },
                        previewExpected = false, routedReference = reference,
                        expectedPreviewWords = englishPreview.takeIf { orukeetRecovery },
                        routingLogBeforeEnd = preparedLog.takeIf { failWarmDetector },
                        onPreviewWords = if (failWarmDetector) { _ -> refuseDetection.set(true) } else null,
                        matchesFinal = { text ->
                            val words = text.trim()
                            if (unmatchedPause) words == reference
                            else if (orukeetRecovery) wordEdits(reference, words) <= 5
                            else "police" in words && words.endsWith("července") && wordEdits(reference, words) <= 11
                        },
                        routingLogAfterEnd = "final model=$finalModel language=null")
                } finally {
                    DictationRecognition.observeBatchAudioForTest = null
                    DictationRecognition.observeFinalTailForTest = null
                    if (failWarmDetector) {
                        VoxLinguaDetector.observeScoresForTest = null
                        VoiceAccessibilityService.orukeetWarmupForTest.set(null)
                    }
                }
                val (choice, captured) = withTimeout(5_000) { observed.await() }
                val pcm = publicFixturePcm16(mixed).normalizedPcm16()
                check(pcm.size <= captured.samples.size && pcm.indices.all { pcm[it] == captured.samples[it] })
                check(choice == RecognitionChoice(checkNotNull(ModelCatalog.byId(finalModel)), null))
                check(routedMismatches.isEmpty()) { "Bilingual recovery mismatches: $routedMismatches" }
                if (unmatchedPause) {
                    automation.awaitRoutingLog(logStart, "language pause sample=79360 before=en after=cs")
                    val recognition = DictationRecognition(context)
                    val english = checkNotNull(ModelCatalog.byId(checkNotNull(config.routes["en"])))
                    val preview = SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate,
                        requiresFinalLanguageCheck = true)
                    val labels = listOf("pl", "cs", "en").iterator()
                    val handoff = recognition.nativeWork.withLock {
                        checkNotNull(ModelRepository(context).acquireVerified(english)).use {
                            recognition.openSpeechModelNow(preview.choice).use { open ->
                                recognition.finishWithOpenModel(config, open, captured, "en", streamingPreview = preview,
                                    detectLanguage = {
                                        if (labels.hasNext()) labels.next()
                                        else throw LanguageDetectorException(IllegalStateException("Pause probe failed"))
                                    })
                            }
                        }
                    }
                    check(handoff.confirmedSwitch?.route ==
                        DictationRecognition.FinalRoute(choice, bilingualLanguages = "en" to "cs"))
                } else {
                    val model = if (orukeetRecovery) "Orukeet" else "Parakeet"
                    automation.awaitRoutingLog(logStart, "$model recovered blank transcript", matchPrefix = true)
                    if (failWarmDetector) {
                        check(detectorRefused.isCompleted)
                        check(preparedResult.get() == false) { "Stop must retry after the prepared detector fails" }
                    } else if (cancelWarmOrukeet) {
                        automation.awaitRoutingLog(logStart, "final VoxLingua with Orukeet open language=cs")
                    } else if (orukeetRecovery) {
                        val samples = captured.samples
                        val bounds = checkNotNull(SpeechGate().findCapturedSpeechRange(samples))
                        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                        val span = end - 2 * rate until end
                        val liveEnding = ConfirmedLiveEnding("cs", span, samples.copyOfRange(span.first, span.last + 1))
                        val english = checkNotNull(ModelCatalog.byId(checkNotNull(config.routes["en"])))
                        val preview = SessionRecognition(RecognitionChoice(english, "en"), null, 3 * rate,
                            requiresFinalLanguageCheck = true)
                        val recognition = DictationRecognition(context)
                        val repository = ModelRepository(context)
                        DictationModelFiles({ repository.acquireVerified(it, invalidateOnMismatch = false) }).use { files ->
                            suspend fun finish(ending: ConfirmedLiveEnding?): SessionRecognition =
                                recognition.finish(config, preview.copy(confirmedLiveEnding = ending), false, samples, bounds,
                                    verifyModel = { files.verify(it) }, detectLanguage = { "cs" }, previewLanguage = "en",
                                    retireLiveCleanup = {})
                            // Isolate the same final detector outcome with and without matching live evidence.
                            val blank = finish(null)
                            check(blank.choice == choice && checkNotNull(blank.result).text.isBlank())
                            val recoveryStart = System.currentTimeMillis()
                            val recovered = finish(liveEnding)
                            val words = checkNotNull(recovered.result).text.wordsOnly()
                            val edits = wordEdits(reference, words)
                            check(recovered.choice == choice && words.isNotEmpty() && edits <= 5) {
                                "Matching live evidence did not recover the Orukeet transcript: $edits edits"
                            }
                            automation.awaitRoutingLog(recoveryStart, "Orukeet recovered blank transcript", matchPrefix = true)
                            Log.i("SeliaSpeakQA", "orukeet_matched_ending_recovery samples=${samples.size} " +
                                "before=blank edits=$edits words=${reference.split(' ').size}")
                        }
                    }
                }
                return
            }
            val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
            val gain = 10f.pow(10f / 20f)
            val gapMs = auditArguments.getString("parakeetJunctionMs")?.toInt()
            val edge = auditArguments.getString("parakeetEdgeOverlay") == "true"
            val requireLiveBilingual = auditArguments.getString("requireLiveBilingual") == "true"
            val requireCzechFirstLive = auditArguments.getString("requireCzechFirstLive") == "true"
            val requireFastConformerPausePreview = auditArguments.getString("requireFastConformerPausePreview") == "true"
            val orukeetPauseHandoff = auditArguments.getString("orukeetPauseHandoff") == "true"
            val requireWarmPause = auditArguments.getString("requireWarmOrukeetPause") == "true"
            val interruptWarmup = auditArguments.getString("interruptOrukeetWarmup") == "true"
            val forceWarmEmptyEnding = auditArguments.getString("forceWarmEmptyEnding") == "true"
            require(!requireWarmPause || orukeetPauseHandoff)
            require(!(interruptWarmup && forceWarmEmptyEnding))
            require(!interruptWarmup && !forceWarmEmptyEnding || requireWarmPause && requireFastConformerPausePreview && replayRoutingAudio)
            class WarmupGate {
                val entered = CompletableDeferred<Unit>()
                val release = CountDownLatch(1)

                fun beforeOpen() {
                    check(entered.complete(Unit))
                    check(release.await(15, TimeUnit.SECONDS)) { "Orukeet was not released after the editor action" }
                }

                suspend fun awaitOpen() { withTimeout(5_000) { entered.await() } }
            }
            val fallback = if (orukeetPauseHandoff) ModelCatalog.ORUKEET_MODEL_ID else ModelCatalog.PARAKEET_V3_MODEL_ID
            check(SpeakSettings.automaticFallbackModel(config)?.id == fallback)
            val causalAudit = auditArguments.getString("parakeetCausalPreviewAudit") == "true"
            val cachedAudit = auditArguments.getString("parakeetCachedOpeningAudit") == "true"
            val seamAudit = auditArguments.getString("parakeetAcousticSeamAudit") == "true"
            val replayAudit = auditArguments.getString("parakeetAcousticReplayAudit") == "true"
            val checkContinuousGuard = auditArguments.getString("zipformerContinuousGuard") == "true"
            val warmContinuous = auditArguments.getString("warmContinuousParakeet")
            require(gapMs == null || gapMs in 0..1_000)
            require(!edge || gapMs == 0)
            require(!requireCzechFirstLive || !edge && !requireLiveBilingual)
            require(!causalAudit || edge && !replayRoutingAudio)
            require(!cachedAudit || causalAudit)
            require(!seamAudit || causalAudit)
            require(!replayAudit || edge && !replayRoutingAudio && !causalAudit && fallback == ModelCatalog.PARAKEET_V3_MODEL_ID)
            require(!checkContinuousGuard || edge && auditEditorUpdates)
            require(!requireFastConformerPausePreview || !edge && !requireCzechFirstLive && !requireLiveBilingual && auditEditorUpdates)
            require(warmContinuous == null || warmContinuous in setOf("timing", "cancel", "failure") &&
                checkContinuousGuard && replayRoutingAudio && !orukeetPauseHandoff)
            val originalCzech = FloatArray(rate * 88 / 10) { source[it] * gain }
            val originalEnglish = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
            val trim = SpeechGate(paddingMs = 20)
            val czech = if (gapMs == null) originalCzech else trim.trim(originalCzech, rate)
            val english = if (gapMs == null) originalEnglish else trim.trim(originalEnglish, rate)
            val gap = FloatArray(rate * (gapMs ?: 1_000) / 1_000)
            val compareCzechDecoder = auditArguments.getString("orukeetPauseDecoderAudit") == "true"
            require(!compareCzechDecoder || auditArguments.getString("orukeetPauseCaptureAudit") == "true")
            val freshPauseAudit = auditArguments.getString("orukeetPauseFreshAudit") == "true"
            require(!freshPauseAudit || auditArguments.getString("orukeetPauseCaptureAudit") == "true" &&
                !compareCzechDecoder && !replayRoutingAudio) { "The fresh pause audit uses the speaker and microphone" }
            if (auditArguments.getString("orukeetPauseCaptureAudit") == "true") {
                require(requireFastConformerPausePreview && orukeetPauseHandoff && gapMs == 1_000)
                val samples = english + gap + czech + FloatArray(rate * 3 / 2)
                val reference = "$LOOPBACK_ENGLISH_REFERENCE $czechReference"
                val expectedRoute = listOf(config.routes.getValue("en") to "en",
                    config.routes.getValue("cs") to "cs", ModelCatalog.ORUKEET_MODEL_ID to null)
                // The fresh audit repeats the mixed power fixture and its four verified models.
                val freshModels = if (freshPauseAudit) {
                    require(gain == CZECH_LOOPBACK_GAIN && config.routes["en"] == "zipformer-en-streaming" &&
                        config.routes["cs"] == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID &&
                        config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID) {
                        "The fresh pause audit requires the power run's Zipformer, VoxLingua and FastConformer routes"
                    }
                    Log.i("SeliaSpeakQA", "orukeet_pause_fresh playback_ms=${publicFixturePcm16(samples).size * 1_000L / rate}")
                    (expectedRoute.map { it.first } + ModelCatalog.VOXLINGUA_MODEL_ID).map { requireNotNull(ModelCatalog.byId(it)) }
                } else null
                val takes = if (replayRoutingAudio) 2 else if (compareCzechDecoder || freshModels != null) 6 else 4
                var comparableTakes = 0
                val unverifiedTakes = mutableListOf<Int>()
                for (take in 0 until takes) {
                    val fixture = "orukeet_pause_audit_${take + 1}"
                    val stop = freshModels?.let(::OrukeetPauseStop)
                    auditRoutedCzechEnding(context, take + 1, reference, replayModel = null,
                        onCzechComparison = if (compareCzechDecoder) { { comparableTakes++ } } else null,
                        onProductionReplay = if (stop != null) { words, clauses -> stop.replay = words to clauses } else null,
                        alignPause = { audio -> alignedAcousticFixtureCut(samples, english.size + gap.size / 2, audio) }) { observe ->
                        val choices = ConcurrentLinkedQueue<Pair<String, String?>>()
                        check(DictationRecognition.observeRoutedRecognitionChoiceForTest == null)
                        DictationRecognition.observeRoutedRecognitionChoiceForTest = { choice ->
                            choices.add(choice.model.id to choice.language)
                        }
                        try {
                            val editorTake: suspend () -> Unit = {
                                record(fixture, samples, stopLabel, matches = { false },
                                    matchesFinal = { words -> words.trim().startsWith("$LOOPBACK_ENGLISH_REFERENCE ") &&
                                        wordEdits(reference, words.trim()) <= 2 }, previewExpected = false,
                                    routedReference = reference,
                                    onPreviewWords = if (stop != null) { words ->
                                        stop.stopAt = SystemClock.elapsedRealtime()
                                        stop.preview = words
                                    } else null,
                                    onCommittedWords = if (stop != null) { words ->
                                        stop.committed = words
                                        observe(words)
                                    } else observe)
                            }
                            if (stop == null) editorTake() else observeOrukeetPauseStop(context, automation, stop, editorTake)
                        } finally {
                            DictationRecognition.observeRoutedRecognitionChoiceForTest = null
                        }
                        Log.i("SeliaSpeakQA", "orukeet_pause_capture round=${take + 1} route=$choices")
                        if (choices.toList() != expectedRoute) routedMismatches += "${fixture}_route"
                    }
                    if (stop != null) {
                        if (!auditOrukeetPauseStop(context, take + 1, reference, stop)) unverifiedTakes += take + 1
                        // Report the first bad take after its diagnostics.
                        if (routedMismatches.isNotEmpty() || unverifiedTakes.isNotEmpty()) break
                    }
                }
                if (compareCzechDecoder) {
                    Log.i("SeliaSpeakQA", "orukeet_pause_decoder comparable_takes=$comparableTakes total_takes=$takes")
                    check(comparableTakes == takes) { "Incomplete Czech decoder audit: $comparableTakes of $takes takes were comparable" }
                }
                if (freshModels != null) {
                    Log.i("SeliaSpeakQA", "orukeet_pause_fresh_result mismatches=$routedMismatches unverified_takes=$unverifiedTakes")
                }
                check(unverifiedTakes.isEmpty()) { "Takes $unverifiedTakes did not fully verify the four selected models" }
                check(routedMismatches.isEmpty()) { "Mixed editor accuracy failed for $routedMismatches" }
                return
            }
            val missingLiveBilingual = mutableListOf<String>()
            val compareLive = requireLiveBilingual || requireCzechFirstLive || requireFastConformerPausePreview
            for (czechFirst in if (checkContinuousGuard || requireFastConformerPausePreview) listOf(false) else listOf(true, false)) {
                val mixed = if (czechFirst) czech + gap + english else english + gap + czech
                // Leave time for an end-of-phrase pause before observing Stop.
                val samples = if (compareLive && !edge) mixed + FloatArray(rate * 3 / 2) else mixed
                val expectBilingual = requireLiveBilingual || czechFirst && requireCzechFirstLive || requireFastConformerPausePreview
                val reference = if (czechFirst) "$czechReference $LOOPBACK_ENGLISH_REFERENCE"
                    else "$LOOPBACK_ENGLISH_REFERENCE $czechReference"
                val fixture = "parakeet_split_${if (czechFirst) "cs_en" else "en_cs"}"
                val previewEdits = if (requireFastConformerPausePreview && replayRoutingAudio) 0 else 2
                val preparedLog = "prepared model=$fallback language=null"
                if (warmContinuous == "cancel") {
                    record("${fixture}_cancel", samples, cancelLabel,
                        matches = { it.trim() == LOOPBACK_ENGLISH_REFERENCE }, previewExpected = true,
                        expectedPreviewWords = LOOPBACK_ENGLISH_REFERENCE, routingLogBeforeEnd = preparedLog)
                    Log.i("SeliaSpeakQA", "prepared_parakeet_cancel original_editor_restored=true")
                }
                val failDetector = warmContinuous == "failure"
                val failProbeAfter = AtomicInteger()
                val failedProbe = AtomicBoolean()
                val retriedRoute = AtomicBoolean()
                var previewDeadline = 0L
                val observePreview: ((String) -> Unit)? = if (expectBilingual || causalAudit || checkContinuousGuard) {
                    { words ->
                        previewDeadline = SystemClock.elapsedRealtime()
                        if (expectBilingual && wordEdits(reference, words) > previewEdits) missingLiveBilingual += fixture
                        if (requireFastConformerPausePreview && !words.startsWith("$LOOPBACK_ENGLISH_REFERENCE ")) {
                            missingLiveBilingual += "incomplete_or_wrong_english_opening"
                        }
                        if (checkContinuousGuard && words != LOOPBACK_ENGLISH_REFERENCE) {
                            missingLiveBilingual += "incomplete_or_wrong_english_opening"
                        }
                        if (failDetector) failProbeAfter.set(2)
                    }
                } else null
                val before = System.currentTimeMillis()
                val capture = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                val finalDecodes = AtomicInteger()
                val preparedResult = AtomicBoolean()
                val stopGate = if (interruptWarmup) WarmupGate() else null
                val endingRetrySpan = AtomicReference<IntRange?>()
                val reusedLivePause = AtomicBoolean()
                val forcedEmpty = AtomicReference<IntRange?>()
                var committed: String? = null
                val observePause = orukeetPauseHandoff && replayRoutingAudio
                val observeFinal = causalAudit || checkContinuousGuard || requireFastConformerPausePreview || replayAudit
                val observeWarmup = requireWarmPause || warmContinuous != null
                val arrivals = ConcurrentLinkedQueue<Pair<Int, Long>>()
                var received = 0
                val observeChunk: (ShortArray) -> Unit = { chunk ->
                    received += chunk.size
                    arrivals.add(received to SystemClock.elapsedRealtime())
                }
                if (causalAudit) {
                    check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, observeChunk))
                }
                if (observeFinal) {
                    check(DictationRecognition.observeBatchAudioForTest == null)
                    DictationRecognition.observeBatchAudioForTest = { choice, speech ->
                        finalDecodes.incrementAndGet()
                        capture.complete(choice to speech)
                    }
                }
                if (observeWarmup) {
                    check(DictationRecognition.observeFinalTailForTest == null)
                    DictationRecognition.observeFinalTailForTest = { _, _ -> }
                    check(VoiceAccessibilityService.orukeetWarmupForTest.compareAndSet(null) { decoded ->
                        preparedResult.set(decoded)
                        if (!decoded) stopGate?.beforeOpen()
                    })
                }
                if (failDetector) {
                    check(VoxLinguaDetector.observeScoresForTest == null)
                    check(DictationRecognition.observePreparedParakeetRetryForTest == null)
                    DictationRecognition.observePreparedParakeetRetryForTest = { retriedRoute.set(true) }
                    VoxLinguaDetector.observeScoresForTest = { _, _, _ ->
                        if (failProbeAfter.get() > 0 && failProbeAfter.decrementAndGet() == 0) {
                            failedProbe.set(true)
                            error("Injected failure in the later prepared language check")
                        }
                    }
                }
                if (observePause) {
                    check(DictationRecognition.observeConfirmedPauseForTest == null)
                    DictationRecognition.observeConfirmedPauseForTest = { _, retry, reusedLive ->
                        endingRetrySpan.set(retry)
                        reusedLivePause.set(reusedLive)
                    }
                }
                if (forceWarmEmptyEnding) {
                    check(LocalRecognizer.forceLastOrukeetClauseBlankForTest == null)
                    LocalRecognizer.forceLastOrukeetClauseBlankForTest = { range -> forcedEmpty.compareAndSet(null, range) }
                }
                try {
                    record(fixture, samples, stopLabel,
                        matches = { false }, matchesFinal = {
                            if (edge || compareLive) wordEdits(reference, it.trim()) <= 2 else it.trim() == reference
                        }, previewExpected = false, routedReference = reference,
                        expectedPreviewWords = LOOPBACK_ENGLISH_REFERENCE.takeIf { !czechFirst && !expectBilingual && gapMs == null },
                        onPreviewWords = observePreview, routingLogBeforeEnd = preparedLog.takeIf { failDetector },
                        awaitBeforeEnd = stopGate?.let { it::awaitOpen },
                        awaitAfterEnd = stopGate?.let { gate -> {
                            automation.awaitControl(processingLabel, timeoutMs = 5_000)
                            Log.i("SeliaSpeakQA", "orukeet_warm_interruption action=stop processing_before_open=true")
                            gate.release.countDown()
                        } },
                        onCommittedWords = if (replayAudit || forceWarmEmptyEnding) { words -> committed = words } else null)
                } finally {
                    stopGate?.release?.countDown()
                    if (causalAudit) {
                        VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(observeChunk, null)
                    }
                    if (observeFinal) {
                        DictationRecognition.observeBatchAudioForTest = null
                    }
                    if (observeWarmup) {
                        DictationRecognition.observeFinalTailForTest = null
                        VoiceAccessibilityService.orukeetWarmupForTest.set(null)
                    }
                    if (failDetector) {
                        VoxLinguaDetector.observeScoresForTest = null
                        DictationRecognition.observePreparedParakeetRetryForTest = null
                    }
                    if (observePause) DictationRecognition.observeConfirmedPauseForTest = null
                    if (forceWarmEmptyEnding) LocalRecognizer.forceLastOrukeetClauseBlankForTest = null
                }
                if (replayAudit) {
                    val (choice, speech) = withTimeout(5_000) { capture.await() }
                    check(choice.model.id == ModelCatalog.PARAKEET_V3_MODEL_ID && choice.language == null)
                    val cut = alignedAcousticFixtureCut(mixed, if (czechFirst) czech.size else english.size, speech.samples)
                    auditParakeetCapture(context, fixture, choice, speech, reference, checkNotNull(committed), cut)
                }
                if (causalAudit) {
                    val (choice, speech) = withTimeout(5_000) { capture.await() }
                    check(choice.model.id == ModelCatalog.PARAKEET_V3_MODEL_ID)
                    auditCausalParakeetPreview(context, config, choice, speech, arrivals.toList(),
                        previewDeadline, fixture, if (czechFirst) "cs" else "en", reference,
                        (if (czechFirst) czech.size else english.size).takeIf { cachedAudit }, seamAudit)
                }
                if (checkContinuousGuard || requireFastConformerPausePreview) {
                    val (choice, speech) = withTimeout(5_000) { capture.await() }
                    check(choice.model.id == fallback && choice.language == null)
                    if (requireWarmPause) {
                        check(preparedResult.get()) { "Stop should use the result from the prepared Orukeet" }
                        check(finalDecodes.get() == 1) { "A prepared Orukeet capture should decode once" }
                        if (replayRoutingAudio) check(endingRetrySpan.get() != null) {
                            "The confirmed pause should retain its empty ending retry"
                        }
                    }
                    if (forceWarmEmptyEnding) {
                        assertWarmEndingRetry(context, automation, before, speech, forcedEmpty.get(), endingRetrySpan.get(),
                            czechReference, committed)
                    }
                    if (warmContinuous != null) {
                        check(finalDecodes.get() == 1) { "Expected one final recognition call" }
                        check(preparedResult.get() == !failDetector) { "Unexpected use of the prepared Parakeet" }
                        if (failDetector) {
                            check(failedProbe.get()) { "The later prepared detector did not fail" }
                            check(retriedRoute.get()) { "The failure did not reach the cold routing retry" }
                        }
                        Log.i("SeliaSpeakQA", "continuous_parakeet prepared=${preparedResult.get()} " +
                            "cold_retry=${failedProbe.get()} final_calls=${finalDecodes.get()}")
                    }
                    if (requireFastConformerPausePreview && replayRoutingAudio) {
                        val pcm = publicFixturePcm16(samples).normalizedPcm16()
                        check(pcm.size <= speech.samples.size && pcm.indices.all { pcm[it] == speech.samples[it] })
                        if (orukeetPauseHandoff) check(reusedLivePause.get()) {
                            "The final route should use the matching live Czech ending"
                        }
                    }
                } else if (routedMismatches.isEmpty()) {
                    val recoveredEdge = "Parakeet recovered ${if (czechFirst) "ending" else "opening"}"
                    val acousticEdge = edge && !replayRoutingAudio
                    val evidence = when {
                        acousticEdge -> {
                            val opening = if (czechFirst) "cs" else "en"
                            val ending = if (czechFirst) "en" else "cs"
                            "Parakeet language edges before=$opening after=$ending"
                        }
                        edge -> recoveredEdge
                        else -> "Parakeet language pause"
                    }
                    automation.awaitRoutingLog(before, evidence, matchPrefix = true,
                        alternative = recoveredEdge.takeIf { compareLive && !edge })
                    val model = "final model=${ModelCatalog.PARAKEET_V3_MODEL_ID}"
                    if (acousticEdge) automation.awaitRoutingLog(before, "$model language=null")
                    else automation.awaitRoutingLog(before, model, matchPrefix = true)
                }
                if ((czechFirst && requireCzechFirstLive || requireFastConformerPausePreview) && missingLiveBilingual.isEmpty()) {
                    val warming = CompletableDeferred<Unit>()
                    val cancelGate = if (interruptWarmup) WarmupGate() else null
                    val cancelledDecodes = AtomicInteger()
                    val cancellationLogStart = if (cancelGate != null) System.currentTimeMillis() else 0L
                    if (requireWarmPause) check(VoiceAccessibilityService.orukeetWarmupForTest.compareAndSet(null) { decoded ->
                        if (!decoded) {
                            warming.complete(Unit)
                            cancelGate?.beforeOpen()
                        }
                    })
                    if (cancelGate != null) {
                        check(DictationRecognition.observeBatchAudioForTest == null)
                        DictationRecognition.observeBatchAudioForTest = { _, _ -> cancelledDecodes.incrementAndGet() }
                    }
                    try {
                        record("${fixture}_cancel", samples, cancelLabel,
                            matches = { wordEdits(reference, it.trim()) <= previewEdits }, previewExpected = true,
                            onPreviewWords = { check(wordEdits(reference, it) <= previewEdits) },
                            awaitAfterEnd = cancelGate?.let { gate -> {
                                withTimeout(5_000) {
                                    while (automation.windows.focusedTestEditor(context.packageName)?.let(::restored) != true) {
                                        delay(100)
                                    }
                                }
                                Log.i("SeliaSpeakQA", "orukeet_warm_interruption action=cancel editor_restored_before_open=true")
                                gate.release.countDown()
                            } },
                            awaitBeforeEnd = cancelGate?.let { it::awaitOpen }
                                ?: if (requireWarmPause) { { withTimeout(5_000) { warming.await() } } } else null)
                    } finally {
                        cancelGate?.release?.countDown()
                        if (requireWarmPause) VoiceAccessibilityService.orukeetWarmupForTest.set(null)
                        if (cancelGate != null) DictationRecognition.observeBatchAudioForTest = null
                    }
                    check(cancelledDecodes.get() == 0) { "A cancelled recording continued into final decoding" }
                    if (cancelGate != null) {
                        check(!automation.awaitRoutingLog(cancellationLogStart,
                            "opening model=$fallback after live language change", timeoutMs = 500, required = false)) {
                            "The cancelled recording entered the Orukeet open"
                        }
                        Log.i("SeliaSpeakQA", "orukeet_warm_interruption action=cancel open_skipped=true")
                    }
                    Log.i("SeliaSpeakQA", "parakeet_bilingual_cancel original_text_and_caret=true")
                }
            }
            if (edge || compareLive) {
                val czechModel = checkNotNull(config.routes["cs"])
                val control = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                var committed: String? = null
                check(DictationRecognition.observeBatchAudioForTest == null)
                DictationRecognition.observeBatchAudioForTest = { choice, captured -> control.complete(choice to captured) }
                try {
                    record("parakeet_edge_control_cs", czech, stopLabel, matches = { false },
                        matchesFinal = { it.isNotBlank() }, previewExpected = false,
                        routedReference = czechReference, onCommittedWords = { committed = it },
                        routingLogAfterEnd = "final model=$czechModel language=cs")
                } finally {
                    DictationRecognition.observeBatchAudioForTest = null
                }
                val (choice, captured) = withTimeout(5_000) { control.await() }
                check(choice.model.id == czechModel && choice.language == "cs")
                DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
                    val replay = DictationRecognition(context).recognizeBatch(choice, files::verify) { captured }
                    check(checkNotNull(replay.result).text.wordsOnly() == committed) {
                        "The Czech control must match the ordinary decode of the same captured PCM"
                    }
                }
                Log.i("SeliaSpeakQA", "parakeet_edge_control_cs identical_pcm_and_words=true undo_restored=true")
                if (replayAudit) {
                    auditParakeetCapture(context, "parakeet_edge_control_cs", choice, captured, czechReference,
                        checkNotNull(committed))
                }
                record("parakeet_edge_control_en", english, stopLabel, matches = { false },
                    matchesFinal = { wordEdits(LOOPBACK_ENGLISH_REFERENCE, it.trim()) <= 2 }, previewExpected = false,
                    routedReference = LOOPBACK_ENGLISH_REFERENCE,
                    routingLogAfterEnd = "final model=zipformer-en-streaming language=en")
                if (auditEditorUpdates) {
                    val reference = List(3) { LOOPBACK_ENGLISH_REFERENCE }.joinToString(" ")
                    record("parakeet_edge_control_en_long", english + english + english, stopLabel, matches = { false },
                        matchesFinal = { wordEdits(reference, it.trim()) <= 2 }, previewExpected = false,
                        routedReference = reference, routingLogAfterEnd = "final model=zipformer-en-streaming language=en",
                        onPreviewWords = if (checkContinuousGuard) {
                            { words -> check(wordEdits(reference, words) <= 6) { "The English preview fell behind" } }
                        } else null)
                }
                if (checkContinuousGuard || requireFastConformerPausePreview) {
                    val seed = kotlin.random.Random(42)
                    val noise = FloatArray(3 * rate) { (seed.nextFloat() * 2f - 1f) * 0.045f }
                    val reference = "$LOOPBACK_ENGLISH_REFERENCE $LOOPBACK_ENGLISH_REFERENCE"
                    record("parakeet_edge_control_en_noise",
                        english + FloatArray(rate / 2) + english + FloatArray(4 * rate) + noise, stopLabel,
                        matches = { false }, matchesFinal = { it.trim() == reference }, previewExpected = false,
                        routedReference = reference, routingLogAfterEnd = "final model=zipformer-en-streaming language=en",
                        onPreviewWords = if (requireFastConformerPausePreview) {
                            { words -> check(reference.startsWith(words)) { "Unexpected words after the English speech" } }
                        } else null)
                }
            }
            if (seamAudit) {
                auditMonolingualSeams(context, config, "cs", czech + czech)
                auditMonolingualSeams(context, config, "en", english + english + english)
            }
            check(routedMismatches.isEmpty()) { "Bilingual Parakeet transcript mismatches: $routedMismatches" }
            check(missingLiveBilingual.isEmpty()) { "Both languages must appear before Stop: $missingLiveBilingual" }
        }

        suspend fun recordCorpus() {
            if (auditArguments.getString("routedEnglishFinalLongControl") == "true") {
                require(englishFinal != null && replayRoutingAudio)
                val rate = AudioCapture.SAMPLE_RATE
                val quote = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                val reference = "$LOOPBACK_ENGLISH_REFERENCE $LOOPBACK_ENGLISH_REFERENCE"
                val finalModel = if (englishFinal == "parakeet") ModelCatalog.PARAKEET_V2_MODEL_ID
                    else config.routes.getValue("en")
                record("english_final_long", quote + FloatArray(rate / 2) + quote + FloatArray(rate * 2),
                    stopLabel, matches = String::isNotBlank, previewExpected = false, routedReference = reference,
                    routingLogAfterEnd = "final model=$finalModel language=en",
                    onPreviewWords = { check(it.isNotBlank()) { "No English text was visible before Stop" } },
                    onCommittedWords = { Log.i("SeliaSpeakQA", "public_fixture_text fixture=english_final_long text=$it") })
                record("english_silence", FloatArray(rate * 4), stopLabel, matches = { false },
                    previewExpected = false, expectNoText = true)
                check(routedMismatches.isEmpty()) { "The English final model did not commit: $routedMismatches" }
                return
            }
            val shortCorpus = auditArguments.getString("routedShortCorpus") == "true"
            val cases = if (shortCorpus) loadPinnedShortRoutingCases(File(context.filesDir, "short-full-routing"))
                else loadPinnedBilingualCases(File(context.filesDir, "asr-benchmark"))
            val alternating = cases.filter { it.language == "en" }.zip(cases.filter { it.language == "cs" })
            val ordered = alternating.flatMap { (english, czech) -> listOf(english, czech) }
            val requested = auditArguments.getString("routedCorpusFixtures")?.split(',')
            val fixtures = if (requested == null) ordered else ordered.filter { it.name in requested }
            require(fixtures.isNotEmpty() && (requested == null || fixtures.size == requested.size)) {
                "routedCorpusFixtures must list distinct filenames from the pinned manifest"
            }
            val cancelPreparedParakeet = auditArguments.getString("routedParakeetCancel") == "true"
            val auditPreparedReplay = auditArguments.getString("routedPreparedReplayAudit") == "true"
            require(!auditPreparedReplay || !cancelPreparedParakeet && fixtures.size == 1)
            if (cancelPreparedParakeet) {
                require(ModelCatalog.supportsRoutedParakeetPreparation(config.routes[fixtures.first().language]))
            }
            val recordings = if (auditPreparedReplay) List(3) { fixtures.single() } else fixtures
            for ((index, case) in recordings.withIndex()) {
                val peak = case.samples.maxOf { kotlin.math.abs(it) }
                require(peak > 0f)
                val gain = minOf(10f.pow(10f / 20f), 0.75f / peak)
                val audio = FloatArray(case.samples.size) { case.samples[it] * gain }
                val playback = if (englishFinal != null) audio + FloatArray(AudioCapture.SAMPLE_RATE * 2) else audio
                val model = config.routes.getValue(case.language)
                val finalModel = if (englishFinal == "parakeet" && case.language == "en") ModelCatalog.PARAKEET_V2_MODEL_ID
                    else model
                if (cancelPreparedParakeet && index == 0) {
                    record("prepared_parakeet_cancel", audio, cancelLabel, matches = String::isNotBlank, previewExpected = false,
                        routingLogBeforeEnd = "prepared model=$model language=${case.language}")
                    Log.i("SeliaSpeakQA", "prepared_parakeet_cancel original_editor_restored=true")
                }
                val captured = if (auditPreparedReplay) CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>() else null
                var committed: String? = null
                if (captured != null) {
                    check(DictationRecognition.observeBatchAudioForTest == null)
                    DictationRecognition.observeBatchAudioForTest = { choice, speech -> captured.complete(choice to speech) }
                }
                try {
                    record(case.name, playback, stopLabel, matches = String::isNotBlank, previewExpected = false,
                        routedReference = case.reference.joinToString(" "),
                        routingLogAfterEnd = "final model=$finalModel language=${case.language}",
                        onCommittedWords = if (shortCorpus || captured != null) { words ->
                            committed = words
                            if (shortCorpus) Log.i("SeliaSpeakQA", "public_fixture_text fixture=${case.name} text=$words")
                        } else null)
                } finally {
                    if (captured != null) DictationRecognition.observeBatchAudioForTest = null
                }
                if (captured != null) {
                    val (choice, speech) = withTimeout(5_000) { captured.await() }
                    val recognition = DictationRecognition(context)
                    DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
                        val fresh = checkNotNull(recognition.recognizeBatch(choice, files::verify) { speech }.result).text
                        val matches = fresh.wordsOnly() == committed.orEmpty()
                        Log.i("SeliaSpeakQA", "prepared_parakeet_replay fixture=${case.name} index=$index model=${choice.model.id} " +
                            "editor_committed=${committed != null} fresh_chars=${fresh.length} editor_words_match=$matches")
                        check(matches) { "A fresh recognizer disagreed with the editor on identical captured samples" }
                    }
                }
            }
            check(routedMismatches.isEmpty()) { "Routed corpus missed assignments or insertions: $routedMismatches" }
        }

        suspend fun recordUnpreviewedHandoffs() {
            check(config.routingFallbackOnLanguageChange)
            check(config.routes["cs"] == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID)
            val rate = AudioCapture.SAMPLE_RATE
            val gap = FloatArray(rate * 13 / 10)
            val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
            val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
                val gain = 10f.pow(10f / 20f)
                for (index in indices) this[index] *= gain
            }
            val retryTail = auditArguments.getString("tailRetryWithoutPreview") == "true"
            val retryShort = auditArguments.getString("shortUnassignedHandoff") == "true"
            val completeEnding = auditArguments.getString("completeShortEndingEditor")
            if (completeEnding != null) {
                val directory = File(context.filesDir, "short-full-routing")
                val digest = checkNotNull(auditArguments.getString("completeShortEndingsSha256"))
                check(sha256(File(directory, "cases.tsv")) == digest)
                val ending = loadCases(directory, listOf("cs", "en", "sk", "sl").associateWith { 6 })
                    .single { it.name == completeEnding && it.language == "cs" }
                val baseline = auditArguments.getString("completeShortEndingBaseline") == "true"
                val trimmedTail = auditArguments.getString("completeShortEndingTrimmedTail") == "true"
                val shortOpening = trimmedTail || auditArguments.getString("completeShortEndingShortOpening") == "true"
                val auditPause = auditArguments.getString("completeShortEndingAuditPause") == "true"
                val requireRescue = auditArguments.getString("completeShortEndingRescue") == "true"
                val compareLiveProof = auditArguments.getString("completeShortEndingCompareLiveProof") == "true"
                val compareRestoredOnset = auditArguments.getString("completeShortEndingCompareRestoredOnset") == "true"
                require(!auditPause || trimmedTail)
                require(!requireRescue || auditPause)
                require(!compareLiveProof || auditPause && config.livePreview && !baseline)
                require(!compareRestoredOnset || auditPause && !config.livePreview && !baseline)
                require(!trimmedTail || completeEnding == "cs-6672510053332439564.wav")
                val boost = minOf(CZECH_LOOPBACK_GAIN, 0.75f / ending.samples.maxOf(::abs))
                val gain = when {
                    shortOpening -> 10f.pow(-3f / 20f)
                    auditArguments.getString("completeShortEndingUnity") == "true" -> 1f
                    else -> boost
                }
                val separation = FloatArray(rate / 2)
                val opening = List(if (shortOpening) 2 else 3) { LOOPBACK_ENGLISH_REFERENCE }.joinToString(" ")
                val openingAudio = english + separation + english +
                    if (shortOpening) FloatArray(rate * 690 / 1_000) else separation + english + separation
                val onsetGap = if (compareRestoredOnset) rate / 25 else 0
                val playback = openingAudio + FloatArray(onsetGap) + FloatArray(ending.samples.size) { ending.samples[it] * gain }
                val reference = "$opening ${ending.reference.joinToString(" ")}"
                val route = if (baseline) "zipformer-en-streaming language=en" else "${ModelCatalog.ORUKEET_MODEL_ID} language=null"
                if (compareLiveProof || compareRestoredOnset || requireRescue && !config.livePreview) {
                    val seed = kotlin.random.Random(42)
                    val noise = FloatArray(3 * rate) { (seed.nextFloat() * 2f - 1f) * 0.045f }
                    val noiseCase = if (compareLiveProof) "matching_live_english_noise" else "short_ending_english_noise"
                    record(noiseCase, english + separation + english + FloatArray(4 * rate) + noise, stopLabel,
                        matches = { " country can do for you " in it }, matchesFinal = { it.trim() == opening },
                        previewExpected = config.livePreview,
                        routedReference = opening, routingLogAfterEnd = "final model=${config.routes.getValue("en")} language=en")
                    check(routedMismatches.isEmpty()) { "English with trailing noise changed routes or words" }
                }
                val recordingStart = System.currentTimeMillis()
                val captured = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                val paused = AtomicReference<Pair<Int, IntRange?>?>()
                val nativeClauses = ConcurrentLinkedQueue<Pair<IntRange, Boolean>>()
                var inserted: String? = null
                check(DictationRecognition.observeBatchAudioForTest == null)
                if (!baseline || auditPause) {
                    DictationRecognition.observeBatchAudioForTest = { choice, audio -> captured.complete(choice to audio) }
                }
                if (auditPause || !baseline && config.livePreview) {
                    DictationRecognition.observeConfirmedPauseForTest = { pause, range, _ -> paused.set(pause to range) }
                    LocalRecognizer.observeOrukeetClauseForTest = { range, empty -> nativeClauses.add(range to empty) }
                }
                try {
                    record("complete_$completeEnding", playback, stopLabel,
                        matches = { " country can do for you " in it },
                        matchesFinal = { words ->
                            if (baseline || auditPause) words.isNotBlank() else words.trim().startsWith(opening) &&
                                wordEdits(reference, words.trim()) <= 3
                        }, previewExpected = config.livePreview, expectedPreviewWords = "".takeUnless { config.livePreview },
                        routedReference = reference,
                        routingLogBeforeEnd = "preview model=zipformer-en-streaming language=en".takeIf { config.livePreview },
                        routingLogAfterEnd = "final model=$route".takeUnless { auditPause }, onCommittedWords = { inserted = it })
                } finally {
                    DictationRecognition.observeBatchAudioForTest = null
                    DictationRecognition.observeConfirmedPauseForTest = null
                    LocalRecognizer.observeOrukeetClauseForTest = null
                }
                Log.i("SeliaSpeakQA", "complete_short_editor case=$completeEnding baseline=$baseline text=$inserted")
                check(routedMismatches.isEmpty()) { "Short complete ending did not reach the editor" }
                val pause = paused.get()
                val clauses = nativeClauses.toList()
                val (tail, empty) = clauses.lastOrNull() ?: (IntRange.EMPTY to false)
                val emptyConfirmedEnding = empty && clauses.dropLast(1).any { !it.second } &&
                    pause?.second?.let { it.last == tail.last && (tail.first == it.first || tail.first == pause.first) } == true
                suspend fun decodeEnding(speech: CapturedSpeech, files: DictationModelFiles): String {
                    val fast = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
                    files.verify(fast)
                    return DictationRecognition(context).openSpeechModel(RecognitionChoice(fast, "cs")).use { engine ->
                        engine.transcribe(speech.samples, splitOrukeetAtPauses = false, span = tail).text.wordsOnly()
                    }
                }
                if (auditPause) {
                    val (choice, speech) = withTimeout(5_000) { captured.await() }
                    val text = checkNotNull(inserted).trim()
                    Log.i("SeliaSpeakQA", "pause_decode case=$completeEnding route=${choice.model.id} " +
                        "editor_edits=${wordEdits(reference, text)} pause=$pause native=$clauses")
                    if (compareLiveProof) {
                        val matched = automation.awaitRoutingLog(recordingStart,
                            "confirmed late route from matching live samples language=cs", timeoutMs = 500, required = false)
                        val englishModel = checkNotNull(ModelCatalog.byId(config.routes["en"]))
                        val openingChoice = RecognitionChoice(englishModel, "en")
                        val gate = SpeechGate()
                        val bounds = checkNotNull(gate.findCapturedSpeechRange(speech.samples))
                        val end = minOf(bounds.audio.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                        val ending = checkNotNull(gate.findSpeechRange(speech.samples, rate, startInclusive = checkNotNull(pause).first,
                            endExclusive = end))
                        val withoutProof = DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
                            val detectorSpec = checkNotNull(ModelCatalog.byId(config.detectorModelId))
                            files.verify(detectorSpec)
                            val endingLanguage = SpeechLanguageDetector(context, detectorSpec).use { detector ->
                                detector.detect(ending.trim(speech.samples))
                            }
                            val caller = kotlin.coroutines.coroutineContext
                            val endingSpeech = supportsSpeechRetry(context.assets, speech.samples, ending.audio,
                                requireValidScore = true, requireSustainedSpeech = true, checkpoint = caller::ensureActive)
                            Log.i("SeliaSpeakQA", "live_proof_full_ending language=$endingLanguage confirmed=$endingSpeech span=${ending.audio}")
                            DictationRecognition(context).finish(config, SessionRecognition(openingChoice, null, 3 * rate),
                                false, speech.samples, bounds, verifyModel = files::verify,
                                previewLanguage = "en", retireLiveCleanup = {})
                        }
                        val withoutProofEdits = wordEdits(reference, checkNotNull(withoutProof.result).text.wordsOnly())
                        val editorEdits = wordEdits(reference, text)
                        Log.i("SeliaSpeakQA", "live_proof_comparison without_model=${withoutProof.choice.model.id} " +
                            "without_edits=$withoutProofEdits editor_model=${choice.model.id} editor_edits=$editorEdits")
                        check(matched) { "Capture did not require the matching live speech branch" }
                        check(withoutProof.choice == openingChoice && choice.model.id == ModelCatalog.ORUKEET_MODEL_ID)
                        check(text.startsWith("$opening ") && editorEdits < withoutProofEdits) {
                            "Matching live speech did not improve the committed bilingual transcript"
                        }
                    }
                    if (compareRestoredOnset) {
                        check(choice.model.id == ModelCatalog.ORUKEET_MODEL_ID)
                        val baselineText = DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
                            val result = DictationRecognition(context, confirmEarlierSpeech = { _, _, _ -> false })
                                .finish(config, null, false, speech.samples, speech.bounds,
                                    verifyModel = files::verify, retireLiveCleanup = {})
                            check(result.choice.model.id == config.routes["en"] && result.choice.language == "en")
                            checkNotNull(result.result).text.wordsOnly()
                        }
                        val baselineEdits = wordEdits(reference, baselineText)
                        val editorEdits = wordEdits(reference, text)
                        Log.i("SeliaSpeakQA", "restored_onset_comparison baseline_edits=$baselineEdits editor_edits=$editorEdits")
                        check(text.startsWith("$opening ") && editorEdits < minOf(ending.reference.size, baselineEdits)) {
                            "The restored onset did not improve the bilingual editor transcript"
                        }
                    }
                    if (requireRescue) {
                        check(emptyConfirmedEnding) {
                            "Capture did not reproduce an empty confirmed Orukeet ending"
                        }
                    }
                    if (emptyConfirmedEnding) {
                        DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
                            val recovered = decodeEnding(speech, files)
                            val candidate = "$opening $recovered".trim()
                            Log.i("SeliaSpeakQA", "pause_decode rescue_edits=${wordEdits(reference, candidate)} " +
                                "czech_edits=${wordEdits(ending.reference.joinToString(" "), recovered)} text=$candidate")
                            if (requireRescue) {
                                val primary = DictationRecognition(context).recognizeBatch(choice, files::verify) { speech }
                                val primaryText = checkNotNull(primary.result).text.wordsOnly()
                                val primaryEdits = wordEdits(reference, primaryText)
                                val editorEdits = wordEdits(reference, text)
                                Log.i("SeliaSpeakQA", "empty_ending_comparison primary_edits=$primaryEdits editor_edits=$editorEdits")
                                check("$primaryText $recovered" == text) { "Recovered tail did not match the editor text" }
                                check(editorEdits < minOf(ending.reference.size, primaryEdits)) {
                                    "Tail retry did not improve the editor text"
                                }
                            }
                        }
                    }
                    return
                }
                if (!baseline) {
                    val (choice, speech) = withTimeout(5_000) { captured.await() }
                    if (trimmedTail && replayRoutingAudio) {
                        val start = speech.bounds.routingStart + ROUTING_FINAL_SAMPLES
                        val end = minOf(speech.bounds.routingStart + speech.bounds.routingSamples,
                            speech.bounds.routingEndLimit, speech.bounds.audio.last + 1)
                        check(end - start >= 2 * rate)
                        val tail = SpeechGate().findSpeechRange(speech.samples, rate, startInclusive = start, endExclusive = end)
                        check(tail != null && tail.routingSamples < 2 * rate)
                        Log.i("SeliaSpeakQA", "trimmed_handoff raw_samples=${end - start} gated_samples=${tail.routingSamples}")
                    }
                    DictationModelFiles(ModelRepository(context)::acquireVerified).use { models ->
                        val replay = DictationRecognition(context).recognizeBatch(choice, models::verify) { speech }
                        val primary = checkNotNull(replay.result).text.wordsOnly()
                        val expected = if (emptyConfirmedEnding && primary != inserted) {
                            "$primary ${decodeEnding(speech, models)}".trim()
                        } else primary
                        check(expected == inserted)
                    }
                }
                return
            }
            check(!config.livePreview)
            val reverseCases = auditArguments.getString("shortReverseHandoff")
            if (reverseCases != null) {
                check(reverseCases in setOf("baseline", "candidate"))
                val baseline = reverseCases == "baseline"
                for ((name, hash, czechWords) in listOf(
                    Triple("cs-7207726747038356745.wav", "08c685ed7c9c175938542f81febf1f8659dfe44919b37741183c03646e2dbba9",
                        "naturalisté a filozofové se zaměřili na klasické texty a především bibli psanou latinsky"),
                    Triple("cs-9897117587737804294.wav", "46ee6e89176f067051ea5609fe309fdc282176492b56b391428423e669155547",
                        "původní populace se vůbec nezměnila stále potřebují stejné adaptace jako předtím"),
                )) {
                    val opening = pinnedFixture(context, "short-czech-endings/$name", hash).apply {
                        val gain = minOf(CZECH_LOOPBACK_GAIN, 0.75f / maxOf(::abs))
                        for (index in indices) this[index] *= gain
                    }
                    val playback = opening + FloatArray(rate / 2) + english
                    val expected = "$czechWords $LOOPBACK_ENGLISH_REFERENCE"
                    val model = if (baseline) {
                        if (name.startsWith("cs-720")) "zipformer-en-streaming language=en"
                        else "${ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID} language=cs"
                    } else "${ModelCatalog.ORUKEET_MODEL_ID} language=null"
                    val captured = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                    lateinit var inserted: String
                    check(DictationRecognition.observeBatchAudioForTest == null)
                    DictationRecognition.observeBatchAudioForTest = { choice, audio -> captured.complete(choice to audio) }
                    try {
                        record("reverse_$name", playback, stopLabel, matches = { words ->
                            if (baseline) words.isNotBlank() else words.trim().endsWith(LOOPBACK_ENGLISH_REFERENCE) &&
                                wordEdits(expected, words.trim()) <= 3
                        }, previewExpected = false, expectedPreviewWords = "", routedReference = expected,
                            routingLogAfterEnd = "final model=$model", onCommittedWords = { inserted = it })
                    } finally {
                        DictationRecognition.observeBatchAudioForTest = null
                    }
                    Log.i("SeliaSpeakQA", "reverse_short fixture=$name mode=$reverseCases text=$inserted")
                    if (!baseline) {
                        val (choice, speech) = withTimeout(5_000) { captured.await() }
                        DictationModelFiles(ModelRepository(context)::acquireVerified).use { models ->
                            val replay = DictationRecognition(context).recognizeBatch(choice, models::verify) { speech }
                            check(checkNotNull(replay.result).text.wordsOnly() == inserted)
                        }
                    }
                }
                check(routedMismatches.isEmpty()) { "Short reverse routes lost speech: $routedMismatches" }
                return
            }
            if (retryTail || retryShort || auditArguments.getString("earlyHandoffWithoutPreview") == "true") {
                val ending = if (retryShort) {
                    pinnedFixture(context, "short-czech-endings/cs-7782946467346578194.wav",
                        "4c73000510f8b84592b156b7103a88e8d6ab99899fb55064950bdb5a52cdc452").apply {
                        val gain = minOf(CZECH_LOOPBACK_GAIN, 0.75f / maxOf(::abs))
                        for (index in indices) this[index] *= gain
                    }
                } else czech
                val input = if (retryTail || retryShort) english + FloatArray(rate / 2) + ending
                else english.copyOf(rate * 2) + FloatArray(rate * 12 / 10) + ending
                val since = System.currentTimeMillis()
                val englishOpening = if (retryTail || retryShort) LOOPBACK_ENGLISH_REFERENCE else "ask not what your country can do for you"
                val czechEnding = if (retryShort) "vnitrozemské vodní toky mohou být zajímavým místem kam vyrazit na dovolenou"
                    else czechReference
                val endingWords = if (retryShort) "vyrazit na dovolenou" else "rozhodnutí soudu"
                val reference = "$englishOpening $czechEnding"
                val batch = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                var committed: String? = null
                check(DictationRecognition.observeBatchAudioForTest == null)
                DictationRecognition.observeBatchAudioForTest = { choice, captured -> batch.complete(choice to captured) }
                try {
                    val id = when {
                        retryShort -> "short_unassigned_en_to_cs"
                        retryTail -> "tail_retry_en_to_cs"
                        else -> "early_en_to_cs_without_preview"
                    }
                    record(id, input, stopLabel, matches = {
                        it.trim().startsWith(englishOpening) && it.trim().endsWith(endingWords) &&
                            wordEdits(reference, it.trim()) <= 3
                    }, previewExpected = false, expectedPreviewWords = "", routedReference = reference,
                        onCommittedWords = { committed = it },
                        routingLogBeforeEnd = "prepared model=${ModelCatalog.ORUKEET_MODEL_ID} language=null"
                            .takeIf { config.routingAutomaticFallback },
                        routingLogAfterEnd = "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=null")
                } finally {
                    DictationRecognition.observeBatchAudioForTest = null
                }
                if (retryTail) {
                    automation.awaitRoutingLog(since, "final detector language=en")
                    automation.awaitRoutingLog(since, "late route retry language=cs", matchPrefix = true)
                } else if (!retryShort && !config.routingAutomaticFallback) {
                    automation.awaitRoutingLog(since, "final detector language=cs")
                }
                check(routedMismatches.isEmpty()) { "Early language change mismatches: $routedMismatches" }
                val (choice, captured) = withTimeout(5_000) { batch.await() }
                check(choice.model.id == ModelCatalog.ORUKEET_MODEL_ID && choice.language == null)
                DictationModelFiles(ModelRepository(context)::acquireVerified).use { models ->
                    val replay = DictationRecognition(context).recognizeBatch(choice, models::verify) { captured }
                    check(checkNotNull(replay.result).text.wordsOnly() == committed)
                }
                if (retryTail || retryShort) {
                    val englishReference = List(3) { LOOPBACK_ENGLISH_REFERENCE }.joinToString(" ")
                    record("ending_retry_only_en", english + gap + english + gap + english, stopLabel,
                        matches = { it.trim() == englishReference }, previewExpected = false, expectedPreviewWords = "",
                        routedReference = englishReference, routingLogAfterEnd = "final model=zipformer-en-streaming language=en")
                    check(routedMismatches.isEmpty()) { "English route changed: $routedMismatches" }
                }
                return
            }
            val englishOpening = english + gap + english + gap + english
            val englishReference = List(3) { LOOPBACK_ENGLISH_REFERENCE }.joinToString(" ")
            check(englishOpening.size > ROUTING_FINAL_SAMPLES && czech.size > ROUTING_FINAL_SAMPLES)

            suspend fun recordChange(opening: String, ending: String, audio: FloatArray, reference: String,
                startsWith: String, endsWith: String,
            ) {
                val since = System.currentTimeMillis()
                record("${opening}_to_${ending}_without_preview", audio, stopLabel, matches = { words ->
                    words.trim().startsWith(startsWith) && words.trim().endsWith(endsWith) &&
                        wordEdits(reference, words.trim()) <= 3
                }, previewExpected = false, expectedPreviewWords = "", routedReference = reference,
                    routingLogAfterEnd = "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=null")
                automation.awaitRoutingLog(since, "late route language=$ending opening=$opening")
            }

            recordChange("en", "cs", englishOpening + gap + czech, "$englishReference $czechReference",
                englishReference, "rozhodnutí soudu")
            recordChange("cs", "en", czech + gap + englishOpening, "$czechReference $englishReference",
                "kácení bylo", englishReference)
            record("en_without_preview", englishOpening, stopLabel, matches = { it.trim() == englishReference },
                previewExpected = false, expectedPreviewWords = "", routedReference = englishReference,
                routingLogAfterEnd = "final model=zipformer-en-streaming language=en")
            check(routedMismatches.isEmpty()) { "Late language change mismatches: $routedMismatches" }
        }

        suspend fun recordReverseHandoff() {
            if (auditArguments.getString("reverseShortPowerFixture") == "true") {
                val rate = AudioCapture.SAMPLE_RATE
                val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
                val czech = FloatArray(rate * 88 / 10) { source[it] * CZECH_LOOPBACK_GAIN }
                val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                val trim = SpeechGate(paddingMs = 20)
                val playback = trim.trim(czech, rate) + FloatArray(rate) + trim.trim(english, rate) +
                    FloatArray(rate * 3 / 2)
                val reference = "${CZECH_REFERENCE.wordsOnly()} $LOOPBACK_ENGLISH_REFERENCE"
                val batch = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
                val clauses = ConcurrentLinkedQueue<Pair<IntRange, Boolean>>()
                var committed: String? = null
                check(DictationRecognition.observeBatchAudioForTest == null && LocalRecognizer.observeOrukeetClauseForTest == null)
                DictationRecognition.observeBatchAudioForTest = { choice, captured -> batch.complete(choice to captured) }
                LocalRecognizer.observeOrukeetClauseForTest = { range, blank -> clauses.add(range to blank) }
                try {
                    record(
                        "cs_en_short", playback, stopLabel, matches = { false },
                        matchesFinal = { words ->
                            words.trimEnd().endsWith(" $LOOPBACK_ENGLISH_REFERENCE") &&
                                wordEdits(reference, words.trim()) <= 2
                        },
                        previewExpected = false, routedReference = reference,
                        onPreviewWords = { Log.i("SeliaSpeakQA", "reverse_short_preview text=$it") },
                        onCommittedWords = {
                            committed = it
                            Log.i("SeliaSpeakQA", "reverse_short_commit text=$it")
                        },
                    )
                } finally {
                    LocalRecognizer.observeOrukeetClauseForTest = null
                    DictationRecognition.observeBatchAudioForTest = null
                }
                val (choice, captured) = withTimeout(5_000) { batch.await() }
                Log.i("SeliaSpeakQA", "reverse_short_stop live_preview=${config.livePreview} " +
                    "microphone=${!replayRoutingAudio} model=${choice.model.id} language=${choice.language} " +
                    "editor_restored=true samples=${captured.samples.size} clauses=$clauses")
                check(choice.model.id == ModelCatalog.ORUKEET_MODEL_ID && choice.language == null) {
                    "The final Czech to English route was $choice"
                }
                val replay = DictationModelFiles(ModelRepository(context)::acquireVerified).use { models ->
                    DictationRecognition(context).recognizeBatch(choice, models::verify) { captured }.result?.text?.wordsOnly()
                }
                val matchesEditor = replay == checkNotNull(committed)
                Log.i("SeliaSpeakQA", "reverse_short_replay matches_editor=$matchesEditor text=$replay")
                check(matchesEditor) { "Orukeet replay did not reproduce the editor text" }
                check(routedMismatches.isEmpty()) {
                    "The short Czech to English recording exceeded two word edits or changed the English ending"
                }
                return
            }
            if (auditArguments.getString("lateHandoffWithoutPreview") == "true" ||
                auditArguments.getString("earlyHandoffWithoutPreview") == "true" ||
                auditArguments.getString("tailRetryWithoutPreview") == "true" ||
                auditArguments.getString("shortUnassignedHandoff") == "true" ||
                auditArguments.getString("shortReverseHandoff") != null ||
                auditArguments.getString("completeShortEndingEditor") != null) {
                recordUnpreviewedHandoffs()
                return
            }
            val rate = AudioCapture.SAMPLE_RATE
            val source = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256)
            val gain = 10f.pow(10f / 20f)
            val czech = FloatArray(rate * 56 / 10) { source[it] * gain }
            val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
            val playback = czech + FloatArray(rate) + english + FloatArray(rate / 2) + english
            val reference = "$LOOPBACK_ENGLISH_REFERENCE $LOOPBACK_ENGLISH_REFERENCE"
            val czechOpening = "kácení bylo naplánováno na úterý"
            val useFallback = config.routingFallbackOnLanguageChange
            val finalModel = if (useFallback) ModelCatalog.ORUKEET_MODEL_ID else "zipformer-en-streaming"
            val finalLanguage = if (useFallback) null else "en"
            val czechModel = config.routes.getValue("cs")
            val expectsPreview = czechModel == ModelCatalog.ORUKEET_MODEL_ID
            val orukeet = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
            if (!config.livePreview) {
                record("en", english, stopLabel, matches = { it.trim() == LOOPBACK_ENGLISH_REFERENCE },
                    previewExpected = false, routedReference = LOOPBACK_ENGLISH_REFERENCE,
                    routingLogAfterEnd = "final model=zipformer-en-streaming language=en")
            }
            val batch = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
            val verification = CompletableDeferred<Boolean>()
            if (handoffTiming != null) {
                require(useFallback)
                val repository = ModelRepository(context)
                repository.forgetRecentVerificationForTest(orukeet)
                if (handoffTiming == "verified") checkNotNull(repository.acquireVerified(orukeet)).close()
                check(DictationRecognition.observeFinalTailForTest == null && ModelRepository.observeVerificationForTest == null)
            }
            var committed: String? = null
            check(DictationRecognition.observeBatchAudioForTest == null)
            DictationRecognition.observeBatchAudioForTest = { choice, captured -> batch.complete(choice to captured) }
            try {
                if (handoffTiming != null) {
                    DictationRecognition.observeFinalTailForTest = { _, _ -> }
                    ModelRepository.observeVerificationForTest = { model, reused ->
                        if (model == orukeet) verification.complete(reused)
                    }
                }
                record(
                    "${if (expectsPreview) "orukeet" else "fastconformer"}_to_zipformer", playback, stopLabel,
                    matches = { " kácení bylo " in it && " na úterý " in it },
                    matchesFinal = { it.endsWith(" $reference ") && (!useFallback || it.trimStart().startsWith(czechOpening)) },
                    routedReference = reference, onCommittedWords = { committed = it },
                    previewExpected = expectsPreview,
                    expectedPreviewWords = "".takeUnless { config.livePreview },
                    routingLogBeforeEnd = "${if (expectsPreview) "preview" else "prepared"} model=$czechModel language=cs",
                    routingLogAfterEnd = "final model=$finalModel language=$finalLanguage",
                )
                if (handoffTiming != null) check(withTimeout(5_000) { verification.await() } == (handoffTiming == "verified"))
            } finally {
                DictationRecognition.observeBatchAudioForTest = null
                if (handoffTiming != null) {
                    DictationRecognition.observeFinalTailForTest = null
                    ModelRepository.observeVerificationForTest = null
                }
            }
            check(routedMismatches.isEmpty()) { "The final model did not write the expected speech" }
            val (choice, captured) = withTimeout(5_000) { batch.await() }
            check(choice.model.id == finalModel && choice.language == finalLanguage)
            val recognition = DictationRecognition(context)
            DictationModelFiles(ModelRepository(context)::acquireVerified).use { models ->
                suspend fun replay(selected: RecognitionChoice): String = checkNotNull(
                    recognition.recognizeBatch(selected, models::verify) { captured }.result,
                ).text.wordsOnly()
                check(replay(choice) == committed) { "The editor must contain exactly the final model's words" }
                val direct = if (useFallback) checkNotNull(committed) else replay(RecognitionChoice(orukeet, null))
                Log.i("SeliaSpeakQA", "routed_overlay stage=reverse_replay microphone=${!replayRoutingAudio} " +
                    "fallback=$useFallback final_matches=true " +
                    "direct_czech_opening=${direct.startsWith(czechOpening)} direct_english_suffix=${direct.endsWith(reference)}")
            }
            Log.i("SeliaSpeakQA", "routed_overlay stage=reverse_handoff_undo original_text_and_caret=true")
        }

        suspend fun recordBatchRoute() {
            val unavailable = auditArguments.getString("unavailableStreamingRoute") == "true"
            val model = checkNotNull(config.routes["cs"])
            val batchRoutes = mapOf("cs" to model)
            check(config.routes == if (unavailable) batchRoutes + ("en" to "zipformer-en-streaming") else batchRoutes)
            val gain = 10f.pow(10f / 20f)
            val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
                for (index in indices) this[index] *= gain
            }
            val playback = if (shortBatchRoute) czech else czech + FloatArray(AudioCapture.SAMPLE_RATE / 4) + czech
            val reference = if (shortBatchRoute) czechReference else "$czechReference $czechReference"
            val preparedLog = "prepared model=$model language=cs"
            val earlyOpenLog = "prepared model=${ModelCatalog.ORUKEET_MODEL_ID} language=pending"
            val expectEarlyOpen = auditArguments.getString("shortBatchEarlyOpen") == "true"
            require(!expectEarlyOpen || model == ModelCatalog.ORUKEET_MODEL_ID && (shortBatchRoute || cancelPreparedBatch))
            val requiredLog = when {
                cancelPreparedBatch && expectEarlyOpen -> earlyOpenLog
                cancelPreparedBatch || unavailable -> preparedLog
                else -> null
            }
            val alternativeLog = earlyOpenLog.takeIf {
                model == ModelCatalog.ORUKEET_MODEL_ID && cancelPreparedBatch && !expectEarlyOpen
            }
            if (cancelPreparedBatch) {
                record("batch_cancel_cs", playback, cancelLabel, matches = { it.isNotBlank() },
                    previewExpected = false, routingLogBeforeEnd = requiredLog, alternativeRoutingLogBeforeEnd = alternativeLog)
            }
            val label = if (shortBatchRoute) "short_batch_route_cs" else "batch_route_cs"
            val maximumEdits = if (shortBatchRoute) 2 else 3
            repeat(if (cancelPreparedBatch || unavailable) 1 else 2) {
                val since = System.currentTimeMillis()
                record(label, playback, stopLabel, matches = { wordEdits(reference, it.trim()) <= maximumEdits },
                    previewExpected = false, routedReference = reference, routingLogBeforeEnd = requiredLog,
                    alternativeRoutingLogBeforeEnd = alternativeLog, routingLogAfterEnd = "final model=$model language=cs",
                    onCommittedWords = if (shortBatchRoute) { words ->
                        val digest = MessageDigest.getInstance("SHA-256").digest(words.toByteArray())
                            .joinToString("") { "%02x".format(it) }
                        Log.i("SeliaSpeakQA", "short_batch_transcript normalized_sha256=$digest")
                    } else null)
                if (shortBatchRoute && auditArguments.getString("shortBatchBaseline") != "true") {
                    automation.awaitRoutingLog(since, "batch route files verified model=${ModelCatalog.ORUKEET_MODEL_ID}")
                }
                if (expectEarlyOpen) {
                    automation.awaitRoutingLog(since, earlyOpenLog)
                    val finalCheck = if (shortBatchRoute) "final VoxLingua with Orukeet open language=cs"
                    else "reused final VoxLingua language=cs"
                    automation.awaitRoutingLog(since, finalCheck)
                }
            }
            check(routedMismatches.isEmpty()) { "The batch route did not transcribe the Czech fixture" }
        }

        suspend fun recordLateLanguageChange() {
            check(config.routingFallbackOnLanguageChange && config.detectorModelId == ModelCatalog.VOXLINGUA_MODEL_ID)
            val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
            val overlap = auditArguments.getString("overlappingLateLanguageChange") == "true"
            if (overlap || auditArguments.getString("shortLateLanguageChange") == "true") {
                val rate = AudioCapture.SAMPLE_RATE
                val gap = FloatArray(rate)
                val opening = english + gap + english
                val reference = LOOPBACK_ENGLISH_REFERENCE
                val openingReference = "$reference $reference"
                val czech = pinnedFixture(context, "context-cleanup/cs-weekday.wav",
                    "08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a")
                val englishPreview: (String) -> Boolean = { " country can do for you " in it }
                suspend fun recordShortTail(id: String, audio: FloatArray, run: suspend () -> Unit) {
                    val pcm = publicFixturePcm16(audio).normalizedPcm16()
                    val bounds = SpeechGate().speechRange(pcm, rate)
                    val trailingSamples = bounds.routingSamples - ROUTING_FINAL_SAMPLES
                    val short = if (overlap) (2 * rate)..(3 * rate) else (2 * rate) until (3 * rate)
                    check(if (overlap) trailingSamples < short.first else trailingSamples in short) {
                        "$id has an unexpected recording length for the final language window: $trailingSamples samples after it"
                    }
                    val observed = CompletableDeferred<Pair<Int, Int>>()
                    check(DictationRecognition.observeFinalTailForTest == null)
                    check(VoxLinguaDetector.observeScoresForTest == null)
                    DictationRecognition.observeFinalTailForTest = { routingSamples, detectorSamples ->
                        observed.complete(routingSamples to detectorSamples)
                    }
                    if (auditArguments.getString("shortLateLanguageScores") == "true") {
                        VoxLinguaDetector.observeScoresForTest = { labels, scores, samples ->
                            val (best, second) = scores.indices.sortedByDescending { scores[it] }.take(2)
                            Log.i("SeliaSpeakQA", "short_language_scores id=$id microphone=${!replayRoutingAudio} " +
                                "samples=$samples top=${labels[best]} top_logp=${scores[best]} " +
                                "second=${labels[second]} second_logp=${scores[second]} " +
                                "en_logp=${scores[labels.indexOf("en")]} cs_logp=${scores[labels.indexOf("cs")]} " +
                                "mass=${scores.sumOf { kotlin.math.exp(it.toDouble()) }}")
                        }
                    }
                    try {
                        run()
                    } finally {
                        DictationRecognition.observeFinalTailForTest = null
                        VoxLinguaDetector.observeScoresForTest = null
                    }
                    val (routingSamples, detectorSamples) = if (observed.isCompleted) observed.await() else -1 to -1
                    Log.i("SeliaSpeakQA", "short_language_tail id=$id fixture_samples=$trailingSamples " +
                        "routing_samples=$routingSamples detector_samples=$detectorSamples microphone=${!replayRoutingAudio}")
                    if (routingSamples !in short || detectorSamples !in short) routedMismatches += "${id}_tail_duration"
                }
                val mixed = if (overlap) english + FloatArray(rate / 4) + english + FloatArray(rate * 2 / 5) + czech
                    else opening + gap + czech
                val mixedReference = "$openingReference kácení bylo napalované na úterý"
                val mixedSince = System.currentTimeMillis()
                recordShortTail("mixed", mixed) {
                    record("short_late_language_change", mixed, stopLabel, englishPreview,
                        matchesFinal = { words ->
                            val expectedOpening = " $openingReference "
                            words.startsWith(expectedOpening) && " bylo " in words.substring(expectedOpening.length) &&
                                words.endsWith(" na úterý ") && wordEdits(mixedReference, words.trim()) <= 2
                        }, routedReference = mixedReference,
                        routingLogBeforeEnd = "preview model=zipformer-en-streaming language=en",
                        diagnosePreview = !replayRoutingAudio)
                }
                if (routedMismatches.isEmpty()) {
                    automation.awaitRoutingLog(mixedSince, "late route language=cs opening=en")
                    automation.awaitRoutingLog(mixedSince, "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=null")
                }
                val englishOnly = if (overlap) opening else opening + FloatArray(rate / 4) + english
                val englishReference = if (overlap) openingReference else "$openingReference $reference"
                val englishSince = System.currentTimeMillis()
                recordShortTail("english", englishOnly) {
                    record("short_late_language_english", englishOnly, stopLabel, englishPreview,
                        matchesFinal = { it.trim() == englishReference }, routedReference = englishReference,
                        routingLogBeforeEnd = "preview model=zipformer-en-streaming language=en",
                        routingLogAfterEnd = "final model=zipformer-en-streaming language=en",
                        diagnosePreview = !replayRoutingAudio)
                }
                check(routedMismatches.isEmpty()) { "Short trailing language transcript mismatches: $routedMismatches" }
                automation.awaitRoutingLog(englishSince, "late route language=en opening=en")
                return
            }
            val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
                val gain = 10f.pow(10f / 20f)
                for (index in indices) this[index] *= gain
            }
            val gap = FloatArray(AudioCapture.SAMPLE_RATE * 13 / 10)
            val opening = english + gap + english + gap + english + gap
            check(opening.size > ROUTING_FINAL_SAMPLES)
            val enReference = LOOPBACK_ENGLISH_REFERENCE
            val openingReference = List(3) { enReference }.joinToString(" ")
            val englishPreview: (String) -> Boolean = { " country can do for you " in it }
            val changeReference = "$openingReference $czechReference"
            val auditCleanup = auditArguments.getString("lateLanguageCleanup") == "true"
            check(!auditCleanup || replayRoutingAudio) { "Replay identical samples for both cleanup settings" }
            val rejectLivePreview = auditArguments.getString("rejectLivePreviewOverlay") == "true"
            require(!rejectLivePreview || replayRoutingAudio && !auditCleanup)
            require(!auditEnding || !replayRoutingAudio && !auditCleanup)
            val mixed = opening + czech
            suspend fun recordChange(observe: ((String) -> Unit)? = null) {
                val changedSince = System.currentTimeMillis()
                record("late_language_change", mixed, stopLabel, englishPreview,
                    matchesFinal = { words ->
                        if (auditCleanup || rejectLivePreview) words.trim() == changeReference
                        else words.trim().startsWith(enReference) && " kácení bylo " in words &&
                            handoffCzechEdits(words)?.let { it <= 2 } == true && words.endsWith(" rozhodnutí soudu ")
                    }, previewExpected = !rejectLivePreview, routedReference = changeReference,
                    routingLogBeforeEnd = "preview model=zipformer-en-streaming language=en",
                    routingLogAfterEnd = "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=null",
                    rejectLivePreview = rejectLivePreview, onCommittedWords = observe)
                automation.awaitRoutingLog(changedSince, "late route language=cs opening=en")
            }
            if (auditEnding) {
                val replayModel = auditReplayModel()
                repeat(4) { round ->
                    auditRoutedCzechEnding(context, round + 1, changeReference, replayModel) { recordChange(it) }
                }
            } else recordChange()
            if (auditCleanup) {
                val cleanupConfig = checkNotNull(configure)(true)
                check(ModelRepository(context).isInstalled(SpeakSettings.semanticModel(cleanupConfig)))
                val finalRoute = CompletableDeferred<RecognitionChoice>()
                val measureCleanup = auditArguments.getString("lateLanguageCleanupPhases") == "true"
                val recoverOriginal = auditArguments.getString("lateLanguageCleanupRecoverOriginal") == "true"
                val keyboard = auditArguments.getString("lateLanguageCleanupKeyboard")
                check(!recoverOriginal || measureCleanup) { "Enable lateLanguageCleanupPhases to observe the edit failure" }
                require(keyboard == null || measureCleanup && !recoverOriginal && keyboard in setOf("hide", "moveCaret"))
                check(DictationRecognition.observeBatchAudioForTest == null)
                DictationRecognition.observeBatchAudioForTest = { choice, _ ->
                    if (measureCleanup) Log.i("SeliaSpeakQA", "routed_cleanup stage=recognizer_open")
                    finalRoute.complete(choice)
                }
                try {
                    if (measureCleanup) {
                        check(VoiceAccessibilityService.measureNextLiveCleanupForTest.compareAndSet(false, true))
                        check(VoiceAccessibilityService.measureNextFinalCleanupForTest.compareAndSet(false, true))
                    }
                    record("late_language_cleanup", opening + czech, stopLabel, englishPreview,
                        matchesFinal = { it.trim() == changeReference }, cleanup = true,
                        routedReference = changeReference,
                        keepOriginalAfterCleanupFailure = recoverOriginal,
                        routingLogBeforeEnd = "preview model=zipformer-en-streaming language=en",
                        diagnosePreview = measureCleanup, keyboardDuringCleanup = keyboard)
                    val orukeet = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
                    check(finalRoute.isCompleted && finalRoute.await() == RecognitionChoice(orukeet, null))
                    check(SpeakSettings.load(context) == cleanupConfig)
                } finally {
                    DictationRecognition.observeBatchAudioForTest = null
                    if (measureCleanup) {
                        VoiceAccessibilityService.measureNextLiveCleanupForTest.set(false)
                        VoiceAccessibilityService.measureNextFinalCleanupForTest.set(false)
                    }
                }
                configure(false)
                if (keyboard == "moveCaret") return
            }
            val controlSince = System.currentTimeMillis()
            record("late_language_en_control", opening + english, stopLabel, englishPreview,
                matchesFinal = { words -> words.trim() == "$openingReference $enReference" },
                routedReference = "$openingReference $enReference",
                routingLogBeforeEnd = "preview model=zipformer-en-streaming language=en",
                routingLogAfterEnd = "final model=zipformer-en-streaming language=en")
            automation.awaitRoutingLog(controlSince, "late route language=en opening=en")
            check(routedMismatches.isEmpty()) { "Late-language transcript checks failed for $routedMismatches" }
        }

        suspend fun recordRoutedCleanup(czech: FloatArray, matches: (String) -> Boolean) {
            check(config.routes["cs"] == ModelCatalog.ORUKEET_MODEL_ID)
            check(auditArguments.getString("routedOrukeetPreview") == "true")
            val withCleanup = checkNotNull(configure).invoke(true)
            check(withCleanup.semanticEnabled)
            val checkReuse = auditArguments.getString("routedCleanupBaseline") != "true"
            suspend fun recordWithCleanup(observe: ((String) -> Unit)? = null) {
                var matched = false
                record("cs_routed_cleanup", czech, stopLabel, matches, cleanup = true,
                    keepOriginalDuringCleanup = true,
                    routingLogAfterEnd = if (checkReuse) "final VoxLingua with Orukeet open language=cs" else null,
                    onCommittedWords = { words ->
                        val edits = wordEdits(czechReference, words)
                        val opening = words.startsWith("kácení ")
                        val ending = words.endsWith(" soudu")
                        matched = opening && ending && edits <= 2
                        val digest = MessageDigest.getInstance("SHA-256").digest(words.toByteArray())
                            .joinToString("") { "%02x".format(it) }
                        Log.i("SeliaSpeakQA", "routed_cleanup original_word_edits=$edits first_word_matches=$opening " +
                            "last_word_matches=$ending normalized_sha256=$digest")
                        observe?.invoke(words)
                    })
                check(matched) { "The final original transcript did not preserve the expected Czech words" }
            }
            if (auditEnding) {
                auditRoutedCzechEnding(context, 1, czechReference, auditReplayModel()) { recordWithCleanup(it) }
            } else {
                repeat(if (earlyOriginal) 1 else 2) { recordWithCleanup() }
            }
            check(SpeakSettings.load(context) == withCleanup)
        }

        suspend fun checkLateLiveWrite() = coroutineScope {
            fun AccessibilityEvent.announces(text: String): Boolean =
                eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT && packageName == context.packageName &&
                    this.text.any { it.toString() == text }
            fun armWrite() {
                automation.executeAndWaitForEvent({
                    context.startActivity(Intent(editorIntent).putExtra(OverlayPowerEditorActivity.DEFER_WRITE, true)
                        .putExtra(OverlayPowerEditorActivity.DEFER_WRITE_DELAY_MS, 1_300L))
                }, { it.announces(OverlayPowerEditorActivity.DEFER_WRITE) }, 5_000).recycle()
            }
            val stopDuringWrite = auditArguments.getString("stopDuringLatePreview") == "true"
            val cancelAfterWrite = auditArguments.getString("cancelAfterLatePreview") == "true"
            val fixture = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
            suspend fun play() = withTimeout(fixture.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000) {
                playPublicFixture(fixture)
            }
            if (!stopDuringWrite) armWrite()
            automation.awaitControl(startLabel, editorMatches = ::restored).click()
            val stop = automation.awaitControl(stopLabel)
            if (stopDuringWrite) {
                play()
                automation.awaitControl(stopLabel, editorMatches = { insertedWords(it).trim() == LOOPBACK_ENGLISH_REFERENCE })
                armWrite()
            }
            val playback = async(start = CoroutineStart.LAZY) { play() }
            val signal = if (stopDuringWrite) OverlayPowerEditorActivity.WRITE_DEFERRED else OverlayPowerEditorActivity.RELEASE_WRITE
            val writeEvent = automation.executeAndWaitForEvent({ playback.start() }, { it.announces(signal) }, 20_000)
            val deferredAt = writeEvent.eventTime
            writeEvent.recycle()
            if (stopDuringWrite) {
                val processing = async(start = CoroutineStart.UNDISPATCHED) {
                    automation.awaitControl(processingLabel, timeoutMs = 1_000)
                    SystemClock.uptimeMillis()
                }
                automation.executeAndWaitForEvent({ stop.click() },
                    { it.announces(OverlayPowerEditorActivity.RELEASE_WRITE) }, 5_000).recycle()
                val processingDelay = processing.await() - deferredAt
                check(processingDelay < 1_000) { "Stop must enter processing before the editor acknowledgement deadline" }
                Log.i("SeliaSpeakQA", "routed_overlay stage=stop_with_pending_write processing_ms=$processingDelay")
                val undo = automation.awaitControl(undoLabel, editorMatches = {
                    insertedWords(it).trim().startsWith(LOOPBACK_ENGLISH_REFERENCE)
                })
                undo.click()
            } else {
                playback.await()
                val control = automation.awaitControl(if (cancelAfterWrite) cancelLabel else stopLabel,
                    timeoutMs = 3_000, editorMatches = { insertedWords(it).isNotBlank() })
                automation.tap(control)
                if (!cancelAfterWrite) {
                    val undo = automation.awaitControl(undoLabel, editorMatches = {
                        insertedWords(it).trim() == LOOPBACK_ENGLISH_REFERENCE
                    })
                    if (auditArguments.getString("rejectFirstUndo") == "true") {
                        val committed = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                        val text = committed.text.toString()
                        val caret = committed.textSelectionEnd
                        automation.executeAndWaitForEvent({
                            context.startActivity(Intent(editorIntent).putExtra(OverlayPowerEditorActivity.REJECT_WRITE, true))
                        }, { it.announces(OverlayPowerEditorActivity.REJECT_WRITE) }, 5_000).recycle()
                        automation.executeAndWaitForEvent({ automation.tap(undo) }, {
                            it.announces(OverlayPowerEditorActivity.WRITE_REJECTED)
                        }, 5_000).recycle()
                        val retry = automation.awaitControl(undoLabel, timeoutMs = 3_000, editorMatches = {
                            it.text.toString() == text && it.textSelectionStart == caret && it.textSelectionEnd == caret
                        })
                        Log.i("SeliaSpeakQA", "undo_refusal stage=retry_available committed_text_and_caret=true")
                        automation.tap(retry)
                    } else automation.tap(undo)
                }
            }
            playback.await()
            automation.awaitControl(startLabel, 5_000, without = undoLabel, editorMatches = ::restored)
            Log.i("SeliaSpeakQA", "routed_overlay stage=late_live_restored stop_during_write=$stopDuringWrite " +
                "cancel_after_write=$cancelAfterWrite original_text_and_caret=true")
        }

        @Suppress("DEPRECATION") // Android 9–12 still pool accessibility events.
        suspend fun checkUnmatchedCzechRoute(czech: FloatArray, missingFallback: ModelSpec? = null) {
            suspend fun recordUntilStop(): AccessibilityNodeInfo {
                val start = automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                val replayed = CompletableDeferred<Unit>()
                val replay = if (replayRoutingAudio) {
                    val pcm = publicFixturePcm16(czech)
                    var offset = 0
                    val replace: (ShortArray) -> Unit = { chunk ->
                        val count = minOf(chunk.size, pcm.size - offset)
                        pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                        chunk.fill(0, fromIndex = count)
                        offset += count
                        if (offset == pcm.size) replayed.complete(Unit)
                    }
                    check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, replace))
                    replace
                } else null
                try {
                    start.click()
                    automation.awaitControl(stopLabel)
                    withTimeout(czech.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000) {
                        if (replay == null) playPublicFixture(czech) else replayed.await()
                    }
                    return automation.awaitControl(stopLabel, editorMatches = ::restored)
                } finally {
                    if (replay != null) VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replay, null)
                }
            }
            if (auditArguments.getString("unmatchedOverlayRecovery") == "candidate") {
                val model = checkNotNull(SpeakSettings.automaticFallbackModel(config))
                check(ModelRepository(context).isInstalled(model) && !config.routingAutomaticFallback)
                val title = context.getString(R.string.dictation_route_retry_title)
                for (accept in listOf(false, true)) {
                    val since = System.currentTimeMillis()
                    val stop = recordUntilStop()
                    val stopped = SystemClock.elapsedRealtime()
                    stop.click()
                    val dialog = automation.awaitOverlayDialog(title, 20_000)
                    check(dialog.findAccessibilityNodeInfosByText(model.name).isNotEmpty())
                    check(restored(checkNotNull(automation.windows.focusedTestEditor(context.packageName))))
                    val buttonId = if (accept) "android:id/button1" else "android:id/button2"
                    val offered = SystemClock.elapsedRealtime()
                    automation.tap(dialog.findAccessibilityNodeInfosByViewId(buttonId).single())
                    if (accept) {
                        val undo = automation.awaitControl(undoLabel, editorMatches = { insertedWords(it).isNotBlank() })
                        val committed = SystemClock.elapsedRealtime()
                        val words = insertedWords(checkNotNull(automation.windows.focusedTestEditor(context.packageName))).trim()
                        val edits = wordEdits(czechReference, words)
                        check(words.startsWith("kácení ") && words.endsWith(" soudu") && edits <= 2) {
                            "Manual route recovery did not recognize the complete Czech fixture: $edits edits"
                        }
                        automation.awaitRoutingLog(since, "final model=${model.id} language=null")
                        undo.click()
                        Log.i("SeliaSpeakQA", "route_retry accepted=true word_edits=$edits " +
                            "stop_to_offer_ms=${offered - stopped} choice_to_commit_ms=${committed - offered}")
                    }
                    automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                    check(SpeakSettings.load(context) == config)
                    Log.i("SeliaSpeakQA", "route_retry accepted=$accept editor_and_caret_restored=true configuration_preserved=true")
                }
                recordUntilStop().click()
                automation.awaitOverlayDialog(title, 20_000)
                val field = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
                field.select(0, 0)
                automation.awaitControl(startLabel, without = undoLabel, editorMatches = {
                    it.text?.toString() == original && it.textSelectionStart == 0 && it.textSelectionEnd == 0
                })
                check(automation.windows.mapNotNull { it.root }.none {
                    it.findAccessibilityNodeInfosByText(title).isNotEmpty()
                }) { "The confirmation stayed open after the caret moved" }
                checkNotNull(automation.windows.focusedTestEditor(context.packageName)).select(prefix.length, selectionEnd)
                automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                Log.i("SeliaSpeakQA", "route_retry caret_moved=true offer_dismissed=true editor_preserved=true")
                return
            }
            val locale = context.resources.configuration.locales[0]
            val expectedMessages = if (missingFallback == null) listOf("cs", "sk").associateBy { code ->
                context.getString(R.string.dictation_route_unconfigured, Locale.forLanguageTag(code).getDisplayLanguage(locale))
            } else mapOf(context.getString(R.string.dictation_route_fallback_missing, missingFallback.name) to "fallback")
            val stop = recordUntilStop()
            val rejection = automation.executeAndWaitForEvent({ stop.click() }, { event ->
                event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                    event.packageName?.toString() == context.packageName &&
                    event.text.any { it.toString() in expectedMessages }
            }, 20_000)
            val language = try {
                rejection.text.firstNotNullOf { expectedMessages[it.toString()] }
            } finally {
                rejection.recycle()
            }
            automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
            if (missingFallback == null) {
                Log.i("SeliaSpeakQA", "routed_overlay rejected_language=$language editor_and_caret_preserved=true")
            } else {
                Log.i("SeliaSpeakQA", "routed_overlay unavailable_fallback=${missingFallback.id} editor_and_caret_preserved=true")
            }
        }

        serviceInfo.flags = previousFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
            AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
        automation.serviceInfo = serviceInfo
        try {
            context.startActivity(editorIntent)
            if (maxFieldLength != null) Log.i("SeliaSpeakQA", "limited_stream stage=waiting_for_service")
            if (routed || continuousBilingual) Log.i("SeliaSpeakQA", "routed_overlay stage=waiting_for_service")
            if (contextualFixture) Log.i("SeliaSpeakQA",
                if (recoverRaw) "raw_recovery stage=waiting_for_service" else "contextual_overlay stage=waiting_for_service")
            automation.awaitControl(startLabel, 120_000)
            val editor = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
            check(editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, original)
            })) { "The test editor rejected its starting text" }
            automation.awaitControl(startLabel, editorMatches = { it.text?.toString() == original })
            val populated = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
            populated.select(prefix.length, selectionEnd)

            if (delayLiveWrite) {
                checkLateLiveWrite()
            } else if (shortMixedBatch) {
                val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                record("en", english, stopLabel, matches = { it.trim() == LOOPBACK_ENGLISH_REFERENCE },
                    previewExpected = false, routingLogBeforeEnd = "preview batch route language=en",
                    routingLogAfterEnd = "final detector language=en")
            } else if (maxFieldLength != null) {
                val editorLimit = if (atSnapshotLimit) -1 else maxFieldLength
                check(populated.maxTextLength == editorLimit && original.length == maxFieldLength) {
                    "Expected editor limit $editorLimit, found ${populated.maxTextLength}"
                }
                Log.i("SeliaSpeakQA", "limited_stream stage=editor_ready length=${original.length} editor_limit=$editorLimit")
                val fixture = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                val speech = fixture + FloatArray(AudioCapture.SAMPLE_RATE)
                automation.awaitControl(startLabel, editorMatches = ::restored).click()
                automation.awaitControl(stopLabel)
                withTimeout(speech.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000) { playPublicFixture(speech) }
                automation.awaitControl(stopLabel, editorMatches = ::restored).click()
                val dialog = automation.awaitOverlayDialog(context.getString(R.string.copy_result_title), 30_000)
                val message = dialog.findAccessibilityNodeInfosByViewId("android:id/message").single().text.toString()
                check(message.substringAfter("\n\n", "").wordsOnly() == LOOPBACK_ENGLISH_REFERENCE) {
                    "Copy must offer the complete final transcript when the field is full"
                }
                dialog.findAccessibilityNodeInfosByViewId("android:id/button2").single().click()
                automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                Log.i("SeliaSpeakQA", "limited_stream stage=copy_available full_transcript=true original_editor_preserved=true")
            } else if (configure != null && recoverRaw) {
                val fixture = pinnedFixture(context, "raw-english-restart.wav",
                    "c628b25a5ddf337480328f513d91b06a669382a2e09e91950bd7b8d243a6abab")
                val stopAfterPlayback = InstrumentationRegistry.getArguments().getString("rawRecoveryImmediateStop") == "true"
                val speech = FloatArray(AudioCapture.SAMPLE_RATE / 2) + fixture +
                    FloatArray(if (stopAfterPlayback) 0 else AudioCapture.SAMPLE_RATE)
                val reference = "write exactly the words cancel the appointment"
                val hasOriginal: (String) -> Boolean = { words ->
                    words.endsWith(" cancel the appointment ") && wordEdits(reference, words.trim()) <= 1
                }
                val writeFailure = when {
                    auditArguments.getString("rawRecoveryDelayedWrite") == "true" -> RawWriteFailure.DELAYED
                    auditArguments.getString("rawRecoveryRejectedWrite") == "true" -> RawWriteFailure.REJECTED
                    else -> null
                }
                if (!previewAfterStop && writeFailure != null) {
                    configure(true)
                    record("en_raw_recovery", speech, stopLabel, hasOriginal,
                        { it == " cancel the appointment " }, cleanup = true, rawWriteFailure = writeFailure)
                    return
                }
                if (delayPreviewWrite) {
                    configure(true)
                    record("en_raw_recovery", speech, stopLabel, hasOriginal, cleanup = true)
                    return
                }
                if (rejectStopPreview) {
                    configure(true)
                    record("en_raw_recovery", speech, stopLabel, hasOriginal,
                        { it == " cancel the appointment " }, cleanup = true)
                    Log.i("SeliaSpeakQA", "raw_recovery stage=rejected_preview_retry cleanup_committed=true undo_restored=true")
                    return
                }
                record("en_raw_recovery", speech, stopLabel, hasOriginal)
                check(SpeakSettings.load(context) == config) { "Dictation settings changed during the control" }
                val configuredCleanup = configure(true)
                record("en_raw_recovery", speech, stopLabel, hasOriginal,
                    { it == " cancel the appointment " }, cleanup = true)
                Log.i("SeliaSpeakQA", "raw_recovery stage=undo_restored original_text_and_selection=true")
                if (!previewAfterStop) record("en_raw_recovery", speech, stopLabel, hasOriginal,
                    { it == " cancel the appointment " }, cleanup = true, rawWriteFailure = RawWriteFailure.REJECTED)
                record("en_raw_recovery", speech, stopLabel, hasOriginal,
                    { it == " cancel the appointment " }, cleanup = true, moveCaretAfterCleanup = !previewAfterStop,
                    cancelDuringCleanup = previewAfterStop)
                check(SpeakSettings.load(context) == configuredCleanup) { "Dictation settings changed during cleanup" }
            } else if (contextualFixture) {
                val fixture = pinnedFixture(context, "context-cleanup/cs-weekday.wav",
                    "08b6aca596c46f47dca3a10e3acebb4a0f5477ba9e14da4e63ec82782af26a3a")
                val allowed = setOf(" kácení bylo naplánováno na úterý ", " kácení bylo naplánované na úterý ")
                val speech = FloatArray(AudioCapture.SAMPLE_RATE / 2) + fixture + FloatArray(AudioCapture.SAMPLE_RATE)
                val containsSpokenError: (String) -> Boolean = { " bylo napalované na " in it }
                // Check what final recognition writes before measuring any effect from cleanup.
                record("cs_context", speech, stopLabel, containsSpokenError)
                check(SpeakSettings.load(context) == config) { "Dictation settings changed during the control" }
                val configuredCleanup = checkNotNull(configure)(true)
                val keepOriginal = InstrumentationRegistry.getArguments().getString("contextualKeepOriginal") == "true"
                record("cs_context", speech, stopLabel, containsSpokenError, { it in allowed }, cleanup = true,
                    keepOriginalDuringCleanup = keepOriginal)
                check(SpeakSettings.load(context) == configuredCleanup) { "Dictation settings changed during cleanup" }
            } else if (delayFinalWrite) {
                val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                record("en_late_final", english, stopLabel, matches = {
                    " country can do for you " in it && " do for your country " in it
                }, previewExpected = false)
            } else if (busyPreviewDetector) {
                val detector = requireNotNull(ModelCatalog.byId(config.detectorModelId))
                val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                val exactEnglish: (String) -> Boolean = { it.trim() == LOOPBACK_ENGLISH_REFERENCE }
                suspend fun recordWithoutPreview(): AccessibilityNodeInfo {
                    val start = automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                    val since = System.currentTimeMillis()
                    start.click()
                    automation.awaitControl(stopLabel)
                    withTimeout(english.size * 1_000L / AudioCapture.SAMPLE_RATE + 4_000) { playPublicFixture(english) }
                    automation.awaitRoutingLog(since, "preview detector deferred until Stop")
                    return automation.awaitControl(stopLabel, editorMatches = ::restored)
                }
                val stop = SpeechLanguageDetector(context, detector).use { recordWithoutPreview() }
                val ending = SystemClock.elapsedRealtime()
                stop.click()
                automation.awaitControl(undoLabel, editorMatches = { exactEnglish(insertedWords(it)) }).click()
                val undoMs = SystemClock.elapsedRealtime() - ending
                automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                Log.i("SeliaSpeakQA", "busy_routed_detector all_english_words=true undo_restored=true stop_to_undo_ms=$undoMs")
                SpeechLanguageDetector(context, detector).use {
                    val stillBusy = recordWithoutPreview()
                    val message = context.getString(R.string.dictation_detector_failed)
                    automation.executeAndWaitForEvent({ stillBusy.click() }, { event ->
                        event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                            event.packageName?.toString() == context.packageName &&
                            event.text.any { it.toString() == message }
                    }, 20_000).recycle()
                    automation.awaitControl(startLabel, without = undoLabel, editorMatches = ::restored)
                }
                Log.i("SeliaSpeakQA", "busy_routed_detector persistent_failure_reported=true editor_unchanged=true")
                record("en_detector_available", english, stopLabel, matches = { " country can do for you " in it },
                    matchesFinal = exactEnglish)
                check(SpeakSettings.load(context) == config) { "Dictation settings changed during the test" }
            } else if (batchRouteOnly) {
                recordBatchRoute()
            } else if (streamingBilingual) {
                recordStreamingBilingual()
            } else if (continuousBilingual) {
                recordContinuousBilingual()
            } else if (englishRoutingEditor) {
                recordEnglishRouting()
            } else if (parakeetSplit) {
                recordParakeetBilingual()
            } else if (capturedEndings != null) {
                recordCapturedEndings(capturedEndings)
            } else if (reverseRouteChange) {
                recordReverseHandoff()
            } else if (lateLanguageChange) {
                recordLateLanguageChange()
            } else if (finalRouteChange) {
                val samples = routeHandoffFixture(context)
                suspend fun recordHandoff(observe: ((String) -> Unit)? = null) {
                    record("route_handoff", samples, stopLabel,
                        matches = { it.isNotBlank() },
                        matchesFinal = { words ->
                            (!checkHandoffEnglish || hasHandoffEnglishOpening(words)) && words.endsWith(" rozhodnutí soudu ") &&
                                handoffCzechEdits(words)?.let { it <= 2 } == true
                        }, onCommittedWords = observe,
                        routingLogBeforeEnd = "preview model=zipformer-en-streaming language=en",
                        routingLogAfterEnd = if (config.routingFallbackOnLanguageChange) {
                            "final model=${ModelCatalog.ORUKEET_MODEL_ID} language=null"
                        } else "final model=${config.routes.getValue("cs")} language=cs",
                    )
                }
                if (auditEnding) {
                    require(checkHandoffEnglish) { "The bilingual ending audit requires an Orukeet Czech route" }
                    val reference = "after early nightfall the yellow lamp $czechReference"
                    auditRoutedCzechEnding(context, 1, reference, auditReplayModel()) { recordHandoff(it) }
                } else recordHandoff()
            } else if (routedCorpus) {
                recordCorpus()
            } else {
                suspend fun recordStandardCases() {
                    val english = pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
                    val czech = pinnedFixture(context, "parakeet-cs.wav", PARAKEET_CZECH_SHA256).apply {
                        // The isolated Czech overlay control uses 10 dB of gain.
                        val gain = 10f.pow(10f / 20f)
                        for (index in indices) this[index] *= gain
                    }
                    val englishMatches: (String) -> Boolean = { " country can do for you " in it }
                    val englishFinal: (String) -> Boolean = { englishMatches(it) && " do for your country " in it }
                    val czechAnchors = listOf(" kácení ", " naplánováno ", " úterý ", " rozhodnutí ")
                    val czechMatches: (String) -> Boolean = { words -> czechAnchors.count { it in words } >= 2 }
                    if (routed) {
                        val previewAudit = auditArguments.getString("routedPreviewAudit") == "true"
                        require(!previewAudit || !replayRoutingAudio && !routedSoak && "cs" in config.routes) {
                            "The routed preview audit requires acoustic Czech and English recordings"
                        }
                        val enReference = LOOPBACK_ENGLISH_REFERENCE
                        val routedEnglishFinal: (String) -> Boolean = { it.trim() == enReference }
                        suspend fun recordEnglish() {
                            val model = checkNotNull(ModelCatalog.byId(config.routes["en"]))
                            record("en", english, stopLabel, englishMatches, routedEnglishFinal,
                                previewExpected = model.directLivePreview && !routedSoak,
                                diagnosePreview = previewAudit && model.directLivePreview,
                                routedReference = enReference,
                                routingLogAfterEnd = "final model=${model.id} language=en")
                        }
                        if (auditArguments.getString("routedOrukeetCleanup") == "true") {
                            recordRoutedCleanup(czech, czechMatches)
                            return
                        }
                        if ("cs" in config.routes) {
                            val expectOrukeetPreview = previewAudit || auditArguments.getString("routedOrukeetPreview") == "true"
                            val longCzech = auditArguments.getString("routedLongCzech") == "true"
                            val czechPlayback = if (auditArguments.getString("routedCzechTrimLead") == "true") {
                                val start = SpeechGate().speechRange(czech, AudioCapture.SAMPLE_RATE).routingStart
                                czech.copyOfRange(start, czech.size)
                            } else czech
                            if (!expectOrukeetPreview && !routedSoak) recordEnglish()
                            if (expectOrukeetPreview) {
                                check(config.routes["cs"] == ModelCatalog.ORUKEET_MODEL_ID)
                                if (!longCzech && !previewAudit) {
                                    record("cs_preview_cancel", czechPlayback, cancelLabel, czechMatches)
                                    Log.i("SeliaSpeakQA", "routed_overlay stage=czech_preview_cancel original_text_and_caret=true")
                                }
                            }
                            suspend fun recordCzech(observe: ((String) -> Unit)? = null) {
                                val playback = if (longCzech) {
                                    czechPlayback + FloatArray(AudioCapture.SAMPLE_RATE) + czechPlayback
                                } else czechPlayback
                                val reference = if (longCzech) "$czechReference $czechReference" else czechReference
                                val maximumEdits = if (longCzech) 4 else 2
                                val matchesPreview: (String) -> Boolean = if (longCzech) {
                                    { words -> words.split(" kácení ").size >= 3 }
                                } else czechMatches
                                record(if (longCzech) "cs_long" else "cs", playback, stopLabel, matchesPreview,
                                    { " kácení " in it && " soudu " in it && wordEdits(reference, it.trim()) <= maximumEdits },
                                    previewExpected = expectOrukeetPreview || phraseProbe == "candidate",
                                    diagnosePreview = previewAudit || phraseProbe == "candidate",
                                    routingLogAfterEnd = "final model=${config.routes.getValue("cs")} language=cs",
                                    routedReference = reference, onCommittedWords = observe)
                            }
                            if (phraseProbe == "interrupt") {
                                // The pinned utterance ends by 8.2 s. Keep 600 ms of context before the later noise.
                                val phraseAudio = czechPlayback.copyOf(AudioCapture.SAMPLE_RATE * 88 / 10)
                                record("cs", phraseAudio, cancelLabel, czechMatches, previewExpected = false)
                                record("cs", phraseAudio, stopLabel, czechMatches,
                                    matchesFinal = { " kácení " in it && " soudu " in it && wordEdits(czechReference, it.trim()) <= 2 },
                                    previewExpected = false, routedReference = czechReference,
                                    routingLogAfterEnd = "final model=${config.routes.getValue("cs")} language=cs",
                                    onCommittedWords = { words -> logParakeetPhraseDigest("mode=interrupt", words) })
                            } else if (phraseProbe != null) {
                                repeat(3) { index ->
                                    recordCzech { words -> logParakeetPhraseDigest("mode=$phraseProbe pass=${index + 1}", words) }
                                }
                            } else if (routedSoak) {
                                recordSoak(::recordEnglish) { recordCzech() }
                            } else if (auditEnding) {
                                val replayModel = auditReplayModel()
                                repeat(3) { index ->
                                    auditRoutedCzechEnding(context, index + 1, czechReference, replayModel) { observe ->
                                        recordCzech(observe)
                                    }
                                }
                            } else recordCzech()
                        } else if (auditArguments.getString("missingFallbackOverlay") == "true") {
                            val fallback = checkNotNull(SpeakSettings.automaticFallbackModel(config))
                            check(!ModelRepository(context).isInstalled(fallback))
                            checkUnmatchedCzechRoute(czech, fallback)
                        } else if (config.routingAutomaticFallback) {
                            val expectPreview = fallbackPreviewProbe == "candidate" && !competingFallbackRoute
                            val model = ModelCatalog.ORUKEET_MODEL_ID
                            val previewLog = when {
                                expectPreview -> "preview model=$model language=null"
                                competingFallbackRoute -> "preview retry language=sk"
                                else -> null
                            }
                            if (shortFallbackStop) {
                                val short = czech.copyOf(AudioCapture.SAMPLE_RATE * 5)
                                record("cs_short_fallback", short, stopLabel, matches = { " kácení bylo " in it },
                                    previewExpected = false, routingLogBeforeEnd = if (expectEarlyFallbackOpen) {
                                        "preview fallback opening"
                                    } else "preview fallback verified",
                                    routingLogAfterEnd = "final model=$model language=null")
                            }
                            if (expectPreview) {
                                record("cs_fallback_cancel", czech, cancelLabel, czechMatches, routingLogBeforeEnd = previewLog)
                            }
                            record("cs", czech, stopLabel,
                                matches = czechMatches,
                                matchesFinal = { wordEdits(czechReference, it.trim()) <= 2 },
                                previewExpected = expectPreview, routedReference = czechReference,
                                routingLogBeforeEnd = previewLog, routingLogAfterEnd = "final model=$model language=null",
                                onCommittedWords = if (fallbackPreviewProbe != null) { words ->
                                    val digest = MessageDigest.getInstance("SHA-256").digest(words.toByteArray())
                                        .joinToString("") { "%02x".format(it) }
                                    Log.i("SeliaSpeakQA", "fallback_preview_transcript normalized_sha256=$digest")
                                } else null)
                        } else {
                            checkUnmatchedCzechRoute(czech)
                        }
                        if (!routedSoak) recordEnglish()
                    } else {
                        record("en", english, stopLabel, englishMatches, englishFinal)
                        record("cs", czech, cancelLabel, czechMatches)
                        record("en_cs", english + FloatArray(AudioCapture.SAMPLE_RATE * 3 / 2) + czech, stopLabel,
                            matches = { englishMatches(it) && czechMatches(it) },
                            matchesFinal = { englishFinal(it) && czechMatches(it) })
                    }
                    check(SpeakSettings.load(context) == config) { "Dictation settings changed during the test" }
                    check(routedMismatches.isEmpty()) { "Routed transcript accuracy checks failed for $routedMismatches" }
                }
                recordStandardCases()
            }
        } finally {
            try {
                val editorWindow = automation.windows.focusedTestEditor(context.packageName)?.windowId
                context.startActivity(editorIntent.putExtra(OverlayPowerEditorActivity.CLOSE, true))
                if (editorWindow != null) withTimeout(10_000) {
                    while (automation.windows.any { it.id == editorWindow }) delay(100)
                }
            } finally {
                serviceInfo.flags = previousFlags
                automation.serviceInfo = serviceInfo
            }
        }
    }

    private suspend fun auditParakeetCapture(
        context: Context, fixture: String, choice: RecognitionChoice, speech: CapturedSpeech, reference: String, committed: String,
        alignedCut: Int? = null,
    ) {
        val recognition = DictationRecognition(context)
        val ordinary = speech.bounds.audio
        val caller = coroutineContext
        val span = if (speech.bounds.ordinaryOnset && ordinary.first == speech.bounds.routingStart) {
            parakeetV3DecodeSpan(context.assets, speech.samples, ordinary, caller::ensureActive)
        } else ordinary
        fun report(mode: String, words: String) {
            Log.i("SeliaSpeakQA", "parakeet_capture_replay fixture=$fixture mode=$mode captured=${speech.samples.size} " +
                "ordinary=$ordinary v3_span=$span edits=${wordEdits(reference, words)} " +
                "matches_editor=${committed == words} text=$words")
        }
        DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
            recognition.nativeWork.withLock {
                files.verify(choice.model)
                recognition.openSpeechModel(choice).use { engine ->
                    val edge = choice.language == null
                    if (edge) {
                        val rate = AudioCapture.SAMPLE_RATE
                        val bounds = speech.bounds
                        val end = minOf(ordinary.last + 1, bounds.routingEndLimit, bounds.routingStart + bounds.routingSamples)
                        val gate = SpeechGate()
                        val pause = gate.languagePauseMidpoint(speech.samples, rate,
                            ordinary.first + 2 * rate until end - 2 * rate, caller::ensureActive)
                        if (pause != null) {
                            val localStart = maxOf(ordinary.first, pause - 3 * rate)
                            val localSpeech = gate.findSpeechRange(speech.samples, rate, startInclusive = localStart,
                                endExclusive = pause, checkpoint = caller::ensureActive)
                            val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
                            files.verify(detector)
                            val (before, after) = engine.withVoxLinguaDetector(detector) { detect ->
                                check(VoxLinguaDetector.observeScoresForTest == null)
                                var scores = ""
                                VoxLinguaDetector.observeScoresForTest = { labels, values, _ ->
                                    scores = "en=${values[labels.indexOf("en")]} cs=${values[labels.indexOf("cs")]} best=${values.max()}"
                                }
                                try {
                                    val before = listOf(6, 4, 3, 2).associateWith { seconds ->
                                        val label = detect(speech.samples.copyOfRange(maxOf(ordinary.first, pause - seconds * rate), pause))
                                        Log.i("SeliaSpeakQA", "parakeet_editor_pause_score fixture=$fixture window=before_$seconds label=$label $scores")
                                        label
                                    }
                                    val after = detect(speech.samples.copyOfRange(pause, minOf(end, pause + 6 * rate)))
                                    Log.i("SeliaSpeakQA", "parakeet_pause_audit fixture=$fixture aligned=$alignedCut " +
                                        "pause=$pause before=$before after=$after before_speech_samples=${localSpeech?.routingSamples}")
                                    before to after
                                } finally {
                                    VoxLinguaDetector.observeScoresForTest = null
                                }
                            }
                            if (edge && before[6] != after && after != null && before[3] == after) {
                                val legacy = transcribeRoutedAudio(span, pause) { range ->
                                    engine.transcribe(speech.samples, splitOrukeetAtPauses = true, span = range)
                                }
                                report("v3_pause_$pause", legacy.text.wordsOnly())
                            }
                        }
                    }
                    val words = engine.transcribe(speech.samples, splitOrukeetAtPauses = true, span = span,
                        recoverParakeetEdge = edge).text.wordsOnly()
                    report("v3_span", words)
                    if (span != ordinary) {
                        report("v3_ordinary", engine.transcribe(speech.samples, splitOrukeetAtPauses = true, span = ordinary,
                            recoverParakeetEdge = edge).text.wordsOnly())
                    }
                    if (choice.language == "cs" && span != speech.samples.indices) {
                        if (span.first > 0) report("v3_capture_lead", engine.transcribe(speech.samples,
                            splitOrukeetAtPauses = true, span = 0..span.last).text.wordsOnly())
                        if (span.last < speech.samples.lastIndex) report("v3_capture_tail", engine.transcribe(speech.samples,
                            splitOrukeetAtPauses = true, span = span.first..speech.samples.lastIndex).text.wordsOnly())
                        report("v3_full_capture", engine.transcribe(speech.samples, splitOrukeetAtPauses = true).text.wordsOnly())
                        val padded = FloatArray(speech.samples.size)
                        speech.samples.copyInto(padded, span.first, span.first, span.last + 1)
                        report("v3_zero_surround", engine.transcribe(padded, splitOrukeetAtPauses = true).text.wordsOnly())
                    }
                    if (edge) {
                        if (wordEdits(reference, words) > 2) {
                            report("v3_no_edge_recovery", engine.transcribe(speech.samples,
                                splitOrukeetAtPauses = true, span = span).text.wordsOnly())
                            if (span != speech.samples.indices) report("v3_full_capture", engine.transcribe(speech.samples,
                                splitOrukeetAtPauses = true, recoverParakeetEdge = true).text.wordsOnly())
                        }
                        if (alignedCut != null && alignedCut > span.first && alignedCut <= span.last) {
                            val opening = engine.transcribe(speech.samples, splitOrukeetAtPauses = true,
                                span = span.first until alignedCut).text.wordsOnly()
                            val ending = engine.transcribe(speech.samples, splitOrukeetAtPauses = true,
                                span = alignedCut..span.last).text.wordsOnly()
                            report("v3_aligned_cut_$alignedCut", "$opening $ending".trim())
                        } else {
                            Log.i("SeliaSpeakQA", "parakeet_capture_replay fixture=$fixture mode=alignment_unavailable")
                        }
                    }
                }
            }
            val alternatives = listOfNotNull(ModelCatalog.ORUKEET_MODEL_ID,
                ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID.takeIf { choice.language == "cs" })
            for (id in alternatives) {
                val alternative = RecognitionChoice(checkNotNull(ModelCatalog.byId(id)), choice.language)
                val replay = recognition.recognizeBatch(alternative, files::verify) { speech }
                report(id, checkNotNull(replay.result).text.wordsOnly())
            }
        }
    }

    private suspend fun auditCausalParakeetPreview(
        context: Context, config: SpeakConfig, choice: RecognitionChoice, speech: CapturedSpeech,
        arrivals: List<Pair<Int, Long>>, deadline: Long, fixture: String, openingLanguage: String, reference: String,
        fixtureOpeningSamples: Int?, seamAudit: Boolean,
    ) {
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val recognition = DictationRecognition(context)
        val detector = requireNotNull(ModelCatalog.byId(config.detectorModelId))
        val available = arrivals.filter { (count, time) ->
            count in (3 * rate)..speech.samples.size && time in (deadline - 3_500) until deadline
        }
        check(available.isNotEmpty())
        DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
            recognition.nativeWork.withLock {
                files.verify(detector)
                files.verify(choice.model)
                val openingAt = SystemClock.elapsedRealtime()
                recognition.openSpeechModel(choice).use { engine ->
                    val openMs = SystemClock.elapsedRealtime() - openingAt
                    engine.withVoxLinguaDetector(detector) { detect ->
                        if (seamAudit) {
                            val seam = findTimedLanguageSeam(speech.samples, arrivals, deadline, config.routes.keys, openMs, detect)
                            Log.i("SeliaSpeakQA", "acoustic_seam fixture=$fixture open_ms=$openMs " +
                                "start=${seam?.sample} before=${seam?.before} after=${seam?.after} " +
                                "decision_slack_ms=${seam?.let { deadline - it.readyAt }}")
                            if (seam != null) {
                                val openingAt = SystemClock.elapsedRealtime()
                                val openingWords = engine.transcribe(speech.samples.copyOf(seam.sample),
                                    splitOrukeetAtPauses = false).text.wordsOnly()
                                val openingMs = SystemClock.elapsedRealtime() - openingAt
                                for ((count, arrival) in available) {
                                    if (count < seam.sample + rate / 2) continue
                                    val ending = speech.samples.copyOfRange(seam.sample, count)
                                    val tailAt = SystemClock.elapsedRealtime()
                                    val endingWords = engine.transcribe(ending, splitOrukeetAtPauses = false).text.wordsOnly()
                                    val tailMs = SystemClock.elapsedRealtime() - tailAt
                                    val completeAt = maxOf(arrival, seam.readyAt + openingMs) + tailMs
                                    val edits = wordEdits(reference, "$openingWords $endingWords".trim())
                                    Log.i("SeliaSpeakQA", "acoustic_seam_decode fixture=$fixture samples=$count " +
                                        "opening_ms=$openingMs suffix_ms=$tailMs slack_ms=${deadline - completeAt} edits=$edits")
                                }
                            }
                            return@withVoxLinguaDetector
                        }
                        val first = speech.samples.copyOfRange(0, 3 * rate)
                        val measuredOpening = detect(first)
                        Log.i("SeliaSpeakQA", "causal_parakeet fixture=$fixture open_ms=$openMs " +
                            "initial_label=$measuredOpening provisional_label=$openingLanguage")
                        if (fixtureOpeningSamples != null) {
                            // Fixture length supplies the seam only to bound the cost of a cached opening.
                            val onset = gate.speechRange(first, rate).routingStart
                            val seam = onset + fixtureOpeningSamples
                            val openingArrival = arrivals.first { it.first >= seam }.second
                            val openAfterHint = arrivals.first { it.first >= onset + 3 * rate }.second + openMs
                            val opening = speech.samples.copyOf(seam)
                            val openingAt = SystemClock.elapsedRealtime()
                            val openingWords = engine.transcribe(opening, splitOrukeetAtPauses = false).text.wordsOnly()
                            val openingMs = SystemClock.elapsedRealtime() - openingAt
                            val openingReady = openingArrival + openingMs
                            val coldOpeningReady = maxOf(openingArrival, openAfterHint) + openingMs
                            for ((count, arrival) in available) {
                                if (count < seam + rate / 2) continue
                                val ending = speech.samples.copyOfRange(seam, count)
                                val tailAt = SystemClock.elapsedRealtime()
                                val endingWords = engine.transcribe(ending, splitOrukeetAtPauses = false).text.wordsOnly()
                                val tailMs = SystemClock.elapsedRealtime() - tailAt
                                val estimate = maxOf(arrival, openingReady) + tailMs
                                val coldEstimate = maxOf(arrival, coldOpeningReady) + tailMs
                                val edits = wordEdits(reference, "$openingWords $endingWords".trim())
                                Log.i("SeliaSpeakQA", "causal_parakeet fixture=$fixture strategy=fixture_seam " +
                                    "samples=$count seam=$seam opening_ms=$openingMs elapsed_ms=$tailMs " +
                                    "budget_ms=${deadline - arrival} slack_ms=${deadline - estimate} " +
                                    "cold_slack_ms=${deadline - coldEstimate} edits=$edits")
                            }
                        }
                        for ((index, sample) in available.withIndex()) {
                            if (index % 2 != 0 && index != available.lastIndex) continue
                            val (count, arrival) = sample
                            val prefix = speech.samples.copyOf(count)
                            val bounds = gate.speechRange(prefix, rate)
                            val budget = deadline - arrival
                            val cpuAt = Process.getElapsedCpuTime()
                            val started = SystemClock.elapsedRealtime()
                            val routed = try {
                                recognition.finishWithOpenModel(config, engine, CapturedSpeech(prefix, bounds),
                                    previewLanguage = openingLanguage, preparedParakeetLanguage = openingLanguage,
                                    detectLanguage = { detect(it) })
                            } catch (_: MissingLanguageRouteException) {
                                null
                            }
                            val elapsed = SystemClock.elapsedRealtime() - started
                            val cpuMs = Process.getElapsedCpuTime() - cpuAt
                            val words = routed?.result?.text?.wordsOnly()
                            val edits = words?.let { wordEdits(reference, it) }
                            Log.i("SeliaSpeakQA", "causal_parakeet fixture=$fixture strategy=route samples=$count " +
                                "model=${routed?.choice?.model?.id} budget_ms=$budget elapsed_ms=$elapsed cpu_ms=$cpuMs " +
                                "slack_ms=${budget - elapsed} edits=$edits")

                            val edgeCpuAt = Process.getElapsedCpuTime()
                            val edgeAt = SystemClock.elapsedRealtime()
                            val edge = engine.transcribe(prefix, splitOrukeetAtPauses = false, span = bounds.audio,
                                recoverParakeetEdge = true).text.wordsOnly()
                            val edgeMs = SystemClock.elapsedRealtime() - edgeAt
                            val edgeCpu = Process.getElapsedCpuTime() - edgeCpuAt
                            Log.i("SeliaSpeakQA", "causal_parakeet fixture=$fixture strategy=edge samples=$count " +
                                "budget_ms=$budget elapsed_ms=$edgeMs cpu_ms=$edgeCpu slack_ms=${budget - edgeMs} " +
                                "edits=${wordEdits(reference, edge)}")
                        }
                    }
                }
            }
        }
    }

    private data class TimedLanguageSeam(val sample: Int, val before: String, val after: String, val readyAt: Long)

    private fun findTimedLanguageSeam(
        audio: FloatArray, arrivals: List<Pair<Int, Long>>, deadline: Long, routes: Set<String>,
        recognizerOpenMs: Long, detect: (FloatArray) -> String?,
    ): TimedLanguageSeam? {
        val rate = AudioCapture.SAMPLE_RATE
        val gate = SpeechGate()
        val onset = gate.findSpeechRange(audio, rate, endExclusive = minOf(3 * rate, audio.size))?.routingStart
            ?: return null
        val openingEnd = onset + 3 * rate
        val initialArrival = arrivals.firstOrNull { it.first >= openingEnd }?.second ?: return null
        if (openingEnd > audio.size || initialArrival >= deadline) return null
        val initialAt = SystemClock.elapsedRealtime()
        val opening = detect(audio.copyOfRange(onset, openingEnd))?.takeIf { it in routes } ?: return null
        var readyAt = initialArrival + (SystemClock.elapsedRealtime() - initialAt) + recognizerOpenMs
        var openingCenter = onset + 3 * rate / 2
        var alternative: String? = null
        var alternativeCenter = 0
        var next = openingEnd + rate / 2
        val window = 3 * rate / 2
        for ((end, received) in arrivals) {
            if (end < next || end > audio.size || received >= deadline) continue
            val start = end - window
            next = end + rate / 2
            if (gate.findSpeechRange(audio, rate, endExclusive = end, startInclusive = start) == null) {
                alternative = null
                continue
            }
            val callAt = SystemClock.elapsedRealtime()
            val language = detect(audio.copyOfRange(start, end))
            readyAt = maxOf(readyAt, received) + SystemClock.elapsedRealtime() - callAt
            if (readyAt >= deadline) break
            val center = (start + end) / 2
            if (language in routes && language != opening && language == alternative) {
                val middle = (openingCenter + alternativeCenter) / 2
                val frame = rate / 50
                val lower = maxOf(onset, middle - rate * 160 / 1_000)
                val upper = minOf(end - frame, middle + rate * 160 / 1_000)
                val split = (lower..upper step frame).minBy { index ->
                    var sum = 0.0
                    var energy = 0.0
                    for (sample in index until index + frame) {
                        val value = audio[sample].toDouble()
                        sum += value
                        energy += value * value
                    }
                    energy - sum * sum / frame
                } + frame / 2
                return TimedLanguageSeam(split, opening, checkNotNull(language), readyAt)
            }
            if (language == opening) openingCenter = center
            alternative = language?.takeIf { it in routes && it != opening }
            alternativeCenter = center
        }
        return null
    }

    private suspend fun auditMonolingualSeams(context: Context, config: SpeakConfig, language: String, fixture: FloatArray) {
        val arrivals = ConcurrentLinkedQueue<Pair<Int, Long>>()
        var received = 0
        val captured = recordPublicFixture(context, fixture, onChunk = { count ->
            received += count
            arrivals.add(received to SystemClock.elapsedRealtime())
        })
        val deadline = SystemClock.elapsedRealtime()
        val spec = requireNotNull(ModelCatalog.byId(config.detectorModelId))
        DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
            val recognition = DictationRecognition(context)
            recognition.nativeWork.withLock {
                files.verify(spec)
                SpeechLanguageDetector(context, spec).use { detector ->
                    detector.prepareVoxLingua()
                    val seam = findTimedLanguageSeam(captured, arrivals.toList(), deadline, config.routes.keys, 0, detector::detect)
                    Log.i("SeliaSpeakQA", "acoustic_seam_control language=$language start=${seam?.sample} after=${seam?.after}")
                    check(seam == null) { "A monolingual microphone capture produced a language change" }
                }
            }
        }
    }

    private suspend fun auditContinuousBilingual(
        context: Context, choice: RecognitionChoice, audio: CapturedSpeech, playback: FloatArray,
        reference: String, committed: String, order: String, microphone: Boolean,
    ) {
        val arguments = InstrumentationRegistry.getArguments()
        val recognition = DictationRecognition(context)
        DictationModelFiles(ModelRepository(context)::acquireVerified).use { files ->
            recognition.nativeWork.withLock {
                files.verify(choice.model)
                recognition.openSpeechModel(choice).use { engine ->
                    val span = orukeetDecodeSpan(audio)
                    var recovery = "none"
                    val replay = engine.transcribe(audio.samples, splitOrukeetAtPauses = true,
                        span = span, onOrukeetRecoveryForTest = { recovery = it }).text.wordsOnly()
                    check(replay == committed) { "The editor and exact microphone replay differ" }
                    val withoutRecovery = engine.transcribe(audio.samples, splitOrukeetAtPauses = true,
                        recoverOrukeetOmissions = false, span = span).text.wordsOnly()
                    val digital = engine.transcribe(SpeechGate().trim(playback, AudioCapture.SAMPLE_RATE)).text.wordsOnly()
                    Log.i("SeliaSpeakQA", "continuous_overlay order=$order microphone=$microphone " +
                        "digital_edits=${wordEdits(reference, digital)} recovery=$recovery " +
                        "without_recovery_edits=${wordEdits(reference, withoutRecovery)} " +
                        "editor_edits=${wordEdits(reference, committed)} undo_restored=true editor_matches=true")
                    if (arguments.getString("continuousBilingualInteriorProbe") == "true") {
                        val oldText = engine.transcribe(audio.samples, splitOrukeetAtPauses = true,
                            span = span, recoverOrukeetInterior = false).text.wordsOnly()
                        val zeroEdges = audio.samples[span.first] == 0f && audio.samples[span.last] == 0f
                        Log.i("SeliaSpeakQA", "continuous_interior order=$order microphone=$microphone " +
                            "zero_edges=$zeroEdges changed_words=${oldText != replay} " +
                            "baseline_edits=${wordEdits(reference, oldText)} current_edits=${wordEdits(reference, replay)}")
                    }
                }
            }
        }
    }

    private class OrukeetPauseStop(val models: List<ModelSpec>) {
        val verifications = ConcurrentHashMap<String, Pair<Boolean, Long>>()
        val finalDecodes = AtomicInteger()
        val speech = AtomicReference<CapturedSpeech?>()
        // Each clause keeps the number of final decodes that had started before it.
        val clauses = ConcurrentLinkedQueue<Triple<Int, IntRange, Boolean>>()
        val pauses = ConcurrentLinkedQueue<Triple<Int, IntRange?, Boolean>>()
        val prepared = ConcurrentLinkedQueue<Boolean>()
        @Volatile var started = 0L
        @Volatile var stopAt = 0L
        @Volatile var emptyEndingRecovered = false
        @Volatile var preview: String? = null
        @Volatile var committed: String? = null
        @Volatile var replay: Pair<String, List<Pair<IntRange, Boolean>>>? = null
    }

    // Repeat the power benchmark's first file checks and keep every observation in memory.
    private suspend fun observeOrukeetPauseStop(
        context: Context, automation: UiAutomation, stop: OrukeetPauseStop, record: suspend () -> Unit,
    ) {
        val repository = ModelRepository(context)
        (stop.models + ModelCatalog.formatter).forEach(repository::forgetRecentVerificationForTest)
        val since = System.currentTimeMillis()
        check(ModelRepository.observeVerificationForTest == null)
        ModelRepository.observeVerificationForTest = { spec, reused ->
            stop.verifications.putIfAbsent(spec.id, reused to SystemClock.elapsedRealtime())
        }
        try {
            observeOrukeetPauseDecode(stop, record)
        } finally {
            ModelRepository.observeVerificationForTest = null
        }
        // Read the route log before the replays add more lines to the ring buffer.
        stop.emptyEndingRecovered = automation.awaitRoutingLog(since,
            "recovered empty ending model=${ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID}", timeoutMs = 800, required = false)
    }

    private suspend fun observeOrukeetPauseDecode(stop: OrukeetPauseStop, record: suspend () -> Unit) {
        check(LocalRecognizer.observeOrukeetClauseForTest == null && DictationRecognition.observeConfirmedPauseForTest == null)
        check(VoiceAccessibilityService.orukeetWarmupForTest.compareAndSet(null) { decoded -> stop.prepared.add(decoded) })
        val batch = DictationRecognition.observeBatchAudioForTest
        stop.started = SystemClock.elapsedRealtime()
        DictationRecognition.observeBatchAudioForTest = { choice, speech ->
            stop.speech.set(speech)
            stop.finalDecodes.incrementAndGet()
            batch?.invoke(choice, speech)
        }
        LocalRecognizer.observeOrukeetClauseForTest = { range, blank ->
            stop.clauses.add(Triple(stop.finalDecodes.get(), range, blank))
        }
        DictationRecognition.observeConfirmedPauseForTest = { pause, retry, live -> stop.pauses.add(Triple(pause, retry, live)) }
        try {
            record()
        } finally {
            LocalRecognizer.observeOrukeetClauseForTest = null
            DictationRecognition.observeConfirmedPauseForTest = null
            DictationRecognition.observeBatchAudioForTest = batch
            VoiceAccessibilityService.orukeetWarmupForTest.set(null)
        }
    }

    private suspend fun replayOrukeetPauseStop(context: Context, stop: OrukeetPauseStop) {
        val speech = checkNotNull(stop.speech.get()) { "Mixed Stop did not capture the final audio" }
        val model = stop.models.single { it.id == ModelCatalog.ORUKEET_MODEL_ID }
        val clauses = mutableListOf<Pair<IntRange, Boolean>>()
        val words = checkNotNull(ModelRepository(context).acquireVerified(model)).use {
            LocalRecognizer(context, model, null).use { recognizer ->
                check(LocalRecognizer.observeOrukeetClauseForTest == null)
                LocalRecognizer.observeOrukeetClauseForTest = { range, blank -> clauses.add(range to blank) }
                try {
                    recognizer.transcribe(speech.samples, splitOrukeetAtPauses = true,
                        span = orukeetDecodeSpan(speech)).text.wordsOnly()
                } finally {
                    LocalRecognizer.observeOrukeetClauseForTest = null
                }
            }
        }
        stop.replay = words to clauses
    }

    // Uses production's own clauses and pause. A fixture alignment is not treated as the Czech boundary.
    private suspend fun auditOrukeetPauseStop(context: Context, round: Int, reference: String, stop: OrukeetPauseStop): Boolean {
        val checks = stop.verifications.toMap()
        // Like the power benchmark, each selected model must be checked from its files.
        val fullyVerified = stop.models.all { checks[it.id]?.first == false } && checks[ModelCatalog.formatter.id]?.first != true
        val verified = checks.entries.joinToString(",") { (id, result) ->
            "$id:${if (result.first) "reused" else "miss"}@${result.second - stop.started}ms"
        }
        val missing = stop.models.map { it.id }.filter { it !in checks }
        val decodes = stop.finalDecodes.get()
        val clauses = stop.clauses.toList()
        val stopClauses = clauses.filter { decodes > 0 && it.first == decodes }.map { it.second to it.third }
        fun clause(range: IntRange, blank: Boolean) = "${range.first}-${range.last + 1}${if (blank) ":blank" else ""}"
        val allClauses = clauses.joinToString(",", "[", "]") { (decode, range, blank) -> "$decode:${clause(range, blank)}" }
        val pauses = stop.pauses.joinToString(",", "[", "]") { (at, span, live) ->
            "$at:retry=${span?.let { clause(it, blank = false) }}:live=$live"
        }
        val (pauseAt, retry, _) = stop.pauses.lastOrNull() ?: Triple(null, null, null)
        val ending = stopClauses.lastOrNull()
        // Production retries a blank last clause after earlier words when it matches the confirmed ending.
        val endingRetryEligible = ending != null && retry != null && ending.second &&
            stopClauses.dropLast(1).any { !it.second } && ending.first.last == retry.last &&
            (ending.first.first == retry.first || ending.first.first == pauseAt)
        val opening = "$LOOPBACK_ENGLISH_REFERENCE "
        val committed = stop.committed.orEmpty()
        val preview = stop.preview.orEmpty().wordsOnly()
        val replay = stop.replay
        Log.i("SeliaSpeakQA", "orukeet_pause_fresh round=$round full_verification=$fullyVerified verified=$verified " +
            "missing=$missing stop_ms=${stop.stopAt - stop.started} prepared=${stop.prepared.toList()} " +
            "final_decodes=$decodes all_clauses=$allClauses " +
            "stop_clauses=${stopClauses.joinToString(",", "[", "]") { (range, blank) -> clause(range, blank) }} " +
            "pauses=$pauses ending_retry_eligible=$endingRetryEligible empty_ending_recovered=${stop.emptyEndingRecovered} " +
            "replay_same_as_editor=${replay?.let { it.first == committed }} " +
            "replay_clauses_match_stop=${replay?.let { it.second == stopClauses }} " +
            "preview_edits=${wordEdits(reference, preview)} final_edits=${wordEdits(reference, committed)}")
        Log.i("SeliaSpeakQA", "orukeet_pause_fresh round=$round preview_text=$preview final_text=$committed")
        val speech = stop.speech.get()
        val ranges = stopClauses.map { it.first }
        val (source, czech) = when {
            speech == null -> "no_final_audio" to null
            ranges.size >= 2 && pauseAt != null ->
                "stop_clause_nearest_pause" to (ranges.drop(1).minBy { abs(it.first - pauseAt) }.first..ranges.last().last)
            ranges.size == 2 -> "stop_second_clause" to ranges[1]
            ranges.size == 1 && pauseAt != null && pauseAt in ranges[0] ->
                "one_clause_from_confirmed_pause" to (pauseAt..ranges[0].last)
            ranges.isEmpty() -> "no_stop_clause" to null
            ranges.size == 1 -> "one_clause_without_pause" to null
            else -> "several_clauses_without_pause" to null
        }
        val czechReference = reference.removePrefix(opening)
        val editorCzech = committed.removePrefix(opening)
        Log.i("SeliaSpeakQA", "orukeet_pause_fresh_czech round=$round source=$source " +
            "range=${czech?.let { "${it.first}-${it.last + 1}" } ?: "unresolved"} pause=$pauseAt " +
            "english_opening_exact=${committed.startsWith(opening)} editor_cs_edits=${wordEdits(czechReference, editorCzech)}")
        if (speech != null && czech != null) {
            val repository = ModelRepository(context)
            for ((id, language) in listOf(ModelCatalog.ORUKEET_MODEL_ID to null, ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID to "cs")) {
                val model = checkNotNull(ModelCatalog.byId(id))
                val words = checkNotNull(repository.acquireVerified(model)).use {
                    LocalRecognizer(context, model, language).use { recognizer ->
                        recognizer.transcribe(speech.samples, splitOrukeetAtPauses = false, span = czech).text.wordsOnly()
                    }
                }
                Log.i("SeliaSpeakQA", "orukeet_pause_fresh_czech round=$round model=$id source=$source " +
                    "cs_edits=${wordEdits(czechReference, words)} same_as_editor_czech=${words == editorCzech} text=$words")
            }
        }
        return fullyVerified
    }

    private suspend fun auditRoutedCzechEnding(
        context: Context,
        round: Int,
        reference: String,
        replayModel: ModelSpec?,
        alignPause: ((FloatArray) -> Int?)? = null,
        onCzechComparison: (() -> Unit)? = null,
        onProductionReplay: ((String, List<Pair<IntRange, Boolean>>) -> Unit)? = null,
        record: suspend ((String) -> Unit) -> Unit,
    ) {
        val input = CompletableDeferred<Pair<RecognitionChoice, CapturedSpeech>>()
        val committed = CompletableDeferred<String>()
        check(DictationRecognition.observeBatchAudioForTest == null)
        DictationRecognition.observeBatchAudioForTest = { choice, speech -> input.complete(choice to speech) }
        val recordFailure = try {
            record { committed.complete(it) }
            null
        } catch (error: IllegalStateException) {
            if (error is CancellationException || !input.isCompleted || !committed.isCompleted) throw error
            // Replay the capture before reporting a failed editor assertion.
            error
        } finally {
            DictationRecognition.observeBatchAudioForTest = null
        }
        val (choice, captured) = withTimeout(5_000) { input.await() }
        val committedWords = withTimeout(5_000) { committed.await() }
        val mixed = choice.language == null && choice.model.id == ModelCatalog.ORUKEET_MODEL_ID
        check(!choice.model.streaming && (choice.language == "cs" || mixed))
        check(alignPause == null || mixed) { "The pause audit requires the mixed Orukeet route" }
        val ending = reference.split(' ').takeLast(2).joinToString(" ")
        if (alignPause == null && mixed && round > 1 && committedWords.endsWith(" $ending")) {
            recordFailure?.let { throw it }
            return
        }
        val pcm = captured.samples
        val orukeet = choice.model.id == ModelCatalog.ORUKEET_MODEL_ID
        val ordinarySpan = captured.bounds.audio
        val span = when {
            orukeet -> orukeetDecodeSpan(captured)
            choice.model.id == ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID -> fastConformerDecodeSpan(captured)
            else -> ordinarySpan
        }
        val opening = reference.split(' ').take(3).joinToString(" ")
        val early = (span.first - AudioCapture.SAMPLE_RATE / 50).coerceAtLeast(0)
        val paddedTail = pcm.copyOf().apply { fill(0f, fromIndex = span.last + 1) }
        val boundsVariants = listOf(
            Triple("production", pcm, span),
            Triple("captured_tail", pcm, span.first..pcm.lastIndex),
            Triple("silent_tail", paddedTail, span.first..pcm.lastIndex),
            Triple("earlier_start", pcm, early..span.last),
            Triple("full", pcm, pcm.indices),
        )
        val candidates = buildList {
            addAll(boundsVariants)
            if (span != ordinarySpan) add(Triple("ordinary_trim", pcm, ordinarySpan))
            if (orukeet) {
                add(Triple("no_recovery", pcm, span))
                add(Triple("strict_pauses", pcm, span))
                add(Triple("unsplit", pcm, span))
            }
        }
        val shorterTails = buildList {
            if (!mixed && InstrumentationRegistry.getArguments().getString("routedCzechShorterTail") == "true") {
                for (milliseconds in listOf(500, 1_000, 1_500)) {
                    val end = span.last + 1 - AudioCapture.SAMPLE_RATE * milliseconds / 1_000
                    if (end - span.first < AudioCapture.SAMPLE_RATE) continue
                    add(Triple("shorter_$milliseconds", pcm, span.first until end))
                    val silent = pcm.copyOf().apply { fill(0f, fromIndex = end, toIndex = span.last + 1) }
                    add(Triple("muted_$milliseconds", silent, span))
                }
            }
        }
        val repository = ModelRepository(context)
        val compareCzechDecoder = onCzechComparison != null
        val czechReference = reference.removePrefix("$LOOPBACK_ENGLISH_REFERENCE ")
        val editorCzech = committedWords.removePrefix("$LOOPBACK_ENGLISH_REFERENCE ")
        var czechSpans = emptyList<Pair<String, IntRange>>()
        var skippedComparison: String? = null
        suspend fun scoreCzechClauses(model: ModelSpec, recognizer: LocalRecognizer) {
            for ((variant, range) in czechSpans) {
                val words = recognizer.transcribe(pcm, splitOrukeetAtPauses = false, span = range).text.wordsOnly()
                Log.i("SeliaSpeakQA", "orukeet_pause_decoder round=$round model=${model.id} span=$variant " +
                    "first=${range.first} end=${range.last + 1} cs_edits=${wordEdits(czechReference, words)} " +
                    "same_as_editor_czech=${words == editorCzech} " +
                    "last_word_matches=${words.substringAfterLast(' ') == czechReference.substringAfterLast(' ')}")
                if (model == choice.model && variant == "clause") {
                    check(words == editorCzech) { "A separate Orukeet decode must reproduce the Czech clause" }
                }
            }
        }
        for (model in listOfNotNull(choice.model, replayModel)) {
            val inputs = when {
                compareCzechDecoder -> candidates.take(1)
                model == choice.model -> candidates
                model.id == ModelCatalog.ORUKEET_MODEL_ID -> listOf(
                    Triple("alternate_model", pcm, span),
                    Triple("alternate_no_recovery", pcm, span),
                    Triple("alternate_unsplit", pcm, span),
                )
                else -> listOf(Triple("alternate_model", pcm, span))
            } + shorterTails
            checkNotNull(repository.acquireVerified(model)).use {
                LocalRecognizer(context, model, choice.language.takeIf { model.manualLanguage }).use { recognizer ->
                    for ((name, samples, range) in inputs) {
                        val split = !name.endsWith("unsplit")
                        val tolerateClicks = name != "strict_pauses"
                        var decodes = 0
                        var recovery = "none"
                        val decodedClauses = if (alignPause != null && name == "production") {
                            check(LocalRecognizer.observeOrukeetClauseForTest == null)
                            mutableListOf<Pair<IntRange, Boolean>>().also { clauses ->
                                LocalRecognizer.observeOrukeetClauseForTest = { clause, blank -> clauses.add(clause to blank) }
                            }
                        } else null
                        val words = try {
                            recognizer.transcribe(samples, splitOrukeetAtPauses = split,
                                tolerateOrukeetClicks = tolerateClicks, recoverOrukeetOmissions = split && !name.endsWith("no_recovery"),
                                span = range,
                                onOrukeetRecoveryForTest = { recovery = it }, onDecodeForTest = { decodes++ }).text.wordsOnly()
                        } finally {
                            if (decodedClauses != null) LocalRecognizer.observeOrukeetClauseForTest = null
                        }
                        val segments = decodedClauses?.size ?: if (split && model.id == ModelCatalog.ORUKEET_MODEL_ID) {
                            orukeetRanges(samples, tolerateClicks, range).count()
                        } else null
                        val matchesEditor = words == committedWords
                        val matchesEnding = words.substringAfterLast(' ') == reference.substringAfterLast(' ')
                        Log.i("SeliaSpeakQA", "routed_czech_ending model=${model.id} round=$round mode=$name " +
                            "first=${range.first} end=${range.last + 1} samples=${pcm.size} " +
                            "words=${words.split(' ').count(String::isNotEmpty)} segments=$segments decodes=$decodes recovery=$recovery " +
                            "first_three_match=${words.startsWith("$opening ")} " +
                            "edits=${wordEdits(reference, words)} last_word_matches=$matchesEnding " +
                            "ending_matches=${words.endsWith(" $ending")} " +
                            "same_as_editor=$matchesEditor")
                        if (name == "production" && alignPause == null) {
                            check(matchesEditor) { "Batch replay diverged from the committed transcript" }
                        }
                        if (decodedClauses != null) {
                            Log.i("SeliaSpeakQA", "orukeet_pause_capture round=$round production_clauses=$decodedClauses")
                            onProductionReplay?.invoke(words, decodedClauses.toList())
                            if (compareCzechDecoder) {
                                val clause = decodedClauses.getOrNull(1)?.first
                                skippedComparison = when {
                                    !matchesEditor -> "editor_mismatch"
                                    recovery != "none" -> "orukeet_recovery"
                                    decodedClauses.size != 2 || decodedClauses.any { it.second } -> "missing_clause"
                                    editorCzech == committedWords -> "unexpected_english_opening"
                                    else -> null
                                }
                                if (skippedComparison == null && clause != null) {
                                    val gated = SpeechGate().findSpeechRange(pcm, AudioCapture.SAMPLE_RATE,
                                        startInclusive = clause.first, endExclusive = clause.last + 1)
                                    if (gated == null) {
                                        skippedComparison = "missing_gated_onset"
                                    } else {
                                        // Keep the end fixed to isolate the effect of the start.
                                        czechSpans = listOf("clause" to clause, "gated_start" to (gated.audio.first..clause.last))
                                    }
                                }
                            }
                        }
                    }
                    if (compareCzechDecoder) {
                        scoreCzechClauses(model, recognizer)
                    } else if (alignPause != null) {
                        val cut = alignPause(pcm)
                        if (cut == null || cut <= span.first || cut > span.last) {
                            Log.i("SeliaSpeakQA", "orukeet_pause_capture round=$round aligned_cut=unresolved")
                        } else {
                            val first = recognizer.transcribe(pcm, splitOrukeetAtPauses = false,
                                span = span.first until cut).text.wordsOnly()
                            val last = recognizer.transcribe(pcm, splitOrukeetAtPauses = false,
                                span = cut..span.last).text.wordsOnly()
                            Log.i("SeliaSpeakQA", "orukeet_pause_capture round=$round aligned_cut=$cut " +
                                "en_edits=${wordEdits(LOOPBACK_ENGLISH_REFERENCE, first)} " +
                                "cs_edits=${wordEdits(czechReference, last)} " +
                                "edits=${wordEdits(reference, "$first $last".trim())}")
                        }
                    }
                }
            }
        }
        if (compareCzechDecoder) {
            if (czechSpans.isEmpty()) {
                Log.i("SeliaSpeakQA", "orukeet_pause_decoder round=$round skipped=${skippedComparison ?: "missing_clause"}")
            } else {
                val model = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
                checkNotNull(repository.acquireVerified(model)).use {
                    LocalRecognizer(context, model, "cs").use { recognizer -> scoreCzechClauses(model, recognizer) }
                }
                onCzechComparison()
            }
        }
        recordFailure?.let { throw it }
    }

    private suspend fun UiAutomation.awaitOverlayDialog(title: String, timeoutMs: Long): AccessibilityNodeInfo =
        withTimeout(timeoutMs) {
            var root: AccessibilityNodeInfo?
            do {
                root = windows.asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                    .mapNotNull { it.root }.firstOrNull { it.findAccessibilityNodeInfosByText(title).isNotEmpty() }
                if (root == null) delay(100)
            } while (root == null)
            root
        }

    private suspend fun UiAutomation.verifyPasswordTransition(
        scenario: ActivityScenario<MainActivity>,
        owner: String,
        startLabel: String,
    ) {
        scenario.onActivity { activity ->
            val editor = activity.findViewById<EditText>(android.R.id.custom)
            editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            editor.setText("synthetic password")
        }
        awaitHiddenControl(owner, editorIsPassword = true)
        scenario.onActivity { activity ->
            val editor = activity.findViewById<EditText>(android.R.id.custom)
            editor.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            editor.setText("Editor restored")
        }
        awaitControl(startLabel, editorMatches = { !it.isPassword && it.text?.toString() == "Editor restored" })
    }

    private suspend fun UiAutomation.awaitHiddenControl(
        owner: String, editorIsPassword: Boolean, editorId: String? = "android:id/custom", keyboardVisible: Boolean = true,
    ) {
        val overlayOwner = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        var observed = "unavailable"
        checkNotNull(withTimeoutOrNull(10_000) {
            while (true) {
                val available = windows
                val keyboard = available.hasKeyboard()
                val editor = available.focusedTestEditor(owner, editorId)
                val controlVisible = available.any { window ->
                    window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY &&
                        window.root?.let { it.packageName?.toString() == overlayOwner && it.isVisibleToUser } == true
                }
                observed = "keyboard=$keyboard editorPassword=${editor?.isPassword} overlay=$controlVisible"
                if (keyboard == keyboardVisible && editor?.isPassword == editorIsPassword && !controlVisible) break
                delay(100)
            }
        }) { "The overlay did not become hidden. Last state: $observed" }
    }

    private suspend fun assertWarmEndingRetry(
        context: Context, automation: UiAutomation, logStart: Long, speech: CapturedSpeech, forcedEmpty: IntRange?,
        confirmedSpan: IntRange?, czechReference: String, committed: String?,
    ) {
        val span = checkNotNull(forcedEmpty) { "The native last clause was not selected for the fault injection" }
        automation.awaitRoutingLog(logStart, "recovered empty ending model=${ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID}")
        val recognition = DictationRecognition(context)
        val fast = checkNotNull(ModelCatalog.byId(ModelCatalog.FASTCONFORMER_CZECH_MODEL_ID))
        val ending = recognition.nativeWork.withLock {
            checkNotNull(ModelRepository(context).acquireVerified(fast)).use {
                recognition.openSpeechModel(RecognitionChoice(fast, "cs")).use { engine ->
                    engine.transcribe(speech.samples, splitOrukeetAtPauses = false, span = span).text.wordsOnly()
                }
            }
        }
        check(ending == czechReference && committed == "$LOOPBACK_ENGLISH_REFERENCE $ending") {
            "FastConformer's decode of the exact native clause did not reproduce the editor text"
        }
        Log.i("SeliaSpeakQA", "orukeet_warm_empty_ending forced_span=$span confirmed_span=$confirmedSpan " +
            "prepared=true matches_exact_replay=true")
    }

    private fun logParakeetPhraseDigest(label: String, words: String) {
        val digest = MessageDigest.getInstance("SHA-256").digest(words.toByteArray())
            .joinToString("") { "%02x".format(it) }
        Log.i("SeliaSpeakQA", "parakeet_phrase $label final_sha256=$digest")
    }

    private fun AccessibilityNodeInfo.click() {
        check(performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "The floating control rejected the click" }
    }
}

internal suspend fun UiAutomation.awaitRoutingLog(
    since: Long, message: String, timeoutMs: Long = 5_000, tag: String = "SeliaSpeakRouting",
    alternative: String? = null, matchPrefix: Boolean = false, required: Boolean = true,
): Boolean {
    val millis = (since % 1_000).toString().padStart(3, '0')
    val command = "logcat -b main -t ${since / 1_000}.$millis --pid=${Process.myPid()} -v raw -s $tag:D"
    val observed = withContext(Dispatchers.IO) {
        withTimeoutOrNull(timeoutMs) {
            while (true) {
                val found = ParcelFileDescriptor.AutoCloseInputStream(executeShellCommand(command))
                    .bufferedReader().use { reader -> reader.lineSequence().any {
                        it == message || it == alternative || matchPrefix && it.startsWith("$message ")
                    } }
                if (found) break
                delay(100)
            }
            true
        }
    }
    check(!required || observed == true) { "Routing did not report '$message' for the current recording" }
    return observed == true
}

internal suspend fun UiAutomation.awaitWebFixtureNode(
    owner: String,
    label: String,
    matches: (AccessibilityNodeInfo) -> Boolean = { it.text?.toString() == label || it.contentDescription?.toString() == label },
): AccessibilityNodeInfo = checkNotNull(withTimeoutOrNull(10_000) {
    // Chromium's accessibility provider does not implement search by text.
    fun nodes(root: AccessibilityNodeInfo): Sequence<AccessibilityNodeInfo> = sequence {
        yield(root)
        for (index in 0 until root.childCount) root.getChild(index)?.let { yieldAll(nodes(it)) }
    }
    var match: AccessibilityNodeInfo?
    do {
        match = windows.asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            .mapNotNull { it.root }.filter { it.packageName?.toString() == owner }
            .flatMap(::nodes).firstOrNull { it.isVisibleToUser && matches(it) }
        if (match == null) delay(100)
    } while (match == null)
    match
}) { "The external WebView did not expose $label" }

internal suspend fun UiAutomation.awaitControl(
    label: String,
    timeoutMs: Long = 30_000,
    without: String? = null,
    editorOwner: String = InstrumentationRegistry.getInstrumentation().targetContext.packageName,
    editorId: String? = "android:id/custom",
    editorMatches: (AccessibilityNodeInfo) -> Boolean = { true },
): AccessibilityNodeInfo {
    val owner = InstrumentationRegistry.getInstrumentation().targetContext.packageName
    fun List<AccessibilityWindowInfo>.visibleControls() = asSequence()
        .filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
        .mapNotNull { it.root }
        .filter { it.packageName?.toString() == owner && it.isVisibleToUser && it.isClickable }
        .toList()

    return checkNotNull(withTimeoutOrNull(timeoutMs) {
        var node: AccessibilityNodeInfo?
        do {
            val available = windows
            val editor = available.focusedTestEditor(editorOwner, editorId)
            node = if (available.hasKeyboard() && editor != null && editorMatches(editor)) {
                val controls = available.visibleControls()
                if (without != null && controls.any { it.contentDescription?.toString() == without }) null
                else controls.firstOrNull { it.contentDescription?.toString() == label }
            } else null
            if (node == null) delay(100)
        } while (node == null)
        node
    }) {
        val available = windows
        val editor = available.focusedTestEditor(editorOwner, editorId)
        val controls = available.visibleControls()
        "Timed out waiting for $label. " +
            "keyboard=${available.hasKeyboard()} editor=${editor != null} editorMatches=${editor?.let(editorMatches)} " +
            "requestedControl=${controls.any { it.contentDescription?.toString() == label }} " +
            "excludedControl=${without != null && controls.any { it.contentDescription?.toString() == without }}"
    }
}

private fun List<AccessibilityWindowInfo>.hasKeyboard() = any {
    it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && !Rect().also(it::getBoundsInScreen).isEmpty
}

internal fun List<AccessibilityWindowInfo>.focusedTestEditor(owner: String, editorId: String? = "android:id/custom"): AccessibilityNodeInfo? =
    asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .mapNotNull { it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
        .firstOrNull { it.packageName?.toString() == owner && (editorId == null || it.viewIdResourceName == editorId) &&
            it.isVisibleToUser && it.isFocused && it.isEditable }

internal fun UiAutomation.tap(node: AccessibilityNodeInfo) {
    val bounds = Rect().also(node::getBoundsInScreen)
    check(!bounds.isEmpty) { "The floating control had no touch area" }
    tapAt(bounds.exactCenterX(), bounds.exactCenterY())
}

internal fun UiAutomation.tapAt(x: Float, y: Float) {
    val downTime = SystemClock.uptimeMillis()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        sendTouch(downTime, action, x, y)
    }
}

private fun UiAutomation.sendTouch(downTime: Long, action: Int, x: Float, y: Float) {
    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
    try {
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        check(injectInputEvent(event, true)) { "Android rejected the floating control touch" }
    } finally {
        event.recycle()
    }
}
