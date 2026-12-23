package cz.localvoice.app

import android.content.Context
import android.icu.text.BreakIterator
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.PlaybackParams
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.coroutineContext

internal data class ReaderVoice(val id: String, val name: String, val language: String)

internal object ReaderPlayback {
    private val playback = Mutex()
    val busy: Boolean get() = playback.isLocked

    /** Returns once a stopped playback has released its voice, or false if that takes too long. */
    suspend fun awaitIdle(): Boolean = withTimeoutOrNull(IDLE_TIMEOUT_MS) { playback.withLock { true } } == true

    private val attributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    suspend fun voices(context: Context): List<ReaderVoice> = withContext(Dispatchers.IO) {
        try {
            withTts(context) { tts ->
                tts.voices.orEmpty().filter { it.installedOffline() }
                    .sortedWith(compareBy<Voice> { it.locale.toLanguageTag() }
                        .thenByDescending { it.quality }.thenBy { it.latency }.thenBy { it.name })
                    .map { ReaderVoice(it.name, it.name, it.locale.toLanguageTag()) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            // A phone without a working Android TTS service can still use downloaded packs.
            emptyList()
        }
    }

    suspend fun speak(
        context: Context,
        text: String,
        language: String,
        nativeVoice: String?,
        pack: LocalVoicePack?,
        speaker: Int,
        speed: Float,
    ) {
        check(playback.tryLock()) { "Speech already active" }
        try {
            withContext(Dispatchers.IO) {
                require(text.isNotBlank() && speed.isFinite() && speed > 0)
                if (pack != null) {
                    val caller = coroutineContext
                    SemanticEngine.processWork.withLock {
                        SpeechEngineCache.shared.makeRoom(context, DETECTOR_HEADROOM_BYTES)
                        withFocus(context) {
                            if (pack.isImported) {
                                PocketStore(context).withVoice(pack) { voice ->
                                    playSamples(PocketVoice.RATE, voice.prompts(text, language), speed, voice::generate)
                                }
                            } else if (PocketCatalog.contains(pack)) {
                                PocketCatalog.withVoice(LocalVoices.store(context), pack, speaker) { voice ->
                                    playSamples(PocketVoice.RATE, voice.prompts(text, language), speed, voice::generate)
                                }
                            } else LocalVoices.open(context.applicationContext, pack, caller::ensureActive).use { synth ->
                                // A voice has nothing to say for a line of emoji or symbols.
                                val chunks = readerChunks(text, Locale.forLanguageTag(language), 180)
                                    .filter { it.any(Char::isLetterOrDigit) }
                                playSamples(synth.sampleRate, chunks) { synth.generate(it, language, speaker, speed) }
                            }
                        }
                    }
                } else {
                    val id = requireNotNull(nativeVoice)
                    withFocus(context) {
                        withTts(context) { tts -> speakAndroid(tts, text, id, language, speed) }
                    }
                }
            }
        } catch (error: LinkageError) {
            throw IllegalStateException("Speech runtime could not be loaded", error)
        } finally {
            playback.unlock()
        }
    }

    private suspend fun withFocus(context: Context, play: suspend () -> Unit) = coroutineScope {
        val audio = checkNotNull(context.getSystemService(AudioManager::class.java))
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                // A notification sound asks for a duck. Ending a long reading for it would lose the user's place.
                if (change < 0 && change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) cancel("Speech interrupted")
            }.build()
        check(audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            "Audio focus unavailable"
        }
        try {
            ensureActive()
            play()
        } finally {
            audio.abandonAudioFocusRequest(focus)
        }
    }

    private suspend fun <T> withTts(context: Context, block: suspend (TextToSpeech) -> T): T {
        val ready = CompletableDeferred<Int>()
        val tts = TextToSpeech(context.applicationContext) { ready.complete(it) }
        try {
            check(withTimeoutOrNull(10_000) { ready.await() } == TextToSpeech.SUCCESS) {
                "Android speech engine unavailable"
            }
            return block(tts)
        } finally {
            tts.shutdown()
        }
    }

    // Calling setVoice on a notInstalled voice can itself initiate a download and select a fallback.
    private fun Voice.installedOffline() = !isNetworkConnectionRequired &&
        features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == false &&
        !name.isNullOrBlank() && !locale?.language.isNullOrBlank()

    private suspend fun speakAndroid(tts: TextToSpeech, text: String, id: String, language: String, speed: Float) {
        val selected = checkNotNull(tts.voices.orEmpty().singleOrNull { it.name == id })
        check(selected.installedOffline() && selected.locale.toLanguageTag() == language)
        check(tts.setVoice(selected) == TextToSpeech.SUCCESS)
        check(tts.setSpeechRate(speed) == TextToSpeech.SUCCESS)
        check(tts.setAudioAttributes(attributes) == TextToSpeech.SUCCESS)
        val chunks = readerChunks(text, selected.locale, minOf(400, TextToSpeech.getMaxSpeechInputLength()))
        try {
            for ((index, chunk) in chunks.withIndex()) {
                coroutineContext.ensureActive()
                val current = checkNotNull(tts.voice)
                check(current.name == id && current.locale == selected.locale && current.installedOffline())
                val token = index.toString()
                val done = CompletableDeferred<Boolean>()
                val listener = object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == token) done.complete(true)
                    }
                    @Deprecated("Required by UtteranceProgressListener")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId == token) done.complete(false)
                    }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        if (utteranceId == token) done.complete(false)
                    }
                }
                check(tts.setOnUtteranceProgressListener(listener) == TextToSpeech.SUCCESS)
                coroutineContext.ensureActive()
                check(tts.speak(chunk, TextToSpeech.QUEUE_ADD, null, token) == TextToSpeech.SUCCESS)
                // onDone is sent after playback. A successful speak() only means the request was queued.
                check(withTimeoutOrNull(180_000) { done.await() } == true) { "Android speech failed" }
            }
        } finally {
            tts.stop()
        }
    }

    // Keep at most one chunk of synthesis ahead of the audio. The track is flushed on cancellation
    // immediately, but the caller's use block cannot close the model until the last JNI call returns.
    internal suspend fun <T> playSamples(
        sampleRate: Int,
        chunks: Sequence<T>,
        speed: Float = 1f,
        generate: (T) -> FloatArray,
    ) = coroutineScope {
        ensureActive()
        val channel = AudioFormat.CHANNEL_OUT_MONO
        val encoding = AudioFormat.ENCODING_PCM_FLOAT
        val minimum = AudioTrack.getMinBufferSize(sampleRate, channel, encoding)
        check(minimum > 0)
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(AudioFormat.Builder().setChannelMask(channel)
                .setEncoding(encoding).setSampleRate(sampleRate).build())
            .setBufferSizeInBytes(readerBufferBytes(sampleRate, minimum, speed))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            val parts = chunks.iterator()
            fun next() = if (parts.hasNext()) {
                val chunk = parts.next()
                async(Dispatchers.Default) { runInterruptible { generate(chunk) } }
            } else null
            var pending = next()
            var frames = 0L
            while (pending != null) {
                val samples = pending.await()
                ensureActive()
                pending = next()
                // One phrase the voice could not say must not end the rest of the reading.
                if (samples.isEmpty()) continue
                if (frames == 0L) {
                    if (speed != 1f) track.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
                    track.play()
                }
                track.writeSamples(samples)
                frames += samples.size
            }
            check(frames > 0)
            // A short final utterance after an underrun may not reach the device's start threshold.
            track.writeSamples(FloatArray(track.bufferSizeInFrames))
            checkNotNull(withTimeoutOrNull(10_000) {
                while (track.playbackHeadPosition.toUInt().toLong() < frames) delay(10)
            }) { "Speech output stalled" }
            track.stop()
        } finally {
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
            }
            track.release()
        }
    }

    private suspend fun AudioTrack.writeSamples(samples: FloatArray) {
        checkNotNull(withTimeoutOrNull(10_000 + 2_000L * samples.size / sampleRate) {
            var offset = 0
            while (offset < samples.size) {
                ensureActive()
                val count = write(samples, offset, samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                check(count >= 0) { "Speech audio write failed" }
                if (count == 0) delay(10) else offset += count
            }
        }) { "Speech audio write stalled" }
    }
}

