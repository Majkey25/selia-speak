package cz.localvoice.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull

/** Submissions and publications stay on the service dispatcher. */
internal class LiveTextCleanup(private val revisionWindowMs: Long = 320L) {
    data class Preview(val corrected: String, val transcript: String)

    // Equality compares text; identity (===) marks the newest offer.
    private data class Request(val transcript: String, val language: String) {
        fun extends(earlier: Request): Boolean = language == earlier.language &&
            transcript.length > earlier.transcript.length && transcript.startsWith(earlier.transcript) &&
            transcript[earlier.transcript.length].isWhitespace()
    }

    private data class Edit(val input: Request, val text: String) {
        fun preview(request: Request): String? {
            if (request == input) return text
            if (!request.extends(input)) return null
            val suffix = request.transcript.substring(input.transcript.length)
            return (if (text.isBlank()) suffix.trimStart() else text.trimEnd() + suffix)
                .takeIf { it.length <= LocalRecognizer.MAX_TRANSCRIPT_CHARS }
        }
    }
    private data class Inference(val request: Request, val job: Job)
    private class Superseded : CancellationException("Cleanup superseded")

    private val pending = Channel<Request>(Channel.CONFLATED)
    private val previewEnded = CompletableDeferred<Unit>()
    @Volatile private var latest: Request? = null
    @Volatile private var previewsStopped = false
    @Volatile private var closed = false
    private var completed: Edit? = null
    private var shortenedPreview: Pair<Request, ShortenedDictation>? = null
    private var inference: Inference? = null
    private var finalText: CompletableDeferred<String>? = null
    var worker: Deferred<String>? = null

    fun offer(transcript: String, language: String) = submit(transcript, language, final = false)

    fun discardPreview() {
        latest = null
        inference?.job?.cancel(Superseded())
    }

    fun finish(transcript: String, language: String) = submit(transcript, language, final = true)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun finishOrStart(
        transcript: String, language: String, start: (publishFinal: (String) -> Unit) -> Deferred<String>,
    ): Deferred<String> {
        val result = CompletableDeferred<String>()
        finalText = result
        val active = worker
        val editing = active ?: start { result.complete(it) }.also { worker = it }
        // A worker can hand off text while retaining ownership of native teardown.
        editing.invokeOnCompletion { error ->
            if (error == null) result.complete(editing.getCompleted())
            else result.completeExceptionally(error)
        }
        if (active != null) finish(transcript, language)
        return result
    }

    fun previewText(transcript: String, language: String): String? =
        completed?.preview(Request(transcript, language))

    fun currentPreview(): Preview? {
        if (previewsStopped || closed) return null
        val request = latest ?: return null
        val corrected = completed?.preview(request) ?: return null
        return Preview(corrected, request.transcript)
    }

    /** Skip provisional work while ASR finishes. A matching final can still reuse the newest edit. */
    fun stopPreviews(): Boolean {
        previewsStopped = true
        previewEnded.complete(Unit)
        val active = inference ?: return false
        if (active.request == latest) return false
        active.job.cancel(Superseded())
        return true
    }

    private fun submit(transcript: String, language: String, final: Boolean) {
        require(transcript.isNotBlank() && transcript.length <= LocalRecognizer.MAX_TRANSCRIPT_CHARS)
        check(!closed) { "Local cleanup is closed" }
        val request = Request(transcript, language)
        // Main.immediate can resume a waiting worker inside trySend.
        latest = request
        closed = final
        val active = inference
        if (active != null && active.request != request && !canExtend(active.request, request)) {
            active.job.cancel(Superseded())
        }
        check(pending.trySend(request).isSuccess) { "Local cleanup is closed" }
        if (final) {
            pending.close()
            previewEnded.complete(Unit)
        }
    }

    fun cancel() {
        closed = true
        latest = null
        completed = null
        shortenedPreview = null
        finalText?.cancel()
        pending.cancel()
        previewEnded.complete(Unit)
    }

    suspend fun retireWorker() {
        val active = worker ?: return
        cancel()
        // Cancel and restart may still need to join this worker during native teardown.
        active.cancelAndJoin()
        worker = null
    }

    private fun isCurrent(request: Request): Boolean = request === latest && (!previewsStopped || closed)

    private fun canExtend(request: Request, latest: Request): Boolean =
        !closed && !previewsStopped && latest.extends(request)

    suspend fun run(
        edit: suspend (String, String, () -> Unit) -> String,
        publish: suspend (String) -> Unit,
        prepare: (suspend () -> Unit)? = null,
    ): String {
        var result: String? = null
        var prepareEngine = prepare
        for (request in pending) {
            currentCoroutineContext().ensureActive()
            if (!isCurrent(request)) continue
            val review = shortenedPreview
            if (review != null && review.first == request) {
                if (closed) throw review.second
                continue
            }
            val cleaned = completed?.takeIf { it.input == request } ?: try {
                prepareEngine?.let {
                    it()
                    prepareEngine = null
                    // A cold model can finish loading after several newer hypotheses arrive.
                    if (request != latest || previewsStopped && !closed) continue
                }
                val text = coroutineScope {
                    inference = Inference(request, coroutineContext.job)
                    try {
                        edit(request.transcript, request.language) {
                            val current = latest
                            // A live edit can keep an exact prefix while newer words arrive.
                            if (current != request && (current == null || !canExtend(request, current))) {
                                throw Superseded()
                            }
                        }
                    } finally {
                        inference = null
                    }
                }
                Edit(request, text)
            } catch (shortened: ShortenedDictation) {
                currentCoroutineContext().ensureActive()
                if (closed && request === latest) throw shortened
                // Retain the proposal without replacing the last safe preview.
                if (request == latest) shortenedPreview = request to shortened
                continue
            } catch (_: Superseded) {
                currentCoroutineContext().ensureActive()
                // Rapid revisions can arrive while a cancelled edit is draining. Let them
                // replace the queued preview without holding up final cleanup.
                if (!previewEnded.isCompleted) withTimeoutOrNull(revisionWindowMs) { previewEnded.await() }
                continue
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (closed && request === latest) throw error
                continue
            }
            currentCoroutineContext().ensureActive()
            val current = latest ?: continue
            val extends = canExtend(request, current)
            if (current != request && !extends) continue
            completed = cleaned
            if (isCurrent(request)) {
                result = cleaned.text
                publish(cleaned.text)
            } else if (extends) {
                cleaned.preview(current)?.let { publish(it) }
            }
        }
        return checkNotNull(result) { "Local cleanup returned no draft" }.also { finalText?.complete(it) }
    }
}
