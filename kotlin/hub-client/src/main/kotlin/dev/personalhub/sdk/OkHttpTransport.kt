package dev.personalhub.sdk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The Hub's CA, pinned (spec/APPS.md §2.2): clients that trust **only** it. The system's CAs are not
 * used for the Hub, and the Hub's CA is not used for anything else.
 */
object HubTls {
    fun parsePem(pem: String): X509Certificate {
        val b64 = pem.substringAfter("-----BEGIN CERTIFICATE-----").substringBefore("-----END CERTIFICATE-----")
        val der = Base64.getMimeDecoder().decode(b64)
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }

    /** SHA-256 of the certificate's DER bytes, lower-case hex (as in the pairing link). */
    fun fingerprint(pem: String): String =
        MessageDigest.getInstance("SHA-256").digest(parsePem(pem).encoded).joinToString("") { "%02x".format(it) }

    /** A trust manager that accepts only certificates issued by [caPem]. */
    fun trustManager(caPem: String): X509TrustManager {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("hub-ca", parsePem(caPem))
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private val cache = HashMap<String, OkHttpClient>()

    /**
     * An OkHttpClient for the Hub that trusts only [caPem]. Use it for players and readers that fetch
     * library files by themselves (ExoPlayer's OkHttpDataSource, a WebView's requests).
     */
    @Synchronized
    fun client(caPem: String): OkHttpClient = cache.getOrPut(caPem) {
        val tm = trustManager(caPem)
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .followRedirects(false)
            .sslSocketFactory(ctx.socketFactory, tm)
            .build()
    }

    /**
     * The only request without certificate checks: downloading the CA while pairing, to compare it
     * with the link's fingerprint. Nothing else goes over it.
     */
    internal val unverified: OkHttpClient by lazy {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), SecureRandom()) }
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .sslSocketFactory(ctx.socketFactory, trustAll)
            .hostnameVerifier { _, _ -> true }
            .build()
    }
}

/** Requests over OkHttp. For a connection, [forCa] (pinned); for the CA download while pairing, [unverified]. */
class OkHttpTransport(private val client: OkHttpClient) : HubTransport {
    private fun build(r: HubHttpRequest): Request {
        val body = when {
            r.body != null -> r.body.toRequestBody(r.contentType?.toMediaType())
            r.method == "POST" || r.method == "PUT" -> ByteArray(0).toRequestBody(r.contentType?.toMediaType())
            else -> null
        }
        return Request.Builder().url(r.url).method(r.method, body).apply {
            r.headers.forEach { (k, v) -> if (!k.equals("content-type", ignoreCase = true)) header(k, v) }
        }.build()
    }

    private suspend fun execute(r: HubHttpRequest, c: OkHttpClient = client): Response = suspendCancellableCoroutine { cont ->
        val call = c.newCall(build(r))
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

    private fun Response.lowerHeaders(): Map<String, String> = headers.names().associate { it.lowercase() to (header(it) ?: "") }

    override suspend fun send(request: HubHttpRequest): HubHttpResponse {
        val res = execute(request)
        return withContext(Dispatchers.IO) {
            res.use { HubHttpResponse(it.code, it.lowerHeaders(), it.body?.bytes() ?: ByteArray(0)) }
        }
    }

    override suspend fun stream(request: HubHttpRequest, silenceMs: Long): HubHttpStream {
        val res = execute(request, client.newBuilder().readTimeout(silenceMs, TimeUnit.MILLISECONDS).build())
        return HubHttpStream(res.code, res.lowerHeaders(), res.body?.byteStream() ?: ByteArray(0).inputStream())
    }

    companion object {
        /** For a stored connection: trusts only its CA. */
        fun forCa(caPem: String) = OkHttpTransport(HubTls.client(caPem))

        /** For downloading the CA while pairing (see [HubTls.unverified]). */
        val unverified: OkHttpTransport get() = OkHttpTransport(HubTls.unverified)
    }
}
