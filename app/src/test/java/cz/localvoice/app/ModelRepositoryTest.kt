package cz.localvoice.app

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test

class ModelRepositoryTest {
    @Test
    fun pendingCleanupVerificationDoesNotBlockSpeechOrRepeatTheCleanupHash() = runBlocking<Unit> {
        val speech = fixtureModel()
        val cleanup = checkNotNull(ModelCatalog.byId(ModelCatalog.DEFAULT_SEMANTIC_MODEL_ID))
        val finishCleanup = CompletableDeferred<Unit>()
        val attempts = mutableListOf<String>()
        DictationModelFiles { model ->
            attempts += model.id
            if (model == cleanup) finishCleanup.await()
            AutoCloseable {}
        }.use { files ->
            val preparation = async(start = CoroutineStart.UNDISPATCHED) { files.verify(cleanup) }
            val finalSpeech = async(start = CoroutineStart.UNDISPATCHED) { files.verify(speech) }
            val finalCleanup = async(start = CoroutineStart.UNDISPATCHED) { files.verify(cleanup) }
            try {
                assertTrue(finalSpeech.isCompleted, "Speech must be able to verify while the cleanup hash is pending")
                assertFalse(finalCleanup.isCompleted, "Final cleanup must wait for its verified lease")
            } finally {
                finishCleanup.complete(Unit)
            }
            finalSpeech.await()
            preparation.await()
            finalCleanup.await()
            assertEquals(listOf(cleanup.id, speech.id), attempts)
        }
    }

    @Test
    fun verifiedReadersCanOverlapAndEachProtectsTheModelFiles() = runBlocking<Unit> {
        val model = fixtureModel()
        withServer(listOf(model), Response("model")) { repository, _ ->
            repository.download(model) { _, _ -> }
            val trial = checkNotNull(repository.acquireVerified(model, invalidateOnMismatch = false)).use {
                checkNotNull(repository.acquireVerified(model))
            }
            trial.use {
                repository.acquire(model).use { assertTrue(repository.isInstalled(model)) }
                assertFailsWith<IllegalStateException> { repository.delete(model) }
                assertFailsWith<IllegalStateException> { repository.download(model) { _, _ -> } }
                repository.file(model, "model.onnx").writeText("other")
                val changes = ModelRepository.libraryChanges
                val revision = changes.value
                assertNull(repository.acquireVerified(model, invalidateOnMismatch = false))
                assertTrue(repository.isInstalled(model))
                assertEquals(revision, changes.value)
                assertNull(repository.acquireVerified(model))
                assertEquals(revision + 1, changes.value)
                assertFalse(repository.isInstalled(model))
                assertNull(repository.acquireVerified(model))
                assertEquals(revision + 1, changes.value)
                assertFailsWith<IllegalStateException> { repository.delete(model) }
            }
            repository.delete(model)
            assertFalse(repository.isInstalled(model))
        }
    }

    @Test
    fun verifiedLeaseProtectsFilesBetweenNativeOpensAndRejectsLaterCorruption() = runBlocking<Unit> {
        val model = fixtureModel()
        withServer(listOf(model), Response("model")) { repository, _ ->
            repository.download(model) { _, _ -> }
            var verificationAttempts = 0
            DictationModelFiles {
                verificationAttempts++
                repository.acquireVerified(it)
            }.use { files ->
                repeat(2) {
                    files.verify(model)
                    repository.acquire(model).use { assertTrue(repository.isInstalled(model)) }
                    assertFailsWith<IllegalStateException> { repository.delete(model) }
                }
            }
            assertEquals(1, verificationAttempts)
            repository.file(model, "model.onnx").writeText("other")
            DictationModelFiles(repository::acquireVerified).use { files ->
                assertFailsWith<ModelIntegrityException> {
                    files.verify(model) { repository.acquireVerified(it, invalidateOnMismatch = false) }
                }
                assertTrue(repository.isInstalled(model), "An early candidate check must not change final route selection")
                assertFailsWith<ModelIntegrityException> { files.verify(model) }
            }
            assertFalse(repository.isInstalled(model))
            repository.delete(model)
        }
    }

