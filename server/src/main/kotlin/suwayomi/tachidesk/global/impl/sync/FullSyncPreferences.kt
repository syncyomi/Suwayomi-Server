package suwayomi.tachidesk.global.impl.sync

import android.content.SharedPreferences

internal class FullSyncPreferences(
    private val preferences: SharedPreferences,
    private val userId: Int,
) {
    val cursor: Long get() = preferences.getLong(key(CURSOR), 0L)

    var fullRequested: Boolean
        get() = preferences.getBoolean(key(FULL_REQUESTED), false)
        set(value) = preferences.edit().putBoolean(key(FULL_REQUESTED), value).apply()

    val lastFullSyncMillis: Long get() = preferences.getLong(key(LAST_FULL_SYNC), 0L)

    val storedRun: String? get() = preferences.getString(key(RUN), null)

    fun saveRun(serialized: String) {
        preferences.edit().putString(key(RUN), serialized).apply()
    }

    fun recordMergeAnswer(
        cursor: Long,
        fullSyncAtMillis: Long?,
    ) {
        preferences
            .edit()
            .putLong(key(CURSOR), cursor)
            .putBoolean(key(FULL_REQUESTED), true)
            .apply { fullSyncAtMillis?.let { putLong(key(LAST_FULL_SYNC), it) } }
            .apply()
    }

    fun completeRun(
        cursor: Long,
        fullRequested: Boolean,
        completedAtMillis: Long,
    ) {
        preferences
            .edit()
            .putLong(key(CURSOR), cursor)
            .putBoolean(key(FULL_REQUESTED), fullRequested)
            .putLong(key(LAST_FULL_SYNC), completedAtMillis)
            .remove(key(RUN))
            .apply()
    }

    private fun key(name: String) = "${name}_$userId"

    private companion object {
        const val CURSOR = "sync_cursor"
        const val FULL_REQUESTED = "full_sync_requested"
        const val LAST_FULL_SYNC = "last_full_sync"
        const val RUN = "full_sync_run"
    }
}
