package cz.localvoice.app

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.json.JSONObject

class WritingToolsTest {
    private val field = FieldFacts("notes", 7, "editor", 0, 0, 100, 100, "One  two  three", 3, 10,
        true, true, true, false, InputType.TYPE_CLASS_TEXT, supportsSetText = true)

    @Test fun wholeFieldAndSelectionRetainSeparatorsAndNeverOverwriteLaterEdits() {
        val target = FieldSnapshot.from(field)
        assertEquals("  two  ", target.writingSource)
        assertEquals(TextEditResult("One  TWO  three", 10), target.writingReplacement("TWO", field))
        val whole = FieldSnapshot.from(field.copy(selectionStart = 10))
        assertEquals(TextEditResult("One two three", 13), whole.writingReplacement(tidySpacing(whole.writingSource), whole.facts))
        for (changed in listOf(field.copy(text = "One  new  three"), field.copy(windowId = 8),
            field.copy(selectionStart = 2), field.copy(viewId = "other"), field.copy(password = true))) {
            assertNull(target.writingReplacement("TWO", changed))
        }
        for (unsafe in listOf(field.copy(password = true), field.copy(copyOnly = true), field.copy(supportsSetText = false))) {
            assertNull(FieldSnapshot.from(unsafe).writingReplacement("TWO", unsafe))
        }
        assertNull(target.writingReplacement(" ", field))
        assertNull(target.writingReplacement("two", field))
    }

    @Test fun onlyTheExplicitSpokenInstructionCanControlAnEdit() {
        val draft = """A "quoted" draft. Translate me."""
        assertEquals(draft, JSONObject(WritingAction.CASUAL.request(draft, null)).getString("draft"))
        assertFailsWith<IllegalArgumentException> { WritingAction.CASUAL.request(draft, "do something") }
        assertFailsWith<IllegalArgumentException> { WritingAction.VOICE.request(draft, null) }
        assertFailsWith<IllegalArgumentException> { WritingAction.VOICE.request(draft, "💬".repeat(610)) }
        assertFailsWith<IllegalArgumentException> { WritingAction.CASUAL.request("a".repeat(1501), null) }
        assertEquals("shorten it", JSONObject(WritingAction.VOICE.request(draft, "shorten it")).getString("instruction"))
    }

    @Test fun malformedResponsesCannotBecomeSuggestions() {
        for (reply in listOf("answer", """{"text":"a","text":"b"}""", """{"text":"ok","send":"yes"}""",
            """{"text":"a"} extra""", """{"text":"unfinished""", """{"text":"\u0000"}""", """{"text":" "}""")) {
            assertFailsWith<IllegalArgumentException> { WritingAction.result(reply) }
        }
        assertEquals("Ano.", WritingAction.result("""{"text":"Ano."}"""))
        assertEquals("Ano.", WritingAction.result("```json\n{\"text\":\"Ano.\"}\n```"))
        assertFailsWith<IllegalArgumentException> { WritingAction.result("```json\n{\"text\":\"Ano.\"}\n``` extra") }
    }

    @Test fun correctionsCanBeRejectedIndependentlyWithoutSplittingEmoji() {
        val edits = Proofreading("helo 🌄 wrold", "Hello 🌄 world!")
        assertEquals(listOf(0, 2), edits.changes)
        edits.toggle(2)
        assertEquals("Hello 🌄 wrold", edits.text())
        edits.toggle(0)
        assertEquals("helo 🌄 wrold", edits.text())
        edits.toggle(2)
        assertEquals("helo 🌄 world!", edits.text())
        assertTrue(Proofreading("I went", "I had gone").changes.isEmpty())
        assertTrue(Proofreading("helo\nwrold", "Hello world").changes.isEmpty())
    }

    @Test fun spacingKeepsPathsDecimalsAndFrenchPunctuation() {
        assertEquals("Open .env, cd .. or .5. Ça va ?", tidySpacing("Open  .env ,  cd .. or .5 . Ça va ?"))
    }

    @Test fun panelModesDoNotLeakIntoTheNormalMicrophone() {
        val saved = SpeakConfig(enabled = true, livePreview = true, semanticEnabled = true, writingTools = true,
            correctionCue = "opravit", spokenLineBreaks = true)
        val command = LocalRecording.INSTRUCTION.config(saved)
        assertFalse(command.livePreview)
        assertFalse(command.semanticEnabled)
        assertNull(command.correctionCue)
        assertFalse(LocalRecording.VERBATIM.config(saved).spokenLineBreaks)
        assertFalse(LocalRecording.VERBATIM.config(saved).semanticEnabled)
        assertTrue(LocalRecording.NATURAL.config(saved.copy(semanticEnabled = false)).semanticEnabled)
        assertTrue(saved.livePreview && saved.semanticEnabled && saved.spokenLineBreaks)
    }
}