    @Test
    fun endingDictationWhileVerificationIsPendingReleasesTheLateLease() = runBlocking<Unit> {
        val model = fixtureModel()
        withServer(listOf(model), Response("model")) { repository, _ ->
            repository.download(model) { _, _ -> }
            val acquired = CompletableDeferred<Unit>()
            val proceed = CompletableDeferred<Unit>()
            val files = DictationModelFiles {
                val lease = checkNotNull(repository.acquireVerified(it))
                withContext(NonCancellable) {
                    acquired.complete(Unit)
                    proceed.await()
                }
                lease
            }
            val verify = async { files.verify(model) }
            acquired.await()
            verify.cancel()
            files.close()
            proceed.complete(Unit)
            assertFailsWith<CancellationException> { verify.await() }
            repository.delete(model)
            assertFalse(repository.isInstalled(model))
        }
    }

    @Test
    fun verifiedInstallationReusesAssetsAndLeasesPreventDeletingAnActiveModel() = runBlocking {
        val model = fixtureModel()
        val detector = model.copy(id = "fixture-detector", role = ModelRole.LANGUAGE_DETECTOR)
        withServer(listOf(model, detector), Response("model")) { repository, calls ->
            repository.download(model) { _, _ -> }
            assertTrue(repository.isInstalled(model))
            assertTrue(repository.verify(model))
            val installedPartial = repository.directory(model).resolve("model.onnx.part").apply { writeText("mo") }
            repository.download(model) { _, _ -> }
            assertFalse(installedPartial.exists())
            val detectorPartial = repository.directory(detector).apply { mkdirs() }.resolve("model.onnx.part")
            detectorPartial.writeText("mo")
            repository.download(detector) { _, _ -> }
            assertFalse(detectorPartial.exists())
            assertEquals(1, calls.get())
            val lease = repository.acquire(model)
            try {
                assertFailsWith<IllegalStateException> { repository.delete(model) }
                assertTrue(repository.isInstalled(model))
            } finally {
                lease.close()
            }
            repository.delete(model)
            assertFalse(repository.isInstalled(model))
            assertTrue(repository.verify(detector))
        }
    }

    @Test
    fun corruptFileAndOversizedResponseNeverBecomeUsableModels() = runBlocking {
        val model = fixtureModel()
        withServer(listOf(model), Response("model")) { repository, _ ->
            repository.download(model) { _, _ -> }
            repository.file(model, "model.onnx").writeText("other")
            val changes = ModelRepository.libraryChanges
            val revision = changes.value
            assertFalse(repository.verify(model))
            assertEquals(revision + 1, changes.value)
            assertFalse(repository.isInstalled(model))
            assertFailsWith<IllegalStateException> { repository.acquire(model) }
        }
        for (response in listOf(Response("other"), Response("model-extra", contentLength = null))) {
            withServer(listOf(model), response) { repository, _ ->
                assertFailsWith<IllegalArgumentException> { repository.download(model) { _, _ -> } }
                assertFalse(repository.isInstalled(model))
                assertFalse(repository.file(model, "model.onnx").exists())
                assertFalse(repository.directory(model).resolve("model.onnx.part").exists())
            }
        }
    }

    @Test
    fun shortResponseAndInvalidRangeKeepBytesAvailableForRetry() = runBlocking {
        val model = fixtureModel()
        withServer(
            listOf(model),
            Response("mo", contentLength = null),
            Response("del", contentRange = "bytes 1-3/5", requestedRange = "bytes=2-"),
            Response("del", contentRange = "bytes 2-4/5", requestedRange = "bytes=2-"),
        ) { repository, calls ->
            val partial = repository.directory(model).resolve("model.onnx.part")
            assertFailsWith<IOException> { repository.download(model) { _, _ -> } }
            assertEquals("mo", partial.readText())
            assertEquals(2L, repository.partialDownloadBytes(model))
            assertFailsWith<IllegalArgumentException> { repository.download(model) { _, _ -> } }
            assertEquals("mo", partial.readText())
            assertFailsWith<IllegalStateException> { repository.acquire(model) }
            repository.download(model) { _, _ -> }
            assertEquals(3, calls.get())
            assertTrue(repository.isInstalled(model))
            assertEquals(0L, repository.partialDownloadBytes(model))
        }
    }

