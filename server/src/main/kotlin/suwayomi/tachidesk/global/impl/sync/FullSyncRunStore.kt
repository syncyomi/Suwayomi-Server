package suwayomi.tachidesk.global.impl.sync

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
    private val preferences: FullSyncPreferences,
    private val json: Json = Json,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) : FullSyncRunStore {
    private val logger = KotlinLogging.logger {}

    override val cursor: Long get() = preferences.cursor

    override fun load(): FullSyncRun? {
        val stored = preferences.storedRun ?: return null
        return try {
            json.decodeFromString(FullSyncRun.serializer(), stored)
        } catch (e: SerializationException) {
            logger.warn { "Dropping an unreadable full sync run: ${e.message}" }
            null
        }
    }

    override fun save(run: FullSyncRun) {
        preferences.storedRun = json.encodeToString(FullSyncRun.serializer(), run)
    }

    override fun complete(
        cursor: Long,
        fullRequested: Boolean,
    ) = preferences.completeRun(cursor, fullRequested, nowMillis())
}
