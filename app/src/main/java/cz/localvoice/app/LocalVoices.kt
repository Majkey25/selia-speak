package cz.localvoice.app

import android.content.Context
import java.io.Closeable
import java.io.File

/**
 * A downloadable offline text-to-speech voice.
 *
 * [languages] are IETF language tags. [speakers] names each speaker index accepted by
 * [LocalVoiceSynth.generate]. [bytes] is the verified download size.
 */
data class LocalVoicePack(
    val id: String,
    val name: String,
    val languages: List<String>,
    val bytes: Long,
    val license: String,
    val licenseUrl: String,
    val source: String,
    val speakers: List<String>,
    /** A local profile can borrow the model of an installed catalog voice. */
    val requiredPackId: String? = null,
)

/**
 * Offline voices for sherpa-onnx. Every file comes from a pinned revision and is checked against
 * its size and SHA-256 before a pack counts as installed.
 *
 * [install] and [remove] run on [kotlinx.coroutines.Dispatchers.IO] and cancel cooperatively.
 * [open] verifies the files and loads the native model. Call it on a worker thread.
 */
object LocalVoices {
    val all: List<LocalVoicePack> = LocalVoicesCatalog.specs.map { it.pack }
    internal val downloadable = PocketCatalog.specs.map { it.pack } + all

    fun installed(context: Context, pack: LocalVoicePack): Boolean = store(context).installed(pack)

    fun hasPartial(context: Context, pack: LocalVoicePack): Boolean {
        val store = store(context)
        return store.directory(pack).isDirectory && !store.installed(pack)
    }

    /** Resumes saved partial files. [progress] receives verified or received bytes and the pack total. */
    suspend fun install(context: Context, pack: LocalVoicePack, progress: (Long, Long) -> Unit) =
        store(context).install(pack, progress)

    /** Fails while an install of this pack is running or a [LocalVoiceSynth] for it is open. */
    suspend fun remove(context: Context, pack: LocalVoicePack) {
        if (PocketCatalog.contains(pack)) PocketStore(context).removeDownload(pack)
        else store(context).remove(pack)
    }

    /**
     * Opens an installed pack. The pack cannot be removed or reinstalled until the result is closed.
     * Throws [IllegalStateException] when the pack is missing, changing or fails verification.
     */
    fun open(context: Context, pack: LocalVoicePack, checkActive: () -> Unit = {}): LocalVoiceSynth {
        val store = store(context)
        val spec = LocalVoicesCatalog.spec(pack)
        val lease = store.acquireVerified(pack, checkActive)
        try {
            val engine = SherpaVoiceEngine.open(spec, store.directory(pack))
            return LocalVoiceSynth(spec, engine, lease)
        } catch (error: Throwable) {
            lease.close()
            throw error
        }
    }

    internal fun store(context: Context): LocalVoiceStore =
        LocalVoiceStore(File(context.applicationContext.filesDir, LocalVoiceStore.DIRECTORY),
            LocalVoicesCatalog.specs + PocketCatalog.specs)
}

/**
 * Synthesizes float PCM in the range -1..1 with one channel at [sampleRate].
 *
 * [generate] blocks. It stops between sentences, and inside Kokoro between batches, when
 * [cancel] or [close] is called from another thread or when the calling thread is interrupted,
 * for example inside `runInterruptible`. A stopped call throws [java.util.concurrent.CancellationException].
 * Calls on one instance run one at a time.
 */
class LocalVoiceSynth internal constructor(
    private val spec: LocalVoiceSpec,
    private val engine: LocalVoiceEngine,
    private val lease: AutoCloseable,
) : Closeable {
    val pack: LocalVoicePack get() = spec.pack
    val sampleRate: Int = engine.sampleRate

    private val generation = Any()
    @Volatile private var closed = false
    @Volatile private var cancelEpoch = 0L
    private var released = false

    init {
        try {
            check(sampleRate > 0) { "The voice reported an invalid sample rate" }
            check(engine.numSpeakers == spec.pack.speakers.size) {
                "The voice has ${engine.numSpeakers} speakers but ${spec.pack.speakers.size} were expected"
            }
        } catch (error: IllegalStateException) {
            engine.release()
            lease.close()
            throw error
        }
    }

    /**
     * Returns the samples for [text]. Blank text returns an empty array.
     *
     * @param language an IETF tag from [LocalVoicePack.languages]; a region-less or regional
     *   variant such as `cs-CZ` or `en` resolves to the closest supported tag.
     * @param speaker an index into [LocalVoicePack.speakers].
     * @param speed 1 is the model's normal rate; accepted range is 0.5 to 2.
     */
    fun generate(text: String, language: String, speaker: Int, speed: Float): FloatArray {
        val tag = LocalVoiceText.resolveLanguage(spec.pack.languages, language)
            ?: throw IllegalArgumentException("${spec.pack.name} does not support $language")
        require(speaker in spec.pack.speakers.indices) {
            "Speaker $speaker is outside 0..${spec.pack.speakers.lastIndex}"
        }
        require(speed.isFinite() && speed in MIN_SPEED..MAX_SPEED) { "Speed must be between $MIN_SPEED and $MAX_SPEED" }
        val engineLanguage = spec.engineLanguages.getValue(tag)
        val epoch = cancelEpoch
        val stop = { closed || cancelEpoch != epoch || Thread.currentThread().isInterrupted }
        synchronized(generation) {
            if (stop()) throw stopped()
            val chunks = LocalVoiceText.chunks(text, LocalVoiceText.maxChunkLength(tag))
            if (chunks.isEmpty()) return FloatArray(0)
            val pause = (sampleRate * SENTENCE_PAUSE_SECONDS).toInt()
            val parts = ArrayList<FloatArray>(chunks.size)
            for (chunk in chunks) {
                if (stop()) throw stopped()
                val samples = engine.generate(chunk, speaker, speed, engineLanguage) { !stop() }
                if (stop()) throw stopped()
                if (samples.isNotEmpty()) parts += samples
            }
            return LocalVoiceText.join(parts, pause)
        }
    }

    /** Stops the [generate] call that is running now, if any. Later calls run normally. */
    fun cancel() {
        cancelEpoch++
    }

    /** Stops a running [generate], waits for it, and frees the native model. Safe to call twice. */
    override fun close() {
        closed = true
        synchronized(generation) {
            if (released) return
            released = true
            try {
                engine.release()
            } finally {
                lease.close()
            }
        }
    }

    private fun stopped() = java.util.concurrent.CancellationException("Speech synthesis was cancelled")

    internal companion object {
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2f
        const val SENTENCE_PAUSE_SECONDS = 0.2f
    }
}
