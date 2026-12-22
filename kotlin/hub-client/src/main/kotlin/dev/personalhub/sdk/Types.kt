package dev.personalhub.sdk

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

// The Hub's JSON, as in spec/APPS.md. Unknown fields may appear at any time: they are ignored.

/** How the SDK reads and writes the Hub's JSON. */
val HubSdkJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/** The app as the Hub sees it (`GET /me`, and `app` when pairing). */
@Serializable
data class AppSummary(
    val id: String,
    val name: String,
    val createdAt: Long = 0,
    val quotaBytes: Long = 0,
    val maxFileBytes: Long = 0,
    val maxVersions: Int = 0,
    val usedBytes: Long = 0,
    val fileCount: Int = 0,
    val recordCount: Int = 0,
    val clients: List<AppClientInfo> = emptyList(),
    val libraryQuotaBytes: Long = 0,
    val libraryUsedBytes: Long = 0,
    val libraryCount: Int = 0,
    /** The app protocol the Hub speaks (Hub 2.21+; 0 for older Hubs). Above [HubSdk.PROTOCOL]: update the SDK. */
    val protocol: Int = 0,
)

@Serializable
data class AppClientInfo(
    val id: String,
    val name: String,
    val createdAt: Long = 0,
    val lastSeenAt: Long = 0,
    val listening: Boolean = false,
    /** This device. */
    val current: Boolean = false,
)

/** A file (§4). */
@Serializable
data class FileInfo(
    val name: String,
    val rev: Long,
    val size: Long = 0,
    val sha256: String = "",
    val updatedAt: Long = 0,
    val updatedBy: String = "",
    val versions: Int = 0,
)

@Serializable
data class FileVersion(val rev: Long, val size: Long = 0, val sha256: String = "", val updatedAt: Long = 0, val updatedBy: String = "")

/** A downloaded file: its bytes, or [notModified] when the rev given with `ifNoneMatch` is current. */
data class FileDownload(val rev: Long, val notModified: Boolean, val bytes: ByteArray?, val contentType: String?)

/** A record as the Hub sends it (§5): `rev` only goes up; `data` is null when deleted. */
@Serializable
data class AppRecord(
    val collection: String,
    val id: String,
    val rev: Long,
    val data: JsonObject? = null,
    val deleted: Boolean = false,
    val updatedAt: Long = 0,
)

@Serializable
data class RecordsPage(val cursor: Long, val full: Boolean = false, val more: Boolean = false, val records: List<AppRecord> = emptyList())

/** A change to send (§5.2). [baseRev]: the rev it was based on (0 = new); null skips the check. */
@Serializable
data class RecordChange(
    val collection: String,
    val id: String,
    val baseRev: Long? = null,
    val data: JsonObject? = null,
    val deleted: Boolean? = null,
)

@Serializable
data class RecordRef(val collection: String, val id: String, val rev: Long)

@Serializable
data class RecordsResult(val applied: List<RecordRef> = emptyList(), val conflicts: List<AppRecord> = emptyList())

/** A library file (§12). */
@Serializable
data class LibraryItem(
    val path: String,
    val size: Long = 0,
    val sha256: String = "",
    val contentType: String = "",
    val rev: Long = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val updatedBy: String = "",
)

/** A file inside an EPUB, CBZ or ZIP of the library. */
@Serializable
data class LibraryEntry(val name: String, val size: Long = 0, val compressedSize: Long = 0, val contentType: String = "")

/** Part (or all) of a library file. */
data class LibraryRead(
    /** 200 (whole), 206 (a range) or 304 (`ifNoneMatch` is current). */
    val status: Int,
    val rev: Long,
    val contentType: String?,
    /** Total size of the file, when the Hub says. */
    val total: Long?,
    /** First and last byte of this part, for a 206. */
    val range: LongRange?,
    /** null on 304 or HEAD. */
    val bytes: ByteArray?,
)

/** One file inside an EPUB, CBZ or ZIP. */
data class LibraryEntryContent(val bytes: ByteArray, val contentType: String?)

/** A signed link to read one library file without the token, until [expiresAt] (§12.7). */
@Serializable
data class LibraryTicket(
    /** Absolute: the Hub's address plus the signed path. */
    val url: String,
    val expiresAt: Long,
)

/** A route a relay may call: GET or POST, with `{name}` for a whole variable segment (§11). */
@Serializable
data class RelayRoute(val method: String, val path: String)

/** What the app asks for (§11.1). Send it on every start: if nothing changed, nothing happens. */
@Serializable
data class RelayRequest(
    val id: String,
    val baseUrl: String,
    val routes: List<RelayRoute>,
    val reason: String? = null,
    val minIntervalMs: Long? = null,
    val cacheSeconds: Int? = null,
)

@Serializable
data class AppRelay(
    val appId: String,
    val id: String,
    val baseUrl: String,
    val routes: List<RelayRoute> = emptyList(),
    val reason: String? = null,
    val minIntervalMs: Long = 0,
    val cacheSeconds: Int = 0,
    /** `pending`, `approved` or `denied`. */
    val status: String,
    val requestedAt: Long = 0,
    val decidedAt: Long? = null,
    val lastUsedAt: Long? = null,
    val calls: Long = 0,
)

/** The answer of a service through a relay (§11.2). */
data class RelayResponse(
    /** The service's status. */
    val status: Int,
    /** `hit`: from the Hub's cache; `miss`: it went out. */
    val cache: String?,
    val contentType: String?,
    val bytes: ByteArray,
)

/** An event of the live channel (§6). */
@Serializable
data class HubEvent(
    val id: Long = 0,
    val type: String,
    val atMs: Long = 0,
    /** `file:<name>`, `records`, `library:<path>`. */
    val key: String? = null,
    /** New rev, `deleted`, or the records cursor. */
    val body: String? = null,
)
