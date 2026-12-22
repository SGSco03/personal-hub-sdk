package dev.personalhub.sdk

import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URLDecoder

/** The pieces of a `hub://app?u=…&c=…&f=…` link (Hub → Apps → Conectar una app), spec/APPS.md §2.1. */
@Serializable
data class HubLink(
    /** `https://<tailscale-ip>:<port>`, without a trailing slash. */
    val baseUrl: String,
    /** One-time pairing code. */
    val code: String,
    /** SHA-256 of the Hub CA's DER bytes: 64 lower-case hex characters, no colons. */
    val fingerprint: String,
) {
    companion object {
        private val HEX64 = Regex("^[0-9a-f]{64}$")

        /** Reads a pairing link; null if it isn't one (wrong scheme, not https, bad fingerprint, no code). */
        fun parse(text: String): HubLink? {
            val t = text.trim()
            if (!t.startsWith("hub://app?", ignoreCase = true)) return null
            val params = LinkedHashMap<String, String>()
            for (p in t.substringAfter('?').split('&')) {
                if (p.isEmpty()) continue
                // A broken escape (`%zz`) makes the link unreadable, not an exception.
                val k = runCatching { URLDecoder.decode(p.substringBefore('='), "UTF-8") }.getOrNull() ?: return null
                val v = runCatching { URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") }.getOrNull() ?: return null
                if (k !in params) params[k] = v
            }
            val code = params["c"]?.filterNot { it.isWhitespace() }?.takeIf { it.isNotEmpty() } ?: return null
            val fp = params["f"]?.filterNot { it == ':' || it.isWhitespace() }?.lowercase() ?: return null
            if (!HEX64.matches(fp)) return null
            val origin = originOf(params["u"] ?: return null) ?: return null
            return HubLink(origin, code, fp)
        }

        /** `https://host[:port]` of a URL (like a browser's `URL.origin`), or null if it isn't https. */
        internal fun originOf(u: String): String? {
            val uri = runCatching { URI(u.trim()) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            val host = uri.host?.lowercase() ?: return null
            val port = uri.port.takeIf { it != -1 && it != 443 }
            return "https://$host" + (port?.let { ":$it" } ?: "")
        }
    }
}
