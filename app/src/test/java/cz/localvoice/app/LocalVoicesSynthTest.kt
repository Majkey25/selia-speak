package cz.localvoice.app

import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Test

class LocalVoicesSynthTest {
    @Test fun progressCallbackHasTheExactNativeSignature() {
        val method = VoiceProgressCallback::class.java.getMethod("invoke", FloatArray::class.java)
        assertEquals(Int::class.javaObjectType, method.returnType)
        for (active in listOf(true, false)) {
            assertEquals(if (active) 1 else 0, method.invoke(VoiceProgressCallback { active }, FloatArray(1)))
        }
    }

    private val spec = LocalVoiceSpec(
        pack = LocalVoicePack(
            id = "fake", name = "Fake", languages = listOf("en-US", "en-GB", "zh"), bytes = 1,
            license = "Test", licenseUrl = "https://voices.test/LICENSE", source = "https://voices.test",
            speakers = listOf("a", "b"),
        ),
        engine = LocalVoiceEngineKind.KOKORO,
        files = listOf(LocalVoiceFile("model", "https://voices.test/model", 1, "0".repeat(64))),
        engineLanguages = mapOf("en-US" to "en-us", "en-GB" to "en-gb", "zh" to "cmn"),
    )

    private class FakeEngine(
        override val numSpeakers: Int = 2,
        val onGenerate: FakeEngine.(String, () -> Boolean) -> FloatArray = { text, _ -> FloatArray(text.length) { 1f } },
    ) : LocalVoiceEngine {
        override val sampleRate = 10
        val calls = mutableListOf<List<Any>>()
        val releases = AtomicInteger()

        override fun generate(text: String, speaker: Int, speed: Float, language: String, keepGoing: () -> Boolean): FloatArray {
            calls += listOf(text, speaker, speed, language)
            return onGenerate(text, keepGoing)
        }

        override fun release() {
            releases.incrementAndGet()
        }
    }

    private class Lease : AutoCloseable {
        val closes = AtomicInteger()
        override fun close() {
            closes.incrementAndGet()
        }
    }

    @Test
    fun generatePassesEngineLanguageAndJoinsSentencesWithPauses() {
        val engine = FakeEngine()
        LocalVoiceSynth(spec, engine, Lease()).use { synth ->
            val audio = synth.generate("Hi. Yo!", "en_gb", 1, 1.25f)
            assertEquals(listOf(listOf<Any>("Hi. Yo!", 1, 1.25f, "en-gb")), engine.calls)
            assertEquals(7, audio.size)
            assertEquals(10, synth.sampleRate)

            engine.calls.clear()
            val long = "${"a".repeat(299)}. b."
            val joined = synth.generate(long, "en", 0, 1f)
            assertEquals(listOf("${"a".repeat(299)}.", "b."), engine.calls.map { it[0] })
            assertEquals("en-us", engine.calls[0][3])
            // 300 + 2 samples, with 0.2 s of silence between them.
            assertEquals(304, joined.size)
            assertContentEquals(floatArrayOf(1f, 0f, 0f), joined.copyOfRange(299, 302))
        }
    }

    @Test
    fun invalidRequestsAreRejectedBeforeNativeCode() {
        val engine = FakeEngine()
        LocalVoiceSynth(spec, engine, Lease()).use { synth ->
            assertFailsWith<IllegalArgumentException> { synth.generate("text", "cs", 0, 1f) }
            assertFailsWith<IllegalArgumentException> { synth.generate("text", "en", 2, 1f) }
            assertFailsWith<IllegalArgumentException> { synth.generate("text", "en", -1, 1f) }
            assertFailsWith<IllegalArgumentException> { synth.generate("text", "en", 0, 0f) }
            assertFailsWith<IllegalArgumentException> { synth.generate("text", "en", 0, Float.NaN) }
            assertFailsWith<IllegalArgumentException> { synth.generate("text", "en", 0, 3f) }
            assertEquals(0, synth.generate("  \n ", "en", 0, 1f).size)
            assertTrue(engine.calls.isEmpty())
        }
    }

    @Test
    fun cancelStopsTheRunningCallOnly() {
        lateinit var synth: LocalVoiceSynth
        var cancelNext = true
        val engine = FakeEngine { text, keepGoing ->
            if (cancelNext) {
                cancelNext = false
                synth.cancel()
                assertTrue(!keepGoing(), "The native callback must report the stop")
            }
            FloatArray(text.length)
        }
        synth = LocalVoiceSynth(spec, engine, Lease())
        synth.use {
            assertFailsWith<CancellationException> { it.generate("First. Second.", "en", 0, 1f) }
            assertEquals(1, engine.calls.size)
            assertEquals(3, it.generate("New", "en", 0, 1f).size)
        }
    }

    @Test
    fun interruptedThreadStopsAndKeepsItsInterruptFlag() {
        val engine = FakeEngine()
        LocalVoiceSynth(spec, engine, Lease()).use { synth ->
            Thread.currentThread().interrupt()
            try {
                assertFailsWith<CancellationException> { synth.generate("Text.", "en", 0, 1f) }
                assertTrue(Thread.currentThread().isInterrupted)
            } finally {
                Thread.interrupted()
            }
            assertTrue(engine.calls.isEmpty())
        }
    }

    @Test
    fun closeFromAnotherThreadStopsGenerationThenFreesOnce() {
        val started = CountDownLatch(1)
        val engine = FakeEngine { _, keepGoing ->
            started.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (keepGoing() && System.nanoTime() < deadline) Thread.sleep(1)
            assertEquals(0, releases.get(), "The model must stay loaded while native code runs")
            FloatArray(1)
        }
        val lease = Lease()
        val synth = LocalVoiceSynth(spec, engine, lease)
        var failure: Throwable? = null
        val worker = thread { failure = runCatching { synth.generate("Long text.", "en", 0, 1f) }.exceptionOrNull() }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        synth.close()
        worker.join(10_000)
        assertTrue(failure is CancellationException, "Got $failure")
        synth.close()
        assertEquals(1, engine.releases.get())
        assertEquals(1, lease.closes.get())
        assertFailsWith<CancellationException> { synth.generate("Again.", "en", 0, 1f) }
    }

    @Test
    fun speakerCountMismatchReleasesTheModel() {
        val engine = FakeEngine(numSpeakers = 3)
        val lease = Lease()
        assertFailsWith<IllegalStateException> { LocalVoiceSynth(spec, engine, lease) }
        assertEquals(1, engine.releases.get())
        assertEquals(1, lease.closes.get())
    }
}
