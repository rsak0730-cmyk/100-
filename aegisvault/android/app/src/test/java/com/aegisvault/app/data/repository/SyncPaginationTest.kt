package com.aegisvault.app.data.repository

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Regression tests for the destructive-sync bug (Phase 1): sync fetched a
 * single 500-item page and then replaced the whole local cache with it,
 * deleting every row beyond page 1 (and every trashed row, which the
 * default page excludes). The fix drains all pages before writing and
 * applies nothing on failure; [collectPaged] is the draining half.
 */
class SyncPaginationTest {

    private fun pagedFetcher(all: List<Int>, pageSize: Int): suspend (Int) -> List<Int> =
        { offset -> all.drop(offset).take(pageSize) }

    @Test
    fun drainsAllPagesUntilShortPage() = runBlocking {
        val all = (1..1_250).toList()
        val result = collectPaged(pageSize = 500, fetchPage = pagedFetcher(all, 500))
        assertEquals(all, result)
    }

    @Test
    fun exactMultipleEndsWithEmptyPage() = runBlocking {
        val all = (1..1_000).toList()
        val result = collectPaged(pageSize = 500, fetchPage = pagedFetcher(all, 500))
        assertEquals(all, result)
    }

    @Test
    fun emptyVaultIsOneShortPage() = runBlocking {
        val result = collectPaged(pageSize = 500, fetchPage = pagedFetcher(emptyList(), 500))
        assertTrue(result.isEmpty())
    }

    @Test
    fun offsetsAdvanceByPageSize() = runBlocking {
        val offsets = mutableListOf<Int>()
        collectPaged(pageSize = 2) { offset ->
            offsets += offset
            listOf(1, 2).take(if (offset >= 4) 1 else 2)
        }
        assertEquals(listOf(0, 2, 4), offsets)
    }

    @Test
    fun failureMidDrainPropagatesAndAppliesNothing() = runBlocking {
        val boom = IllegalStateException("page 3 unavailable")
        try {
            collectPaged(pageSize = 2) { offset ->
                if (offset >= 4) throw boom
                listOf(1, 2)
            }
            fail("collectPaged must propagate the failure so sync can abort cleanly")
        } catch (e: IllegalStateException) {
            assertEquals(boom, e)
        }
    }
}
