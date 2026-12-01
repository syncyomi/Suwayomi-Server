package suwayomi.tachidesk.global.impl.sync

import kotlinx.coroutines.test.runTest
import suwayomi.tachidesk.manga.impl.backup.proto.models.Backup
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupCategory
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupManga
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PartedLibraryTest {
    private val onePiece = MangaSyncRef(id = 10, sourceId = 2499283573021220255, url = "/manga/one-piece", chapterCount = 1100)
    private val short = MangaSyncRef(id = 20, sourceId = 1, url = "/m", chapterCount = 12)
    private val loaded = mutableListOf<Collection<Int>>()
    private val sourceCalls = mutableListOf<Set<Long>>()

    private fun library(vararg refs: MangaSyncRef) =
        PartedLibrary(
            refs = refs.toList(),
            backupPart = { ids ->
                loaded += ids
                Backup(
                    backupManga = ids.map { BackupManga(source = 1, url = "/id-$it") },
                    backupCategories = listOf(BackupCategory(name = "Reading", order = 1)),
                )
            },
            sources = { sourceIds ->
                sourceCalls += sourceIds
                sourceIds.map { BackupSource(name = "s", sourceId = it) }
            },
        )

    @Test
    fun `the chapters of every manga to sync add up`() =
        runTest {
            assertEquals(1112, library(onePiece, short).chapterCount())
        }

    @Test
    fun `a part holds exactly the manga that hash into it`() =
        runTest {
            val library = library(onePiece, short)

            assertEquals(listOf("/id-10"), library.backupOf(part = 3, count = 4).backupManga.map { it.url })
            assertEquals(listOf("/id-20"), library.backupOf(part = 0, count = 4).backupManga.map { it.url })
            assertTrue(library.backupOf(part = 1, count = 4).backupManga.isEmpty())
            assertTrue(library.backupOf(part = 2, count = 4).backupManga.isEmpty())
        }

    @Test
    fun `only the manga of the part are loaded`() =
        runTest {
            library(onePiece, short).backupOf(part = 3, count = 4)

            assertEquals(listOf<Collection<Int>>(listOf(10)), loaded)
        }

    @Test
    fun `every part carries the complete category list, also an empty one`() =
        runTest {
            val library = library(onePiece, short)

            (0..3).forEach { part ->
                assertEquals(listOf("Reading"), library.backupOf(part, 4).backupCategories.map { it.name })
            }
        }

    @Test
    fun `the sources of the whole library travel in part 0 only`() =
        runTest {
            val library = library(onePiece, short)

            val first = library.backupOf(part = 0, count = 4)
            val later = (1..3).map { library.backupOf(part = it, count = 4) }

            assertEquals(setOf(onePiece.sourceId, short.sourceId), first.backupSources.map { it.sourceId }.toSet())
            assertTrue(later.all { it.backupSources.isEmpty() })
            assertEquals(listOf(setOf(onePiece.sourceId, short.sourceId)), sourceCalls)
        }

    @Test
    fun `across all parts every manga is uploaded exactly once`() =
        runTest {
            val refs = (1..200).map { MangaSyncRef(id = it, sourceId = (it % 7).toLong(), url = "/m$it", chapterCount = 1) }
            val library = library(*refs.toTypedArray())

            val urls = (0 until 13).flatMap { library.backupOf(it, 13).backupManga.map { manga -> manga.url } }

            assertEquals(refs.map { "/id-${it.id}" }.sorted(), urls.sorted())
        }
}
