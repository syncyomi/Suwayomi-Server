package suwayomi.tachidesk.global.impl.sync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class FullSyncRunTest {
    private val now = 1_000_000L

    private fun run(
        host: String = "http://sync",
        digest: String = "abc",
        cursor: Long = 7,
        count: Int = 4,
        startedAt: Long = now - 60,
        nextPart: Int = 2,
        smallestCursor: Long? = 9,
    ) = FullSyncRun(host, digest, cursor, count, startedAt, nextPart, smallestCursor)

    private fun FullSyncRun.resumable(
        host: String = "http://sync",
        digest: String = "abc",
        cursor: Long = 7,
    ) = canResume(host, digest, cursor, now)

    @Test
    fun `a run of the same host, key and cursor resumes`() {
        assertTrue(run().resumable())
    }

    @Test
    fun `another host, key or cursor starts over`() {
        assertFalse(run().resumable(host = "http://other"))
        assertFalse(run().resumable(digest = "xyz"))
        assertFalse(run().resumable(cursor = 8))
    }

    @Test
    fun `a run older than a day or started in the future starts over`() {
        assertTrue(run(startedAt = now - 24 * 3600).resumable())
        assertFalse(run(startedAt = now - 24 * 3600 - 1).resumable())
        assertFalse(run(startedAt = now + 1).resumable())
    }

    @Test
    fun `a run with an impossible count or index starts over`() {
        assertFalse(run(count = 0).resumable())
        assertFalse(run(count = 1025).resumable())
        assertFalse(run(nextPart = 5, count = 4).resumable())
        assertFalse(run(nextPart = -1).resumable())
    }

    @Test
    fun `a run that advanced without a stored cursor starts over`() {
        assertFalse(run(nextPart = 1, smallestCursor = null).resumable())
        assertTrue(run(nextPart = 0, smallestCursor = null).resumable())
    }

    @Test
    fun `an answered part advances the run and keeps the smallest cursor`() {
        val advanced = run(nextPart = 0, smallestCursor = null).after(answerCursor = 12, answerFullRequested = false)
        val later = advanced.after(answerCursor = 15, answerFullRequested = true)

        assertEquals(1, advanced.nextPart)
        assertEquals(12, advanced.smallestCursor)
        assertEquals(2, later.nextPart)
        assertEquals(12, later.smallestCursor)
        assertTrue(later.fullRequested)
    }

    @Test
    fun `a run is finished after its last part`() {
        assertFalse(run(nextPart = 3, count = 4).isFinished)
        assertTrue(run(nextPart = 4, count = 4).isFinished)
    }

    @Test
    fun `the key digest is a stable sixteen character prefix that never equals the key`() {
        val digest = apiKeyDigest("secret")

        assertEquals(16, digest.length)
        assertEquals(digest, apiKeyDigest("secret"))
        assertNotEquals(digest, apiKeyDigest("secret2"))
        assertFalse(digest.contains("secret"))
    }
}
