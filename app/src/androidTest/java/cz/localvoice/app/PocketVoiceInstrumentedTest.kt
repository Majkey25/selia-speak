package cz.localvoice.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt in with -e pocketVoice b32,b33,b34 and stage the corresponding files/probe.* privately. */
@RunWith(AndroidJUnit4::class)
class PocketVoiceInstrumentedTest {
    @Test fun decodesLittleEndianHalfPrecisionSpeakerValues() {
        val frame = ByteArray(2048)
        // IEEE 754 binary16: 1.0, -0.5 and the smallest positive subnormal.
        byteArrayOf(0, 0x3c, 0, 0xb8.toByte(), 1, 0).copyInto(frame)
        val values = PocketCatalog.decodeSpeaker(frame)
        assertEquals(1024, values.size)
        assertArrayEquals(floatArrayOf(1f, -0.5f, 1f / 16_777_216f), values.copyOf(3), 0f)
        frame[1] = 0x7c // Positive infinity.
        assertThrows(IllegalArgumentException::class.java) { PocketCatalog.decodeSpeaker(frame) }
    }

    /** Dedicated device only. Never remove a user's voice while exercising the download lease. */
    @Test fun catalogSpeakersAndLocalProfile() {
        val mode = InstrumentationRegistry.getArguments().getString("pocketCatalog")
        assumeTrue(mode == "installed" || mode == "download")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = LocalVoices.store(context)
        runBlocking {
            for (spec in PocketCatalog.specs) {
                val pack = spec.pack
                val tag = pack.languages.single()
                if (!store.installed(pack) && mode == "download") {
                    store.install(pack) { _, _ -> }
                }
                assertTrue(store.installed(pack))
                for (index in pack.speakers.indices) {
                    PocketCatalog.withVoice(store, pack, index) { voice ->
                        val text = if (tag == "cs") "Dobrý den." else "This is a test."
                        val audio = voice.generate(voice.prompts(text, tag).single())
                        assertTrue(audio.size > PocketVoice.RATE / 4 && audio.all { it.isFinite() })
                        assertTrue(audio.any { abs(it) > .001f })
                        Log.i("SeliaSpeakQA", "catalog=$tag speaker=$index samples=${audio.size}")
                    }
                }
            }
            val root = createTempDirForPocket(context.cacheDir)
            try {
                val imports = PocketStore(root, store)
                val pack = checkNotNull(PocketCatalog.forLanguage("cs"))
                // Exercise a realistic profile without requiring any private voice files.
                val metadata = org.json.JSONObject(store.directory(pack).resolve("assets.json").readText())
                val b64 = metadata.getJSONObject("voices").getString("cs_m_zenisek")
                val values = PocketCatalog.decodeSpeaker(java.util.Base64.getDecoder().decode(b64))
                val npy = java.nio.ByteBuffer.allocate(128 + 4 * values.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .put(0x93.toByte()).put("NUMPY\u0001\u0000".toByteArray()).putShort(118)
                    .put(("{'descr': '<f4', 'fortran_order': False, 'shape': (1, ${values.size / 1024}, 1024), }"
                        .padEnd(117) + "\n").toByteArray()).apply { asFloatBuffer().put(values) }.array()
                val custom = imports.install(npy.inputStream(), "test.npy", "cs")
                assertEquals(pack.id, custom.requiredPackId)
                assertTrue(runCatching { imports.removeDownload(pack) }.exceptionOrNull() is IllegalStateException)
                imports.withVoice(custom) { voice ->
                    val samples = voice.generate(voice.prompts("Dobrý den.", "cs").single())
                    assertTrue(samples.size > PocketVoice.RATE / 4 && samples.all { it.isFinite() })
                    assertTrue(samples.any { abs(it) > .001f })
                    Log.i("SeliaSpeakQA", "catalog=cs custom_profile samples=${samples.size}")
                }
                imports.remove(custom)
                assertTrue(store.installed(pack))
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test fun importAndSpeak() {
        val formats = InstrumentationRegistry.getArguments().getString("pocketVoice")
        assumeTrue(!formats.isNullOrBlank())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // A valid model can still fail when AudioTrack applies the chosen speech rate.
        runBlocking {
            for (rate in listOf(.75f, 1f, 1.25f, 1.5f)) {
                ReaderPlayback.playSamples(PocketVoice.RATE, sequenceOf(Unit), rate) {
                    FloatArray(PocketVoice.RATE / 3)
                }
                Log.i("SeliaSpeakQA", "pocket_playback speed=$rate")
            }
        }
        for (format in formats!!.split(',')) {
            require(format in listOf("b32", "b33", "b34"))
            val probe = context.filesDir.resolve("probe.$format")
            val root = createTempDirForPocket(context.cacheDir)
            try {
                runBlocking { verify(probe, format, root) }
            } finally {
                root.deleteRecursively()
            }
        }
    }

    private fun createTempDirForPocket(parent: File): File =
        java.nio.file.Files.createTempDirectory(parent.toPath(), "pocket").toFile()

    private suspend fun verify(probe: File, format: String, root: File) {
        val store = PocketStore(root)
        val pack = probe.inputStream().use { store.install(it, probe.name, "cs") }
        val bilingual = format != "b32"
        assertEquals(if (bilingual) listOf("cs", "en") else listOf("cs"), pack.languages)
        assertEquals(pack, PocketStore(root).list().single())
        val base = root.resolve(if (format == "b34") "blend" else "rain")
        val cs = PocketTokenizer(base.resolve("cs.spm").readBytes(), false)
        assertArrayEquals(intArrayOf(2911, 1346, 3917), cs.encode("Dobrý den."))
        assertArrayEquals(intArrayOf(2821,416,3903,85,429,236,800,107,1627,1380,39,2679,1578,3917),
            cs.encode("První kapky deště tiše dopadaly na střechu."))
        if (bilingual) {
            val en = PocketTokenizer(base.resolve("words.spm").readBytes(), true)
            assertArrayEquals(intArrayOf(1235,270,701,265,2574,292), en.encode("Can you hear the rain?"))
        }
        store.withVoice(pack) { voice ->
            assertThrows(IllegalStateException::class.java) { store.remove(pack) }
            val text = if (bilingual) "Dobrý den. Can you hear the rain?" else "Dobrý den."
            val parts = voice.prompts(text, "cs").toList()
            assertEquals(pack.languages, parts.map { it.tag })
            val long = voice.prompts("9".repeat(145) + " člověk.", "cs").toList()
            assertTrue(long.size > 1 && long.all { it.ids.size in 1..50 })
            for (part in parts) {
                val audio = voice.generate(part)
                assertTrue(audio.size in PocketVoice.RATE / 4..PocketVoice.RATE * 15)
                assertTrue(audio.all { it.isFinite() && abs(it) < 1f } && audio.any { abs(it) > .01f })
                Log.i("SeliaSpeakQA", "tts=$format lang=${part.tag} hz=${PocketVoice.RATE} samples=${audio.size}")
            }
        }
        val profile = root.resolve(pack.id).resolve("cs.npy")
        fun addSpeaker() = profile.inputStream().use { store.install(it, "Extra.npy", "cs") }
        val extra = addSpeaker()
        assertEquals(extra, addSpeaker())
        if (bilingual) {
            assertNotEquals(pack.id, extra.id)
            store.remove(pack)
            assertFalse(base.resolve("en.onnx").exists())
            assertTrue(base.resolve("cs.onnx").isFile)
            store.withVoice(extra) { voice ->
                assertTrue(voice.generate(voice.prompts("Prší.", "cs").single()).isNotEmpty())
            }
        } else assertEquals(pack, extra)
        assertEquals(extra, store.list().single())
        store.remove(extra)
        assertTrue(store.list().isEmpty())
        assertFalse(base.resolve("cs.onnx").exists())
    }
}
