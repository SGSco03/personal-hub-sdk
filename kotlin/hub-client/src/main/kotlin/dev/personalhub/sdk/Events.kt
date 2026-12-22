package dev.personalhub.sdk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import java.io.InputStreamReader

/** Splits a Server-Sent Events stream into events (only `data:` lines matter: they carry the JSON). */
class SseParser {
    private val buffer = StringBuilder()

    /** The events completed by [chunk]; what's left waits for the next one. */
    fun feed(chunk: String): List<HubEvent> {
        buffer.append(chunk.replace("\r\n", "\n").replace('\r', '\n'))
        val out = ArrayList<HubEvent>()
        while (true) {
            val i = buffer.indexOf("\n\n")
            if (i < 0) break
            val block = buffer.substring(0, i)
            buffer.delete(0, i + 2)
            val data = block.split('\n').filter { it.startsWith("data:") }
                .joinToString("\n") { it.substring(5).removePrefix(" ") }
            if (data.isEmpty()) continue // a ping (comment) or an empty block
            runCatching { HubSdkJson.decodeFromString(HubEvent.serializer(), data) }.getOrNull()?.let { out.add(it) }
        }
        return out
    }
}

/**
 * The live channel (spec/APPS.md §6) with reconnection: 1 s, 2 s, 4 s… up to 60 s between tries
 * ([maxBackoffMs]: an app that reads offline for hours may prefer 300 s), and
 * a connection that stays silent for three heartbeats is dropped and opened again.
 */
object HubEvents {
    suspend fun listen(
        s: Session,
        onEvent: (HubEvent) -> Unit,
        heartbeatSec: Int = 300,
        onOpen: (() -> Unit)? = null,
        onError: ((Throwable, Long) -> Unit)? = null,
        sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
        silenceMs: Long? = null,
        maxBackoffMs: Long = 60_000,
    ) {
        val maxBackoff = maxBackoffMs.coerceAtLeast(1000)
        val heartbeat = heartbeatSec.coerceIn(15, 900)
        val silence = silenceMs ?: (heartbeat * 3 * 1000L)
        var backoff = 1000L
        while (currentCoroutineContext().isActive) {
            try {
                s.stream("/events" + query("heartbeat" to heartbeat), mapOf("Accept" to "text/event-stream"), silence).use { stream ->
                    if (stream.status !in 200..299) {
                        val body = runCatching { stream.body.readBytes() }.getOrDefault(ByteArray(0))
                        throw failure(HubHttpResponse(stream.status, stream.headers, body))
                    }
                    backoff = 1000
                    onOpen?.invoke()
                    coroutineScope {
                        // Read on an IO thread; events reach onEvent in the caller's context, in order.
                        val events = Channel<HubEvent>(Channel.UNLIMITED)
                        launch(Dispatchers.IO) {
                            try {
                                val reader = InputStreamReader(stream.body, Charsets.UTF_8)
                                val parser = SseParser()
                                val buf = CharArray(4096)
                                while (true) {
                                    val n = reader.read(buf)
                                    if (n < 0) break
                                    for (e in parser.feed(String(buf, 0, n))) if (e.type != "hello") events.send(e)
                                }
                                events.close()
                            } catch (e: Throwable) {
                                events.close(e)
                            }
                        }
                        // Cancelling the listener closes the stream, which unblocks the read.
                        val closer = launch { try { awaitCancellation() } finally { stream.close() } }
                        try {
                            for (e in events) onEvent(e)
                        } finally {
                            closer.cancel()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HubError) {
                if (e.kind == HubErrorKind.REVOKED) throw e
                if (!currentCoroutineContext().isActive) break
                onError?.invoke(e, backoff)
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) break
                onError?.invoke(HubError(HubErrorKind.UNREACHABLE, 0, null, "The live channel was cut", cause = e), backoff)
            }
            if (!currentCoroutineContext().isActive) break
            sleep(backoff)
            backoff = minOf(maxBackoff, backoff * 2)
        }
    }
}
