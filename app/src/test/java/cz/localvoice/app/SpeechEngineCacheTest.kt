package cz.localvoice.app

import android.content.ComponentCallbacks2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SpeechEngineCacheTest {
    private val context = RuntimeEnvironment.getApplication()
    private val orukeet = requireNotNull(ModelCatalog.byId(ModelCatalog.ORUKEET_MODEL_ID))
    private val zipformer = requireNotNull(ModelCatalog.byId("zipformer-en-streaming"))
    private val gemma = requireNotNull(ModelCatalog.byId(ModelCatalog.GEMMA_E2B_MODEL_ID))
    private val released = mutableListOf<ModelSpec>()
    private var free = 4L * 1_024 * 1_024 * 1_024
    private val cache = SpeechEngineCache(CoroutineScope(Dispatchers.Unconfined), freeBytes = { free })

    private fun engine(model: ModelSpec, threads: Int = 2) =
        SpeechEngine(SpeechEngine.Key(model, null, threads)) { released += model }

    @Test fun theNextDictationWithTheSameModelTakesTheLoadedEngine() {
        val engine = engine(orukeet)
        cache.keep(context, engine)
        assertTrue(cache.holds(orukeet))

        assertSame(engine, cache.take(engine.key))
        assertFalse(cache.holds(orukeet))
        // The new owner releases it. The cache must not free memory that is in use.
        cache.release()
        assertEquals(emptyList(), released)
    }

    @Test fun openingAnotherModelOrConfigurationReleasesTheIdleOneFirst() {
        cache.keep(context, engine(orukeet))
        assertNull(cache.take(engine(zipformer).key))
        assertEquals(listOf(orukeet), released)

        cache.keep(context, engine(orukeet, threads = 2))
        assertNull(cache.take(engine(orukeet, threads = 4).key))
        assertEquals(listOf(orukeet, orukeet), released)
    }

    @Test fun aPhoneWithoutSpareMemoryReleasesTheModelRightAway() {
        free = orukeet.totalBytes
        cache.keep(context, engine(orukeet))
        assertFalse(cache.holds(orukeet))
        assertEquals(listOf(orukeet), released)
        // A small model still fits.
        cache.keep(context, engine(zipformer))
        assertTrue(cache.holds(zipformer))
    }

    @Test fun cleanupKeepsOnlyASpeechModelThatFitsBesideIt() {
        val smallPhone = 5_765_952L * 1_024
        cache.keep(context, engine(zipformer))
        cache.release { ModelCatalog.allowsLiveCleanup(it, gemma, smallPhone) }
        assertTrue(cache.holds(zipformer))

        cache.keep(context, engine(orukeet))
        cache.release { ModelCatalog.allowsLiveCleanup(it, gemma, smallPhone) }
        assertFalse(cache.holds(orukeet))
    }

    @Test fun anUnusedModelLeavesMemoryOnItsOwn() = runBlocking<Unit> {
        val expired = CompletableDeferred<Unit>()
        val cache = SpeechEngineCache(CoroutineScope(Dispatchers.Default), lifetimeMs = 80) { free }
        cache.keep(context, SpeechEngine(engine(orukeet).key) { expired.complete(Unit) })
        withTimeout(5_000) { expired.await() }
        assertFalse(cache.holds(orukeet))
    }

    @Test fun androidCanReclaimTheIdleModelButHidingTheDashboardKeepsIt() {
        cache.keep(context, engine(orukeet))
        context.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue(cache.holds(orukeet))
        context.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertFalse(cache.holds(orukeet))
        assertEquals(listOf(orukeet), released)
    }
}