    @Test
    fun interruptedFullResponseToARangeRequestDoesNotLoseSavedProgress() = runBlocking {
        val model = fixtureModel()
        withServer(
            listOf(model),
            Response("mod", contentLength = null),
            Response("m", contentLength = null, requestedRange = "bytes=3-"),
            Response("el", contentRange = "bytes 3-4/5", requestedRange = "bytes=3-"),
        ) { repository, _ ->
            assertFailsWith<IOException> { repository.download(model) { _, _ -> } }
            val progress = mutableListOf<Long>()
            assertFailsWith<IOException> { repository.download(model) { bytes, _ -> progress += bytes } }
            assertEquals(3L, repository.partialDownloadBytes(model))
            assertTrue(progress.all { it >= 3L })
            assertFalse(repository.isInstalled(model))
            repository.download(model) { _, _ -> }
            assertTrue(repository.verify(model))
        }
    }

    @Test
    fun fullResponseToARangeRequestRepairsACorruptPrefix() = runBlocking {
        val model = fixtureModel()
        withServer(listOf(model), Response("model", requestedRange = "bytes=3-")) { repository, _ ->
            repository.directory(model).apply { mkdirs() }.resolve("model.onnx.part").writeText("bad")
            repository.download(model) { _, _ -> }
            assertTrue(repository.verify(model))
        }
    }

    @Test
    fun rejectedRangeRetriesOnlyThatComponentWithoutDiscardingSavedProgress() = runBlocking {
        val fixture = fixtureModel()
        val model = fixture.copy(files = fixture.files + fixture.files.single().copy(name = "second.onnx"))
        val rejected = Response("", requestedRange = "bytes=3-", status = "416 Range Not Satisfiable")
        withServer(
            listOf(model),
            Response("model"), Response("mod", contentLength = null),
            rejected, Response("m", contentLength = null),
            rejected, Response("model"),
        ) { repository, calls ->
            assertFailsWith<IOException> { repository.download(model) { _, _ -> } }
            val progress = mutableListOf<Long>()
            assertFailsWith<IOException> { repository.download(model) { bytes, _ -> progress += bytes } }
            assertEquals(8L, repository.partialDownloadBytes(model))
            assertTrue(progress.all { it >= 8L })
            assertFalse(repository.isInstalled(model))
            repository.download(model) { _, _ -> }
            assertEquals(6, calls.get())
            assertTrue(repository.verify(model))
        }
    }

    @Test
    fun rejectedRangeFallbackStopsOnRepeatedRejectionAndVerifiesTheFullBody() = runBlocking {
        val model = fixtureModel()
        val rejected = Response("", requestedRange = "bytes=2-", status = "416 Range Not Satisfiable")
        withServer(
            listOf(model),
            rejected, rejected.copy(requestedRange = null),
            rejected, Response("other"),
        ) { repository, calls ->
            val partial = repository.directory(model).apply { mkdirs() }.resolve("model.onnx.part")
            partial.writeText("mo")
            assertFailsWith<IllegalStateException> { repository.download(model) { _, _ -> } }
            assertEquals(2, calls.get())
            assertEquals("mo", partial.readText())
            assertFailsWith<IllegalArgumentException> { repository.download(model) { _, _ -> } }
            assertEquals(4, calls.get())
            assertFalse(partial.exists())
            assertFalse(repository.isInstalled(model))
        }
    }

    @Test
    fun progressObserverFailureKeepsDownloadedBytes() = runBlocking {
        val model = fixtureModel()
        withServer(
            listOf(model),
            Response("mo", contentLength = null),
            Response("del", contentRange = "bytes 2-4/5", requestedRange = "bytes=2-"),
        ) { repository, _ ->
            val observerError = IllegalArgumentException("Fixture observer failed")
            assertEquals(observerError.message, assertFailsWith<IllegalArgumentException> {
                repository.download(model) { _, _ -> throw observerError }
            }.message)
            assertEquals("mo", repository.directory(model).resolve("model.onnx.part").readText())
            repository.download(model) { _, _ -> }
            assertTrue(repository.isInstalled(model))
        }
    }

