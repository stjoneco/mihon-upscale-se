package eu.kanade.tachiyomi.util.image

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancementCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@RunWith(AndroidJUnit4::class)
class FastRestorationTest {
    @Test
    fun codecIsPartOfTheKeyAndTheLosslessWriterKeepsPixels() = runBlocking {
        val previous = FastRestoration.codec
        val keys = try {
            FastRestoration.Codec.entries.associateWith { FastRestoration.codec = it; FastRestoration.CACHE_KEY }
        } finally {
            FastRestoration.codec = previous
        }
        assertEquals(3, keys.values.toSet().size)
        keys.forEach { (codec, key) -> assertEquals(codec, FastRestoration.codecFor(key)) }
        assertNull(FastRestoration.codecFor("fast2-edge-native"))
        assertNull(FastRestoration.codecFor("fast1-light-native"))
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        ImageEnhancementCache.init(context)
        val chapter = System.nanoTime()
        val key = keys.getValue(FastRestoration.Codec.LOSSLESS)
        val source = opaque(33, 21)
        val pixels = IntArray(33 * 21) { Color.rgb(it * 7 % 256, it * 13 % 256, it * 29 % 256) }
        source.setPixels(pixels, 0, 33, 0, 0, 33, 21)
        val done = kotlinx.coroutines.CompletableDeferred<eu.kanade.tachiyomi.util.waifu2x.EnhancementOutcome>()
        try {
            assertTrue(ImageEnhancementCache.enqueueSaveToCache(
                9_000_042L, chapter, 0, key, requireNotNull(source.copy(Bitmap.Config.ARGB_8888, false)),
                attempt = eu.kanade.tachiyomi.util.waifu2x.EnhancementAttempt { done.complete(it.outcome) },
            ))
            assertEquals(eu.kanade.tachiyomi.util.waifu2x.EnhancementOutcome.SUCCESS, kotlinx.coroutines.withTimeout(10_000) { done.await() })
            val file = requireNotNull(ImageEnhancementCache.getCachedImage(9_000_042L, chapter, 0, key))
            assertNull(ImageEnhancementCache.getCachedImage(9_000_042L, chapter, 0, keys.getValue(FastRestoration.Codec.WEBP95)))
            val decoded = requireNotNull(android.graphics.BitmapFactory.decodeFile(file.path))
            try {
                val actual = IntArray(pixels.size)
                decoded.getPixels(actual, 0, 33, 0, 0, 33, 21)
                assertTrue(pixels.contentEquals(actual))
            } finally {
                decoded.recycle()
            }
        } finally {
            source.recycle()
            ImageEnhancementCache.clearChapterCache(9_000_042L, chapter)
        }
    }

