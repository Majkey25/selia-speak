package cz.localvoice.app

/** Owns only the text inserted by the current dictation. */
class FieldDraft(val original: FieldSnapshot) {
    var expected: FieldSnapshot = original
        private set

    fun replacement(text: String, current: FieldFacts, final: Boolean = false): TextEditResult? {
        if (!FieldTargetPolicy.isFresh(expected, current)) return null
        if (original.selectedText.isNotEmpty() && (!final || text.isBlank())) return null
        val addSuffixSpace = original.selectedText.isEmpty() && needsSuffixSpace(text)
        val inserted = if (addSuffixSpace) "$text " else text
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
        return text.length > available || text.length == available && needsSuffixSpace(text)
    }

    private fun needsSuffixSpace(text: String): Boolean {
        val field = original.facts.text
        val caret = original.facts.selectionStart
        if (text.isEmpty() || caret == field.length || (caret > 0 && !field[caret - 1].isWhitespace())) return false
        val next = field.codePointAt(caret)
        if (!Character.isLetter(next) || Character.UnicodeScript.of(next) != Character.UnicodeScript.LATIN) return false
        val last = text.codePointBefore(text.length)
        return when (last) {
            '.'.code, '!'.code, '?'.code, '…'.code -> true
            else -> Character.UnicodeScript.of(last) == Character.UnicodeScript.LATIN || Character.isDigit(last)
        }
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
