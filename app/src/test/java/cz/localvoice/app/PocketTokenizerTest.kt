package cz.localvoice.app

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class PocketTokenizerTest {
    // Match the Czech model's record count and wire format without bundling a model.
    private fun tokenizer(vararg pieces: Pair<String, Float>): PocketTokenizer {
        val data = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        repeat(3999) { id ->
            val (key, score) = pieces.getOrNull(id - 3) ?: ("_" to 0f)
            val bytes = key.encodeToByteArray()
            data.put(10).put((bytes.size + 7).toByte()).put(10).put(bytes.size.toByte())
                .put(bytes).put(21).putFloat(score)
        }
        return PocketTokenizer(data.array(), english = false)
    }

    @Test fun revisitsBothNeighborsAndKeepsTheLeftmostTie() {
        val encoder = tokenizer(
            "▁" to 0f, "a" to 0f, "b" to 0f, "c" to 0f, "d" to 0f,
            "bc" to 4f, "abc" to 2f, "bcd" to 2f, "cd" to 1f,
        )
        assertArrayEquals(intArrayOf(3, 9, 7), encoder.encode("abcd"))
        assertArrayEquals(intArrayOf(3, 10), encoder.encode("bcd"))
        assertArrayEquals(intArrayOf(3, 9, 7, 3, 10), encoder.encode("abcd bcd"))
    }

    @Test fun preservesCodePointsNormalizationAndConsecutiveUnknowns() {
        val encoder = tokenizer("▁" to 0f, "ž" to 0f, "🙂" to 0f, "▁ž" to 1f)
        assertArrayEquals(intArrayOf(6, 0, 5, 0), encoder.encode("z\u030Cxy🙂!?"))
        assertArrayEquals(intArrayOf(3), encoder.encode(""))
    }
}