    @Test
    fun edgeRecipeKeepsExtremaAndChromaWhileSharpeningASlope() = runBlocking {
        val columns = intArrayOf(42, 42, 61, 130, 145, 145, 145)
        val source = opaque(columns.size, 5)
        source.setPixels(IntArray(columns.size * 5) {
            val luma = columns[it % columns.size]
            Color.rgb(luma + 10, luma, luma - 10)
        }, 0, columns.size, 0, 0, columns.size, 5)
        try {
            val restored = requireNotNull(FastRestoration.apply(source, recipe = FastRestoration.Recipe.EDGE))
            try {
                assertEquals(source.getPixel(1, 2), restored.getPixel(1, 2))
                assertEquals(source.getPixel(4, 2), restored.getPixel(4, 2))
                val shoulder = restored.getPixel(2, 2)
                assertEquals(54, Color.green(shoulder))
                assertEquals(10, Color.red(shoulder) - Color.green(shoulder))
                assertEquals(10, Color.green(shoulder) - Color.blue(shoulder))
            } finally {
                restored.recycle()
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun weakStepChangesButBordersChromaAndSourceSurvive() = runBlocking {
        val source = opaque(7, 5)
        // Padded source rows and an odd bitmap width; the filter uses logical rows.
        val colors = IntArray(11 * 5) { index ->
            val g = if (index % 11 < 3) 94 else 110
            Color.rgb(g + 20, g, g - 10)
        }
        source.setPixels(colors, 0, 11, 0, 0, 7, 5)
        try {
            val result = requireNotNull(FastRestoration.apply(source))
            try {
                assertEquals(7, result.width)
                assertEquals(5, result.height)
                assertEquals(colors[2], source.getPixel(2, 2))
                val restored = result.getPixel(2, 2)
                assertTrue(Color.green(restored) in 95..97)
                assertEquals(20, Color.red(restored) - Color.green(restored))
                assertEquals(10, Color.green(restored) - Color.blue(restored))
                for (x in 0 until 7) {
                    assertEquals(source.getPixel(x, 0), result.getPixel(x, 0))
                    assertEquals(source.getPixel(x, 4), result.getPixel(x, 4))
                }
                for (y in 0 until 5) {
                    assertEquals(source.getPixel(0, y), result.getPixel(0, y))
                    assertEquals(source.getPixel(6, y), result.getPixel(6, y))
                }
            } finally {
                result.recycle()
            }
        } finally {
            source.recycle()
        }
    }

    @Test
    fun flatGradientHardEdgeSmallImageAndTransparentOriginalAreNotPublished() = runBlocking {
        val page = opaque(7, 5)
        val small = opaque(2, 3)
        val transparent = Bitmap.createBitmap(7, 5, Bitmap.Config.ARGB_8888)
        try {
            page.eraseColor(Color.BLUE)
            assertNull(FastRestoration.apply(page))
            for (y in 0 until 5) for (x in 0 until 7) {
                val light = x * 10 + y * 2
                page.setPixel(x, y, Color.rgb(light, light, light))
            }
            assertNull(FastRestoration.apply(page))
            for (y in 0 until 5) for (x in 0 until 7) {
                page.setPixel(x, y, if (x < 3) Color.WHITE else Color.BLACK)
            }
            assertNull(FastRestoration.apply(page))
            assertNull(FastRestoration.apply(small))
            transparent.setPixel(2, 2, Color.argb(12, 180, 20, 65))
            val pixel = transparent.getPixel(2, 2)
            assertNull(FastRestoration.apply(transparent))
            assertEquals(pixel, transparent.getPixel(2, 2))
        } finally {
            page.recycle()
            small.recycle()
            transparent.recycle()
        }
    }

    @Test
    fun cancellationBetweenPassesDoesNotConsumeTheOriginal() = runBlocking {
        val source = opaque(9, 7).apply { eraseColor(Color.rgb(90, 60, 45)) }
        val job = Job()
        try {
            val failure = runCatching {
                withContext(job) {
                    FastRestoration.apply(source) { part, _ -> if (part == "deblock") job.cancel() }
                }
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertTrue(!source.isRecycled)
            assertEquals(Color.rgb(90, 60, 45), source.getPixel(4, 3))
        } finally {
            job.cancel()
            source.recycle()
        }
    }

    @Test
    fun fastCacheIsIndependentOfNeuralSettings() {
        val prefs = Injekt.get<ReaderPreferences>()
        val mode = prefs.seProfileMode()
        val model = prefs.realCuganModel()
        val oldMode = mode.get()
        val oldModel = model.get()
        try {
            mode.set(0)
            val manual = ImageEnhancementCache.getConfigHash(prefs)
            mode.set(1)
            val neural = ImageEnhancementCache.getConfigHash(prefs)
            mode.set(FastRestoration.PROFILE_MODE)
            val fast = ImageEnhancementCache.getConfigHash(prefs)
            model.set(if (oldModel == 2) 5 else 2)
            assertEquals(FastRestoration.CACHE_KEY, fast)
            assertEquals(fast, ImageEnhancementCache.getConfigHash(prefs))
            assertNotEquals(manual, fast)
            assertNotEquals(neural, fast)
        } finally {
            model.set(oldModel)
            mode.set(oldMode)
        }
    }

    private fun opaque(width: Int, height: Int): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { setHasAlpha(false) }
}
