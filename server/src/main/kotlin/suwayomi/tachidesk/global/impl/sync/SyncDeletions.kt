package suwayomi.tachidesk.global.impl.sync

import io.github.oshai.kotlinlogging.KotlinLogging
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import suwayomi.tachidesk.manga.impl.Category
import suwayomi.tachidesk.manga.impl.Chapter
import suwayomi.tachidesk.manga.impl.Library.handleMangaThumbnail
import suwayomi.tachidesk.manga.impl.backup.BackupFlags
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupDeletedItem
import suwayomi.tachidesk.manga.model.table.CategoryMangaTable
import suwayomi.tachidesk.manga.model.table.CategoryTable
import suwayomi.tachidesk.manga.model.table.ChapterTable
import suwayomi.tachidesk.manga.model.table.ChapterUserTable
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.MangaUserTable
import suwayomi.tachidesk.manga.model.table.getWithUserData

private const val MANGA_KEY_SEPARATOR = '|'
private const val CHAPTER_KEY_SEPARATOR = '\u001f'
private const val CATEGORY_UID_PREFIX = "uid:"
private const val CATEGORY_NAME_PREFIX = "name:"
private const val ID_CHUNK = 500

private val logger = KotlinLogging.logger {}

internal const val TOMBSTONE_MANGA = "manga"
internal const val TOMBSTONE_CHAPTER = "chapter"
internal const val TOMBSTONE_HISTORY = "history"
internal const val TOMBSTONE_CATEGORY = "category"

internal data class MangaTombstone(
    val sourceId: Long,
    val mangaUrl: String,
    val at: Long,
)

internal data class ChapterTombstone(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val at: Long,
)

internal sealed interface CategoryIdentity {
    data class Uid(
        val uid: Long,
    ) : CategoryIdentity

    data class Name(
        val name: String,
    ) : CategoryIdentity
}

internal data class CategoryTombstone(
    val identity: CategoryIdentity,
    val at: Long,
)

internal class DeletionPlan(
    val manga: List<MangaTombstone>,
    val chapters: List<ChapterTombstone>,
    val history: List<ChapterTombstone>,
    val categories: List<CategoryTombstone>,
    val ignoredKinds: Set<String>,
) {
    val isEmpty: Boolean get() = manga.isEmpty() && chapters.isEmpty() && history.isEmpty() && categories.isEmpty()
}

internal fun deletionPlan(deletions: List<BackupDeletedItem>): DeletionPlan {
    val manga = mutableListOf<MangaTombstone>()
    val chapters = mutableListOf<ChapterTombstone>()
    val history = mutableListOf<ChapterTombstone>()
    val categories = mutableListOf<CategoryTombstone>()
    val ignored = mutableSetOf<String>()

    deletions.forEach { item ->
        val readable =
            when (item.kind) {
                TOMBSTONE_MANGA -> {
                    mangaKeyOf(item.key)?.let { (sourceId, url) -> manga += MangaTombstone(sourceId, url, item.at) }
                }

                TOMBSTONE_CHAPTER -> {
                    chapterKeyOf(item.key, item.at)?.let { chapters += it }
                }

                TOMBSTONE_HISTORY -> {
                    chapterKeyOf(item.key, item.at)?.let { history += it }
                }

                TOMBSTONE_CATEGORY -> {
                    categoryIdentityOf(item.key)?.let { categories += CategoryTombstone(it, item.at) }
                }

                else -> {
                    ignored += item.kind
                    Unit
                }
            }
        if (readable == null) logger.warn { "Ignoring ${item.kind} tombstone with an unreadable key" }
    }

    return DeletionPlan(manga, chapters, history, categories, ignored)
}

private fun mangaKeyOf(key: String): Pair<Long, String>? {
    val separator = key.indexOf(MANGA_KEY_SEPARATOR)
    if (separator <= 0 || separator == key.lastIndex) return null
    val sourceId = key.substring(0, separator).toLongOrNull() ?: return null
    return sourceId to key.substring(separator + 1)
}

private fun chapterKeyOf(
    key: String,
    at: Long,
): ChapterTombstone? {
    val separator = key.indexOf(CHAPTER_KEY_SEPARATOR)
    if (separator < 0 || separator == key.lastIndex) return null
    val (sourceId, mangaUrl) = mangaKeyOf(key.substring(0, separator)) ?: return null
    return ChapterTombstone(sourceId, mangaUrl, key.substring(separator + 1), at)
}

