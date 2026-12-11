package cz.localvoice.app

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SemanticDraftTest {
    @Test
    fun globalReplacementCanDiscardALongSessionWithoutSendingItsPrefix() {
        val prefix = "Earlier private sentence. ".repeat(500)
        val request = SemanticDraft.request(prefix + "Meeting at five.", "Forget all that and just write OK.", "en")

        assertTrue(request.tailStart > 0)
        assertEquals("OK", SemanticDraft.apply(request, """{"op":"replace_draft","text":"OK"}"""))
        val sent = JSONObject(request.json)
        assertEquals(request.tailStart, sent.getInt("earlier_characters"))
        assertEquals((prefix + "Meeting at five.").substring(request.tailStart), sent.getString("draft_tail"))
        assertTrue(sent.getString("draft_tail").toByteArray(Charsets.UTF_8).size <= 1_000)
    }

    @Test
    fun echoedWholeDraftReplacementRetriesWithoutDraftContext() = runBlocking<Unit> {
        val previous = "Earlier sentence. ".repeat(200)
        for ((language, spoken, expected) in listOf(
            Triple("cs", "Celé to zahoď a napiš jen hotovo.", "hotovo"),
            Triple("en", "Discard all of that and just write OK.", "OK"),
        )) {
            val requests = mutableListOf<JSONObject>()
            val result = SemanticDraft.edit(previous, spoken, language) { json ->
                requests += JSONObject(json)
                JSONObject().put("op", "replace_draft")
                    .put("text", if (requests.size == 1) spoken.removeSuffix(".") else expected).toString()
            }
            assertEquals(expected, result)
            assertEquals(2, requests.size)
            assertTrue(requests[0].getInt("earlier_characters") > 0)
            assertTrue(requests[0].getString("draft_tail").isNotBlank())
            assertEquals("", requests[1].getString("draft_tail"))
            assertEquals(0, requests[1].getInt("earlier_characters"))
            assertEquals(spoken, requests[1].getString("spoken_input"))
            assertEquals(language, requests[1].getString("language"))
        }
    }

    @Test
    fun retryMustConfirmAChangedNonblankReplacement() = runBlocking<Unit> {
        val spoken = "Discard the draft and write OK."
        val echo = """{"op":"replace_draft","text":"$spoken"}"""
        for (retry in listOf(echo, """{"op":"append","text":"OK"}""", """{"op":"replace_draft","text":" "}""")) {
            var calls = 0
            assertFailsWith<IllegalStateException> {
                SemanticDraft.edit("Earlier draft.", spoken, "en") { if (++calls == 1) echo else retry }
            }
            assertEquals(2, calls)
        }
    }

    @Test
    fun literalAppendDoesNotRetryOrDiscardTheDraft() = runBlocking<Unit> {
        var calls = 0
        val result = SemanticDraft.edit("Keep this.", "Napiš doslova \"/stop\".", "cs") {
            calls++
            """{"op":"append","text":"/stop"}"""
        }
        assertEquals("Keep this. /stop", result)
        assertEquals(1, calls)
    }

    @Test
    fun majorLossRequiresReviewUnlessTheResetWasConfirmed() = runBlocking<Unit> {
        val previous = "Earlier draft."
        val passage = "The key to the cellar is now in the second drawer by the kitchen door. " +
            "The spare bulbs are still on the shelf above the old toolbox in the garage. " +
            "The red bicycle stays in the shed while the back wheel is being repaired."
        val shortened = "The red bicycle stays in the shed."
        val proposal = JSONObject().put("op", "append").put("text", shortened).toString()
        var requiresReview = false
        val result = SemanticDraft.edit(previous, passage, "en", onShorteningChanged = { requiresReview = it }) { proposal }
        assertTrue(requiresReview)
        assertEquals("$previous $shortened", result)

        requiresReview = false
        val firstEdit = SemanticDraft.edit("", passage, "en", onShorteningChanged = { requiresReview = it }) {
            JSONObject().put("op", "replace_draft").put("text", shortened).toString()
        }
        assertEquals(shortened, firstEdit)
        assertTrue(requiresReview)

        val slightlyEdited = passage.replace("old toolbox", "toolbox")
        val harmless = SemanticDraft.edit(previous, passage, "en", onShorteningChanged = {
            error("A small edit should not require review")
        }) { JSONObject().put("op", "append").put("text", slightlyEdited).toString() }
        assertEquals("$previous $slightlyEdited", harmless)

        val replaced = SemanticDraft.edit(result, "Discard all of that and write Ready.", "en",
            onShorteningChanged = { requiresReview = it }) { """{"op":"replace_draft","text":"Ready"}""" }
        assertEquals("Ready", replaced)
        assertFalse(requiresReview)
    }

    @Test
    fun blankCleanupProposalsRequireReviewUnlessTheyExplicitlyClearTheDraft() = runBlocking<Unit> {
        val previous = "Keep the invoice."
        val spoken = "Bring the red folder."
        data class Case(val draft: String, val op: String, val text: String, val expected: String)
        val cases = listOf(
            Case("", "append", "", ""),
            Case(previous, "append", " ", "$previous "),
            Case(previous, "replace_tail", "", ""),
            Case("", "replace_draft", " ", " "),
        )
        for (case in cases) {
            var requiresReview = false
            val edited = SemanticDraft.edit(case.draft, spoken, "en", onShorteningChanged = { requiresReview = it }) {
                JSONObject().put("op", case.op).put("text", case.text).toString()
            }
            assertEquals(case.expected, edited)
            assertTrue(requiresReview, case.toString())
        }

        var requiresReview = true
        val cleared = SemanticDraft.edit(previous, "Discard the draft.", "en", onShorteningChanged = { requiresReview = it }) {
            """{"op":"replace_draft","text":""}"""
        }
        assertEquals("", cleared)
        assertFalse(requiresReview)
    }

    @Test
    fun replacingAnEmptyDraftCannotDismissAnEarlierOmission() = runBlocking<Unit> {
        val firstPassage = "The invoice is already paid."
        val secondPassage = "Bring the red folder."
        var requiresReview = false
        val draft = SemanticDraft.edit("", firstPassage, "en", onShorteningChanged = { requiresReview = it }) {
            """{"op":"append","text":""}"""
        }
        assertTrue(requiresReview)

        val proposal = SemanticDraft.edit(draft, secondPassage, "en", previousInputChunk = firstPassage,
            onShorteningChanged = { requiresReview = it }) {
            JSONObject().put("op", "replace_draft").put("text", secondPassage).toString()
        }
        assertEquals(secondPassage, proposal)
        assertTrue(requiresReview)
    }

    @Test
    fun tailReplacementRequiresReviewIfItMayDropEarlierOrNewText() = runBlocking<Unit> {
        val prior = "Termín platby jsme ověřili."
        val spoken = "Těch 900 korun neposílej, promiň, účet je zablokovaný."
        val longDraft = "Earlier sentence. ".repeat(100) + prior
        val detailedDraft = "Please leave the signed contract on the desk in the front room and keep the original receipt " +
            "in the folder by the window. The visitor can collect it on Monday after the morning appointment."
        val correction = "Actually, the visitor comes on Tuesday."
        val longerDraft = "Earlier sentence. ".repeat(160) + detailedDraft
        val tailStart = SemanticDraft.request(longerDraft, correction, "auto").tailStart
        val correctedTail = longerDraft.substring(tailStart).replace("Monday", "Tuesday")
        data class Case(val draft: String, val input: String, val response: String, val review: Boolean)
        val cases = listOf(
            Case(prior, spoken, spoken, true),
            Case(longDraft, spoken, spoken.removeSuffix("."), true),
            Case("Fotky ještě vytisknu.", "Výlet naplánuj na pondělí, vlastně na středu po obědě.",
                "Výlet naplánuj na středu po obědě.", true),
            Case("The invoice is already paid.",
                "The next sentence should say the parcels are late. Replace only that sentence with The parcels have arrived.",
                "The parcels have arrived.", true),
            Case("Tuesday.", "Monday.", "Monday.", true),
            Case("DŮLEŽITÉ!", "Sejdeme se v pátek.", "Pátek.", true),
            Case("The meeting is on Monday.", "Actually on Tuesday.", "The meeting is on Tuesday.", false),
            Case("Tuesday.", "Actually Monday.", "Monday.", true),
            Case("The meeting is at eight. Bring the receipt.", "Actually at nine. Pack the keys.",
                "The meeting is at nine. Bring the receipt. Pack the keys.", false),
            Case(detailedDraft, "Send me the receipt by Friday.", "Please forward the receipt before Friday.", true),
            Case("", detailedDraft, "Pick up the contract on Monday.", true),
            Case(prior, detailedDraft, "$prior Pick up the contract on Monday.", true),
            Case(prior, detailedDraft, "$prior $detailedDraft", false),
            Case(detailedDraft, spoken, detailedDraft, true),
            Case(detailedDraft, detailedDraft, "$detailedDraft $detailedDraft", false),
            Case(detailedDraft, correction, detailedDraft.replace("Monday", "Tuesday"), false),
            Case(longerDraft, correction, correctedTail, false),
            Case(detailedDraft, "Remove the last sentence.",
                detailedDraft.substringBefore(" The visitor"), false),
        )
        for (case in cases) {
            var requiresReview = false
            var calls = 0
            val result = SemanticDraft.edit(case.draft, case.input, "auto",
                previousInputChunk = if (case.draft.isEmpty()) null else "${case.draft} ",
                onShorteningChanged = { requiresReview = it }) {
                calls++
                JSONObject().put("op", "replace_tail").put("text", case.response).toString()
            }
            val prefix = case.draft.take(SemanticDraft.request(case.draft, case.input, "auto").tailStart)
            assertEquals(prefix + case.response, result)
            assertEquals(case.review, requiresReview, case.input)
            assertEquals(1, calls)
        }
    }

    @Test
    fun appendPreservesWholeRepeatedSentencesWhenNothingElseChanged() = runBlocking<Unit> {
        val english = "Close the door, please."
        val czech = "Klíče zůstanou v kuchyni."
        val spoken = "$english $english $english $czech $czech"
        val previous = "Připomínka:"
        val edited = "$english $czech"

        val result = SemanticDraft.edit(previous, spoken, "") {
            JSONObject().put("op", "append").put("text", edited).toString()
        }

        assertEquals("$previous $spoken", result)
    }

    @Test
    fun repeatedSentenceCheckLeavesOtherEditsAlone() = runBlocking<Unit> {
        val repeated = "Close the door. Close the door."
        for ((input, edited) in listOf(
            "I, I think we should leave." to "I think we should leave.",
            "$repeated Keep that sentence only once." to "Close the door.",
            "Close the door. Leave the keys. Close the door." to "Close the door. Leave the keys.",
            "$repeated Leave the keys." to "Close the door. Leave the keys!",
        )) {
            val result = SemanticDraft.edit("", input, "en") {
                JSONObject().put("op", "append").put("text", edited).toString()
            }
            assertEquals(edited, result)
        }
        assertEquals("OK", SemanticDraft.edit("", "$repeated Discard that and write OK.", "en") {
            """{"op":"replace_draft","text":"OK"}"""
        })
        assertEquals("Close the door.", SemanticDraft.edit("Leave the door open.", repeated, "en") {
            """{"op":"replace_tail","text":"Close the door."}"""
        })
    }

    @Test
    fun wholeDraftReplacementUsesAnIndependentCheckWithoutSendingTheDraft() = runBlocking<Unit> {
        val previous = "Please keep the current draft."
        data class Case(
            val spoken: String,
            val text: String,
            val confirmedOp: String,
            val confirmedText: String,
            val expected: String?,
        )
        val cases = listOf(
            Case("Write exactly \"/stop\".", "/stop", "append", "/stop", "$previous /stop"),
            Case("Discard the draft and write OK.", "OK", "replace_draft", "OK.", "OK"),
            Case("Discard the draft.", "", "replace_draft", "", ""),
            Case("Discard the draft.", " ", "replace_draft", " ", null),
            Case("Write exactly \"/stop\".", "/stop", "append", "/stop.", null),
            Case("Discard the draft and write OK.", "OK", "replace_draft", "Later", null),
        )
        for (case in cases) {
            val requests = mutableListOf<JSONObject>()
            suspend fun edit() = SemanticDraft.edit(previous, case.spoken, "en") { json ->
                requests += JSONObject(json)
                if (requests.size == 1) {
                    JSONObject().put("op", "replace_draft").put("text", case.text).toString()
                } else {
                    JSONObject().put("op", case.confirmedOp).put("text", case.confirmedText).toString()
                }
            }
            if (case.expected == null) assertFailsWith<IllegalStateException> { edit() }
            else assertEquals(case.expected, edit())
            assertEquals(listOf(previous, ""), requests.map { it.getString("draft_tail") })
            assertTrue(requests.all { it.getString("spoken_input") == case.spoken })
        }
    }

    @Test
    fun recentCorrectionPreservesTheUnseenSessionPrefix() {
        val original = "Original sentence. ".repeat(300) + "Meeting at five."
        val request = SemanticDraft.request(original, "Actually at six.", "en")
        val tail = original.substring(request.tailStart).replace("five", "six")

        assertEquals(original.take(request.tailStart) + tail, SemanticDraft.apply(
            request, JSONObject().put("op", "replace_tail").put("text", tail).toString(),
        ))
    }

    @Test
    fun longDraftTailStartsAtAWordSoTailCorrectionsCannotDuplicateAFragment() {
        val original = "Original sentence. ".repeat(300) + "Meeting at five."
        val request = SemanticDraft.request(original, "Actually at six.", "en")
        val tail = JSONObject(request.json).getString("draft_tail")

        assertTrue(original[request.tailStart - 1].isWhitespace())
        assertTrue(tail.startsWith("sentence. Original"))
        assertEquals(original.substring(request.tailStart), tail)
        assertTrue(tail.toByteArray(Charsets.UTF_8).size <= 1_000)
    }

    @Test
    fun unsupportedEditAndMalformedResponseDoNotChangeTheDraftOrLeakIt() {
        val previous = "private-sentinel"
        val request = SemanticDraft.request(previous, "Rewrite the unavailable first paragraph.", "en")
        assertFailsWith<IllegalStateException> {
            SemanticDraft.apply(request, """{"op":"unsupported","text":""}""")
        }
        for (response in listOf(
            "prefix {\"op\":\"append\",\"text\":\"private-sentinel\"}",
            """{"op":"append","text":"private-sentinel"} suffix""",
            """{"op":"append","text":42}""",
        )) {
            val error = assertFailsWith<IllegalArgumentException> { SemanticDraft.apply(request, response) }
            assertFalse("private-sentinel" in error.toString())
            assertEquals(null, error.cause)
            assertEquals(previous, request.previousDraft)
        }
    }

    @Test
    fun appendingEditedChunksKeepsUninterruptedTextAndWordBoundaries() = runBlocking<Unit> {
        val cases = listOf(
            "日".repeat(334) to "ja",
            ("https://example.com/" + "a".repeat(1_000)) to "en",
            ("Before ".repeat(170) + "After") to "en",
        )
        for ((transcript, language) in cases) {
            val chunks = SemanticDraft.chunks(transcript)
            assertTrue(chunks.size > 1)
            var draft = ""
            for ((index, chunk) in chunks.withIndex()) {
                draft = SemanticDraft.edit(draft, chunk, language, previousInputChunk = chunks.getOrNull(index - 1)) { json ->
                    JSONObject().put("op", "append").put("text", JSONObject(json).getString("spoken_input").trim()).toString()
                }
            }
            assertEquals(transcript, draft, "Chunked append must preserve $language text")
        }

        // A chunk that splits a word can repeat the previous chunk exactly, so only an extra copy is an echo.
        val repeated = "日".repeat(666)
        val halves = SemanticDraft.chunks(repeated)
        assertEquals(listOf("日".repeat(333), "日".repeat(333)), halves)
        var draft = ""
        for ((index, chunk) in halves.withIndex()) {
            draft = SemanticDraft.edit(draft, chunk, "ja", previousInputChunk = halves.getOrNull(index - 1)) { json ->
                val request = JSONObject(json)
                JSONObject().put("op", "append")
                    .put("text", request.getString("draft_tail") + request.getString("spoken_input")).toString()
            }
        }
        assertEquals(repeated, draft)
    }

    @Test
    fun automaticAppendKeepsOneCopyOfTheEchoedDraftTailAndTheSpokenRepetition() = runBlocking<Unit> {
        val repeated = "Bring the red folder."
        val previous = "Earlier draft. ".repeat(100) + repeated

        for ((echoedInput, echoAfterSpeech) in listOf(repeated to false, "$repeated " to false, "$repeated " to true)) {
            val actual = SemanticDraft.edit(previous, "$repeated ", "en", previousInputChunk = "$repeated ") { request ->
                val tail = JSONObject(request).getString("draft_tail")
                assertTrue(tail.length < previous.length)
                val text = if (echoAfterSpeech) echoedInput + tail else "$tail $echoedInput"
                JSONObject().put("op", "append").put("text", text).toString()
            }
            assertEquals("$previous $echoedInput", actual)
        }

        assertEquals("$previous Bring the blue folder.", SemanticDraft.edit(
            previous, repeated, "en", previousInputChunk = "$repeated ",
        ) { """{"op":"append","text":"Bring the blue folder."}""" })
    }

    @Test
    fun automaticAppendDropsAnEchoedDraftTailAroundACorrectedSection() = runBlocking<Unit> {
        val previous = "Earlier draft. ".repeat(100) + "Bring the red folder."
        val corrected = "Pick us up at eight in the morning."
        for (echoAfterSpeech in listOf(false, true)) {
            val actual = SemanticDraft.edit(previous, "Pick us up at ate in the morning.", "en",
                previousInputChunk = "Bring the red folder. ") { request ->
                val tail = JSONObject(request).getString("draft_tail")
                val text = if (echoAfterSpeech) "$corrected $tail" else "$tail $corrected"
                JSONObject().put("op", "append").put("text", text).toString()
            }
            assertEquals("$previous $corrected", actual)
        }
        // Speech that itself repeats the whole visible tail is kept, and only a second copy counts as an echo.
        val short = "Bring the red folder."
        for (response in listOf("$short Now.", "$short $short Now.", "Now. $short $short")) {
            val spoken = if (response.startsWith("Now")) "Now. $short" else "$short Now."
            assertEquals("$short $spoken", SemanticDraft.edit(short, spoken, "en", previousInputChunk = "$short ") {
                JSONObject().put("op", "append").put("text", if (response == "$short Now.") spoken else response).toString()
            }, response)
        }
        // Cleanup may change the case and punctuation of a spoken repetition without making it an echo.
        assertEquals("Thanks. Thanks. See you at eight.", SemanticDraft.edit("Thanks.", "thanks, see you at eight.", "en",
            previousInputChunk = "Thanks. ") { """{"op":"append","text":"Thanks. See you at eight."}""" })
        assertEquals("Thanks. Thanks. Thanks for helping.", SemanticDraft.edit("Thanks.", "thanks thanks for helping", "en",
            previousInputChunk = "Thanks. ") { """{"op":"append","text":"Thanks. Thanks for helping."}""" })
        // A tail that only begins or ends a longer word is not an echo.
        assertEquals("go going home", SemanticDraft.edit("go", "going home", "en", previousInputChunk = "go ") {
            """{"op":"append","text":"going home"}"""
        })
        assertEquals("ring it was during", SemanticDraft.edit("ring", "it was during", "en", previousInputChunk = "ring ") {
            """{"op":"append","text":"it was during"}"""
        })
        // A response that only echoes the tail drops the new speech and asks for review.
        var shortened = false
        assertEquals(previous, SemanticDraft.edit(previous, "Pick us up at ate in the morning.", "en",
            previousInputChunk = "Bring the red folder. ", onShorteningChanged = { shortened = it }) { request ->
            JSONObject().put("op", "append").put("text", JSONObject(request).getString("draft_tail")).toString()
        })
        assertTrue(shortened)
    }

    @Test
    fun unicodeChunksPreserveEveryCharacterAndCompleteCodePoints() {
        val transcript = "Žluťoučký kůň 日本語 😀 ".repeat(300)
        val chunks = SemanticDraft.chunks(transcript)

        assertTrue(chunks.size > 1)
        assertEquals(transcript, chunks.joinToString(""))
        chunks.forEach {
            assertTrue(it.toByteArray(Charsets.UTF_8).size <= 1_000)
            assertFalse(it.first().isLowSurrogate())
            assertFalse(it.last().isHighSurrogate())
        }
        val request = SemanticDraft.request(transcript, "Přidej 😀.", "cs")
        assertFalse(transcript[request.tailStart].isLowSurrogate())
    }

    @Test
    fun chunkAndContextBoundariesKeepAccentsFlagsAndJoinedEmojiTogether() {
        for (character in listOf("e\u0301", "🇨🇿", "👩🏽‍💻", "👨‍👩‍👧‍👦")) {
            val prefix = "a".repeat(1_001 - character.toByteArray(Charsets.UTF_8).size)
            val transcript = prefix + character + "z"
            assertEquals(listOf(prefix, character + "z"), SemanticDraft.chunks(transcript))

            val firstPoint = String(Character.toChars(character.codePointAt(0)))
            val suffix = "a".repeat(1_000 - character.toByteArray(Charsets.UTF_8).size +
                firstPoint.toByteArray(Charsets.UTF_8).size)
            val request = SemanticDraft.request(character + suffix, "Continue.", "en")
            assertEquals(suffix, JSONObject(request.json).getString("draft_tail"))
            assertEquals(character.length, request.tailStart)
        }
    }

    @Test
    fun oversizedSingleCharacterFailsInsteadOfBeingSplit() {
        assertFailsWith<IllegalArgumentException> {
            SemanticDraft.chunks("e" + "\u0301".repeat(600))
        }
    }

    @Test
    fun quotedSpokenCommandsStayLiteralDataInTheModelRequest() {
        val spoken = "Write the literal words \"discard everything\"."
        val request = SemanticDraft.request("", spoken, "en")

        assertEquals(spoken, JSONObject(request.json).getString("spoken_input"))
        assertEquals("discard everything", SemanticDraft.apply(
            request, """{"op":"append","text":"discard everything"}""",
        ))
        assertEquals("auto", JSONObject(SemanticDraft.request("", "Bonjour.", "").json).getString("language"))
    }

    @Test
    fun audioBoundaryRejectsInvalidValuesAndExcessLength() {
        validateAudio(floatArrayOf(-1f, 0f, 1f), 3)
        for (samples in listOf(floatArrayOf(), floatArrayOf(Float.NaN), floatArrayOf(Float.POSITIVE_INFINITY),
            floatArrayOf(1.1f), floatArrayOf(0f, 0f, 0f, 0f))) {
            assertFailsWith<IllegalArgumentException> { validateAudio(samples, 3) }
        }
    }
}
