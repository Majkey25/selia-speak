package cz.localvoice.app

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelDownloadInstrumentedTest {
    @Test fun recreationKeepsOneTransferUntilInstallation() = exercise(End.COMPLETE)

    @Test fun cancelOnRecreatedScreenPreservesSavedBytes() = exercise(End.CANCEL)

    @Test fun closingDashboardDisconnectsTransfer() = exercise(End.CLOSE)

    private enum class End { COMPLETE, CANCEL, CLOSE }

    private fun exercise(end: End) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "download").toFile()
        val body = "model".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        val model = ModelCatalog.models.first { it.family == ModelFamily.WHISPER }.copy(
            id = "download-fixture",
            files = listOf(ModelFile("model.onnx",
                "https://huggingface.co/fixture/model/resolve/${"0".repeat(40)}/model.onnx", body.size.toLong(), hash)),
        )
        val calls = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val repository = ModelRepository(root, listOf(model), { SpeakConfig() }) { url ->
            calls.incrementAndGet()
            object : HttpURLConnection(url) {
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun getResponseCode() = HTTP_OK
                override fun getContentLengthLong() = body.size.toLong()
                override fun getInputStream(): ByteArrayInputStream {
                    started.countDown()
                    check(release.await(30, TimeUnit.SECONDS))
                    return ByteArrayInputStream(body)
                }
                override fun disconnect() {
                    disconnected.countDown()
                    release.countDown()
                }
            }
        }
        try {
            val directory = repository.directory(model)
            check(directory.mkdir())
            val partial = File(directory, "model.onnx.part").apply { writeText("mo") }
            val before = ModelRepository.libraryChanges.value
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[ModelDownloads::class.java]
                        .start(repository, model, repository.partialDownloadBytes(model))
                }
                assertTrue(started.await(10, TimeUnit.SECONDS))
                scenario.recreate()
                scenario.onActivity { activity ->
                    val downloads = ViewModelProvider(activity)[ModelDownloads::class.java]
                    assertEquals(2L, downloads[model.id]?.complete)
                    assertEquals(1L, disconnected.count)
                    when (end) {
                        End.COMPLETE -> {
                            downloads.start(repository, model, 0)
                            assertEquals(2L, downloads[model.id]?.complete)
                            release.countDown()
                        }
                        End.CANCEL -> downloads.cancel(model.id)
                        End.CLOSE -> Unit
                    }
                }
                if (end == End.CLOSE) scenario.close()
                assertTrue(disconnected.await(10, TimeUnit.SECONDS))
                runBlocking { withTimeout(10_000) { ModelRepository.libraryChanges.first { it > before } } }
                assertEquals(1, calls.get())
                assertEquals(end == End.COMPLETE, repository.isInstalled(model))
                if (end != End.COMPLETE) assertEquals("mo", partial.readText())
            }
        } finally {
            release.countDown()
            root.deleteRecursively()
        }
    }
}
