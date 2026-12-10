package cz.localvoice.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LiveTextCleanupTest {
    @Test fun nativePreparationIsFollowedByTheNewestHypothesis() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val loading = CompletableDeferred<Unit>()
        val loaded = CompletableDeferred<Unit>()
        val textInField = CompletableDeferred<String>()
        val edited = mutableListOf<String>()
        val worker = async {
            cleanup.run(
                edit = { text, _, checkpoint ->
                    checkpoint()
                    edited += text
                    text.uppercase()
                },
                publish = { textInField.complete(it) },
                prepare = {
                    loading.complete(Unit)
                    loaded.await()
                },
            )
        }
        cleanup.offer("schůzka", "cs")
        loading.await()
        cleanup.offer("schůzka zítra", "cs")
        loaded.complete(Unit)
        val preview = textInField.await()
        cleanup.finish("schůzka zítra", "cs")

        assertEquals("SCHŮZKA ZÍTRA", worker.await())
        assertEquals("SCHŮZKA ZÍTRA", preview)
        assertEquals(listOf("schůzka zítra"), edited)
    }

    @Test fun drainingLiveCleanupWaitsForTheWorkerToClose() = runBlocking<Unit> {
        val updates = LiveTextCleanup()
        val closing = CompletableDeferred<Unit>()
        val allowClose = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val worker = async<String>(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    closing.complete(Unit)
                    allowClose.await()
                    closed.complete(Unit)
                }
            }
        }
        updates.worker = worker
        val drained = async {
            updates.retireWorker()
            assertTrue(closed.isCompleted)
        }
        closing.await()
        try {
            assertSame(worker, updates.worker)
            assertFalse(drained.isCompleted)
        } finally {
            allowClose.complete(Unit)
        }
        drained.await()
        assertNull(updates.worker)
        val finishClose = CompletableDeferred<Unit>()
        val final = updates.finishOrStart("Text po Stop", "cs") { publishFinal ->
            async {
                val text = "Čistý text"
                publishFinal(text)
                finishClose.await()
                text
            }
        }
        val finishing = checkNotNull(updates.worker)
        try {
            assertEquals("Čistý text", final.await())
            assertFalse(finishing.isCompleted)
        } finally {
            finishClose.complete(Unit)
        }
        finishing.join()
    }

    @Test fun finalTextIsAvailableWhileTheLiveWorkerCloses() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val closing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val worker = async {
            try {
                cleanup.run({ text, _, _ -> text.uppercase() }, {})
            } finally {
                closing.complete(Unit)
                release.await()
            }
        }
        cleanup.worker = worker
        val final = cleanup.finishOrStart("meet Jana", "en") { error("Reuse the live worker") }
        try {
            closing.await()
            assertTrue(final.isCompleted)
            assertEquals("MEET JANA", final.await())
            assertFalse(worker.isCompleted)
        } finally {
            release.complete(Unit)
        }
        worker.join()
    }

    @Test fun finalTextPropagatesWorkerFailure() = runBlocking<Unit> {
        supervisorScope {
            val cleanup = LiveTextCleanup()
            val failure = IllegalStateException("Could not open the model")
            cleanup.worker = async { cleanup.run({ _, _, _ -> error("The model failed to open") }, {}, { throw failure }) }
            val final = cleanup.finishOrStart("meet Jana", "en") { error("Reuse the live worker") }
            assertEquals(failure.message, assertFailsWith<IllegalStateException> { final.await() }.message)
        }
    }

    @Test fun cancellingCleanupCancelsThePendingFinalText() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val worker = async<String> { awaitCancellation() }
        cleanup.worker = worker
        val final = cleanup.finishOrStart("meet Jana", "en") { error("Reuse the live worker") }
        cleanup.cancel()
        try {
            assertFailsWith<CancellationException> { final.await() }
        } finally {
            worker.cancelAndJoin()
        }
    }

    @Test fun cancellingRetirementLeavesTheWorkerForTheRestartBarrier() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val closing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val worker = async<String>(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    closing.complete(Unit)
                    release.await()
                }
            }
        }
        cleanup.worker = worker
        val retiring = launch { cleanup.retireWorker() }
        closing.await()
        try {
            retiring.cancelAndJoin()
            assertSame(worker, cleanup.worker)
            assertFalse(worker.isCompleted)
        } finally {
            release.complete(Unit)
        }
        worker.join()
        assertTrue(worker.isCompleted)
    }

    @Test fun liveEditKeepsAnUnchangedPrefixAndTheNewestSpokenWords() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val newerStarted = CompletableDeferred<Unit>()
        val releaseNewer = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        val worker = async(start = CoroutineStart.UNDISPATCHED) {
            cleanup.run({ text, _, checkpoint ->
                when (text) {
                    "meet jana" -> {
                        started.complete(Unit)
                        release.await()
                        checkpoint()
                        "Meet Jana"
                    }
                    "meet jana tomorrow" -> {
                        newerStarted.complete(Unit)
                        releaseNewer.await()
                        checkpoint()
                        "Stale edit"
                    }
                    else -> "OK"
                }
            }, published::add)
        }
        cleanup.offer("meet jana", "en")
        started.await()
        cleanup.offer("meet jana tomorrow", "en")
        release.complete(Unit)
        newerStarted.await()

        assertEquals(listOf("Meet Jana tomorrow"), published)
        assertEquals("Meet Jana tomorrow morning", cleanup.previewText("meet jana tomorrow morning", "en"))
        assertNull(cleanup.previewText("meet janacek tomorrow", "en"))
        assertNull(cleanup.previewText("meet jana tomorrow", "cs"))

        cleanup.stopPreviews()
        cleanup.finish("meet jana tomorrow never mind just write okay", "en")
        releaseNewer.complete(Unit)
        assertEquals("OK", worker.await())
        assertEquals(listOf("Meet Jana tomorrow", "OK"), published)
    }

    @Test fun aCorrectionWaitingForAnEditorWriteUsesTheLatestTranscript() = runBlocking<Unit> {
        withTimeout(2_000) {
            val cleanup = LiveTextCleanup()
            val editorWrite = Mutex(locked = true)
            val ready = CompletableDeferred<Unit>()
            val written = CompletableDeferred<LiveTextCleanup.Preview?>()
            val worker = launch {
                cleanup.run(
                    edit = { text, _, _ ->
                        if (text != "meet jana") awaitCancellation()
                        "meet Jana"
                    },
                    publish = {
                        ready.complete(Unit)
                        editorWrite.withLock { written.complete(cleanup.currentPreview()) }
                    },
                )
            }
            try {
                cleanup.offer("meet jana", "en")
                ready.await()
                assertFalse(written.isCompleted)
                cleanup.offer("meet jana tomorrow", "en")
                editorWrite.unlock()

                assertEquals(LiveTextCleanup.Preview("meet Jana tomorrow", "meet jana tomorrow"), written.await())
                cleanup.offer("call jan instead", "en")
                assertNull(cleanup.currentPreview())
                cleanup.offer("meet jana tomorrow morning", "en")
                assertEquals(LiveTextCleanup.Preview("meet Jana tomorrow morning", "meet jana tomorrow morning"),
                    cleanup.currentPreview())
                cleanup.discardPreview()
                assertNull(cleanup.currentPreview())
                cleanup.offer("meet jana tomorrow morning", "en")
                cleanup.stopPreviews()
                assertNull(cleanup.currentPreview())
            } finally {
                worker.cancelAndJoin()
            }
        }
    }

    @Test fun stopSkipsQueuedPreviewsWhileWaitingForFinalRecognition() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val edited = mutableListOf<String>()
        val published = mutableListOf<String>()
        val worker = async(start = CoroutineStart.UNDISPATCHED) {
            cleanup.run({ text, _, _ ->
                edited += text
                if (text == "active preview") {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
                text.uppercase()
            }, published::add)
        }
        cleanup.offer("active preview", "en")
        started.await()
        cleanup.offer("active preview and another sentence", "en")
        assertTrue(cleanup.stopPreviews())
        withTimeout(2_000) { cancelled.await() }
        assertEquals(listOf("active preview"), edited)
        assertEquals(emptyList(), published)

        cleanup.finish("final correction", "en")
        assertEquals("FINAL CORRECTION", worker.await())
        assertEquals(listOf("active preview", "final correction"), edited)
        assertEquals(listOf("FINAL CORRECTION"), published)
    }

    @Test fun failedPartialDoesNotPreventCleaningTheFinalHypothesis() = runBlocking<Unit> {
        supervisorScope {
            val cleanup = LiveTextCleanup()
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val failed = CompletableDeferred<Unit>()
            val published = mutableListOf<String>()
            val worker = async(start = CoroutineStart.UNDISPATCHED) {
                cleanup.run({ text, _, _ ->
                    if (text == "unstable partial") {
                        started.complete(Unit)
                        release.await()
                        failed.complete(Unit)
                        error("Unsupported provisional correction")
                    }
                    text.uppercase()
                }, published::add)
            }
            cleanup.offer("unstable partial", "en")
            started.await()
            release.complete(Unit)
            failed.await()
            cleanup.finish("final hypothesis", "en")

            assertEquals("FINAL HYPOTHESIS", worker.await())
            assertEquals(listOf("FINAL HYPOTHESIS"), published)
        }
    }

    @Test fun discardingAPreviewCancelsTheEditAndAllowsANewHypothesis() = runBlocking<Unit> {
        withTimeout(2_000) {
            val cleanup = LiveTextCleanup(revisionWindowMs = 0)
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val published = CompletableDeferred<String>()
            val worker = async {
                cleanup.run(
                    edit = { text, _, _ ->
                        if (text == "old hypothesis") {
                            started.complete(Unit)
                            try {
                                awaitCancellation()
                            } finally {
                                cancelled.complete(Unit)
                            }
                        }
                        text.uppercase()
                    },
                    publish = { published.complete(it) },
                )
            }
            cleanup.offer("old hypothesis", "en")
            started.await()
            cleanup.discardPreview()
            cancelled.await()
            assertNull(cleanup.currentPreview())
            assertFalse(published.isCompleted)
            cleanup.offer("revised hypothesis", "en")
            assertEquals("REVISED HYPOTHESIS", published.await())
            cleanup.finish("revised hypothesis", "en")
            assertEquals("REVISED HYPOTHESIS", worker.await())
        }
    }

    @Test fun waitingWorkerReceivesEachNewHypothesisBeforeItsFirstCheckpoint() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val published = mutableListOf<String>()
        cleanup.offer("early preview", "en")
        val worker = async(Dispatchers.Unconfined) {
            cleanup.run({ text, _, checkpoint ->
                checkpoint()
                text.uppercase()
            }, published::add)
        }
        cleanup.offer("later preview", "en")
        cleanup.finish("final correction", "en")

        assertEquals("FINAL CORRECTION", worker.await())
        assertEquals(listOf("EARLY PREVIEW", "LATER PREVIEW", "FINAL CORRECTION"), published)
    }

    @Test fun failedFinalStillPropagatesInsteadOfKeepingAnEarlierResult() = runBlocking<Unit> {
        supervisorScope {
            val cleanup = LiveTextCleanup()
            cleanup.offer("partial hypothesis", "en")
            val worker = async(Dispatchers.Unconfined) {
                cleanup.run({ text, _, _ ->
                    if (text == "final hypothesis") error("Final cleanup failed")
                    "provisional result"
                }, {})
            }
            cleanup.finish("final hypothesis", "en")
            val error = assertFailsWith<IllegalStateException> { worker.await() }
            assertEquals("Final cleanup failed", error.message)
        }
    }

    @Test fun skipsSupersededInferenceAndDrainsTheFinalHypothesis() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val started = CompletableDeferred<Unit>()
        val cancelling = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val edited = mutableListOf<String>()
        val finished = mutableListOf<String>()
        val published = mutableListOf<String>()
        val worker = async(start = CoroutineStart.UNDISPATCHED) {
            cleanup.run({ text, _, checkpoint ->
                edited += text
                if (edited.size == 1) {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) {
                            cancelling.complete(Unit)
                            release.await()
                        }
                    }
                }
                withContext(Dispatchers.Default) { checkpoint() }
                finished += text
                text.uppercase()
            }, published::add)
        }
        cleanup.offer("old hypothesis", "en")
        started.await()
        cleanup.offer("old hypothesis with more words", "en")
        cleanup.stopPreviews()
        try {
            cleanup.finish("final hypothesis", "en")
            withTimeout(2_000) { cancelling.await() }
            assertEquals(listOf("old hypothesis"), edited)
            assertTrue(published.isEmpty())

            release.complete(Unit)
            assertEquals("FINAL HYPOTHESIS", worker.await())
            assertEquals(listOf("old hypothesis", "final hypothesis"), edited)
            assertEquals(listOf("final hypothesis"), finished)
            assertEquals(listOf("FINAL HYPOTHESIS"), published)
            assertFailsWith<IllegalStateException> { cleanup.offer("late partial", "en") }
        } finally {
            release.complete(Unit)
            worker.cancelAndJoin()
        }
    }

    @Test fun changedLiveHypothesisCancelsAnIncompatibleEditBeforeStop() = runBlocking<Unit> {
        withTimeout(2_000) {
            val cleanup = LiveTextCleanup()
            val started = CompletableDeferred<Unit>()
            val reedited = CompletableDeferred<String>()
            val worker = async {
                cleanup.run({ text, _, _ ->
                    if (text == "old hypothesis") {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                    text.uppercase()
                }, { reedited.complete(it) })
            }
            try {
                cleanup.offer("old hypothesis", "en")
                started.await()
                cleanup.offer("revised hypothesis", "en")
                assertEquals("REVISED HYPOTHESIS", reedited.await())
                cleanup.finish("revised hypothesis", "en")
                assertEquals("REVISED HYPOTHESIS", worker.await())
            } finally {
                worker.cancelAndJoin()
            }
        }
    }

    @Test fun aBurstOfRevisionsStartsCleanupOnlyForTheLatestText() = runBlocking<Unit> {
        withTimeout(2_000) {
            val cleanup = LiveTextCleanup()
            val edited = mutableListOf<String>()
            val published = CompletableDeferred<String>()
            val worker = async(Dispatchers.Unconfined) {
                cleanup.run({ text, _, _ ->
                    edited.add(text)
                    if (text != "Please call Hana tomorrow.") awaitCancellation()
                    text
                }, { published.complete(it) })
            }
            try {
                cleanup.offer("Please call Anna.", "en")
                assertEquals(listOf("Please call Anna."), edited)
                cleanup.offer("Please call Hana.", "en")
                cleanup.offer("Please call Hana tomorrow.", "en")
                assertEquals("Please call Hana tomorrow.", published.await())
                assertEquals(listOf("Please call Anna.", "Please call Hana tomorrow."), edited)
                cleanup.finish("Please call Hana tomorrow.", "en")
                assertEquals("Please call Hana tomorrow.", worker.await())
            } finally {
                worker.cancelAndJoin()
            }
        }
    }

    @Test fun finalSubmissionSkipsTheRevisionWindowAfterStop() = runBlocking<Unit> {
        withTimeout(2_000) {
            val cleanup = LiveTextCleanup(revisionWindowMs = 60_000)
            val edited = mutableListOf<String>()
            val worker = async(Dispatchers.Unconfined) {
                cleanup.run({ text, _, _ ->
                    edited.add(text)
                    if (text == "old hypothesis") awaitCancellation()
                    text
                }, {})
            }
            try {
                cleanup.offer("old hypothesis", "en")
                cleanup.offer("revised hypothesis", "en")
                assertEquals(listOf("old hypothesis"), edited)
                cleanup.stopPreviews()
                cleanup.finish("final hypothesis", "en")
                assertEquals("final hypothesis", worker.await())
                assertEquals(listOf("old hypothesis", "final hypothesis"), edited)
            } finally {
                worker.cancelAndJoin()
            }
        }
    }

    @Test fun identicalFinalDuringInferenceReusesThatInferenceInsteadOfRestarting() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        var calls = 0
        val worker = async(start = CoroutineStart.UNDISPATCHED) {
            cleanup.run({ text, _, checkpoint ->
                calls++
                started.complete(Unit)
                release.await()
                checkpoint()
                text.uppercase()
            }, published::add)
        }
        cleanup.offer("same hypothesis", "en")
        started.await()
        cleanup.stopPreviews()
        cleanup.finish("same hypothesis", "en")
        release.complete(Unit)

        assertEquals("SAME HYPOTHESIS", worker.await())
        assertEquals(1, calls)
        assertEquals(listOf("SAME HYPOTHESIS"), published)
    }

    @Test fun intentionalEmptyResultSurvivesAndIdenticalFinalReusesTheResult() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val published = CompletableDeferred<Unit>()
        var calls = 0
        val worker = async(start = CoroutineStart.UNDISPATCHED) {
            cleanup.run({ _, _, _ -> calls++; "" }, { published.complete(Unit) })
        }
        cleanup.offer("discard this dictation", "en")
        published.await()
        cleanup.finish("discard this dictation", "en")

        assertEquals("", worker.await())
        assertEquals(1, calls)
    }

    @Test fun shortenedPreviewIsOfferedOnlyAtStopAndReusesTheCompletedEdit() = runBlocking<Unit> {
        for (completedBeforeStop in listOf(true, false)) {
            supervisorScope {
                val cleanup = LiveTextCleanup()
                val release = CompletableDeferred<Unit>()
                val prefix = "přines modrou"
                val continuation = " promiň zelenou složku"
                val transcript = prefix + continuation
                val proposal = "Přines zelenou složku."
                val published = mutableListOf<String>()
                var calls = 0
                val worker = async(Dispatchers.Unconfined) {
                    cleanup.run({ text, _, _ ->
                        if (text == prefix) text.replaceFirstChar { it.uppercase() } else {
                            calls++
                            release.await()
                            throw ShortenedDictation(proposal)
                        }
                    }, published::add)
                }
                cleanup.offer(prefix, "cs")
                cleanup.offer(transcript, "cs")
                assertEquals(1, calls)
                if (completedBeforeStop) release.complete(Unit)
                assertEquals(LiveTextCleanup.Preview("Přines modrou$continuation", transcript), cleanup.currentPreview())
                cleanup.stopPreviews()
                cleanup.finish(transcript, "cs")
                release.complete(Unit)

                assertEquals(proposal, assertFailsWith<ShortenedDictation> { worker.await() }.proposal)
                assertEquals(1, calls)
                assertEquals(listOf("Přines modrou"), published)
            }
        }
    }

    @Test fun changedFinalDoesNotReuseShortenedPreview() = runBlocking<Unit> {
        for ((finalText, language) in listOf("more speech follows" to "en", "more speech" to "cs")) {
            val cleanup = LiveTextCleanup()
            val requests = mutableListOf<Pair<String, String>>()
            val worker = async(Dispatchers.Unconfined) {
                cleanup.run({ text, lang, _ ->
                    requests += text to lang
                    if (text == "more speech" && lang == "en") throw ShortenedDictation("shortened")
                    text
                }, {})
            }
            cleanup.offer("more speech", "en")
            cleanup.stopPreviews()
            cleanup.finish(finalText, language)

            assertEquals(finalText, worker.await())
            assertEquals(listOf("more speech" to "en", finalText to language), requests)
        }
    }

    @Test fun cancellationDuringInferenceNeverPublishesItsResult() = runBlocking<Unit> {
        val cleanup = LiveTextCleanup()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val published = mutableListOf<String>()
        val worker = async(start = CoroutineStart.UNDISPATCHED) {
            cleanup.run({ _, _, _ ->
                started.complete(Unit)
                release.await()
                "stale"
            }, published::add)
        }
        cleanup.offer("hello", "en")
        started.await()
        worker.cancel()
        cleanup.cancel()
        release.complete(Unit)
        worker.join()
        assertEquals(emptyList(), published)
    }
}
