package cz.localvoice.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.WaveReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class ExpandedSpeechModelsInstrumentedTest {
    @Test
    fun parakeetUnifiedStreamsEnglish() = checkEnglishPack("parakeet-unified-en-560ms-int8")

    @Test
    fun moonshineTinyTranscribesEnglish() = checkEnglishPack("moonshine-tiny-en-quantized")

    private fun checkEnglishPack(id: String) = runBlocking<Unit>(Dispatchers.Default) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue("Expanded models are opt-in", arguments.getString("expandedSpeechModels") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = File(context.filesDir, "parakeet-en.wav")
        assertTrue("Copy the English fixture from docs/QA.md to files/parakeet-en.wav", fixture.isFile)
        val hash = MessageDigest.getInstance("SHA-256").digest(fixture.readBytes()).joinToString("") { "%02x".format(it) }
        assertEquals("English fixture", "9576fef4401d5bdcd35be920e9ad4abe31c62e16b809ef2003661210d51d9a23", hash)
        val wave = WaveReader.readWave(fixture.path)
        assertEquals(AudioCapture.SAMPLE_RATE, wave.sampleRate)

        val model = requireNotNull(ModelCatalog.byId(id))
        val repository = ModelRepository(context)
        if (arguments.getString("downloadMissingModels") == "true" && !repository.isInstalled(model)) {
            repository.download(model) { _, _ -> }
        }
        assertTrue("Install $id in the model library", repository.verify(model))
        LocalRecognizer(context, model, "en").use { engine ->
            val final = engine.transcribe(wave.samples)
            Log.i("SeliaSpeakQA", "$id public_fixture=en text=${final.text}")
            assertEquals("en", final.language)
            val words = final.text.lowercase().replace(Regex("[^a-z]+"), " ").trim()
            assertTrue(final.text, "country can do for you" in words && words.endsWith("do for your country"))
            if (model.streaming) {
                engine.openStream().use { stream ->
                    var heardPartial = false
                    for (range in AudioChunks.ranges(wave.samples.size, wave.sampleRate / 10)) {
                        val partial = stream.accept(wave.samples.copyOfRange(range.first, range.last + 1))
                        if (partial.text.isNotBlank()) heardPartial = true
                    }
                    assertTrue("Expected English text before Stop", heardPartial)
                    assertEquals("Live and after-Stop transcripts", final, stream.finish())
                }
            }
        }
    }
}
