package cz.localvoice.app

import android.app.ActivityManager
import android.os.Process
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class LiveDictationInstrumentedTest {
    @Test
    fun nativeStreamingAndLocalCleanupKeepTheFinalCorrectionInsideTheDictation() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val requested = requireNotNull(ModelCatalog.byId(arguments.getString("streamingModel") ?: "zipformer-en-streaming"))
        require(requested.streaming && "en" in requested.languages)
        val editingId = arguments.getString("semanticModel") ?: "qwen3-17b-editing"
        val editing = editingId.takeUnless { it == "off" }?.let { requireNotNull(ModelCatalog.byId(it)) }
        val paced = arguments.getString("pacedReplay") == "true"
        val fixture = File(context.filesDir, "asr-fixture.wav")
        val started = SystemClock.elapsedRealtime()
        val cpuStarted = Process.getElapsedCpuTime()
        val routeReplay = arguments.getString("routeReplay") == "true"
        val speech = withContext(Dispatchers.Default) {
            val repository = ModelRepository(context)
            assertTrue("Install ${requested.id} first", repository.verify(requested))
            assertTrue("Copy the pinned ASR fixture first; see QA.md", fixture.isFile)
            val digest = MessageDigest.getInstance("SHA-256").digest(fixture.readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals("6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f", digest)
            if (!routeReplay) requested else {
                val detector = requireNotNull(ModelCatalog.byId("whisper-base-lid"))
                assertTrue("Install the Whisper Base detector first", repository.verify(detector))
                val samples = WaveReader.readWave(fixture.path).samples
                val detected = SpeechLanguageDetector(context, detector).use { it.detect(samples) }
                assertEquals("en", detected)
                val fallback = "zipformer-en-streaming"
                val config = SpeakConfig(activeModelId = fallback, language = "en", routingEnabled = true,
                    detectorModelId = detector.id, routes = mapOf("en" to requested.id))
                SpeakSettings.selectModel(config, detected, setOf(fallback, requested.id)).also {
                    assertEquals(requested.id, it.id)
                }
            }
        }
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val finalOnly = arguments.getString("finalOnly")?.toBooleanStrict()
            ?: (editing != null && !ModelCatalog.allowsLiveCleanup(speech, editing, memory.totalMem))
        val engine = editing?.let { SemanticEngine(context, it) }
        try {
            withContext(Dispatchers.Main.immediate) {
                coroutineScope {
                    val original = FieldFacts("fixture.editor", 1, "message", 0, 0, 100, 100,
                        "Before | after", 7, 7, true, true, true, false, InputType.TYPE_CLASS_TEXT)
                    val draft = FieldDraft(FieldSnapshot.from(original))
                    var current = original
                    var offered = 0
                    var edits = 0
                    var published = 0
                    var rawWrites = 0
                    var firstPreviewMs = -1L
                    var lastPreviewLagMs = 0L
                    var editsDuringReplay = 0
                    var stopRequestedAt = 0L
                    var finalOfferedAt: Long? = null
                    var finalQueueMs = 0L
                    val updates = LiveTextCleanup()
                    fun write(text: String) {
                        val result = checkNotNull(draft.replacement(text, current))
                        draft.acknowledge(result)
                        current = current.copy(text = result.text,
                            selectionStart = result.cursor, selectionEnd = result.cursor)
                    }
                    fun publish(cleaned: String) {
                        write(cleaned)
                        published++
                    }
                    val worker = engine?.let { semantic ->
                        async {
                            val repository = ModelRepository(context)
                            var verified = false
                            updates.run(edit = { text, language, checkpoint ->
                                finalOfferedAt?.let { finalQueueMs = SystemClock.elapsedRealtime() - it }
                                if (!verified) {
                                    check(repository.verify(requireNotNull(editing))) { "Install $editingId first" }
                                    verified = true
                                }
                                edits++
                                semantic.editSession(text, language) { checkpoint() }
                            }, publish = { publish(it) })
                        }
                    }
                    try {
                        val transcript = withContext(Dispatchers.Default) {
                            val wave = WaveReader.readWave(fixture.path)
                            assertEquals(AudioCapture.SAMPLE_RATE, wave.sampleRate)
                            val passes = if (paced) (30 * wave.sampleRate + wave.samples.size - 1) / wave.samples.size else 1
                            val replayStart = SystemClock.elapsedRealtime()
                            Log.i("SeliaSpeakQA", "replay_begin speech=${speech.id} cleanup=$editingId audio_ms=${wave.samples.size * passes * 1_000L / wave.sampleRate}")
                            LocalRecognizer(context, speech, "en").use { recognizer ->
                                recognizer.openStream().use { stream ->
                                    var previous = ""
                                    var delivered = 0L
                                    repeat(passes) {
                                        for (offset in wave.samples.indices step 1_600) {
                                            val chunk = wave.samples.copyOfRange(offset, minOf(offset + 1_600, wave.samples.size))
                                            delivered += chunk.size
                                            val due = replayStart + delivered * 1_000L / wave.sampleRate
                                            if (paced) delay((due - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                                            val partial = stream.accept(chunk).text
                                            lastPreviewLagMs = (SystemClock.elapsedRealtime() - due).coerceAtLeast(lastPreviewLagMs)
                                            if (partial.isNotBlank() && partial != previous) {
                                                withContext(Dispatchers.Main.immediate) {
                                                    if (offered == 0) firstPreviewMs = SystemClock.elapsedRealtime() - replayStart
                                                    write(updates.previewText(partial, "en") ?: partial)
                                                    rawWrites++
                                                    if (worker != null && !finalOnly) updates.offer(partial, "en")
                                                    offered++
                                                }
                                                previous = partial
                                            }
                                        }
                                    }
                                    withContext(Dispatchers.Main.immediate) {
                                        stopRequestedAt = SystemClock.elapsedRealtime()
                                        assertTrue("The draft did not receive any raw updates before Stop", rawWrites > 0)
                                        editsDuringReplay = edits
                                        if (finalOnly) assertEquals("The deferred model ran during streaming", 0, editsDuringReplay)
                                        updates.stopPreviews()
                                    }
                                    stream.finish().text
                                }
                            }
                        }
                        val recognizedAt = SystemClock.elapsedRealtime()
                        Log.i("SeliaSpeakQA", "replay_end speech=${speech.id} cleanup=$editingId")
                        assertTrue("Recognizer produced no changing native hypotheses", offered > 0)
                        assertTrue("No useful native final transcript", transcript.length > 20)
                        // The public audio supplies the dictation; the correction is a controlled final hypothesis.
                        val final = if (worker == null) transcript.also(::publish) else {
                            finalOfferedAt = SystemClock.elapsedRealtime()
                            updates.finish("$transcript Never mind, just say O K.", "en")
                            worker.await().also { assertEquals("OK", it.trim().trimEnd('.')) }
                        }
                        assertEquals("Before ${final}| after", current.text)
                        assertEquals(7 + final.length, current.selectionStart)
                        assertTrue(draft.canRestore(current))
                        assertTrue(published > 0)
                        Log.i("SeliaSpeakQA", "integrated_fixture speech=${speech.id} model=$editingId routed=$routeReplay " +
                            "ram_bytes=${memory.totalMem} final_only=$finalOnly hypotheses=$offered " +
                            "raw_writes=$rawWrites edits=$edits replay_edits=$editsDuringReplay publishes=$published " +
                            "first_ms=$firstPreviewMs max_feed_lag_ms=$lastPreviewLagMs asr_ms=${recognizedAt - started} " +
                            "final_queue_ms=$finalQueueMs post_recognition_ms=${SystemClock.elapsedRealtime() - recognizedAt} " +
                            "stop_to_final_ms=${SystemClock.elapsedRealtime() - stopRequestedAt} " +
                            "cpu_ms=${Process.getElapsedCpuTime() - cpuStarted}")
                    } finally {
                        updates.cancel()
                        worker?.cancelAndJoin()
                    }
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Default) { engine?.close() }
        }
    }
}
