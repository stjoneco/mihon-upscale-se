package eu.kanade.tachiyomi.util.waifu2x

import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.waifu2x.SeResolutionPolicy.Size
import io.mockk.every
import io.mockk.spyk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.InMemoryPreferenceStore.InMemoryPreference
import tachiyomi.core.common.preference.Preference

class SeResolutionPolicyTest {
    private val portrait = SeViewport.capture(1200, 1800, SeViewport.Fit.INSIDE)
    private val automatic = SeProfile(SeProfile.Mode.AUTOMATIC, 9)
    private val restore = SeProfile(SeProfile.Mode.RESTORE, 9)

    @Test
    fun `automatic uses the fitted display and limits output without shrinking input`() {
        for ((width, expected) in listOf(400 to 800, 600 to 1200, 720 to 1200, 800 to 1200)) {
            val source = Size(width, width * 3 / 2)
            val decision = decide(source)
            assertEquals(Size(1200, 1800), decision.display)
            assertEquals(Size(expected, expected * 3 / 2), decision.output)
        }
        for (width in listOf(1000, 1200, 1440)) {
            val decision = decide(Size(width, width * 3 / 2))
            assertEquals("adequate_resolution", decision.reason)
            assertNull(decision.output)
        }
    }

    @Test
    fun `manual restoration accepts a screen-sized page and retains its dimensions`() {
        val source = Size(1200, 1800)
        val decision = decide(source, profile = restore)
        assertEquals("explicit_restoration", decision.reason)
        assertEquals(source, decision.output)
        assertEquals(Size(1440, 1200), decide(Size(1440, 1200), profile = restore).output)
    }

    @Test
    fun `a tall webtoon is never squeezed into screen height and eligible segments preserve exact geometry`() {
        val webtoon = SeViewport.capture(1200, 1920, SeViewport.Fit.WEBTOON)
        val strip = decide(Size(800, 10000), webtoon)
        assertEquals(Size(1200, 15000), strip.display)
        assertNull(strip.output)
        for (height in listOf(1999, 2000, 447)) {
            val segment = decide(Size(800, height), webtoon)
            assertEquals(Size(1600, height * 2), segment.output)
            assertEquals(Size(800, height), decide(Size(800, height), webtoon, restore).output)
        }
        assertEquals(webtoon, SeViewport.capture(1200, 650, SeViewport.Fit.WEBTOON))
    }

    @Test
    fun `landscape fit and a spread slot use the measured physical bounds`() {
        val landscape = SeViewport.capture(1920, 1200, SeViewport.Fit.INSIDE)
        val slot = SeViewport.capture(1920 / 2, 1200, SeViewport.Fit.INSIDE)
        assertEquals(Size(800, 1200), decide(Size(600, 900), landscape).display)
        assertEquals(Size(960, 640), decide(Size(600, 400), slot).display)
        assertEquals(Size(1800, 1200), decide(Size(600, 400), landscape).display)
        val fitWidth = SeViewport.capture(1920, 1200, SeViewport.Fit.WIDTH)
        assertEquals(Size(1920, 2880), decide(Size(600, 900), fitWidth).display)
        val original = SeViewport.capture(1920, 1200, SeViewport.Fit.ORIGINAL)
        assertNull(decide(Size(600, 900), original).output)
    }

    @Test
    fun `unknown viewport falls back to native scale but invalid sizes and budgets are rejected`() {
        val fallback = decide(Size(600, 900), null)
        assertEquals("viewport_unknown_native_scale", fallback.reason)
        assertEquals(Size(1200, 1800), fallback.output)
        assertEquals("invalid_dimensions", decide(Size(-1, 900)).reason)
        assertNull(SeViewport.capture(0, 900, SeViewport.Fit.INSIDE))
        assertEquals("pixel_limit", decide(Size(1200, 1800), profile = restore.copy(megapixels = 6)).reason)
        assertEquals("texture_limit", decide(Size(1200, 1800), profile = restore, texture = 2048).reason)
        assertEquals("memory_budget", decide(Size(1200, 1800), profile = restore, heap = 128L shl 20).reason)
    }

