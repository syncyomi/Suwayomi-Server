package suwayomi.tachidesk.global.impl.sync

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RunDeletionsTest {
    private var queue = setOf("c1")
    private var accepted = true
    private var categories = setOf("5")
    private val submitted = mutableListOf<Set<String>>()
    private val forgotten = mutableListOf<Set<String>>()

    private val deletions =
        RunDeletions(
            queue = { queue },
            submit = {
                submitted += it
                accepted
            },
            categoryUids = { categories },
            forget = { forgotten += it },
        )

    @Test
    fun `a pending queue is submitted and the deleted categories are returned`() =
        runTest {
            val uids = deletions.submitPending()

            assertEquals(listOf(setOf("c1")), submitted)
            assertEquals(setOf("5"), uids)
        }

    @Test
    fun `an empty queue is not submitted`() =
        runTest {
            queue = emptySet()

            deletions.submitPending()

            assertEquals(emptyList(), submitted)
        }

    @Test
    fun `a queue that failed to submit is not submitted again by the next part`() =
        runTest {
            accepted = false

            deletions.submitPending()
            deletions.submitPending()
            deletions.submitPending()

            assertEquals(1, submitted.size)
        }

    @Test
    fun `a queue that changed after a failure is submitted again`() =
        runTest {
            accepted = false
            deletions.submitPending()

            queue = setOf("c1", "c2")
            deletions.submitPending()

            assertEquals(listOf(setOf("c1"), setOf("c1", "c2")), submitted)
        }

    @Test
    fun `after a failure the next success clears the memory of it`() =
        runTest {
            accepted = false
            deletions.submitPending()
            accepted = true
            queue = setOf("c2")
            deletions.submitPending()

            queue = setOf("c3")
            deletions.submitPending()

            assertEquals(3, submitted.size)
        }

    @Test
    fun `the categories a part sent are forgotten`() =
        runTest {
            deletions.confirmSent(setOf("5"))

            assertEquals(listOf(setOf("5")), forgotten)
        }

    @Test
    fun `deleted categories are returned even when the queue failed`() =
        runTest {
            accepted = false
            categories = setOf("5", "6")

            assertEquals(setOf("5", "6"), deletions.submitPending())
        }
}
