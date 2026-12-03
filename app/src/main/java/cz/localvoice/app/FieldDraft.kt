package cz.localvoice.app

import android.text.InputType

internal sealed interface OriginalTranscriptRecovery {
    data class Reinsert(val result: TextEditResult, val transcript: String) : OriginalTranscriptRecovery
    data class Copy(val transcript: String) : OriginalTranscriptRecovery
}

/** Owns only the text inserted by the current dictation. */
class FieldDraft(val original: FieldSnapshot) {
    var expected: FieldSnapshot = original
        private set

    fun replacement(text: String, current: FieldFacts, final: Boolean = false): TextEditResult? {
        if (current.copyOnly || !FieldTargetPolicy.isFresh(expected, current)) return null
        if (original.selectedText.isNotEmpty() && (!final || text.isBlank())) return null
        val atCaret = original.selectedText.isEmpty()
        val addSuffixSpace = atCaret && needsSuffixSpace(text)
        val inserted = when {
            atCaret && needsPrefixSpace(text) -> " $text"
            addSuffixSpace -> "$text "
            else -> text
        }
        val result = TextEditor.apply(
            original.facts.text,
            original.facts.selectionStart,
            original.facts.selectionEnd,
            EditPlan(if (original.selectedText.isEmpty()) EditAction.INSERT else EditAction.REPLACE_SELECTION, inserted, "dictation"),
        ) ?: return null
        // Keep the caret at the end of the dictated text so a revision still owns the separator.
        return if (addSuffixSpace) result.copy(cursor = result.cursor - 1) else result
    }

    internal fun previewExceedsLengthLimit(text: String, editorLimit: Int): Boolean {
        if (original.selectedText.isNotEmpty()) return false
        val limit = if (editorLimit < 0) MAX_FIELD_CHARS else minOf(editorLimit, MAX_FIELD_CHARS)
        val available = limit - original.facts.text.length
        return text.length > available || text.length == available && (needsPrefixSpace(text) || needsSuffixSpace(text))
    }

    internal fun previewWithinLimit(text: String, fallback: String?, editorLimit: Int): String? = when {
        !previewExceedsLengthLimit(text, editorLimit) -> text
        fallback != null && !previewExceedsLengthLimit(fallback, editorLimit) -> fallback
        else -> null
    }

    internal fun originalRecovery(
        transcript: String, inserted: TextEditResult, editorLimit: Int,
    ): OriginalTranscriptRecovery? {
        if (transcript.isBlank()) return null
        val original = replacement(transcript, expected.facts, final = true)
        if (original == inserted) return null
        return if (original != null && (editorLimit < 0 || original.text.length <= editorLimit)) {
            OriginalTranscriptRecovery.Reinsert(original, transcript)
        } else OriginalTranscriptRecovery.Copy(transcript)
    }

    private fun needsPrefixSpace(text: String): Boolean {
        val field = original.facts
        val caret = field.selectionStart
        if (caret == 0 || caret != field.text.length || text.isEmpty() || !isLatinLetter(text.codePointAt(0)) ||
            field.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        val previous = field.text.lastBaseCodePoint() ?: return false
        if (!separatesWords(previous) && !isLatinLetter(previous)) return false
        return when (field.inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
            else -> false
        }
    }

    private fun needsSuffixSpace(text: String): Boolean {
        val field = original.facts
        when (field.inputType and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> return false
        }
        val caret = field.selectionStart
        if (text.isEmpty() || caret == field.text.length || (caret > 0 && !field.text[caret - 1].isWhitespace())) return false
        val next = field.text.codePointAt(caret)
        if (!isLatinLetter(next)) return false
        val last = text.lastBaseCodePoint() ?: return false
        return separatesWords(last) || Character.UnicodeScript.of(last) == Character.UnicodeScript.LATIN || Character.isDigit(last)
    }

    private fun isLatinLetter(codePoint: Int): Boolean =
        Character.isLetter(codePoint) && Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN

    // Use the base character to decide spacing without rewriting the original text.
    private fun String.lastBaseCodePoint(): Int? {
        var end = length
        while (end > 0) {
            val point = codePointBefore(end)
            when (Character.getType(point)) {
                Character.NON_SPACING_MARK.toInt(),
                Character.COMBINING_SPACING_MARK.toInt(),
                Character.ENCLOSING_MARK.toInt() -> end -= Character.charCount(point)
                else -> return point
            }
        }
        return null
    }

    private fun separatesWords(codePoint: Int): Boolean = when (codePoint) {
        '.'.code, '!'.code, '?'.code, '…'.code, ','.code, ';'.code, ':'.code -> true
        else -> false
    }

    fun acknowledge(result: TextEditResult) {
        expected = FieldSnapshot.from(original.facts.copy(
            text = result.text,
            selectionStart = result.cursor,
            selectionEnd = result.cursor,
        ))
    }

    // Capture the editor's own selection immediately after it accepts SET_TEXT.
    fun acknowledgeTextWrite(text: String, observed: FieldFacts): Boolean {
        if (observed.text != text) return false
        val written = FieldSnapshot.from(original.facts.copy(
            text = text, selectionStart = observed.selectionStart, selectionEnd = observed.selectionEnd,
        ))
        if (!FieldTargetPolicy.isFresh(written, observed)) return false
        expected = written
        return true
    }

    fun canRestore(current: FieldFacts): Boolean = FieldTargetPolicy.isFresh(expected, current)
}
