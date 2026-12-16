package cz.localvoice.app

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class SpokenLineBreaksTest {
    private val notes = FieldFacts("notes", 1, "body", 0, 0, 100, 100, "", 0, 0,
        true, true, true, false, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)

    @Test fun preservesDictatedPunctuationAndReplacesOnlyTheCommand() {
        assertEquals("Ahoj,\njak se máš?\n\nMám novinky.", SpokenLineBreaks.apply(
            "Ahoj, Nový řádek, jak se máš? NOVÝ\u00a0ODSTAVEC. Mám novinky.", notes))
        assertEquals("One\n2\n\nThree", SpokenLineBreaks.apply(
            "One new line 2  New  paragraph   Three", notes))
    }

    @Test fun noPartialOrQuotedCommandsAndNoEmptyInsertion() {
        for (text in listOf("nový řádek", "new line after", "before new paragraph.", "my new liner arrives",
            "type “new line” here", "řekni „nový řádek“ prosím", "a new\nline here", "my\nnew line example")) {
            assertEquals(text, SpokenLineBreaks.apply(text, notes))
        }
    }

    @Test fun otherEditorTypesStayLiteral() {
        val raw = "before new line after"
        for (field in listOf(notes.copy(copyOnly = true), notes.copy(password = true),
            notes.copy(inputType = InputType.TYPE_CLASS_TEXT),
            notes.copy(inputType = notes.inputType or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
            notes.copy(inputType = notes.inputType or InputType.TYPE_TEXT_VARIATION_URI),
            notes.copy(inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_FLAG_MULTI_LINE))) {
            assertEquals(raw, SpokenLineBreaks.apply(raw, field))
        }
    }

    @Test fun canRecoverTheSpokenWordsEvenIfOnlyTheFormattedTextFits() {
        val raw = "first new line second"
        val draft = FieldDraft(FieldSnapshot.from(notes))
        val result = assertNotNull(draft.replacement(SpokenLineBreaks.apply(raw, notes), notes, final = true))
        draft.acknowledge(result)
        val recovered = assertIs<OriginalTranscriptRecovery.Reinsert>(draft.originalRecovery(raw, result, raw.length))
        assertEquals(raw, recovered.result.text)
        assertEquals(OriginalTranscriptRecovery.Copy(raw), draft.originalRecovery(raw, result, result.text.length))
    }
}
