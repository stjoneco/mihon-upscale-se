package eu.kanade.tachiyomi.ui.reader.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Log
import android.widget.TextView
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.qnn.QnnModelContexts
import eu.kanade.tachiyomi.util.waifu2x.DiagnosticStage
import eu.kanade.tachiyomi.util.waifu2x.DiagnosticEvent
import eu.kanade.tachiyomi.util.waifu2x.EnhancementDiagnostics
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancementCache
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancer
import eu.kanade.tachiyomi.util.waifu2x.Waifu2x
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ReaderEnhancementCompletionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun visibleOriginalIsEnhancedAndTheReaderShowsCompleted() = withReader { scenario, view, mangaId, chapterId, hash ->
        awaitLabel(scenario, view, context.stringResource(MR.strings.reader_status_processed))
        assertEnhancedCache(mangaId, chapterId, hash)
    }

    @Test
    fun sourceUnavailableRetriesOnceAndExportsTheSuccessfulRecovery() {
        val prefs = Injekt.get<ReaderPreferences>()
        try {
            withReader(beforeDisplay = { mangaId, chapterId ->
                EnhancementDiagnostics.start(context, prefs, null, null)
                ImageEnhancer.enhanceLazy(context, mangaId, chapterId, 0, highPriority = true) { null }
            }) { scenario, _, mangaId, chapterId, hash ->
                awaitReader(scenario) {
                    EnhancementDiagnostics.snapshot()?.events.orEmpty().any { it.stage == DiagnosticStage.ENHANCED_DRAWN }
                }
                assertEnhancedCache(mangaId, chapterId, hash)
                assertTrue(!ImageEnhancementCache.isSkipped(mangaId, chapterId, 0, hash))
                EnhancementDiagnostics.stop()
                val snapshot = requireNotNull(EnhancementDiagnostics.snapshot())
                assertEquals(1, snapshot.events.count { it.stage == DiagnosticStage.RETRY && it.detail.startsWith("scheduled") })
                assertTrue(snapshot.events.any { it.stage == DiagnosticStage.ORIGINAL_DRAWN })
                val csv = EnhancementDiagnostics.export(context, snapshot).readText()
                assertTrue(csv.contains("temporary;reason=source_unavailable"))
                assertTrue(csv.contains("recovered;retries=1"))
            }
        } finally {
            EnhancementDiagnostics.clear()
            EnhancementDiagnostics.exportFile(context).delete()
        }
    }

    @Test
    fun corruptProcessedFileRegeneratesWithoutReplacingTheOriginalSource() {
        val prefs = Injekt.get<ReaderPreferences>()
        try {
            withReader(beforeDisplay = { mangaId, chapterId ->
                EnhancementDiagnostics.start(context, prefs, null, null)
                val hash = ImageEnhancementCache.getConfigHash(prefs)
                File(context.cacheDir, "realcugan_cache/$mangaId/$chapterId/0_$hash.webp").apply {
                    parentFile!!.mkdirs()
                    writeText("invalid processed image for test")
                }
            }) { scenario, _, mangaId, chapterId, hash ->
                awaitReader(scenario) {
                    EnhancementDiagnostics.snapshot()?.events.orEmpty().any { it.stage == DiagnosticStage.ENHANCED_DRAWN }
                }
                val events = requireNotNull(EnhancementDiagnostics.snapshot()).events
                assertTrue(events.any { it.stage == DiagnosticStage.OUTCOME && "cache_corrupt_invalidated" in it.detail })
                assertTrue(events.any { it.stage == DiagnosticStage.ORIGINAL_DRAWN })
                assertEnhancedCache(mangaId, chapterId, hash)
            }
        } finally {
            EnhancementDiagnostics.clear()
        }
    }

    @Test
    fun diagnosticsSeparatesOriginalDrawInferenceSaveAndEnhancedDraw() {
        val preferences = Injekt.get<ReaderPreferences>()
        try {
            withReader(beforeDisplay = { _, _ ->
                EnhancementDiagnostics.start(context, preferences, null, null)
            }) { scenario, _, _, _, _ ->
                awaitReader(scenario) {
                    EnhancementDiagnostics.snapshot()?.events.orEmpty().any { it.stage == DiagnosticStage.ENHANCED_DRAWN }
                }
                val events = requireNotNull(EnhancementDiagnostics.snapshot()).events
                val original = events.first { it.stage == DiagnosticStage.ORIGINAL_DRAWN }
                val processed = events.first { it.stage == DiagnosticStage.PROCESSED }
                val saved = events.first { it.stage == DiagnosticStage.SAVED }
                val recovered = events.first { it.stage == DiagnosticStage.RECOVERED }
                val drawn = events.first { it.stage == DiagnosticStage.ENHANCED_DRAWN }
                assertTrue(listOf(original, processed, saved, recovered, drawn).zipWithNext().all { (a, b) -> a.ms <= b.ms })
                assertTrue(listOf(original, processed, saved, recovered, drawn).all { it.page == drawn.page })
                assertTrue(events.any { it.stage == DiagnosticStage.ENGINE && it.detail.startsWith("Vulkan") })
            }
        } finally {
            EnhancementDiagnostics.clear()
        }
    }

    @Test
    fun diagnosticsRecordsResolutionSkipFor600By900InputWithoutClaimingInference() {
        val preferences = Injekt.get<ReaderPreferences>()
        try {
            withReader(
                beforeDisplay = { _, _ -> EnhancementDiagnostics.start(context, preferences, null, null) },
                width = 600,
                height = 900,
                skipMaxWidth = 599,
            ) { scenario, _, _, _, _ ->
                awaitReader(scenario) {
                    val stages = EnhancementDiagnostics.snapshot()?.events.orEmpty().map { it.stage }
                    DiagnosticStage.ORIGINAL_DRAWN in stages && DiagnosticStage.SKIPPED in stages
                }
                val events = requireNotNull(EnhancementDiagnostics.snapshot()).events
                assertTrue(events.any { it.stage == DiagnosticStage.DECODED && it.width == 600 && it.height == 900 })
                assertTrue(events.any { it.stage == DiagnosticStage.SKIPPED && it.detail == "resolution_threshold" })
                assertTrue(events.none { it.stage == DiagnosticStage.INFER_STARTED || it.stage == DiagnosticStage.ENHANCED_DRAWN })
            }
        } finally {
            EnhancementDiagnostics.clear()
        }
    }

    @Test
    fun diagnosticsRecordsIncompatibleBackendAndKeepsTheOriginal() {
        val preferences = Injekt.get<ReaderPreferences>()
        try {
            withReader(
                beforeDisplay = { _, _ -> EnhancementDiagnostics.start(context, preferences, null, null) },
                processingBackend = Waifu2x.PROCESSING_BACKEND_QUALCOMM_NPU,
                model = 3,
            ) { scenario, _, _, _, _ ->
                awaitReader(scenario) {
                    EnhancementDiagnostics.snapshot()?.events.orEmpty().any { it.detail == "backend_model_incompatible" }
                }
                val events = requireNotNull(EnhancementDiagnostics.snapshot()).events
                assertTrue(events.any { it.stage == DiagnosticStage.ORIGINAL_DRAWN })
                assertTrue(events.none { it.stage == DiagnosticStage.INFER_STARTED || it.stage == DiagnosticStage.ENHANCED_DRAWN })
            }
        } finally {
            EnhancementDiagnostics.clear()
        }
    }

    @Test
    fun seProfileUsesAnimeFp32AndDrawsTheSizedCache() {
        withSeProfile(1, 48, 64) { scenario, _, events ->
            awaitReader(scenario) { events().any { it.stage == DiagnosticStage.ENHANCED_DRAWN } }
            val trace = events()
            assertTrue(trace.any { it.stage == DiagnosticStage.CONFIGURATION && "Real-ESRGAN animevideov3" in it.detail })
            assertTrue(trace.any {
                it.stage == DiagnosticStage.ENGINE && it.detail.startsWith("Vulkan") &&
                    "precision=1;fp16_storage_enabled=0;fp16_arithmetic_enabled=0" in it.detail
            })
            assertTrue(trace.any { it.stage == DiagnosticStage.PREPARED && it.width == 48 && it.height == 64 })
            assertTrue(trace.any { it.stage == DiagnosticStage.SAVED && it.width == 96 && it.height == 128 })
            assertTrue(trace.any { it.stage == DiagnosticStage.RECOVERED })
        }
    }

    @Test
    fun seAutomaticKeepsSufficientSourceButExplicitRestorationUsesNativeInput() {
        withSeProfile(1, 600, 900) { scenario, _, events ->
            awaitReader(scenario) { events().any { it.stage == DiagnosticStage.SKIPPED && it.detail == "adequate_resolution" } }
            assertTrue(events().any { it.stage == DiagnosticStage.ORIGINAL_DRAWN })
            assertTrue(events().none { it.stage == DiagnosticStage.INFER_STARTED })
        }
        withSeProfile(2, 600, 900) { scenario, _, events ->
            awaitReader(scenario) { events().any { it.stage == DiagnosticStage.ENHANCED_DRAWN } }
            assertTrue(events().any { it.stage == DiagnosticStage.PREPARED && it.width == 600 && it.height == 900 })
            assertTrue(events().any { it.stage == DiagnosticStage.PROCESSED && it.width == 1200 && it.height == 1800 })
            assertTrue(events().any { it.stage == DiagnosticStage.SAVED && it.width == 600 && it.height == 900 })
        }
    }

    @Test
    fun seWebtoonRetainsHeightAndScrollOffsetAfterReplacement() {
        withSeProfile(1, 160, 900, webtoon = true) { scenario, view, events ->
            awaitReader(scenario) { events().any { it.stage == DiagnosticStage.ORIGINAL_DRAWN } }
            var originalHeight = 0
            var scrollOffset = 0
            scenario.onActivity {
                val scroll = view.parent as ScrollView
                scroll.scrollTo(0, 200)
                originalHeight = view.height
                scrollOffset = scroll.scrollY
                view.onPageSelected(true)
                view.promoteEnhancementRequest()
            }
            awaitReader(scenario) { events().any { it.stage == DiagnosticStage.ENHANCED_DRAWN } }
            scenario.onActivity {
                assertEquals(originalHeight, view.height)
                assertEquals(scrollOffset, (view.parent as ScrollView).scrollY)
                assertTrue(scrollOffset > 0)
            }
            assertTrue(events().any { it.stage == DiagnosticStage.SAVED && it.width == 320 && it.height == 1800 })
        }
    }

    @Test
    fun seStoresFewerPixelsThanManualSettingsWithIdenticalModelAndInput() {
        for (mode in listOf(0, 1)) {
            withSeProfile(mode, 240, 360) { scenario, _, events ->
                awaitReader(scenario) { events().any { it.stage == DiagnosticStage.ENHANCED_DRAWN } }
                val trace = events()
                fun event(stage: DiagnosticStage) = trace.first { it.stage == stage }
                assertTrue("Real-ESRGAN animevideov3" in event(DiagnosticStage.CONFIGURATION).detail)
                val input = event(DiagnosticStage.PREPARED)
                val native = event(DiagnosticStage.PROCESSED)
                val saved = event(DiagnosticStage.SAVED)
                assertEquals(240, input.width)
                assertEquals(360, input.height)
                assertEquals(480, native.width)
                assertEquals(720, native.height)
                assertEquals(if (mode == 0) 480 else 360, saved.width)
                assertEquals(if (mode == 0) 720 else 540, saved.height)
                val pss = trace.firstOrNull { it.stage == DiagnosticStage.DEVICE_SAMPLE }?.detail ?: "unknown"
                Log.i(
                    "SeProfileComparison",
                    "synthetic mode=$mode started_to_saved_ms=${saved.ms - event(DiagnosticStage.STARTED).ms} " +
                        "native_ms=${native.ms - event(DiagnosticStage.INFER_STARTED).ms} " +
                        "original_to_enhanced_draw_ms=${event(DiagnosticStage.ENHANCED_DRAWN).ms - event(DiagnosticStage.ORIGINAL_DRAWN).ms} " +
                        "input=${input.width}x${input.height} native=${native.width}x${native.height} saved=${saved.width}x${saved.height} $pss",
                )
            }
        }
    }

    private fun withSeProfile(
        mode: Int,
        width: Int,
        height: Int,
        webtoon: Boolean = false,
        verify: (ActivityScenario<MainActivity>, ReaderPageImageView, () -> List<DiagnosticEvent>) -> Unit,
    ) {
        val preferences = Injekt.get<ReaderPreferences>()
        try {
            withReader(
                beforeDisplay = { _, _ -> EnhancementDiagnostics.start(context, preferences, null, null) },
                width = width, height = height, seMode = mode, webtoon = webtoon,
                sizedFrame = true, tile = 128, model = Waifu2x.MODEL_REAL_ESRGAN_ANIME,
            ) { scenario, view, _, _, _ ->
                verify(scenario, view) { requireNotNull(EnhancementDiagnostics.snapshot()).events }
            }
        } finally {
            EnhancementDiagnostics.clear()
        }
    }

    @Test
    fun firstPageIsDisplayedAfterQnnAutomaticallyFallsBackToInt8() {
        assumeTrue("Integer-only Qualcomm HTP required", Waifu2x.isQualcommNpuAvailable())
        assumeTrue("Integer-only Qualcomm HTP required", QnnModelContexts.detectFp16Support(context) == false)
        val field = QnnModelContexts::class.java.getDeclaredField("mutableFp16Supported").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val fp16Supported = field.get(null) as MutableStateFlow<Boolean?>
        fp16Supported.value = null
        try {
            withReader(
                processingBackend = Waifu2x.PROCESSING_BACKEND_QUALCOMM_NPU,
                model = Waifu2x.MODEL_REAL_ESRGAN_ANIME,
                precision = 0,
            ) { scenario, view, mangaId, chapterId, hash ->
                awaitLabel(scenario, view, context.stringResource(MR.strings.reader_status_processed))
                awaitReader(scenario) {
                    view.children.filterIsInstance<SubsamplingScaleImageView>().any {
                        it.isShown && it.alpha == 1f && it.isImageLoaded && it.sWidth == 96 && it.sHeight == 128
                    }
                }
                assertEquals(false, fp16Supported.value)
                assertTrue(Waifu2x.isQnnActive())
                assertEnhancedCache(mangaId, chapterId, hash)
            }
        } finally {
            fp16Supported.value = false
        }
    }

    private fun assertEnhancedCache(mangaId: Long, chapterId: Long, hash: String) {
        val file = ImageEnhancementCache.getCachedImage(mangaId, chapterId, 0, hash)
        assertNotNull("The completion label must represent a saved enhancement", file)
        val bitmap = ImageEnhancementCache.decodeCachedImage(requireNotNull(file))
        try {
            assertNotNull(bitmap)
            assertEquals(96, bitmap!!.width)
            assertEquals(128, bitmap.height)
            assertTrue(ImageEnhancementCache.isDisplayable(bitmap))
        } finally {
            bitmap?.recycle()
        }
    }

    @Test
    fun completedCacheWithoutASavedNotificationCannotLeaveTheReaderAtZeroPercent() {
        val sourceGate = CountDownLatch(1)
        try {
            withReader(beforeDisplay = { mangaId, chapterId ->
                ImageEnhancer.enhanceLazy(context, mangaId, chapterId, 0, highPriority = true) {
                    check(sourceGate.await(30, TimeUnit.SECONDS))
                    null
                }
            }) { scenario, view, mangaId, chapterId, hash ->
                awaitLabel(scenario, view, context.stringResource(MR.strings.reader_status_preparing))
                // Reproduce a dropped Saved notification: commit valid cache bytes directly.
                val file = File(context.cacheDir, "realcugan_cache/$mangaId/$chapterId/0_$hash.webp")
                file.parentFile!!.mkdirs()
                val cached = Bitmap.createBitmap(96, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                try {
                    file.outputStream().use { assertTrue(cached.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    cached.recycle()
                }
                sourceGate.countDown()
                awaitLabel(scenario, view, context.stringResource(MR.strings.reader_status_processed))
            }
        } finally {
            sourceGate.countDown()
        }
    }

    private fun withReader(
        beforeDisplay: (Long, Long) -> Unit = { _, _ -> },
        processingBackend: Int = Waifu2x.PROCESSING_BACKEND_VULKAN,
        model: Int = 0,
        precision: Int = 1,
        width: Int = 48,
        height: Int = 64,
        skipMaxWidth: Int = 0,
        seMode: Int = 0,
        webtoon: Boolean = false,
        sizedFrame: Boolean = false,
        tile: Int = 32,
        verify: (ActivityScenario<MainActivity>, ReaderPageImageView, Long, Long, String) -> Unit,
    ) {
        val preferences = Injekt.get<ReaderPreferences>()
        val restore = mutableListOf<() -> Unit>()
        fun <T> set(preference: Preference<T>, value: T) {
            val old = preference.get()
            restore += { preference.set(old) }
            preference.set(value)
        }
        val mangaId = 9_000_040L
        val chapterId = System.nanoTime()
        var view: ReaderPageImageView? = null
        try {
            set(preferences.realCuganEnabled(), true)
            set(preferences.realCuganShowStatus(), true)
            set(preferences.realCuganProcessingBackend(), processingBackend)
            set(preferences.realCuganModel(), model)
            set(preferences.realEsrganStyle(), Waifu2x.REAL_ESRGAN_STYLE_ANIME)
            set(preferences.realCuganNoiseLevel(), 0)
            set(preferences.realCuganScale(), 2)
            set(preferences.realCuganPrecision(), precision)
            set(preferences.realCuganTileSize(), tile)
            set(preferences.realCuganSkipMaxSizeWidth(), skipMaxWidth)
            set(preferences.realCuganSkipMaxSizeHeight(), 0)
            set(preferences.inkFilter(), false)
            set(preferences.seProfileMode(), seMode)
            set(preferences.sePixelLimit(), 9)
            ImageEnhancementCache.init(context)
            val hash = ImageEnhancementCache.getConfigHash(preferences)
            ImageEnhancer.reset(0)
            beforeDisplay(mangaId, chapterId)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                for (y in 0 until this.height) {
                    for (x in 0 until this.width) setPixel(x, y, Color.rgb(40 + (x % 60) * 3, 50 + (y % 80) * 2, 90 + x % 60))
                }
            }
            val bytes = try {
                ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally {
                bitmap.recycle()
            }
            val page = ReaderPage(0, stream = { bytes.inputStream() }).apply {
                chapter = ReaderChapter(Chapter.create().copy(id = chapterId, mangaId = mangaId))
                status = Page.State.Ready
            }
            val targetMangaId = mangaId
            val targetChapterId = chapterId
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val loaded = CountDownLatch(1)
                scenario.onActivity { activity ->
                    view = ReaderPageImageView(activity, isWebtoon = webtoon).apply {
                        this.mangaId = targetMangaId
                        this.chapterId = targetChapterId
                        pageIndex = 0
                        readerPage = page
                        onImageLoaded = { loaded.countDown() }
                    }
                    if (webtoon) {
                        val host = FrameLayout(activity)
                        val scroll = ScrollView(activity)
                        scroll.addView(view, FrameLayout.LayoutParams(240, FrameLayout.LayoutParams.WRAP_CONTENT))
                        host.addView(scroll, FrameLayout.LayoutParams(240, 420))
                        activity.setContentView(host)
                    } else if (sizedFrame) {
                        val host = FrameLayout(activity)
                        host.addView(view, FrameLayout.LayoutParams(360, 540))
                        activity.setContentView(host)
                    } else {
                        activity.setContentView(view)
                    }
                    view!!.setImage(
                        Buffer().write(bytes),
                        false,
                        ReaderPageImageView.Config(zoomDuration = 1),
                        page.stream,
                    )
                    view!!.onPageSelected(true)
                }
                assertTrue(
                    "The original page must become readable before enhancement",
                    loaded.await(15, TimeUnit.SECONDS),
                )
                verify(scenario, requireNotNull(view), mangaId, chapterId, hash)
                scenario.onActivity { view?.recycle() }
            }
        } finally {
            ImageEnhancer.cancelAll("reader completion test finished")
            restore.asReversed().forEach { it() }
            ImageEnhancementCache.clearChapterCache(mangaId, chapterId)
        }
    }

    private fun awaitLabel(
        scenario: ActivityScenario<MainActivity>,
        view: ReaderPageImageView,
        expected: String,
    ) = awaitReader(scenario) {
        view.children.filterIsInstance<TextView>().firstOrNull { it.isShown }?.text?.toString() == expected
    }

    private fun awaitReader(scenario: ActivityScenario<MainActivity>, condition: () -> Boolean) = runBlocking {
        withTimeout(90_000) {
            while (true) {
                var matched = false
                scenario.onActivity { matched = condition() }
                if (matched) break
                delay(100)
            }
        }
    }
}
