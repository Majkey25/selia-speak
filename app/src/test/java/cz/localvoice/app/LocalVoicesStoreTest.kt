package cz.localvoice.app

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test

class LocalVoicesStoreTest {
    private val root: File = Files.createTempDirectory("voices").toFile()
    private val first = "first file".toByteArray()
    private val second = ByteArray(10_000) { (it % 251).toByte() }
    private val spec = LocalVoiceSpec(
        pack = LocalVoicePack(
            id = "test-voice", name = "Test", languages = listOf("en"), bytes = (first.size + second.size).toLong(),
            license = "Test", licenseUrl = "https://voices.test/LICENSE", source = "https://voices.test",
            speakers = listOf("one"),
        ),
        engine = LocalVoiceEngineKind.SUPERTONIC,
        files = listOf(
            LocalVoiceFile("first.bin", "https://voices.test/first.bin", first.size.toLong(), sha256(first)),
            LocalVoiceFile("data/voices/!v/Mr serious", "https://voices.test/second.bin", second.size.toLong(), sha256(second)),
        ),
        engineLanguages = mapOf("en" to "en"),
    )
    private val pack = spec.pack
    private val server = FakeServer(mapOf("/first.bin" to first, "/second.bin" to second))

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun store(space: Long = Long.MAX_VALUE) = LocalVoiceStore(root, listOf(spec), server::open) { space }