    @Test
    fun checksSpaceForAllRemainingComponentsBeforeSpendingData() = runBlocking {
        val fixture = fixtureModel()
        val model = fixture.copy(files = fixture.files + fixture.files.single().copy(name = "second.onnx"))
        val block = 4096L
        var space = block
        withServer(
            listOf(model),
            Response("model"),
            Response("del", contentRange = "bytes 2-4/5", requestedRange = "bytes=2-"),
            usableSpace = { space },
        ) { repository, calls ->
            val saved = repository.directory(model).apply { mkdirs() }.resolve("second.onnx.part")
            saved.writeText("mo")
            val error = assertFailsWith<InsufficientModelStorage> { repository.download(model) { _, _ -> } }
            assertEquals(block, error.missingBytes)
            assertEquals(0, calls.get(), "The first file and install marker each need a block")
            assertEquals("mo", saved.readText())
            assertFalse(repository.isInstalled(model))
            space = 2 * block
            val progress = mutableListOf<Long>()
            val midTransfer = assertFailsWith<InsufficientModelStorage> {
                repository.download(model) { bytes, _ ->
                    progress += bytes
                    if (bytes == 7L) space = 0L
                }
            }
            assertEquals(block, midTransfer.missingBytes)
            assertEquals(1, calls.get())
            assertEquals(7L, repository.partialDownloadBytes(model))
            space = block
            repository.download(model) { bytes, _ -> progress += bytes }
            assertEquals(2, calls.get())
            assertEquals(2L, progress.first())
            assertEquals(10L, progress.last())
            assertTrue(progress.zipWithNext().all { (previous, next) -> previous <= next })
            assertTrue(repository.verify(model))
        }
    }

    @Test
    fun partialDownloadCountsSavedComponentsAndDiscardNotifiesObservers() = runBlocking {
        val fixture = fixtureModel()
        val model = fixture.copy(files = fixture.files + fixture.files.single().copy(name = "second.onnx"))
        withServer(listOf(model), Response("model"), Response("mo", contentLength = null)) { repository, _ ->
            assertFailsWith<IOException> { repository.download(model) { _, _ -> } }
            assertEquals(7L, repository.partialDownloadBytes(model))
            val changes = ModelRepository.libraryChanges
            val revision = changes.value
            assertFalse(repository.verify(model))
            assertEquals(revision, changes.value)

            // Inspect repository state as the change is delivered.
            val discarded = async(Dispatchers.Unconfined) {
                changes.first { it != revision }
                assertEquals(0L, repository.partialDownloadBytes(model))
                assertFalse(repository.directory(model).exists())
            }
            repository.delete(model)
            withTimeout(5_000) { discarded.await() }
        }
    }

    @Test
    fun cancellationKeepsTheMutationGuardUntilTheBlockedWorkerActuallyExits() = runBlocking {
        val root = Files.createTempDirectory("model-cancel").toFile()
        val model = fixtureModel()
        val reading = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val disconnectCalls = AtomicInteger()
        val releaseRead = CountDownLatch(1)
        val releaseDisconnect = CountDownLatch(1)
        val connection = object : HttpURLConnection(URL(model.files.single().url)) {
            override fun connect() = Unit
            override fun usingProxy(): Boolean = false
            override fun disconnect() {
                disconnectCalls.incrementAndGet()
                disconnected.countDown()
                check(releaseDisconnect.await(15, TimeUnit.SECONDS))
            }
            override fun getResponseCode(): Int = 200
            override fun getContentLengthLong(): Long = 5
            override fun getInputStream(): InputStream = object : InputStream() {
                override fun read(): Int {
                    reading.countDown()
                    check(releaseRead.await(15, TimeUnit.SECONDS))
                    throw IOException("Closed fixture transport")
                }
            }
        }
        val repository = ModelRepository(root, listOf(model), { SpeakConfig() }, fileVersion = { null },
            storageBlockSize = { 4096L }) { connection }
        val saved = repository.directory(model).apply { mkdirs() }.resolve("model.onnx.part")
        saved.writeText("mo")
        val job = launch(Dispatchers.Default) { repository.download(model) { _, _ -> } }
        try {
            assertTrue(reading.await(5, TimeUnit.SECONDS))
            val cancellation = launch(Dispatchers.Default) { job.cancel() }
            withTimeout(5_000) { cancellation.join() }
            assertTrue(disconnected.await(5, TimeUnit.SECONDS))
            releaseDisconnect.countDown()
            assertFailsWith<IllegalStateException> { repository.delete(model) }
            assertFailsWith<IllegalStateException> { repository.download(model) { _, _ -> } }
            assertFailsWith<IllegalStateException> { repository.acquireVerified(model) }
            releaseRead.countDown()
            withTimeout(5_000) { job.join() }
            assertEquals(1, disconnectCalls.get())
            assertFalse(repository.isInstalled(model))
            assertEquals("mo", saved.readText())
            repository.delete(model)
        } finally {
            releaseRead.countDown()
            releaseDisconnect.countDown()
            job.cancel()
            job.join()
            root.deleteRecursively()
        }
    }

