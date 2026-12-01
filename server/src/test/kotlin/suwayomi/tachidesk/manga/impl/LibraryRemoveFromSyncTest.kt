package suwayomi.tachidesk.manga.impl

import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.MangaUserTable
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.clearTables
import suwayomi.tachidesk.test.createLibraryManga
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibraryRemoveFromSyncTest : ApplicationTest() {
    @AfterEach
    fun tearDown() {
        clearTables(MangaTable)
    }

    private fun row(mangaId: Int) =
        transaction {
            MangaUserTable
                .selectAll()
                .where { (MangaUserTable.manga eq mangaId) and (MangaUserTable.user eq 1) }
                .single()
        }

    @Test
    fun `removing a manga on the user's word bumps its version`() {
        val mangaId = createLibraryManga("remove-by-user")
        val before = row(mangaId)[MangaUserTable.version]

        Library.removeMangaFromLibrary(1, mangaId)

        assertFalse(row(mangaId)[MangaUserTable.inLibrary])
        assertTrue(row(mangaId)[MangaUserTable.version] > before)
    }

    @Test
    fun `removing a manga on the server's word keeps its version and leaves no sync flag`() {
        val mangaId = createLibraryManga("remove-by-server")
        val before = row(mangaId)[MangaUserTable.version]

        Library.removeMangaFromLibrary(1, mangaId, fromSync = true)

        assertFalse(row(mangaId)[MangaUserTable.inLibrary])
        assertEquals(before, row(mangaId)[MangaUserTable.version])
        assertFalse(row(mangaId)[MangaUserTable.isSyncing])
    }
}
