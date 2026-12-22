package dev.personalhub.sdk

import java.io.IOException
import java.io.InputStream

/** A request to the Hub, before it goes out. Header names are as given; [body] null = none. */
class HubHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    /** Content-Type of [body]. */
    val contentType: String? = null,
)

/** The Hub's answer. Header names in lower case. [body] is the whole body (empty if none). */
class HubHttpResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
    fun header(name: String): String? = headers[name.lowercase()]
    val isSuccessful: Boolean get() = status in 200..299
}

/** A streamed answer (the live channel). Close it to stop. */
class HubHttpStream(val status: Int, val headers: Map<String, String>, val body: InputStream) : AutoCloseable {
    override fun close() {
        runCatching { body.close() }
    }
}

/**
 * How requests reach the Hub. [OkHttpTransport] is the real one (trusting only the pinned CA);
 * tests use scripted ones. Network failures throw [IOException]: the SDK turns them into
 * `unreachable`.
 */
interface HubTransport {
    @Throws(IOException::class)
    suspend fun send(request: HubHttpRequest): HubHttpResponse

    /**
     * For the live channel: the body as it arrives. A read that waits more than [silenceMs] fails with
     * an IOException (the connection is dropped and opened again). By default, the whole answer at
     * once (enough for scripted transports).
     */
    @Throws(IOException::class)
    suspend fun stream(request: HubHttpRequest, silenceMs: Long): HubHttpStream {
        val r = send(request)
        return HubHttpStream(r.status, r.headers, r.body.inputStream())
    }
}
