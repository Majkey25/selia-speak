package cz.localvoice.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicReference

private const val HTTP_RANGE_NOT_SATISFIABLE = 416

/** Both stores hold a component lock on IO until this worker has disconnected and stopped writing. */
internal suspend fun downloadComponent(
    url: String,
    existing: Long,
    openConnection: (URL) -> HttpURLConnection,
    receive: suspend (request: HttpURLConnection, status: Int, requestedOffset: Long) -> Unit,
) = supervisorScope {
    val active = AtomicReference<HttpURLConnection?>()
    val worker = async {
        var offset = existing
        while (true) {
            ensureActive()
            val request = openConnection(URL(url))
            active.set(request)
            try {
                ensureActive()
                request.connectTimeout = 30_000
                request.readTimeout = 30_000
                request.instanceFollowRedirects = true
                request.setRequestProperty("User-Agent", "SeliaSpeak/0.1")
                if (offset > 0) request.setRequestProperty("Range", "bytes=$offset-")
                val status = request.responseCode
                ensureActive()
                // Retry a rejected range once. A second 416 reaches the store as a normal failure.
                if (offset > 0 && status == HTTP_RANGE_NOT_SATISFIABLE) {
                    offset = 0
                    continue
                }
                receive(request, status, offset)
                break
            } finally {
                active.getAndSet(null)?.disconnect()
            }
        }
    }
    try {
        worker.await()
    } catch (cancelled: CancellationException) {
        withContext(NonCancellable) { active.getAndSet(null)?.disconnect() }
        throw cancelled
    }
}

/** A shorter interrupted full response must not truncate the saved prefix. Both stores hash before publish. */
internal fun File.componentOutput(existing: Long, offset: Long): OutputStream =
    if (existing > 0 && offset == 0L) Files.newOutputStream(toPath(), StandardOpenOption.WRITE)
    else FileOutputStream(this, offset > 0)
