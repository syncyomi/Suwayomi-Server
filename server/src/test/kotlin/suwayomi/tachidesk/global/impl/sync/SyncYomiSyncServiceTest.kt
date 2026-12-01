package suwayomi.tachidesk.global.impl.sync

import android.app.Application
import android.content.Context
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.protobuf.ProtoBuf
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertAndGetId
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import suwayomi.tachidesk.global.impl.sync.FakeSyncServer.Companion.reply
import suwayomi.tachidesk.global.model.table.UserAccountTable
import suwayomi.tachidesk.manga.impl.backup.proto.models.Backup
import suwayomi.tachidesk.server.settings.userConfig
import suwayomi.tachidesk.server.settings.userSettings
import suwayomi.tachidesk.test.ApplicationTest
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SyncYomiSyncServiceTest : ApplicationTest() {
    private var userId = 0
    private val preferences by lazy { Injekt.get<Application>().getSharedPreferences("sync", Context.MODE_PRIVATE) }

    @BeforeEach
    fun setUp() {
        userId =
            transaction {
                UserAccountTable
                    .insertAndGetId {
                        it[UserAccountTable.username] = "service_a"
                        it[UserAccountTable.password] = "password"
                    }.value
            }
        userSettings.set(userId, userConfig.syncYomiEnabled, true)
        userSettings.set(userId, userConfig.syncYomiHost, HOST)
        userSettings.set(userId, userConfig.syncYomiApiKey, "secret")
    }

    @AfterEach
    fun tearDown() {
        SyncYomiSyncService.http = RetryingHttp(SyncHttpClient.shared)
        userSettings.resetAll(userId)
        preferences.edit().clear().apply()
        transaction { UserAccountTable.deleteWhere { UserAccountTable.id eq userId } }
    }

    private fun serving(server: FakeSyncServer) {
        SyncYomiSyncService.http = RetryingHttp(server.client, listOf(5.seconds, 20.seconds)) {}
    }

    private suspend fun sync() =
        SyncYomiSyncService.doSync(userId, SyncData(Backup()), full = false, startDate = Clock.System.now()) {}

    private fun answer(vararg headers: Pair<String, String>) =
        reply(200, ProtoBuf.encodeToByteArray(Backup.serializer(), Backup()), mapOf("X-Sync-Cursor" to "9") + headers)

    private fun eventMessages(server: FakeSyncServer) =
        server.requests
            .zip(server.bodies)
            .filter { (request, _) -> request.url.encodedPath == "/api/sync/event" }
            .map { (_, body) -> body.decodeToString() }

    @Test
    fun `a failing merge reports its code and a short body, to the caller and to the event log`() =
        runTest {
            val server =
                FakeSyncServer(
                    reply(200),
                    reply(200, "{}"),
                    reply(500, "e".repeat(5_000)),
                    reply(500, "e".repeat(5_000)),
                    reply(500, "e".repeat(5_000)),
                    reply(200),
                    reply(200),
                )
            serving(server)

            val failure = runCatching { sync() }.exceptionOrNull()

            val expected = "Failed to sync: 500 " + "e".repeat(200)
            assertEquals(expected, failure?.message)
            assertTrue(eventMessages(server).last().contains(expected))
            assertEquals(3, server.requests.count { it.url.encodedPath == "/api/sync/v2/merge" })
        }

    @Test
    fun `an api key that cannot be sent never shows up in the error or the events`() =
        runTest {
            userSettings.set(userId, userConfig.syncYomiApiKey, "to\u0000ken")
            val server = FakeSyncServer()
            serving(server)

            val failure = runCatching { sync() }.exceptionOrNull()

            assertEquals(INVALID_HEADER_MESSAGE, failure?.message)
            assertTrue(server.requests.isEmpty())
        }

    @Test
    fun `the api key is trimmed when it is read`() =
        runTest {
            userSettings.set(userId, userConfig.syncYomiApiKey, "secret\n")
            val server = FakeSyncServer(reply(200), reply(200, "{}"), answer(), reply(200))
            serving(server)

            sync()

            assertEquals(setOf("secret"), server.requests.mapNotNull { it.headers["X-API-Token"] }.toSet())
        }

    @Test
    fun `a v1 server that redirects fails with the fixed message and never names the target`() =
        runTest {
            val server =
                FakeSyncServer(
                    reply(200),
                    reply(404),
                    reply(302, "", mapOf("Location" to "https://evil.example/")),
                    reply(200),
                )
            serving(server)

            val failure = runCatching { sync() }.exceptionOrNull()

            assertEquals(REDIRECT_MESSAGE, failure?.message)
            assertFalse(eventMessages(server).joinToString().contains("evil.example"))
        }

    @Test
    fun `a merge answer is recorded with its cursor and a full sync stays requested until it is applied`() =
        runTest {
            val server = FakeSyncServer(reply(200), reply(200, "{}"), answer("X-Sync-Full-Requested" to "false"), reply(200))
            serving(server)

            val result = sync()

            assertEquals(9, SyncYomiSyncService.syncCursor(userId))
            assertTrue(preferences.getBoolean("${PREF_FULL_REQUESTED}_$userId", false))
            assertFalse(result.fullRequested)
        }

    @Test
    fun `the capabilities are read once per host`() =
        runTest {
            val server = FakeSyncServer(reply(200, "{}"))
            serving(server)

            assertTrue(SyncYomiSyncService.supportsV2(userId))
            assertTrue(SyncYomiSyncService.supportsV2(userId))

            assertEquals(1, server.requests.size)
        }

    @Test
    fun `a server that offers parts suggests its count and one without features suggests none`() =
        runTest {
            val withParts = FakeSyncServer(reply(200, """{"features":["parts"],"fullSync":{"parts":5}}"""))
            serving(withParts)
            assertEquals(5, SyncYomiSyncService.suggestedParts(userId))

            preferences.edit().clear().apply()
            val without = FakeSyncServer(reply(200, """{"version":2}"""))
            serving(without)
            assertNull(SyncYomiSyncService.suggestedParts(userId))
        }

    @Test
    fun `an old server has no parts and is not asked again`() =
        runTest {
            val server = FakeSyncServer(reply(404))
            serving(server)

            assertNull(SyncYomiSyncService.suggestedParts(userId))
            assertNull(SyncYomiSyncService.suggestedParts(userId))

            assertEquals(1, server.requests.size)
        }

    @Test
    fun `a full sync is due after a week and not before`() =
        runTest {
            preferences
                .edit()
                .putString("v2_probed_host_$userId", HOST)
                .putBoolean("server_supports_v2_$userId", true)
                .putLong("${PREF_CURSOR}_$userId", 5)
                .putLong("${PREF_LAST_FULL_SYNC}_$userId", (Clock.System.now() - 6.days).toEpochMilliseconds())
                .apply()
            assertFalse(SyncYomiSyncService.needsFullSync(userId))

            preferences
                .edit()
                .putLong("${PREF_LAST_FULL_SYNC}_$userId", (Clock.System.now() - 8.days).toEpochMilliseconds())
                .apply()
            assertTrue(SyncYomiSyncService.needsFullSync(userId))
        }

    @Test
    fun `an unreachable capabilities probe is an error`() =
        runTest {
            val server = FakeSyncServer(reply(503), reply(503), reply(503))
            serving(server)

            val failure = runCatching { SyncYomiSyncService.supportsV2(userId) }.exceptionOrNull()

            assertIs<SyncYomiException>(failure)
        }

    private companion object {
        const val HOST = "http://sync.example"
    }
}