// AudioTrack requires whole frames and consumes them faster when time stretching above 1x.
// Keep at least 125 ms of output and the device minimum at the requested rate.
internal fun readerBufferBytes(sampleRate: Int, minimum: Int, speed: Float = 1f): Int {
    val frame = Float.SIZE_BYTES
    val frames = maxOf((sampleRate + 7) / 8, (minimum + frame - 1) / frame)
    return kotlin.math.ceil(frames * maxOf(1.0, speed.toDouble())).toInt() * frame
}

private const val FIRST_CHUNK_LENGTH = 80
private const val IDLE_TIMEOUT_MS = 5_000L

internal fun readerChunks(text: String, locale: Locale, limit: Int): Sequence<String> = sequence {
    require(limit > 0)
    val sentences = BreakIterator.getSentenceInstance(locale).apply { setText(text) }
    val lines = BreakIterator.getLineInstance(locale).apply { setText(text) }
    val characters = BreakIterator.getCharacterInstance(locale).apply { setText(text) }
    var start = 0
    var next = sentences.next()
    while (start < text.length) {
        val bound = start + minOf(limit, text.length - start)
        // Nothing plays until the first chunk is ready, so it holds fewer whole sentences.
        val packed = if (start == 0) minOf(limit, FIRST_CHUNK_LENGTH) else limit
        var end = start
        while (next != BreakIterator.DONE && next <= bound && (end == start || next - start <= packed)) {
            end = next
            next = sentences.next()
        }
        if (end <= start) end = lines.preceding(bound + 1)
        if (end <= start) end = characters.preceding(bound + 1)
        require(end > start) { "A character exceeds the speech chunk limit" }
        val chunk = text.substring(start, end).trim()
        if (chunk.isNotEmpty()) yield(chunk)
        start = end
    }
}
