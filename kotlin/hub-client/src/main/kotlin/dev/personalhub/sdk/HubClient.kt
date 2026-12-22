package dev.personalhub.sdk

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement

/** `"3"` → 3 (from X-Hub-Rev or an ETag). */
private fun revOf(res: HubHttpResponse): Long {
    val h = res.header("x-hub-rev") ?: res.header("etag") ?: ""
    return h.removePrefix("W/").replace("\"", "").trim().toLongOrNull() ?: 0
}

/** `If-Match` / `If-None-Match` values: a rev, or `*`. */
private fun tag(rev: Long) = "\"$rev\""

private const val JSON_UTF8 = "application/json; charset=utf-8"
private const val OCTETS = "application/octet-stream"

/** A body to upload: bytes go as `application/octet-stream`; text as JSON unless [contentType] says otherwise. */
sealed class Upload {
    class Bytes(val bytes: ByteArray) : Upload()
    class Text(val text: String, val contentType: String = JSON_UTF8) : Upload()

    internal val body: ByteArray get() = when (this) { is Bytes -> bytes; is Text -> text.toByteArray(Charsets.UTF_8) }
    internal val type: String get() = when (this) { is Bytes -> OCTETS; is Text -> contentType }
}

/**
 * Preconditions for writing. [ifMatch]: only write if the current rev is this one (recommended for
 * updates); [ifMatchAny]: only if it exists; [ifNoneMatch]: only if it doesn't exist yet.
 */
data class Precondition(val ifMatch: Long? = null, val ifMatchAny: Boolean = false, val ifNoneMatch: Boolean = false) {
    internal fun headers(): Map<String, String> = buildMap {
        if (ifMatch != null) put("If-Match", tag(ifMatch)) else if (ifMatchAny) put("If-Match", "*")
        if (ifNoneMatch) put("If-None-Match", "*")
    }

    companion object {
        val NONE = Precondition()
        fun rev(rev: Long) = Precondition(ifMatch = rev)
        val ABSENT = Precondition(ifNoneMatch = true)
        val EXISTS = Precondition(ifMatchAny = true)
    }
}

/** Files with versions (spec/APPS.md §4). */
class Files internal constructor(private val s: Session) {
    private fun at(name: String) = "/files/${encodeComponent(name)}"

    suspend fun list(): List<FileInfo> = s.json("/files", ListSerializer(FileInfo.serializer()))

    /** The file, or null if it doesn't exist. With [ifNoneMatch] = the rev you have, `notModified` if it's still current. */
    suspend fun get(name: String, ifNoneMatch: Long? = null): FileDownload? {
        val headers = if (ifNoneMatch != null) mapOf("If-None-Match" to tag(ifNoneMatch)) else emptyMap()
        val res = s.send("GET", at(name), headers, ok = setOf(304, 404))
        return when (res.status) {
            404 -> null
            304 -> FileDownload(ifNoneMatch ?: revOf(res), true, null, null)
            else -> FileDownload(revOf(res), false, res.body, res.header("content-type"))
        }
    }

    /** Uploads the whole file. A precondition that fails throws `conflict` with `current` (the file on the Hub, or null). */
    suspend fun put(name: String, body: Upload, precondition: Precondition = Precondition.NONE): FileInfo =
        decode(s.send("PUT", at(name), precondition.headers(), body.body, body.type), FileInfo.serializer())

    suspend fun put(name: String, bytes: ByteArray, precondition: Precondition = Precondition.NONE) = put(name, Upload.Bytes(bytes), precondition)

    /** Text, as JSON (`application/json; charset=utf-8`) unless [contentType] says otherwise. */
    suspend fun put(name: String, text: String, precondition: Precondition = Precondition.NONE, contentType: String = JSON_UTF8) =
        put(name, Upload.Text(text, contentType), precondition)

    /** Deletes the file and all its versions. A missing file is not an error. */
    suspend fun delete(name: String, ifMatch: Long? = null) {
        val headers = if (ifMatch != null) mapOf("If-Match" to tag(ifMatch)) else emptyMap()
        s.send("DELETE", at(name), headers, ok = setOf(404))
    }

    suspend fun versions(name: String): List<FileVersion> = s.json("${at(name)}/versions", ListSerializer(FileVersion.serializer()))

    suspend fun version(name: String, rev: Long): ByteArray = s.send("GET", "${at(name)}/versions/$rev").body
}

@Serializable
private class PushBody(val changes: List<RecordChange>, val force: Boolean)

