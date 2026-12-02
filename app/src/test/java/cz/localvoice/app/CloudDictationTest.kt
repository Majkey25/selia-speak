package cz.localvoice.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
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
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CloudDictationTest {
    private val server = MockWebServer()
    private lateinit var profile: CloudProfile
    private lateinit var client: CloudDictation
    private var authorize: (CloudTask, CloudProfile, () -> Unit) -> String = { _, _, _ -> "test-only" }
    private var finish: (CloudTask, () -> Unit) -> Unit = { _, _ -> }

    @Before fun setUp() {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val identity = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val trust = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server.useHttps(identity.sslSocketFactory())
        server.start()
        val http = CloudDictation.defaultClient.newBuilder()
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
        for (invalid in listOf(response.replace("stop", "length"), response + " trailing")) {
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
