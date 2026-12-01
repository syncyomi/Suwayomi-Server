package suwayomi.tachidesk.manga.impl.backup.proto

import kotlin.test.Test
import kotlin.test.assertEquals

class ProtoBackupImportIdTest {
    @Test
    fun `restore ids generated back to back are all different`() {
        val ids = (1..1_000).map { ProtoBackupImport.newRestoreId() }

        assertEquals(1_000, ids.toSet().size)
    }
}
