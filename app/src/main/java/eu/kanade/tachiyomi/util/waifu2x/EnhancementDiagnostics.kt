package eu.kanade.tachiyomi.util.waifu2x

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.AtomicFile
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.Writer
import java.util.UUID
import kotlin.math.ceil

internal enum class DiagnosticStage {
    DISABLED, QUEUED, STARTED, INPUT, DEVICE_SAMPLE, DECODE_STARTED, DECODED, RESOLUTION, CONFIGURATION, ELIGIBLE,
    OUTCOME, RETRY, FAST_PASS, VIEWER_CACHE_EVENT, SWAP_STARTED, SWAP_FINISHED,
    PREPARE_STARTED, PREPARED, INIT_STARTED, INIT_FINISHED, INFER_STARTED, ENGINE,
    PROCESSED, POSTPROCESSED, WRITE_STARTED, ENCODED, SAVED, READ_STARTED, RECOVERED,
    ASSIGNED, ORIGINAL_DRAWN, ENHANCED_DRAWN, SKIPPED, CANCELLED, FAILED, STALE, UNKNOWN,
}

internal data class DiagnosticPage(val manga: Long, val chapter: Long, val index: Int, val variant: String)

internal data class DiagnosticEvent(
    val ms: Long,
    val page: Int,
    val attempt: Int?,
    val variant: String,
    val configuration: Int?,
    val stage: DiagnosticStage,
    val detail: String,
    val width: Int?,
    val height: Int?,
)

/** No source identifiers leave this store. Once full, retain the intact prefix and count drops. */
internal class DiagnosticSession(
    val id: String,
    private val clock: () -> Long,
    private val limit: Int = 8_192,
) {
    private val started = clock()
    private val pages = mutableMapOf<DiagnosticPage, Int>()
    private val configurations = mutableMapOf<String, Int>()
    private val events = mutableListOf<DiagnosticEvent>()
    private val metadata = linkedMapOf<String, String>()
    private var attempts = 0
    private var dropped = 0
    private var stopped: Long? = null
    private var nextSample = started

    @Synchronized
    fun trace(key: DiagnosticPage, attempt: Boolean): DiagnosticTrace? {
        if (stopped != null || key.index < 0 || key.manga < 0 || key.chapter < 0) return null
        if (events.size >= limit || (key !in pages && pages.size >= limit)) {
            dropped++
            return null
        }
        val page = pages.getOrPut(key) { pages.size + 1 }
        val variant = when {
            "webtoon_seg_" in key.variant -> "segment"
            "wide_left" in key.variant -> "left"
            "wide_right" in key.variant -> "right"
            key.variant.isEmpty() -> "whole"
            else -> "other"
        }
        return DiagnosticTrace(this, page, if (attempt) ++attempts else null, variant)
    }

    @Synchronized
    fun configuration(value: String): Int? {
        if (stopped != null || configurations.size >= limit) return null
        return configurations.getOrPut(value) { configurations.size + 1 }
    }

    @Synchronized
    fun record(trace: DiagnosticTrace, stage: DiagnosticStage, detail: String, width: Int?, height: Int?) {
        if (stopped != null) return
        if (events.size >= limit) {
            dropped++
            return
        }
        events += DiagnosticEvent(
            clock() - started, trace.page, trace.attempt, trace.variant, trace.configuration, stage, detail, width, height,
        )
    }

    @Synchronized
    fun claimSample(): Boolean {
        val now = clock()
        if (stopped != null || now < nextSample) return false
        nextSample = now + 5_000
        return true
    }

    @Synchronized
    fun putMetadata(values: Map<String, String>) {
        metadata.putAll(values)
    }

    @Synchronized
    fun stop() {
        if (stopped == null) stopped = clock()
    }

    @Synchronized
    fun snapshot() = DiagnosticSnapshot(id, (stopped ?: clock()) - started, events.toList(), metadata.toMap(), dropped)
}

internal class DiagnosticTrace internal constructor(
    private val session: DiagnosticSession,
    internal val page: Int,
    internal val attempt: Int?,
    internal val variant: String,
) {
    @Volatile internal var configuration: Int? = null
        private set

    fun configured(hash: String): DiagnosticTrace = apply {
        configuration = session.configuration(hash)
    }

    fun record(stage: DiagnosticStage, detail: String = "", width: Int? = null, height: Int? = null) {
        session.record(this, stage, detail, width, height)
    }

    fun sample(context: Context) {
        if (!session.claimSample()) return
        EnhancementDiagnostics.sample(context, this)
    }
}

