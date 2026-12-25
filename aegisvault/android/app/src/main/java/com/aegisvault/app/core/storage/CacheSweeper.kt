package com.aegisvault.app.core.storage

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Byte/age budgets for every directory the app keeps under `cacheDir`
 * (cloud-first Phase 2).
 *
 * Centralised so the ceilings are auditable in one place and the caches, the
 * startup sweeper and the Coil configuration cannot drift apart. Sizes are
 * configured ceilings derived from what each entry actually is (a 320px JPEG,
 * a full-size preview re-encode, …) — nothing here is device-measured.
 */
object CacheBudgets {
    /** Decrypted 320px cover JPEGs (~15–40 KB each): 32 MB ≈ 800–2000 covers. */
    const val ARTWORK_MAX_BYTES: Long = 32L * 1024 * 1024
    const val ARTWORK_MAX_AGE_MS: Long = 7L * 24 * 60 * 60 * 1000

    /** Full-size decoded JPEG re-encodes (~0.5–3 MB each): 64 MB holds dozens. */
    const val PREVIEW_MAX_BYTES: Long = 64L * 1024 * 1024
    const val PREVIEW_MAX_AGE_MS: Long = 7L * 24 * 60 * 60 * 1000

    /**
     * One-shot transients — `thumbs/`, `thumb_scratch/`, media-cache `.part`
     * temps, stray root files. A live entry is consumed within seconds, so
     * anything a day old was orphaned by a crash, not chosen.
     */
    const val TRANSIENT_MAX_AGE_MS: Long = 24L * 60 * 60 * 1000

    /**
     * Spool dirs whose contents cannot outlive the process (`uploads/`,
     * `pdf_scratch/`, `vault_picker_share/`). At startup everything there is
     * already dead; the grace only guards clock skew and a hypothetical
     * second process still writing.
     */
    const val SPOOL_GRACE_MS: Long = 60_000L

    /**
     * Coil disk-cache ceiling. The framework default (2% of storage) can be
     * gigabytes on a large phone — far outside a cloud-first budget — so the
     * app pins its own smaller cap (see AegisVaultApplication).
     */
    const val COIL_DISK_MAX_BYTES: Long = 64L * 1024 * 1024
}

/**
 * Eviction policy for flat cache directories. Pure `java.io` (stat calls
 * only) so the policy is unit-testable on the JVM without Android.
 *
 * Two independent rules:
 *  1. **Age** — a file not modified within [maxAgeMs] is evicted regardless
 *     of size.
 *  2. **Size** — while the survivors exceed [maxBytes], evict oldest-first.
 *     The single newest file is never size-evicted: deleting what was just
 *     written (because it alone exceeds the cap) would make the cache
 *     useless and thrash the download that produced it. It still ages out
 *     under rule 1.
 */
object DirEviction {

    fun filesToEvict(dir: File, maxBytes: Long, maxAgeMs: Long, nowMs: Long): List<File> {
        val files = dir.listFiles()?.filter { it.isFile } ?: return emptyList()
        if (files.isEmpty()) return emptyList()

        val cutoff = (nowMs - maxAgeMs).coerceAtLeast(0L)
        val evict = ArrayList<File>()
        val fresh = ArrayList<File>()
        var remaining = 0L
        for (file in files) {
            if (file.lastModified() < cutoff) {
                evict += file
            } else {
                fresh += file
                remaining += file.length()
            }
        }

        if (remaining > maxBytes) {
            // Oldest first; stop when under cap or only the newest remains.
            for (file in fresh.sortedBy { it.lastModified() }.dropLast(1)) {
                if (remaining <= maxBytes) break
                evict += file
                remaining -= file.length()
            }
        }
        return evict
    }

    fun staleFiles(
        dir: File,
        maxAgeMs: Long,
        nowMs: Long,
        nameFilter: (String) -> Boolean = { true },
    ): List<File> {
        val cutoff = (nowMs - maxAgeMs).coerceAtLeast(0L)
        return dir.listFiles()
            ?.filter { it.isFile && nameFilter(it.name) && it.lastModified() < cutoff }
            ?: emptyList()
    }

    /** Deletes [files]; returns (files deleted, bytes freed). */
    fun deleteAll(files: List<File>): Pair<Int, Long> {
        var count = 0
        var bytes = 0L
        for (file in files) {
            val size = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                count++
                bytes += size
            }
        }
        return count to bytes
    }

    /** Applies the byte+age policy to a flat directory. */
    fun evict(dir: File, maxBytes: Long, maxAgeMs: Long, nowMs: Long): Pair<Int, Long> =
        deleteAll(filesToEvict(dir, maxBytes, maxAgeMs, nowMs))

    /** Deletes flat-directory files older than [maxAgeMs] (optionally name-filtered). */
    fun deleteStale(
        dir: File,
        maxAgeMs: Long,
        nowMs: Long,
        nameFilter: (String) -> Boolean = { true },
    ): Pair<Int, Long> = deleteAll(staleFiles(dir, maxAgeMs, nowMs, nameFilter))

    /**
     * Recursive age sweep for spool dirs that may nest (`vault_picker_share`):
     * deletes stale files, then prunes directories left empty (never [root]
     * itself, so concurrent `mkdirs()` callers are not raced).
     */
    fun deleteStaleRecursive(root: File, maxAgeMs: Long, nowMs: Long): Pair<Int, Long> {
        if (!root.isDirectory) return 0 to 0L
        val cutoff = (nowMs - maxAgeMs).coerceAtLeast(0L)
        var count = 0
        var bytes = 0L
        val dirs = ArrayList<File>()
        root.walkTopDown().forEach { node ->
            if (node.isDirectory) {
                if (node != root) dirs += node
            } else if (node.lastModified() < cutoff) {
                val size = node.length()
                if (runCatching { node.delete() }.getOrDefault(false)) {
                    count++
                    bytes += size
                }
            }
        }
        // Deepest first so parents empty out as their children go.
        for (dir in dirs.sortedByDescending { it.path.length }) {
            runCatching { dir.delete() }
        }
        return count to bytes
    }
}

