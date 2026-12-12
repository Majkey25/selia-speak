package cz.localvoice.app

import android.icu.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

internal object SpokenCorrectionCue {
    const val MAX_LENGTH = 80
    private val words = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*( [\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*)*")

    fun isValid(cue: String): Boolean = cue.length <= MAX_LENGTH && words.matches(cue)

    // Compare canonical accents, but keep the recognizer's original offsets for the edit.
    private fun String.canonical() = Normalizer.normalize(this, Normalizer.Form.NFC)

    fun occursIn(transcript: String, cue: String?): Boolean =
        !cue.isNullOrEmpty() && containsCue(transcript.canonical(), cue.canonical())

    private fun containsCue(transcript: String, cue: String): Boolean {
        var from = 0
        while (true) {
            val start = transcript.indexOf(cue, from, ignoreCase = true)
            if (start < 0) return false
            val end = start + cue.length
            if ((start == 0 || !isWordPart(transcript.codePointBefore(start))) &&
                (end == transcript.length || !isWordPart(transcript.codePointAt(end)))) return true
            from = start + 1
        }
    }

    private fun isWordPart(point: Int): Boolean = Character.isLetterOrDigit(point) || when (Character.getType(point)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
        else -> false
    }

    fun proposal(transcript: String, cue: String?): String? {
        if (cue.isNullOrEmpty()) return null
        val canonicalCue = cue.canonical()
        // A speech recognizer may split quoted dialogue into several sentences.
        if (transcript.indices.any { index ->
                val char = transcript[index]
                char in "\"„“”«»‹›‚`" || char in "'‘’" &&
                    !(transcript.getOrNull(index - 1)?.isLetterOrDigit() == true &&
                        transcript.getOrNull(index + 1)?.isLetterOrDigit() == true)
            }) return null

        val sentences = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(transcript) }
        var previousStart = -1
        var start = sentences.first()
        var end = sentences.next()
        var edited: String? = null
        while (end != BreakIterator.DONE) {
            val sentence = transcript.substring(start, end).trim().canonical()
            if (sentence.trimEnd('.', '!', '?').equals(canonicalCue, ignoreCase = true)) {
                if (previousStart < 0 || edited != null) return null
                val replacement = transcript.substring(end).trimStart()
                if (replacement.none(Char::isLetterOrDigit)) return null
                edited = transcript.substring(0, previousStart) + replacement
            } else if (containsCue(sentence, canonicalCue)) {
                return null
            }
            previousStart = start.takeIf { sentence.any(Char::isLetterOrDigit) } ?: -1
            start = end
            end = sentences.next()
        }
        return edited
    }
}
