package dev.personalhub.sdk

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * The real transport against a local HTTPS server whose certificate is signed by a CA made up for
 * the run (like the Hub's): the pinned client trusts it, a client pinned to another CA doesn't.
 */
class OkHttpTransportTest {
    private val ca = HeldCertificate.Builder().certificateAuthority(0).commonName("Test Hub CA").build()
    private val otherCa = HeldCertificate.Builder().certificateAuthority(0).commonName("Someone else").build()
    private val server = MockWebServer()
    private lateinit var base: String

    @Before
    fun start() {
        val leaf = HeldCertificate.Builder()
            .signedBy(ca)
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val certs = HandshakeCertificates.Builder().heldCertificate(leaf, ca.certificate).build()
        server.useHttps(certs.sslSocketFactory(), false)
        server.start()
        base = server.url("/").toString().trimEnd('/')
        assertTrue(base, base.startsWith("https://"))
    }

    @After
    fun stop() = server.shutdown()

    private fun conn(caPem: String = ca.certificatePem()) =
        HubConnection(base, "t0k3n", HubTls.fingerprint(caPem), caPem, "demo", "Test", 0)

    private fun json(body: String, status: Int = 200) =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun pinnedClientTrustsTheHubsCa() = runBlocking {
        server.enqueue(json("""{"id":"demo","name":"Demo","clients":[{"id":"c1","name":"Test","current":true}]}"""))
        val me = HubClient(conn()).me()
        assertEquals("demo", me.id)
        val r = server.takeRequest()
        assertEquals("/api/v1/apps/me", r.path)
        assertEquals("Bearer t0k3n", r.getHeader("Authorization"))
    }

    @Test
    fun aClientPinnedToAnotherCaDoesNotConnect() = runBlocking {
        server.enqueue(json("{}"))
        try {
            HubClient(conn(otherCa.certificatePem())).me()
            fail("connected with the wrong CA")
        } catch (e: HubError) {
            assertEquals(HubErrorKind.UNREACHABLE, e.kind)
        }
    }

    @Test
    fun pairsOverTheRealTransports() = runBlocking {
        val pem = ca.certificatePem()
        server.enqueue(MockResponse().setHeader("Content-Type", "application/x-pem-file").setBody(pem))
        server.enqueue(json("""{"token":"t0k3n","app":{"id":"demo","name":"Demo"},"client":{"id":"c1","name":"Test"}}"""))
        val link = HubLink(base, "731904", HubTls.fingerprint(pem))
        val paired = HubPairing.pair(link, AppIdentity("demo", "Demo"), "Test", clock = { 7 })
        assertEquals(pem, paired.connection.caPem)
        assertEquals("t0k3n", paired.connection.token)
        assertEquals(7L, paired.connection.connectedAt)
        assertEquals("/api/v1/tls/ca.crt", server.takeRequest().path)
        val pairReq = server.takeRequest()
        assertEquals("/api/v1/apps/pair", pairReq.path)
        assertEquals(
            HubSdkJson.parseToJsonElement("""{"code":"731904","appId":"demo","appName":"Demo","deviceName":"Test"}"""),
            HubSdkJson.parseToJsonElement(pairReq.body.readUtf8()),
        )
    }

    @Test
    fun pairingRefusesAnotherHubsCa() = runBlocking {
        server.enqueue(MockResponse().setBody(otherCa.certificatePem()))
        try {
            HubPairing.pair(HubLink(base, "1", HubTls.fingerprint(ca.certificatePem())), AppIdentity("demo"), "Test")
            fail("paired with another Hub")
        } catch (e: HubError) {
            assertEquals(HubErrorKind.NOT_YOUR_HUB, e.kind)
        }
        assertEquals(1, server.requestCount) // nothing else was sent
    }

    @Test
    fun uploadsAndRangesGoThroughOkHttp() = runBlocking {
        server.enqueue(json("""{"path":"a b.pdf","size":4,"rev":1}""", 201))
        server.enqueue(
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 1-2/4").setHeader("X-Hub-Rev", "1")
                .setHeader("Content-Type", "application/pdf").setBody(okio.Buffer().write(byteArrayOf(2, 3))),
        )
        val hub = HubClient(conn())
        val item = hub.library.put("a b.pdf", byteArrayOf(1, 2, 3, 4), contentType = "application/pdf", precondition = Precondition.ABSENT)
        assertEquals(1L, item.rev)
        val put = server.takeRequest()
        assertEquals("/api/v1/apps/me/library/a%20b.pdf", put.path)
        assertEquals("application/octet-stream", put.getHeader("Content-Type"))
        assertEquals("application/pdf", put.getHeader("X-Hub-Content-Type"))
        assertEquals("*", put.getHeader("If-None-Match"))
        assertEquals(4L, put.bodySize)
        val part = hub.library.read("a b.pdf", ByteRange.Span(1, 2))
        assertEquals(206, part.status)
        assertEquals(4L, part.total)
        assertEquals(1L..2L, part.range)
        assertEquals(listOf<Byte>(2, 3), part.bytes!!.toList())
        assertEquals("bytes=1-2", server.takeRequest().getHeader("Range"))
    }

    @Test
    fun eventsDropASilentConnectionAndReconnect() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) // never answers
        server.enqueue(
            MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"id\":1,\"type\":\"hello\"}\n\ndata: {\"id\":2,\"type\":\"appdata\",\"key\":\"records\",\"body\":\"9\"}\n\n"),
        )
        val got = ArrayList<HubEvent>()
        val errors = ArrayList<HubErrorKind>()
        lateinit var job: Job
        withTimeout(20_000) {
            job = launch {
                HubClient(conn()).events(
                    onEvent = { got += it; job.cancel() },
                    onError = { e, _ -> errors += (e as HubError).kind },
                    sleep = {},
                    silenceMs = 500,
                )
            }
            job.join()
        }
        assertEquals(listOf("records"), got.map { it.key })
        assertEquals(listOf(HubErrorKind.UNREACHABLE), errors)
        assertEquals("/api/v1/apps/me/events?heartbeat=300", server.takeRequest().path)
    }
}
