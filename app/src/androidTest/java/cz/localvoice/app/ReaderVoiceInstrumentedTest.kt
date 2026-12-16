package cz.localvoice.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/** Opt in on a dedicated test device. Only the download mode may install missing packs. */
@RunWith(AndroidJUnit4::class)
class ReaderVoiceInstrumentedTest {
    @Test fun synthesizeCzechAndEnglishOnDevice() {
        val mode = InstrumentationRegistry.getArguments().getString("readerPacks")
        assumeTrue(mode == "installed" || mode == "download")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val samples = listOf("cs" to "Žlutý vlak přijede za pět minut.", "en" to "The train is on its way.")
        val packs = LocalVoices.all
        check(packs.size >= 2 && packs.any { "cs" in it.languages })
        for (pack in packs) {
            if (mode == "download" && !LocalVoices.installed(context, pack)) {
                runBlocking { LocalVoices.install(context, pack) { _, _ -> } }
            }
            check(LocalVoices.installed(context, pack)) { "Install ${pack.name} first" }
            LocalVoices.open(context, pack).use { voice ->
                for ((language, text) in samples) {
                    if (pack.languages.none { it.substringBefore('-') == language }) {
                        check(runCatching { voice.generate(text, language, 0, 1f) }.exceptionOrNull() is IllegalArgumentException)
                        continue
                    }
                    val audio = voice.generate(text, language, 0, 1f)
                    check(audio.size > voice.sampleRate / 4 && audio.size < 30 * voice.sampleRate)
                    check(audio.all { it.isFinite() } && audio.any { abs(it) > 0.001f })
                    Log.i("SeliaSpeakQA", "tts=${pack.id} lang=$language hz=${voice.sampleRate} samples=${audio.size}")
                }
            }
        }
    }
}
