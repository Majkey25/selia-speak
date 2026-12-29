package cz.localvoice.app

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PocketStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun profile(frames: Int = 1, type: String = "<f4", value: Float = .8f): ByteArray {
        val fields = "{'descr': '$type', 'fortran_order': False, 'shape': (1, $frames, 1024), }"
        return ByteBuffer.allocate(128 + frames * 4096).order(ByteOrder.LITTLE_ENDIAN)
            .put(0x93.toByte()).put("NUMPY\u0001\u0000".toByteArray()).putShort(118)
            .put((fields.padEnd(117) + "\n").toByteArray()).putFloat(value).array()
    }

    @Test fun validatesTheProfileBeforePassingValuesToNativeCode() {
        assertEquals(1024, pocketProfile(profile()).size)
        assertEquals(.8f, pocketProfile(profile(252))[0], 0f)
        for (invalid in listOf(
            profile(253), profile().dropLast(1).toByteArray(), profile() + 1.toByte(),
            profile(type = "|O"), profile(type = ">f4"), profile(value = Float.NaN),
            profile(value = 0f), profile(value = Float.POSITIVE_INFINITY), profile(value = -101f),
            profile().also { it[8] = -1; it[9] = -1 },
        )) assertThrows(IllegalArgumentException::class.java) { pocketProfile(invalid) }
    }

    private fun zip(vararg names: String): ByteArray = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { zip ->
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(profile())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    @Test fun rejectsIncompleteForeignDuplicateAndChangedPacksWithoutPublishingFiles() {
        val root = folder.newFolder()
        val store = PocketStore(root)
        val duplicate = zip("voice.npy", "other.npy").toString(Charsets.ISO_8859_1)
            .replace("other.npy", "voice.npy").toByteArray(Charsets.ISO_8859_1)
        for (bytes in listOf(
            zip("../voice.npy"), zip("voice.npy"), zip("unknown"), duplicate,
            zip("cs.spm", "words.spm", "cs.onnx", "voice.npy"),
            zip("cs.spm", "words.spm", "cs.onnx", "voice.npy", "en.onnx", "english.npy", "shared.bin"),
        )) {
            assertThrows(IllegalArgumentException::class.java) { store.install(bytes.inputStream(), "test", "cs") }
            assertTrue(root.listFiles()!!.isEmpty())
            assertFalse(folder.root.resolve("voice.npy").exists())
        }
    }

    @Test fun interruptedImportReleasesTheLeaseAndPreservesExistingProfiles() {
        val root = folder.newFolder()
        val dir = root.resolve("pocket-" + "0".repeat(32))
        assertTrue(dir.mkdir())
        dir.resolve("name").writeText("Existing")
        dir.resolve("cs.npy").writeBytes(profile())
        val store = PocketStore(root)
        val old = store.list().single()
        val input = zip("voice.npy")
        try {
            Thread.currentThread().interrupt()
            assertThrows(CancellationException::class.java) { store.install(input.inputStream(), "fake", "cs") }
        } finally {
            Thread.interrupted()
        }
        assertThrows(MissingPocketModel::class.java) { store.install(profile().inputStream(), "test", "cs") }
        assertEquals(old, store.list().single())
        assertFalse(root.resolve("import").exists())
    }

    @Test fun sharesOnlyBoundedSpansAndKeepsTheOriginalWhenAnOffsetIsWrong() {
        val graph = folder.newFile()
        val common = folder.newFile()
        common.writeText("wxyz")
        fun span(n: Int, m: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(n).putInt(m).array()
        graph.writeBytes(span(1, 2) + "a".toByteArray() + span(0, 2) + "b".toByteArray())
        restorePocketGraph(graph, common)
        assertEquals("awxyzb", graph.readText())
        for (bad in listOf(span(0, 5), span(-1, 2), span(1, 2), span(0, 0), span(0, 3))) {
            graph.writeBytes(bad)
            assertThrows(IllegalArgumentException::class.java) { restorePocketGraph(graph, common) }
            assertArrayEquals(bad, graph.readBytes())
        }
    }

    @Test fun speaksNumbersWithoutDroppingLeadingZeroes() {
        assertEquals("Rok dva tisíce dvacet šest.", pocketNumbers("Rok 2026.", "cs"))
        assertEquals("nula dva jedna", pocketNumbers("021", "cs"))
        assertEquals("one hundred twenty five", pocketNumbers("125", "en"))
        assertEquals("nine zero one two three four five", pocketNumbers("9012345", "en"))
    }

    @Test fun speaksCzechAndEnglishAmountsDatesAndDecimals() {
        for ((written, spoken) in mapOf(
            "10 000 Kč" to "deset tisíc Kč",
            "12\u00a0500 lidí" to "dvanáct tisíc pět set lidí",
            "777 123 456" to "sedm sedm sedm jedna dva tři čtyři pět šest",
            "Dne 15. 3. 2026" to "Dne patnáctého března dva tisíce dvacet šest",
            "25. prosince" to "dvacátého pátého prosince",
            "3,5 % a 0,25" to "tři celé pět procent a nula celá dvacet pět",
            "V bodě 1. Pak 2." to "V bodě jedna. Pak dva.",
            "verze 1.1.0" to "verze jedna.jedna.nula",
            "Android 8.1." to "Android osm.jedna.",
            "Body 1. 2. a 3. jsou" to "Body jedna. dva. a tři. jsou",
            "15.\u00a03.\u00a02026 a 05.03.2026" to
                "patnáctého března dva tisíce dvacet šest a pátého března dva tisíce dvacet šest",
            "15. 3. v Brně" to "patnáctého března v Brně",
            "Inflace byla 3,5, pak 4,5." to "Inflace byla tři celé pět, pak čtyři celé pět.",
            "body 1,2,3" to "body jedna,dva,tři",
            "2 500 000 Kč a 1 000 000" to "dva miliony pět set tisíc Kč a milion",
            "0800 123 456" to "nula osm nula nula sto dvacet tři čtyři sta padesát šest",
        )) assertEquals(spoken, pocketNumbers(written, "cs").replace(Regex(" +"), " "))
        for ((written, spoken) in mapOf(
            "10,000 people" to "ten thousand people",
            "2.5 percent" to "two point five percent",
            "It rose 2.5." to "It rose two point five.",
            "12,000,000 users" to "twelve million users",
            "150,000,000" to "one hundred fifty million",
            "1,200,000,000" to "one billion two hundred million",
            "1,000.50" to "one thousand point fifty",
            "1,000%" to "one thousand percent",
            "2,003,000,007" to "two billion three million seven",
            "Rooms 1, 2" to "Rooms one, two",
        )) assertEquals(spoken, pocketNumbers(written, "en"))
    }

    @Test fun keepsDatesTitlesAndAbbreviationsInsideOneSentence() {
        assertEquals(listOf("Přijde Dr. Novák, např. v úterý 15. 3. 2026.", "Pak odejde.", "Fakt?", "Ano."),
            pocketSentences("Přijde Dr. Novák, např. v úterý 15. 3. 2026. Pak odejde. Fakt?\nAno."))
    }

    @Test fun silenceAndNonFiniteOutputCannotReachPlayback() {
        val audio = FloatArray(24000)
        assertNull(pocketAudio(audio, audio.size))
        audio.fill(2f, 6000, 9000)
        val clip = pocketAudio(audio, audio.size)!!
        assertTrue(clip.size < audio.size)
        assertTrue(clip.max() in .01f..0.9f)
        audio[8000] = Float.NaN
        assertNull(pocketAudio(audio, audio.size))
    }
}
