package cz.localvoice.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Installs voice packs in `root/<pack id>`. A pack counts as installed only when its `ready`
 * marker names every file with its size and SHA-256 and each file has that size.
 * Downloads resume from `<file>.part`. Installing, removing and open voices exclude each other.
 */
internal class LocalVoiceStore(
    private val root: File,
    private val specs: List<LocalVoiceSpec> = LocalVoicesCatalog.specs,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val usableSpace: (File) -> Long = File::getUsableSpace,
) {
    fun directory(pack: LocalVoicePack): File = File(root, spec(pack).pack.id)

    fun installed(pack: LocalVoicePack): Boolean {
        val spec = spec(pack)
        return synchronized(lock) { key(spec) !in operations && stored(spec) }
    }

    suspend fun install(pack: LocalVoicePack, progress: (Long, Long) -> Unit): Unit = withContext(Dispatchers.IO) {
        val spec = spec(pack)
        begin(spec)
        try {
            install(spec, progress)
        } finally {
            end(spec)
        }
    }

    suspend fun remove(pack: LocalVoicePack): Unit = withContext(Dispatchers.IO) {
        val spec = spec(pack)
        begin(spec)
        try {
            val directory = directory(spec)
            // Drop the marker first so a partial removal never looks installed.
            Files.deleteIfExists(File(directory, READY).toPath())
            if (directory.exists()) check(directory.deleteRecursively()) { "Could not remove the voice. Try again." }
        } finally {
            end(spec)
        }
    }

    /**
     * Returns a lease that keeps the pack from changing until it is closed. Hashes every file the
     * first time, and again whenever a file's size or modification time changes, because the native
     * loader exits the process on some malformed files.
     */
    fun acquireVerified(pack: LocalVoicePack, checkActive: () -> Unit = {}): AutoCloseable {
        checkActive()
        val spec = spec(pack)
        val key = key(spec)
        val (versions, known) = synchronized(lock) {
            check(key !in operations) { "This voice is being installed or removed" }
            check(stored(spec)) { "Install this voice before using it" }
            users[key] = users.getOrDefault(key, 0) + 1
            versions(spec) to verified[key]
        }
        val lease = lease(key)
        try {
            if (known != versions) {
                val thread = Thread.currentThread()
                val valid = spec.files.all { file ->
                    matches(target(spec, file), file) {
                        checkActive()
                        if (thread.isInterrupted) throw java.util.concurrent.CancellationException("Voice check was interrupted")
                    }
                }
                synchronized(lock) {
                    if (!valid) {
                        verified.remove(key)
                        Files.deleteIfExists(File(directory(spec), READY).toPath())
                        error("The voice files are damaged. Install the voice again.")
                    }
                    if (versions == versions(spec)) verified[key] = versions
                }
            }
            return lease
        } catch (error: Throwable) {
            lease.close()
            throw error
        }
    }

    private suspend fun install(spec: LocalVoiceSpec, progress: (Long, Long) -> Unit) {
        val job = coroutineContext[Job]
        val active = { job?.ensureActive(); Unit }
        val directory = directory(spec)
        check(directory.isDirectory || directory.mkdirs()) { "Could not create voice storage" }
        val total = spec.pack.bytes
        if (stored(spec) && spec.files.all { matches(target(spec, it), it, active) }) {
            spec.files.forEach { Files.deleteIfExists(partial(target(spec, it)).toPath()) }
            progress(total, total)
            return
        }
        Files.deleteIfExists(File(directory, READY).toPath())
        val saved = spec.files.associateWith { prepare(spec, it, active) }
        var complete = saved.values.sum()
        progress(complete, total)
        val pending = spec.files.filter { saved.getValue(it) < it.size }
        val required = pending.sumOf { it.size - saved.getValue(it) + FILE_SLACK_BYTES } + FILE_SLACK_BYTES
        val missing = required - usableSpace(directory)
        if (missing > 0) throw InsufficientModelStorage(missing)
        // Kokoro includes hundreds of pronunciation files. Bound parallel requests and join
        // every writer before publishing the pack or releasing its lock on cancellation.
        val queue = ArrayDeque(pending)
        var lastReport = System.nanoTime()
        fun report(delta: Long) = synchronized(queue) {
            complete += delta
            val now = System.nanoTime()
            if (now - lastReport >= PROGRESS_INTERVAL_NANOS && complete < total) {
                lastReport = now
                progress(complete, total)
            }
        }
        coroutineScope {
            repeat(if (pending.size < MAX_CONNECTIONS) 1 else MAX_CONNECTIONS) {
                launch {
                    while (true) {
                        ensureActive()
                        val file = synchronized(queue) { queue.removeFirstOrNull() } ?: break
                        var counted = saved.getValue(file)
                        download(file, target(spec, file), counted) { received ->
                            // A server ignoring Range sends the already counted prefix again.
                            if (received > counted) {
                                report(received - counted)
                                counted = received
                            }
                        }
                    }
                }
            }
        }
        job?.ensureActive()
        val marker = File(directory, "$READY.part")
        marker.writeText(stamp(spec), Charsets.UTF_8)
        check(marker.renameTo(File(directory, READY))) { "Could not finish installing the voice" }
        progress(total, total)
    }

    /** Returns the verified bytes already on disk for [file]. */
    private fun prepare(spec: LocalVoiceSpec, file: LocalVoiceFile, active: () -> Unit): Long {
        active()
        val target = target(spec, file)
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Could not create voice storage" }
        val partial = partial(target)
        if (matches(target, file, active)) {
            Files.deleteIfExists(partial.toPath())
            return file.size
        }
        Files.deleteIfExists(target.toPath())
        if (partial.length() >= file.size) {
            if (partial.length() == file.size && matches(partial, file, active)) {
                check(partial.renameTo(target)) { "Could not finish the voice download" }
                return file.size
            }
            Files.deleteIfExists(partial.toPath())
        }
        return if (partial.isFile) partial.length() else 0L
    }

    private suspend fun download(file: LocalVoiceFile, target: File, existing: Long, onProgress: (Long) -> Unit) {
        val partial = partial(target)
        downloadComponent(file.url, existing, openConnection) { request, status, requested ->
            val job = coroutineContext[Job]
            try {
                if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL) {
                    throw IOException("Voice download failed: HTTP $status")
                }
                val offset = if (status == HttpURLConnection.HTTP_PARTIAL) requested else 0L
                if (status == HttpURLConnection.HTTP_PARTIAL &&
                    request.getHeaderField("Content-Range") != "bytes $offset-${file.size - 1}/${file.size}"
                ) throw InvalidVoiceBody("Invalid voice download range")
                receive(request, partial, existing, offset, file, onProgress) { job?.ensureActive() }
            } catch (error: InvalidVoiceBody) {
                Files.deleteIfExists(partial.toPath())
                throw error
            }
        }
        coroutineContext.ensureActive()
        check(partial.renameTo(target)) { "Could not finish the voice download" }
    }

    private fun receive(
        request: HttpURLConnection,
        partial: File,
        existing: Long,
        offset: Long,
        file: LocalVoiceFile,
        onProgress: (Long) -> Unit,
        active: () -> Unit,
    ) {
        val length = request.contentLengthLong
        if (length != -1L && length != file.size - offset) throw InvalidVoiceBody("Unexpected voice download size")
        var written = offset
        request.inputStream.use { input ->
            partial.componentOutput(existing, offset).buffered().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    active()
                    val read = input.read(buffer)
                    if (read < 0) {
                        break
                    }
                    if (read > file.size - written) throw InvalidVoiceBody("Voice download exceeds its verified size")
                    output.write(buffer, 0, read)
                    written += read
                    onProgress(written)
                }
            }
        }
        if (written < file.size) throw EOFException("Voice download ended early")
        if (!matches(partial, file, active)) throw InvalidVoiceBody("Voice file failed its integrity check")
    }

    private fun begin(spec: LocalVoiceSpec) = synchronized(lock) {
        val key = key(spec)
        check(key !in operations) { "This voice is already being installed or removed" }
        check(users.getOrDefault(key, 0) == 0) { "Close this voice before changing it" }
        verified.remove(key)
        operations += key
    }

    private fun end(spec: LocalVoiceSpec) {
        synchronized(lock) { operations -= key(spec) }
    }

    private fun lease(key: String): AutoCloseable {
        val closed = AtomicBoolean(false)
        return AutoCloseable {
            if (closed.compareAndSet(false, true)) synchronized(lock) {
                val remaining = users.getValue(key) - 1
                if (remaining == 0) users.remove(key) else users[key] = remaining
            }
        }
    }

    private fun spec(pack: LocalVoicePack): LocalVoiceSpec =
        requireNotNull(specs.firstOrNull { it.pack == pack }) { "Voice is not in the verified catalog" }

    private fun directory(spec: LocalVoiceSpec): File = File(root, spec.pack.id)

    private fun key(spec: LocalVoiceSpec): String = directory(spec).absolutePath

    internal fun target(spec: LocalVoiceSpec, file: LocalVoiceFile): File {
        require(isSafePath(file.path)) { "Unsafe voice file path" }
        val directory = directory(spec)
        val target = File(directory, file.path)
        require(target.canonicalPath.startsWith(directory.canonicalPath + File.separator)) { "Unsafe voice file path" }
        return target
    }

    private fun partial(target: File) = File(target.parentFile, "${target.name}.part")

    private fun stored(spec: LocalVoiceSpec): Boolean {
        val marker = File(directory(spec), READY)
        val expected = stamp(spec)
        return marker.isFile && marker.length() == expected.toByteArray(Charsets.UTF_8).size.toLong() &&
            marker.readText(Charsets.UTF_8) == expected &&
            spec.files.all { target(spec, it).let { file -> file.isFile && file.length() == it.size } }
    }

    private fun versions(spec: LocalVoiceSpec): List<Long> =
        listOf(spec.files.size.toLong()) + spec.files.flatMap { target(spec, it).let { file -> listOf(file.length(), file.lastModified()) } }

    private fun stamp(spec: LocalVoiceSpec): String =
        spec.files.joinToString("\n", prefix = "${spec.pack.id}\n") { "${it.path}:${it.size}:${it.sha256}" }

    private fun matches(file: File, expected: LocalVoiceFile, active: () -> Unit): Boolean =
        file.isFile && file.length() == expected.size && sha256(file, active) == expected.sha256

    private fun sha256(file: File, active: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(HASH_READ_BYTES)
        file.inputStream().use { input ->
            while (true) {
                active()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class InvalidVoiceBody(message: String) : IOException(message)

    companion object {
        const val DIRECTORY = "voices"
        private const val READY = "ready"
        private const val MAX_CONNECTIONS = 4
        private const val HASH_READ_BYTES = 128 * 1024
        private const val FILE_SLACK_BYTES = 4_096L
        private const val PROGRESS_INTERVAL_NANOS = 100_000_000L
        private val lock = Any()
        private val operations = mutableSetOf<String>()
        private val users = mutableMapOf<String, Int>()
        private val verified = mutableMapOf<String, List<Long>>()

        /** A relative path inside a pack that cannot leave it or collide with store bookkeeping. */
        fun isSafePath(path: String): Boolean {
            if (path.isEmpty() || path.length > 255 || path.startsWith('/')) return false
            if (path.any { it == '\\' || it == ':' || it == '\u0000' || it.isISOControl() }) return false
            val segments = path.split('/')
            if (segments.any { it.isEmpty() || it == "." || it == ".." || it.endsWith(".part") }) return false
            return path != READY
        }
    }
}
