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

    private fun state(user: Int = userId) = FullSyncPreferences(preferences, user)

    private fun store(user: Int = userId) = PreferencesFullSyncRunStore(state(user), Json) { 1_800_000_000_000 }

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
        state().completeRun(cursor = 50, fullRequested = false, completedAtMillis = 0)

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
        state().saveRun("{not json")

        assertNull(store().load())
    }

    @Test
    fun `completing a run stores the cursor and the flags and forgets the run`() {
        val store = store()
        store.save(run)

        store.complete(cursor = 60, fullRequested = true)

        assertEquals(60, state().cursor)
        assertTrue(state().fullRequested)
        assertEquals(1_800_000_000_000, state().lastFullSyncMillis)
        assertNull(store.load())
    }

    @Test
    fun `completing a run for one user leaves the others untouched`() {
        store(otherUserId).save(run)

        store().complete(cursor = 60, fullRequested = true)

        assertEquals(run, store(otherUserId).load())
        assertEquals(0, state(otherUserId).cursor)
    }

    @Test
    fun `completing a run clears a full sync request the server no longer makes`() {
        state().fullRequested = true

        store().complete(cursor = 60, fullRequested = false)

        assertFalse(state().fullRequested)
    }
}
