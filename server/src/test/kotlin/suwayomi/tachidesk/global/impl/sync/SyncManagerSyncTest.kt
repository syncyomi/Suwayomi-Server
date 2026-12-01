package suwayomi.tachidesk.global.impl.sync

import android.app.Application
import android.content.Context
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.GzipSource
import okio.buffer
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import suwayomi.tachidesk.global.impl.sync.FakeSyncServer.Companion.reply
import suwayomi.tachidesk.global.model.table.UserAccountTable
import suwayomi.tachidesk.manga.impl.backup.proto.ProtoBackupImport
import suwayomi.tachidesk.manga.impl.backup.proto.models.Backup
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupDeletedItem
import suwayomi.tachidesk.manga.impl.backup.proto.models.BackupManga
import suwayomi.tachidesk.manga.model.table.MangaTable
import suwayomi.tachidesk.manga.model.table.MangaUserTable
import suwayomi.tachidesk.server.settings.userConfig
import suwayomi.tachidesk.server.settings.userSettings
import suwayomi.tachidesk.test.ApplicationTest
import suwayomi.tachidesk.test.clearTables
import suwayomi.tachidesk.test.createLibraryManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SyncManagerSyncTest : ApplicationTest() {
    private class MergeCall(
        val request: Request,
        val backup: Backup,
    ) {
        val part: String? get() = request.header("X-Sync-Part")
        val cursor: String? get() = request.header("X-Sync-Cursor")
    }

    private var userId = 0
    private val merges = mutableListOf<MergeCall>()
    private val paths = mutableListOf<String>()
    private val preferences by lazy { Injekt.get<Application>().getSharedPreferences("sync", Context.MODE_PRIVATE) }

    @BeforeEach
    fun setUp() {
        userId =
            transaction {
                UserAccountTable
                    .insertAndGetId {
                        it[UserAccountTable.username] = "sync_e2e"
                        it[UserAccountTable.password] = "password"
                    }.value
            }
        userSettings.set(userId, userConfig.syncYomiEnabled, true)
        userSettings.set(userId, userConfig.syncYomiHost, HOST)
        userSettings.set(userId, userConfig.syncYomiApiKey, "secret")
        preferences.edit().putInt("sync_schema_$userId", 1).apply()
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
        SyncYomiSyncService.http = RetryingHttp(SyncHttpClient.shared)
        userSettings.resetAll(userId)
        preferences.edit().clear().apply()
        merges.clear()
        paths.clear()
        clearTables(MangaTable)
        transaction { UserAccountTable.deleteWhere { UserAccountTable.id eq userId } }
    }

    private fun decode(request: Request): Backup {
        val raw = Buffer().also { request.body?.writeTo(it) }
        val plain = GzipSource(raw).buffer().readByteArray()
        return ProtoBuf.decodeFromByteArray(Backup.serializer(), plain)
    }

    private fun answer(
        call: MergeCall,
        cursor: Long,
        backup: Backup = Backup(backupCategories = call.backup.backupCategories),
        changed: Boolean = true,
        fullRequested: Boolean = false,
        echoPart: Boolean = true,
    ): Response {
        val headers =
            buildMap {
                put("X-Sync-Cursor", cursor.toString())
                put("X-Sync-Changed", changed.toString())
                put("X-Sync-Full-Requested", fullRequested.toString())
                call.part?.takeIf { echoPart }?.let { put("X-Sync-Part", it) }
            }
        return reply(200, ProtoBuf.encodeToByteArray(Backup.serializer(), backup), headers)(call.request)
    }

    private fun serve(
        capabilities: String = CAPABILITIES_WITH_PARTS,
        onMerge: (MergeCall) -> Response,
    ): FakeSyncServer {
        val server =
            FakeSyncServer.routing { request ->
                val path = request.url.encodedPath
                paths += path
                when (path) {
                    "/api/sync/v2/capabilities" -> {
                        reply(200, capabilities)(request)
                    }

                    "/api/sync/v2/merge" -> {
                        val call = MergeCall(request, decode(request))
                        merges += call
                        onMerge(call)
                    }

                    else -> {
                        reply(200, "{}")(request)
                    }
                }
            }
        SyncYomiSyncService.http = RetryingHttp(server.client, listOf(5.seconds, 20.seconds)) {}
        return server
    }

    private fun syncAndWait(): SyncManager.SyncState {
        SyncManager.syncStates.remove(userId)
        SyncManager.startSync(userId)
        val deadline = System.currentTimeMillis() + 30_000
        while (
            SyncManager.lastSyncState(userId).value !is SyncManager.SyncState.Error &&
            SyncManager.lastSyncState(userId).value !is SyncManager.SyncState.Success &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(50)
        }
        return assertNotNull(SyncManager.lastSyncState(userId).value)
    }

    private fun library(vararg urls: String) = urls.forEach { createLibraryManga(it, userId) }

    private fun cursor() = preferences.getLong("${PREF_CURSOR}_$userId", 0)

    private fun lastFullSync() = preferences.getLong("${PREF_LAST_FULL_SYNC}_$userId", 0)

    private fun lastPushedAt() = preferences.getLong("last_pushed_at_$userId", 0)

    private fun fullRequested() = preferences.getBoolean("${PREF_FULL_REQUESTED}_$userId", false)

    private fun runOf() = PreferencesFullSyncRunStore(preferences, userId).load()

    private fun prepareDelta() {
        preferences
            .edit()
            .putString("v2_probed_host_$userId", HOST)
            .putBoolean("server_supports_v2_$userId", true)
            .putLong("${PREF_CURSOR}_$userId", 5)
            .putLong("${PREF_LAST_FULL_SYNC}_$userId", Clock.System.now().toEpochMilliseconds())
            .putLong("last_pushed_at_$userId", 10)
            .apply()
    }

    private fun inLibrary(url: String) =
        transaction {
            MangaTable
                .selectAll()
                .where { (MangaTable.url eq url) and (MangaTable.sourceReference eq 1L) }
                .single()[MangaTable.id]
                .value
                .let { id ->
                    MangaUserTable
                        .selectAll()
                        .where { (MangaUserTable.manga eq id) and (MangaUserTable.user eq userId) }
                        .single()[MangaUserTable.inLibrary]
                }
        }

    @Test
    fun `a parted run sends every part once with the cursor held before it and stores the smallest cursor`() {
        library("a", "b", "c", "d", "e", "f")
        val cursors = ArrayDeque(listOf(30L, 20L, 40L))
        serve { answer(it, cursors.removeFirst()) }

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Success>(state)
        assertEquals(listOf("0/3", "1/3", "2/3"), merges.map { it.part })
        assertEquals(setOf("0"), merges.map { it.cursor }.toSet())
        assertTrue(merges.all { it.request.header("X-Sync-Full") == "true" })
        val uploaded =
            merges.map { call ->
                call.backup.backupManga
                    .map { it.url }
                    .toSet()
            }
        assertEquals(setOf("a", "b", "c", "d", "e", "f"), uploaded.flatten().toSet())
        merges.forEachIndexed { index, call ->
            assertTrue(call.backup.backupManga.all { partOf(it.source, it.url, 3) == index })
        }
        assertEquals(20, cursor())
        assertTrue(lastFullSync() > 0)
        assertTrue(lastPushedAt() > 0)
        assertNull(runOf())
    }

    @Test
    fun `a failed part leaves the cursor, the full sync time and the push time alone and the next sync resumes there`() {
        library("a", "b")
        var failing = true
        serve { call ->
            if (call.part == "1/3" && failing) reply(400, "bad part")(call.request) else answer(call, 30)
        }

        val failed = syncAndWait()

        assertIs<SyncManager.SyncState.Error>(failed)
        assertEquals(0, cursor())
        assertEquals(0, lastFullSync())
        assertEquals(0, lastPushedAt())
        assertEquals(1, runOf()?.nextPart)

        val firstStart = Clock.System.now().epochSeconds - 3_600
        PreferencesFullSyncRunStore(preferences, userId).save(assertNotNull(runOf()).copy(startedAt = firstStart))
        failing = false
        merges.clear()
        val resumed = syncAndWait()

        assertIs<SyncManager.SyncState.Success>(resumed)
        assertEquals(listOf("1/3", "2/3"), merges.map { it.part })
        assertEquals(setOf("0"), merges.map { it.cursor }.toSet())
        assertEquals(30, cursor())
        assertEquals(firstStart, lastPushedAt())
    }

    @Test
    fun `a server without features gets one full request and no part`() {
        library("a")
        serve(capabilities = """{"version":2}""") { answer(it, 12) }

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Success>(state)
        assertEquals(1, merges.size)
        assertNull(merges.single().part)
        assertEquals("true", merges.single().request.header("X-Sync-Full"))
        assertEquals(12, cursor())
        assertTrue(lastFullSync() > 0)
    }

    @Test
    fun `a payload too large answer doubles the parts and starts again from the first`() {
        library("a")
        var first = true
        serve { call ->
            if (first) {
                first = false
                reply(413, "too big")(call.request)
            } else {
                answer(call, 50)
            }
        }

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Success>(state)
        assertEquals("0/3", merges.first().part)
        assertEquals((0..5).map { "$it/6" }, merges.drop(1).map { it.part })
    }

    @Test
    fun `an answer that does not echo the part fails the sync before anything is applied`() {
        library("a")
        serve { answer(it, 50, echoPart = false) }

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Error>(state)
        assertEquals(0, cursor())
        assertEquals(0, lastPushedAt())
        assertEquals(0, runOf()?.nextPart)
    }

    @Test
    fun `a chapter deleted during part 0 is submitted before part 1`() {
        library("a")
        serve { call ->
            if (call.part == "0/3") SyncYomiSyncService.recordChapterListChange(listOf("1|/m\u001f/c"), emptyList())
            answer(call, 30)
        }

        syncAndWait()

        val deletionAt = paths.indexOf("/api/sync/v2/deletions")
        assertTrue(deletionAt > paths.indexOf("/api/sync/v2/merge"))
        assertTrue(deletionAt < paths.lastIndexOf("/api/sync/v2/merge") - 1)
        assertEquals(emptySet(), SyncYomiSyncService.pendingDeletedChapters(userId))
    }

    @Test
    fun `a delta whose restore fails is a failed sync that keeps a full sync requested`() {
        prepareDelta()
        serve { call ->
            answer(call, 6, backup = Backup(backupManga = listOf(BackupManga(source = 1, url = "remote", title = "remote", version = 1))))
        }
        mockkObject(ProtoBackupImport)
        every { ProtoBackupImport.restore(any(), any<Backup>(), any(), any()) } returns "failing"
        every { ProtoBackupImport.getRestoreState("failing") } returns ProtoBackupImport.BackupRestoreState.Failure

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Error>(state)
        assertTrue(fullRequested())
        assertEquals(10, lastPushedAt())
    }

    @Test
    fun `a delta whose restore state has vanished is a failed sync and not a wait that never ends`() {
        prepareDelta()
        serve { call ->
            answer(call, 6, backup = Backup(backupManga = listOf(BackupManga(source = 1, url = "remote", title = "remote", version = 1))))
        }
        mockkObject(ProtoBackupImport)
        every { ProtoBackupImport.restore(any(), any<Backup>(), any(), any()) } returns "vanished"
        every { ProtoBackupImport.getRestoreState("vanished") } returns null

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Error>(state)
        assertTrue(fullRequested())
        assertEquals(10, lastPushedAt())
    }

    @Test
    fun `a delta whose restore throws keeps a full sync requested and the push time`() {
        prepareDelta()
        serve { call ->
            answer(call, 6, backup = Backup(backupManga = listOf(BackupManga(source = 1, url = "remote", title = "remote", version = 1))))
        }
        mockkObject(ProtoBackupImport)
        every { ProtoBackupImport.restore(any(), any<Backup>(), any(), any()) } throws IllegalStateException("boom")

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Error>(state)
        assertTrue(fullRequested())
        assertEquals(10, lastPushedAt())
    }

    @Test
    fun `a delta that is applied stores the server's full sync request and the push time`() {
        prepareDelta()
        library("gone")
        serve { call ->
            val deletions = listOf(BackupDeletedItem(kind = "manga", key = "1|gone", seq = 6, at = 0))
            answer(call, 6, backup = Backup(deletions = deletions), changed = false, fullRequested = false)
        }

        val state = syncAndWait()

        assertIs<SyncManager.SyncState.Success>(state)
        assertFalse(inLibrary("gone"))
        assertFalse(fullRequested())
        assertTrue(lastPushedAt() > 10)
        assertEquals(6, cursor())
        assertEquals(emptySet(), SyncYomiSyncService.pendingDeletedChapters(userId))
    }

    private companion object {
        const val HOST = "http://sync.example"
        const val CAPABILITIES_WITH_PARTS = """{"version":2,"features":["parts"],"fullSync":{"parts":3}}"""
    }
}
