package cz.localvoice.app

import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class LocalVoicesTextTest {
    @Test
    fun sentencesNeedPunctuationFollowedBySpace() {
        assertEquals(
            listOf("Hello world.", "Pi is 3.14!", "Je 1.5.", "ledna?", "\"Yes.\"", "Done"),
            LocalVoiceText.sentences("Hello   world. Pi is 3.14! Je 1.5. ledna?  \"Yes.\"\n\nDone"),
        )
    }

    @Test
    fun wideEndMarksSplitWithoutSpaces() {
        assertEquals(listOf("你好。", "世界！", "abc"), LocalVoiceText.sentences("你好。世界！abc"))
    }

    @Test
    fun chunksPackWholeSentencesUpToTheLimit() {
        assertEquals(listOf("One. Two.", "Three four."), LocalVoiceText.chunks("One. Two. Three four.", 11))
        assertEquals(listOf("One. Two. Three four."), LocalVoiceText.chunks("One.\nTwo.  Three four.", 300))
        // Packing rejoins a date that the sentence splitter separated.
        assertEquals(listOf("Je 1. ledna."), LocalVoiceText.chunks("Je 1. ledna.", 300))
        assertTrue(LocalVoiceText.chunks(" \n\t ", 300).isEmpty())
    }

    @Test
    fun longSentencesBreakAtSpacesAndNeverSplitSurrogatePairs() {
        assertEquals(listOf("aaaa", "bbbb", "cc"), LocalVoiceText.chunks("aaaa bbbb cc", 5))
        assertEquals(listOf("abcde", "fgh"), LocalVoiceText.chunks("abcdefgh", 5))
        assertEquals(listOf("😀", "😀", "😀"), LocalVoiceText.chunks("😀😀😀", 3))
        val text = "slovo ".repeat(200).trim()
        val chunks = LocalVoiceText.chunks(text, 300)
        assertTrue(chunks.all { it.length <= 300 })
        assertEquals(text, chunks.joinToString(" "))
    }

    @Test
    fun denseLanguagesUseShorterChunks() {
        assertEquals(120, LocalVoiceText.maxChunkLength("ja"))
        assertEquals(120, LocalVoiceText.maxChunkLength("zh"))
        assertEquals(300, LocalVoiceText.maxChunkLength("cs"))
        assertEquals(300, LocalVoiceText.maxChunkLength("en-US"))
    }

    @Test
    fun languagesResolveExactlyThenByPrimarySubtag() {
        val kokoro = listOf("en-US", "en-GB", "pt-BR", "zh")
        assertEquals("en-GB", LocalVoiceText.resolveLanguage(kokoro, "en_gb"))
        assertEquals("en-US", LocalVoiceText.resolveLanguage(kokoro, "en"))
        assertEquals("en-US", LocalVoiceText.resolveLanguage(kokoro, "en-AU"))
        assertEquals("pt-BR", LocalVoiceText.resolveLanguage(kokoro, "pt"))
        assertEquals("zh", LocalVoiceText.resolveLanguage(kokoro, "zh-Hans-CN"))
        assertNull(LocalVoiceText.resolveLanguage(kokoro, "cs"))
        assertNull(LocalVoiceText.resolveLanguage(kokoro, " "))
        assertEquals("cs", LocalVoiceText.resolveLanguage(listOf("en", "cs"), "cs-CZ"))
    }

    @Test
    fun joinInsertsPauses() {
        assertContentEquals(floatArrayOf(), LocalVoiceText.join(emptyList(), 2))
        assertContentEquals(
            floatArrayOf(1f, 0f, 0f, 2f, 3f),
            LocalVoiceText.join(listOf(floatArrayOf(1f), floatArrayOf(2f, 3f)), 2),
        )
    }
}
