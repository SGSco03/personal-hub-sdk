package dev.personalhub.sdk

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.Base64

// Runs every case of ../../conformance/cases against this client, with a scripted transport.
// The TypeScript client runs the same files (ts/tests/conformance.test.ts).

private val ROOT = File(System.getProperty("conformance.dir") ?: "../../conformance")
private fun fixture(name: String) = File(ROOT, "fixtures/$name").readText()
private val b64 = Base64.getEncoder()

private fun JsonElement?.isNull() = this == null || this is JsonNull
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.has(k: String) = k in this

private fun isSpecial(e: JsonElement?) = e is JsonObject && (e.has("\$text") || e.has("\$base64") || e.has("\$fixture") || e.has("\$json"))
private fun isJsonBody(e: JsonElement?) = !e.isNull() && !isSpecial(e)

/** A body written in a case: `{"$text"}`, `{"$base64"}`, `{"$fixture"}`, or JSON. */
private fun bodyBytes(spec: JsonElement?): ByteArray? {
    if (spec.isNull()) return null
    if (spec is JsonObject) {
        spec["\$text"]?.let { return it.jsonPrimitive.content.toByteArray() }
        spec["\$base64"]?.let { return Base64.getDecoder().decode(it.jsonPrimitive.content) }
        spec["\$fixture"]?.let { return fixture(it.jsonPrimitive.content).toByteArray() }
    }
    return spec.toString().toByteArray()
}

private fun mediaType(v: String) = v.substringBefore(';').trim().lowercase()

/** `expected` is contained in `actual` (objects: only the keys given; arrays: same length, each contained). */
private fun contains(actual: JsonElement?, expected: JsonElement?, path: String = "$") {
    when {
        expected.isNull() -> if (!actual.isNull()) fail("$path: expected null, got $actual")
        isSpecial(expected) -> {
            val e = expected as JsonObject
            val s = actual.str()
            if (s != null && actual !is JsonObject) {
                assertEquals(path, bodyBytes(e)!!.toString(Charsets.UTF_8), s)
                return
            }
            val got = (actual as? JsonObject)?.get("\$bytes")?.str() ?: throw AssertionError("$path: expected bytes, got $actual")
            if (e.has("\$json")) {
                val parsed = HubSdkJson.parseToJsonElement(Base64.getDecoder().decode(got).toString(Charsets.UTF_8))
                if (!sameJson(parsed, e["\$json"])) fail("$path: expected ${e["\$json"]}, got $parsed")
            } else {
                assertEquals(path, b64.encodeToString(bodyBytes(e)), got)
            }
        }
        expected is JsonObject -> {
            if (actual !is JsonObject) fail("$path: expected an object, got $actual")
            for ((k, x) in expected) contains((actual as JsonObject)[k], x, "$path.$k")
        }
        expected is JsonArray -> {
            if (actual !is JsonArray) fail("$path: expected an array, got $actual")
            val a = actual as JsonArray
            assertEquals("$path.length ($a)", expected.size, a.size)
            expected.forEachIndexed { i, x -> contains(a[i], x, "$path[$i]") }
        }
        else -> if (!sameJson(actual, expected)) fail("$path: expected $expected, got $actual")
    }
}

/** Equal as JSON values (numbers by value, missing = null). */
private fun sameJson(a: JsonElement?, b: JsonElement?): Boolean = when {
    a.isNull() || b.isNull() -> a.isNull() && b.isNull()
    a is JsonObject && b is JsonObject -> (a.keys + b.keys).all { sameJson(a[it], b[it]) }
    a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { sameJson(a[it], b[it]) }
    a is JsonPrimitive && b is JsonPrimitive -> when {
        a.isString || b.isString -> a.isString == b.isString && a.content == b.content
        a.booleanOrNull != null || b.booleanOrNull != null -> a.booleanOrNull == b.booleanOrNull
        else -> a.doubleOrNull == b.doubleOrNull
    }
    else -> false
}

private fun matches(a: JsonElement?, e: JsonElement?) = runCatching { contains(a, e) }.isSuccess

/** Each element of `expected` matches one of `actual`, in any order. */
private fun sameSet(actual: List<JsonElement>, expected: JsonArray, what: String) {
    assertEquals("$what: $actual", expected.size, actual.size)
    for (e in expected) if (actual.none { matches(it, e) }) fail("$what: $e not in $actual")
}

/** A transport that checks each request against the case and answers what it says. */
private class Scripted(private val base: String, private val exchanges: List<JsonObject>) : HubTransport {
    var i = 0

