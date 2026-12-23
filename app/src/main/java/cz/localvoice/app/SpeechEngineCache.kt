package cz.localvoice.app

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A loaded speech model without any dictation state. Exactly one owner uses it at a time. */
internal class SpeechEngine(
    val key: Key,
    val offline: OfflineRecognizer? = null,
    val online: OnlineRecognizer? = null,
    private val onRelease: () -> Unit = {
        try {
            offline?.release()
        } finally {
            online?.release()
            NativeMemory.returnFreed()
        }
    },
) {
    /** Everything the native constructor depends on. A streaming language is set per stream instead. */
    data class Key(val model: ModelSpec, val language: String?, val threads: Int)

    @WorkerThread
    fun release() = onRelease()
}

/**
 * Keeps the last speech model loaded for a while after a dictation. Opening one takes seconds on a phone,
 * so the next dictation starts and finishes sooner.
 *
 * An idle engine holds neither the recognition slot nor a file lease. Code that needs its memory releases
 * it first: another speech model, a cleanup model that does not fit beside it, a voice, or Android itself.
 */
internal class SpeechEngineCache(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val lifetimeMs: Long = 120_000,
    private val freeBytes: (Context) -> Long = ::freeMemoryBytes,
) {
    // Native release runs under this lock, so a waiting opener never loads a second model beside a dying one.
    private val lock = Any()
    @Volatile private var idle: SpeechEngine? = null
    private var expiry: Job? = null
    private var observing = false

    fun holds(model: ModelSpec): Boolean = idle?.key?.model == model

    /** Returns the matching idle engine, or releases a different one to make room for the caller's model. */
    @WorkerThread
    fun take(key: SpeechEngine.Key): SpeechEngine? = synchronized(lock) {
        if (idle?.key == key) idle.also { forget() } else {
            releaseIdle()
            null
        }
    }

    /** Takes over a healthy engine that has no open streams. */
    @WorkerThread
    fun keep(context: Context, engine: SpeechEngine) = synchronized(lock) {
        releaseIdle()
        val application = context.applicationContext
        if (freeBytes(application) < RESERVE_BYTES + engine.key.model.totalBytes) return@synchronized engine.release()
        observeMemory(application)
        idle = engine
        expiry = scope.launch {
            var checks = MEMORY_CHECKS
            do delay(lifetimeMs / MEMORY_CHECKS) while (--checks > 0 && freeBytes(application) >= RESERVE_BYTES)
            release(engine)
        }
    }

    /** Releases the idle engine unless [fits] allows it to stay beside what the caller loads next. */
    @WorkerThread
    fun release(fits: (ModelSpec) -> Boolean = { false }) = synchronized(lock) {
        if (idle?.key?.model?.let(fits) == false) releaseIdle()
    }

    /** Releases the idle engine when less than [bytes] would remain above Android's low-memory threshold. */
    @WorkerThread
    fun makeRoom(context: Context, bytes: Long) = release { freeBytes(context) >= bytes }

    fun releaseSoon() {
        scope.launch { release() }
    }

    private fun release(engine: SpeechEngine) = synchronized(lock) {
        if (idle === engine) releaseIdle()
    }

    private fun forget() {
        idle = null
        expiry?.cancel()
        expiry = null
    }

    private fun releaseIdle() {
        val engine = idle ?: return
        forget()
        engine.release()
    }

    private fun observeMemory(context: Context) {
        if (observing) return
        observing = true
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // A hidden dashboard says nothing about memory. Every other level from here asks for some back.
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW &&
                    level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) releaseSoon()
            }

            override fun onLowMemory() = releaseSoon()
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
        })
    }

    companion object {
        val shared = SpeechEngineCache()

        private const val MEMORY_CHECKS = 8
        // Kept free above Android's own low-memory threshold while an engine idles.
        private const val RESERVE_BYTES = 256L * 1_024 * 1_024

        fun freeMemoryBytes(context: Context): Long {
            val memory = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
            return if (memory.lowMemory) 0 else memory.availMem - memory.threshold
        }
    }
}
