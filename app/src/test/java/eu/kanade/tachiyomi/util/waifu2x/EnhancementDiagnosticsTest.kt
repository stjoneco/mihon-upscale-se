package eu.kanade.tachiyomi.util.waifu2x

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.StringWriter

class EnhancementDiagnosticsTest {
    private var time = 100L
    private val key = DiagnosticPage(8_411_029, 7_482_012, 0, "")
    private val session = DiagnosticSession("test-session", { time })

    @Test
    fun `inactive recorder does not create a trace`() {
        assertFalse(EnhancementDiagnostics.isRunning)
        assertNull(EnhancementDiagnostics.trace(key.manga, key.chapter, key.index, key.variant, attempt = true))
    }

    @Test
    fun `original draw and cache save do not count as enhanced presentation`() {
        val work = requireNotNull(session.trace(key, attempt = true))
        val view = requireNotNull(session.trace(key, attempt = false))
        work.record(DiagnosticStage.QUEUED)
        advance(3)
        work.record(DiagnosticStage.STARTED)
        work.record(DiagnosticStage.ELIGIBLE)
        advance(1)
        view.record(DiagnosticStage.ORIGINAL_DRAWN, "pager", 600, 900)
        advance(9)
        work.record(DiagnosticStage.CONFIGURATION, "model=Real-CUGAN SE;noise=0")
        work.record(DiagnosticStage.ENGINE, "Vulkan fused;precision=0")
        work.record(DiagnosticStage.PROCESSED, width = 1200, height = 1800)
        advance(2)
        work.record(DiagnosticStage.SAVED)
        view.record(DiagnosticStage.RECOVERED)
        view.record(DiagnosticStage.ASSIGNED)
        assertEquals(0, session.snapshot().summary().presented)
        advance(5)
        view.record(DiagnosticStage.ENHANCED_DRAWN)
        val snapshot = session.snapshot()
        assertEquals(1, snapshot.events.map { it.page }.distinct().size)
        assertEquals(1, snapshot.summary().processed)
        assertEquals(1, snapshot.summary().presented)
        assertEquals(0, snapshot.summary().early)
        assertEquals(1, snapshot.summary().eligible)
        assertEquals(10L, snapshot.summary().medianMs)
        assertEquals(20L, snapshot.summary().firstImprovedMs)
        assertEquals("Vulkan fused", snapshot.summary().engine)
        assertEquals("Real-CUGAN SE", snapshot.summary().model)
    }

    @Test
    fun `cache hit can be presented without new inference and variants stay separate`() {
        val original = requireNotNull(session.trace(key.copy(variant = "wide_left"), attempt = false))
        val cached = requireNotNull(session.trace(key.copy(variant = "wide_right"), attempt = false))
        original.record(DiagnosticStage.ORIGINAL_DRAWN)
        cached.record(DiagnosticStage.RECOVERED, "viewer_cache")
        cached.record(DiagnosticStage.ASSIGNED)
        cached.record(DiagnosticStage.ENHANCED_DRAWN)
        val snapshot = session.snapshot()
        assertEquals(0, snapshot.summary().processed)
        assertEquals(1, snapshot.summary().presented)
        assertEquals(0, snapshot.summary().eligible)
        assertEquals(listOf("left", "right"), snapshot.events.map { it.variant }.distinct())
        assertEquals(2, snapshot.events.map { it.page }.distinct().size)
    }

    @Test
    fun `omissions failure cancellation and an obsolete assignment stay distinct`() {
        val scenarios = listOf(
            DiagnosticStage.SKIPPED to "resolution_threshold",
            DiagnosticStage.SKIPPED to "backend_model_incompatible",
            DiagnosticStage.FAILED to "native_inference_or_output",
            DiagnosticStage.CANCELLED to "preempted",
            DiagnosticStage.STALE to "viewer_revision_changed",
        )
        scenarios.forEachIndexed { index, (stage, cause) ->
            requireNotNull(session.trace(key.copy(index = index), attempt = true)).record(stage, cause)
        }
        val snapshot = session.snapshot()
        assertEquals(scenarios, snapshot.events.map { it.stage to it.detail })
        assertEquals(2, snapshot.summary().skipped)
        assertEquals(1, snapshot.summary().errors)
        assertEquals(1, snapshot.summary().cancelled)
        assertEquals(0, snapshot.summary().presented)
    }

    @Test
    fun `CSV uses anonymous keys and escapes metadata`() {
        session.putMetadata(mapOf("model" to "Tablet, \"test\""))
        val trace = requireNotNull(session.trace(key.copy(variant = "internal-private-variant"), attempt = true))
        trace.record(DiagnosticStage.DECODED, width = 600, height = 900)
        val csv = StringWriter().also { session.snapshot().writeCsv(it, "build-61") }.toString()
        assertTrue(csv.contains("\"Tablet, \"\"test\"\"\""))
        assertTrue(csv.contains("event,test-session,build-61,1,1,other,,0,DECODED,,600,900"))
        assertFalse(csv.contains(key.manga.toString()))
        assertFalse(csv.contains(key.chapter.toString()))
        assertFalse(csv.contains("internal-private-variant"))
    }

    @Test
    fun `summary percentile and time to first confirmed enhanced draw`() {
        for (duration in listOf(5L, 10L, 20L, 100L)) {
            val work = requireNotNull(session.trace(key.copy(index = duration.toInt()), attempt = true))
            val view = requireNotNull(session.trace(key.copy(index = duration.toInt()), attempt = false))
            work.record(DiagnosticStage.STARTED)
            work.record(DiagnosticStage.ELIGIBLE)
            advance(duration)
            work.record(DiagnosticStage.PROCESSED)
            work.record(DiagnosticStage.SAVED)
            advance(1)
            view.record(DiagnosticStage.ENHANCED_DRAWN)
        }
        val stats = session.snapshot().summary()
        assertEquals(10L, stats.medianMs)
        assertEquals(100L, stats.p95Ms)
        assertEquals(6L, stats.firstImprovedMs)
        assertEquals(4, stats.early)
        assertEquals(4, stats.eligible)
        assertEquals(4000.0 / 139, stats.pagesPerSecond)
    }

    @Test
    fun `bounded recording stops at limit and ignores late work after stop`() {
        val bounded = DiagnosticSession("small", { time }, limit = 2)
        val work = requireNotNull(bounded.trace(key, attempt = true))
        work.record(DiagnosticStage.QUEUED)
        work.record(DiagnosticStage.STARTED)
        work.record(DiagnosticStage.PROCESSED)
        assertNull(bounded.trace(key.copy(index = 1), attempt = true))
        bounded.stop()
        advance(50)
        work.record(DiagnosticStage.SAVED)
        val snapshot = bounded.snapshot()
        assertEquals(2, snapshot.events.size)
        assertEquals(2, snapshot.dropped)
        assertEquals(0L, snapshot.durationMs)
        assertNull(bounded.trace(key, attempt = true))
    }

    private fun advance(ms: Long) {
        time += ms
    }
}
