package ai.opencode.server.live

import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.BoardUpload
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

// The board's, wiki's and registered projects' shared request shapes (`/api/experimental/…`).

/** A request whose answer is `{"data": …}`, as every route here gives. */
internal suspend inline fun <reified T> data(
    method: String,
    path: String,
    query: List<Pair<String, String>> = emptyList(),
    body: ByteArray? = null,
    timeout: Duration = 15.seconds,
    server: OpenCodeServer,
): T = request<DataPayload<T>>(path, query, method, body, timeout, server = server).data

/** A read only servers with the feature answer: without it, `isUnsupported`. */
internal suspend inline fun <reified T> featureList(path: String, server: OpenCodeServer): T = try {
    data("GET", path, server = server)
} catch (error: OpenCodeClientError) {
    throw if (error.statusCode in setOf(404, 405, 501)) error.copy(isUnsupported = true) else error
}

/** A request whose answer isn't read. */
internal suspend fun act(method: String, path: String, body: ByteArray? = null, timeout: Duration = 30.seconds, server: OpenCodeServer) {
    perform(path, method = method, body = body, timeout = timeout, server = server)
}

internal fun jsonBody(value: JsonObject): ByteArray = value.toString().toByteArray()

@Serializable private data class BlobPayload(val id: String)

/** Stores [data] on the server, sent as it is under its own type. */
internal suspend fun uploadBlob(path: String, data: ByteArray, name: String, mime: String, server: OpenCodeServer): BoardUpload {
    val response = perform(
        path, listOf("name" to name), "POST", data,
        contentType = mime.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType(), timeout = 120.seconds, server = server,
    )
    return BoardUpload(decodedAs<DataPayload<BlobPayload>>(response.data).data.id, name, mime)
}
