package dev.personalhub.sdk

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Properties

private val conn = HubConnection("https://100.64.0.10:8443", "t", "", "", "demo", "T", 0)

private fun resp(status: Int, body: String) = HubHttpResponse(status, mapOf("content-type" to "application/json"), body.toByteArray())

class EventsTest {
    @Test
    fun reconnectsWithBackoffAndCallsOnOpenAfterEachConnection() = runBlocking {
        val got = ArrayList<HubEvent>()
        val waits = ArrayList<Long>()
        var calls = 0
        var opened = 0
        lateinit var job: Job
        val t = object : HubTransport {
            override suspend fun send(request: HubHttpRequest): HubHttpResponse = throw AssertionError("send")
            override suspend fun stream(request: HubHttpRequest, silenceMs: Long): HubHttpStream {
                calls++
                assertEquals("https://100.64.0.10:8443/api/v1/apps/me/events?heartbeat=300", request.url)
                assertEquals(900_000L, silenceMs)
                assertEquals("Bearer t", request.headers["Authorization"])
                return when (calls) {
                    1 -> throw IOException("offline")
                    2 -> HubHttpStream(500, emptyMap(), """{"error":"x","code":"internal"}""".byteInputStream())
                    3 -> HubHttpStream(
                        200, emptyMap(),
                        ("data: {\"id\":1,\"type\":\"hello\",\"atMs\":1}\n\n" +
                            "data: {\"id\":2,\"type\":\"appdata\",\"atMs\":2,\"key\":\"records\",\"body\":\"9\"}\n\n").byteInputStream(),
                    )
                    else -> {
                        job.cancel()
                        HubHttpStream(200, emptyMap(), ByteArray(0).inputStream())
                    }
                }
            }
        }
        job = launch {
            HubClient(conn, t).events({ got += it }, onOpen = { opened++ }, sleep = { waits += it })
        }
        job.join()
        assertEquals(listOf("records"), got.map { it.key }) // hello is not passed on
        assertEquals(listOf(1000L, 2000L, 1000L), waits) // reset after a good connection
        assertEquals(2, opened)
        assertEquals(4, calls)
    }

    @Test
    fun waitsUpToMaxBackoff() = runBlocking {
        val waits = ArrayList<Long>()
        lateinit var job: Job
        val t = object : HubTransport {
            override suspend fun send(request: HubHttpRequest): HubHttpResponse = throw IOException("offline")
        }
        job = launch {
            HubClient(conn, t).events({}, maxBackoffMs = 300_000, sleep = {
                waits += it
                if (waits.size == 12) job.cancel()
            })
        }
        job.join()
        assertEquals(listOf(1000L, 2000, 4000, 8000, 16000, 32000, 64000, 128000, 256000, 300000, 300000, 300000), waits)
    }

    @Test
    fun stopsWithRevokedOn401() = runBlocking {
        var lost = 0
        val t = object : HubTransport {
            override suspend fun send(request: HubHttpRequest) = resp(401, """{"error":"no","code":"unauthorized"}""")
        }
        try {
            HubClient(conn, t) { lost++ }.events({}, sleep = {})
            fail("expected revoked")
        } catch (e: HubError) {
            assertEquals(HubErrorKind.REVOKED, e.kind)
        }
        assertEquals(1, lost)
    }

    @Test
    fun sseSplitsAcrossChunks() {
        val p = SseParser()
        assertTrue(p.feed("data: {\"id\":3,\"ty").isEmpty())
        assertEquals("x", p.feed("pe\":\"x\"}\r\n\r\n: ping\n\n").single().type)
    }
}

class VersionTest {
    @Test
    fun matchesVersionProperties() {
        val f = File(System.getProperty("sdk.versionFile") ?: "../../version.properties")
        val v = Properties().apply { f.inputStream().use { load(it) } }.getProperty("sdk.version").trim()
        assertEquals(v, HubSdk.VERSION)
        assertEquals(1, HubSdk.PROTOCOL)
    }
}
