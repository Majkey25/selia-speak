package cz.localvoice.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inspector.WindowInspector
import android.widget.Button
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudServiceInstrumentedTest {
    private enum class Review {
        AUTOMATIC, APPROVE_BOTH, DECLINE_AUDIO, DECLINE_TEXT, CHANGE_SELECTION, TRANSCRIPT_ONLY, WITH_LANGUAGE,
        ON_DEVICE, RECOVER_ON_DEVICE, CANCEL_RECOVERY, NO_LOCAL_MODEL
    }

    @Test
    fun sendsOnlyFinalDictationAndRestoresSelection() = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("cloudOverlay") == "true")
        val recoverCloudSpeech = arguments.getString("cloudRecovery") == "true"
        val retryUnmatched = arguments.getString("cloudUnmatchedRoute") == "true"
        val missingImplicitFallback = arguments.getString("missingImplicitFallback") == "true"
        require(!(recoverCloudSpeech && retryUnmatched))
        require(!missingImplicitFallback || recoverCloudSpeech)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val settings = CloudSettings(context)
        check(CloudTask.entries.all { settings.profile(it) == null }) { "Use an isolated cloud settings store" }
        val prefs = context.getSharedPreferences(SpeakSettings.PREFERENCES, Context.MODE_PRIVATE)
        val previous = prefs.getString(SpeakSettings.CONFIGURATION_KEY, null)
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val info = automation.serviceInfo
        val flags = info.flags
        val intent = Intent(context, OverlayPowerEditorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pcm = publicFixturePcm16(pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256))
        val original = "Before selected After"
        val transcript = "this was dictated"
        val english = "ask not what your country can do for you ask what you can do for your country"
        val edited = "This was dictated."
        val paths = CopyOnWriteArrayList<String>()
        val cleanInputs = CopyOnWriteArrayList<String>()
        val languageHints = CopyOnWriteArrayList<String>()
        val livePath = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            paths.add(path)
            if (path == livePath) {
                check(request.body == null)
                return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(429).message("Fixture quota reached").body("".toResponseBody()).build()
            }
            val body = when (path) {
                "/v1/audio/transcriptions" -> JSONObject().put("text", transcript).toString()
                "/v1/chat/completions" -> {
                    val buffer = Buffer()
                    checkNotNull(request.body).writeTo(buffer)
                    val messages = JSONObject(buffer.readUtf8()).getJSONArray("messages")
                    check(messages.length() == 2 && messages.getJSONObject(1).getString("role") == "user")
                    cleanInputs.add(messages.getJSONObject(1).getString("content"))
                    languageHints.add(messages.getJSONObject(0).getString("content")
                        .substringAfter(" Expected language code: ", "").removeSuffix("."))
                    """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"$edited"}}]}"""
                }
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val transport = CloudDictation(settings::authorizedKey, settings::finishRequest, client)
        val profile = CloudProfile("custom", "https://dictation.invalid/v1", "fixture", enabled = false)
        val translate = GeminiLiveModel.TRANSLATION
        val liveProfile = CloudProfile(translate.id, GeminiLiveModel.BASE_URL, translate.id, false, targetLanguage = "cs")
        val owned = mutableMapOf<CloudTask, String>()
        fun save(task: CloudTask, enabled: Boolean, review: Review = Review.AUTOMATIC, shareLanguage: Boolean = false) {
            val selected = if (task == CloudTask.TRANSCRIPTION && recoverCloudSpeech) liveProfile else profile
            settings.save(task, selected.copy(enabled = enabled, askBeforeSending = !recoverCloudSpeech && review != Review.AUTOMATIC,
                shareLanguage = shareLanguage),
                if (task in owned) null else "fixture-key",
                expectedRevision = owned[task])
            owned[task] = checkNotNull(settings.profile(task)).revision
        }
        val start = context.getString(R.string.dictation_start)
        val finish = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        fun field() = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
        fun restored(node: AccessibilityNodeInfo) = node.text.toString() == original &&
            node.textSelectionStart == 7 && node.textSelectionEnd == 15
        fun reviewNodes(text: String): List<AccessibilityNodeInfo> =
            automation.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                .flatMap { it.root?.findAccessibilityNodeInfosByText(text).orEmpty() }
                .filter { it.packageName?.toString() == context.packageName && it.isVisibleToUser }
        suspend fun reviewButton(label: Int, messagePart: String): AccessibilityNodeInfo {
            val caption = context.getString(label)
            val id = when (label) {
                R.string.cancel, R.string.use_raw_transcript -> "button2"
                R.string.cloud_review_send_text_with_language, R.string.cloud_review_on_device -> "button3"
                else -> "button1"
            }
            val button = checkNotNull(withTimeoutOrNull(15_000L) {
                var match: AccessibilityNodeInfo?
                do {
                    match = automation.windows.asSequence().filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                        .flatMap { it.root?.findAccessibilityNodeInfosByViewId("android:id/$id").orEmpty().asSequence() }
                        .firstOrNull { it.isVisibleToUser && it.isClickable && it.text?.toString().equals(caption, ignoreCase = true) }
                    if (match == null) delay(100)
                } while (match == null)
                match
            }) { "The confirmation button for $caption never appeared" }
            check(reviewNodes(messagePart).any { it.text?.contains(messagePart) == true })
            check(restored(field()))
            return button
        }
        suspend fun tapReviewButton(node: AccessibilityNodeInfo) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                automation.tap(node)
                return
            }
            // Wait for the consent button to finish moving above the keyboard.
            val caption = node.text.toString()
            val id = listOf(android.R.id.button1, android.R.id.button2, android.R.id.button3)
                .single { context.resources.getResourceName(it) == node.viewIdResourceName }
            val center = checkNotNull(withTimeoutOrNull(15_000L) {
                var target: Point? = null
                do {
                    instrumentation.runOnMainSync {
                        val button = WindowInspector.getGlobalWindowViews().mapNotNull { root ->
                            root.findViewById<Button>(id)
                        }.singleOrNull { it.isShown && it.isEnabled && it.text.toString().equals(caption, ignoreCase = true) }
                            ?: return@runOnMainSync
                        val location = IntArray(2).also(button::getLocationOnScreen)
                        val x = location[0] + button.width / 2
                        val y = location[1] + button.height / 2
                        val visible = Rect().also(button::getWindowVisibleDisplayFrame)
                        if (visible.contains(x, y)) target = Point(x, y)
                    }
                    val actual = target
                    if (actual != null && automation.windows.any {
                            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                                Rect().also(it::getBoundsInScreen).contains(actual.x, actual.y)
                        }) target = null
                    if (target == null) delay(100)
                } while (target == null)
                target
            }) {
                "The confirmation button for $caption did not settle outside the keyboard"
            }
            val reported = Rect().also(node::getBoundsInScreen)
            Log.i("SeliaCloudQA", "button=$caption reported=(${reported.centerX()},${reported.centerY()}) tap=(${center.x},${center.y})")
            automation.tapAt(center.x.toFloat(), center.y.toFloat())
        }
        try {
            SpeakSettings.save(context, SpeakConfig())
            save(CloudTask.TRANSCRIPTION, false)
            save(CloudTask.CLEANUP, false)
            check(runCatching { SpeakSettings.setDictationEnabled(context, true) }.isFailure)
            save(CloudTask.TRANSCRIPTION, true)
            check(SpeakSettings.setDictationEnabled(context, true).activeModelId == null)
            info.flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            automation.serviceInfo = info
            context.startActivity(intent)
            Log.i("SeliaCloudQA", "waiting_for_service")
            automation.awaitControl(start, 120_000L)
            check(field().performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, original)
            }))
            automation.awaitControl(start, editorMatches = { it.text.toString() == original })
            check(field().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 15)
            }))
            val local = checkNotNull(ModelCatalog.byId("zipformer-en-streaming"))
            val repository = ModelRepository(context)
            val localInstalled = repository.isInstalled(local)
            val fallback = if (missingImplicitFallback) {
                checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID)).also {
                    check(repository.isInstalled(it)) { "Install Orukeet for the missing fallback check" }
                }
            } else null
            val recoveryConfig = fallback?.let {
                SpeakConfig(activeModelId = it.id, enabled = true, routingEnabled = true, routingAutomaticFallback = true,
                    detectorModelId = ModelCatalog.VOXLINGUA_MODEL_ID, routes = mapOf("en" to local.id))
            }
            val both = CloudTask.entries.toSet()
            val unmatchedConfig = if (retryUnmatched) {
                val batch = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
                val detector = checkNotNull(ModelCatalog.byId(ModelCatalog.VOXLINGUA_MODEL_ID))
                check(listOf(batch, detector).all(repository::isInstalled)) { "Install Orukeet and VoxLingua for the route retry" }
                SpeakConfig(activeModelId = batch.id, routingEnabled = true, routes = mapOf("cs" to batch.id),
                    detectorModelId = detector.id, enabled = true)
            } else null
            val stages = buildList {
                if (retryUnmatched) {
                    add(setOf(CloudTask.CLEANUP) to Review.AUTOMATIC)
                    add(both to Review.ON_DEVICE)
                    return@buildList
                }
                if (recoverCloudSpeech) {
                    check(localInstalled) { "Install Zipformer for the on-device recovery check" }
                    add(both to Review.NO_LOCAL_MODEL)
                    add(both to Review.RECOVER_ON_DEVICE)
                    add(both to Review.CANCEL_RECOVERY)
                    return@buildList
                }
                add(setOf(CloudTask.TRANSCRIPTION) to Review.AUTOMATIC)
                for (review in listOf(Review.AUTOMATIC, Review.APPROVE_BOTH, Review.DECLINE_AUDIO,
                    Review.DECLINE_TEXT, Review.CHANGE_SELECTION)) add(both to review)
                if (localInstalled) {
                    for (review in listOf(Review.AUTOMATIC, Review.TRANSCRIPT_ONLY, Review.WITH_LANGUAGE)) {
                        add(setOf(CloudTask.CLEANUP) to review)
                    }
                    add(both to Review.ON_DEVICE)
                }
            }
            for ((stagesEnabled, review) in stages) {
                Log.i("SeliaCloudQA", "review=$review tasks=$stagesEnabled")
                val cleanup = CloudTask.CLEANUP in stagesEnabled
                val cloudSpeech = CloudTask.TRANSCRIPTION in stagesEnabled
                val onDevice = retryUnmatched || review == Review.ON_DEVICE || review == Review.RECOVER_ON_DEVICE
                save(CloudTask.CLEANUP, cleanup, if (onDevice) Review.AUTOMATIC else review,
                    shareLanguage = review == Review.TRANSCRIPT_ONLY || review == Review.WITH_LANGUAGE)
                save(CloudTask.TRANSCRIPTION, cloudSpeech, review)
                if (!cloudSpeech || onDevice || review == Review.CANCEL_RECOVERY) {
                    SpeakSettings.save(context, unmatchedConfig ?: recoveryConfig ?:
                        SpeakConfig(activeModelId = local.id, language = "en", enabled = true))
                }
                var offset = 0
                val delivered = CompletableDeferred<Unit>()
                val replay: (ShortArray) -> Unit = { chunk ->
                    val count = minOf(chunk.size, pcm.size - offset)
                    pcm.copyInto(chunk, startIndex = offset, endIndex = offset + count)
                    chunk.fill(0, fromIndex = count)
                    offset += count
                    if (offset == pcm.size) delivered.complete(Unit)
                }
                check(VoiceAccessibilityService.nextCloudTransportForTest.compareAndSet(null, transport))
                check(VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(null, replay))
                var readiness: AutoCloseable? = null
                try {
                    if (fallback != null && review != Review.NO_LOCAL_MODEL) {
                        readiness = temporarilyHideModelReadiness(context, fallback)
                    }
                    automation.tap(automation.awaitControl(start, without = undo, editorMatches = ::restored))
                    withTimeout(30_000) { delivered.await() }
                    val stop = automation.awaitControl(finish, editorMatches = ::restored)
                    check(paths.isEmpty())
                    automation.tap(stop)
                    if (recoverCloudSpeech) {
                        if (review == Review.NO_LOCAL_MODEL) {
                            automation.awaitControl(start, without = undo, editorMatches = ::restored)
                            check(paths.toList() == listOf(livePath))
                            Log.i("SeliaCloudQA", "passed review=$review tasks=$stagesEnabled")
                            paths.clear()
                            continue
                        }
                        val recoveryLabel = if (onDevice) R.string.cloud_transcribe_on_device else R.string.cancel
                        val recover = reviewButton(recoveryLabel, context.getString(R.string.cloud_recover_audio))
                        check(reviewNodes(context.getString(R.string.cloud_recover_rate_limit_title)).isNotEmpty())
                        check(paths.toList() == listOf(livePath))
                        tapReviewButton(recover)
                        if (!onDevice) {
                            automation.awaitControl(start, without = undo, editorMatches = ::restored)
                            check(paths.toList() == listOf(livePath))
                            Log.i("SeliaCloudQA", "passed review=$review tasks=$stagesEnabled")
                            paths.clear()
                            continue
                        }
                    } else if (cloudSpeech && review != Review.AUTOMATIC) {
                        val sendAudio = reviewButton(R.string.cloud_review_send_audio, profile.baseUrl)
                        check(paths.isEmpty())
                        if (review == Review.CHANGE_SELECTION) {
                            check(field().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 7)
                            }))
                            automation.awaitControl(start, without = undo, editorMatches = {
                                it.text.toString() == original && it.textSelectionStart == 7 && it.textSelectionEnd == 7
                            })
                            check(reviewNodes(context.getString(R.string.cloud_review_send_audio)).isEmpty())
                            check(paths.isEmpty())
                            check(field().performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 7)
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, 15)
                            }))
                            continue
                        }
                        if (review == Review.DECLINE_AUDIO) {
                            check(reviewNodes(context.getString(R.string.cloud_review_on_device)).isEmpty())
                            tapReviewButton(reviewButton(R.string.cancel, profile.baseUrl))
                            automation.awaitControl(start, without = undo, editorMatches = ::restored)
                            check(paths.isEmpty())
                            continue
                        }
                        if (onDevice) {
                            tapReviewButton(reviewButton(R.string.cloud_review_on_device, profile.baseUrl))
                        } else {
                            tapReviewButton(sendAudio)
                            val sendText = reviewButton(R.string.cloud_review_send_text, transcript)
                            check(paths.toList() == listOf("/v1/audio/transcriptions"))
                            if (review == Review.APPROVE_BOTH) tapReviewButton(sendText)
                            else tapReviewButton(reviewButton(R.string.use_raw_transcript, transcript))
                        }
                    } else if (review == Review.TRANSCRIPT_ONLY || review == Review.WITH_LANGUAGE) {
                        val sendText = reviewButton(R.string.cloud_review_send_text, "(en)")
                        val sendWithLanguage = reviewButton(R.string.cloud_review_send_text_with_language, profile.baseUrl)
                        check(paths.isEmpty())
                        tapReviewButton(if (review == Review.WITH_LANGUAGE) sendWithLanguage else sendText)
                    }
                    if (retryUnmatched) {
                        val model = checkNotNull(ModelCatalog.byId(checkNotNull(unmatchedConfig).activeModelId))
                        val label = context.getString(R.string.dictation_route_retry)
                        val message = context.getString(R.string.dictation_route_retry_message, model.name)
                        val retry = reviewButton(R.string.dictation_route_retry, message)
                        check(paths.isEmpty()) { "$label must be offered before any upload" }
                        tapReviewButton(retry)
                    }
                    val cleaned = cleanup && review != Review.DECLINE_TEXT && !onDevice
                    val result = if (cleaned) edited else transcript
                    val inserted = try {
                        automation.awaitControl(undo, editorMatches = {
                            val text = it.text.toString()
                            if (retryUnmatched) {
                                val caret = text.length - " After".length
                                caret > 7 && text.startsWith("Before ") && text.endsWith(" After") &&
                                    text.substring(7, caret).wordsOnly() == english &&
                                    it.textSelectionStart == caret && it.textSelectionEnd == caret
                            } else if (onDevice) text.wordsOnly() == "before $english after"
                            else text == "Before $result After"
                        })
                    } catch (error: IllegalStateException) {
                        throw IllegalStateException("Insertion failed for $review with $stagesEnabled and requests $paths", error)
                    }
                    val expected = if (recoverCloudSpeech) listOf(livePath) else
                        listOfNotNull("/v1/audio/transcriptions".takeIf { cloudSpeech && !onDevice },
                        "/v1/chat/completions".takeIf { cleaned })
                    check(paths.toList() == expected)
                    check(languageHints.toList() == if (cleaned) {
                        listOf(if (review == Review.WITH_LANGUAGE) "en" else "")
                    } else emptyList())
                    if (cloudSpeech || onDevice) {
                        check(cleanInputs.toList() == if (cleaned) listOf(transcript) else emptyList())
                    } else {
                        check(cleanInputs.single().wordsOnly() == english)
                    }
                    automation.tap(inserted)
                    automation.awaitControl(start, without = undo, editorMatches = ::restored)
                    if (unmatchedConfig != null) check(SpeakSettings.load(context) == unmatchedConfig)
                    if (recoveryConfig != null) check(SpeakSettings.load(context) == recoveryConfig)
                    Log.i("SeliaCloudQA", "passed review=$review tasks=$stagesEnabled")
                    paths.clear()
                    cleanInputs.clear()
                    languageHints.clear()
                } finally {
                    VoiceAccessibilityService.nextCloudTransportForTest.compareAndSet(transport, null)
                    VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replay, null)
                    readiness?.close()
                }
            }
        } finally {
            context.startActivity(Intent(intent).putExtra(OverlayPowerEditorActivity.CLOSE, true))
            info.flags = flags
            automation.serviceInfo = info
            check(prefs.edit().putString(SpeakSettings.CONFIGURATION_KEY, previous).commit())
            owned.forEach { (task, revision) -> settings.remove(task, revision) }
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
