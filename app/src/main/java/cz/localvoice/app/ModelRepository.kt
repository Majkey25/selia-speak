package cz.localvoice.app

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

internal class InsufficientModelStorage(val missingBytes: Long) : IOException("Not enough space to install the model")

class ModelRepository internal constructor(
    private val root: File,
    private val catalog: List<ModelSpec>,
    private val configuration: () -> SpeakConfig,
    private val fileVersion: (File) -> FileVersion? = ::readFileVersion,
    private val semanticCacheRoot: () -> File? = { null },
    private val usableSpace: (File) -> Long = File::getUsableSpace,
    private val storageBlockSize: (File) -> Long = { StatFs(it.absolutePath).blockSizeLong },
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    constructor(context: Context) : this(
        File(context.filesDir, "models/catalog-v1"), ModelCatalog.models,
        { SpeakSettings.load(context) },
        semanticCacheRoot = { context.cacheDir?.resolve("semantic-models") },
    )

    init {
        require(catalog.size in 1..200 && catalog.map { it.id }.distinct().size == catalog.size) {
            "Invalid model catalog"
        }
    }

    fun directory(spec: ModelSpec): File {
        require(catalog.any { it == spec }) { "Model is not in the verified catalog" }
        return File(root, spec.id)
    }

    fun file(spec: ModelSpec, name: String): File {
        require(spec.files.any { it.name == name }) { "Unknown model file" }
        return File(directory(spec), name)
    }

    internal fun semanticCacheDirectory(spec: ModelSpec): File? =
        if (spec.role == ModelRole.SEMANTIC) semanticCacheRoot()?.resolve(spec.id) else null

    fun isInstalled(spec: ModelSpec): Boolean = synchronized(mutationLock) {
        when (operations[key(spec)]) {
            Operation.DOWNLOAD, Operation.DELETE -> false
            Operation.VERIFY, null -> stored(spec)
        }
    }

    fun partialDownloadBytes(spec: ModelSpec): Long = synchronized(mutationLock) {
        if (key(spec) in operations || stored(spec)) return@synchronized 0L
        // Report a size estimate. Installation checks the hashes before reusing saved files.
        spec.files.sumOf { model ->
            val destination = file(spec, model.name)
            if (destination.isFile && destination.length() == model.size) model.size
            else partialSize(destination, model)
        }
    }

    suspend fun verify(spec: ModelSpec): Boolean = withContext(Dispatchers.IO) {
        beginOperation(spec, Operation.VERIFY)
        try {
            verifyStored(spec)
        } finally {
            endOperation(spec)
        }
    }

    internal suspend fun acquireVerified(
        spec: ModelSpec,
        invalidateOnMismatch: Boolean = true,
        reuseRecent: Boolean = true,
    ): AutoCloseable? {
        // Verify under a read lease so other readers can use the same installed files.
        val reader = acquireReadLease(spec, requireInstalled = false)
        var verified = false
        try {
            verified = withContext(Dispatchers.IO) { verifyStored(spec, invalidateOnMismatch, reuseRecent) }
            return reader.takeIf { verified }
        } finally {
            if (!verified) reader.close()
        }
    }

    // The engine holds a lease until all native users of these paths have been released.
    fun acquire(spec: ModelSpec): AutoCloseable = acquireReadLease(spec, requireInstalled = true)

    private fun acquireReadLease(spec: ModelSpec, requireInstalled: Boolean): AutoCloseable =
        synchronized(mutationLock) {
            val key = key(spec)
            check(key !in operations) { "This model is already being changed" }
            check(!requireInstalled || stored(spec)) { "Install the model before using it" }
            lease(key)
        }

    private fun lease(key: String): AutoCloseable {
        users[key] = users.getOrDefault(key, 0) + 1
        val closed = AtomicBoolean(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) synchronized(mutationLock) {
                val remaining = users.getValue(key) - 1
                if (remaining == 0) users.remove(key) else users[key] = remaining
            }
        }
    }

    suspend fun download(spec: ModelSpec, onProgress: (Long, Long) -> Unit) = withContext(Dispatchers.IO) {
        beginOperation(spec, Operation.DOWNLOAD)
        try {
            val directory = directory(spec)
            check(directory.isDirectory || directory.mkdirs()) { "Could not create model storage" }
            if (verifyStored(spec)) {
                spec.files.forEach { Files.deleteIfExists(partialFile(file(spec, it.name)).toPath()) }
                onProgress(spec.totalBytes, spec.totalBytes)
                return@withContext
            }
            // Count all reusable files and partials before the first network request.
            val saved = spec.files.associateWith { prepareModelFile(spec, it) }
            val total = spec.totalBytes
            var complete = saved.values.sum()
            if (complete > 0) onProgress(complete, total)
            val marker = File(directory, "ready.part")
            val contents = stamp(spec)
            val block = storageBlockSize(directory)
            fun allocated(bytes: Long) = (bytes + block - 1) / block * block
            // Partial files already own their last block. The ASCII marker needs space too.
            var required = (allocated(contents.length.toLong()) - allocated(marker.length())).coerceAtLeast(0L) +
                saved.entries.sumOf { (model, existing) -> allocated(model.size) - allocated(existing) }
            fun checkStorage() {
                val missing = required - usableSpace(directory)
                if (missing > 0) throw InsufficientModelStorage(missing)
            }
            var lastProgress = System.nanoTime() - PROGRESS_INTERVAL_NANOS
            for ((model, existing) in saved) {
                if (existing == model.size) continue
                coroutineContext.ensureActive()
                checkStorage()
                downloadFile(model, file(spec, model.name), existing) { current ->
                    val now = System.nanoTime()
                    if (now - lastProgress >= PROGRESS_INTERVAL_NANOS) {
                        onProgress(complete + current - existing, total)
                        lastProgress = now
                    }
                }
                complete += model.size - existing
                required -= allocated(model.size) - allocated(existing)
                onProgress(complete, total)
            }
            coroutineContext.ensureActive()
            checkStorage()
            marker.writeText(contents, Charsets.US_ASCII)
            check(marker.renameTo(File(directory, "ready"))) { "Could not finish model installation" }
        } finally {
            endOperation(spec)
        }
    }

    suspend fun delete(spec: ModelSpec): Unit = withContext(Dispatchers.IO) {
        beginOperation(spec, Operation.DELETE)
        try {
            val directory = directory(spec)
            if (directory.exists()) {
                check(directory.deleteRecursively()) { "Could not remove the model. Try again." }
            }
            // Disposable cache files must not prevent removal of the installed model.
            semanticCacheDirectory(spec)?.deleteRecursively()
        } finally {
            endOperation(spec)
        }
    }

    private fun beginOperation(spec: ModelSpec, operation: Operation) = synchronized(mutationLock) {
        val key = key(spec)
        check(key !in operations) { "This model is already being changed" }
        check(users.getOrDefault(key, 0) == 0) { "Stop dictation before changing this model" }
        if (operation == Operation.DELETE) check(!configuration().references(spec.id)) {
            "Deselect this model and remove its language routes before deleting it"
        }
        recentVerifications.remove(key)
        operations[key] = operation
    }

    private fun endOperation(spec: ModelSpec) {
        synchronized(mutationLock) {
            val operation = operations.remove(key(spec))
            if (operation == Operation.DOWNLOAD || operation == Operation.DELETE) {
                libraryRevision.value += 1
            }
        }
    }

    private fun key(spec: ModelSpec): String = directory(spec).absolutePath

    internal fun forgetRecentVerificationForTest(spec: ModelSpec) {
        check(BuildConfig.DEBUG)
        synchronized(mutationLock) { recentVerifications.remove(key(spec)) }
    }

    private fun stored(spec: ModelSpec): Boolean {
        val marker = File(directory(spec), "ready")
        val expected = stamp(spec)
        return marker.isFile && marker.length() == expected.length.toLong() &&
            marker.readText(Charsets.US_ASCII) == expected &&
            spec.files.all { file(spec, it.name).isFile && file(spec, it.name).length() == it.size }
    }

    private suspend fun verifyStored(
        spec: ModelSpec,
        invalidateOnMismatch: Boolean = true,
        reuseRecent: Boolean = false,
    ): Boolean {
        val path = key(spec)
        val stamp = stamp(spec)
        val (installed, before) = synchronized(mutationLock) {
            val installed = stored(spec)
            val versions = if (installed && reuseRecent) fileVersions(spec) else null
            val recent = recentVerifications[path]
            if (versions != null && recent?.stamp == stamp && recent.files == versions &&
                SystemClock.elapsedRealtimeNanos() - recent.verifiedAt < VERIFICATION_LIFETIME_NANOS) {
                if (BuildConfig.DEBUG) observeVerificationForTest?.invoke(spec, true)
                return true
            }
            installed to versions
        }
        if (BuildConfig.DEBUG && installed) observeVerificationForTest?.invoke(spec, false)
        val valid = installed && spec.files.all { matches(file(spec, it.name), it) }
        synchronized(mutationLock) {
            if (!valid) {
                recentVerifications.remove(path)
                if (invalidateOnMismatch && File(directory(spec), "ready").delete()) {
                    // A download announces its final state after releasing the mutation guard.
                    if (operations[path] != Operation.DOWNLOAD) libraryRevision.value += 1
                }
            } else if (before != null && before == fileVersions(spec) && stored(spec)) {
                recentVerifications[path] = RecentVerification(stamp, before, SystemClock.elapsedRealtimeNanos())
                if (recentVerifications.size > MAX_RECENT_VERIFICATIONS) {
                    recentVerifications.remove(recentVerifications.keys.first())
                }
            }
        }
        return valid
    }

    private fun fileVersions(spec: ModelSpec): List<FileVersion>? {
        // Some file systems can assign the same timestamp to multiple changes in one clock tick.
        val nowSeconds = System.currentTimeMillis() / 1_000L
        return spec.files.map { entry ->
            fileVersion(file(spec, entry.name))?.takeIf { it.changedSeconds < nowSeconds } ?: return null
        }
    }

    private fun partialFile(destination: File): File = File(destination.parentFile, "${destination.name}.part")

    private fun partialSize(destination: File, model: ModelFile): Long {
        val partial = partialFile(destination)
        return if (partial.isFile) partial.length().takeIf { it <= model.size } ?: 0L else 0L
    }

    private suspend fun prepareModelFile(spec: ModelSpec, model: ModelFile): Long {
        coroutineContext.ensureActive()
        val destination = file(spec, model.name)
        val partial = partialFile(destination)
        if (matches(destination, model)) {
            Files.deleteIfExists(partial.toPath())
            return model.size
        }
        Files.deleteIfExists(destination.toPath())
        if (matches(partial, model)) {
            check(partial.renameTo(destination)) { "Could not finish model download" }
            return model.size
        }
        if (partial.length() >= model.size) discardInvalidPartial(partial)
        if (reuseVerifiedFile(spec, model, destination)) return model.size
        return partial.length()
    }

    private suspend fun reuseVerifiedFile(spec: ModelSpec, model: ModelFile, destination: File): Boolean {
        for (source in catalog) {
            if (source == spec) continue
            val asset = source.files.firstOrNull { it.sha256 == model.sha256 && it.size == model.size } ?: continue
            if (!isInstalled(source)) continue
            val lease = runCatching { acquire(source) }.getOrNull() ?: continue
            lease.use {
                val existing = file(source, asset.name)
                if (!matches(existing, asset)) return@use
                val linked = try {
                    Files.createLink(destination.toPath(), existing.toPath())
                    true
                } catch (_: UnsupportedOperationException) {
                    false
                } catch (_: IOException) {
                    false
                }
                if (!linked) {
                    if (usableSpace(checkNotNull(destination.parentFile)) < model.size) return@use
                    existing.copyTo(destination)
                }
                if (matches(destination, model)) {
                    Files.deleteIfExists(partialFile(destination).toPath())
                    return true
                }
                check(destination.delete()) { "Could not discard an invalid shared model file" }
            }
        }
        return false
    }

    private suspend fun downloadFile(model: ModelFile, destination: File, existing: Long, onProgress: (Long) -> Unit) =
        supervisorScope {
            val connection = AtomicReference<HttpURLConnection?>()
            val worker = async {
                val partial = partialFile(destination)
                val request = openConnection(URL(model.url)).apply {
                    connectTimeout = 30_000
                    readTimeout = 30_000
                    setRequestProperty("User-Agent", "SeliaSpeak/0.1")
                    if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
                }
                connection.set(request)
                try {
                    ensureActive()
                    receiveFile(request, partial, existing, model, onProgress)
                } catch (error: InvalidModelBody) {
                    discardInvalidPartial(partial)
                    throw error
                } finally {
                    connection.getAndSet(null)?.disconnect()
                }
                ensureActive()
                check(partial.renameTo(destination)) { "Could not finish model download" }
            }
            try {
                worker.await()
            } catch (cancelled: CancellationException) {
                // Disconnect on IO and keep the mutation guard until the blocking reader exits.
                withContext(NonCancellable) { connection.getAndSet(null)?.disconnect() }
                throw cancelled
            }
        }

    private suspend fun receiveFile(
        request: HttpURLConnection,
        partial: File,
        existing: Long,
        model: ModelFile,
        onProgress: (Long) -> Unit,
    ) {
        val status = request.responseCode
        check(status == HttpURLConnection.HTTP_OK || status == HttpURLConnection.HTTP_PARTIAL) {
            "Model download failed: HTTP $status"
        }
        val append = existing > 0 && status == HttpURLConnection.HTTP_PARTIAL
        val offset = if (append) existing else 0L
        if (status == HttpURLConnection.HTTP_PARTIAL) require(
            request.getHeaderField("Content-Range") == "bytes $offset-${model.size - 1}/${model.size}",
        ) { "Invalid model download range" }
        val contentLength = request.contentLengthLong
        require(contentLength == -1L || contentLength == model.size - offset) { "Unexpected model download size" }
        var written = offset
        request.inputStream.use { input ->
            // A server can ignore Range. Rewrite from zero without truncating saved bytes
            // in case this transfer stops earlier. Only a complete, verified file can be installed.
            val stream = if (existing > 0 && !append) {
                Files.newOutputStream(partial.toPath(), StandardOpenOption.WRITE)
            } else FileOutputStream(partial, append)
            stream.buffered().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read.toLong() > model.size - written) {
                        throw InvalidModelBody("Model download exceeds verified size")
                    }
                    output.write(buffer, 0, read)
                    written += read
                    onProgress(maxOf(existing, written))
                }
            }
        }
        if (written < model.size) throw EOFException("Model download ended before all bytes arrived")
        coroutineContext.ensureActive()
        if (!matches(partial, model)) throw InvalidModelBody("Model integrity check failed")
    }

    private fun discardInvalidPartial(partial: File) {
        check(partial.delete()) { "Could not discard an invalid partial download" }
    }

    private suspend fun matches(file: File, model: ModelFile): Boolean =
        file.isFile && file.length() == model.size && sha256(file, model.size) == model.sha256

    private suspend fun sha256(file: File, expectedSize: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(minOf(expectedSize, HASH_READ_BYTES.toLong()).toInt())
        file.inputStream().use { input ->
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun stamp(spec: ModelSpec): String = spec.files.joinToString("\n", prefix = "${spec.id}\n") {
        "${it.name}:${it.size}:${it.sha256}"
    }

    private class InvalidModelBody(message: String) : IllegalArgumentException(message)

    private enum class Operation { VERIFY, DOWNLOAD, DELETE }

    internal data class FileVersion(
        val device: Long, val inode: Long, val size: Long,
        val modifiedSeconds: Long, val modifiedNanos: Long,
        val changedSeconds: Long, val changedNanos: Long,
    )

    private data class RecentVerification(val stamp: String, val files: List<FileVersion>, val verifiedAt: Long)

    companion object {
        private const val HASH_READ_BYTES = 128 * 1024
        private const val VERIFICATION_LIFETIME_NANOS = 60_000_000_000L
        private const val MAX_RECENT_VERIFICATIONS = 8
        private const val PROGRESS_INTERVAL_NANOS = 100_000_000L
        internal val mutationLock = Any()
        private val operations = mutableMapOf<String, Operation>()
        private val libraryRevision = MutableStateFlow(0L)
        internal val libraryChanges = libraryRevision.asStateFlow()
        private val users = mutableMapOf<String, Int>()
        private val recentVerifications = linkedMapOf<String, RecentVerification>()
        @Volatile internal var observeVerificationForTest: ((ModelSpec, Boolean) -> Unit)? = null

        private fun readFileVersion(file: File): FileVersion? = try {
            val stat = Os.lstat(file.path)
            if (OsConstants.S_ISREG(stat.st_mode)) {
                FileVersion(
                    stat.st_dev, stat.st_ino, stat.st_size,
                    stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec, stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec,
                )
            } else null
        } catch (_: ErrnoException) {
            null
        }
    }
}
