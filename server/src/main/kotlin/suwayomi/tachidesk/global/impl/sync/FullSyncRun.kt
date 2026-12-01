package suwayomi.tachidesk.global.impl.sync

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import kotlin.time.Duration.Companion.hours

internal const val MAX_PARTS = 1024
private const val API_KEY_DIGEST_LENGTH = 16
internal val MAX_RUN_AGE_SECONDS = 24.hours.inWholeSeconds

@Serializable
internal data class FullSyncRun(
    val host: String,
    val apiKeyDigest: String,
    val cursor: Long,
    val count: Int,
    val startedAt: Long,
    val nextPart: Int = 0,
    val smallestCursor: Long? = null,
    val fullRequested: Boolean = false,
) {
    val isFinished: Boolean get() = nextPart >= count

    fun canResume(
        host: String,
        apiKeyDigest: String,
        cursor: Long,
        nowSeconds: Long,
    ): Boolean =
        this.host == host &&
            this.apiKeyDigest == apiKeyDigest &&
            this.cursor == cursor &&
            nowSeconds - startedAt in 0..MAX_RUN_AGE_SECONDS &&
            count in 1..MAX_PARTS &&
            nextPart in 0..count &&
            (nextPart == 0 || smallestCursor != null)

    fun after(
        answerCursor: Long,
        answerFullRequested: Boolean,
    ): FullSyncRun =
        copy(
            nextPart = nextPart + 1,
            smallestCursor = minOf(smallestCursor ?: answerCursor, answerCursor),
            fullRequested = fullRequested || answerFullRequested,
        )
}

internal fun apiKeyDigest(apiKey: String): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(apiKey.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
        .take(API_KEY_DIGEST_LENGTH)
