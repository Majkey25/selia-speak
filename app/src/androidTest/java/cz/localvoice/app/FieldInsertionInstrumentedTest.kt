package cz.localvoice.app

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FieldInsertionInstrumentedTest {
    @Test
    fun nativeEditorKeepsTextBeyondTheAccessibilitySnapshot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var editor: EditText
            automation.executeAndWaitForEvent({
                scenario.onActivity { activity ->
                    editor = EditText(activity).apply { setHorizontallyScrolling(true) }
                    activity.setContentView(editor)
                    editor.requestFocus()
                }
            }, { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }, 5_000)
            instrumentation.waitForIdleSync()
            val service = VoiceAccessibilityService()
            for ((document, exposedLength) in listOf(
                "a".repeat(100_000) + "hidden tail" to 100_000,
                "a".repeat(99_999) + "🙂hidden tail" to 99_999,
            )) {
                scenario.onActivity {
                    editor.setText(document)
                    assertEquals(document.length, editor.text.length)
                    editor.setSelection(0, 5)
                }
                val node = checkNotNull(automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
                assertEquals(exposedLength, node.text.length)
                val visibleReplacement = "new" + node.text.substring(5)
                val accepted = service.setField(node, visibleReplacement, 3, 3, emptySet())
                scenario.onActivity {
                    assertEquals("The hidden document tail must survive", document.length, editor.text.length)
                    assertTrue(document.contentEquals(editor.text))
                    assertEquals(0, editor.selectionStart)
                    assertEquals(5, editor.selectionEnd)
                }
                assertFalse(accepted)
                assertTrue(with(service) { checkNotNull(node.toFacts(emptySet())).copyOnly })

                scenario.onActivity { editor.setSelection(document.length) }
                assertTrue(node.refresh())
                val atEnd = with(service) { checkNotNull(node.toFacts(emptySet())) }
                assertEquals(document.length, atEnd.selectionStart)
                assertEquals(document.length, atEnd.selectionEnd)
                val draft = FieldDraft(FieldSnapshot.from(atEnd))
                assertTrue(atEnd.copyOnly)
                assertEquals(null, draft.replacement("new", atEnd, final = true))

                scenario.onActivity { editor.setSelection(document.length - 1) }
                assertTrue(node.refresh())
                assertFalse(draft.canRestore(with(service) { checkNotNull(node.toFacts(emptySet())) }))
            }

            val complete = "a".repeat(99_998)
            scenario.onActivity {
                editor.setText(complete)
                editor.setSelection(0, 3)
            }
            val node = checkNotNull(automation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT))
            val updated = "new" + complete.substring(3)
            assertTrue(service.setField(node, updated, 3, 3, emptySet()))
            assertFalse(service.setField(node, "x$updated", 4, 4, emptySet()))
            scenario.onActivity {
                assertTrue(updated.contentEquals(editor.text))
                assertEquals(3, editor.selectionStart)
                assertEquals(3, editor.selectionEnd)
            }
        }
    }

    @Test
    fun formattedNativeEditorKeepsItsSpansWhenPlainTextReplacementIsOffered() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var editor: EditText
            automation.executeAndWaitForEvent({
                scenario.onActivity { activity ->
                    editor = EditText(activity).apply {
                        setText(SpannableString("Bold link").apply {
                            setSpan(StyleSpan(Typeface.BOLD), 0, 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(URLSpan("https://example.com"), 5, 9, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        })
                    }
                    activity.setContentView(editor)
                    editor.requestFocus()
                    editor.setSelection(9)
                }
            }, { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }, 5_000)
            instrumentation.waitForIdleSync()
            val root = checkNotNull(automation.rootInActiveWindow)
            val node = root.findAccessibilityNodeInfosByText("Bold link").single { it.isEditable }
            val service = VoiceAccessibilityService()
            val accepted = service.setField(node, "Bold link dictated", 18, 18, emptySet())
            scenario.onActivity {
                val value = editor.text
                assertEquals("The existing bold span must survive", Typeface.BOLD,
                    value.getSpans(0, value.length, StyleSpan::class.java).singleOrNull()?.style)
                assertEquals("The existing link must survive", "https://example.com",
                    value.getSpans(0, value.length, URLSpan::class.java).singleOrNull()?.url)
                assertEquals("Bold link", value.toString())
                assertEquals(9, editor.selectionStart)
                assertEquals(9, editor.selectionEnd)
            }
            assertFalse(accepted)
            assertTrue(with(service) { checkNotNull(node.toFacts(emptySet())).copyOnly })

            scenario.onActivity {
                editor.text.getSpans(0, editor.text.length, URLSpan::class.java).forEach(editor.text::removeSpan)
            }
            assertTrue(node.refresh())
            assertTrue(with(service) { checkNotNull(node.toFacts(emptySet())).copyOnly })
            assertFalse(service.setField(node, "Bold link dictated", 18, 18, emptySet()))
            scenario.onActivity {
                assertEquals("Bold link", editor.text.toString())
                assertEquals(Typeface.BOLD, editor.text.getSpans(0, 4, StyleSpan::class.java).single().style)
            }
        }
    }

    @Test
    fun lengthLimitedEditorRejectsTruncationAndAcceptsAFittingPreview() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var editor: EditText
            automation.executeAndWaitForEvent({
                scenario.onActivity { activity ->
                    editor = EditText(activity).apply {
                        filters = arrayOf(InputFilter.LengthFilter(6))
                        setText("abWXYZ")
                    }
                    activity.setContentView(editor)
                    editor.requestFocus()
                    editor.setSelection(2)
                }
            }, { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }, 5_000)
            instrumentation.waitForIdleSync()
            val root = checkNotNull(automation.rootInActiveWindow)
            val node = root.findAccessibilityNodeInfosByText("abWXYZ").single { it.isEditable }
            assertEquals(6, node.maxTextLength)
            val service = VoiceAccessibilityService()
            val original = with(service) { checkNotNull(node.toFacts(emptySet())) }
            assertEquals(2, original.selectionStart)
            assertEquals(2, original.selectionEnd)
            val draft = FieldDraft(FieldSnapshot.from(original))
            val edit = checkNotNull(draft.replacement("1234", original, final = true))
            assertEquals("ab1234WXYZ", edit.text)

            assertFalse(service.setField(node, edit.text, edit.cursor, edit.cursor, emptySet(), draft))
            assertTrue(node.refresh())
            val unchanged = with(service) { checkNotNull(node.toFacts(emptySet())) }
            assertEquals("abWXYZ", unchanged.text)
            assertEquals(2, unchanged.selectionStart)
            assertEquals(2, unchanged.selectionEnd)

            scenario.onActivity {
                editor.filters = arrayOf(InputFilter.LengthFilter(24))
                editor.setText("Before After")
                editor.setSelection(7)
            }
            assertTrue(node.refresh())
            assertEquals(24, node.maxTextLength)
            val before = with(service) { checkNotNull(node.toFacts(emptySet())) }
            val previewDraft = FieldDraft(FieldSnapshot.from(before))
            for ((proposal, transcript, expected) in listOf(
                Triple("Please call", "call", "Before Please call After"),
                Triple("Please call Ana", "call Ana", "Before call Ana After"),
            )) {
                val fitting = checkNotNull(previewDraft.previewWithinLimit(proposal, transcript, node.maxTextLength))
                val preview = checkNotNull(previewDraft.replacement(fitting, previewDraft.expected.facts))
                assertTrue(service.setField(node, preview.text, preview.cursor, preview.cursor, emptySet(), previewDraft))
                previewDraft.acknowledge(preview)
                assertTrue(node.refresh())
                assertEquals(expected, node.text.toString())
                assertEquals(expected.indexOf(" After"), node.textSelectionEnd)
                assertEquals(node.textSelectionEnd, node.textSelectionStart)
            }

            val email = "john.smith@example.org"
            val addressType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            scenario.onActivity {
                editor.inputType = addressType
                editor.filters = arrayOf(InputFilter.LengthFilter(email.length))
                editor.setText("smith@example.org")
                editor.setSelection(0)
            }
            assertTrue(node.refresh())
            val address = with(service) { checkNotNull(node.toFacts(emptySet())) }
            assertEquals(addressType, address.inputType)
            assertEquals(email.length, node.maxTextLength)
            val addressDraft = FieldDraft(FieldSnapshot.from(address))
            val prefix = checkNotNull(addressDraft.previewWithinLimit("john.", null, node.maxTextLength))
            val completed = checkNotNull(addressDraft.replacement(prefix, address))
            assertTrue(service.setField(node, completed.text, completed.cursor, completed.cursor, emptySet(), addressDraft))
            assertTrue(node.refresh())
            assertEquals(email, node.text.toString())
            assertEquals(5, node.textSelectionStart)
            assertEquals(5, node.textSelectionEnd)
        }
    }

    @Test
    fun accessibilityWritesAcceptAnAlreadySatisfiedCursorAndRestoreTheField() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val automation = instrumentation.uiAutomation
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var editor: EditText
            automation.executeAndWaitForEvent({
                scenario.onActivity { activity ->
                    editor = EditText(activity).apply {
                        hint = "Message"
                        setText("Before")
                        setSelection(text.length)
                        requestFocus()
                    }
                    activity.setContentView(editor)
                }
            }, { it.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED }, 5_000)
            instrumentation.waitForIdleSync()
            val root = checkNotNull(automation.rootInActiveWindow)
            val node = root.findAccessibilityNodeInfosByText("Before").single { it.isEditable }
            val service = VoiceAccessibilityService()

            for ((step, replacement) in listOf("Before Hello" to 12, "Before" to 6, "" to 0, "Hello" to 5, "Before" to 6).withIndex()) {
                val (text, cursor) = replacement
                val applied = service.setField(node, text, cursor, cursor, emptySet())
                val refreshed = node.refresh()
                assertTrue("Write $step failed: refreshed=$refreshed selection=${node.textSelectionStart}:${node.textSelectionEnd} textLength=${node.text?.length} hint=${node.isShowingHintText}", applied)
                assertTrue("Field became unavailable", refreshed)
                val current = with(service) { checkNotNull(node.toFacts(emptySet())) }
                assertEquals(text, current.text)
                assertEquals(cursor, current.selectionStart)
                assertEquals(cursor, current.selectionEnd)
            }

            scenario.onActivity {
                editor.setText("Before After")
                editor.setSelection(7)
            }
            assertTrue(node.refresh())
            val beforeSpacedInsert = with(service) { checkNotNull(node.toFacts(emptySet())) }
            val spacedInsert = checkNotNull(FieldDraft(FieldSnapshot.from(beforeSpacedInsert))
                .replacement("Hotovo.", beforeSpacedInsert, final = true))
            assertTrue(service.setField(node, spacedInsert.text, spacedInsert.cursor, spacedInsert.cursor, emptySet()))
            assertTrue(node.refresh())
            assertEquals("Before Hotovo. After", node.text.toString())
            assertEquals(14, node.textSelectionStart)
            assertEquals(14, node.textSelectionEnd)

            for ((first, next) in listOf("Hotovo." to "Pokračujeme.", "Útery\u0301" to "ráno")) {
                scenario.onActivity {
                    editor.setText(first)
                    editor.setSelection(editor.text.length)
                }
                assertTrue(node.refresh())
                val afterFirst = with(service) { checkNotNull(node.toFacts(emptySet())) }
                val appended = checkNotNull(FieldDraft(FieldSnapshot.from(afterFirst))
                    .replacement(next, afterFirst, final = true))
                assertTrue(service.setField(node, appended.text, appended.cursor, appended.cursor, emptySet()))
                assertTrue(node.refresh())
                assertEquals("$first $next", node.text.toString())
                assertEquals(appended.text.length, node.textSelectionStart)
                assertEquals(appended.text.length, node.textSelectionEnd)
            }
            assertTrue(service.setField(node, "Before", 6, 6, emptySet()))

            scenario.onActivity {
                editor.setSelection(1, 3)
                editor.accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                        if (action == AccessibilityNodeInfo.ACTION_SET_SELECTION) return false
                        val applied = super.performAccessibilityAction(host, action, args)
                        if (applied && action == AccessibilityNodeInfo.ACTION_SET_TEXT) editor.setSelection(1, 3)
                        return applied
                    }
                }
            }
            assertTrue(node.refresh())
            val original = with(service) { checkNotNull(node.toFacts(emptySet())) }
            assertEquals(1, original.selectionStart)
            assertEquals(3, original.selectionEnd)
            val draft = FieldDraft(FieldSnapshot.from(original))
            val edit = checkNotNull(draft.replacement("Hello", original, final = true))
            assertFalse(service.setField(node, edit.text, edit.cursor, edit.cursor, emptySet(), draft))
            assertTrue(node.refresh())
            assertTrue(draft.canRestore(with(service) { checkNotNull(node.toFacts(emptySet())) }))
            assertTrue(service.setField(node, original.text, original.selectionStart, original.selectionEnd, emptySet()))
            assertTrue(node.refresh())
            assertTrue(FieldTargetPolicy.isFresh(draft.original, with(service) { checkNotNull(node.toFacts(emptySet())) }))

            scenario.onActivity {
                editor.accessibilityDelegate = null
                editor.setText("A🙂B")
                editor.setSelection(2)
            }
            assertTrue(node.refresh())
            assertEquals(2, node.textSelectionStart)
            assertFalse(service.setField(node, "replacement", 11, 11, emptySet()))
            scenario.onActivity {
                assertEquals("A🙂B", editor.text.toString())
                // Some custom editors expose a caret but omit the document text.
                editor.accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.text = null
                        info.setTextSelection(2, 2)
                    }
                }
            }
            assertTrue(node.refresh())
            assertTrue(node.text.isNullOrEmpty())
            assertEquals(2, node.textSelectionStart)
            assertFalse(service.setField(node, "replacement", 11, 11, emptySet()))
            scenario.onActivity { assertEquals("A🙂B", editor.text.toString()) }
        }
    }
}
