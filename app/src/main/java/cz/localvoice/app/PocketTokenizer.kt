package cz.localvoice.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/** Only for the two verified SentencePiece models in PocketStore. */
internal class PocketTokenizer(data: ByteArray, private val english: Boolean) {
    private data class Piece(val id: Int, val score: Float)
    private val pieces = HashMap<String, Piece>()
    private var longest = 0

    init {
        // ModelProto begins with repeated SentencePiece messages. All lengths in
        // this particular vocabulary fit a one-byte varint. Ignore trainer data.
        val input = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        repeat(if (english) 4000 else 3999) { id ->
            require(input.get().toInt() == 10)
            val length = input.get().toInt()
            val end = input.position() + length
            require(input.get().toInt() == 10)
            val key = ByteArray(input.get().toInt()).also { input.get(it) }.decodeToString()
            require(input.get().toInt() == 21)
            val score = input.float
            if (id >= (if (english) 260 else 3)) {
                pieces[key] = Piece(id, score)
                longest = maxOf(longest, key.length)
            }
            input.position(end)
        }
    }

    fun encode(text: String): IntArray {
        val normalized = if (english) text else Normalizer.normalize(text, Normalizer.Form.NFKC)
        val marked = "▁" + normalized.trim().replace(Regex("\\s+"), "▁")
        return if (english) unigram(marked) else bpe(marked)
    }

    // Highest scoring adjacent merge first, with ties going to the left.
    private fun bpe(text: String): IntArray {
        val symbols = mutableListOf<String>()
        var cursor = 0
        while (cursor < text.length) {
            val end = cursor + Character.charCount(text.codePointAt(cursor))
            symbols += text.substring(cursor, end)
            cursor = end
        }
        fun candidate(index: Int) = pieces[symbols[index] + symbols[index + 1]]
        val pairs = MutableList(symbols.lastIndex) { candidate(it) }
        while (pairs.isNotEmpty()) {
            var best = -1
            var score = Float.NEGATIVE_INFINITY
            for (i in pairs.indices) {
                val pair = pairs[i] ?: continue
                if (pair.score > score) {
                    score = pair.score
                    best = i
                }
            }
            if (best < 0) break
            symbols[best] = symbols[best] + symbols.removeAt(best + 1)
            // Only the two neighbors can form new pairs with the merged symbol.
            pairs.removeAt(best)
            if (best > 0) pairs[best - 1] = candidate(best - 1)
            if (best < pairs.size) pairs[best] = candidate(best)
        }
        val ids = mutableListOf<Int>()
        for (symbol in symbols) {
            val id = pieces[symbol]?.id ?: 0
            if (id != 0 || ids.lastOrNull() != 0) ids += id
        }
        return ids.toIntArray()
    }

    // Maximum log probability path, with UTF-8 byte fallback in the English vocabulary.
    private fun unigram(text: String): IntArray {
        val score = FloatArray(text.length + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(score.size)
        val ids = IntArray(score.size)
        score[0] = 0f
        for (i in text.indices) {
            if (!score[i].isFinite()) continue
            val next = i + Character.charCount(text.codePointAt(i))
            for (j in next..minOf(i + longest, text.length)) {
                val piece = pieces[text.substring(i, j)]
                if (piece == null && j != next) continue
                val value = score[i] + (piece?.score ?: -100f)
                if (value > score[j]) {
                    score[j] = value
                    from[j] = i
                    ids[j] = piece?.id ?: 0
                }
            }
        }
        val result = mutableListOf<Int>()
        var j = text.length
        while (j > 0) {
            if (ids[j] != 0) result.add(ids[j])
            else for (byte in text.substring(from[j], j).encodeToByteArray().reversed()) {
                result.add(4 + (byte.toInt() and 255))
            }
            j = from[j]
        }
        result.reverse()
        return result.toIntArray()
    }
}
