package eu.kanade.tachiyomi.util.waifu2x

internal enum class EnhancementOutcome(
    val category: String,
    val persist: Boolean = false,
    val autoRetry: Boolean = false,
) {
    SUCCESS("success"),
    DELIBERATE_SKIP("deliberate_skip", persist = true),
    INCOMPATIBLE("incompatible", persist = true),
    TEMPORARY("temporary", autoRetry = true),
    MEMORY_PRESSURE("temporary"),
    CACHE_INTEGRITY("cache_integrity", autoRetry = true),
    CANCELLED("cancelled"),
    STALE("stale"),
    UNKNOWN("unknown"),
}

internal data class EnhancementFailure(val outcome: EnhancementOutcome, val reason: String) {
    fun writeMarker(writer: java.io.Writer) {
        if (outcome.persist) writer.write("${outcome.name}\n$reason")
    }

    companion object {
        fun readMarker(reader: java.io.BufferedReader): EnhancementFailure? {
            val name = reader.readLine() ?: return null
            val outcome = EnhancementOutcome.entries.firstOrNull { it.persist && it.name == name } ?: return null
            val reason = reader.readLine()?.takeIf { it.matches(reasonPattern) } ?: return null
            return EnhancementFailure(outcome, reason)
        }

        private val reasonPattern = Regex("[a-z0-9_]{1,64}")
    }
}

/** The queue monitor owns this bounded, generation-local ledger. It never performs I/O. */
internal class EnhancementRecovery<K>(
    private val limit: Int = 512,
    private val backoffMs: Long = 750,
) {
    data class Status(val failure: EnhancementFailure, val retries: Int, val readyAt: Long) {
        val canRetry: Boolean get() = failure.outcome.autoRetry && retries == 0
    }

    private val failures = mutableMapOf<K, Status>()
    private var saturated = false

    fun status(key: K): Status? = failures[key] ?: if (saturated) OVERFLOW else null

    /** Only a new logical attempt consumes a retry, never a promotion or an observer poll. */
    fun claim(key: K, now: Long): Int? {
        val existing = status(key) ?: return 0
        if (!existing.canRetry || now < existing.readyAt) return null
        failures[key] = existing.copy(retries = 1)
        return 1
    }

    fun record(key: K, failure: EnhancementFailure, now: Long): Int {
        val existing = failures[key]
        val retries = existing?.retries ?: 0
        when (failure.outcome) {
            EnhancementOutcome.SUCCESS -> Unit // The same saved image can still fail visual validation.
            EnhancementOutcome.CANCELLED, EnhancementOutcome.STALE -> Unit
            else -> if (existing != null || failures.size < limit) {
                failures[key] = Status(failure, retries, now + backoffMs)
            } else {
                saturated = true // Do not evict exhausted entries and accidentally restart their budget.
            }
        }
        return retries
    }

    fun allowAgain(key: K): Boolean {
        if (status(key)?.failure?.outcome?.persist != false) return false
        return failures.remove(key) != null
    }

    fun clear() {
        failures.clear()
        saturated = false
    }

    fun releaseCancelledRetry(key: K) {
        failures[key]?.let { if (it.retries == 1) failures[key] = it.copy(retries = 0) }
    }

    fun resolveCacheRead(key: K): Boolean {
        val status = failures[key] ?: return false
        if (status.failure.reason != "viewer_cache_read") return false
        failures[key] = status.copy(failure = EnhancementFailure(EnhancementOutcome.SUCCESS, "cache_read_recovered"))
        return true
    }

    private companion object {
        val OVERFLOW = Status(EnhancementFailure(EnhancementOutcome.UNKNOWN, "recovery_capacity"), 0, Long.MAX_VALUE)
    }
}

/** A request reports at most once, including when the encoder takes ownership. */
internal class EnhancementAttempt(
    val isCurrent: () -> Boolean = { true },
    private val report: (EnhancementFailure) -> Unit,
) {
    private val completed = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var saving = false
        private set

    fun finish(outcome: EnhancementOutcome, reason: String) {
        if (completed.compareAndSet(false, true)) report(EnhancementFailure(outcome, reason))
    }

    fun handoffToCache() {
        saving = true
    }
}
