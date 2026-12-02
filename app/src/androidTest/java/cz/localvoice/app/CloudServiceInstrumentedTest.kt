package cz.localvoice.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
    @Test
    fun sendsOnlyFinalDictationAndRestoresSelection() = runBlocking<Unit>(Dispatchers.Default) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("cloudOverlay") == "true")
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
        val edited = "This was dictated."
        val paths = CopyOnWriteArrayList<String>()
        val cleanInputs = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            paths.add(path)
            val body = when (path) {
                "/v1/audio/transcriptions" -> JSONObject().put("text", transcript).toString()
                "/v1/chat/completions" -> {
                    val buffer = Buffer()
                    checkNotNull(request.body).writeTo(buffer)
                    val messages = JSONObject(buffer.readUtf8()).getJSONArray("messages")
                    check(messages.length() == 2 && messages.getJSONObject(1).getString("role") == "user")
                    cleanInputs.add(messages.getJSONObject(1).getString("content"))
                    """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"$edited"}}]}"""
                }
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val transport = CloudDictation(settings::authorizedKey, settings::finishRequest, client)
        val profile = CloudProfile("custom", "https://dictation.invalid/v1", "fixture", enabled = false)
        val owned = mutableMapOf<CloudTask, String>()
        fun save(task: CloudTask, enabled: Boolean) {
            settings.save(task, profile.copy(enabled = enabled), if (task in owned) null else "fixture-key",
                expectedRevision = owned[task])
            owned[task] = checkNotNull(settings.profile(task)).revision
        }
        val start = context.getString(R.string.dictation_start)
        val finish = context.getString(R.string.dictation_finish)
        val undo = context.getString(R.string.undo_last_insertion)
        fun field() = checkNotNull(automation.windows.focusedTestEditor(context.packageName))
        fun restored(node: AccessibilityNodeInfo) = node.text.toString() == original &&
            node.textSelectionStart == 7 && node.textSelectionEnd == 15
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
            val localInstalled = ModelRepository(context).isInstalled(local)
            val stages = listOf(setOf(CloudTask.TRANSCRIPTION), CloudTask.entries.toSet()) +
                if (localInstalled) listOf(setOf(CloudTask.CLEANUP)) else emptyList()
            for (stagesEnabled in stages) {
                val cleanup = CloudTask.CLEANUP in stagesEnabled
                val cloudSpeech = CloudTask.TRANSCRIPTION in stagesEnabled
                if (cleanup && settings.active(CloudTask.CLEANUP) == null) save(CloudTask.CLEANUP, true)
                if (!cloudSpeech) {
                    SpeakSettings.save(context, SpeakConfig(activeModelId = local.id, language = "en", enabled = true))
                    save(CloudTask.TRANSCRIPTION, false)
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
                try {
                    automation.tap(automation.awaitControl(start, without = undo, editorMatches = ::restored))
                    withTimeout(30_000) { delivered.await() }
                    val stop = automation.awaitControl(finish, editorMatches = ::restored)
                    check(paths.isEmpty())
                    automation.tap(stop)
                    val result = if (cleanup) edited else transcript
                    val inserted = automation.awaitControl(undo, editorMatches = { it.text.toString() == "Before $result After" })
                    val expected = listOfNotNull("/v1/audio/transcriptions".takeIf { cloudSpeech }, "/v1/chat/completions".takeIf { cleanup })
                    check(paths.toList() == expected)
                    if (cloudSpeech) {
                        check(cleanInputs.toList() == if (cleanup) listOf(transcript) else emptyList())
                    } else {
                        check(cleanInputs.single().wordsOnly() ==
                            "ask not what your country can do for you ask what you can do for your country")
                    }
                    automation.tap(inserted)
                    automation.awaitControl(start, without = undo, editorMatches = ::restored)
                    paths.clear()
                    cleanInputs.clear()
                } finally {
                    VoiceAccessibilityService.nextCloudTransportForTest.compareAndSet(transport, null)
                    VoiceAccessibilityService.nextReplayPcm16ForTest.compareAndSet(replay, null)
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
