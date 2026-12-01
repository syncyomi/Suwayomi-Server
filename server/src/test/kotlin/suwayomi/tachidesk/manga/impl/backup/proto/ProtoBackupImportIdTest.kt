package suwayomi.tachidesk.manga.impl.backup.proto

import suwayomi.tachidesk.manga.impl.backup.BackupFlags
import suwayomi.tachidesk.manga.impl.backup.proto.models.Backup
import suwayomi.tachidesk.test.ApplicationTest
import kotlin.test.Test
import kotlin.test.assertEquals

class ProtoBackupImportIdTest : ApplicationTest() {
    private val nothing =
        BackupFlags(
            includeManga = false,
            includeCategories = false,
            includeChapters = false,
            includeTracking = false,
            includeHistory = false,
            includeClientData = false,
            includeServerSettings = false,
            includeUserSettings = false,
        )

    @Test
    fun `restores queued in the same millisecond get different ids`() {
        val ids = (1..50).map { ProtoBackupImport.restore(1, Backup(), nothing, SyncRestoreMode.ADOPT) }

        assertEquals(50, ids.toSet().size)
    }
}
