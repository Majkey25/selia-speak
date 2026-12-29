package cz.localvoice.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CloudSettingsInstrumentedTest {
    @Test
    fun localModelChoicesCannotResumeOrReplaceCloudTranscription() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(target.cacheDir, "cloud-selection-${UUID.randomUUID()}")
        val prefs = target.getSharedPreferences(directory.name, Context.MODE_PRIVATE)
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
            override fun getFilesDir(): File = directory
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        try {
            val cloud = CloudSettings(context)
            val profile = CloudProfile("custom", "https://example.test/v1", "model", true)
            cloud.save(CloudTask.TRANSCRIPTION, profile, "test-key")
            val model = checkNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
            val folder = ModelRepository(context).directory(model)
            check(folder.mkdirs())
            for (file in model.files) {
                java.io.RandomAccessFile(File(folder, file.name), "rw").use { it.setLength(file.size) }
            }
            File(folder, "ready").writeText(model.files.joinToString("\n", prefix = "${model.id}\n") {
                "${it.name}:${it.size}:${it.sha256}"
            })
            assertTrue(ModelRepository(context).isInstalled(model))
            for (enabled in listOf(false, true)) {
                val before = SpeakConfig(enabled = enabled)
                SpeakSettings.save(context, before)
                assertThrows(DictationSettingsChangedException::class.java) {
                    SpeakSettings.useOrukeetForCzechAndEnglish(context, before)
                }
                assertEquals(before, SpeakSettings.load(context))
                val selected = SpeakSettings.selectCatalogModel(context, model)
                assertEquals(enabled, selected.enabled)
                assertEquals(model.id, selected.activeModelId)
                assertNotNull(cloud.active(CloudTask.TRANSCRIPTION))
            }
        } finally {
            target.deleteSharedPreferences(directory.name)
            directory.deleteRecursively()
        }
    }

    @Test
    fun credentialsAreEncryptedAndBoundToTaskDestinationAndRevision() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(target.cacheDir, "cloud-test-${UUID.randomUUID()}")
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = directory
        }
        val audio = CloudTask.TRANSCRIPTION
        val text = CloudTask.CLEANUP
        val store = CloudSettings(context)
        val reader = CloudSettings(context)
        val profile = CloudProfile("custom", "https://example.test/v1", "model", true)
        val key = "test-key-${UUID.randomUUID()}"
        try {
            assertNull(reader.active(audio))
            assertThrows(IllegalArgumentException::class.java) { store.save(audio, profile, null) }
            assertThrows(IllegalArgumentException::class.java) { store.save(audio, profile, "secret\r\nX-Test: value") }
            store.save(audio, profile, key)
            val first = requireNotNull(reader.active(audio))
            assertTrue(first.askBeforeSending)
            assertFalse(first.shareLanguage)
            var cancelled = false
            val cancel = { cancelled = true }
            assertEquals(key, reader.authorizedKey(audio, first, cancel))
            var completedCallCancelled = false
            val completed = { completedCallCancelled = true }
            reader.authorizedKey(audio, first, completed)
            reader.finishRequest(audio, completed)
            assertFalse(reader.hasKey(text))
            val encrypted = directory.listFiles()!!.single().readBytes()
            assertFalse(String(encrypted, Charsets.ISO_8859_1).contains(key))
            val changed = first.copy(baseUrl = "https://another.test")
            assertThrows(IllegalArgumentException::class.java) { store.save(audio, changed, null) }
            assertFalse(cancelled)
            store.save(audio, first.copy(model = "other-model"), null)
            assertTrue(cancelled)
            assertFalse(completedCallCancelled)
            reader.finishRequest(audio, cancel)
            assertThrows(CloudRequestException::class.java) {
                store.save(audio, first, null, expectedRevision = first.revision)
            }
            assertThrows(CloudRequestException::class.java) { store.remove(audio, first.revision) }
            assertThrows(CloudRequestException::class.java) { reader.authorizedKey(audio, first) }
            assertEquals(key, reader.authorizedKey(audio, requireNotNull(reader.active(audio))))
            store.save(text, profile, "other-secret")
            val textProfile = requireNotNull(reader.active(text))
            store.save(text, textProfile.copy(askBeforeSending = false, shareLanguage = true), null, textProfile.revision)
            assertThrows(CloudRequestException::class.java) { reader.authorizedKey(text, textProfile) }
            val optedIn = requireNotNull(CloudSettings(context).active(text))
            assertFalse(optedIn.askBeforeSending)
            assertTrue(optedIn.shareLanguage)
            val savedText = File(directory, "cloud-CLEANUP.bin")
            val originalText = savedText.readBytes()
            savedText.writeBytes(encrypted)
            assertThrows(CloudRequestException::class.java) { reader.authorizedKey(text, optedIn) }
            val recovery = CloudSettings(context)
            assertNull(recovery.profile(text))
            assertTrue(recovery.metadata(text).unreadable)
            assertThrows(CloudRequestException::class.java) {
                store.save(text, profile, "replacement", expectedRevision = "")
            }
            assertArrayEquals(encrypted, savedText.readBytes())
            assertNull(recovery.active(text))
            savedText.writeBytes(originalText)
            assertThrows(CloudRequestException::class.java) { store.remove(text, expectedRevision = "") }
            assertEquals(optedIn, recovery.active(text))
            store.save(audio, changed.copy(enabled = false), null)
            assertNull(reader.active(audio))
            assertFalse(reader.hasKey(audio))
            val official = requireNotNull(cloudProviders.find { it.id == "openai" })
            store.save(audio, profile.copy(baseUrl = official.baseUrl), key)
            assertThrows(IllegalArgumentException::class.java) {
                store.save(audio, profile.copy(providerId = official.id, baseUrl = official.baseUrl), null)
            }
            store.remove(audio)
            assertNull(reader.profile(audio))
            val translate = GeminiLiveModel.TRANSLATION
            val live = CloudProfile(translate.id, GeminiLiveModel.BASE_URL, translate.id, true, targetLanguage = "cs")
            store.save(audio, live, key)
            val czech = requireNotNull(CloudSettings(context).active(audio))
            assertEquals("cs", czech.targetLanguage)
            assertTrue(czech.askBeforeSending)
            store.save(audio, czech.copy(targetLanguage = "en"), null, expectedRevision = czech.revision)
            assertThrows(CloudRequestException::class.java) { reader.authorizedKey(audio, czech) }
            val english = requireNotNull(reader.active(audio))
            assertEquals("en", english.targetLanguage)
            assertEquals(key, reader.authorizedKey(audio, english))
        } finally {
            directory.deleteRecursively()
        }
    }
}
