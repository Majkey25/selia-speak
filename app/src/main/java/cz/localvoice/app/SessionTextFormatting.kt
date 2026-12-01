package cz.localvoice.app

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Owns the optional ONNX session and its file lease through the last inference. */
internal class SessionTextFormatting(private val context: Context, private val repository: ModelRepository) {
    private val work = Mutex()
    private var attempted = false
    private var model: DictationFormatter? = null
    private var lease: AutoCloseable? = null

    suspend fun prepare() = withContext(Dispatchers.Default) { work.withLock { prepareLocked() } }

    suspend fun format(text: String, finished: Boolean, prepareIfNeeded: Boolean = true): String {
        if (text.isBlank()) return text
        return withContext(Dispatchers.Default) {
            val caller = currentCoroutineContext()
            work.withLock {
                if (prepareIfNeeded) prepareLocked()
                try {
                    model?.apply(text, finished) { caller.ensureActive() } ?: text
                } catch (error: CancellationException) {
                    throw error
                } catch (_: IllegalStateException) {
                    releaseLocked()
                    text
                }
            }
        }
    }

    suspend fun close() = withContext(Dispatchers.Default + NonCancellable) {
        work.withLock {
            attempted = true
            releaseLocked()
        }
    }

    private suspend fun prepareLocked() {
        if (attempted) return
        attempted = true
        val spec = ModelCatalog.formatter
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        // The 268 MB graph used 341 MiB PSS on Huawei. Keep additional headroom over Android's threshold.
        if (memory.lowMemory || memory.availMem - memory.threshold < 2 * spec.totalBytes) return
        try {
            lease = repository.acquireVerified(spec, invalidateOnMismatch = false) ?: return
            currentCoroutineContext().ensureActive()
            model = DictationFormatter.load(repository.directory(spec).toPath())
        } catch (error: CancellationException) {
            releaseLocked()
            throw error
        } catch (_: Exception) {
            releaseLocked()
        } catch (_: LinkageError) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        try {
            model?.close()
        } finally {
            model = null
            lease?.close()
            lease = null
        }
    }
}
