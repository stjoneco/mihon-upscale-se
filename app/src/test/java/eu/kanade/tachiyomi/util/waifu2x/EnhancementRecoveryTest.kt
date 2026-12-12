package eu.kanade.tachiyomi.util.waifu2x

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.StringReader
import java.io.StringWriter

class EnhancementRecoveryTest {
    private val page = ImageEnhancementCache.CacheKey(1, 2, 3, "automatic", "segment_a")
    private val recovery = EnhancementRecovery<ImageEnhancementCache.CacheKey>()

    @Test
    fun `only intentional omissions and proven incompatibility can be persisted`() {
        for ((outcome, reason) in listOf(
            EnhancementOutcome.DELIBERATE_SKIP to "adequate_resolution",
            EnhancementOutcome.DELIBERATE_SKIP to "pixel_limit",
            EnhancementOutcome.INCOMPATIBLE to "backend_unavailable",
        )) {
            val failure = EnhancementFailure(outcome, reason)
            val writer = StringWriter()
            failure.writeMarker(writer)
            assertEquals(failure, EnhancementFailure.readMarker(StringReader(writer.toString()).buffered()))
            recovery.record(page, failure, 0)
            assertNull(recovery.claim(page, 1_000))
            assertFalse(recovery.allowAgain(page))
        }
        for (outcome in EnhancementOutcome.entries.filterNot { it.persist }) {
            val writer = StringWriter()
            EnhancementFailure(outcome, "test").writeMarker(writer)
            assertEquals("", writer.toString())
        }
        assertNull(EnhancementFailure.readMarker(StringReader("").buffered()))
        assertNull(EnhancementFailure.readMarker(StringReader("TEMPORARY\ncache_write").buffered()))
    }

    @Test
    fun `temporary source or write errors get one deferred retry even after repeated polls`() {
        for (reason in listOf("source_unavailable", "cache_encode_or_write")) {
            recovery.clear()
            assertEquals(0, recovery.claim(page, 100))
            recovery.record(page, EnhancementFailure(EnhancementOutcome.TEMPORARY, reason), 100)
            repeat(3) { assertNull(recovery.claim(page, 849)) }
            assertEquals(1, recovery.claim(page, 850))
            assertNull(recovery.claim(page, 850))
            recovery.record(page, EnhancementFailure(EnhancementOutcome.TEMPORARY, reason), 860)
            assertNull(recovery.claim(page, 10_000))
            assertTrue(recovery.allowAgain(page))
            assertEquals(0, recovery.claim(page, 10_000))
        }
    }

    @Test
    fun `successful regeneration does not grant repeated attempts at displaying corrupt output`() {
        val invalid = EnhancementFailure(EnhancementOutcome.CACHE_INTEGRITY, "cache_corrupt_invalidated")
        recovery.record(page, invalid, 0)
        assertEquals(1, recovery.claim(page, 750))
        recovery.record(page, EnhancementFailure(EnhancementOutcome.SUCCESS, "cache_saved"), 800)
        recovery.record(page, invalid, 900)
        assertNull(recovery.claim(page, 5000))
    }

    @Test
    fun `a recovered cache read keeps the retry spent for the generation`() {
        val unreadable = EnhancementFailure(EnhancementOutcome.TEMPORARY, "viewer_cache_read")
        recovery.record(page, unreadable, 0)
        assertEquals(1, recovery.claim(page, 750))
        assertTrue(recovery.resolveCacheRead(page))
        recovery.record(page, unreadable, 1_000)
        assertNull(recovery.claim(page, 2_000))
    }

    @Test
    fun `cancellation before or during inference and stale results do not create omissions`() {
        for (outcome in listOf(EnhancementOutcome.CANCELLED, EnhancementOutcome.STALE)) {
            recovery.record(page, EnhancementFailure(outcome, "obsolete_request"), 1)
            assertEquals(0, recovery.claim(page, 1))
        }
        recovery.record(page, EnhancementFailure(EnhancementOutcome.TEMPORARY, "source_read"), 100)
        assertEquals(1, recovery.claim(page, 900))
        recovery.releaseCancelledRetry(page)
        assertEquals(1, recovery.claim(page, 901))
        assertNull(recovery.claim(page, 902))
    }

    @Test
    fun `memory and unknown failures keep the original and do not retry until reconsidered`() {
        for (outcome in listOf(EnhancementOutcome.MEMORY_PRESSURE, EnhancementOutcome.UNKNOWN)) {
            recovery.record(page, EnhancementFailure(outcome, "failed"), 0)
            assertNull(recovery.claim(page, 9999))
            assertTrue(recovery.allowAgain(page))
            assertEquals(0, recovery.claim(page, 9999))
        }
    }

    @Test
    fun `changing chapter generation configuration or segment gives independent attempts`() {
        recovery.record(page, EnhancementFailure(EnhancementOutcome.DELIBERATE_SKIP, "adequate_resolution"), 0)
        for (different in listOf(page.copy(configHash = "restore"), page.copy(pageVariant = "segment_b"), page.copy(chapterId = 8))) {
            assertEquals(0, recovery.claim(different, 0))
        }
        assertNull(recovery.claim(page, 0))
        recovery.clear()
        assertEquals(0, recovery.claim(page, 0))
    }

    @Test
    fun `bounded ledger guards against repeated work upon saturation and the handoff reports once`() {
        val bounded = EnhancementRecovery<String>(limit = 1)
        val fatal = EnhancementFailure(EnhancementOutcome.UNKNOWN, "decode_failed")
        bounded.record("first", fatal, 0)
        bounded.record("second", fatal, 0)
        assertNull(bounded.claim("first", 10_000))
        assertNull(bounded.claim("second", 10_000))
        val reports = mutableListOf<EnhancementFailure>()
        val attempt = EnhancementAttempt { reports += it }
        attempt.handoffToCache()
        assertTrue(attempt.saving)
        attempt.finish(EnhancementOutcome.SUCCESS, "cache_saved")
        attempt.finish(EnhancementOutcome.CANCELLED, "cache_handoff_cancelled")
        assertEquals(listOf(EnhancementFailure(EnhancementOutcome.SUCCESS, "cache_saved")), reports)
    }
}
