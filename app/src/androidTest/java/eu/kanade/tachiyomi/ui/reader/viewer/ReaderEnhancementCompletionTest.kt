package eu.kanade.tachiyomi.ui.reader.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.PowerManager
import android.os.SystemClock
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
import eu.kanade.tachiyomi.util.image.FastRestoration
import eu.kanade.tachiyomi.util.waifu2x.DiagnosticStage
import eu.kanade.tachiyomi.util.waifu2x.DiagnosticEvent
import eu.kanade.tachiyomi.util.waifu2x.EnhancementAttempt
import eu.kanade.tachiyomi.util.waifu2x.EnhancementDiagnostics
import eu.kanade.tachiyomi.util.waifu2x.EnhancementOutcome
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancementCache
import eu.kanade.tachiyomi.util.waifu2x.ImageEnhancer
import eu.kanade.tachiyomi.util.waifu2x.Waifu2x
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
    private val perceptualInput get() = File(context.cacheDir, "perceptual-input.webp")

    @Test
    fun comparePerceptualRestorationAndCodec() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("perceptual") == "true")
        val source = perceptualInput.readBytes()
        val width = args.getString("viewportWidth", "0").toInt()
        val dir = File(context.cacheDir, "se-perceptual-kernels").apply { mkdirs() }
        val modes = listOf("original", "baseline", "edge", "balanced") +
            if (width > 0) listOf("scale_edge", "baseline_scale_edge") else emptyList()
        File(dir, "kernels.csv").bufferedWriter().use { csv ->
            csv.appendLine("kind,variant,trial,width,height,decode_us,interp_us,copy_us,deblock_us,sharpen_us,elapsed_us,codec,bytes,decoded_us")
            for (trial in 0..4) for (mode in modes) {
                val start = System.nanoTime()
                val decoded = requireNotNull(BitmapFactory.decodeByteArray(source, 0, source.size))
                val decodeUs = (System.nanoTime() - start) / 1000
                val times = mutableMapOf<String, Long>()
                var restored = decoded
                fun replace(next: Bitmap?) {
                    if (next == null || next === restored) return
                    if (restored !== decoded) restored.recycle()
                    restored = next
                }
                val recordPass = { part: String, nanos: Long ->
                    times[part] = (times[part] ?: 0) + nanos / 1000
                }
                val processing = System.nanoTime()
                try {
                    if (mode == "baseline" || mode == "baseline_scale_edge") {
                        replace(FastRestoration.apply(restored, timing = recordPass))
                    }
                    if (mode.contains("scale")) {
                        val scaleStart = System.nanoTime()
                        val h = (restored.height.toLong() * width + restored.width / 2) / restored.width
                        replace(Bitmap.createScaledBitmap(restored, width, h.toInt(), true))
                        times["interp"] = (System.nanoTime() - scaleStart) / 1000
                    }
                    if (mode.contains("edge") || mode == "balanced") {
                        val recipe = if (mode == "balanced") FastRestoration.Recipe.BALANCED else FastRestoration.Recipe.EDGE
                        replace(FastRestoration.apply(restored, recipe = recipe, timing = recordPass))
                    }
                    val total = (System.nanoTime() - processing) / 1000
                    val prefix = "$mode,$trial,${restored.width},${restored.height},$decodeUs,${times["interp"] ?: 0}," +
                        "${times["copy"] ?: 0},${times["deblock"] ?: 0},${times["sharpen"] ?: 0}"
                    csv.appendLine("filter,$prefix,$total,,")
                    val formats = listOf(
                        Triple("w90", Bitmap.CompressFormat.WEBP_LOSSY, 90),
                        Triple("w95", Bitmap.CompressFormat.WEBP_LOSSY, 95),
                        Triple("lossless", Bitmap.CompressFormat.WEBP_LOSSLESS, 100),
                        Triple("png", Bitmap.CompressFormat.PNG, 100),
                    )
                    for ((codec, format, quality) in formats) {
                        if (trial > 0 && (width > 0 || mode !in listOf("original", "baseline", "edge"))) continue
                        val file = File(dir, "$mode-$codec.${if (codec == "png") "png" else "webp"}")
                        val temp = File(dir, "measure.tmp")
                        val encodedAt = System.nanoTime()
                        temp.outputStream().use { check(restored.compress(format, quality, it)) }
                        val elapsed = (System.nanoTime() - encodedAt) / 1000
                        val decodeAt = System.nanoTime()
                        val back = requireNotNull(BitmapFactory.decodeFile(temp.path))
                        val decodedUs = (System.nanoTime() - decodeAt) / 1000
                        try {
                            if (codec == "lossless" || codec == "png") {
                                val expected = IntArray(restored.width * restored.height)
                                val actual = IntArray(expected.size)
                                restored.getPixels(expected, 0, restored.width, 0, 0, restored.width, restored.height)
                                back.getPixels(actual, 0, back.width, 0, 0, back.width, back.height)
                                check(expected.contentEquals(actual)) { "$codec changed pixels" }
                            }
                        } finally {
                            back.recycle()
                        }
                        csv.appendLine("codec,$prefix,$elapsed,$codec,${temp.length()},$decodedUs")
                        if (trial == 0) temp.copyTo(file, overwrite = true)
                        temp.delete()
                    }
                    if (trial == 0 && width == 0 && mode in listOf("original", "baseline")) {
                        capturePerceptualCache(restored, File(dir, "$mode-cache.webp"))
                    }
                } finally {
                    if (restored !== decoded) restored.recycle()
                    decoded.recycle()
                }
            }
        }
    }

    private suspend fun capturePerceptualCache(source: Bitmap, destination: File) {
        val manga = 9_000_041L
        val chapter = System.nanoTime()
        val done = CompletableDeferred<EnhancementOutcome>()
        ImageEnhancementCache.init(context)
        try {
            check(ImageEnhancementCache.enqueueSaveToCache(
                manga, chapter, 0, FastRestoration.CACHE_KEY,
                requireNotNull(source.copy(Bitmap.Config.ARGB_8888, false)),
                attempt = EnhancementAttempt { done.complete(it.outcome) },
            ))
            check(withTimeout(10_000) { done.await() } == EnhancementOutcome.SUCCESS)
            requireNotNull(ImageEnhancementCache.getCachedImage(manga, chapter, 0, FastRestoration.CACHE_KEY))
                .copyTo(destination, overwrite = true)
        } finally {
            ImageEnhancementCache.clearChapterCache(manga, chapter)
        }
    }

    @Test
    fun fastRestorationKeepsNonJpegAndReportsDeliberateSkip() {
        val prefs = Injekt.get<ReaderPreferences>()
        try {
            withReader(
                seMode = FastRestoration.PROFILE_MODE,
                preserveNativeModel = true,
                beforeDisplay = { _, _ -> EnhancementDiagnostics.start(context, prefs, null, null) },
            ) { scenario, _, mangaId, chapterId, hash ->
                awaitReader(scenario) {
                    EnhancementDiagnostics.snapshot()?.events.orEmpty().any {
                        it.stage == DiagnosticStage.OUTCOME && "deliberate_skip;reason=fast_unsupported_format" in it.detail
                    } && !ImageEnhancer.hasRequest(mangaId, chapterId, 0)
                }
                val events = requireNotNull(EnhancementDiagnostics.snapshot()).events
                assertTrue(events.any { it.detail == "fixture_original_ready" })
                assertTrue(events.none { it.stage == DiagnosticStage.FAILED || it.stage == DiagnosticStage.INIT_STARTED })
                assertNull(ImageEnhancementCache.getCachedImage(mangaId, chapterId, 0, hash))
            }
        } finally {
            EnhancementDiagnostics.clear()
        }
    }

    @Test
    fun benchmarkFastKernels() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("fastKernels") == "true")
        val root = File(context.cacheDir, "se-fast-kernels").apply { mkdirs() }
        File(root, "kernels.csv").bufferedWriter().use { csv ->
            csv.appendLine("sample,source,output,algorithm,trial,decode_us,copy_us,interpolation_us,deblock_us,sharpen_us,total_us")
            for ((w, h) in listOf(480 to 720, 600 to 900, 720 to 1280)) {
                for (sample in listOf("jpeg", "blur", "clean")) {
                    val source = benchmarkSource(w, h, sample)
                    val files = File(root, "$sample-${w}x$h").apply { mkdirs() }
                    File(files, "original.jpg").writeBytes(source)
                    for (trial in 0..4) {
                        for (algorithm in listOf("original", "bicubic", "sharpen", "combined")) {
                            val decodeStart = System.nanoTime()
                            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(source, 0, source.size))
                            val start = System.nanoTime()
                            val times = mutableMapOf<String, Long>()
                            val result = when (algorithm) {
                                "bicubic" -> requireNotNull(Waifu2x.scaleBitmapNative(bitmap, 960, (h * 960 + w / 2) / w))
                                "original" -> bitmap
                                else -> FastRestoration.apply(bitmap, deblock = algorithm == "combined") { part, nanos ->
                                    times[part] = nanos / 1_000
                                } ?: bitmap
                            }
                            val end = System.nanoTime()
                            try {
                                if (trial == 0 && algorithm != "original") {
                                    File(files, "$algorithm.webp").outputStream().use {
                                        check(result.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, it))
                                    }
                                }
                                csv.appendLine(
                                    "$sample,${w}x$h,${result.width}x${result.height},$algorithm,$trial," +
                                        "${(start - decodeStart) / 1_000},${times["copy"] ?: 0}," +
                                        "${if (algorithm == "bicubic") (end - start) / 1_000 else 0}," +
                                        "${times["deblock"] ?: 0},${times["sharpen"] ?: 0},${(end - start) / 1_000}",
                                )
                            } finally {
                                if (result !== bitmap) result.recycle()
                                bitmap.recycle()
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun validateRealPages() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("realPages") == "true")
        val input = File(context.cacheDir, "real-input")
        val out = File(context.cacheDir, "real-validation").apply { mkdirs() }
        val segmentsDir = File(context.cacheDir, "real-segments").apply { mkdirs() }
        File(out, "segments.csv").bufferedWriter().use { csv ->
            csv.appendLine("image,segment,trial,width,height,source_bytes,limit,decode_us,filter_us,encode_us,w95_bytes,decode_w95_us")
            for (file in input.listFiles().orEmpty().sortedBy { it.name }) {
                val bytes = file.readBytes()
                val split = tachiyomi.core.common.util.system.ImageUtil.splitTallImageForReader(Buffer().write(bytes))
                val parts = split ?: listOf(bytes)
                parts.forEachIndexed { index, part ->
                    val name = "${file.nameWithoutExtension}-${"%02d".format(index + 1)}"
                    File(out, "$name.src").writeBytes(part)
                    for (trial in 0..3) {
                        val decodeAt = System.nanoTime()
                        val decoded = requireNotNull(BitmapFactory.decodeByteArray(part, 0, part.size))
                        val decodeUs = (System.nanoTime() - decodeAt) / 1000
                        val limit = FastRestoration.limitReason(
                            decoded.width, decoded.height, eu.kanade.tachiyomi.util.system.GLUtil.SAFE_TEXTURE_LIMIT,
                            Runtime.getRuntime().maxMemory(),
                        ) ?: if (!FastRestoration.supports(decoded)) "fast_color_or_alpha" else ""
                        if (trial == 0 && split != null && limit.isEmpty()) File(segmentsDir, "$name.jpg").writeBytes(part)
                        val filterAt = System.nanoTime()
                        // Evaluated even when the reader would skip it, so the report can say what it avoided.
                        val edge = FastRestoration.apply(decoded, recipe = FastRestoration.Recipe.EDGE) ?: decoded
                        val filterUs = (System.nanoTime() - filterAt) / 1000
                        try {
                            val temp = File(out, "w95.tmp")
                            val encodeAt = System.nanoTime()
                            temp.outputStream().use { check(edge.compress(Bitmap.CompressFormat.WEBP_LOSSY, 95, it)) }
                            val encodeUs = (System.nanoTime() - encodeAt) / 1000
                            val backAt = System.nanoTime()
                            BitmapFactory.decodeFile(temp.path)?.recycle()
                            val backUs = (System.nanoTime() - backAt) / 1000
                            csv.appendLine(
                                "${file.name},${index + 1},$trial,${decoded.width},${decoded.height},${part.size},$limit," +
                                    "$decodeUs,$filterUs,$encodeUs,${temp.length()},$backUs",
                            )
                            if (trial == 0) {
                                temp.copyTo(File(out, "$name-w95.webp"), overwrite = true)
                                File(out, "$name-edge.png").outputStream().use {
                                    check(edge.compress(Bitmap.CompressFormat.PNG, 100, it))
                                }
                            }
                            temp.delete()
                        } finally {
                            if (edge !== decoded) edge.recycle()
                            decoded.recycle()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun benchmarkFastReader() {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("fastReader")
        assumeTrue(mode in setOf("original", "fast", "sustained", "cached", "realscroll"))
        val previousCodec = FastRestoration.codec
        val previousSwap = FastRestoration.swapDurationMs
        args.getString("fastCodec")?.let { key -> FastRestoration.codec = FastRestoration.Codec.entries.single { it.key == key } }
        args.getString("swapMs")?.let { FastRestoration.swapDurationMs = it.toLong() }
        val perceptual = args.getString("perceptual") == "true"
        val localSource = if (perceptual) perceptualInput.readBytes() else null
        val (width, height) = if (localSource != null) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(localSource, 0, localSource.size, bounds)
            listOf(bounds.outWidth, bounds.outHeight)
        } else {
            args.getString("resolution", "600x900").split('x').map(String::toInt)
        }
        val webtoon = if (perceptual) args.getString("webtoon") == "true" else height > 1000
        val enabled = mode != "original"
        val source = localSource ?: benchmarkSource(width, height, if (webtoon) "blur" else "jpeg")
        // Real reader segments (private, from cache), cycled in order; every fifth bind goes back.
        val segments = if (mode == "realscroll") {
            File(context.cacheDir, "real-segments").listFiles().orEmpty().sortedBy { it.name }.map { it.readBytes() }
        } else {
            listOf(source)
        }
        require(segments.isNotEmpty())
        val sourceOf = mutableMapOf(0 to segments[0])
        val suite = if (perceptual) "se-perceptual-reader" else "se-fast-reader"
        val output = File(
            context.cacheDir,
            "$suite/$mode-${width}x$height-$webtoon-${FastRestoration.codec.key}-${FastRestoration.swapDurationMs}",
        ).apply { mkdirs() }
        val thermal = context.getSystemService(PowerManager::class.java)
        val preferences = Injekt.get<ReaderPreferences>()
        val trials = if (mode == "sustained" || mode == "realscroll") 1 else 5
        try { repeat(trials) { run ->
            try {
                withReader(
                    beforeDisplay = { _, _ -> EnhancementDiagnostics.start(context, preferences, null, null) },
                    width = width, height = height, seMode = FastRestoration.PROFILE_MODE, webtoon = webtoon,
                    sourceBytes = segments[0], preserveNativeModel = true, enhanced = enabled,
                ) { scenario, view, mangaId, chapterId, hash ->
                    assertEquals(FastRestoration.CACHE_KEY, hash)
                    val start = SystemClock.elapsedRealtime()
                    var page = 1
                    var target = 1
                    var drawnBefore = 0
                    var framesBefore = 0
                    var nextIndex = 1
                    val diagnosticPage = mutableMapOf(0 to 1)
                    var heightBefore = 0
                    var anchor = 0
                    if (webtoon) scenario.onActivity {
                        (view.parent as ScrollView).scrollTo(0, 100)
                        heightBefore = view.height
                        anchor = (view.parent as ScrollView).scrollY
                        view.onPageSelected(true)
                        if (enabled) view.promoteEnhancementRequest()
                    }
                    do {
                        awaitReader(scenario, 10_000) {
                            check(thermal.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
                            val events = requireNotNull(EnhancementDiagnostics.snapshot()).events
                            check(events.none { it.stage == DiagnosticStage.INIT_STARTED || it.stage == DiagnosticStage.INFER_STARTED })
                            check(events.none { it.stage == DiagnosticStage.FAILED })
                            events.count { event ->
                                event.page == target && when {
                                    enabled -> event.stage == DiagnosticStage.ENHANCED_DRAWN
                                    webtoon -> event.stage == DiagnosticStage.ORIGINAL_DRAWN
                                    else -> event.detail == "fixture_original_ready"
                                }
                            } > drawnBefore
                        }
                        if (page == 1 && enabled) {
                            val events = requireNotNull(EnhancementDiagnostics.snapshot()).events
                            assertTrue(events.any { it.stage == DiagnosticStage.ENGINE && it.detail == "CPU fast" })
                            assertTrue(events.any { it.stage == DiagnosticStage.SAVED && it.width == width && it.height == height })
                            assertTrue(events.indexOfFirst { it.stage == DiagnosticStage.ORIGINAL_DRAWN } <
                                events.indexOfFirst { it.stage == DiagnosticStage.ENHANCED_DRAWN })
                            if (webtoon) scenario.onActivity {
                                assertEquals(heightBefore, view.height)
                                assertEquals(anchor, (view.parent as ScrollView).scrollY)
                            }
                            if (perceptual && !webtoon) {
                                var viewport = ""
                                scenario.onActivity {
                                    val image = view.children.filterIsInstance<SubsamplingScaleImageView>().single()
                                    viewport = "${view.width}x${view.height},${(image.scale * image.sWidth).toInt()}," +
                                        "${view.display?.refreshRate}"
                                }
                                File(output, "viewport.txt").writeText(viewport)
                            }
                            val cache = requireNotNull(ImageEnhancementCache.getCachedImage(mangaId, chapterId, 0, hash))
                            cache.copyTo(File(output, "enhanced.webp"), overwrite = true)
                            assertNotNull(ImageEnhancementCache.readCachedImage(cache))
                        }
                        if (!enabled) assertTrue(!ImageEnhancer.hasRequest(mangaId, chapterId, 0))
                        if (mode == "cached") {
                            if (page >= 4) break
                        } else if (mode !in setOf("sustained", "realscroll") || SystemClock.elapsedRealtime() - start >= 300_000) {
                            break
                        } else {
                            SystemClock.sleep((1500 - (SystemClock.elapsedRealtime() - start) % 1500).coerceAtLeast(0))
                        }
                        page++
                        val revisit = mode == "realscroll" && page % 5 == 0
                        val index = if (revisit) nextIndex - 3 else nextIndex++
                        val bytes = sourceOf.getOrPut(index) { segments[index % segments.size] }
                        target = diagnosticPage.getOrPut(index) { diagnosticPage.size + 1 }
                        val before = requireNotNull(EnhancementDiagnostics.snapshot()).events.filter { it.page == target }
                        drawnBefore = before.count { it.stage == DiagnosticStage.ENHANCED_DRAWN }
                        // A revisit already has frames; wait for one of the new binding.
                        framesBefore = before.count {
                            it.stage == DiagnosticStage.ORIGINAL_DRAWN || it.stage == DiagnosticStage.ENHANCED_DRAWN
                        }
                        if (revisit) {
                            EnhancementDiagnostics.trace(mangaId, chapterId, index, "")?.record(DiagnosticStage.INPUT, "fixture_revisit")
                        }
                        if (mode == "cached") {
                            // A stored result for the next page: the viewer reads it instead of filtering.
                            val stored = requireNotNull(ImageEnhancementCache.getCachedImage(mangaId, chapterId, 0, hash))
                            val temp = File(stored.parentFile, "copy.tmp")
                            stored.copyTo(temp, overwrite = true)
                            check(temp.renameTo(File(stored.parentFile, "${index}_$hash.webp")))
                        }
                        val next = ReaderPage(index, stream = { bytes.inputStream() }).apply {
                            chapter = ReaderChapter(Chapter.create().copy(id = chapterId, mangaId = mangaId))
                            status = Page.State.Ready
                        }
                        scenario.onActivity {
                            view.pageIndex = index
                            view.readerPage = next
                            EnhancementDiagnostics.trace(mangaId, chapterId, index, "")
                                ?.record(DiagnosticStage.INPUT, "fixture_bind")
                            view.setImage(Buffer().write(bytes), false, ReaderPageImageView.Config(zoomDuration = 1), next.stream)
                            view.onPageSelected(true)
                        }
                        if (webtoon) {
                            awaitReader(scenario, 10_000) {
                                requireNotNull(EnhancementDiagnostics.snapshot()).events.count {
                                    it.page == target && it.stage in setOf(DiagnosticStage.ORIGINAL_DRAWN, DiagnosticStage.ENHANCED_DRAWN)
                                } > framesBefore

                            }
                            scenario.onActivity {
                                view.onPageSelected(true)
                                view.promoteEnhancementRequest()
                            }
                        }
                    } while (true)
                    File(output, "duration-ms.txt").writeText((SystemClock.elapsedRealtime() - start).toString())
                }
            } finally {
                EnhancementDiagnostics.stop()
                EnhancementDiagnostics.snapshot()?.let {
                    EnhancementDiagnostics.export(context, it).copyTo(File(output, "trial-$run.csv"), overwrite = true)
                }
                EnhancementDiagnostics.clear()
            }
        } } finally {
            FastRestoration.codec = previousCodec
            FastRestoration.swapDurationMs = previousSwap
        }
    }

    /** Native output of one bundled model on private real pages, before and after the cache encoder. */
    @Test
    fun validateRealNeural() {
        val args = InstrumentationRegistry.getArguments()
        val model = args.getString("neuralModel")?.toInt() ?: return
        require(model in setOf(8, 18, Waifu2x.MODEL_REAL_ESRGAN_ANIME, Waifu2x.MODEL_ARTCNN))
        val only = args.getString("neuralInputs")?.split(',')?.toSet()
        val trials = args.getString("trials", "2").toInt().coerceIn(1, 5)
        val seconds = args.getString("seconds", "0").toInt().coerceIn(0, 360)
        val save = seconds == 0
        val input = File(context.cacheDir, "neural-input")
        val out = File(context.cacheDir, "real-neural/$model").apply { mkdirs() }
        val thermal = context.getSystemService(PowerManager::class.java)
        Waifu2x.resetRealCugan()
        try {
            File(out, "kernels.csv").bufferedWriter().use { csv ->
                csv.appendLine("model,image,trial,width,height,out_width,out_height,init_ms,native_ms,encode_w90_ms,w90_bytes,pss_kib,thermal,engine,status")
                // 1C synthetic JPEG 240×360 as the reproducible screening input.
                val inputs = input.listFiles().orEmpty().filter { only == null || it.nameWithoutExtension in only }
                    .sortedBy { it.name }.map { it.nameWithoutExtension to it.readBytes() } +
                    if (only != null && "synthetic240" in only) listOf("synthetic240" to benchmarkSource(240, 360, "jpeg")) else emptyList()
                val started = SystemClock.elapsedRealtime()
                var round = 0
                do for ((name, bytes) in inputs) {
                    for (trial in 0 until trials) {
                        check(thermal.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
                        val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                        val initAt = SystemClock.elapsedRealtime()
                        // Conservative 1C configuration: Vulkan, FP32, scale 2, block 128, no ink or denoise.
                        val ready = if (Waifu2x.isW2xExModel(model)) {
                            Waifu2x.initW2xEx(context, model, scale = 2, tileSize = 128, precision = 1)
                        } else {
                            Waifu2x.initRealESRGAN(context, 2, tileSize = 128, precision = 1)
                        }
                        val initMs = SystemClock.elapsedRealtime() - initAt
                        val observation = IntArray(5) { -1 }
                        val nativeAt = SystemClock.elapsedRealtime()
                        val result = if (!ready) null else if (Waifu2x.isW2xExModel(model)) {
                            Waifu2x.processW2xEx(decoded, trial, observation)
                        } else {
                            Waifu2x.processRealESRGAN(decoded, trial, observation)
                        }
                        val nativeMs = SystemClock.elapsedRealtime() - nativeAt
                        val pss = android.os.Debug.getPss()
                        val row = "$model,$name,${round * trials + trial},${decoded.width},${decoded.height}"
                        try {
                            if (result == null) {
                                // Keep the original and stop the batch; no repeated retries after a device loss.
                                csv.appendLine("$row,,,$initMs,$nativeMs,,,$pss,${thermal.currentThermalStatus},${observation[0]},${observation[4]}")
                                return
                            }
                            val temp = File(out, "w90.tmp")
                            val encodeAt = SystemClock.elapsedRealtime()
                            // Same call as the neural cache writer (lossy WebP 90).
                            temp.outputStream().use { check(result.compress(Bitmap.CompressFormat.WEBP_LOSSY, 90, it)) }
                            val encodeMs = SystemClock.elapsedRealtime() - encodeAt
                            csv.appendLine(
                                "$row,${result.width},${result.height},$initMs,$nativeMs,$encodeMs,${temp.length()},$pss," +
                                    "${thermal.currentThermalStatus},${observation[0]},${observation[4]}",
                            )
                            if (trial == 0 && save) {
                                temp.copyTo(File(out, "$name-w90.webp"), overwrite = true)
                                File(out, "$name.png").outputStream().use {
                                    check(result.compress(Bitmap.CompressFormat.PNG, 100, it))
                                }
                            }
                            temp.delete()
                        } finally {
                            result?.recycle()
                            decoded.recycle()
                        }
                    }
                } while (++round > 0 && SystemClock.elapsedRealtime() - started < seconds * 1000L)
            }
        } finally {
            Waifu2x.resetRealCugan()
        }
    }

    @Test
    fun benchmarkBundledModel() {
        val arguments = InstrumentationRegistry.getArguments()
        val model = arguments.getString("model")?.toInt() ?: return
        require(model in setOf(0, 2, 5, 8, 18, Waifu2x.MODEL_ARTCNN))
        val tile = arguments.getString("tile", "128").toInt()
        val noise = arguments.getString("noise", "0").toInt()
        val resolution = arguments.getString("resolution", "480x720").split('x').map(String::toInt)
        val trials = arguments.getString("trials", "3").toInt()
        val sustainedSeconds = arguments.getString("seconds", "0").toInt()
        val sample = arguments.getString("sample", "jpeg")
        val real = sample == "real"
        val waitMs = arguments.getString("waitMs", "55000").toLong().coerceIn(55_000, 300_000)
        val name = arguments.getString("name", "screen")
        require(name.matches(Regex("[a-z0-9_-]+")))
        require(tile in setOf(64, 128, 192, 256) && (noise == 0 || model == 0 && noise == 1))
        require(real || resolution.size == 2 && resolution[0] in 240..800 && resolution[1] in 360..1600)
        require(trials in 1..20 && sustainedSeconds in 0..300)
        val source = if (real) perceptualInput.readBytes() else benchmarkSource(resolution[0], resolution[1], sample)
        val (width, height) = if (real) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
            listOf(bounds.outWidth, bounds.outHeight)
        } else {
            resolution
        }
        val webtoon = if (real) arguments.getString("webtoon") == "true" else height > 1000
        val output = File(context.cacheDir, "se-model-benchmark/$name").apply { mkdirs() }
        val thermal = context.getSystemService(PowerManager::class.java)
        val preferences = Injekt.get<ReaderPreferences>()
        val started = SystemClock.elapsedRealtime()
        var index = 0
        try {
            Waifu2x.resetRealCugan()
            do {
                check(thermal.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
                val file = File(output, "trial-$index.csv")
                val trace = {
                    EnhancementDiagnostics.stop()
                    val snapshot = requireNotNull(EnhancementDiagnostics.snapshot())
                    EnhancementDiagnostics.export(context, snapshot).copyTo(file, overwrite = true)
                }
                try {
                    withReader(
                        beforeDisplay = { _, _ -> EnhancementDiagnostics.start(context, preferences, null, null) },
                        model = model, tile = tile, noise = noise, width = width, height = height,
                        sourceBytes = source, preserveNativeModel = true, webtoon = webtoon,
                        maxSize = if (real) 0 else 1600,
                    ) { scenario, view, mangaId, chapterId, _ ->
                        // Webtoon does not trigger a bitmap enhancement on the originals' first draw.
                        // Select the now-visible strip as in the existing Webtoon regression fixture.
                        if (webtoon) {
                            scenario.onActivity {
                                view.onPageSelected(true)
                                view.promoteEnhancementRequest()
                            }
                        }
                        awaitReader(scenario, waitMs) {
                            check(thermal.currentThermalStatus < PowerManager.THERMAL_STATUS_SEVERE)
                            val events = EnhancementDiagnostics.snapshot()?.events.orEmpty()
                            check(events.none { it.stage == DiagnosticStage.OUTCOME && it.detail.startsWith("unknown;") }) {
                                "Unknown enhancement outcome; see trial CSV"
                            }
                            events.any { it.stage == DiagnosticStage.ENHANCED_DRAWN }
                        }
                        if (index == 0) {
                            val config = ImageEnhancementCache.getConfigHash(preferences)
                            requireNotNull(ImageEnhancementCache.getCachedImage(mangaId, chapterId, 0, config))
                                .copyTo(File(output, "enhanced.webp"), overwrite = true)
                            File(output, "original.jpg").writeBytes(source)
                        }
                    }
                } finally {
                    if (EnhancementDiagnostics.snapshot() != null) trace()
                    EnhancementDiagnostics.clear()
                }
                index++
            } while (if (sustainedSeconds > 0) SystemClock.elapsedRealtime() - started < sustainedSeconds * 1000L else index <= trials)
        } finally {
            Waifu2x.resetRealCugan()
        }
    }

    private fun benchmarkSource(width: Int, height: Int, sample: String): ByteArray {
        require(sample in setOf("jpeg", "blur", "clean"))
        val divisor = if (sample == "blur") 2 else 1
        val drawn = Bitmap.createBitmap(width / divisor, height / divisor, Bitmap.Config.ARGB_8888)
        val image = try {
            val canvas = Canvas(drawn)
            canvas.scale(1f / divisor, 1f / divisor)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            for (y in 0 until height) {
                paint.color = Color.rgb(40 + 105 * y / height, 72 + 90 * y / height, 132 + 53 * y / height)
                canvas.drawRect(0f, y.toFloat(), width.toFloat(), y + 1f, paint)
            }
            val w = width.toFloat()
            for (row in 0 until 3) {
                val top = (row + 0.2f) * height / 3f
                paint.color = Color.rgb(61, 41, 55)
                canvas.drawOval(w * .12f, top, w * .61f, top + w * .53f, paint)
                paint.color = Color.rgb(232, 171, 133)
                canvas.drawOval(w * .15f, top + w * .03f, w * .58f, top + w * .49f, paint)
                paint.color = Color.rgb(49, 35, 50)
                canvas.drawOval(w * .23f, top + w * .18f, w * .32f, top + w * .22f, paint)
                canvas.drawOval(w * .40f, top + w * .18f, w * .49f, top + w * .22f, paint)
                canvas.drawArc(w * .30f, top + w * .29f, w * .43f, top + w * .34f, 0f, 180f, true, paint)
                paint.color = Color.rgb(248, 242, 219)
                canvas.drawRoundRect(w * .48f, top + w * .02f, w * .96f, top + w * .19f, 9f, 9f, paint)
                paint.color = Color.rgb(28, 24, 31)
                paint.textSize = w * .038f
                canvas.drawText("Texto 08 · ¿1 o l?", w * .51f, top + w * .09f, paint)
                paint.textSize = w * .025f
                canvas.drawText("Sombra y contorno", w * .51f, top + w * .14f, paint)
                paint.color = Color.rgb(211, 91, 122)
                for (line in 0 until 12) {
                    val y = top + w * .30f + line * 3f
                    canvas.drawLine(w * .67f, y, w * .92f, y - 8f, paint)
                }
            }
            Bitmap.createScaledBitmap(drawn, width, height, true)
        } catch (failure: Throwable) {
            drawn.recycle()
            throw failure
        }
        return try {
            ByteArrayOutputStream().also {
                check(image.compress(Bitmap.CompressFormat.JPEG, if (sample == "jpeg") 28 else 97, it))
            }.toByteArray()
        } finally {
            if (image !== drawn) image.recycle()
            drawn.recycle()
        }
    }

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
    fun seProfileUsesArtCnnFp32AndDrawsTheSizedCache() {
        withSeProfile(1, 49, 65) { scenario, _, events ->
            awaitReader(scenario) { events().any { it.stage == DiagnosticStage.ENHANCED_DRAWN } }
            val trace = events()
            assertTrue(trace.any { it.stage == DiagnosticStage.CONFIGURATION && Waifu2x.ARTCNN_NAME in it.detail })
            assertTrue(trace.any {
                it.stage == DiagnosticStage.ENGINE && it.detail.startsWith("Vulkan") &&
                    "precision=1;fp16_storage_enabled=0;fp16_arithmetic_enabled=0" in it.detail
            })
            assertTrue(trace.any { it.stage == DiagnosticStage.PREPARED && it.width == 49 && it.height == 65 })
            assertTrue(trace.any { it.stage == DiagnosticStage.SAVED && it.width == 98 && it.height == 130 })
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
                assertTrue(Waifu2x.ARTCNN_NAME in event(DiagnosticStage.CONFIGURATION).detail)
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
                sizedFrame = true, tile = 128, model = Waifu2x.MODEL_ARTCNN,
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
        noise: Int = 0,
        sourceBytes: ByteArray? = null,
        preserveNativeModel: Boolean = false,
        enhanced: Boolean = true,
        maxSize: Int = 1600,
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
            set(preferences.realCuganEnabled(), enhanced)
            set(preferences.realCuganShowStatus(), true)
            set(preferences.realCuganProcessingBackend(), processingBackend)
            set(preferences.realCuganModel(), model)
            set(preferences.realEsrganStyle(), Waifu2x.REAL_ESRGAN_STYLE_ANIME)
            set(preferences.realCuganNoiseLevel(), noise)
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
            if (preserveNativeModel) {
                set(preferences.realCuganFp16Arithmetic(), false)
                set(preferences.realCuganPerformanceMode(), 0)
                set(preferences.realCuganMaxSizeWidth(), maxSize)
                set(preferences.realCuganMaxSizeHeight(), maxSize)
                ImageEnhancer.reprioritizeAround(0)
            } else {
                ImageEnhancer.reset(0)
            }
            beforeDisplay(mangaId, chapterId)
            val bytes = sourceBytes ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).run {
                try {
                    for (y in 0 until this.height) {
                        for (x in 0 until this.width) setPixel(x, y, Color.rgb(40 + (x % 60) * 3, 50 + (y % 80) * 2, 90 + x % 60))
                    }
                    ByteArrayOutputStream().also { compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                } finally {
                    recycle()
                }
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
                        onImageLoaded = {
                            if (seMode == FastRestoration.PROFILE_MODE && loaded.count > 0L) {
                                EnhancementDiagnostics.trace(mangaId, chapterId, 0, "")
                                    ?.record(DiagnosticStage.INPUT, "fixture_original_ready")
                            }
                            loaded.countDown()
                        }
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
                    if (seMode == FastRestoration.PROFILE_MODE) {
                        EnhancementDiagnostics.trace(mangaId, chapterId, 0, "")?.let {
                            it.record(DiagnosticStage.INPUT, "fixture_bind")
                            it.sample(context)
                        }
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
                if (seMode == FastRestoration.PROFILE_MODE) {
                    scenario.onActivity {
                        // Request one real frame after the original-ready callback,
                        // also for the original-only control with no status changes.
                        view?.children?.forEach { it.postInvalidateOnAnimation() }
                    }
                }
                verify(scenario, requireNotNull(view), mangaId, chapterId, hash)
                scenario.onActivity { view?.recycle() }
            }
        } finally {
            ImageEnhancer.cancelAll("reader completion test finished", resetNative = !preserveNativeModel)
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

    private fun awaitReader(scenario: ActivityScenario<MainActivity>, timeout: Long = 90_000, condition: () -> Boolean) = runBlocking {
        withTimeout(timeout) {
            while (true) {
                var matched = false
                scenario.onActivity { matched = condition() }
                if (matched) break
                delay(100)
            }
        }
    }
}
