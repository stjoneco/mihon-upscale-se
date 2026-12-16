package eu.kanade.tachiyomi.util.image

import android.graphics.Bitmap
import android.os.Build
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

/** One worker; bitmap rows are read before writing, including when filtering in place. */
internal object FastRestoration {
    const val PROFILE_MODE = 3
    /** Encoding of the cached Edge result. Lossy WebP 90 removed more than the filter added (2B). */
    enum class Codec(val key: String, val format: Bitmap.CompressFormat, val quality: Int) {
        WEBP90("w90", Bitmap.CompressFormat.WEBP_LOSSY, 90),
        WEBP95("w95", Bitmap.CompressFormat.WEBP_LOSSY, 95),
        LOSSLESS("wll", Bitmap.CompressFormat.WEBP_LOSSLESS, 100),
    }

    private const val KEY_PREFIX = "fast3-edge-native-"

    // Mutable only for the .dev benchmark; production uses the defaults.
    @Volatile internal var codec = Codec.WEBP95
    @Volatile internal var swapDurationMs = 0L

    /** Encoding is part of the identity: older fast1/fast2 WebP90 entries never match. */
    val CACHE_KEY: String get() = KEY_PREFIX + codec.key

    fun isKey(configHash: String) = configHash.startsWith(KEY_PREFIX)

    fun codecFor(configHash: String): Codec? =
        if (isKey(configHash)) Codec.entries.firstOrNull { configHash == KEY_PREFIX + it.key } else null
    val available: Boolean get() = BuildConfig.DEBUG
    enum class Recipe { BASELINE, EDGE, BALANCED }

    fun limitReason(width: Int, height: Int, maxSide: Int, heapBytes: Long): String? {
        val pixels = width.toLong() * height
        return when {
            width < 3 || height < 3 -> "fast_small_image"
            width > maxSide || height > maxSide -> "fast_texture_limit"
            pixels > 4_000_000L -> "fast_pixel_limit"
            pixels * 16 > heapBytes / 6 -> "fast_memory_budget"
            else -> null
        }
    }

    // Leave wide gamut, HDR and transparency to the original renderer, without a
    // round trip through the sRGB getPixels API or lossy WebP.
    fun supports(source: Bitmap): Boolean =
        source.config == Bitmap.Config.ARGB_8888 && source.colorSpace?.isSrgb == true && !source.hasAlpha() &&
            (Build.VERSION.SDK_INT < 34 || !source.hasGainmap())

    suspend fun apply(
        source: Bitmap,
        deblock: Boolean = true,
        recipe: Recipe = Recipe.BASELINE,
        timing: ((String, Long) -> Unit)? = null,
    ): Bitmap? {
        if (!supports(source) || source.width < 3 || source.height < 3) return null
        val context = currentCoroutineContext()
        context.ensureActive()
        val started = if (timing != null) System.nanoTime() else 0L
        val result = source.copy(Bitmap.Config.ARGB_8888, true) ?: throw IllegalStateException("Fast bitmap copy failed")
        var keep = false
        try {
            timing?.invoke("copy", System.nanoTime() - started)
            val width = source.width
            val rows = Array(3) { IntArray(width) }
            val light = Array(3) { IntArray(width) }
            val output = IntArray(width)
            fun read(slot: Int, y: Int) {
                val row = rows[slot]
                result.getPixels(row, 0, width, 0, y, width, 1)
                for (x in row.indices) {
                    val color = row[x]
                    light[slot][x] = (77 * (color ushr 16 and 255) + 150 * (color ushr 8 and 255) +
                        29 * (color and 255) + 128) ushr 8
                }
            }
            fun filter(smooth: Boolean): Boolean {
                val passStart = if (timing != null) System.nanoTime() else 0L
                var changed = false
                read(0, 0)
                read(1, 1)
                for (y in 1 until result.height - 1) {
                    context.ensureActive()
                    val above = (y - 1) % 3
                    val middle = y % 3
                    val below = (y + 1) % 3
                    read(below, y + 1)
                    val colors = rows[middle]
                    val center = light[middle]
                    val top = light[above]
                    val bottom = light[below]
                    output[0] = colors[0]
                    output[width - 1] = colors[width - 1]
                    var changedRow = false
                    for (x in 1 until width - 1) {
                        val c = center[x]
                        val l = center[x - 1]
                        val r = center[x + 1]
                        val u = top[x]
                        val d = bottom[x]
                        val low = minOf(c, minOf(l, r), minOf(u, d))
                        val high = maxOf(c, maxOf(l, r), maxOf(u, d))
                        val contrast = high - low
                        val detail = 4 * c - l - r - u - d
                        val shift = if (recipe != Recipe.BASELINE) {
                            directionalShift(c, l, r, u, d, smooth)
                        } else if (smooth) {
                            // Only weak discontinuities; no assumption about the origin of a JPEG grid.
                            if (contrast in 3..20) (-detail / 6).coerceIn(-3, 3) else 0
                        } else {
                            // Sharpen slopes, not extrema, weak block noise or isolated hard edges.
                            val threshold = if (deblock) 24 else 12
                            if (contrast in threshold..112 && abs(detail) >= 8) {
                                (detail / 8).coerceIn(-5, 5).coerceIn(low - c, high - c)
                            } else {
                                0
                            }
                        }
                        val color = colors[x]
                        var next = color
                        if (shift != 0) {
                            // A common RGB offset corrects lightness without changing channel differences.
                            val red = color ushr 16 and 255
                            val green = color ushr 8 and 255
                            val blue = color and 255
                            val safe = shift.coerceIn(-minOf(red, green, blue), 255 - maxOf(red, green, blue))
                            next = color + safe * 0x010101
                        }
                        output[x] = next
                        changedRow = changedRow || next != color
                    }
                    if (changedRow) {
                        result.setPixels(output, 0, width, 0, y, width, 1)
                        changed = true
                    }
                }
                timing?.invoke(if (smooth) "deblock" else "sharpen", System.nanoTime() - passStart)
                return changed
            }
            val softened = recipe != Recipe.EDGE && deblock && filter(smooth = true)
            keep = filter(smooth = false) || softened
            return result.takeIf { keep }
        } finally {
            if (!keep) result.recycle()
        }
    }

    private fun directionalShift(c: Int, l: Int, r: Int, u: Int, d: Int, smooth: Boolean): Int {
        val horizontal = abs(r - l)
        val vertical = abs(d - u)
        val acrossX = horizontal >= vertical
        val a = if (acrossX) l else u
        val b = if (acrossX) r else d
        val low = minOf(a, b)
        val high = maxOf(a, b)
        val contrast = high - low
        val across = if (acrossX) vertical else horizontal
        val detail = 2 * c - a - b
        if (smooth) {
            val sideA = if (acrossX) u else l
            val sideB = if (acrossX) d else r
            if (contrast !in 5..18 || maxOf(abs(c - sideA), abs(c - sideB)) > 2 ||
                minOf(abs(c - a), abs(c - b)) > 1
            ) return 0
            return (-detail / 4).coerceIn(-3, 3)
        }
        // Restore a slope along its dominant axis; leave extrema, isolated lines
        // and crossed textures alone rather than treating them as blur or noise.
        if (contrast !in 20..192 || c <= low || c >= high || contrast * 3 < across * 4) return 0
        return (detail / 3).coerceIn(-7, 7).coerceIn(low - c, high - c)
    }
}
