package cz.localvoice.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioRecord
import android.os.Looper
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.EditText
import android.widget.ImageButton
import cz.localvoice.app.AudioCaptureSilencingTest.RecordingMonitor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowPausedLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [ServiceSettingsRefreshTest.FocusedNode::class])
@LooperMode(LooperMode.Mode.PAUSED)
class ServiceSettingsRefreshTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun dictationActionsGiveEightSecondsOnAndroid9() {
        assertEquals(8_000L, context.dictationActionTimeoutMillis())
    }

    @Test
    @Config(sdk = [29])
    fun dictationActionsRespectTheSystemTimeForInteractiveControls() {
        val accessibility = shadowOf(context.getSystemService(AccessibilityManager::class.java))
        assertEquals(8_000L, context.dictationActionTimeoutMillis())
        accessibility.setInteractiveUiTimeout(30_000)
        assertEquals(30_000L, context.dictationActionTimeoutMillis())
    }

    @Before
    fun resetSettings() {
        ServiceConnection.updatePlacement(false)
        listOf(SpeakSettings.PREFERENCES, VoiceAccessibilityService.PREFERENCES).forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    // A destroyed service can still finish loading a model. The next service in this process waits for it.
    @After
    fun drainRetiredService() {
        val retired = VoiceAccessibilityService::class.java.getDeclaredField("retiredServiceScope")
            .apply { isAccessible = true }.get(null) as Job?
        if (retired != null) awaitMain { retired.isCompleted }
    }

    @Test
    fun placementUsesTheSeliaFieldEvenWhenTheKeyboardHasAnEditableAndStopsWhenClosed() {
        UserSettings.acceptAccessibilityDisclosure(context)
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val inputMethod = appWindow(packageId = "keyboard").also {
            shadowOf(it).setFocused(false)
            shadowOf(it).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD)
            shadowOf(it).setBoundsInScreen(Rect(0, 1_200, 1_080, 1_920))
        }
        val sample = appWindow(packageId = service.packageName,
            viewId = service.resources.getResourceName(R.id.microphone_placement_input))
        shadowOf(service).setWindows(listOf(inputMethod, sample))
        val manager = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(Context.WINDOW_SERVICE))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            idle()
            assertTrue(manager.views.isEmpty())

            ServiceConnection.updatePlacement(true)
            idle()
            fun resizeLabel(size: Int) = context.getString(R.string.action_for_subject,
                context.getString(R.string.appearance_resize_microphone), context.getString(R.string.appearance_size_value, size))
            val labels = manager.views.map { it.contentDescription }.toSet()
            assertEquals(setOf(context.getString(R.string.appearance_move_microphone), resizeLabel(85)), labels)
            val microphone = manager.views.single { it.contentDescription == context.getString(R.string.appearance_move_microphone) }
            assertFalse(microphone.isClickable)
            microphone.performClick()
            assertEquals(labels, manager.views.map { it.contentDescription }.toSet())

            val handle = manager.views.single { it !== microphone }
            assertFalse(handle.isClickable)
            fun resize(action: Int, expectedSize: Int) {
                assertTrue(handle.createAccessibilityNodeInfo().actionList.any { it.id == action })
                assertTrue(handle.performAccessibilityAction(action, null))
                idle()
                assertEquals(expectedSize, UserSettings.bubble(context).sizePercent)
                assertEquals(resizeLabel(expectedSize), handle.createAccessibilityNodeInfo().contentDescription)
                val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SELECTED)
                handle.onInitializeAccessibilityEvent(event)
                assertEquals(resizeLabel(expectedSize), event.contentDescription)
            }
            resize(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, 100)
            resize(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, 115)
            assertFalse(handle.createAccessibilityNodeInfo().actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            })
            assertFalse(handle.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            resize(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, 100)
            resize(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, 85)
            resize(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, 70)
            assertFalse(handle.createAccessibilityNodeInfo().actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            })
            assertFalse(handle.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))

            ServiceConnection.updatePlacement(false)
            idle()
            assertTrue(manager.views.isEmpty())
            assertFalse(handle.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            assertEquals(70, UserSettings.bubble(context).sizePercent)
        } finally {
            ServiceConnection.updatePlacement(false)
            controller.destroy()
        }
    }

    @Test
    fun anUnboundServiceIgnoresSettingsAndEditorEventsUntilReconnected() {
        enableDictation()
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        shadowOf(service).setWindows(listOf(keyboardWindow(), appWindow()))
        val connect = AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }
        try {
            connect.invoke(service)
            idle()
            val original = requireNotNull(bubble(service))
            assertEquals(0.8f, original.alpha)
            val initialX = (original.layoutParams as WindowManager.LayoutParams).x
            original.touch(MotionEvent.ACTION_DOWN, 180f)
            original.touch(MotionEvent.ACTION_MOVE, 30f)
            assertTrue((original.layoutParams as WindowManager.LayoutParams).x < initialX)
            service.onUnbind(null)
            assertNull(bubble(service))

            UserSettings.saveBubble(context, BubblePreferences(opacityPercent = 40))
            idle()
            assertNull(bubble(service))
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
            assertNull(bubble(service))

            connect.invoke(service)
            idle()
            val reconnected = requireNotNull(bubble(service))
            assertEquals(0.4f, reconnected.alpha)
            assertEquals(initialX, (reconnected.layoutParams as WindowManager.LayoutParams).x)

            SpeakSettings.save(context, SpeakConfig())
            idle()
            assertNull(bubble(service))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun localSettingsChangesRefreshTheBubbleWithoutAnAccessibilityEvent() {
        enableDictation()

        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        shadowOf(service).setWindows(listOf(keyboardWindow(), appWindow()))
        try {
            // Robolectric does not bind accessibility services; run the protected bind callback.
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            idle()
            assertEquals(0.8f, bubble(service)?.alpha)

            UserSettings.saveBubble(context, BubblePreferences.from(sizePercent = 115, opacityPercent = 40))
            idle()
            val resized = requireNotNull(bubble(service))
            assertEquals(0.4f, resized.alpha)
            val density = service.resources.displayMetrics.density
            assertEquals((58 * density).toInt() * 115 / 100, (resized.layoutParams as WindowManager.LayoutParams).width)

            val portrait = BubblePosition(0.15f, 0.25f)
            val landscape = BubblePosition(0.65f, 0.45f)
            UserSettings.saveBubblePosition(context, BubbleOrientation.PORTRAIT, portrait)
            UserSettings.saveBubblePosition(context, BubbleOrientation.LANDSCAPE, landscape)
            idle()
            fun assertPlacement(position: BubblePosition) {
                val layout = requireNotNull(bubble(service)).layoutParams as WindowManager.LayoutParams
                val metrics = service.resources.displayMetrics
                assertEquals(position.x(metrics.widthPixels - layout.width), layout.x)
                assertEquals(position.y(metrics.heightPixels - layout.height), layout.y)
            }
            assertPlacement(portrait)
            service.onConfigurationChanged(Configuration(service.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_LANDSCAPE
            })
            assertPlacement(landscape)
            service.onConfigurationChanged(Configuration(service.resources.configuration).apply {
                orientation = Configuration.ORIENTATION_PORTRAIT
            })
            assertPlacement(portrait)

            context.getSharedPreferences(VoiceAccessibilityService.PREFERENCES, Context.MODE_PRIVATE).edit()
                .remove("accessibility_disclosure_version").commit()
            idle()
            assertNull(bubble(service))
        } finally {
            controller.destroy()
        }
    }

    private fun enableDictation() {
        SpeakSettings.save(context, SpeakConfig())
        val speak = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val key = speak.all.keys.single()
        val enabled = JSONObject(requireNotNull(speak.getString(key, null)))
            .put("active_model", "parakeet-tdt-v3-int8").put("enabled", true)
        speak.edit().putString(key, enabled.toString()).commit()
        UserSettings.acceptAccessibilityDisclosure(context)
    }

    @Test
    fun writingPanelIsOptInAndDisappearsWhenTheSelectionOrFocusChanges() {
        enableDictation()
        val model = requireNotNull(ModelCatalog.byId(SpeakSettings.load(context).activeModelId))
        markInstalled(model)
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val keyboard = keyboardWindow()
        val editor = appWindow("Hello World")
        val node = requireNotNull(editor.root)
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
        shadowOf(node).setRefreshReturnValue(true)
        shadowOf(editor).setRoot(node)
        shadowOf(service).setWindows(listOf(keyboard, editor))
        fun panel(): WritingPanel? = ReflectionHelpers.getField(service, "writingPanel")
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            assertNull(service.bubbleAction(R.string.writing_tools))
            SpeakSettings.setWritingTools(context, true)
            idle()
            val pencil = requireNotNull(service.bubbleAction(R.string.writing_tools))
            pencil.performClick()
            assertEquals("Hello World", panel()?.target?.writingSource)
            val view = ReflectionHelpers.getField<View>(requireNotNull(panel()), "panel")
            panel()?.working()
            assertTrue(view.keepScreenOn)
            panel()?.menu()
            assertFalse(view.keepScreenOn)
            service.onInterrupt()
            assertEquals("Hello World", panel()?.target?.writingSource)
            val draining = Job()
            ReflectionHelpers.setField(service, "cleanupDrain", draining)
            ReflectionHelpers.callInstanceMethod<Unit>(service, "rewrite",
                ReflectionHelpers.ClassParameter.from(WritingAction::class.java, WritingAction.VOICE),
                ReflectionHelpers.ClassParameter.from(String::class.java, "Shorten it"))
            pencil.performClick()
            assertTrue(ReflectionHelpers.getField<Job>(service, "cleanupDrain") === draining)
            draining.complete()
            pencil.performClick()
            node.setTextSelection(0, 5)
            shadowOf(editor).setRoot(node)
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED))
            assertNull(panel())
            pencil.performClick()
            assertEquals("Hello", panel()?.target?.writingSource)
            shadowOf(service).setWindows(listOf(keyboard, appWindow("Another editor")))
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_FOCUSED))
            assertNull(panel())
            SpeakSettings.setWritingTools(context, false)
            idle()
            assertNull(service.bubbleAction(R.string.writing_tools))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun writingRestoresTheOriginalWhenAnEditorAcceptsTextButRefusesTheCaret() = rejectedWritingEdit(truncate = false)

    @Test
    fun writingOffersTheWholeOriginalWhenAnEditorTruncatesTheReplacement() = rejectedWritingEdit(truncate = true)

    private fun rejectedWritingEdit(truncate: Boolean) {
        enableDictation()
        markInstalled(requireNotNull(ModelCatalog.byId(SpeakSettings.load(context).activeModelId)))
        SpeakSettings.setWritingTools(context, true)
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val editor = appWindow("A word here")
        val node = requireNotNull(editor.root)
        node.setTextSelection(2, 6)
        node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
        shadowOf(node).setRefreshReturnValue(true)
        val writes = mutableListOf<String>()
        shadowOf(node).setOnPerformActionListener { action, args ->
            when (action) {
                AccessibilityNodeInfo.ACTION_SET_TEXT -> {
                    val text = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString()
                    writes += text
                    val stored = if (truncate) text.take(7) else text
                    node.text = stored
                    node.setTextSelection(stored.length, stored.length)
                    shadowOf(editor).setRoot(node)
                    true
                }
                else -> false
            }
        }
        shadowOf(editor).setRoot(node)
        shadowOf(service).setWindows(listOf(keyboardWindow(), editor))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            requireNotNull(service.bubbleAction(R.string.writing_tools)).performClick()
            ReflectionHelpers.callInstanceMethod<Unit>(service, "replaceWriting",
                ReflectionHelpers.ClassParameter.from(String::class.java, "phrase"))
            idle()
            if (truncate) {
                assertEquals(listOf("A phrase here"), writes)
                assertEquals("A phras", node.text)
                val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
                assertEquals(context.getString(R.string.writing_recover) + "\n\nphrase", shadowOf(dialog).message)
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
                idle()
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                assertEquals("A word here", clipboard.primaryClip?.getItemAt(0)?.text)
            } else {
                assertEquals(listOf("A phrase here", "A word here"), writes)
                assertEquals("A word here", node.text)
            }
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun writingRecordingsBypassBothConfiguredCloudProfiles() {
        val service = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        try {
            val settings = ReflectionHelpers.callInstanceMethod<CloudSettings>(service.get(), "getCloudSettings")
            val cache = ReflectionHelpers.getField<MutableMap<CloudTask, CloudSettings.Metadata>>(settings, "cache")
            val profile = CloudProfile("custom", "https://dictation.invalid/v1", "fixture", true, askBeforeSending = false)
            for (task in CloudTask.entries) {
                settings.active(task)
                cache[task] = CloudSettings.Metadata(profile, hasKey = true)
            }
            val setup = VoiceAccessibilityService::class.java.getDeclaredMethod(
                "recordingSetup", SpeakConfig::class.java, LocalRecording::class.java).apply { isAccessible = true }
            for (mode in LocalRecording.entries + listOf(null)) {
                val value = setup.invoke(service.get(), SpeakConfig(writingTools = true), mode)
                val expected = profile.takeIf { mode == null }
                assertEquals(expected, ReflectionHelpers.getField<CloudProfile?>(value, "transcription"))
                assertEquals(expected, ReflectionHelpers.getField<CloudProfile?>(value, "cleanup"))
            }
        } finally {
            service.destroy()
        }
    }

    @Test
    fun leavingTheEditorHidesTheMicrophoneEvenWhileTheKeyboardIsShown() {
        enableDictation()
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val keyboard = keyboardWindow()
        val editor = appWindow()
        shadowOf(service).setWindows(listOf(keyboard, editor))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            idle()
            assertEquals(context.getString(R.string.dictation_start), bubble(service)?.contentDescription)

            shadowOf(editor).setFocused(false)
            val dialog = appWindow(packageId = "dialog").also { shadowOf(it).setRoot(AccessibilityNodeInfo.obtain()) }
            shadowOf(service).setWindows(listOf(keyboard, dialog, editor))
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
            assertNull(bubble(service))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun recreatedServiceRefusesStartUntilRetiredNativeWorkCloses() {
        val original = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val scopeField = VoiceAccessibilityService::class.java.getDeclaredField("scope").apply { isAccessible = true }
        val startRecording = VoiceAccessibilityService::class.java.getDeclaredMethod("startRecording").apply { isAccessible = true }
        val release = CompletableDeferred<Unit>()
        val scope = scopeField.get(original.get()) as CoroutineScope
        val work = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { release.await() }
        }
        original.destroy()
        Robolectric.buildService(VoiceAccessibilityService::class.java).create().destroy()
        val next = Robolectric.buildService(VoiceAccessibilityService::class.java).create()

        try {
            assertFalse(work.isCompleted)
            startRecording.invoke(next.get())
            assertEquals(context.getString(R.string.dictation_processing), ShadowToast.getTextOfLatestToast())
            val toastCount = ShadowToast.shownToastCount()

            release.complete(Unit)
            idle()
            assertTrue(work.isCompleted)
            startRecording.invoke(next.get())
            assertEquals(toastCount, ShadowToast.shownToastCount())
        } finally {
            release.complete(Unit)
            idle()
            next.destroy()
        }
    }

    @Test
    fun directDictationIgnoresSavedRoutesDuringCleanupPreparation() {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val gemma = requireNotNull(ModelCatalog.byId(ModelCatalog.GEMMA_E2B_MODEL_ID))
        markInstalled(orukeet)
        markInstalled(english)
        val config = SpeakConfig(activeModelId = orukeet.id, enabled = true, livePreview = false,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("cs" to orukeet.id),
            routingFallbackModelId = orukeet.id)
        SpeakSettings.save(context, config)
        UserSettings.acceptAccessibilityDisclosure(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)

        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        shadowOf(service.getSystemService(ActivityManager::class.java)).setMemoryInfo(ActivityManager.MemoryInfo().apply {
            totalMem = 5_765_952L * 1_024
        })
        shadowOf(service).setWindows(listOf(keyboardWindow(), appWindow()))
        // Without a source the shadow recorder reaches its time limit at once and leaves the listening state.
        val release = CountDownLatch(1)
        provideInterruptedSpeech(CountDownLatch(1), release)
        assertTrue(NativeModelGate.tryReserveCleanup(gemma, 5_765_952L * 1_024))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            assertTrue(mic.performClick())
            awaitMain { ShadowToast.getTextOfLatestToast() == context.getString(R.string.dictation_cleanup_preparing) }
            assertEquals(context.getString(R.string.dictation_start), mic.contentDescription)

            SpeakSettings.save(context, config.copy(activeModelId = english.id, language = "en"))
            idle()
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_finish) }
        } finally {
            NativeModelGate.releaseCleanup()
            release.countDown()
            controller.destroy()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun routedDictationIgnoresADefaultModelThatRoutingCannotReachDuringCleanupPreparation() {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        val whisper = requireNotNull(ModelCatalog.byId("whisper-base-int8"))
        val gemma = requireNotNull(ModelCatalog.byId(ModelCatalog.GEMMA_E2B_MODEL_ID))
        listOf(english, orukeet, whisper).forEach(::markInstalled)
        markInstalled(requireNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID)))
        val config = SpeakConfig(activeModelId = orukeet.id, enabled = true, livePreview = false, routingEnabled = true,
            detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to english.id, "cs" to orukeet.id),
            routingFallbackModelId = whisper.id, routingAutomaticFallback = true)
        SpeakSettings.save(context, config)
        UserSettings.acceptAccessibilityDisclosure(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)

        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        shadowOf(service.getSystemService(ActivityManager::class.java)).setMemoryInfo(ActivityManager.MemoryInfo().apply {
            totalMem = 5_765_952L * 1_024
        })
        shadowOf(service).setWindows(listOf(keyboardWindow(), appWindow()))
        // Without a source the shadow recorder reaches its time limit at once and leaves the listening state.
        val release = CountDownLatch(1)
        provideInterruptedSpeech(CountDownLatch(1), release)
        assertTrue(NativeModelGate.tryReserveCleanup(gemma, 5_765_952L * 1_024))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            // A Czech route could open Orukeet, which does not fit beside Gemma on this phone.
            assertTrue(mic.performClick())
            awaitMain { ShadowToast.getTextOfLatestToast() == context.getString(R.string.dictation_cleanup_preparing) }
            assertEquals(context.getString(R.string.dictation_start), mic.contentDescription)

            // Orukeet as the default model alone is unreachable while routing is on.
            SpeakSettings.save(context, config.copy(routes = mapOf("en" to english.id)))
            idle()
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_finish) }
        } finally {
            NativeModelGate.releaseCleanup()
            release.countDown()
            controller.destroy()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun hidingTheKeyboardAfterAnInterruptionDoesNotAuthorizeCloudTranscription() {
        withPendingCloudRecording(interruptFirst = true, expectedRequests = 1) { _, mic ->
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_start) }
        }
    }

    @Test
    fun hidingTheKeyboardDuringCloudRecordingWaitsForFinishAndExpiresWithoutSending() {
        withPendingCloudRecording(interruptFirst = false) { _, mic ->
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(59_900, TimeUnit.MILLISECONDS)
            assertEquals(context.getString(R.string.cloud_finish_pending), mic.contentDescription)
            mic.touch(MotionEvent.ACTION_DOWN)
            main.idleFor(100, TimeUnit.MILLISECONDS)
            assertEquals(context.getString(R.string.dictation_start), mic.contentDescription)
            // Releasing Finish after expiry must not start another recording.
            mic.touch(MotionEvent.ACTION_UP)
            assertEquals(context.getString(R.string.dictation_start), mic.contentDescription)
            assertEquals(context.getString(R.string.recording_cancelled), ShadowToast.getTextOfLatestToast())
        }
    }

    @Test
    fun aDifferentFieldCannotFinishAnInterruptedRecordingWhenOnlyCleanupUsesTheCloud() {
        withPendingCloudRecording(interruptFirst = true, task = CloudTask.CLEANUP) { service, _ ->
            val other = appWindow("Another draft")
            shadowOf(service).setWindows(listOf(keyboardWindow(), other))
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_FOCUSED))
            assertEquals(context.getString(R.string.dictation_start), bubble(service)?.contentDescription)
            assertEquals(context.getString(R.string.target_lost), ShadowToast.getTextOfLatestToast())
            assertEquals("Another draft", other.root?.text)
        }
    }

    @Test
    fun cleanupLimitExplainsWhyAndOffersTheOriginalWithoutAnotherRequest() {
        val field = EditText(context).apply {
            setText("Keep this")
            setSelection(length())
        }
        val paths = mutableListOf<String>()
        withPendingCloudRecording(
            interruptFirst = true,
            expectedRequests = 2,
            field = field,
            cleanupResponse = { request ->
                paths.add(request.url.encodedPath)
                val transcription = request.url.encodedPath.endsWith("/transcriptions")
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(if (transcription) 200 else 429)
                    .message("Offline fixture")
                    .body((if (transcription) """{"text":"spoken words"}""" else "private-quota-detail").toResponseBody())
                    .build()
            },
        ) { service, mic ->
            fun action(label: Int) = service.bubbleAction(label)
            val expected = context.getString(R.string.cloud_cleanup_rate_limit_offer)
            val generic = context.getString(R.string.dictation_cleanup_original_offer)
            assertTrue(mic.performClick())
            awaitMain { ShadowToast.getTextOfLatestToast() in listOf(expected, generic) }
            val reason = ShadowToast.getTextOfLatestToast()
            assertEquals("Keep this", field.text.toString())
            assertTrue(requireNotNull(action(R.string.use_raw_transcript)).performClick())
            awaitMain { action(R.string.undo_last_insertion) != null }
            assertEquals("Keep this spoken words", field.text.toString())
            assertTrue(requireNotNull(action(R.string.undo_last_insertion)).performClick())
            awaitMain { field.text.toString() == "Keep this" }
            assertEquals("Keep this".length, field.selectionStart)
            assertEquals(field.selectionStart, field.selectionEnd)
            assertEquals(listOf("/v1/audio/transcriptions", "/v1/chat/completions"), paths)
            assertEquals(expected, reason)
        }
    }

    @Test
    @Config(shadows = [FocusedNode::class, ClipboardFallbackTest.RestrictedClipboard::class])
    fun aRefusedOriginalCopyDoesNotConsumeTheOnlyRecoveryOrUndo() {
        val field = EditText(context).apply {
            setText("Keep this")
            setSelection(length())
        }
        withPendingCloudRecording(
            interruptFirst = true,
            expectedRequests = 2,
            field = field,
            maxTextLength = 18,
            cleanupResponse = { request ->
                val body = if (request.url.encodedPath.endsWith("/transcriptions")) """{"text":"spoken words"}"""
                    else """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Edited."}}]}"""
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("Offline fixture").body(body.toResponseBody()).build()
            },
        ) { service, mic ->
            val clipboard = requireNotNull(service.getSystemService(ClipboardManager::class.java))
            val restrictions = Shadow.extract<ClipboardFallbackTest.RestrictedClipboard>(clipboard)
            assertTrue(mic.performClick())
            awaitMain { service.bubbleAction(R.string.undo_last_insertion) != null }
            assertEquals("Keep this Edited.", field.text.toString())
            restrictions.deny = true
            assertTrue(requireNotNull(service.bubbleAction(R.string.copy_original_transcript)).performClick())
            assertEquals(context.getString(R.string.copy_failed), ShadowToast.getTextOfLatestToast())
            restrictions.deny = false
            assertTrue(requireNotNull(service.bubbleAction(R.string.copy_original_transcript)).performClick())
            assertEquals("spoken words", clipboard.primaryClip?.getItemAt(0)?.text)
            assertNull(service.bubbleAction(R.string.copy_original_transcript))
            assertTrue(requireNotNull(service.bubbleAction(R.string.undo_last_insertion)).performClick())
            awaitMain { field.text.toString() == "Keep this" }
        }
    }

    private fun VoiceAccessibilityService.bubbleAction(label: Int): ImageButton? {
        val manager = Shadow.extract<ShadowWindowManagerImpl>(getSystemService(Context.WINDOW_SERVICE))
        return manager.views.filterIsInstance<ImageButton>().singleOrNull {
            it.contentDescription == getString(label)
        }
    }

    private fun withPendingCloudRecording(
        interruptFirst: Boolean,
        task: CloudTask = CloudTask.TRANSCRIPTION,
        expectedRequests: Int = 0,
        field: EditText? = null,
        maxTextLength: Int = -1,
        cleanupResponse: ((okhttp3.Request) -> Response)? = null,
        inspect: (VoiceAccessibilityService, View) -> Unit,
    ) {
        enableDictation()
        if (task == CloudTask.CLEANUP) {
            markInstalled(requireNotNull(ModelCatalog.byId(SpeakSettings.load(context).activeModelId)))
        }
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val editor = appWindow("Keep this")
        if (field != null) {
            val node = requireNotNull(editor.root)
            node.maxTextLength = maxTextLength
            node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
            node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_SELECTION)
            shadowOf(node).setRefreshReturnValue(true)
            shadowOf(node).setOnPerformActionListener { action, arguments ->
                val applied = field.performAccessibilityAction(action, arguments)
                node.text = field.text.toString()
                node.setTextSelection(field.selectionStart, field.selectionEnd)
                applied
            }
            shadowOf(editor).setRoot(node)
        }
        val keyboard = keyboardWindow()
        shadowOf(service).setWindows(listOf(keyboard, editor))
        // The JVM has no Android Keystore. Seed only the public status of an opted-in profile.
        val settings = ReflectionHelpers.callInstanceMethod<CloudSettings>(service, "getCloudSettings")
        assertNull(settings.active(task))
        val cache = ReflectionHelpers.getField<MutableMap<CloudTask, CloudSettings.Metadata>>(settings, "cache")
        val profile = CloudProfile("custom", "https://dictation.invalid/v1", "fixture", true, askBeforeSending = false)
        cache[task] = CloudSettings.Metadata(profile, hasKey = true)
        if (cleanupResponse != null) cache[CloudTask.CLEANUP] = CloudSettings.Metadata(profile, hasKey = true)
        val attempts = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor {
            attempts.incrementAndGet()
            cleanupResponse?.invoke(it.request()) ?: throw IOException("Offline fixture")
        }.build()
        val transport = CloudDictation({ _, _, _ -> "offline-fixture" }, { _, _ -> }, http)
        check(VoiceAccessibilityService.nextCloudTransportForTest.compareAndSet(null, transport))
        val captured = CountDownLatch(1)
        val release = CountDownLatch(if (interruptFirst) 0 else 1)
        provideInterruptedSpeech(captured, release)
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription != context.getString(R.string.dictation_start) }
            assertTrue(captured.await(5, TimeUnit.SECONDS))
            if (interruptFirst) {
                awaitMain { ShadowToast.getTextOfLatestToast() == context.getString(R.string.cloud_recording_stopped) }
                mic.touch(MotionEvent.ACTION_DOWN)
            }
            shadowOf(service).setWindows(listOf(editor))
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
            release.countDown()
            if (!interruptFirst) {
                awaitMain { ShadowToast.getTextOfLatestToast() == context.getString(R.string.cloud_recording_hidden) }
            }
            assertNull(bubble(service))
            shadowOf(service).setWindows(listOf(keyboard, editor))
            service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
            if (interruptFirst) mic.touch(MotionEvent.ACTION_UP)
            val manager = Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(Context.WINDOW_SERVICE))
            assertEquals(setOf(R.string.cloud_finish_pending, R.string.cancel_recording).map(context::getString).toSet(),
                manager.views.filterIsInstance<ImageButton>().map { it.contentDescription }.toSet())
            assertEquals(0, attempts.get())
            inspect(service, mic)
            assertEquals(expectedRequests, attempts.get())
            assertEquals("Keep this", editor.root?.text)
        } finally {
            release.countDown()
            controller.destroy()
            VoiceAccessibilityService.nextCloudTransportForTest.compareAndSet(transport, null)
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun pendingModelChecksNeverStartTheMicAfterReleaseOrAFocusChange() {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        markInstalled(english)
        SpeakSettings.save(context, SpeakConfig(activeModelId = english.id, language = "en", enabled = true, livePreview = false))
        UserSettings.acceptAccessibilityDisclosure(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val captured = CountDownLatch(1)
        val release = CountDownLatch(1)
        provideInterruptedSpeech(captured, release)
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val original = appWindow("Original")
        val keyboard = keyboardWindow()
        shadowOf(service).setWindows(listOf(keyboard, original))
        fun waitingJob(): Job =
            ReflectionHelpers.getField(ReflectionHelpers.getField<Any>(service, "pendingStart"), "job")
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            val ready = context.getString(R.string.dictation_start)
            val released = synchronized(ModelRepository.mutationLock) {
                mic.touch(MotionEvent.ACTION_DOWN)
                shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout().toLong(), TimeUnit.MILLISECONDS)
                assertEquals(ready, mic.contentDescription)
                val waiting = waitingJob()
                mic.touch(MotionEvent.ACTION_UP)
                waiting
            }
            awaitMain { released.isCompleted }
            assertTrue(released.isCancelled)
            val refocused = synchronized(ModelRepository.mutationLock) {
                assertTrue(mic.performClick())
                val waiting = waitingJob()
                for (field in listOf(appWindow("Other field"), original)) {
                    shadowOf(service).setWindows(listOf(keyboard, field))
                    service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_FOCUSED))
                }
                waiting
            }
            awaitMain { refocused.isCompleted }
            assertTrue(refocused.isCancelled)
            val moved = synchronized(ModelRepository.mutationLock) {
                assertTrue(mic.performClick())
                // Change the editor without delivering a focus event before the model checks finish.
                shadowOf(service).setWindows(listOf(keyboardWindow(), appWindow("Changed")))
                waitingJob()
            }
            awaitMain { moved.isCompleted }
            assertEquals(ready, mic.contentDescription)
            assertEquals(1L, captured.count)
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_finish) }
            assertTrue(captured.await(5, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            controller.destroy()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun cancellingAHoldOnFinishKeepsTheCurrentRecording() = checkCancelledPress(startByHolding = false)

    @Test
    fun cancellingAHoldOnStartDiscardsItsRecording() = checkCancelledPress(startByHolding = true)

    private fun checkCancelledPress(startByHolding: Boolean) {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        markInstalled(english)
        SpeakSettings.save(context, SpeakConfig(activeModelId = english.id, language = "en", enabled = true, livePreview = false))
        UserSettings.acceptAccessibilityDisclosure(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val captured = CountDownLatch(1)
        val release = CountDownLatch(1)
        provideInterruptedSpeech(captured, release)
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val editor = appWindow("Keep my draft")
        shadowOf(service).setWindows(listOf(keyboardWindow(), editor))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            val listening = context.getString(R.string.dictation_finish)
            fun hold() {
                mic.touch(MotionEvent.ACTION_DOWN)
                shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout().toLong(), TimeUnit.MILLISECONDS)
            }
            if (startByHolding) hold() else assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == listening }
            assertTrue(captured.await(5, TimeUnit.SECONDS))
            if (!startByHolding) hold()
            mic.touch(MotionEvent.ACTION_CANCEL)
            if (startByHolding) {
                assertEquals(context.getString(R.string.recording_cancelled), ShadowToast.getTextOfLatestToast())
                assertNull(service.bubbleAction(R.string.dictation_finish))
            } else {
                assertTrue(service.bubbleAction(R.string.dictation_finish) === mic)
                hold()
                service.onConfigurationChanged(Configuration(context.resources.configuration).apply {
                    orientation = Configuration.ORIENTATION_LANDSCAPE
                })
                assertTrue(service.bubbleAction(R.string.dictation_finish) === mic)
            }
            assertEquals("Keep my draft", editor.root?.text)
        } finally {
            release.countDown()
            controller.destroy()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    @Config(sdk = [29], shadows = [FocusedNode::class, RecordingMonitor::class])
    fun aSilencedMicrophoneLeavesTheDraftIntactAndReturnsToReady() {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        markInstalled(english)
        SpeakSettings.save(context, SpeakConfig(activeModelId = english.id, language = "en", enabled = true, livePreview = false))
        UserSettings.acceptAccessibilityDisclosure(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSourceProvider { recorder ->
            RecordingMonitor.of(recorder).active = RecordingMonitor.muted(recorder)
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean) = size
            }
        }
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val editor = appWindow("Keep my draft")
        shadowOf(service).setWindows(listOf(keyboardWindow(), editor))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            assertTrue(mic.performClick())
            awaitMain { ShadowToast.getTextOfLatestToast() == context.getString(R.string.microphone_silenced) }
            assertEquals(context.getString(R.string.dictation_start), mic.contentDescription)
            assertEquals(context.getString(R.string.microphone_silenced), ShadowToast.getTextOfLatestToast())
            assertEquals("Keep my draft", editor.root?.text)
        } finally {
            controller.destroy()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun failedFinalVerificationOffersOnlyTheAcknowledgedWordsInTheOriginalField() {
        val english = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
        // The size marker passes startup. Full verification rejects the sparse model files.
        markInstalled(english)
        SpeakSettings.save(context, SpeakConfig(activeModelId = english.id, language = "en", enabled = true, livePreview = true))
        UserSettings.acceptAccessibilityDisclosure(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val captured = CountDownLatch(1)
        val release = CountDownLatch(1)
        provideInterruptedSpeech(captured, release)
        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val editor = appWindow("Existing text")
        val clipboard = service.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("existing", "untouched"))
        shadowOf(service).setWindows(listOf(keyboardWindow(), editor))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_finish) }
            assertTrue(captured.await(5, TimeUnit.SECONDS))
            // The native preview decoder is unavailable on the JVM. Start from its acknowledged result.
            val session = ReflectionHelpers.getField<Any>(service, "session")
            ReflectionHelpers.setField(session, "lastAcknowledgedPreview", "only my dictation")
            release.countDown()
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_start) }
            assertEquals(context.getString(R.string.dictation_model_invalid), ShadowToast.getTextOfLatestToast())
            assertEquals("Existing text", editor.root?.text)
            assertEquals("untouched", clipboard.primaryClip?.getItemAt(0)?.text)
            val dialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertEquals(context.getString(R.string.copy_partial_result_message) + "\n\nonly my dictation", shadowOf(dialog).message)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            idle()
            assertEquals("only my dictation", clipboard.primaryClip?.getItemAt(0)?.text)
        } finally {
            release.countDown()
            controller.destroy()
            ShadowAudioRecord.clearSource()
        }
    }

    @Test
    fun failedOrukeetPreparationStopsCaptureAndAllowsRetryAfterTheRecorderReleases() {
        val model = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
        markInstalled(model)
        SpeakSettings.save(context, SpeakConfig(activeModelId = model.id, enabled = true))
        UserSettings.acceptAccessibilityDisclosure(context)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)

        val firstRecorder = AtomicReference<AudioRecord>()
        val readStarted = CountDownLatch(1)
        val sentSpeech = AtomicBoolean(false)
        val allowSpeech = CountDownLatch(1)
        val readerDraining = CountDownLatch(1)
        val allowReaderExit = CountDownLatch(1)
        val retryReading = CountDownLatch(1)
        val allowRetryExit = CountDownLatch(1)
        ShadowAudioRecord.setSourceProvider { recorder ->
            firstRecorder.compareAndSet(null, recorder)
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                    if (firstRecorder.get() === recorder) {
                        if (sentSpeech.compareAndSet(false, true)) {
                            readStarted.countDown()
                            allowSpeech.await()
                            for (index in offsetInShorts until offsetInShorts + sizeInShorts) {
                                audioData[index] = if (index % 2 == 0) 1_000 else -1_000
                            }
                            return sizeInShorts
                        }
                        readerDraining.countDown()
                        allowReaderExit.await()
                    } else {
                        retryReading.countDown()
                        allowRetryExit.await()
                    }
                    return 0
                }
            }
        }

        val controller = Robolectric.buildService(VoiceAccessibilityService::class.java).create()
        val service = controller.get()
        val target = appWindow("Keep my draft")
        shadowOf(service).setWindows(listOf(keyboardWindow(), target))
        try {
            AccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(service)
            val mic = requireNotNull(bubble(service))
            // Fail verification after recording starts, without racing the installed-size check
            // or hashing the entire sparse model. Keep the retry in preparation until teardown.
            val firstVerification = AtomicBoolean(true)
            check(ModelRepository.observeVerificationForTest == null)
            ModelRepository.observeVerificationForTest = { spec, _ ->
                if (spec == model) {
                    if (firstVerification.getAndSet(false)) {
                        check(readerDraining.await(5, TimeUnit.SECONDS))
                    } else {
                        check(allowRetryExit.await(5, TimeUnit.SECONDS))
                    }
                    throw ModelIntegrityException()
                }
            }
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_finish) }
            assertTrue(readStarted.await(5, TimeUnit.SECONDS))
            assertEquals(context.getString(R.string.dictation_finish), mic.contentDescription)
            allowSpeech.countDown()
            assertTrue(readerDraining.await(5, TimeUnit.SECONDS))

            val failure = context.getString(R.string.dictation_model_invalid)
            awaitMain { ShadowToast.getTextOfLatestToast() == failure }
            assertEquals(AudioRecord.RECORDSTATE_STOPPED, firstRecorder.get().recordingState)
            assertEquals(context.getString(R.string.dictation_start), mic.contentDescription)
            assertEquals("Keep my draft", target.root?.text)

            assertTrue(mic.performClick())
            assertEquals(context.getString(R.string.dictation_processing), ShadowToast.getTextOfLatestToast())
            allowReaderExit.countDown()
            val rollback = VoiceAccessibilityService::class.java.getDeclaredField("rollbackJob").apply { isAccessible = true }
                .get(service) as Job
            awaitMain { rollback.isCompleted }
            assertEquals(AudioRecord.STATE_UNINITIALIZED, firstRecorder.get().state)
            assertTrue(mic.performClick())
            awaitMain { mic.contentDescription == context.getString(R.string.dictation_finish) }
            assertTrue(retryReading.await(5, TimeUnit.SECONDS))
            assertEquals(context.getString(R.string.dictation_finish), mic.contentDescription)
        } finally {
            ModelRepository.observeVerificationForTest = null
            allowSpeech.countDown()
            allowReaderExit.countDown()
            allowRetryExit.countDown()
            controller.destroy()
            ShadowAudioRecord.clearSource()
        }
    }

    private fun provideInterruptedSpeech(captured: CountDownLatch, release: CountDownLatch) {
        val source = object : ShadowAudioRecord.AudioRecordSource {
            private var reads = 0
            override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                if (++reads > 2) {
                    captured.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    return AudioRecord.ERROR_DEAD_OBJECT
                }
                for (i in offset until offset + size) data[i] = if (i % 2 == 0) 1_000 else -1_000
                return size
            }
        }
        ShadowAudioRecord.setSourceProvider { source }
    }

    private fun markInstalled(model: ModelSpec): File {
        val repository = ModelRepository(context)
        val directory = repository.directory(model)
        assertTrue(directory.mkdirs())
        for (file in model.files) {
            FileChannel.open(repository.file(model, file.name).toPath(),
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SPARSE).use {
                it.position(file.size - 1).write(ByteBuffer.wrap(byteArrayOf(0)))
            }
        }
        val stamp = model.files.joinToString("\n", prefix = "${model.id}\n") {
            "${it.name}:${it.size}:${it.sha256}"
        }
        return File(directory, "ready").also { it.writeText(stamp, Charsets.US_ASCII) }
    }

    private fun awaitMain(condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper()) as ShadowPausedLooper
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            assertTrue(remaining > 0, "Expected service transition did not occur")
            looper.poll(remaining)
            looper.idle()
        }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun View.touch(action: Int, x: Float = 12f) {
        val event = MotionEvent.obtain(0, 0, action, x, 12f, 0)
        try {
            assertTrue(dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun bubble(service: VoiceAccessibilityService): View? =
        Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(Context.WINDOW_SERVICE))
            .views.singleOrNull { it is ImageButton }

    private fun keyboardWindow(): AccessibilityWindowInfo = AccessibilityWindowInfo.obtain().also {
        shadowOf(it).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD)
        shadowOf(it).setBoundsInScreen(Rect(0, 1_200, 1_080, 1_920))
    }

    private fun appWindow(draft: String = "", packageId: String = "notes", viewId: String? = null): AccessibilityWindowInfo =
        AccessibilityWindowInfo.obtain().also {
            shadowOf(it).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            shadowOf(it).setFocused(true)
            shadowOf(it).setRoot(
                AccessibilityNodeInfo.obtain().apply {
                    packageName = packageId
                    viewIdResourceName = viewId
                    isEditable = true
                    isEnabled = true
                    isVisibleToUser = true
                    inputType = InputType.TYPE_CLASS_TEXT
                    text = draft
                    setTextSelection(draft.length, draft.length)
                    setBoundsInScreen(Rect(0, 100, 1_080, 300))
                },
            )
        }

    // The editable root is the input-focused node.
    @Implements(AccessibilityNodeInfo::class)
    class FocusedNode : ShadowAccessibilityNodeInfo() {
        @RealObject private lateinit var node: AccessibilityNodeInfo

        @Implementation fun findFocus(@Suppress("UNUSED_PARAMETER") focus: Int): AccessibilityNodeInfo? = node.takeIf { it.isEditable }
    }
}
