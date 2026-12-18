package cz.localvoice.app

import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class LocalVoicesCatalogTest {
    @Test
    fun pocketDownloadsShareOneGraphPerLanguageWithoutIncludingTheVoiceEncoder() {
        val cs = requireNotNull(PocketCatalog.forLanguage("cs"))
        val en = requireNotNull(PocketCatalog.forLanguage("en"))
        assertEquals(174_113_496L, cs.bytes)
        assertEquals(178_646_736L, en.bytes)
        assertEquals(1, cs.speakers.size)
        assertEquals(5, en.speakers.distinct().size)
        assertEquals(null, PocketCatalog.forLanguage("de"))
        assertEquals(listOf(cs, en) + LocalVoices.all, LocalVoices.downloadable)
        for (spec in PocketCatalog.specs) {
            assertEquals(listOf("model.onnx", "assets.json"), spec.files.map { it.path })
            assertTrue(spec.files.all { it.url == spec.pack.source.replace("/tree/", "/resolve/") + "/" + it.path })
            assertTrue(!spec.pack.isImported && PocketCatalog.contains(spec.pack))
        }
    }

    private val supertonic = LocalVoices.all.single { it.id == LocalVoicesCatalog.SUPERTONIC_3_ID }
    private val kokoro = LocalVoices.all.single { it.id == LocalVoicesCatalog.KOKORO_ID }

    @Test
    fun packsMatchTheVerifiedReleaseArchives() {
        assertEquals(listOf(supertonic, kokoro), LocalVoices.all)
        assertEquals(145_310_775, supertonic.bytes)
        assertEquals(162_772_831, kokoro.bytes)
        assertEquals(8, LocalVoicesCatalog.spec(supertonic).files.size)
        // 5 model files plus every espeak-ng-data file in the archive.
        assertEquals(360, LocalVoicesCatalog.spec(kokoro).files.size)
    }

    @Test
    fun speakersMatchTheNativeVoiceTables() {
        assertEquals(10, supertonic.speakers.size)
        assertEquals(54, kokoro.speakers.size)
        assertEquals("af_alloy", kokoro.speakers[0])
        assertEquals("zm_yunyang", kokoro.speakers[52])
        assertEquals("em_santa", kokoro.speakers[53])
        LocalVoices.all.forEach { assertEquals(it.speakers.distinct(), it.speakers) }
    }

    @Test
    fun languagesAreCanonicalLanguageTags() {
        assertTrue("cs" in supertonic.languages && "en" in supertonic.languages)
        assertEquals(31, supertonic.languages.size)
        assertEquals(listOf("en-US", "en-GB", "es", "fr", "hi", "it", "pt-BR", "zh"), kokoro.languages)
        LocalVoices.all.flatMap { it.languages }.forEach { tag ->
            assertEquals(tag, Locale.forLanguageTag(tag).toLanguageTag())
        }
        assertEquals("cmn", LocalVoicesCatalog.spec(kokoro).engineLanguages["zh"])
    }

    @Test
    fun everyFileComesFromAPinnedHttpsRevision() {
        val pinned = Regex("https://huggingface\\.co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/.+")
        (LocalVoicesCatalog.specs + PocketCatalog.specs).flatMap { it.files }.forEach { file ->
            assertTrue(file.url.matches(pinned), file.url)
            assertTrue(LocalVoiceStore.isSafePath(file.path), file.path)
        }
        LocalVoices.all.forEach {
            assertTrue(it.source.startsWith("https://huggingface.co/") && it.licenseUrl.startsWith("https://"))
            assertTrue(it.license.isNotBlank())
        }
    }

    @Test
    fun kokoroShipsTheFilesSherpaValidates() {
        val paths = LocalVoicesCatalog.spec(kokoro).files.map { it.path }.toSet()
        listOf("phontab", "phonindex", "phondata", "intonations", "en_dict", "cmn_dict", "lang/gmw/en-US", "lang/roa/pt-BR")
            .forEach { assertTrue("espeak-ng-data/$it" in paths, it) }
        assertTrue(paths.containsAll(listOf("model.int8.onnx", "voices.bin", "tokens.txt", "lexicon-zh.txt", "LICENSE")))
        val supertonicPaths = LocalVoicesCatalog.spec(supertonic).files.map { it.path }
        assertTrue(supertonicPaths.containsAll(listOf("tts.json", "unicode_indexer.bin", "voice.bin", "LICENSE")))
    }

    @Test
    fun manifestPathsAreUrlEncodedPerSegment() {
        assertEquals("espeak-ng-data/voices/%21v/Mr%20serious", LocalVoicesCatalog.encodePath("espeak-ng-data/voices/!v/Mr serious"))
        assertEquals("a/%C3%A9-_.~", LocalVoicesCatalog.encodePath("a/é-_.~"))
        val file = LocalVoicesCatalog.spec(kokoro).files.single { it.path.endsWith("Mr serious") }
        assertTrue(file.url.endsWith("/espeak-ng-data/voices/%21v/Mr%20serious"))
    }
}
