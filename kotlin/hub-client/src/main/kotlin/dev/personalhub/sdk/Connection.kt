package dev.personalhub.sdk

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.JsonElement
import java.io.IOException
import java.net.URI
import java.net.URLEncoder

/** What the app stores after pairing (serializable as is: `HubSdkJson.encodeToString(connection)`). */
@Serializable
data class HubConnection(
    /** `https://<tailscale-ip>:<port>`. */
    val baseUrl: String,
    /** This device's token for `/api/v1/apps/me/…`. Keep it private (Android: encrypted storage). */
    val token: String,
    /** SHA-256 of the Hub CA (lower-case hex). */
    val fingerprint: String,
    /** The Hub's CA, PEM: the only certificate the connection trusts. */
    val caPem: String,
    val appId: String,
    val deviceName: String,
    val connectedAt: Long,
)

/** Who the app is (fixed in its code: every device with the same [appId] shares one space). */
data class AppIdentity(val appId: String, val appName: String? = null)

const val API = "/api/v1"
const val ME = "$API/apps/me"

private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"

/** Like JavaScript's `encodeURIComponent`: every byte outside the unreserved set as `%XX`. */
fun encodeComponent(s: String): String {
    val out = StringBuilder()
    for (b in s.toByteArray(Charsets.UTF_8)) {
        val c = (b.toInt() and 0xff)
        if (c < 0x80 && UNRESERVED.indexOf(c.toChar()) >= 0) out.append(c.toChar())
        else out.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
    }
    return out.toString()
}

/** Percent-encodes each segment of a library path (§12.9). */
fun encodePath(p: String): String = p.split('/').joinToString("/") { encodeComponent(it) }

/** A query string from the values that are not null or false, in order (like `URLSearchParams`), or "". */
fun query(vararg params: Pair<String, Any?>): String {
    val parts = params.filter { (_, v) -> v != null && v != false }
        .map { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v.toString(), "UTF-8") }
    return if (parts.isEmpty()) "" else "?" + parts.joinToString("&")
}

/** One request to the Hub. Network failures become `unreachable`; nothing else is interpreted here. */
internal suspend fun reach(t: HubTransport, request: HubHttpRequest): HubHttpResponse =
    try {
        t.send(request)
    } catch (e: IOException) {
        throw unreachable(request.url, e)
    }

internal fun unreachable(url: String, e: Throwable?): HubError {
    val host = runCatching { URI(url).let { u -> u.host + if (u.port != -1) ":${u.port}" else "" } }.getOrDefault(url)
    return HubError(HubErrorKind.UNREACHABLE, 0, null, "Can't reach the Hub at $host", cause = e)
}

internal fun jsonOrNull(bytes: ByteArray): JsonElement? =
    runCatching { HubSdkJson.parseToJsonElement(bytes.toString(Charsets.UTF_8)) }.getOrNull()

/** Turns an error answer into a HubError (reading the Hub's JSON body if there is one). */
internal fun failure(res: HubHttpResponse): HubError = HubError.from(res.status, jsonOrNull(res.body), res.header("retry-after"))

internal fun <T> decode(res: HubHttpResponse, de: DeserializationStrategy<T>): T =
    try {
        HubSdkJson.decodeFromString(de, res.body.toString(Charsets.UTF_8))
    } catch (e: Exception) {
        throw HubError(HubErrorKind.SERVER, res.status, null, "The Hub sent an answer the SDK can't read", cause = e)
    }

/** The `/api/v1/apps/me` API of one connection: adds the token and handles 401. */
class Session(
    val connection: HubConnection,
    val transport: HubTransport,
    private val onRevoked: ((HubConnection) -> Unit)? = null,
) {
    fun url(path: String): String = "${connection.baseUrl}$ME$path"

    private fun request(method: String, path: String, headers: Map<String, String>, body: ByteArray?, contentType: String?) =
        HubHttpRequest(method, url(path), headers + ("Authorization" to "Bearer ${connection.token}"), body, contentType)

    private fun revoked(res: HubHttpResponse): HubError {
        onRevoked?.invoke(connection)
        return failure(res)
    }

    /** Sends to `/api/v1/apps/me<path>`. Throws on 401 (after calling `onRevoked`); returns any other answer. */
    suspend fun raw(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
    ): HubHttpResponse {
        val res = reach(transport, request(method, path, headers, body, contentType))
        if (res.status == 401) throw revoked(res)
        return res
    }

    /** Like [raw], but any status other than 2xx (and those in [ok]) is thrown as a HubError. */
    suspend fun send(
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        ok: Set<Int> = emptySet(),
    ): HubHttpResponse {
        val res = raw(method, path, headers, body, contentType)
        if (!res.isSuccessful && res.status !in ok) throw failure(res)
        return res
    }

    suspend fun <T> json(path: String, de: DeserializationStrategy<T>): T = decode(send("GET", path), de)

    suspend fun <B, T> postJson(path: String, se: SerializationStrategy<B>, body: B, de: DeserializationStrategy<T>): T =
        decode(send("POST", path, body = HubSdkJson.encodeToString(se, body).toByteArray(), contentType = "application/json"), de)

    /** The live channel: the body as it arrives. 401 throws (after `onRevoked`); network failures are `unreachable`. */
    internal suspend fun stream(path: String, headers: Map<String, String>, silenceMs: Long): HubHttpStream {
        val req = request("GET", path, headers, null, null)
        val s = try {
            transport.stream(req, silenceMs)
        } catch (e: IOException) {
            throw unreachable(req.url, e)
        }
        if (s.status == 401) {
            val body = s.use { runCatching { it.body.readBytes() }.getOrDefault(ByteArray(0)) }
            throw revoked(HubHttpResponse(s.status, s.headers, body))
        }
        return s
    }
}
