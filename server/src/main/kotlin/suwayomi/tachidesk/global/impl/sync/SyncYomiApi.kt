package suwayomi.tachidesk.global.impl.sync

import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.PUT
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import suwayomi.tachidesk.manga.impl.backup.proto.models.Backup
import kotlin.time.Duration.Companion.seconds

internal const val PAYLOAD_TOO_LARGE_MESSAGE =
    "The upload is larger than the server's limit. Raise syncMaxBodySizeMB on the server."
internal const val ANSWER_TOO_LARGE_MESSAGE =
    "The answer of the sync server is too large to read."
internal const val REDIRECT_MESSAGE =
    "The sync server address redirects elsewhere. Enter the final address of the server in the sync settings."
internal const val INVALID_HEADER_MESSAGE =
    "The sync API key has a character that cannot be sent. Enter the API key again."

private const val PARTS_FEATURE = "parts"
private const val HTTP_OK = 200
private const val HTTP_NOT_FOUND = 404
private const val HTTP_PAYLOAD_TOO_LARGE = 413
private val CAPABILITIES_CALL_TIMEOUT = 60.seconds
private val EVENT_CALL_TIMEOUT = 10.seconds
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

internal open class SyncYomiException(
    message: String?,
    val code: Int? = null,
) : Exception(message)

internal class PayloadTooLargeException : SyncYomiException(PAYLOAD_TOO_LARGE_MESSAGE, HTTP_PAYLOAD_TOO_LARGE)

internal data class PartSpec(
    val index: Int,
    val count: Int,
) {
    val header: String get() = "$index/$count"

    companion object {
        fun parse(value: String?): PartSpec? {
            val (index, count) = value?.split('/')?.takeIf { it.size == 2 } ?: return null
            return PartSpec(index.toIntOrNull() ?: return null, count.toIntOrNull() ?: return null)
        }
    }
}

internal class MergeRequest(
    val backup: Backup,
    val cursor: Long,
    val full: Boolean,
    val part: PartSpec? = null,
    val deletedCategories: Set<String> = emptySet(),
)

internal class MergeAnswer(
    val backup: Backup,
    val cursor: Long,
    val changed: Boolean,
    val fullRequested: Boolean,
    val part: PartSpec?,
)

internal fun interface MergeTransport {
    suspend fun merge(request: MergeRequest): MergeAnswer
}

internal data class Capabilities(
    val supportsV2: Boolean,
    val features: Set<String> = emptySet(),
    val fullSyncParts: Int = 1,
) {
    val suggestedParts: Int? get() = if (supportsV2 && PARTS_FEATURE in features) fullSyncParts else null
}

@Serializable
private data class CapabilitiesBody(
    val features: List<String> = emptyList(),
    val fullSync: FullSyncBody? = null,
)

@Serializable
private data class FullSyncBody(
    val parts: Int = 1,
)

@Serializable
private data class DeletedChapters(
    val deletedChapters: List<String>,
)

