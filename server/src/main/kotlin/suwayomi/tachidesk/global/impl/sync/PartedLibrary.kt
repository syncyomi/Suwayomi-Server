package suwayomi.tachidesk.global.impl.sync

import suwayomi.tachidesk.manga.impl.backup.proto.models.Backup
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupSource

internal class MangaSyncRef(
    val id: Int,
    val sourceId: Long,
    val url: String,
    val chapterCount: Long,
)

internal class PartedLibrary(
    private val refs: List<MangaSyncRef>,
    private val backupPart: (Collection<Int>) -> Backup,
    private val sources: (Set<Long>) -> List<BackupSource>,
) : PartLibrary {
    override suspend fun chapterCount(): Long = refs.sumOf { it.chapterCount }

    override suspend fun backupOf(
        part: Int,
        count: Int,
    ): Backup {
        val ids = refs.filter { partOf(it.sourceId, it.url, count) == part }.map { it.id }
        val backup = backupPart(ids)
        if (part != 0) return backup
        return backup.copy(backupSources = sources(refs.mapTo(mutableSetOf()) { it.sourceId }))
    }
}