    override suspend fun send(request: HubHttpRequest): HubHttpResponse {
        val x = exchanges.getOrNull(i++)
        val uri = URI(request.url)
        val got = "${request.method} ${uri.rawPath}${uri.rawQuery?.let { "?$it" } ?: ""}"
        if (x == null) fail("unexpected request $got")
        val want = x!!["request"]!!.jsonObject
        assertEquals("origin", base, "${uri.scheme}://${uri.rawAuthority}")
        assertEquals("request", "${want["method"].str()} ${want["path"].str()}", got)
        val headers = request.headers.mapKeys { it.key.lowercase() }.toMutableMap()
        request.contentType?.let { headers["content-type"] = it }
        for ((k, v) in want["headers"]?.jsonObject ?: JsonObject(emptyMap())) {
            val h = headers[k.lowercase()]
            if (k.equals("content-type", true)) assertEquals(k, mediaType(v.str()!!), h?.let(::mediaType))
            else assertEquals(k, v.str(), h)
        }
        if (want.has("body")) {
            val wb = want["body"]
            val sent = request.body ?: ByteArray(0)
            if (isJsonBody(wb)) {
                val parsed = HubSdkJson.parseToJsonElement(sent.toString(Charsets.UTF_8))
                if (!sameJson(parsed, wb)) fail("body: expected $wb, got $parsed")
            } else {
                assertEquals("body", b64.encodeToString(bodyBytes(wb)), b64.encodeToString(sent))
            }
        }
        val r = x["response"]!!.jsonObject
        if (r["networkError"]?.jsonPrimitive?.booleanOrNull == true) throw IOException("Failed to connect")
        val resHeaders = (r["headers"]?.jsonObject ?: JsonObject(emptyMap())).mapKeys { it.key.lowercase() }.mapValues { it.value.str()!! }.toMutableMap()
        if (isJsonBody(r["body"]) && "content-type" !in resHeaders) resHeaders["content-type"] = "application/json"
        val status = r["status"]?.jsonPrimitive?.int ?: 200
        val bytes = if (status == 204 || status == 304) ByteArray(0) else bodyBytes(r["body"]) ?: ByteArray(0)
        return HubHttpResponse(status, resHeaders, bytes)
    }

    fun done() = assertEquals("requests made", exchanges.size, i)
}

private fun bytesJson(b: ByteArray?): JsonElement = if (b == null) JsonNull else buildJsonObject { put("\$bytes", b64.encodeToString(b)) }

/** What the client returned, as JSON for comparing (bytes as `{"$bytes": base64}`). */
private fun normalize(v: Any?): JsonElement = when (v) {
    null, Unit -> JsonNull
    is JsonElement -> v
    is ByteArray -> bytesJson(v)
    is List<*> -> JsonArray(v.map(::normalize))
    is FileDownload -> buildJsonObject {
        put("rev", v.rev); put("notModified", v.notModified); put("bytes", bytesJson(v.bytes)); put("contentType", v.contentType)
    }
    is LibraryRead -> buildJsonObject {
        put("status", v.status); put("rev", v.rev); put("contentType", v.contentType); put("total", v.total)
        put("range", v.range?.let { buildJsonArray { add(JsonPrimitive(it.first)); add(JsonPrimitive(it.last)) } } ?: JsonNull)
        put("bytes", bytesJson(v.bytes))
    }
    is LibraryEntryContent -> buildJsonObject { put("bytes", bytesJson(v.bytes)); put("contentType", v.contentType) }
    is RelayResponse -> buildJsonObject {
        put("status", v.status); put("cache", v.cache); put("contentType", v.contentType); put("bytes", bytesJson(v.bytes))
    }
    is HubError -> buildJsonObject {
        put("kind", v.kind.id); put("status", v.status); put("code", v.code); put("message", v.message)
        put("current", v.current ?: JsonNull); put("retryAfterSec", v.retryAfterSec)
    }
    else -> HubSdkJson.encodeToJsonElement(kotlinx.serialization.serializer(v.javaClass), v)
}

private fun JsonObject.long(k: String): Long? = this[k]?.takeUnless { it is JsonNull }?.jsonPrimitive?.longOrNull
private fun JsonObject.int(k: String): Int? = this[k]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull
private fun JsonObject.string(k: String): String? = this[k].str()
private fun JsonObject.bool(k: String): Boolean = this[k]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull ?: false