/** What one startup sweep removed, per directory. Logged once, never shown. */
data class SweepReport(val byDir: Map<String, Pair<Int, Long>>) {
    val filesDeleted: Int get() = byDir.values.sumOf { it.first }
    val bytesDeleted: Long get() = byDir.values.sumOf { it.second }

    override fun toString(): String =
        "cache sweep: deleted $filesDeleted files ($bytesDeleted bytes) " +
            byDir.entries.joinToString(", ", "[", "]") { (dir, r) -> "$dir=${r.first}/${r.second}B" }
}

/**
 * Removes what process death leaves behind in `cacheDir`, and enforces the
 * [CacheBudgets] ceilings.
 *
 * ## Why a startup sweep
 *
 * Per-operation cleanup (`finally` deletes, close-time deletes) cannot cover
 * the process being killed mid-write — which is exactly when plaintext
 * spools are most likely to be stranded. The sweep runs once per process
 * start, before any UI or transfer exists in this process, so anything in
 * the spool directories is dead by construction (the grace period only
 * guards clock skew). Crashed-cache leftovers (`.part` temps, unlinked-file
 * stragglers, decrypted-share copies) go the same way.
 *
 * Deliberately NOT swept here: `incoming_drive/`. Those files are
 * user-intended ingests with records in shared prefs, owned by
 * `IncomingFileWatcher` (which drains on unlock and age-sweeps its own
 * orphans). A blind sweep here could delete a file whose upload is merely
 * deferred behind the lock screen.
 */
class CacheSweeper(
    private val cacheDir: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val artworkMaxBytes: Long = CacheBudgets.ARTWORK_MAX_BYTES,
    private val artworkMaxAgeMs: Long = CacheBudgets.ARTWORK_MAX_AGE_MS,
    private val previewMaxBytes: Long = CacheBudgets.PREVIEW_MAX_BYTES,
    private val previewMaxAgeMs: Long = CacheBudgets.PREVIEW_MAX_AGE_MS,
    private val transientMaxAgeMs: Long = CacheBudgets.TRANSIENT_MAX_AGE_MS,
    private val spoolGraceMs: Long = CacheBudgets.SPOOL_GRACE_MS,
) {

    /** One full pass over every owned directory. Safe to call repeatedly. */
    suspend fun sweepStartup(): SweepReport = withContext(Dispatchers.IO) {
        val now = clock()
        val byDir = LinkedHashMap<String, Pair<Int, Long>>()
        fun record(name: String, result: Pair<Int, Long>) {
            if (result.first > 0) byDir[name] = result
        }

        // Dead-at-startup spools: plaintext upload copies, PDF scratch,
        // decrypted share copies. Age-only, short grace.
        record("uploads", DirEviction.deleteStale(dir("uploads"), spoolGraceMs, now))
        record("pdf_scratch", DirEviction.deleteStale(dir("pdf_scratch"), spoolGraceMs, now))
        record(
            "vault_picker_share",
            DirEviction.deleteStaleRecursive(dir("vault_picker_share"), spoolGraceMs, now),
        )

        // Bounded content caches: byte cap + age.
        record("artwork", DirEviction.evict(dir("artwork"), artworkMaxBytes, artworkMaxAgeMs, now))
        record("previews", DirEviction.evict(dir("previews"), previewMaxBytes, previewMaxAgeMs, now))

        // One-shot transients: age-only. The media cache's real entries are
        // Room-tracked ciphertext governed by LruMediaCache; only its
        // crashed-put `.part` temps are swept here.
        record("thumbs", DirEviction.deleteStale(dir("thumbs"), transientMaxAgeMs, now))
        record("thumb_scratch", DirEviction.deleteStale(dir("thumb_scratch"), transientMaxAgeMs, now))
        record(
            "vault_media_cache/*.part",
            DirEviction.deleteStale(dir("vault_media_cache"), transientMaxAgeMs, now) {
                it.endsWith(".part")
            },
        )

        // Root strays: a raw intruder capture whose encrypt step never ran is
        // a plaintext selfie; the settings connection-test file is written to
        // the root and its post-upload original is never cleaned up.
        record(
            "intruder-*.jpg",
            DirEviction.deleteStale(cacheDir, transientMaxAgeMs, now) {
                it.startsWith("intruder-") && it.endsWith(".jpg")
            },
        )
        record(
            "aegis-test-*.txt",
            DirEviction.deleteStale(cacheDir, transientMaxAgeMs, now) {
                it.startsWith("aegis-test-") && it.endsWith(".txt")
            },
        )

        SweepReport(byDir)
    }

    /**
     * Enforces a byte+age bound on [dir] now. Called by cache writers after
     * each write so the ceiling holds during a long unlocked session, not
     * only at the next startup. Synchronous file IO: call from IO contexts.
     */
    fun enforceBound(dir: File, maxBytes: Long, maxAgeMs: Long) {
        DirEviction.evict(dir, maxBytes, maxAgeMs, clock())
    }

    private fun dir(name: String): File = File(cacheDir, name)
}
