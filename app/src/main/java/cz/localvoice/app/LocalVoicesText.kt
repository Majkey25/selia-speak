package cz.localvoice.app

/** Language matching and sentence chunking for [LocalVoiceSynth]. */
internal object LocalVoiceText {
    private const val DEFAULT_CHUNK = 300
    // Supertonic uses 120 characters for Korean and Japanese; Chinese is similarly dense.
    private const val DENSE_CHUNK = 120
    private val denseLanguages = setOf("ja", "ko", "zh")
    private val sentenceEnd = setOf('.', '!', '?', ';', '…')
    // Chinese and Japanese end marks need no following space.
    private val wideSentenceEnd = setOf('。', '！', '？', '；')
    private val closers = setOf('"', '\'', ')', ']', '}', '»', '”', '’', '」', '』', '）')

    /**
     * Returns the entry of [supported] that matches [requested]: the same tag ignoring case and
     * `_`, otherwise the first entry with the same primary language.
     */
    fun resolveLanguage(supported: List<String>, requested: String): String? {
        val tag = requested.trim().replace('_', '-')
        if (tag.isEmpty()) return null
        supported.firstOrNull { it.equals(tag, ignoreCase = true) }?.let { return it }
        val primary = tag.substringBefore('-').lowercase()
        return supported.firstOrNull { it.substringBefore('-').lowercase() == primary }
    }

    fun maxChunkLength(tag: String): Int =
        if (tag.substringBefore('-').lowercase() in denseLanguages) DENSE_CHUNK else DEFAULT_CHUNK

    /**
     * Splits [text] into chunks of at most [maxLength] characters. Whole sentences are packed
     * together; a boundary needs end punctuation followed by a space, so "3.14" stays intact.
     * Longer sentences break at the last space. Whitespace runs collapse to one space.
     */
    fun chunks(text: String, maxLength: Int): List<String> {
        require(maxLength > 0)
        val packed = mutableListOf<String>()
        val current = StringBuilder()
        for (sentence in sentences(text)) {
            val pieces = mutableListOf<String>()
            splitLong(sentence, maxLength, pieces)
            for (piece in pieces) {
                if (current.isNotEmpty() && current.length + 1 + piece.length > maxLength) {
                    packed += current.toString()
                    current.setLength(0)
                }
                if (current.isNotEmpty()) current.append(' ')
                current.append(piece)
            }
        }
        if (current.isNotEmpty()) packed += current.toString()
        return packed
    }

    internal fun sentences(text: String): List<String> {
        val result = mutableListOf<String>()
        val sentence = StringBuilder()
        fun flush() {
            val value = sentence.toString().trim()
            sentence.setLength(0)
            if (value.isNotEmpty()) result += value
        }
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char.isWhitespace()) {
                if (sentence.isNotEmpty() && sentence.last() != ' ') sentence.append(' ')
            } else {
                sentence.append(char)
            }
            if (char == '\n' || char in wideSentenceEnd) {
                flush()
            } else if (char in sentenceEnd) {
                while (index + 1 < text.length && (text[index + 1] in closers || text[index + 1] in sentenceEnd)) {
                    index++
                    sentence.append(text[index])
                }
                if (index + 1 >= text.length || text[index + 1].isWhitespace()) flush()
            }
            index++
        }
        flush()
        return result
    }

    private fun splitLong(sentence: String, maxLength: Int, into: MutableList<String>) {
        var rest = sentence
        while (rest.length > maxLength) {
            var cut = rest.lastIndexOf(' ', maxLength)
            if (cut <= 0) cut = maxLength
            // Keep surrogate pairs together.
            if (Character.isLowSurrogate(rest[cut])) cut--
            if (cut <= 0) cut = minOf(2, rest.length)
            into += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) into += rest
    }

    /** Joins [parts] with [pauseSamples] zeros between them. */
    fun join(parts: List<FloatArray>, pauseSamples: Int): FloatArray {
        if (parts.isEmpty()) return FloatArray(0)
        if (parts.size == 1) return parts[0]
        val total = parts.sumOf { it.size.toLong() } + pauseSamples.toLong() * (parts.size - 1)
        require(total <= Int.MAX_VALUE) { "The text is too long to synthesize at once" }
        val output = FloatArray(total.toInt())
        var offset = 0
        parts.forEachIndexed { index, part ->
            if (index > 0) offset += pauseSamples
            part.copyInto(output, offset)
            offset += part.size
        }
        return output
    }
}
