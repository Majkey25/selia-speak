package cz.localvoice.app

import androidx.annotation.Keep
import java.io.File

// The caller owns the file lease and serializes access on a worker thread.
@Keep
internal class VoxLinguaDetector(
    private val model: File,
    labels: File,
    languages: Set<String>,
    private val threads: Int,
) : AutoCloseable {
    private val labels = labels.readLines(Charsets.US_ASCII).map { if (it == "iw") "he" else it }.also {
        check(it.size == 107 && it.toSet() == languages) { "Invalid VoxLingua labels" }
    }
    private var handle = 0L

    fun prepare() {
        if (handle == 0L) {
            System.loadLibrary("selia_vox_lid")
            handle = openNative(model.path, threads)
            if (BuildConfig.DEBUG) observeLifecycleForTest?.invoke(true)
        }
    }

    fun detect(samples: FloatArray, onWinningScore: ((Float) -> Unit)? = null): String? {
        if (samples.size < AudioCapture.SAMPLE_RATE) return null
        prepare()
        val observer = if (BuildConfig.DEBUG) observeScoresForTest else null
        val scores = if (observer != null || onWinningScore != null) FloatArray(labels.size) else null
        val best = detectNative(handle, samples, scores)
        if (observer != null && scores != null) observer(labels, scores, samples.size)
        if (onWinningScore != null && scores != null) onWinningScore(scores[best])
        return labels[best]
    }

    override fun close() {
        if (handle != 0L) {
            closeNative(handle)
            handle = 0
            if (BuildConfig.DEBUG) observeLifecycleForTest?.invoke(false)
        }
    }

    private external fun openNative(path: String, threads: Int): Long
    private external fun detectNative(handle: Long, samples: FloatArray, diagnosticScores: FloatArray?): Int
    private external fun closeNative(handle: Long)

    companion object {
        @Volatile internal var observeLifecycleForTest: ((Boolean) -> Unit)? = null
        @Volatile internal var observeScoresForTest: ((List<String>, FloatArray, Int) -> Unit)? = null
    }
}