    @Test
    fun installVerifiesEveryFileAndReportsProgressToTheTotal() = runBlocking<Unit> {
        val store = store()
        assertFalse(store.installed(pack))
        val reports = mutableListOf<Pair<Long, Long>>()
        store.install(pack) { complete, total -> reports += complete to total }
        assertTrue(store.installed(pack))
        assertTrue(reports.all { it.second == pack.bytes })
        assertEquals(pack.bytes to pack.bytes, reports.last())
        assertEquals(reports.map { it.first }.sorted(), reports.map { it.first })
        assertTrue(second.contentEquals(File(root, "test-voice/data/voices/!v/Mr serious").readBytes()))
        assertTrue(File(root, "test-voice").walk().none { it.name.endsWith(".part") })

        // Installing again only checks the hashes.
        server.requests.clear()
        store.install(pack) { _, _ -> }
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun manyPronunciationFilesShareFourWritersAndOneCompletionMarker() = runBlocking<Unit> {
        val files = List(25) { spec.files.first().copy(path = "voices/$it") }
        val voice = pack.copy(bytes = files.sumOf { it.size })
        val group = LocalVoiceSpec(voice, spec.engine, files, spec.engineLanguages)
        val started = CountDownLatch(4)
        val concurrent = AtomicInteger()
        val maximum = AtomicInteger()
        val store = LocalVoiceStore(root, listOf(group), openConnection = { url ->
            val count = concurrent.incrementAndGet()
            maximum.updateAndGet { maxOf(it, count) }
            try {
                started.countDown()
                check(started.await(5, TimeUnit.SECONDS))
                server.open(url)
            } finally {
                concurrent.decrementAndGet()
            }
        })
        val reports = mutableListOf<Long>()
        store.install(voice) { bytes, total ->
            if (bytes == total) assertTrue(File(root, "${voice.id}/ready").isFile)
            reports += bytes
        }
        assertEquals(4, maximum.get())
        assertEquals(files.size, server.requests.size)
        assertEquals(reports.sorted(), reports)
        assertEquals(voice.bytes, reports.last())
        assertTrue(store.installed(voice))
        store.acquireVerified(voice).close()
    }

    @Test
    fun corruptBodyIsDiscardedAndNothingIsInstalled() = runBlocking<Unit> {
        server.bodies["/second.bin"] = second.copyOf().also { it[5] = (it[5] + 1).toByte() }
        val store = store()
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        assertFalse(store.installed(pack))
        val directory = File(root, "test-voice")
        assertFalse(File(directory, "data/voices/!v/Mr serious").exists())
        assertFalse(File(directory, "data/voices/!v/Mr serious.part").exists())
        assertFalse(File(directory, "ready").exists())
    }

    @Test
    fun interruptedDownloadResumesFromItsPartialFile() = runBlocking<Unit> {
        server.failAfter = 4_000
        val store = store()
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        assertFalse(store.installed(pack))
        val partial = File(root, "test-voice/data/voices/!v/Mr serious.part")
        assertEquals(4_000, partial.length())

        server.failAfter = null
        server.requests.clear()
        store.install(pack) { _, _ -> }
        assertTrue(store.installed(pack))
        assertEquals(listOf<Pair<String, String?>>("/second.bin" to "bytes=4000-"), server.requests.toList())
    }

    @Test
    fun invalidResumeHeadersKeepTheSavedPrefixForAnotherAttempt() = runBlocking<Unit> {
        val store = store()
        server.failAfter = 4_000
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        val partial = File(root, "test-voice/data/voices/!v/Mr serious.part")
        server.failAfter = null
        server.bodies["/second.bin"] = second.copyOf(9_000)
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        assertTrue(second.copyOf(4_000).contentEquals(partial.readBytes()))
        server.honorRange = false
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        assertTrue(second.copyOf(4_000).contentEquals(partial.readBytes()))
        server.bodies["/second.bin"] = second
        server.honorRange = true
        store.install(pack) { _, _ -> }
        assertEquals("/second.bin" to "bytes=4000-", server.requests.last())
        assertTrue(store.installed(pack))
    }

    @Test
    fun rejectedRangeKeepsTheLongerPartialAcrossASecondInterruption() = runBlocking<Unit> {
        val store = store()
        server.failAfter = 4_000
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        server.requests.clear()
        server.rejectRange = true
        server.failAfter = 2_000
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        assertFalse(store.installed(pack))
        server.failAfter = null
        store.install(pack) { _, _ -> }
        assertTrue(store.installed(pack))
        val attempt = listOf("/second.bin" to "bytes=4000-", "/second.bin" to null)
        assertEquals(attempt + attempt, server.requests.toList())
        assertTrue(second.contentEquals(File(root, "test-voice/data/voices/!v/Mr serious").readBytes()))
    }

    @Test
    fun serverThatIgnoresRangeRestartsTheFile() = runBlocking<Unit> {
        server.failAfter = 4_000
        val store = store()
        assertFailsWith<IOException> { store.install(pack) { _, _ -> } }
        server.failAfter = null
        server.honorRange = false
        store.install(pack) { _, _ -> }
        assertTrue(store.installed(pack))
        assertTrue(second.contentEquals(File(root, "test-voice/data/voices/!v/Mr serious").readBytes()))
    }

    @Test
    fun cancellingVerificationReleasesTheLeaseAndKeepsTheDownload() = runBlocking<Unit> {
        val store = store()
        store.install(pack) { _, _ -> }
        var checks = 0
        assertFailsWith<java.util.concurrent.CancellationException> {
            store.acquireVerified(pack) {
                if (++checks == 2) throw java.util.concurrent.CancellationException()
            }.close()
        }
        assertTrue(store.installed(pack))
        store.acquireVerified(pack).close()
        store.remove(pack)
        assertFalse(store.installed(pack))
    }

    @Test
    fun cancellationUnblocksTheDownloadAndReleasesTheGuard() = runBlocking<Unit> {
        server.blockPath = "/second.bin"
        val store = store()
        val job = launch(Dispatchers.IO) { store.install(pack) { _, _ -> } }
        assertTrue(server.blocked.await(10, TimeUnit.SECONDS))
        assertFailsWith<IllegalStateException> { store.remove(pack) }
        withTimeout(10_000) {
            job.cancel()
            job.join()
        }
        assertTrue(server.disconnected)
        assertFalse(store.installed(pack))

        server.blockPath = null
        store.install(pack) { _, _ -> }
        assertTrue(store.installed(pack))
    }

    @Test
    fun openVoicesBlockChangesUntilClosed() = runBlocking<Unit> {
        val store = store()
        assertFailsWith<IllegalStateException> { store.acquireVerified(pack) }
        store.install(pack) { _, _ -> }
        val lease = store.acquireVerified(pack)
        store.acquireVerified(pack).close()
        assertFailsWith<IllegalStateException> { store.remove(pack) }
        assertFailsWith<IllegalStateException> { store.install(pack) { _, _ -> } }
        lease.close()
        lease.close()
        store.remove(pack)
        assertFalse(store.installed(pack))
        assertFalse(File(root, "test-voice").exists())
    }

    @Test
    fun damagedFileIsCaughtBeforeTheModelLoads() = runBlocking<Unit> {
        val store = store()
        store.install(pack) { _, _ -> }
        store.acquireVerified(pack).close()
        val file = File(root, "test-voice/first.bin")
        file.writeBytes(first.copyOf().also { it[0] = 'F'.code.toByte() })
        file.setLastModified(file.lastModified() + 5_000)
        assertFailsWith<IllegalStateException> { store.acquireVerified(pack) }
        assertFalse(store.installed(pack))
        store.install(pack) { _, _ -> }
        store.acquireVerified(pack).close()
    }

    @Test
    fun missingStorageFailsBeforeDownloading() = runBlocking<Unit> {
        val error = assertFailsWith<InsufficientModelStorage> { store(space = 100).install(pack) { _, _ -> } }
        assertTrue(error.missingBytes > pack.bytes - 100)
        assertTrue(server.requests.isEmpty())
    }

    @Test
    fun packsOutsideTheCatalogAreRejected() {
        val store = store()
        assertFailsWith<IllegalArgumentException> { store.installed(pack.copy(bytes = pack.bytes + 1)) }
        assertFailsWith<IllegalArgumentException> { store.installed(LocalVoices.all.first()) }
    }

    @Test
    fun unsafePathsAreRejected() {
        listOf("", "/abs", "../up", "a/../b", "a//b", "a\\b", "C:x", "ready", "model.part", "./a", "a\u0000b")
            .forEach { assertFalse(LocalVoiceStore.isSafePath(it), it) }
        listOf("model.onnx", "espeak-ng-data/voices/!v/Mr serious", "espeak-ng-data/lang/gmw/en-US")
            .forEach { assertTrue(LocalVoiceStore.isSafePath(it), it) }
    }

    private class FakeServer(bodies: Map<String, ByteArray>) {
        val bodies = bodies.toMutableMap()
        val requests: MutableList<Pair<String, String?>> = java.util.Collections.synchronizedList(mutableListOf())
        @Volatile var honorRange = true
        @Volatile var rejectRange = false
        @Volatile var failAfter: Int? = null
        @Volatile var blockPath: String? = null
        @Volatile var disconnected = false
        val blocked = CountDownLatch(1)

        fun open(url: URL): HttpURLConnection = Connection(url)

        private inner class Connection(url: URL) : HttpURLConnection(url) {
            private val properties = mutableMapOf<String, String>()
            private var recorded = false
            @Volatile private var closed = false
            private val body get() = checkNotNull(bodies[url.path]) { "No body for ${url.path}" }
            private val start: Int
                get() {
                    val range = properties["Range"] ?: return 0
                    return if (honorRange) range.removePrefix("bytes=").removeSuffix("-").toInt() else 0
                }

            override fun setRequestProperty(key: String, value: String) {
                properties[key] = value
            }

            override fun connect() = Unit
            override fun usingProxy() = false

            override fun disconnect() {
                closed = true
                if (url.path == blockPath) disconnected = true
            }

            override fun getResponseCode(): Int {
                if (!recorded) {
                    recorded = true
                    requests += url.path to properties["Range"]
                }
                if (start > 0 && rejectRange) return 416
                return if (start > 0) HTTP_PARTIAL else HTTP_OK
            }

            override fun getHeaderField(name: String): String? =
                if (name == "Content-Range" && start > 0) "bytes $start-${body.size - 1}/${body.size}" else null

            override fun getContentLengthLong(): Long = (body.size - start).toLong()

            override fun getInputStream(): InputStream {
                val data = body.copyOfRange(start, body.size)
                if (url.path == blockPath) return object : InputStream() {
                    override fun read(): Int = read(ByteArray(1), 0, 1)
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        blocked.countDown()
                        while (!closed) Thread.sleep(5)
                        throw IOException("Connection closed")
                    }
                }
                val limit = failAfter
                if (limit == null || url.path != "/second.bin") return ByteArrayInputStream(data)
                return object : InputStream() {
                    private val source = ByteArrayInputStream(data, 0, minOf(limit, data.size))
                    override fun read(): Int = source.read().also { if (it < 0) throw IOException("Reset") }
                    override fun read(b: ByteArray, off: Int, len: Int): Int =
                        source.read(b, off, len).also { if (it < 0) throw IOException("Reset") }
                }
            }
        }
    }

    private companion object {
        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
