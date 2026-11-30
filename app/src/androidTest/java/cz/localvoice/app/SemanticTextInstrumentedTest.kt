package cz.localvoice.app

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SemanticTextInstrumentedTest {
    @Test
    fun measureLargeBoundedInput() {
        val transcript = "Žluťoučký kůň 日本語 👩🏽‍💻. This is a complete sentence. ".repeat(700)
        val previous = "A previous sentence with e\u0301 and 🇨🇿. ".repeat(1_000)
        fun workload() {
            assertEquals(transcript, SemanticDraft.chunks(transcript).joinToString(""))
            SemanticDraft.request(previous, "Continue.", "en")
        }
        repeat(50) { workload() }
        val samples = List(5) {
            val started = SystemClock.elapsedRealtimeNanos()
            repeat(50) { workload() }
            (SystemClock.elapsedRealtimeNanos() - started) / 50 / 1_000
        }
        Log.i("SeliaSpeakQA", "boundary_workload_us=$samples transcript_utf16=${transcript.length} draft_utf16=${previous.length}")
    }

    @Test
    fun platformTextBoundariesPreserveCombinedCharacters() {
        for (character in listOf("e\u0301", "🇨🇿", "👩🏽‍💻", "👨‍👩‍👧‍👦")) {
            val prefix = "a".repeat(1_001 - character.toByteArray(Charsets.UTF_8).size)
            assertEquals(listOf(prefix, character + "z"), SemanticDraft.chunks(prefix + character + "z"))
            val request = SemanticDraft.request(character + "a".repeat(998), "Continue.", "en")
            assertEquals("a".repeat(998), JSONObject(request.json).getString("draft_tail"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SemanticDraft.chunks("e" + "\u0301".repeat(600))
        }
    }
}
