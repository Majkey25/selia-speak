package cz.localvoice.app

import com.google.gson.JsonObject
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

internal class GeminiLiveDictation(
    private val http: OkHttpClient,
    private val authorizedKey: (CloudTask, CloudProfile, (() -> Unit)?) -> String,
    private val finishRequest: (CloudTask, () -> Unit) -> Unit,
) {
    suspend fun transcribe(
        profile: CloudProfile,
        model: GeminiLiveModel,
        samples: FloatArray,
        span: IntRange,
    ): String = withTimeoutOrNull(CloudDictation.REQUEST_TIMEOUT_SECONDS * 1000L) {
        val translating = model == GeminiLiveModel.TRANSLATION
        val setup = setupMessage(profile, model)
        val listener = LiveResponse(translating)
        val socket = AtomicReference<WebSocket>()
        val task = CloudTask.TRANSCRIPTION
        val cancel: () -> Unit = {
            listener.fail()
            socket.get()?.cancel()
        }
        try {
            authorizedKey(task, profile, cancel)
            val client = http.newBuilder().addInterceptor { chain ->
                val key = authorizedKey(task, profile, null)
                listener.checkOpen()
                chain.proceed(chain.request().newBuilder().header("x-goog-api-key", key).build())
            }.build()
            val request = Request.Builder().url("${GeminiLiveModel.BASE_URL}$LIVE_PATH").build()
            val connection = client.newWebSocket(request, listener).also(socket::set)
            listener.connected.await()
            authorizedKey(task, profile, null)
            listener.send(connection, setup)
            listener.ready.await()
            authorizedKey(task, profile, null)
            if (!translating) listener.send(connection, """{"realtimeInput":{"activityStart":{}}}""")
            var start = span.first
            while (start <= span.last) {
                currentCoroutineContext().ensureActive()
                while (connection.queueSize() > MAX_QUEUED_BYTES) {
                    listener.checkOpen()
                    delay(10L)
                }
                val end = minOf(start + AUDIO_CHUNK_SAMPLES, span.last + 1)
                val pcm = Buffer()
                for (i in start until end) pcm.writeShortLe(samples[i].cloudPcm16())
                val audio = JSONObject().put("mimeType", "audio/pcm;rate=${AudioCapture.SAMPLE_RATE}")
                    .put("data", Base64.getEncoder().encodeToString(pcm.readByteArray()))
                listener.send(connection, JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString())
                start = end
            }
            val end = if (translating) """{"realtimeInput":{"audioStreamEnd":true}}"""
                else """{"realtimeInput":{"activityEnd":{}}}"""
            listener.endAudio(connection, end)
            listener.result.await()
        } finally {
            socket.get()?.cancel()
            finishRequest(task, cancel)
        }
    } ?: throw CloudRequestException()

    private fun setupMessage(profile: CloudProfile, model: GeminiLiveModel): String {
        val generation = JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
        val setup = JSONObject().put("model", "models/${model.id}").put("generationConfig", generation)
        if (model == GeminiLiveModel.TRANSLATION) {
            setup.put("outputAudioTranscription", JSONObject())
            generation.put("translationConfig", JSONObject().put("targetLanguageCode", requireNotNull(profile.targetLanguage))
                .put("echoTargetLanguage", true))
        } else {
            setup.put("inputAudioTranscription", JSONObject())
            setup.put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject().put("disabled", true)))
        }
        return JSONObject().put("setup", setup).toString()
    }

    private class LiveResponse(private val translating: Boolean) : WebSocketListener() {
        val connected = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Unit>()
        val result = CompletableDeferred<String>()
        private val audioEnded = AtomicBoolean()
        private val transcript = StringBuilder()
        private var transcriptionFinished = false
        private var generationComplete = false
        private var turnComplete = false

        fun checkOpen() = check(!result.isCompleted)

        fun send(socket: WebSocket, message: String) {
            checkOpen()
            check(socket.send(message))
        }

        fun endAudio(socket: WebSocket, message: String) {
            audioEnded.set(true)
            send(socket, message)
        }

        override fun onOpen(webSocket: WebSocket, response: Response) { connected.complete(Unit) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (bytes.size > MAX_FRAME_BYTES) return fail()
            try {
                onMessage(webSocket, bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
            } catch (_: java.nio.charset.CharacterCodingException) {
                fail()
            }
        }
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (result.isCompleted) return
            try {
                check(text.length <= MAX_FRAME_BYTES)
                val message = parseCloudResponse(text)
                check(listOf("error", "goAway", "toolCall").none(message::has))
                if (message.has("setupComplete")) {
                    check(message["setupComplete"].isJsonObject && ready.complete(Unit))
                    return
                }
                val content = message.getAsJsonObject("serverContent") ?: return
                check(ready.isCompleted && !content.flag("interrupted"))
                val ended = audioEnded.get()
                val segment = content.getAsJsonObject(if (translating) "outputTranscription" else "inputTranscription")
                if (segment != null) {
                    val tail = segment["text"]?.let {
                        check(it.isJsonPrimitive && it.asJsonPrimitive.isString)
                        it.asString
                    }.orEmpty()
                    check(tail.length <= LocalRecognizer.MAX_TRANSCRIPT_CHARS - transcript.length)
                    transcript.append(tail)
                    transcriptionFinished = ended && segment.flag("finished")
                }
                if (ended) {
                    if (segment != null) generationComplete = false
                    if (content.flag("generationComplete")) generationComplete = true
                    val turnEnded = content.flag("turnComplete")
                    val interactionStatus = content["interactionStatus"]?.asString
                    if (turnEnded) turnComplete = interactionStatus != "IN_PROGRESS"
                    // Input transcription can arrive independently of the model's turn completion.
                    val finished = if (translating) {
                        turnEnded && generationComplete && interactionStatus == "IDLE"
                    } else turnComplete && transcriptionFinished
                    if (finished) {
                        result.complete(transcript.toString().validatedCloudText())
                    }
                }
            } catch (_: Exception) {
                fail()
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { fail() }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            fail(CloudRequestException(rateLimited = response?.code == 429))
        }

        fun fail(error: CloudRequestException = CloudRequestException()) {
            result.completeExceptionally(error)
            ready.completeExceptionally(error)
            connected.completeExceptionally(error)
        }

        private fun JsonObject.flag(name: String): Boolean = get(name)?.let {
            check(it.isJsonPrimitive && it.asJsonPrimitive.isBoolean)
            it.asBoolean
        } ?: false
    }

    companion object {
        private const val LIVE_PATH = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val AUDIO_CHUNK_SAMPLES = AudioCapture.SAMPLE_RATE / 5
        private const val MAX_QUEUED_BYTES = 256L * 1024
        private const val MAX_FRAME_BYTES = 512 * 1024
    }
}
