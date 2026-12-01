package suwayomi.tachidesk.manga.impl.backup.proto.handlers

import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import suwayomi.tachidesk.manga.impl.backup.BackupFlags
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.MangaUserTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.clearTables
import suwayomi.tachidesk.test.createChapters
import suwayomi.tachidesk.test.createLibraryManga
import kotlin.test.assertEquals

class BackupMangaHandlerPartsTest : ApplicationTest() {
    private val flags =
        BackupFlags(
            includeManga = true,
            includeCategories = false,
            includeChapters = true,
            includeTracking = false,
            includeHistory = false,
            includeClientData = false,
            includeServerSettings = false,
            includeUserSettings = false,
        )

    @AfterEach
    fun tearDown() {
        clearTables(ChapterTable, MangaTable)
    }

    private fun removeFromLibrary(
        mangaId: Int,
        at: Long,
    ) {
        transaction {
            MangaUserTable.update({ (MangaUserTable.manga eq mangaId) and (MangaUserTable.user eq 1) }) {
                it[inLibrary] = false
                it[inLibraryAt] = 5
                it[lastModifiedAt] = at
                it[isSyncing] = true
            }
            MangaUserTable.update({ MangaUserTable.manga eq mangaId }) { it[isSyncing] = false }
        }
    }

    @Test
    fun `only the requested manga are loaded`() {
        val first = createLibraryManga("parts-a")
        val second = createLibraryManga("parts-b")
        createLibraryManga("parts-c")

        val loaded = BackupMangaHandler.backup(1, flags, mangaIds = listOf(first, second))

        assertEquals(setOf("parts-a", "parts-b"), loaded.map { it.title }.toSet())
    }

    @Test
    fun `an empty request loads nothing and no request loads everything`() {
        createLibraryManga("parts-a")

        assertEquals(0, BackupMangaHandler.backup(1, flags, mangaIds = emptyList()).size)
        assertEquals(1, BackupMangaHandler.backup(1, flags).size)
    }

    @Test
    fun `the refs name the manga a full sync uploads and count their chapters`() {
        val withChapters = createLibraryManga("parts-a")
        createChapters(withChapters, 3, read = false)
        createLibraryManga("parts-b")

        val refs = BackupMangaHandler.syncRefs(1, flags, removedSince = null).associateBy { it.url }

        assertEquals(setOf("parts-a", "parts-b"), refs.keys)
        assertEquals(3, refs.getValue("parts-a").chapterCount)
        assertEquals(0, refs.getValue("parts-b").chapterCount)
        assertEquals(withChapters, refs.getValue("parts-a").id)
    }

    @Test
    fun `the refs also name the manga removed from the library since the last upload`() {
        val removed = createLibraryManga("parts-removed")
        val longGone = createLibraryManga("parts-long-gone")
        removeFromLibrary(removed, at = 50)
        removeFromLibrary(longGone, at = 5)

        val urls = BackupMangaHandler.syncRefs(1, flags, removedSince = 40).map { it.url }

        assertEquals(listOf("parts-removed"), urls)
    }

    @Test
    fun `no manga are listed when the library is not synced`() {
        createLibraryManga("parts-a")

        assertEquals(0, BackupMangaHandler.syncRefs(1, flags.copy(includeManga = false), removedSince = null).size)
    }
}