internal data class DiagnosticSnapshot(
    val id: String,
    val durationMs: Long,
    val events: List<DiagnosticEvent>,
    val metadata: Map<String, String>,
    val dropped: Int,
) {
    fun summary(): DiagnosticSummary {
        val byStage = events.groupBy { it.stage }
        val starts = byStage[DiagnosticStage.STARTED].orEmpty().associateBy { it.attempt }
        val processed = byStage[DiagnosticStage.PROCESSED].orEmpty()
        val durations = processed.mapNotNull { result ->
            starts[result.attempt]?.let { result.ms - it.ms }
        }.sorted()
        fun percentile(p: Double) = durations.getOrNull(ceil(p * durations.size).toInt() - 1)
        fun pages(stage: DiagnosticStage) = byStage[stage].orEmpty().map { it.page }.toSet()
        val drawn = events.filter {
            it.stage == DiagnosticStage.ORIGINAL_DRAWN || it.stage == DiagnosticStage.ENHANCED_DRAWN
        }.groupBy { it.page }.mapValues { (_, frames) -> frames.first().ms }
        val eligible = byStage[DiagnosticStage.ELIGIBLE].orEmpty()
            .groupBy { it.page }
            .filter { (page, inputs) -> page in drawn && inputs.map { it.configuration }.distinct().size == 1 }
            .mapValues { (_, inputs) -> inputs.first().configuration }
        val saved = byStage[DiagnosticStage.SAVED].orEmpty().groupBy { it.page }
        val early = eligible.count { (page, config) ->
            saved[page].orEmpty().any { it.configuration == config && it.ms < drawn.getValue(page) }
        }
        val engines = byStage[DiagnosticStage.ENGINE].orEmpty()
        return DiagnosticSummary(
            processed = pages(DiagnosticStage.PROCESSED).size,
            presented = pages(DiagnosticStage.ENHANCED_DRAWN).size,
            skipped = pages(DiagnosticStage.SKIPPED).size,
            cancelled = pages(DiagnosticStage.CANCELLED).size,
            errors = byStage[DiagnosticStage.FAILED].orEmpty().size,
            medianMs = percentile(0.5),
            p95Ms = percentile(0.95),
            pagesPerSecond = if (durationMs > 0) pages(DiagnosticStage.PROCESSED).size * 1_000.0 / durationMs else null,
            firstImprovedMs = byStage[DiagnosticStage.ENHANCED_DRAWN]?.firstOrNull()?.ms,
            early = early,
            eligible = eligible.size,
            engine = engines.lastOrNull()?.detail?.substringBefore(';'),
            model = engines.lastOrNull()?.let { engine ->
                byStage[DiagnosticStage.CONFIGURATION]?.lastOrNull { it.attempt == engine.attempt }
                    ?.detail?.substringBefore(';')?.substringAfter('=')
            },
            dropped = dropped,
        )
    }

    fun writeCsv(writer: Writer, build: String) {
        fun row(vararg cells: Any?) {
            writer.appendLine(cells.joinToString(",") { cell ->
                val text = cell?.toString().orEmpty()
                if (text.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
                    "\"${text.replace("\"", "\"\"")}\""
                } else {
                    text
                }
            })
        }
        row("kind", "session", "build", "page", "attempt", "variant", "configuration", "elapsed_ms", "stage", "detail", "width", "height")
        metadata.forEach { (name, value) -> row("metadata", id, build, null, null, null, null, null, name, value, null, null) }
        row("metadata", id, build, null, null, null, null, durationMs, "dropped", dropped, null, null)
        events.forEach {
            row("event", id, build, it.page, it.attempt, it.variant, it.configuration, it.ms, it.stage, it.detail, it.width, it.height)
        }
    }
}

internal data class DiagnosticSummary(
    val processed: Int,
    val presented: Int,
    val skipped: Int,
    val cancelled: Int,
    val errors: Int,
    val medianMs: Long?,
    val p95Ms: Long?,
    val pagesPerSecond: Double?,
    val firstImprovedMs: Long?,
    val early: Int,
    val eligible: Int,
    val engine: String?,
    val model: String?,
    val dropped: Int,
)

internal object EnhancementDiagnostics {
    enum class State { EMPTY, RUNNING, STOPPED }

    @Volatile private var active: DiagnosticSession? = null
    private var last: DiagnosticSession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(State.EMPTY)
    val state = mutableState.asStateFlow()
    val isRunning get() = active != null
    val sessionId get() = active?.id

    fun trace(manga: Long, chapter: Long, page: Int, variant: String, attempt: Boolean = false): DiagnosticTrace? =
        active?.trace(DiagnosticPage(manga, chapter, page, variant), attempt)