private fun precondition(a: JsonObject) = Precondition(ifMatch = a.long("ifMatch"), ifNoneMatch = a.string("ifNoneMatch") == "*")

private fun upload(a: JsonObject): Upload =
    a.string("base64")?.let { Upload.Bytes(Base64.getDecoder().decode(it)) } ?: Upload.Text(a.string("text")!!)

private suspend fun run(call: String, a: JsonObject, conn: HubConnection, t: Scripted, onRevoked: () -> Unit): Any? {
    val hub = HubClient(conn, t) { onRevoked() }
    return when (call) {
        "link.parse" -> HubLink.parse(a.string("text")!!)
        "pairing.pair" -> {
            val app = a["app"]!!.jsonObject
            HubPairing.pair(
                HubSdkJson.decodeFromJsonElement(HubLink.serializer(), a["link"]!!),
                AppIdentity(app.string("appId")!!, app.string("appName")),
                a.string("deviceName")!!,
                caTransport = t,
                pinned = { t },
            )
        }
        "me" -> hub.me()
        "files.list" -> hub.files.list()
        "files.get" -> hub.files.get(a.string("name")!!, a.long("ifNoneMatch"))
        "files.put" -> hub.files.put(a.string("name")!!, upload(a), precondition(a))
        "files.delete" -> hub.files.delete(a.string("name")!!, a.long("ifMatch"))
        "files.versions" -> hub.files.versions(a.string("name")!!)
        "files.version" -> hub.files.version(a.string("name")!!, a.long("rev")!!)
        "records.pull" -> hub.records.pull(a.long("since")!!, a.int("limit") ?: 1000)
        "records.push" -> hub.records.push(
            HubSdkJson.decodeFromJsonElement(ListSerializer(RecordChange.serializer()), a["changes"]!!),
            a.bool("force"),
        )
        "library.list" -> hub.library.list(a.string("prefix"))
        "library.read" -> hub.library.read(
            a.string("path")!!,
            range = a["range"]?.jsonArray?.let { ByteRange.Span(it[0].jsonPrimitive.long, it.getOrNull(1)?.jsonPrimitive?.longOrNull) }
                ?: a.long("suffix")?.let { ByteRange.Suffix(it) },
            ifNoneMatch = a.long("ifNoneMatch"),
            head = a.bool("head"),
        )
        "library.put" -> hub.library.put(a.string("path")!!, (upload(a) as Upload.Bytes).bytes, a.string("contentType"), precondition(a))
        "library.delete" -> hub.library.delete(a.string("path")!!, a.bool("recursive"), a.long("ifMatch"))
        "library.move" -> hub.library.move(a.string("from")!!, a.string("to")!!, a.bool("overwrite"))
        "library.entries" -> hub.library.entries(a.string("path")!!)
        "library.entry" -> hub.library.entry(a.string("path")!!, a.string("entry")!!)
        "library.ticket" -> hub.library.ticket(a.string("path")!!, a.int("ttlMinutes"))
        "relays.request" -> hub.relays.request(HubSdkJson.decodeFromJsonElement(RelayRequest.serializer(), a["relay"]!!))
        "relays.list" -> hub.relays.list()
        "relays.call" -> hub.relays.call(
            a.string("id")!!, a.string("method")!!, a.string("path")!!,
            query = a["query"]?.jsonObject?.mapValues { it.value.str()!! } ?: emptyMap(),
            body = a["body"],
        )
        "activity.publish" -> hub.activity.publish(a.string("text")!!, a.string("lastSent"))
        "events.parse" -> {
            val p = SseParser()
            a["chunks"]!!.jsonArray.flatMap { p.feed(it.str()!!) }
        }
        else -> fail("unknown call $call")
    }
}

