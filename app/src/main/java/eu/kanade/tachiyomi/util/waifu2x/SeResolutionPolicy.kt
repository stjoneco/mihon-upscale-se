package eu.kanade.tachiyomi.util.waifu2x

import eu.kanade.tachiyomi.BuildConfig
import kotlin.math.roundToInt

/** Physical pixels, bucketed to keep tiny layout changes out of cache identities. */
data class SeViewport private constructor(val width: Int, val height: Int, val fit: Fit) {
    enum class Fit { INSIDE, WIDTH, HEIGHT, FILL, ORIGINAL, WEBTOON }

    internal val cacheId get() = "${fit.name.lowercase()}-${width}x$height"

    companion object {
        fun capture(width: Int, height: Int, fit: Fit): SeViewport? {
            if (width <= 0 || (height <= 0 && fit != Fit.WIDTH && fit != Fit.WEBTOON)) return null
            fun bucket(value: Int) = if (value < 120) value else (value / 60) * 60
            return SeViewport(
                bucket(width),
                if (fit == Fit.WIDTH || fit == Fit.WEBTOON) 0 else bucket(height),
                fit,
            )
        }
    }
}

internal data class SeProfile(val mode: Mode, val megapixels: Int) {
    enum class Mode { AUTOMATIC, RESTORE }

    fun cacheKey(base: String, viewport: SeViewport?): String =
        "se1-${mode.name.lowercase()}-p$megapixels-${viewport?.cacheId ?: "unknown"}_$base"

    companion object {
        val MODEL = if (BuildConfig.DEBUG) Waifu2x.MODEL_ARTCNN else Waifu2x.MODEL_REAL_ESRGAN_ANIME
        const val STYLE = Waifu2x.REAL_ESRGAN_STYLE_ANIME
        const val BACKEND = Waifu2x.PROCESSING_BACKEND_VULKAN
        const val SCALE = 2
        const val TILE = 128
        const val PRECISION = 1 // Existing FP32 route; no packed/storage/arithmetic FP16 requested.
        const val NOISE = 0
        const val FP16_ARITHMETIC = false
        const val INK = false
        const val DEFAULT_MEGAPIXELS = 9
        val pixelLimits = listOf(4, 6, DEFAULT_MEGAPIXELS)

        fun fromPreferences(mode: Int, megapixels: Int): SeProfile? {
            val selected = Mode.entries.getOrNull(mode - 1) ?: return null
            return SeProfile(selected, megapixels.takeIf { it in pixelLimits } ?: DEFAULT_MEGAPIXELS)
        }
    }
}

internal object SeResolutionPolicy {
    data class Size(val width: Int, val height: Int)

    data class Decision(val display: Size?, val output: Size?, val reason: String)

    private val outputBuckets = intArrayOf(600, 900, 1200, 1600, 1920)

    fun decide(
        source: Size,
        viewport: SeViewport?,
        profile: SeProfile,
        textureLimit: Int,
        heapLimitBytes: Long,
        inputBytesPerPixel: Int,
    ): Decision {
        if (source.width <= 0 || source.height <= 0) return Decision(null, null, "invalid_dimensions")
        val display = viewport?.let { displaySize(source, it) }
        if (profile.mode == SeProfile.Mode.AUTOMATIC && display != null &&
            source.width.toLong() * 5 >= display.width.toLong() * 4
        ) {
            return Decision(display, null, "adequate_resolution")
        }

        // Budget the actual intermediate allocation, not the smaller bitmap saved to disk.
        val nativeWidth = source.width.toLong() * SeProfile.SCALE
        val nativeHeight = source.height.toLong() * SeProfile.SCALE
        if (nativeWidth > textureLimit || nativeHeight > textureLimit) {
            return Decision(display, null, "texture_limit")
        }
        val outputPixels = nativeWidth * nativeHeight
        if (outputPixels > profile.megapixels * 1_000_000L) return Decision(display, null, "pixel_limit")

        val inputPixels = source.width.toLong() * source.height
        val estimate = inputPixels * (inputBytesPerPixel.coerceAtLeast(4) + 16L) +
            outputPixels * 4L + SeProfile.TILE * SeProfile.TILE * 64L
        if (estimate > heapLimitBytes / 3) return Decision(display, null, "memory_budget")

        val native = Size(nativeWidth.toInt(), nativeHeight.toInt())
        if (display == null) return Decision(null, native, "viewport_unknown_native_scale")
        // Different segment heights must all retain the same exact width/height multiplier.
        if (viewport.fit == SeViewport.Fit.WEBTOON) {
            val output = if (profile.mode == SeProfile.Mode.RESTORE && native.width > display.width) source else native
            return Decision(display, output, "webtoon_exact_ratio")
        }
        val displayLimit = display.width.coerceAtMost(outputBuckets.last())
        val bucket = outputBuckets.lastOrNull { it <= displayLimit && it * 10L >= displayLimit * 9L }
        val outputWidth = (bucket ?: displayLimit).coerceIn(source.width, native.width)
        val output = proportional(source, outputWidth)
        val reason = if (profile.mode == SeProfile.Mode.RESTORE) "explicit_restoration" else "automatic_upscale"
        return Decision(display, output, reason)
    }

    private fun displaySize(source: Size, viewport: SeViewport): Size {
        val widthFromHeight = (viewport.height.toDouble() * source.width / source.height).roundToInt().coerceAtLeast(1)
        val width = when (viewport.fit) {
            SeViewport.Fit.WIDTH, SeViewport.Fit.WEBTOON -> viewport.width
            SeViewport.Fit.HEIGHT -> widthFromHeight
            SeViewport.Fit.INSIDE -> minOf(viewport.width, widthFromHeight)
            SeViewport.Fit.FILL -> maxOf(viewport.width, widthFromHeight)
            SeViewport.Fit.ORIGINAL -> source.width
        }
        return proportional(source, width)
    }

    private fun proportional(source: Size, width: Int) =
        Size(width, (source.height.toDouble() * width / source.width).roundToInt().coerceAtLeast(1))
}
