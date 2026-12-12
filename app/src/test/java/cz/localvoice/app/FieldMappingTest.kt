package cz.localvoice.app

import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAccessibilityNodeInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class FieldMappingTest {
    private fun editableNode(editor: EditText? = null): AccessibilityNodeInfo =
        (if (editor == null) AccessibilityNodeInfo.obtain() else AccessibilityNodeInfo.obtain(editor)).apply {
            packageName = "notes"
            isEditable = true
            isEnabled = true
            isVisibleToUser = true
            inputType = InputType.TYPE_CLASS_TEXT
        }

    @Test fun unchangedPlatformSelectionStillAllowsInsertionAndRestoration() {
        val service = VoiceAccessibilityService()
        val editor = EditText(RuntimeEnvironment.getApplication()).apply { hint = "Message" }
        val node = editableNode(editor)
        shadowOf(node).setRefreshReturnValue(true)
        shadowOf(node).setOnPerformActionListener { action, arguments ->
            val applied = editor.performAccessibilityAction(action, arguments)
            val empty = editor.text.isEmpty()
            node.text = if (empty) editor.hint else editor.text.toString()
            node.isShowingHintText = empty
            node.setTextSelection(if (empty) -1 else editor.selectionStart, if (empty) -1 else editor.selectionEnd)
            applied
        }

        assertTrue(service.setField(node, "Hello", 5, 5, emptySet()))
        assertEquals("Hello", editor.text.toString())
        assertEquals(5, editor.selectionStart)
        assertTrue(service.setField(node, "Hello there", 11, 11, emptySet()))
        assertEquals("Hello there", editor.text.toString())
        assertTrue(service.setField(node, "Hello", 5, 5, emptySet()))
        assertTrue(service.setField(node, "", 0, 0, emptySet()))
        assertEquals("", editor.text.toString())
        assertEquals(0, editor.selectionStart)
    }

    @Test fun writingReportsTextOrCursorFailureAndKeepsTheActualResult() {
        val service = VoiceAccessibilityService()
        val node = editableNode().apply {
            text = "Before"
            setTextSelection(2, 2)
        }
        val draft = FieldDraft(FieldSnapshot.from(with(service) { assertNotNull(node.toFacts(emptySet())) }))
        shadowOf(node).setRefreshReturnValue(true)
        var allowText = true
        var allowSelection = false
        shadowOf(node).setOnPerformActionListener { action, arguments ->
            when (action) {
                AccessibilityNodeInfo.ACTION_SET_TEXT -> if (allowText) {
                    node.text = arguments.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
                    node.setTextSelection(1, 3)
                    true
                } else false
                AccessibilityNodeInfo.ACTION_SET_SELECTION -> if (allowSelection) {
                    node.setTextSelection(
                        arguments.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT),
                        arguments.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT),
                    )
                    true
                } else false
                else -> false
            }
        }
        assertFalse(service.setField(node, "Written text", 3, 3, emptySet(), draft))
        assertEquals("Written text", node.text.toString())
        val observed = with(service) { assertNotNull(node.toFacts(emptySet())) }
        assertEquals(1, observed.selectionStart)
        assertTrue(draft.canRestore(observed))
        node.setTextSelection(3, 3)
        assertFalse(draft.canRestore(with(service) { assertNotNull(node.toFacts(emptySet())) }))
        allowSelection = true
        assertTrue(service.setField(node, "Restored", 2, 4, emptySet()))
        assertEquals("Restored", node.text.toString())
        assertEquals(2, node.textSelectionStart)
        assertEquals(4, node.textSelectionEnd)
        allowText = false
        assertFalse(service.setField(node, "Rejected", 0, 0, emptySet(), draft))
        assertEquals("Written text", draft.expected.facts.text)
        assertEquals("Restored", node.text.toString())
        assertEquals(2, node.textSelectionStart)
    }

    @Test fun failedSelectionRequiresMatchingTextAndFreshKnownCursorMetadata() {
        val service = VoiceAccessibilityService()
        val node = editableNode().apply {
            text = "Other"
            setTextSelection(5, 5)
        }
        shadowOf(node).setRefreshReturnValue(true)
        shadowOf(node).setOnPerformActionListener { action, _ -> action == AccessibilityNodeInfo.ACTION_SET_TEXT }
        assertFalse(service.setField(node, "Hello", 5, 5, emptySet()))
        node.text = "Hello"
        node.setTextSelection(-1, -1)
        assertFalse(service.setField(node, "Hello", 5, 5, emptySet()))
        node.setTextSelection(5, 5)
        shadowOf(node).setRefreshReturnValue(false)
        assertFalse(service.setField(node, "Hello", 5, 5, emptySet()))
    }

    @Test fun unknownSelectionInAnExistingDraftPreventsAnyWrite() {
        val service = VoiceAccessibilityService()
        val node = editableNode().apply { text = "Before" }
        shadowOf(node).setRefreshReturnValue(true)
        shadowOf(node).setOnPerformActionListener { _, arguments ->
            node.text = arguments.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
            true
        }
        for ((start, end) in listOf(-1 to -1, 2 to -1, 8 to 8)) {
            node.setTextSelection(start, end)
            assertFalse(service.setField(node, "Before Hello", 12, 12, emptySet()))
            assertEquals("Before", node.text.toString(), "An unknown selection must prevent ACTION_SET_TEXT")
        }
    }

    @Test fun composeFieldsWithoutACaretAppendToTheirText() {
        val service = VoiceAccessibilityService()
        // Selia Weather's Compose field on the Huawei: EditText class, TYPE_NULL and no caret, even after a write.
        val node = editableNode().apply {
            inputType = InputType.TYPE_NULL
            className = "android.widget.EditText"
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
            text = "Before"
            setTextSelection(-1, -1)
        }
        shadowOf(node).setRefreshReturnValue(true)
        shadowOf(node).setOnPerformActionListener { _, arguments ->
            node.text = arguments.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE)
            true
        }
        val facts = with(service) { assertNotNull(node.toFacts(emptySet())) }
        assertEquals(6, facts.selectionStart)
        assertEquals(6, facts.selectionEnd)
        assertTrue(service.setField(node, "Before Hello", 12, 12, emptySet()))
        assertEquals("Before Hello", node.text.toString())
    }

    @Test fun anEmptySnapshotWithACaretInUnreportedTextCannotReplaceTheDocument() {
        val service = VoiceAccessibilityService()
        val node = editableNode()
        shadowOf(node).setRefreshReturnValue(true)
        var actions = 0
        shadowOf(node).setOnPerformActionListener { _, _ -> actions++; false }
        for (missing in listOf(null, "")) {
            node.text = missing
            for ((start, end) in listOf(4 to 4, 0 to 4, 4 to -1)) {
                node.setTextSelection(start, end)
                assertFalse(service.setField(node, "Hello", 5, 5, emptySet()))
            }
        }
        assertEquals(0, actions, "An inaccessible document must not be overwritten as an empty editor")
        node.setTextSelection(-1, -1)
        assertEquals(0, with(service) { node.toFacts(emptySet())?.selectionStart })
    }

    @Test fun dictationDoesNotSplitEmojiAtEitherEndOfASelection() {
        val service = VoiceAccessibilityService()
        val node = editableNode().apply { text = "A🙂B" }
        fun replacement(start: Int, end: Int): TextEditResult? {
            node.setTextSelection(start, end)
            val facts = with(service) { assertNotNull(node.toFacts(emptySet())) }
            return FieldDraft(FieldSnapshot.from(facts)).replacement("x", facts, final = true)
        }
        assertNull(replacement(2, 2))
        assertNull(replacement(1, 2))
        assertNull(replacement(3, 2))
        assertEquals("AxB", replacement(1, 3)?.text)
        assertEquals("A🙂xB", replacement(3, 3)?.text)
    }

    @Test fun delayedEditorWritesWaitForTheOriginalOrRequestedStateAndSetTheCursorOnce() {
        val service = VoiceAccessibilityService()
        val node = editableNode().apply {
            text = "ab"
            setTextSelection(1, 1)
        }
        shadowOf(node).setRefreshReturnValue(true)
        var selectionRequests = 0
        shadowOf(node).setOnPerformActionListener { action, _ ->
            assertEquals(AccessibilityNodeInfo.ACTION_SET_SELECTION, action)
            selectionRequests++
            true
        }
        val draft = FieldDraft(FieldSnapshot.from(with(service) { assertNotNull(node.toFacts(emptySet())) }))
        val write = VoiceAccessibilityService.PendingFieldWrite(draft, "aHellob", 6, 6)
        fun observe(immediate: Boolean = false) = service.observeWrite(write, node, emptySet(), immediate)
        assertEquals(VoiceAccessibilityService.WriteStatus.WAITING, observe(immediate = true))
        node.setTextSelection(0, 0)
        assertEquals(VoiceAccessibilityService.WriteStatus.REJECTED, observe())
        node.text = "my edit"
        assertEquals(VoiceAccessibilityService.WriteStatus.REJECTED, observe())
        node.text = "aHellob"
        node.setTextSelection(3, 3)
        assertEquals(VoiceAccessibilityService.WriteStatus.REJECTED, observe())
        assertEquals(0, selectionRequests)

        node.setTextSelection(7, 7)
        assertEquals(VoiceAccessibilityService.WriteStatus.WAITING, observe())
        assertEquals(VoiceAccessibilityService.WriteStatus.WAITING, observe())
        node.setTextSelection(6, 6)
        assertEquals(VoiceAccessibilityService.WriteStatus.APPLIED, observe())
        assertEquals(1, selectionRequests)
    }

    @Test fun hintsAreNeverCapturedAsUserText() {
        val service = VoiceAccessibilityService()
        val node = editableNode().apply {
            text = "Message"
            isShowingHintText = true
        }
        val empty = with(service) { assertNotNull(node.toFacts(emptySet())) }
        assertEquals("", empty.text)
        assertEquals(0, empty.selectionStart)
        assertEquals(0, empty.selectionEnd)
        node.isShowingHintText = false
        node.setTextSelection(0, 0)
        val populated = with(service) { assertNotNull(node.toFacts(emptySet())) }
        assertEquals("Message", populated.text)
    }

    @Test fun identicalAnonymousFieldsStillHaveDifferentNodeOwners() {
        val service = VoiceAccessibilityService()
        val context = RuntimeEnvironment.getApplication()
        val first = editableNode(EditText(context))
        val second = editableNode(EditText(context))
        val facts = with(service) { assertNotNull(first.toFacts(emptySet())) }
        val snapshot = FieldSnapshot.from(facts)
        assertTrue(FieldTargetPolicy.isFresh(snapshot, facts.copy(node = AccessibilityNodeInfo.obtain(first))))
        assertFalse(FieldTargetPolicy.isFresh(snapshot, facts.copy(node = second)))
    }

    @Implements(AccessibilityNodeInfo::class)
    class UnreadableTextNode : ShadowAccessibilityNodeInfo() {
        @Implementation override fun getText(): CharSequence = throw AssertionError("Protected text was read")
    }

    @Test
    @Config(shadows = [UnreadableTextNode::class])
    fun unsupportedAndExcludedEditorsAreRejectedBeforeReadingTheirText() {
        with(VoiceAccessibilityService()) {
            val node = editableNode()
            assertNull(node.toFacts(setOf("notes")))
            node.isPassword = true
            assertNull(node.toFacts(emptySet()))
            node.isPassword = false
            for (type in listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_NULL)) {
                node.inputType = type
                assertNull(node.toFacts(emptySet()))
            }
            node.inputType = InputType.TYPE_CLASS_TEXT
            kotlin.test.assertFailsWith<AssertionError> { node.toFacts(emptySet()) }
        }
    }
}