    @Test
    fun configuredModelCannotBeDeletedEvenWhenTheEngineIsStopped() = runBlocking<Unit> {
        val root = Files.createTempDirectory("model-selected").toFile()
        val model = fixtureModel()
        val repository = ModelRepository(root, listOf(model), { SpeakConfig(activeModelId = model.id) })
        try {
            assertFailsWith<IllegalStateException> { repository.delete(model) }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deletingACleanupModelRemovesOnlyItsRuntimeCache() = runBlocking<Unit> {
        val root = Files.createTempDirectory("cleanup-model").toFile()
        val models = ModelCatalog.semanticModels
        val selected = models.first()
        val cacheRoot = root.resolve("cache")
        val repository = ModelRepository(root.resolve("models"), models, { SpeakConfig() }, semanticCacheRoot = { cacheRoot })
        try {
            val installed = repository.directory(selected).apply { check(mkdirs()) }
            installed.resolve("model.litertlm").writeText("weights")
            val caches = models.associateWith { model ->
                checkNotNull(repository.semanticCacheDirectory(model)).apply {
                    check(mkdirs())
                    resolve("weights.bin").writeText("cached weights")
                }
            }
            repository.delete(selected)
            assertFalse(installed.exists())
            assertFalse(caches.getValue(selected).exists())
            for ((model, directory) in caches) {
                if (model != selected) assertEquals("cached weights", directory.resolve("weights.bin").readText())
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private data class Response(
        val body: String,
        val contentLength: Int? = body.length,
        val contentRange: String? = null,
        val requestedRange: String? = null,
        val status: String = if (contentRange == null) "200 OK" else "206 Partial Content",
    )

    private suspend fun withServer(
        models: List<ModelSpec>,
        vararg responses: Response,
        usableSpace: (File) -> Long = File::getUsableSpace,
        block: suspend (ModelRepository, AtomicInteger) -> Unit,
    ) {
        val root = Files.createTempDirectory("model-repository").toFile()
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 5_000 }
        val executor = Executors.newSingleThreadExecutor()
        val response = executor.submit {
            for (reply in responses) {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val request = socket.getInputStream().bufferedReader()
                    val range = generateSequence { request.readLine()?.takeIf(String::isNotEmpty) }
                        .mapNotNull { it.substringAfter("Range: ", "").takeIf(String::isNotEmpty) }
                        .toList()
                    assertEquals(listOfNotNull(reply.requestedRange), range)
                    val response = buildString {
                        append("HTTP/1.1 ${reply.status}\r\nConnection: close\r\n")
                        reply.contentLength?.let { append("Content-Length: $it\r\n") }
                        reply.contentRange?.let { append("Content-Range: $it\r\n") }
                        append("\r\n${reply.body}")
                    }
                    socket.getOutputStream().write(response.toByteArray())
                }
            }
        }
        val calls = AtomicInteger()
        val repository = ModelRepository(root, models, { SpeakConfig() }, fileVersion = { null },
            usableSpace = usableSpace, storageBlockSize = { 4096L }) {
            check(calls.incrementAndGet() <= responses.size) { "Unexpected duplicate asset download" }
            URL("http://127.0.0.1:${server.localPort}/model").openConnection() as HttpURLConnection
        }
        try {
            block(repository, calls)
            response.get(5, TimeUnit.SECONDS)
        } finally {
            server.close()
            executor.shutdownNow()
            root.deleteRecursively()
        }
    }

    private fun fixtureModel(): ModelSpec = ModelSpec(
        id = "fixture", name = "Fixture recognizer", family = ModelFamily.WHISPER, role = ModelRole.ASR,
        languages = setOf("en"), autoLanguage = true, languageIdentification = false, streaming = false,
        minRamBytes = null, license = "MIT", sourceUrl = "https://huggingface.co/fixture/model",
        files = listOf(
            ModelFile(
                "model.onnx", "https://huggingface.co/fixture/model/resolve/${"0".repeat(40)}/model.onnx", 5,
                MessageDigest.getInstance("SHA-256").digest("model".toByteArray()).joinToString("") { "%02x".format(it) },
            ),
        ),
    )
}
