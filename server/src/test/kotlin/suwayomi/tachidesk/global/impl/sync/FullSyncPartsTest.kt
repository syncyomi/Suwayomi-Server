package suwayomi.tachidesk.global.impl.sync

import kotlin.test.Test
import kotlin.test.assertEquals

class FullSyncPartsTest {
    @Test
    fun `a manga lands in the part the spec vectors name`() {
        assertEquals(3, partOf(2499283573021220255, "/manga/one-piece", 4))
        assertEquals(6, partOf(1, "/m", 7))
    }

    @Test
    fun `a single part holds every manga`() {
        assertEquals(0, partOf(1, "/m", 1))
    }

    @Test
    fun `an empty library still has one part`() {
        assertEquals(1, partCount(serverParts = 1, chapterCount = 0))
    }

    @Test
    fun `ten thousand chapters fit one part and one more needs two`() {
        assertEquals(1, partCount(serverParts = 1, chapterCount = 10_000))
        assertEquals(2, partCount(serverParts = 1, chapterCount = 10_001))
    }

    @Test
    fun `a larger count suggested by the server wins`() {
        assertEquals(39, partCount(serverParts = 39, chapterCount = 20_000))
    }

    @Test
    fun `the local chapters win when they need more parts than the server suggests`() {
        assertEquals(5, partCount(serverParts = 2, chapterCount = 50_000))
    }

    @Test
    fun `the count never leaves one to 1024`() {
        assertEquals(1024, partCount(serverParts = 5_000, chapterCount = 0))
        assertEquals(1024, partCount(serverParts = 1, chapterCount = 20_000_000))
        assertEquals(1, partCount(serverParts = 0, chapterCount = 0))
    }
}