private fun categoryIdentityOf(key: String): CategoryIdentity? =
    when {
        key.startsWith(CATEGORY_UID_PREFIX) -> {
            key.removePrefix(CATEGORY_UID_PREFIX).toLongOrNull()?.let { CategoryIdentity.Uid(it) }
        }

        key.startsWith(CATEGORY_NAME_PREFIX) -> {
            key.removePrefix(CATEGORY_NAME_PREFIX).takeIf { it.isNotEmpty() }?.let { CategoryIdentity.Name(it) }
        }

        else -> {
            null
        }
    }

internal suspend fun applyDeletions(
    userId: Int,
    plan: DeletionPlan,
    flags: BackupFlags,
) {
    if (plan.ignoredKinds.isNotEmpty()) logger.debug { "Not applying tombstones of kinds ${plan.ignoredKinds.joinToString()}" }
    if (flags.includeManga) removeFromLibrary(userId, plan.manga)
    if (flags.includeChapters) deleteChapters(userId, plan.chapters)
    if (flags.includeHistory) clearHistory(userId, plan.history)
    if (flags.includeCategories) deleteCategories(userId, plan.categories)
}

private fun isOlderThan(
    tombstoneAt: Long,
    localChangeAt: Long,
): Boolean = tombstoneAt > 0 && localChangeAt > tombstoneAt

private fun removeFromLibrary(
    userId: Int,
    tombstones: List<MangaTombstone>,
) {
    val removed =
        tombstones.mapNotNull { tombstone ->
            transaction {
                val row =
                    MangaTable
                        .getWithUserData(userId)
                        .select(MangaTable.id, MangaUserTable.lastModifiedAt)
                        .where {
                            (MangaTable.sourceReference eq tombstone.sourceId) and
                                (MangaTable.url eq tombstone.mangaUrl) and
                                (MangaUserTable.inLibrary eq true)
                        }.firstOrNull() ?: return@transaction null
                if (isOlderThan(tombstone.at, row[MangaUserTable.lastModifiedAt])) return@transaction null

                val mangaId = row[MangaTable.id].value
                val ownRow = (MangaUserTable.manga eq mangaId) and (MangaUserTable.user eq userId)
                MangaUserTable.update({ ownRow }) {
                    it[inLibrary] = false
                    it[isSyncing] = true
                }
                MangaUserTable.update({ ownRow }) { it[isSyncing] = false }
                mangaId
            }
        }
    removed.forEach { handleMangaThumbnail(it) }
}

private fun chaptersByManga(tombstones: List<ChapterTombstone>) = tombstones.groupBy { it.sourceId to it.mangaUrl }

private fun localChapters(
    userId: Int,
    mangaKey: Pair<Long, String>,
    tombstones: List<ChapterTombstone>,
    inLibraryOnly: Boolean,
) = transaction {
    val mangaId =
        MangaTable
            .getWithUserData(userId)
            .select(MangaTable.id)
            .where {
                (MangaTable.sourceReference eq mangaKey.first) and
                    (MangaTable.url eq mangaKey.second) and
                    (if (inLibraryOnly) MangaUserTable.inLibrary eq true else Op.TRUE)
            }.firstOrNull()
            ?.get(MangaTable.id)
            ?.value ?: return@transaction emptyList()
    val atByUrl = tombstones.associate { it.chapterUrl to it.at }
    atByUrl.keys.chunked(ID_CHUNK).flatMap { urls ->
        ChapterTable
            .getWithUserData(userId)
            .selectAll()
            .where { (ChapterTable.manga eq mangaId) and (ChapterTable.url inList urls) }
            .map { LocalChapter(mangaId, it, atByUrl.getValue(it[ChapterTable.url])) }
    }
}

private class LocalChapter(
    val mangaId: Int,
    row: ResultRow,
    val tombstoneAt: Long,
) {
    val id: Int = row[ChapterTable.id].value
    val modifiedAt: Long = maxOf(row.getOrNull(ChapterUserTable.lastModifiedAt) ?: 0, row[ChapterTable.fetchedAt])
    val lastReadAt: Long = row.getOrNull(ChapterUserTable.lastReadAt) ?: 0
}