/** Records (spec/APPS.md §5). For a full sync engine, see [RecordSync]. */
class Records internal constructor(private val s: Session) {
    /** Changes after [since] (0: everything), up to [limit] per page. */
    suspend fun pull(since: Long, limit: Int = 1000): RecordsPage = s.json("/records" + query("since" to since, "limit" to limit), RecordsPage.serializer())

    /** Sends changes; stale `baseRev`s come back as conflicts (unless [force]). */
    suspend fun push(changes: List<RecordChange>, force: Boolean = false): RecordsResult =
        s.postJson("/records", PushBody.serializer(), PushBody(changes, force), RecordsResult.serializer())
}

/** A byte range of a library file. */
sealed class ByteRange {
    /** From [start] to [endInclusive] (null: until the end). */
    data class Span(val start: Long, val endInclusive: Long? = null) : ByteRange()

    /** The last [length] bytes. */
    data class Suffix(val length: Long) : ByteRange()

    internal fun header(): String = when (this) {
        is Span -> "bytes=$start-${endInclusive ?: ""}"
        is Suffix -> "bytes=-$length"
    }
}

private val CONTENT_RANGE = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$")

@Serializable
private class MoveBody(val from: String, val to: String, val overwrite: Boolean)

@Serializable
private class TicketBody(val path: String, val ttlMinutes: Int? = null)

/** The library: large files read in parts (spec/APPS.md §12). */
class Library internal constructor(private val s: Session) {
    private fun at(path: String) = "/library/${encodePath(path)}"

    suspend fun list(prefix: String? = null): List<LibraryItem> = s.json("/library" + query("prefix" to prefix), ListSerializer(LibraryItem.serializer()))

    /**
     * The address of a file, for readers that fetch by themselves: send `Authorization: Bearer <token>`
     * and use [HubTls.client] (it trusts only the Hub's CA).
     */
    fun url(path: String): String = s.url(at(path))

    /** Reads all, a part ([range]), or nothing new ([ifNoneMatch] = the rev you have → 304). [head] skips the body. */
    suspend fun read(path: String, range: ByteRange? = null, ifNoneMatch: Long? = null, head: Boolean = false): LibraryRead {
        val headers = buildMap {
            if (range != null) put("Range", range.header())
            if (ifNoneMatch != null) put("If-None-Match", tag(ifNoneMatch))
        }
        val res = s.send(if (head) "HEAD" else "GET", at(path), headers, ok = setOf(304))
        val cr = res.header("content-range")?.let { CONTENT_RANGE.matchEntire(it.trim()) }
        val length = res.header("content-length")?.trim()?.toLongOrNull()
        return LibraryRead(
            status = res.status,
            rev = revOf(res),
            contentType = res.header("content-type"),
            total = if (cr != null) cr.groupValues[3].toLongOrNull() else if (res.status == 200) length else null,
            range = cr?.let { it.groupValues[1].toLong()..it.groupValues[2].toLong() },
            bytes = if (res.status == 304 || head) null else res.body,
        )
    }

    /** Uploads or replaces (no versions). [contentType] is guessed by the Hub from the extension if not given. */
    suspend fun put(path: String, bytes: ByteArray, contentType: String? = null, precondition: Precondition = Precondition.NONE): LibraryItem {
        val headers = precondition.headers() + (if (contentType != null) mapOf("X-Hub-Content-Type" to contentType) else emptyMap())
        return decode(s.send("PUT", at(path), headers, bytes, OCTETS), LibraryItem.serializer())
    }

    /** Deletes a file, or a folder with [recursive]. A missing path is not an error. */
    suspend fun delete(path: String, recursive: Boolean = false, ifMatch: Long? = null) {
        val headers = if (ifMatch != null) mapOf("If-Match" to tag(ifMatch)) else emptyMap()
        s.send("DELETE", at(path) + query("recursive" to if (recursive) 1 else null), headers, ok = setOf(404))
    }

    /** Moves or renames a file or a folder; `exists` if something is in the way and not [overwrite]. */
    suspend fun move(from: String, to: String, overwrite: Boolean = false): List<LibraryItem> =
        s.postJson("/library-move", MoveBody.serializer(), MoveBody(from, to, overwrite), ListSerializer(LibraryItem.serializer()))

    /** The files inside an EPUB, CBZ or ZIP. */
    suspend fun entries(path: String): List<LibraryEntry> = s.json("/library-zip/${encodePath(path)}", ListSerializer(LibraryEntry.serializer()))

    /** One file inside an EPUB, CBZ or ZIP. */
    suspend fun entry(path: String, entry: String): LibraryEntryContent {
        val res = s.send("GET", "/library-zip/${encodePath(path)}" + query("entry" to entry))
        return LibraryEntryContent(res.body, res.header("content-type"))
    }