internal class SyncYomiApi(
    private val http: RetryingHttp,
    val host: String,
    apiKey: String,
    private val deviceId: String,
    private val deviceName: String,
    private val protoBuf: ProtoBuf,
    private val json: Json,
) : MergeTransport {
    private val logger = KotlinLogging.logger {}

    private val apiKey = apiKey.trim()

    val keyDigest: String = apiKeyDigest(this.apiKey)

    suspend fun capabilities(): Capabilities {
        val answer =
            http.send(
                GET(url = "$host/api/sync/v2/capabilities", headers = baseHeaders().build()),
                CAPABILITIES_CALL_TIMEOUT,
                BODY_LIMIT_BYTES,
            )
        return when {
            answer.code == HTTP_OK -> parseCapabilities(answer.text())
            answer.code == HTTP_NOT_FOUND -> Capabilities(supportsV2 = false)
            answer.isRedirect -> throw SyncYomiException(REDIRECT_MESSAGE, answer.code)
            else -> throw SyncYomiException("Failed to probe server capabilities: ${answer.code}", answer.code)
        }
    }

    suspend fun postDeletedChapters(keys: Collection<String>): Boolean {
        val body = json.encodeToString(DeletedChapters.serializer(), DeletedChapters(keys.toList()))
        val answer =
            http.send(
                POST(
                    url = "$host/api/sync/v2/deletions",
                    headers = baseHeaders().build(),
                    body = body.toRequestBody(JSON_MEDIA_TYPE),
                ),
                bodyLimit = BODY_LIMIT_BYTES,
            )
        return answer.isSuccessful
    }

    suspend fun pullContent(ifNoneMatch: String): HttpAnswer {
        val headers = baseHeaders()
        if (ifNoneMatch.isNotEmpty()) headers.add("If-None-Match", ifNoneMatch)
        return notRedirected(http.sendOnce(GET(url = "$host/api/sync/content", headers = headers.build())))
    }

    suspend fun pushContent(
        body: BackupRequestBody,
        ifMatch: String,
    ): HttpAnswer {
        val headers = baseHeaders().add("Content-Encoding", "gzip")
        if (ifMatch.isNotEmpty()) headers.add("If-Match", ifMatch)
        return notRedirected(http.sendOnce(PUT(url = "$host/api/sync/content", headers = headers.build(), body = body)))
    }

    suspend fun postEvent(jsonBody: String) {
        http.sendOnce(
            POST(
                url = "$host/api/sync/event",
                headers = baseHeaders().build(),
                body = jsonBody.toRequestBody(JSON_MEDIA_TYPE),
            ),
            EVENT_CALL_TIMEOUT,
            BODY_LIMIT_BYTES,
        )
    }

    override suspend fun merge(request: MergeRequest): MergeAnswer {
        val headers =
            baseHeaders()
                .add("X-Sync-Cursor", request.cursor.toString())
                .add("X-Sync-Full", request.full.toString())
                .add("Content-Encoding", "gzip")
        request.part?.let { headers.add("X-Sync-Part", it.header) }
        if (request.deletedCategories.isNotEmpty()) {
            headers.add("X-Sync-Deleted-Categories", request.deletedCategories.joinToString(","))
        }

        val answer =
            http.send(
                POST(
                    url = "$host/api/sync/v2/merge",
                    headers = headers.build(),
                    body = BackupRequestBody(request.backup, protoBuf, gzip = true),
                ),
            )
        if (!answer.isSuccessful) throw rejection(answer)

        return MergeAnswer(
            backup = decodeAnswer(answer.body),
            cursor = answer.headers["X-Sync-Cursor"]?.toLongOrNull() ?: throw SyncYomiException("Missing X-Sync-Cursor"),
            changed = answer.headers["X-Sync-Changed"]?.toBoolean() ?: true,
            fullRequested = answer.headers["X-Sync-Full-Requested"]?.toBoolean() ?: false,
            part = PartSpec.parse(answer.headers["X-Sync-Part"]),
        )
    }

    private fun decodeAnswer(bytes: ByteArray): Backup =
        try {
            protoBuf.decodeFromByteArray(Backup.serializer(), bytes)
        } catch (e: SerializationException) {
            logger.error(e) { "Bad content responded from server" }
            throw SyncYomiException("Bad content responded from server")
        }

    private fun rejection(answer: HttpAnswer): SyncYomiException {
        logger.error { "SyncError (${answer.code}): ${answer.text()}" }
        return when {
            answer.code == HTTP_PAYLOAD_TOO_LARGE -> PayloadTooLargeException()
            answer.isRedirect -> SyncYomiException(REDIRECT_MESSAGE, answer.code)
            else -> SyncYomiException("Failed to sync: ${answer.code} ${answer.preview()}", answer.code)
        }
    }

    private fun parseCapabilities(body: String): Capabilities {
        val parsed =
            try {
                json.decodeFromString(CapabilitiesBody.serializer(), body)
            } catch (e: SerializationException) {
                logger.warn { "Unreadable capabilities, assuming no features: ${e.message}" }
                return Capabilities(supportsV2 = true)
            }
        return Capabilities(
            supportsV2 = true,
            features = parsed.features.toSet(),
            fullSyncParts = parsed.fullSync?.parts ?: 1,
        )
    }

    private fun notRedirected(answer: HttpAnswer): HttpAnswer {
        if (answer.isRedirect) throw SyncYomiException(REDIRECT_MESSAGE, answer.code)
        return answer
    }

    private fun baseHeaders(): Headers.Builder =
        try {
            Headers
                .Builder()
                .add("X-API-Token", apiKey)
                .add("X-Device-ID", deviceId)
                .add("X-Device-Name", deviceName)
        } catch (_: IllegalArgumentException) {
            throw SyncYomiException(INVALID_HEADER_MESSAGE)
        }
}
