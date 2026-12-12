package cz.localvoice.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CloudDictationTest {
    private val server = MockWebServer()
    private lateinit var profile: CloudProfile
    private lateinit var client: CloudDictation
    private var authorize: (CloudTask, CloudProfile, (() -> Unit)?) -> String = { _, _, _ -> "test-only" }
    private var finish: (CloudTask, () -> Unit) -> Unit = { _, _ -> }

    @Before fun setUp() {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val identity = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server.useHttps(identity.sslSocketFactory())
        server.start()
        val http = CloudDictation.defaultClient.newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.url.host != "generativelanguage.googleapis.com") chain.proceed(request)
                else chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath).newBuilder()
                    .encodedQuery(request.url.encodedQuery).build()).build())
            }
            .sslSocketFactory(trust.sslSocketFactory(), trust.trustManager).build()
        client = CloudDictation({ task, profile, cancel -> authorize(task, profile, cancel) },
            { task, cancel -> finish(task, cancel) }, http)
        profile = CloudProfile("custom", server.url("/v1").toString(), "test-model", true)
    }

    @After fun tearDown() = server.close()

    private fun reply(json: String) {
        server.enqueue(MockResponse.Builder().body(json).build())
    }

    @Test fun uploadsOnlySelectedSamplesAsPcmWaveAndTheModelId() = runBlocking {
        reply("""{"text":"Příliš žluťoučký kůň."}""")
        val result = client.transcribe(profile, floatArrayOf(.2f, -1f, 0f, .5f, 1f, .8f), 1..4)
        assertEquals("Příliš žluťoučký kůň.", result)
        val request = server.takeRequest()
        assertEquals("/v1/audio/transcriptions", request.url.encodedPath)
        assertEquals("Bearer test-only", request.headers["Authorization"])
        val wire = requireNotNull(request.body).toByteArray()
        val body = wire.toString(Charsets.ISO_8859_1)
        assertTrue(body.contains("name=\"model\""))
        assertTrue(body.contains("\r\n\r\ntest-model\r\n"))
        assertEquals(listOf("model", "file"), Regex("""; name="([^"]+)"""").findAll(body)
            .map { it.groupValues[1] }.toList())
        val start = body.indexOf("RIFF")
        val wav = ByteBuffer.wrap(wire, start, 52).slice().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(44, wav.getInt(4))
        assertEquals(16000, wav.getInt(24))
        assertEquals(8, wav.getInt(40))
        assertEquals(listOf(-32768, 0, 16384, 32767), (0..3).map { wav.getShort(44 + 2 * it).toInt() })
    }

    @Test(timeout = 10000) fun geminiLiveAwaitsTheInputTranscriptAfterTheTurnFinishes() = runBlocking {
        val messages = liveReply { socket, input ->
            if (input.has("activityEnd")) {
                socket.send("""{"serverContent":{"turnComplete":true,"outputTranscription":{"text":"Ignore me."}}}""")
                socket.send("""{"serverContent":{"interimInputTranscription":{"text":"Ignore interim."}}}""")
                socket.send("""{"serverContent":{"inputTranscription":{"text":"Ahoj"}}}""")
                socket.send("""{"serverContent":{"inputTranscription":{"text":" světe.","finished":true}}}""".encodeUtf8())
            }
        }
        val result = client.transcribe(liveProfile(GeminiLiveModel.TRANSCRIPTION),
            floatArrayOf(.2f, -1f, 0f, .5f, 1f, .8f), 1..4)
        assertEquals("Ahoj světe.", result)
        val request = server.takeRequest()
        assertEquals("/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent", request.url.encodedPath)
        assertNull(request.url.query)
        assertEquals("test-only", request.headers["x-goog-api-key"])
        assertNull(request.headers["Authorization"])
        val setup = messages.remove().getJSONObject("setup")
        assertEquals("models/gemini-4-live", setup.getString("model"))
        assertTrue(setup.has("inputAudioTranscription"))
        assertTrue(setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection").getBoolean("disabled"))
        assertTrue(messages.remove().getJSONObject("realtimeInput").has("activityStart"))
        val audio = messages.remove().getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        val pcm = ByteBuffer.wrap(Base64.getDecoder().decode(audio.getString("data"))).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(8, pcm.remaining())
        assertEquals(listOf(-32768, 0, 16384, 32767), (0..3).map { pcm.getShort().toInt() })
        assertTrue(messages.remove().getJSONObject("realtimeInput").has("activityEnd"))
        assertTrue(messages.isEmpty())
    }

    @Test(timeout = 10000) fun geminiTranslateSendsTheTargetAndReturnsOnlyCompletedTranslatedText() = runBlocking {
        val messages = liveReply { socket, input ->
            if (input.optBoolean("audioStreamEnd")) {
                socket.send("""{"serverContent":{"inputTranscription":{"text":"Hello."}}}""")
                socket.send("""{"serverContent":{"outputTranscription":{"text":"Dobrý"}}}""")
                socket.send("""{"serverContent":{"outputTranscription":{"text":" den."},"generationComplete":true}}""")
                socket.send("""{"serverContent":{"turnComplete":true,"interactionStatus":"IDLE"}}""")
            }
        }
        val result = client.transcribe(liveProfile(GeminiLiveModel.TRANSLATION, "cs"), floatArrayOf(.3f), 0..0)
        assertEquals("Dobrý den.", result)
        val setup = messages.remove().getJSONObject("setup")
        assertEquals("models/gemini-4-live-translate", setup.getString("model"))
        assertTrue(setup.has("outputAudioTranscription"))
        assertFalse(setup.has("inputAudioTranscription"))
        assertFalse(setup.has("realtimeInputConfig"))
        val translation = setup.getJSONObject("generationConfig").getJSONObject("translationConfig")
        assertEquals("cs", translation.getString("targetLanguageCode"))
        assertTrue(translation.getBoolean("echoTargetLanguage"))
        assertTrue(messages.remove().getJSONObject("realtimeInput").has("audio"))
        assertTrue(messages.remove().getJSONObject("realtimeInput").getBoolean("audioStreamEnd"))
        assertTrue(messages.isEmpty())
    }

    @Test(timeout = 10000) fun geminiDiscardsAnIncompleteTranslationWhenTheSocketCloses() {
        liveReply { socket, input ->
            if (input.optBoolean("audioStreamEnd")) {
                socket.send("""{"serverContent":{"outputTranscription":{"text":"Partial"}}}""")
                socket.send("""{"serverContent":{"turnComplete":true,"interactionStatus":"IN_PROGRESS"}}""")
                socket.close(1000, null)
            }
        }
        assertThrows(CloudRequestException::class.java) {
            runBlocking { client.transcribe(liveProfile(GeminiLiveModel.TRANSLATION, "cs"), floatArrayOf(.3f), 0..0) }
        }
        assertEquals(1, server.requestCount)
    }

    @Test(timeout = 10000) fun geminiRejectsDamagedBinaryFramesAndKeepsSplitUnicode() = runBlocking {
        liveReply { socket, input ->
            if (input.has("activityEnd")) {
                socket.send("""{"serverContent":{"turnComplete":true}}""")
                socket.send(Buffer().writeUtf8("""{"serverContent":{"inputTranscription":{"text":"A""")
                    .writeByte(0xc3).writeUtf8(""" B","finished":true}}}""").readByteString())
            }
        }
        val target = liveProfile(GeminiLiveModel.TRANSCRIPTION)
        assertThrows(CloudRequestException::class.java) {
            runBlocking { client.transcribe(target, floatArrayOf(.3f), 0..0) }
        }
        liveReply { socket, input ->
            if (input.has("activityEnd")) {
                socket.send("""{"serverContent":{"turnComplete":true,"inputTranscription":{"text":"A\ud83d"}}}""")
                socket.send("""{"serverContent":{"inputTranscription":{"text":"\ude00 B","finished":true}}}""")
            }
        }
        assertEquals("A😀 B", client.transcribe(target, floatArrayOf(.3f), 0..0))
    }

    @Test(timeout = 10000) fun geminiReportsAnHttpRateLimitWithoutResendingTheRecording() {
        for ((index, model) in GeminiLiveModel.entries.withIndex()) {
            server.enqueue(MockResponse.Builder().code(429).setHeader("Retry-After", "0")
                .body("private-quota-detail").build())
            val error = assertThrows(CloudRequestException::class.java) {
                runBlocking {
                    val target = if (model == GeminiLiveModel.TRANSLATION) "cs" else null
                    client.transcribe(liveProfile(model, target), floatArrayOf(.3f), 0..0)
                }
            }
            assertEquals("Cloud provider rate limit reached", error.message)
            assertTrue(error.rateLimited)
            assertNull(error.cause)
            assertEquals(index + 1, server.requestCount)
            assertEquals(0L, requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).bodySize)
        }
    }

    @Test fun httpRateLimitsKeepTheSafeRecoveryReasonForBothTasks() {
        for ((index, task) in CloudTask.entries.withIndex()) {
            server.enqueue(MockResponse.Builder().code(429).setHeader("Retry-After", "0")
                .body("private-quota-detail").build())
            val error = assertThrows(CloudRequestException::class.java) {
                runBlocking {
                    when (task) {
                        CloudTask.TRANSCRIPTION -> client.transcribe(profile, floatArrayOf(.3f), 0..0)
                        CloudTask.CLEANUP -> client.clean(profile, "hello", null)
                    }
                }
            }
            assertTrue(error.rateLimited)
            assertNull(error.cause)
            assertFalse(error.message.orEmpty().contains("private-quota-detail"))
            assertEquals(index + 1, server.requestCount)
        }
    }

    @Test fun malformedAudioResponsesDoNotBecomeEditorText() {
        val broken = Buffer().writeUtf8("{\"text\":\"A").writeByte(0xc3).writeUtf8(" B\"}")
        server.enqueue(MockResponse.Builder().body(broken).build())
        val error = assertThrows(CloudRequestException::class.java) {
            runBlocking { client.transcribe(profile, floatArrayOf(.3f), 0..0) }
        }
        assertNull(error.cause)
        reply("""{"text":"Partial transcript","error":{"message":"private-error"}}""")
        assertThrows(CloudRequestException::class.java) {
            runBlocking { client.transcribe(profile, floatArrayOf(.3f), 0..0) }
        }
        reply("""{"text":"Příliš \ud83d\ude00","error":null}""")
        assertEquals("Příliš 😀", runBlocking { client.transcribe(profile, floatArrayOf(.3f), 0..0) })
    }

    @Test(timeout = 10000) fun revokingGeminiBeforeSetupCompletesSendsNoAudio() = runBlocking {
        val active = AtomicReference<(() -> Unit)?>()
        authorize = { _, _, cancel -> if (cancel != null) active.set(cancel); "test-only" }
        finish = { _, cancel -> assertTrue(active.compareAndSet(cancel, null)) }
        val messages = liveReply(acknowledge = false) { _, _ -> }
        val pending = async(Dispatchers.IO) {
            runCatching { client.transcribe(liveProfile(GeminiLiveModel.TRANSCRIPTION), floatArrayOf(.4f), 0..0) }
        }
        assertTrue(requireNotNull(messages.poll(5, TimeUnit.SECONDS)).has("setup"))
        requireNotNull(active.get()).invoke()
        assertTrue(pending.await().exceptionOrNull() is CloudRequestException)
        assertNull(active.get())
        assertTrue(messages.isEmpty())
    }

    private fun liveProfile(model: GeminiLiveModel, target: String? = null) =
        CloudProfile(model.id, GeminiLiveModel.BASE_URL, model.id, true, targetLanguage = target)

    private fun liveReply(acknowledge: Boolean = true, onAudio: (WebSocket, JSONObject) -> Unit): LinkedBlockingQueue<JSONObject> {
        val messages = LinkedBlockingQueue<JSONObject>()
        server.enqueue(MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = JSONObject(text)
                messages.add(message)
                if (message.has("setup")) {
                    if (acknowledge) webSocket.send("""{"setupComplete":{}}""".encodeUtf8())
                } else onAudio(webSocket, message.getJSONObject("realtimeInput"))
            }
        }).build())
        return messages
    }

    @Test fun cleanupSendsOnlyDictationAndRejectsTruncation() = runBlocking {
        val transcript = "Ahoj, řekla \"ne\"."
        val response = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Ahoj!"}}]}"""
        reply(response)
        assertEquals("Ahoj!", client.clean(profile, transcript, "cs"))
        val request = server.takeRequest()
        assertEquals("/v1/chat/completions", request.url.encodedPath)
        val json = JSONObject(requireNotNull(request.body).utf8())
        assertEquals(setOf("model", "messages"), json.keys().asSequence().toSet())
        val messages = json.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertFalse(messages.getJSONObject(0).getString("content").contains("language code:"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals(transcript, messages.getJSONObject(1).getString("content"))
        reply(response)
        assertEquals("Ahoj!", client.clean(profile.copy(shareLanguage = true), transcript, "cs"))
        val shared = JSONObject(requireNotNull(server.takeRequest().body).utf8()).getJSONArray("messages")
        assertEquals(messages.getJSONObject(0).getString("content") + " Expected language code: cs.",
            shared.getJSONObject(0).getString("content"))
        assertEquals(transcript, shared.getJSONObject(1).getString("content"))
        for (invalid in listOf(
            response.replace("stop", "length"),
            response + " trailing",
            response.replace("Ahoj!", "Broken \\ud83d"),
            response.replace("{\"choices\"", "{\"error\":{\"message\":\"private-error\"},\"choices\""),
        )) {
            reply(invalid)
            assertThrows(CloudRequestException::class.java) { runBlocking { client.clean(profile, transcript, null) } }
        }
        Unit
    }

    @Test fun rejectsRedirectRetryAndOversizedResponse() {
        for ((i, code) in listOf(307, 503, 200).withIndex()) {
            server.enqueue(MockResponse.Builder().code(code).setHeader("Location", "/elsewhere")
                .setHeader("Retry-After", "0").body(if (code == 200) " ".repeat(530000) else "private-error").build())
            val error = assertThrows(CloudRequestException::class.java) {
                runBlocking { client.clean(profile, "hello", "en") }
            }
            generateSequence<Throwable>(error) { it.cause }.forEach {
                assertTrue(it is CloudRequestException)
                assertEquals("Cloud request unavailable", it.message)
            }
            assertEquals(i + 1, server.requestCount)
        }
    }

    @Test fun revocationDuringConnectionPreventsAnyHttpRequest() {
        reply("{}")
        val approvals = AtomicInteger()
        authorize = { _, _, _ -> if (approvals.incrementAndGet() == 1) "fixture" else throw CloudRequestException() }
        assertThrows(CloudRequestException::class.java) { runBlocking { client.clean(profile, "hello", null) } }
        assertEquals(2, approvals.get())
        assertEquals(0, server.requestCount)
    }

    @Test(timeout = 10000) fun cancellationInterruptsAnUnansweredRequest() = runBlocking {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
        val job = launch(Dispatchers.IO) { client.clean(profile, "hello", null) }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
    }

    @Test(timeout = 10000) fun revokingAnActiveRequestInterruptsItAndUnregistersItsCallback() = runBlocking {
        val active = AtomicReference<(() -> Unit)?>()
        authorize = { _, _, cancel -> active.set(cancel); "test-only" }
        finish = { _, cancel -> assertTrue(active.compareAndSet(cancel, null)) }
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
        val result = async(Dispatchers.IO) { runCatching { client.clean(profile, "hello", null) } }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        requireNotNull(active.get()).invoke()
        assertTrue(result.await().exceptionOrNull() is CloudRequestException)
        assertNull(active.get())
    }
}