    /** A signed link to read one file without the token (1 minute to 24 hours; 6 hours by default). */
    suspend fun ticket(path: String, ttlMinutes: Int? = null): LibraryTicket {
        val t = s.postJson("/library-ticket", TicketBody.serializer(), TicketBody(path, ttlMinutes), LibraryTicket.serializer())
        return LibraryTicket("${s.connection.baseUrl}${t.url}", t.expiresAt)
    }
}

/** Relays: the Hub queries an internet service for the app, once the user approves it (spec/APPS.md §11). */
class Relays internal constructor(private val s: Session) {
    /** Asks for a relay (send it on every start: if nothing changed, it stays as it was). */
    suspend fun request(r: RelayRequest): AppRelay = s.postJson("/relays", RelayRequest.serializer(), r, AppRelay.serializer())

    suspend fun list(): List<AppRelay> = s.json("/relays", ListSerializer(AppRelay.serializer()))

    /**
     * [method] (`GET` or `POST`) [path] (from `/`) on the service of relay [id]. The service's own
     * errors (4xx, 5xx) come back as a response; the Hub's (not approved, paused, unreachable…) are thrown.
     */
    suspend fun call(id: String, method: String, path: String, query: Map<String, String> = emptyMap(), body: JsonElement? = null): RelayResponse {
        val p = "/relay/${encodeComponent(id)}/${path.trimStart('/')}" + dev.personalhub.sdk.query(*query.toList().toTypedArray())
        val res = if (method == "POST") {
            s.raw("POST", p, body = body?.toString()?.toByteArray() ?: ByteArray(0), contentType = "application/json")
        } else {
            s.raw(method, p)
        }
        val upstream = res.header("x-upstream-status")
        // Without X-Upstream-Status, the answer is the Hub's (an error about the relay itself).
        if (upstream == null && !res.isSuccessful) throw failure(res)
        // The Hub never passes on a service's 403, 429 or 503: it pauses the relay and answers 503 with Retry-After.
        if (res.status == 503 && res.header("retry-after") != null) throw failure(res)
        val cache = res.header("x-relay-cache")
        return RelayResponse(
            status = upstream?.trim()?.toIntOrNull() ?: res.status,
            cache = cache?.takeIf { it == "hit" || it == "miss" },
            contentType = res.header("content-type"),
            bytes = res.body,
        )
    }
}

/** What [Activity.publish] did. Store [sent] and pass it next time. */
@Serializable
data class PublishResult(val uploaded: Boolean, val sent: String)

/** The app's weekly summary in the Hub's Actividad section (spec/APPS.md §13). */
class Activity internal constructor(private val files: Files) {
    /**
     * Uploads `activity.json` only if [text] differs from [lastSent] (what the last call returned).
     * Upload failures are thrown: the app decides whether to ignore them (the next change will try again).
     */
    suspend fun publish(text: String, lastSent: String? = null): PublishResult {
        if (text == lastSent) return PublishResult(false, text)
        files.put(FILE, text, contentType = JSON_UTF8)
        return PublishResult(true, text)
    }

    companion object {
        /** The file the Hub shows in Actividad. */
        const val FILE = "activity.json"
    }
}

/** The app API of one connection (spec/APPS.md §3–§13). */
class HubClient(
    val connection: HubConnection,
    transport: HubTransport = OkHttpTransport.forCa(connection.caPem),
    /** Called when the Hub answers 401: the app should mark the connection as lost and stop syncing. */
    onRevoked: ((HubConnection) -> Unit)? = null,
) {
    val session = Session(connection, transport, onRevoked)
    val files = Files(session)
    val records = Records(session)
    val library = Library(session)
    val relays = Relays(session)
    val activity = Activity(files)

    /** The app's space: limits, usage and devices. Also a cheap "is the connection still good?". */
    suspend fun me(): AppSummary = session.json("", AppSummary.serializer())

    /**
     * Listens to the live channel (spec/APPS.md §6) until the coroutine is cancelled: reconnects with
     * backoff, and calls [onOpen] after each (re)connection, when the app should pull once (events are
     * not replayed). Throws `revoked` (and stops) if the Hub stops accepting the token.
     */
    suspend fun events(
        onEvent: (HubEvent) -> Unit,
        heartbeatSec: Int = 300,
        onOpen: (() -> Unit)? = null,
        onError: ((Throwable, Long) -> Unit)? = null,
        sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
        silenceMs: Long? = null,
        /** The longest wait between tries (1 s, 2 s, 4 s… up to this). */
        maxBackoffMs: Long = 60_000,
    ) = HubEvents.listen(session, onEvent, heartbeatSec, onOpen, onError, sleep, silenceMs, maxBackoffMs)
}

