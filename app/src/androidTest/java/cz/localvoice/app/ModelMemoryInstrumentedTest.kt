package cz.localvoice.app

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

// Measures the memory one speech model adds while it transcribes. Run once per model in a fresh process:
// adb shell am instrument -w -e memoryModel MODEL_ID -e class cz.localvoice.app.ModelMemoryInstrumentedTest ...
@RunWith(AndroidJUnit4::class)
class ModelMemoryInstrumentedTest {
    @Test fun measuresPeakMemoryWhileAModelTranscribes() = runBlocking<Unit>(Dispatchers.Default) {
        val id = InstrumentationRegistry.getArguments().getString("memoryModel")
        assumeTrue(id != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val model = checkNotNull(ModelCatalog.byId(id)) { "Unknown model $id" }
        check(model.role == ModelRole.ASR && ModelRepository(context).isInstalled(model)) { "Install $id first" }
        val english = "en" in model.languages || model.autoLanguage
        val audio = if (english) pinnedFixture(context, "parakeet-en.wav", PARAKEET_ENGLISH_SHA256)
            else pinnedFixture(context, "raw-czech-never-mind.wav", CZECH_NEVER_MIND_SHA256)
        val language = if (english) "en".takeIf { it in model.languages } else "cs"

        val before = statusKib("VmRSS")
        val started = SystemClock.elapsedRealtime()
        val text = DictationRecognition(context).openSpeechModel(RecognitionChoice(model, language)).use {
            it.transcribe(audio).text
        }
        val peak = statusKib("VmHWM")
        Log.i("SeliaSpeakMemory", "model_memory model=$id rss_before_kib=$before hwm_kib=$peak " +
            "added_kib=${peak - before} ms=${SystemClock.elapsedRealtime() - started} words=${text.split(' ').size}")
        check(text.isNotBlank()) { "$id returned no text" }
    }

    private fun statusKib(field: String): Long = File("/proc/self/status").readLines()
        .first { it.startsWith("$field:") }.split(Regex("\\s+"))[1].toLong()

    private companion object {
        const val CZECH_NEVER_MIND_SHA256 = "62fd029266963a442bb17629f801cd3e85ebee1e1bd5e9f2d523f737305ce0fa"
    }
}