    @Test
    fun `mode viewport bucket and budget distinguish caches and manual settings are untouched`() {
        val store = spyk(InMemoryPreferenceStore())
        val ints = mutableMapOf<String, Preference<Int>>()
        val booleans = mutableMapOf<String, Preference<Boolean>>()
        every { store.getInt(any(), any()) } answers {
            ints.getOrPut(firstArg()) { InMemoryPreference(firstArg(), null, secondArg()) }
        }
        every { store.getBoolean(any(), any()) } answers {
            booleans.getOrPut(firstArg()) { InMemoryPreference(firstArg(), null, secondArg()) }
        }
        val prefs = spyk(ReaderPreferences(store))
        every { prefs.realCuganProcessingBackend() } returns InMemoryPreference(
            "backend", null, Waifu2x.PROCESSING_BACKEND_VULKAN,
        )
        prefs.realCuganNoiseLevel().set(3)
        prefs.realCuganScale().set(4)
        prefs.inkFilter().set(true)
        prefs.realCuganFp16Arithmetic().set(true)
        val manual = ImageEnhancementCache.getConfigHash(prefs)
        assertNull(prefs.seProfile())
        assertEquals(manual, ImageEnhancementCache.getConfigHash(prefs, portrait))
        prefs.seProfileMode().set(1)
        val active = ImageEnhancementCache.getConfigHash(prefs, portrait)
        assertNotEquals(manual, active)
        assertEquals(active, ImageEnhancementCache.getConfigHash(prefs, SeViewport.capture(1205, 1809, SeViewport.Fit.INSIDE)))
        assertNotEquals(active, ImageEnhancementCache.getConfigHash(prefs, SeViewport.capture(1920, 1200, SeViewport.Fit.INSIDE)))
        assertNotEquals(active, ImageEnhancementCache.getConfigHash(prefs))
        prefs.sePixelLimit().set(6)
        assertNotEquals(active, ImageEnhancementCache.getConfigHash(prefs, portrait))
        prefs.sePixelLimit().set(9)
        prefs.seProfileMode().set(2)
        assertNotEquals(active, ImageEnhancementCache.getConfigHash(prefs, portrait))
        prefs.seProfileMode().set(0)
        assertEquals(3, prefs.realCuganNoiseLevel().get())
        assertEquals(4, prefs.realCuganScale().get())
        assertTrue(prefs.inkFilter().get())
        assertTrue(prefs.realCuganFp16Arithmetic().get())
        assertEquals(manual, ImageEnhancementCache.getConfigHash(prefs, portrait))
    }

    @Test
    fun `the preset uses the existing FP32 Vulkan route without mandatory FP16 features`() {
        assertEquals(Waifu2x.PROCESSING_BACKEND_VULKAN, SeProfile.BACKEND)
        assertEquals(1, SeProfile.PRECISION)
        assertFalse(SeProfile.FP16_ARITHMETIC)
        assertEquals(
            if (eu.kanade.tachiyomi.BuildConfig.DEBUG) Waifu2x.MODEL_ARTCNN else Waifu2x.MODEL_REAL_ESRGAN_ANIME,
            SeProfile.MODEL,
        )
        assertEquals(2, SeProfile.SCALE)
        assertEquals(128, SeProfile.TILE)
        assertEquals(0, SeProfile.NOISE)
        assertFalse(SeProfile.INK)
    }

    @Test
    fun `ArtCNN cache identity uses its fixed execution settings and revisions`() {
        val model = Waifu2x.MODEL_ARTCNN
        val key = ImageEnhancementCache.getConfigHash(0, 2, model, precision = 1)
        assertEquals(
            key,
            ImageEnhancementCache.getConfigHash(
                3, 4, model, maxWidth = 600, tileSize = 256, precision = 0,
                fp16Arithmetic = true, processingBackend = Waifu2x.PROCESSING_BACKEND_QUALCOMM_NPU, inkFilter = true,
            ),
        )
        assertTrue(key.contains("artcnn-${Waifu2x.ARTCNN_REVISION}_w90"))
        assertFalse(key == ImageEnhancementCache.getConfigHash(0, 2, 18, precision = 1))
        assertEquals(2, ImageEnhancementCache.getEffectiveScale(model, 4))
    }

    private fun decide(
        source: Size,
        viewport: SeViewport? = portrait,
        profile: SeProfile = automatic,
        texture: Int = 8192,
        heap: Long = 256L shl 20,
    ) = SeResolutionPolicy.decide(source, viewport, profile, texture, heap, inputBytesPerPixel = 4)
}
