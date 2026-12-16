package cz.localvoice.app

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FieldDraftTest {
    private val field = FieldFacts("notes", 1, "editor", 0, 0, 100, 100, "Before | after", 7, 7,
        true, true, true, false, InputType.TYPE_CLASS_TEXT)

    @Test fun partialUpdatesReplaceOnlyThisDictationAndFollowTheirOwnWrites() {
        val draft = FieldDraft(FieldSnapshot.from(field))
        val first = assertNotNull(draft.replacement("Meeting at five", field))
        draft.acknowledge(first)
        val second = assertNotNull(draft.replacement("Meeting at six", draft.expected.facts))
        draft.acknowledge(second)
        val reset = assertNotNull(draft.replacement("OK", draft.expected.facts))
        assertEquals("Before OK| after", reset.text)
        assertEquals(9, reset.cursor)
    }

    @Test fun userEditsOrMovingTheCursorBlockReplacementAndRollback() {
        val draft = FieldDraft(FieldSnapshot.from(field))
        draft.acknowledge(assertNotNull(draft.replacement("Hello", field)))
        val edited = draft.expected.facts.copy(text = "user changed this")
        assertNull(draft.replacement("OK", edited))
        assertFalse(draft.canRestore(edited))
        assertNull(draft.replacement("OK", draft.expected.facts.copy(selectionStart = 0, selectionEnd = 0)))
        assertTrue(draft.canRestore(draft.expected.facts))
    }

    @Test fun originalRecoveryRespectsTheCompleteFieldLengthAndCopiesOnlyDictation() {
        val current = field.copy(text = "Before selected After", selectionStart = 7, selectionEnd = 15)
        val draft = FieldDraft(FieldSnapshot.from(current))
        val original = "Write exactly the words cancel the appointment."
        val edited = "cancel the appointment"
        val inserted = assertNotNull(draft.replacement(edited, current, final = true))
        draft.acknowledge(inserted)
        val full = assertNotNull(draft.replacement(original, draft.expected.facts, final = true))

        assertEquals(OriginalTranscriptRecovery.Reinsert(full, original),
            draft.originalRecovery(original, inserted, full.text.length))
        assertEquals(OriginalTranscriptRecovery.Copy(original), draft.originalRecovery(original, inserted, full.text.length - 1))
        assertNull(draft.originalRecovery(edited, inserted, full.text.length))
        assertNull(draft.originalRecovery(" ", inserted, full.text.length))
    }

    @Test fun dictationAtAWordBoundaryKeepsTheExistingSuffixSeparateAcrossRevisions() {
        val prefix = "Draft prefix. "
        val current = field.copy(text = prefix + "Draft suffix.", selectionStart = prefix.length, selectionEnd = prefix.length)
        val draft = FieldDraft(FieldSnapshot.from(current))
        val partial = assertNotNull(draft.replacement("Termín,", current))
        assertEquals("Draft prefix. Termín, Draft suffix.", partial.text)
        assertEquals(prefix.length + "Termín,".length, partial.cursor)
        draft.acknowledge(partial)

        val final = assertNotNull(draft.replacement("Hotovo.", draft.expected.facts, final = true))
        assertEquals("Draft prefix. Hotovo. Draft suffix.", final.text)
        assertEquals(prefix.length + "Hotovo.".length, final.cursor)
    }

    @Test fun dictationKeepsLiteralWordInteriorsAndClosingPunctuation() {
        for ((original, expected) in listOf(
            "Ab" to "AOKb",
            "[]" to "[OK]",
            "A 界" to "A OK界",
        )) {
            val caret = if (original == "A 界") 2 else 1
            val current = field.copy(text = original, selectionStart = caret, selectionEnd = caret)
            val draft = FieldDraft(FieldSnapshot.from(current))
            assertEquals(expected, draft.replacement("OK", current, final = true)?.text)
            assertEquals(original, draft.replacement("", current, final = true)?.text)
        }
    }

    @Test fun dictatingJustBeforeWhitespaceSeparatesThePreviousWordAndPreservesTheSuffix() {
        val prefix = "Zítra v útery\u0301"
        for (suffix in listOf(" bude teplo", "\nDalší věta", "  dvě mezery")) {
            val current = field.copy(text = prefix + suffix, selectionStart = prefix.length, selectionEnd = prefix.length)
            val draft = FieldDraft(FieldSnapshot.from(current))
            val partial = assertNotNull(draft.replacement("ráno", current))
            assertEquals("$prefix ráno$suffix", partial.text)
            assertEquals(prefix.length + 5, partial.cursor)
            assertTrue(draft.previewExceedsLengthLimit("ráno", partial.text.length - 1))
            draft.acknowledge(partial)
            val revised = assertNotNull(draft.replacement("večer", draft.expected.facts, final = true))
            assertEquals("$prefix večer$suffix", revised.text)
            assertEquals(prefix.length + 6, revised.cursor)
        }
        val literal = field.copy(text = "A B", selectionStart = 1, selectionEnd = 1)
        assertEquals("A OK B", FieldDraft(FieldSnapshot.from(literal)).replacement("OK", literal)?.text)
        val uri = literal.copy(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        assertEquals("AOK B", FieldDraft(FieldSnapshot.from(uri)).replacement("OK", uri)?.text)
    }

    @Test fun previewLengthIncludesTheSeparatorBeforeAnExistingWord() {
        val prefix = "X".repeat(MAX_FIELD_CHARS - 4) + " "
        val current = field.copy(text = prefix + "B", selectionStart = prefix.length, selectionEnd = prefix.length)
        val draft = FieldDraft(FieldSnapshot.from(current))

        assertFalse(draft.previewExceedsLengthLimit("A", editorLimit = -1))
        assertEquals(MAX_FIELD_CHARS, draft.replacement("A", current)?.text?.length)
        assertTrue(draft.previewExceedsLengthLimit("AB", editorLimit = -1))
        assertTrue(draft.previewExceedsLengthLimit("A", editorLimit = MAX_FIELD_CHARS - 1))
    }

    @Test fun anOverlongCorrectionUsesTheLatestTranscriptIfItFits() {
        val original = field.copy(text = "Before After")
        val draft = FieldDraft(FieldSnapshot.from(original))
        val edited = "Please call Ana"
        val transcript = "call Ana"

        assertEquals(edited, draft.previewWithinLimit(edited, transcript, editorLimit = 28))
        assertEquals(transcript, draft.previewWithinLimit(edited, transcript, editorLimit = 21))
        assertNull(draft.previewWithinLimit(edited, transcript, editorLimit = 20))
    }

    @Test fun successiveDictationsSeparateWordsAndSentencesWithoutAccumulatingSpaces() {
        val empty = field.copy(text = "", selectionStart = 0, selectionEnd = 0)
        for (opening in listOf("Hotovo.", "později", "Počkejte,", "Seznam:", "Nejdřív zavolám;")) {
            val first = FieldDraft(FieldSnapshot.from(empty))
            first.acknowledge(assertNotNull(first.replacement(opening, empty, final = true)))
            val second = FieldDraft(first.expected)
            val provisional = assertNotNull(second.replacement("ráno", second.original.facts))
            assertEquals("$opening ráno", provisional.text)
            assertTrue(second.previewExceedsLengthLimit("ráno", editorLimit = opening.length + "ráno".length))
            second.acknowledge(provisional)
            val revised = assertNotNull(second.replacement("ráno zavolám", second.expected.facts, final = true))
            assertEquals("$opening ráno zavolám", revised.text)
            assertEquals(revised.text.length, revised.cursor)
        }
    }

    @Test fun separateWordsWithCombiningMarksWithoutChangingTheirText() {
        val following = field.copy(text = "Before After")
        for (word in listOf("úterý", "útery\u0301", "u\u0308\u0301")) {
            val atEnd = field.copy(text = word, selectionStart = word.length, selectionEnd = word.length)
            val append = FieldDraft(FieldSnapshot.from(atEnd))
            val appended = assertNotNull(append.replacement("ráno", atEnd, final = true))
            assertEquals("$word ráno", appended.text)
            assertEquals(appended.text.length, appended.cursor)
            assertTrue(append.previewExceedsLengthLimit("ráno", editorLimit = appended.text.length - 1))

            val insert = FieldDraft(FieldSnapshot.from(following))
            val inserted = assertNotNull(insert.replacement(word, following))
            assertEquals("Before $word After", inserted.text)
            assertEquals(following.selectionStart + word.length, inserted.cursor)
            assertTrue(insert.previewExceedsLengthLimit(word, editorLimit = inserted.text.length - 1))
        }
    }

    @Test fun aSentenceSeparatorDoesNotChangeLiteralInputOrExistingSpaces() {
        val original = field.copy(text = "www.", selectionStart = 4, selectionEnd = 4)
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)) {
            val literal = original.copy(inputType = InputType.TYPE_CLASS_TEXT or variation)
            assertEquals("www.example", FieldDraft(FieldSnapshot.from(literal)).replacement("example", literal)?.text)
            val name = literal.copy(text = "john")
            assertEquals("johnsmith", FieldDraft(FieldSnapshot.from(name)).replacement("smith", name)?.text)
        }
        val word = original.copy(text = "john")
        assertEquals("john!", FieldDraft(FieldSnapshot.from(word)).replacement("!", word)?.text)
        val spaced = field.copy(text = "Hotovo. ", selectionStart = 8, selectionEnd = 8)
        assertEquals("Hotovo. Next", FieldDraft(FieldSnapshot.from(spaced)).replacement("Next", spaced)?.text)
    }

    @Test fun insertingBeforeAnAddressKeepsTheCharactersContiguousAtTheLengthLimit() {
        for ((variation, suffix, prefix) in listOf(
            Triple(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, "smith@example.org", "john."),
            Triple(InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, "smith@example.org", "john."),
            Triple(InputType.TYPE_TEXT_VARIATION_URI, "example.org", "https://www."),
        )) {
            val current = field.copy(text = suffix, selectionStart = 0, selectionEnd = 0,
                inputType = InputType.TYPE_CLASS_TEXT or variation)
            val draft = FieldDraft(FieldSnapshot.from(current))
            val expected = prefix + suffix
            assertEquals(expected, draft.replacement(prefix, current)?.text)
            assertEquals(prefix.length, draft.replacement(prefix, current, final = true)?.cursor)
            assertEquals(prefix, draft.previewWithinLimit(prefix, fallback = null, editorLimit = expected.length))
            assertNull(draft.previewWithinLimit(prefix, fallback = null, editorLimit = expected.length - 1))
        }
    }

    @Test fun existingSelectionIsNeverOverwrittenByInterimText() {
        val selected = field.copy(selectionEnd = 8)
        val draft = FieldDraft(FieldSnapshot.from(selected))
        assertNull(draft.replacement("OK", selected))
        assertNull(draft.replacement("", selected, final = true))
        val result = assertNotNull(draft.replacement("OK", selected, final = true))
        assertEquals("Before OK after", result.text)
        draft.acknowledge(result)
        assertTrue(draft.canRestore(draft.expected.facts))
    }

    @Test fun fieldGrowthKeepsOwnershipButAUserEditStillBlocksUpdates() {
        val draft = FieldDraft(FieldSnapshot.from(field))
        draft.acknowledge(assertNotNull(draft.replacement("A longer dictation", field)))
        val resized = draft.expected.facts.copy(top = 20, bottom = 200)
        assertNotNull(draft.replacement("OK", resized))
        assertTrue(draft.canRestore(resized))
        assertNull(draft.replacement("OK", resized.copy(text = "User edited this")))
    }

    @Test fun observedTextOnlyWriteCanBeRestoredWithoutClaimingAnUnobservedCursor() {
        val draft = FieldDraft(FieldSnapshot.from(field))
        val result = assertNotNull(draft.replacement("Hello", field))
        val observed = field.copy(text = result.text, selectionStart = 1, selectionEnd = 3)
        for (changed in listOf(
            observed.copy(text = "Manually edited"),
            observed.copy(viewId = "another field"),
            observed.copy(password = true),
        )) assertFalse(draft.acknowledgeTextWrite(result.text, changed))
        assertEquals(field, draft.expected.facts)

        assertTrue(draft.acknowledgeTextWrite(result.text, observed))
        assertTrue(draft.canRestore(observed))
        assertFalse(draft.canRestore(observed.copy(selectionStart = 0, selectionEnd = 0)))
        assertFalse(draft.canRestore(observed.copy(text = "User edited after the write")))
    }
}
