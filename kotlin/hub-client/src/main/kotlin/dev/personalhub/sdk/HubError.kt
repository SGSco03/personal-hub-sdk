package dev.personalhub.sdk

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What went wrong (spec/APPS.md §3); the app turns it into its own text. Same kinds as the TS client. */
enum class HubErrorKind(val id: String) {
    /** The app has no connection stored (never paired, or disconnected). */
    NOT_CONNECTED("notConnected"),
    /** The Hub can't be reached: Tailscale off, or the Hub stopped. */
    UNREACHABLE("unreachable"),
    /** The server's CA doesn't match the pairing link (or, later, the pinned CA). */
    NOT_YOUR_HUB("notYourHub"),
    /** 401: the token was revoked or expired, or the app was deleted in the Hub. Pair again. */
    REVOKED("revoked"),
    NO_CODE("noCode"),
    BAD_CODE("badCode"),
    BAD_REQUEST("badRequest"),
    NOT_FOUND("notFound"),
    /** 412: someone else changed it first. [HubError.current] has what the Hub has now. */
    CONFLICT("conflict"),
    /** 409 on a library move: something is already at the destination. */
    EXISTS("exists"),
    TOO_LARGE("tooLarge"),
    QUOTA("quota"),
    NO_SPACE("noSpace"),
    LIBRARY_DISABLED("libraryDisabled"),
    /** 503 from a relay: the service refused queries; wait [HubError.retryAfterSec]. */
    PAUSED("paused"),
    /** 502 from a relay: the Hub couldn't reach the service, or its answer was too large. */
    UPSTREAM("upstream"),
    RELAY_UNKNOWN("relayUnknown"),
    RELAY_PENDING("relayPending"),
    RELAY_DENIED("relayDenied"),
    ROUTE_NOT_ALLOWED("routeNotAllowed"),
    RELAY_BLOCKED("relayBlocked"),
    SERVER("server"),
    OTHER("other");

    companion object {
        fun of(id: String): HubErrorKind = entries.first { it.id == id }
    }
}

/** Every failure of the SDK. */
class HubError(
    val kind: HubErrorKind,
    /** HTTP status (0 if there was no answer). */
    val status: Int = 0,
    /** The Hub's machine code (`quota`, `conflict`…), if it sent one. */
    val code: String? = null,
    message: String = kind.id,
    /** On [HubErrorKind.CONFLICT]: what the Hub has now (file info, library item), or JsonNull if it doesn't exist. */
    val current: JsonElement? = null,
    /** On [HubErrorKind.PAUSED]: seconds to wait before asking again. */
    val retryAfterSec: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    companion object {
        private val BY_CODE = mapOf(
            "no_code" to HubErrorKind.NO_CODE,
            "bad_code" to HubErrorKind.BAD_CODE,
            "bad_request" to HubErrorKind.BAD_REQUEST,
            "bad_json" to HubErrorKind.BAD_REQUEST,
            "library_disabled" to HubErrorKind.LIBRARY_DISABLED,
            "not_found" to HubErrorKind.NOT_FOUND,
            "exists" to HubErrorKind.EXISTS,
            "conflict" to HubErrorKind.CONFLICT,
            "too_large" to HubErrorKind.TOO_LARGE,
            "quota" to HubErrorKind.QUOTA,
            "no_space" to HubErrorKind.NO_SPACE,
            "upstream_paused" to HubErrorKind.PAUSED,
            "upstream_unreachable" to HubErrorKind.UPSTREAM,
            "upstream_too_large" to HubErrorKind.UPSTREAM,
            "relay_unknown" to HubErrorKind.RELAY_UNKNOWN,
            "relay_pending" to HubErrorKind.RELAY_PENDING,
            "relay_denied" to HubErrorKind.RELAY_DENIED,
            "route_not_allowed" to HubErrorKind.ROUTE_NOT_ALLOWED,
            "relay_private_address" to HubErrorKind.RELAY_BLOCKED,
            "unauthorized" to HubErrorKind.REVOKED,
        )

        /** The kind for an HTTP status and the Hub's `code`. */
        fun kindFor(status: Int, code: String?): HubErrorKind {
            if (status == 401) return HubErrorKind.REVOKED
            code?.let { BY_CODE[it] }?.let { return it }
            return when {
                status == 400 || status == 411 || status == 415 || status == 416 -> HubErrorKind.BAD_REQUEST
                status == 404 -> HubErrorKind.NOT_FOUND
                status == 412 -> HubErrorKind.CONFLICT
                status == 413 -> HubErrorKind.TOO_LARGE
                status == 507 -> HubErrorKind.QUOTA
                status >= 500 -> HubErrorKind.SERVER
                else -> HubErrorKind.OTHER
            }
        }

        /** The error for a Hub answer: `{"error": "...", "code": "...", "current": ...}`. */
        fun from(status: Int, body: JsonElement?, retryAfter: String? = null): HubError {
            val o = body as? JsonObject
            val code = (o?.get("code") as? JsonPrimitive)?.takeIf { it.isString }?.content
            val message = (o?.get("error") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "The Hub answered $status"
            val kind = kindFor(status, code)
            val current = if (o != null && "current" in o) o["current"] ?: JsonNull else null
            val retry = retryAfter?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toLongOrNull()
            return HubError(kind, status, code, message, current, if (kind == HubErrorKind.PAUSED) retry else null)
        }
    }
}
