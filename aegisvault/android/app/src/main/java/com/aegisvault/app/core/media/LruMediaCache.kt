package com.aegisvault.app.core.media

import android.content.Context
import android.util.Log
import com.aegisvault.app.data.local.CachedBlobEntity
import com.aegisvault.app.data.local.VaultDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Encrypted least-recently-used cache for played tracks.
 *
 * ## Why cache ciphertext and not plaintext
 *
 * The natural design — decrypt once, store the MP3 — would leave a playable copy
 * of every song in `cacheDir`, readable by anything with filesystem access on a
 * rooted device and surviving the vault being locked. Caching the *ciphertext*
 * keeps the old property: the bytes on disk are useless without the in-memory
 * key, so the cache is a bandwidth optimisation that does not weaken the vault.
 *
 * The trade is that a cache hit still costs an AES-256-CTR pass. That is a few
 * hundred MB/s on any phone shipped in the last decade, far cheaper than a
 * re-download over mobile data.
 *
 * ## Eviction
 *
 * Least-recently-used, driven by `cached_blobs.last_used_at` rather than file
 * mtime: mtime is updated by the filesystem on read on some kernels and not
 * others, and it cannot be trusted to mean "the user last played this".
 *
 * ## Limit
 *
 * Enforced on every [put], not on a timer. A cache that only shrinks when the
 * periodic task happens to run will sit above its ceiling for hours.
 */
class LruMediaCache(
    context: Context,
    private val dao: VaultDao,
    private val limitBytes: () -> Long,
) {

    private val root: File = File(context.cacheDir, DIR_NAME)

    /** Total bytes currently held, kept in sync with the directory. */
    suspend fun usedBytes(): Long = withContext(Dispatchers.IO) {
        val rows = dao.getCacheCandidates()
        if (rows.isEmpty()) 0L else dao.cachedBytes()
    }

    /**
     * Returns the cached ciphertext for [itemId], or null when it is not held.
     *
     * A row whose file has vanished (user cleared app storage, or the OS evicted
     * the cache directory under memory pressure) is treated as a miss and the
     * orphaned row deleted, so the accounting cannot drift upward over time.
     */
    suspend fun get(itemId: String): File? = withContext(Dispatchers.IO) {
        val row = dao.getCachedBlob(itemId) ?: return@withContext null
        val file = File(row.path)
        if (!file.exists() || file.length() != row.bytes) {
            Log.w(TAG, "cache row for $itemId points at a missing file; dropping it")
            dao.deleteCachedBlob(itemId)
            runCatching { file.delete() }
            return@withContext null
        }
        // Stamp the access so eviction has something real to order by.
        dao.upsertCachedBlob(row.copy(lastUsedAt = System.currentTimeMillis()))
        file
    }

    /**
     * The ciphertext file for [itemId] if it is still cached, without touching
     * its LRU timestamp.
     *
     * Separate from [get] on purpose: this is used to look for a companion file
     * next to a track (its `.lrc`), which is not a cache hit and must not promote
     * the entry or count as a use. The row carries the path, so this is a single
     * indexed lookup and no filesystem scan.
     */
    suspend fun cachedFileFor(itemId: String): File? = withContext(Dispatchers.IO) {
        val row = runCatching { dao.getCachedBlob(itemId) }.getOrNull()
            ?: return@withContext null
        File(row.path).takeIf { it.isFile }
    }

    /**
     * Stores [ciphertext] for [itemId].
     *
     * Written to a temp file and renamed, so a crash mid-write cannot leave a
     * truncated file that [get] would then happily return as a valid hit.
     */
    suspend fun put(itemId: String, ciphertext: ByteArray): File? = withContext(Dispatchers.IO) {
        if (ciphertext.isEmpty()) return@withContext null
        // A single item larger than the whole budget would evict everything and
        // still not fit, so it is not cached at all.
        if (ciphertext.size.toLong() > limitBytes()) return@withContext null

        runCatching {
            root.mkdirs()
            val target = File(root, safeName(itemId))
            val temp = File(root, "${safeName(itemId)}.part")
            temp.writeBytes(ciphertext)
            if (!temp.renameTo(target)) {
                // renameTo fails when the target exists on some filesystems.
                target.delete()
                if (!temp.renameTo(target)) {
                    temp.delete()
                    throw IllegalStateException("could not move the cache file into place")
                }
            }
            target
        }.onFailure { Log.w(TAG, "could not cache $itemId", it) }.getOrNull()
            ?.let { file ->
                dao.upsertCachedBlob(
                    CachedBlobEntity(
                        itemId = itemId,
                        path = file.absolutePath,
                        bytes = file.length(),
                        lastUsedAt = System.currentTimeMillis(),
                    ),
                )
                evictIfNeeded()
                file
            }
    }

    /**
     * Drops least-recently-used entries until the cache is under its limit.
     *
     * Reads the candidate list once and removes from the front; re-querying per
     * victim would be O(n²) on a cache with thousands of small files.
     */
    suspend fun evictIfNeeded() = withContext(Dispatchers.IO) {
        val limit = limitBytes()
        var total = dao.cachedBytes()
        if (total <= limit) return@withContext

        for (candidate in dao.getCacheCandidates()) {
            if (total <= limit) break
            dao.deleteCachedBlob(candidate.itemId)
            runCatching { File(candidate.path).delete() }
            total -= candidate.bytes
            Log.d(TAG, "evicted ${candidate.itemId} (${candidate.bytes} bytes)")
        }
    }

    /** Removes every cached file. Used by the Settings "Clear cache" action. */
    suspend fun clearAll() = withContext(Dispatchers.IO) {
        dao.clearBlobCache()
        runCatching { root.deleteRecursively() }
    }

    /** Deletes one item's cached copy, e.g. after it is deleted from the vault. */
    suspend fun invalidate(itemId: String) = withContext(Dispatchers.IO) {
        val row = dao.getCachedBlob(itemId)
        dao.deleteCachedBlob(itemId)
        row?.let { runCatching { File(it.path).delete() } }
    }

    private fun safeName(itemId: String): String =
        itemId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".enc"

    private companion object {
        const val TAG = "LruMediaCache"

        /**
         * Deliberately not `vault_media_cache` as a *plaintext* directory: the
         * name is fine, the contents are what matter, and they are ciphertext.
         */
        const val DIR_NAME = "vault_media_cache"
    }
}