@RunWith(Parameterized::class)
class ConformanceTest(private val name: String, private val case: JsonObject, private val step: JsonObject) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun steps(): List<Array<Any>> {
            val files = File(ROOT, "cases").listFiles { f -> f.name.endsWith(".json") }!!.sortedBy { it.name }
            check(files.isNotEmpty()) { "no conformance cases in $ROOT" }
            return files.flatMap { f ->
                val c = HubSdkJson.parseToJsonElement(f.readText()).jsonObject
                c["steps"]!!.jsonArray.mapIndexed { n, s ->
                    arrayOf<Any>("${f.name} ${n + 1}. ${s.jsonObject.string("call")}", c, s.jsonObject)
                }
            }
        }
    }

    @Test
    fun step() = runBlocking {
        val cc = case["connection"]!!.jsonObject
        val conn = HubConnection(
            baseUrl = cc.string("baseUrl")!!, token = cc.string("token")!!, fingerprint = cc.string("fingerprint") ?: "",
            caPem = cc.string("caPem") ?: "", appId = cc.string("appId")!!, deviceName = cc.string("deviceName") ?: "Test",
            connectedAt = cc.long("connectedAt") ?: 0,
        )
        val t = Scripted(conn.baseUrl, step["exchange"]?.jsonArray?.map { it.jsonObject } ?: emptyList())
        val call = step.string("call")!!
        val args = (step["args"] as? JsonObject) ?: JsonObject(emptyMap())
        val e = step["expect"]!!.jsonObject
        if (call == "sync") {
            val st = args["store"]!!.jsonObject
            val store = MemoryRecordStore(st["collections"]!!.jsonArray.map { it.str()!! })
            for (d in st["data"]!!.jsonArray) {
                val o = d.jsonObject
                store.data[RecordKey(o.string("collection")!!, o.string("id")!!)] = o["data"]!!.jsonObject
            }
            for (r in st["rows"]!!.jsonArray) store.setRow(HubSdkJson.decodeFromJsonElement(SyncRow.serializer(), r))
            val state = args["state"]?.takeUnless { it is JsonNull }?.let { HubSdkJson.decodeFromJsonElement(SyncState.serializer(), it) }
            val hub = HubClient(conn, t)
            val out = RecordSync(hub.records, store, clock = { args.long("now")!! }, pageSize = args.int("pageSize") ?: 1000)
                .sync(args.string("hub")!!, state)
            contains(normalize(out.result), e["result"], "result")
            contains(normalize(out.state), e["state"], "state")
            val es = e["store"]!!.jsonObject
            sameSet(
                store.data.map { (k, v) -> buildJsonObject { put("collection", k.collection); put("id", k.id); put("data", v) } },
                es["data"]!!.jsonArray, "data",
            )
            sameSet(store.rows().map(::normalize), es["rows"]!!.jsonArray, "rows")
        } else {
            var revoked = false
            var value: Any? = null
            var error: Throwable? = null
            try {
                value = run(call, args, conn, t) { revoked = true }
            } catch (x: AssertionError) {
                throw x
            } catch (x: Throwable) {
                error = x
            }
            if (e.has("error")) {
                if (error !is HubError) fail("expected ${e["error"]}, got ${error ?: normalize(value)}")
                contains(normalize(error), e["error"], "error")
            } else {
                if (error != null) throw error
                contains(normalize(value), e["result"], "result")
            }
            e["revoked"]?.jsonPrimitive?.booleanOrNull?.let { assertEquals("revoked", it, revoked) }
        }
        t.done()
    }
}

/** The runner itself: a wrong expectation must fail, or a green run would mean nothing. */
class ConformanceRunnerTest {
    private fun json(s: String) = HubSdkJson.parseToJsonElement(s)

    private fun fails(block: () -> Unit) {
        val failed = try {
            block()
            false
        } catch (_: AssertionError) {
            true
        }
        if (!failed) fail("the runner accepted a wrong expectation")
    }

    @Test
    fun wrongResultsFail() {
        fails { contains(json("""{"rev":5,"name":"a"}"""), json("""{"rev":6}""")) }
        fails { contains(json("""[{"rev":5}]"""), json("""[{"rev":5},{"rev":6}]""")) }
        fails { contains(json("""{"${'$'}bytes":"AAE="}"""), json("""{"${'$'}base64":"AAI="}""")) }
        fails { contains(JsonPrimitive("x"), JsonNull) }
        contains(json("""{"rev":5,"name":"a"}"""), json("""{"rev":5}"""))
        contains(json("""{"rev":5}"""), json("""{"missing":null}"""))
    }

    @Test
    fun wrongRequestsFail() = runBlocking {
        val x = json("""[{"request":{"method":"GET","path":"/api/v1/apps/me/files"},"response":{"body":[]}}]""").jsonArray.map { it.jsonObject }
        fails { runBlocking { Scripted("https://h:1", x).send(HubHttpRequest("GET", "https://h:1/api/v1/apps/me/file")) } }
        fails { runBlocking { Scripted("https://h:1", x).send(HubHttpRequest("POST", "https://h:1/api/v1/apps/me/files")) } }
        fails { Scripted("https://h:1", x).done() }
        val ok = Scripted("https://h:1", x)
        ok.send(HubHttpRequest("GET", "https://h:1/api/v1/apps/me/files"))
        ok.done()
    }
}
