package suwayomi.tachidesk.global.impl.sync

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import suwayomi.tachidesk.test.ApplicationTest
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FullSyncRunStoreTest : ApplicationTest() {
    private val userId = 9_001
    private val otherUserId = 9_002
    private lateinit var preferences: SharedPreferences

    private val run =
        FullSyncRun(
            host = "https://sync.example",
            apiKeyDigest = "abc123",
            cursor = 50,
            count = 4,
            startedAt = 1_799_999_000,
            nextPart = 2,
            smallestCursor = 60,
            fullRequested = true,
        )

    private fun store(user: Int = userId) = PreferencesFullSyncRunStore(preferences, user, Json) { 1_800_000_000_000 }

    @BeforeEach
    fun setUp() {
        preferences = Injekt.get<Application>().getSharedPreferences("sync", Context.MODE_PRIVATE)
        preferences.edit().clear().apply()
    }

    @AfterEach
    fun tearDown() {
        preferences.edit().clear().apply()
    }

    @Test
    fun `the cursor is the one the user holds`() {
        preferences.edit().putLong("${PREF_CURSOR}_$userId", 50).apply()

        assertEquals(50, store().cursor)
        assertEquals(0, store(otherUserId).cursor)
    }

    @Test
    fun `a saved run loads back unchanged`() {
        store().save(run)

        assertEquals(run, store().load())
    }

    @Test
    fun `a run belongs to its user`() {
        store().save(run)

        assertNull(store(otherUserId).load())
    }

    @Test
    fun `no run is saved by default`() {
        assertNull(store().load())
    }

    @Test
    fun `an unreadable run is not resumed`() {
        preferences.edit().putString("${PREF_FULL_SYNC_RUN}_$userId", "{not json").apply()

        assertNull(store().load())
    }

    @Test
    fun `completing a run stores the cursor and the flags and forgets the run`() {
        val store = store()
        store.save(run)

        store.complete(cursor = 60, fullRequested = true)

        assertEquals(60, preferences.getLong("${PREF_CURSOR}_$userId", 0))
        assertTrue(preferences.getBoolean("${PREF_FULL_REQUESTED}_$userId", false))
        assertEquals(1_800_000_000_000, preferences.getLong("${PREF_LAST_FULL_SYNC}_$userId", 0))
        assertNull(store.load())
    }

    @Test
    fun `completing a run for one user leaves the others untouched`() {
        store(otherUserId).save(run)

        store().complete(cursor = 60, fullRequested = true)

        assertEquals(run, store(otherUserId).load())
        assertEquals(0, preferences.getLong("${PREF_CURSOR}_$otherUserId", 0))
    }

    @Test
    fun `completing a run clears a full sync request the server no longer makes`() {
        preferences.edit().putBoolean("${PREF_FULL_REQUESTED}_$userId", true).apply()

        store().complete(cursor = 60, fullRequested = false)

        assertFalse(preferences.getBoolean("${PREF_FULL_REQUESTED}_$userId", true))
    }
}