    @Synchronized
    fun start(context: Context, prefs: ReaderPreferences, refreshRate: Float?, displayMode: String?) {
        if (active != null) return
        val fast = prefs.fastRestoration()
        val session = DiagnosticSession(UUID.randomUUID().toString(), SystemClock::elapsedRealtime)
        val settings = mapOf(
            "se_profile_mode" to prefs.seProfileMode().get().toString(),
            "se_pixel_limit_mp" to prefs.sePixelLimit().get().toString(),
            "requested_backend" to if (fast) "CPU fast" else prefs.realCuganProcessingBackend().get().toString(),
            "requested_model" to if (fast) "Fast Restoration (SE)" else modelName(
                if (prefs.seProfile() != null) SeProfile.MODEL else prefs.realCuganModel().get(),
                prefs.realEsrganStyle().get(),
            ),
            "requested_precision" to if (fast) "sRGB 8-bit" else prefs.realCuganPrecision().get().toString(),
            "requested_scale" to if (fast) "1" else prefs.realCuganScale().get().toString(),
            "noise" to prefs.realCuganNoiseLevel().get().toString(),
            "tile" to prefs.realCuganTileSize().get().toString(),
            "fp16_arithmetic_requested" to prefs.realCuganFp16Arithmetic().get().toString(),
            "process_limit" to "${prefs.realCuganMaxSizeWidth().get()}x${prefs.realCuganMaxSizeHeight().get()}",
            "skip_limit" to "${prefs.realCuganSkipMaxSizeWidth().get()}x${prefs.realCuganSkipMaxSizeHeight().get()}",
            "performance_mode" to prefs.realCuganPerformanceMode().get().toString(),
        )
        active = session
        last = session
        mutableState.value = State.RUNNING
        val app = context.applicationContext
        scope.launch {
            val memory = ActivityManager.MemoryInfo()
            val hasMemory = runCatching { app.getSystemService(ActivityManager::class.java).getMemoryInfo(memory) }.isSuccess
            session.putMetadata(
                settings + mapOf(
                    "manufacturer" to Build.MANUFACTURER,
                    "model" to Build.MODEL,
                    "soc" to if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "unknown",
                    "android" to "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                    "abi" to Build.SUPPORTED_ABIS.joinToString(";"),
                    "ram_total_bytes" to if (hasMemory) memory.totalMem.toString() else "unknown",
                    "ram_available_bytes" to if (hasMemory) memory.availMem.toString() else "unknown",
                    "display_px" to (displayMode ?: "unknown"),
                    "display_hz" to (refreshRate?.toString() ?: "unknown"),
                    "thermal_start" to thermal(app),
                ),
            )
            if (fast) return@launch
            val gpu = runCatching { Waifu2x.diagnosticGpu() }.getOrNull()
            session.putMetadata(
                listOf(
                    "vulkan_device_available", "vulkan_gpu", "vulkan_api", "vulkan_driver_raw",
                    "fp16_packed_supported", "fp16_storage_supported", "fp16_arithmetic_supported",
                    "vulkan_extensions",
                ).mapIndexed { index, name -> name to (gpu?.getOrNull(index) ?: "unknown") }.toMap(),
            )
        }
    }

    @Synchronized
    fun stop() {
        active?.stop()
        active = null
        if (last != null) mutableState.value = State.STOPPED
    }

    @Synchronized
    fun clear() {
        stop()
        last = null
        mutableState.value = State.EMPTY
    }

    fun snapshot(): DiagnosticSnapshot? = synchronized(this) { last }?.snapshot()

    fun exportFile(context: Context): File = File(context.cacheDir, "mihon-se-diagnostics.csv")

    fun export(context: Context, snapshot: DiagnosticSnapshot): File {
        val file = exportFile(context)
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            val writer = stream.bufferedWriter()
            snapshot.writeCsv(writer, "${BuildConfig.VERSION_NAME}:${BuildConfig.COMMIT_SHA}")
            writer.flush()
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        return file
    }

    fun sample(context: Context, trace: DiagnosticTrace) {
        val app = context.applicationContext
        scope.launch {
            val pss = runCatching { Debug.getPss().toString() }.getOrDefault("unknown")
            trace.record(DiagnosticStage.DEVICE_SAMPLE, "pss_kib=$pss;thermal=${thermal(app)}")
        }
    }

    private fun thermal(context: Context): String = if (Build.VERSION.SDK_INT >= 29) {
        runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus.toString() }
            .getOrDefault("unknown")
    } else {
        "unknown"
    }

    fun modelName(model: Int, style: Int): String = when (model) {
        0 -> "Real-CUGAN SE"
        1 -> "Real-CUGAN Pro"
        2 -> if (style == 1) "Real-ESRGAN v3 photo" else "Real-ESRGAN animevideov3"
        3 -> "Waifu2x Nose"
        4 -> "Waifu2x"
        5 -> "Waifu2x Upconv7"
        Waifu2x.MODEL_ARTCNN -> Waifu2x.ARTCNN_NAME
        else -> "model-$model"
    }
}