private suspend fun deleteChapters(
    userId: Int,
    tombstones: List<ChapterTombstone>,
) {
    chaptersByManga(tombstones).forEach { (mangaKey, items) ->
        val chapters =
            localChapters(userId, mangaKey, items, inLibraryOnly = true)
                .filterNot { isOlderThan(it.tombstoneAt, it.modifiedAt) }
        chapters.map { it.id }.chunked(ID_CHUNK).forEach { chunk ->
            Chapter.deleteDownloadedChapters(userId, chunk)
            transaction {
                ChapterUserTable.deleteWhere { (ChapterUserTable.chapter inList chunk) and (ChapterUserTable.user eq userId) }
                deleteChaptersNobodyElseHolds(userId, chapters.first().mangaId, chunk)
            }
        }
    }
}

private fun deleteChaptersNobodyElseHolds(
    userId: Int,
    mangaId: Int,
    chapterIds: List<Int>,
) {
    val anotherUserKeepsManga =
        MangaUserTable
            .select(MangaUserTable.id)
            .where {
                (MangaUserTable.manga eq mangaId) and
                    (MangaUserTable.user neq userId) and
                    (MangaUserTable.inLibrary eq true)
            }.any()
    if (anotherUserKeepsManga) return

    val held =
        ChapterUserTable
            .select(ChapterUserTable.chapter)
            .where { (ChapterUserTable.chapter inList chapterIds) and (ChapterUserTable.user neq userId) }
            .map { it[ChapterUserTable.chapter].value }
            .toSet()
    ChapterTable.deleteWhere { ChapterTable.id inList (chapterIds - held) }
}

private fun clearHistory(
    userId: Int,
    tombstones: List<ChapterTombstone>,
) {
    chaptersByManga(tombstones).forEach { (mangaKey, items) ->
        val ids =
            localChapters(userId, mangaKey, items, inLibraryOnly = false)
                .filter { it.lastReadAt > 0 && !isOlderThan(it.tombstoneAt, it.lastReadAt) }
                .map { it.id }
        ids.chunked(ID_CHUNK).forEach { chunk ->
            transaction {
                ChapterUserTable.update({ (ChapterUserTable.chapter inList chunk) and (ChapterUserTable.user eq userId) }) {
                    it[lastReadAt] = 0
                }
            }
        }
    }
}

private fun deleteCategories(
    userId: Int,
    tombstones: List<CategoryTombstone>,
) {
    if (tombstones.isEmpty()) return
    transaction {
        val local =
            CategoryTable
                .selectAll()
                .where { (CategoryTable.user eq userId) and (CategoryTable.isDefaultCategory eq false) }
                .toList()
        val doomed =
            tombstones
                .mapNotNull { tombstone ->
                    local.firstOrNull { row ->
                        when (val identity = tombstone.identity) {
                            is CategoryIdentity.Uid -> row[CategoryTable.uid] == identity.uid
                            is CategoryIdentity.Name -> row[CategoryTable.name] == identity.name
                        } && !isOlderThan(tombstone.at, row[CategoryTable.lastModifiedAt])
                    }
                }.map { it[CategoryTable.id].value }
                .distinct()
        if (doomed.isEmpty()) return@transaction

        val affectedManga =
            CategoryMangaTable
                .select(CategoryMangaTable.manga)
                .where { (CategoryMangaTable.category inList doomed) and (CategoryMangaTable.user eq userId) }
                .map { it[CategoryMangaTable.manga].value }
        val affected = (MangaUserTable.manga inList affectedManga) and (MangaUserTable.user eq userId)
        MangaUserTable.update({ affected }) { it[isSyncing] = true }
        CategoryTable.update({ CategoryTable.user eq userId }) { it[isSyncing] = true }

        CategoryTable.deleteWhere { (CategoryTable.id inList doomed) and (CategoryTable.user eq userId) }
        Category.normalizeCategories(userId)

        MangaUserTable.update({ affected }) { it[isSyncing] = false }
        CategoryTable.update({ CategoryTable.user eq userId }) { it[isSyncing] = false }
    }
}
