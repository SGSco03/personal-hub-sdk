package dev.personalhub.sdk

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Serializable
data class PairResult(val connection: HubConnection, val app: AppSummary, val client: AppClientInfo)

@Serializable
private class PairAnswer(val token: String, val app: AppSummary, val client: AppClientInfo)

/** Pairing (spec/APPS.md §2.2). */
object HubPairing {
    /**
     * Downloads the Hub's CA over [caTransport] (no certificate checks: the link's fingerprint is the
     * check, and nothing else is sent on it), compares it with the link (`notYourHub` if it differs),
     * then exchanges the code for a token over a transport that trusts only that CA ([pinned]).
     */
    suspend fun pair(
        link: HubLink,
        app: AppIdentity,
        deviceName: String,
        caTransport: HubTransport = OkHttpTransport.unverified,
        pinned: (caPem: String) -> HubTransport = { OkHttpTransport.forCa(it) },
        clock: () -> Long = System::currentTimeMillis,
    ): PairResult {
        val caRes = reach(caTransport, HubHttpRequest("GET", "${link.baseUrl}$API/tls/ca.crt"))
        if (!caRes.isSuccessful) throw failure(caRes)
        val caPem = caRes.body.toString(Charsets.UTF_8)
        val fp = try {
            HubTls.fingerprint(caPem)
        } catch (e: Exception) {
            throw HubError(HubErrorKind.NOT_YOUR_HUB, caRes.status, null, "The server didn't send a valid certificate", cause = e)
        }
        if (fp != link.fingerprint) {
            throw HubError(HubErrorKind.NOT_YOUR_HUB, caRes.status, null, "The server's certificate doesn't match the link")
        }
        val body = buildJsonObject {
            put("code", link.code)
            put("appId", app.appId)
            put("appName", app.appName ?: "")
            put("deviceName", deviceName)
        }.toString().toByteArray()
        val res = reach(pinned(caPem), HubHttpRequest("POST", "${link.baseUrl}$API/apps/pair", body = body, contentType = "application/json"))
        if (!res.isSuccessful) throw failure(res)
        val a = decode(res, PairAnswer.serializer())
        return PairResult(
            HubConnection(link.baseUrl, a.token, link.fingerprint, caPem, app.appId, deviceName, clock()),
            a.app,
            a.client,
        )
    }
}
