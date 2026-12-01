package suwayomi.tachidesk.global.impl.sync

import android.content.SharedPreferences
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

internal interface FullSyncRunStore {
    val cursor: Long

    fun load(): FullSyncRun?

    fun save(run: FullSyncRun)

    fun complete(
        cursor: Long,
        fullRequested: Boolean,
    )
}

internal class PreferencesFullSyncRunStore(
    private val preferences: SharedPreferences,
    private val userId: Int,
    private val json: Json = Json,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : FullSyncRunStore {
    private val logger = KotlinLogging.logger {}

    override val cursor: Long get() = preferences.getLong("${PREF_CURSOR}_$userId", 0L)

    override fun load(): FullSyncRun? {
        val stored = preferences.getString("${PREF_FULL_SYNC_RUN}_$userId", null) ?: return null
        return try {
            json.decodeFromString(FullSyncRun.serializer(), stored)
        } catch (e: SerializationException) {
            logger.warn { "Dropping an unreadable full sync run: ${e.message}" }
            null
        }
    }

    override fun save(run: FullSyncRun) {
        preferences
            .edit()
            .putString("${PREF_FULL_SYNC_RUN}_$userId", json.encodeToString(FullSyncRun.serializer(), run))
            .apply()
    }

    override fun complete(
        cursor: Long,
        fullRequested: Boolean,
    ) {
        preferences
            .edit()
            .putLong("${PREF_CURSOR}_$userId", cursor)
            .putBoolean("${PREF_FULL_REQUESTED}_$userId", fullRequested)
            .putLong("${PREF_LAST_FULL_SYNC}_$userId", nowMillis())
            .remove("${PREF_FULL_SYNC_RUN}_$userId")
            .apply()
    }
}
