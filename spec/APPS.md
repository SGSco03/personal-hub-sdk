# Personal Hub — App data API

The contract between the Personal Hub and the apps that connect to it (Hub 2.21, protocol 1). It lives
in this public repository so that every app can read it; the clients in `kotlin/` and `ts/` implement
it, and `conformance/` checks that they agree. Sections are cited as "APPS.md §n" in the apps.

This guide is for adding Hub sync to your own apps, such as conservativeOverload (SQLite) or Bong (a JSON config). It is the whole contract: everything an app needs is here. With the SDK (`kotlin/`, `ts/` in this repository) most of it is already done; read this to know what the SDK does for you.

The Hub gives each app **its own isolated space** on the server. An app's token only works for that app's routes under `/api/v1/apps/me/…`. It cannot see notes, files, devices, or other apps. Hub device tokens do not work on these routes either.

---

## 1. Pick a storage mode

| | **Files** (versioned blobs) | **Records** (synced collections) |
|---|---|---|
| What the app sends | A whole file, such as `config.json` or a SQLite snapshot | Individual JSON records, such as one workout or one set |
| Conflict unit | The whole file | One record |
| History | Last N versions per file (default 10) that you can restore | None (only tombstones for deletes) |
| Effort in the app | Low | Medium: rows need stable ids plus a cursor |
| Best for | Config files, backups, "one device at a time" | Databases edited on several devices |

An app can use both: for example, records for data plus a file for settings.

For big things the app **reads** rather than syncs, such as books, PDFs, comics or audio, there is a third place: the **library** (section 12). It has no versions, allows folders and any file name, and can be read in parts (streamed) instead of downloaded whole.

**Suggested plan**
- **Bong:** one file, `config.json`.
- **conservativeOverload:** start with a file (`training.db` snapshot). Move to records once the PC version exists and you want row-level merging.

---

## 2. Connecting an app (pairing)

### 2.1 What the user does
1. In the Hub (web panel → **Apps**, or the Hub's phone app → **More → Apps**), tap **Connect app**.
2. The Hub shows a 6-digit code, a QR code and a **connection link** that is valid for 10 minutes and single use:
   ```
   hub://app?u=https%3A%2F%2F100.88.14.7%3A8443&c=731904&f=4fa19c227be0…(64 hex chars)
   ```
   - `u`: the server's base URL (HTTPS, Tailscale IP, port 8443), URL-encoded.
   - `c`: the pairing code.
   - `f`: SHA-256 fingerprint of the server's CA certificate (DER), lowercase hex without colons.
3. In your app: scan the QR, or paste the link. On the same phone, the Hub app has a **Copy link** button. Also offer manual entry of the three values as a fallback.

### 2.2 What the app does

**Step 1: Pin the server's CA.** The Hub uses its own certificate authority, so no system trust store knows it.
1. Download `GET {u}/api/v1/tls/ca.crt` (public, PEM) **without** certificate verification. This is the only unverified request you ever make.
2. Compute SHA-256 over the certificate's **DER** bytes and compare it to `f`. If it differs, abort: you're not talking to your Hub.
3. Store the PEM. From now on, trust **only** that CA for this server; don't trust it system-wide.

Normal hostname verification works afterwards: the server certificate lists the Tailscale IP as an IP SAN. The CA is name-constrained to the Tailscale and WireGuard ranges, so it can't vouch for any other site.

**Step 2: Exchange the code for a token.**
```http
POST {u}/api/v1/apps/pair
Content-Type: application/json

{ "code": "731904", "appId": "conservative-overload", "appName": "conservativeOverload", "deviceName": "Phone" }
```
- `appId` is **fixed in your app's code**. It must match `^[a-z0-9][a-z0-9-]{0,39}$`, and `me`, `pair` and `pairing-code` are reserved. Every device that pairs with the same `appId` shares the same space. The space is created on first pairing.
- `appName` is the display name and `deviceName` is shown in the Hub. Both are optional.

Response `200`:
```json
{
  "token": "9f3c…(64 hex)",
  "app":   { "id": "conservative-overload", "name": "conservativeOverload", "quotaBytes": 209715200, "maxFileBytes": 104857600, "maxVersions": 10, "usedBytes": 0, "fileCount": 0, "recordCount": 0, "clients": [ … ], "createdAt": 0 },
  "client":{ "id": "…", "name": "Phone", "createdAt": 0, "lastSeenAt": 0, "listening": false, "current": true }
}
```
Errors:
- `403 no_code`: no code is active.
- `403 bad_code`: the code is wrong. After 10 wrong tries the code is cancelled.
- `400 bad_request`: invalid `appId`.

**Step 3: Store `baseUrl`, the CA PEM and the token.**
- On Android, use EncryptedSharedPreferences or a Keystore-wrapped key.
- On a PC, use the OS keyring, or a file with `0600` permissions.

Send the token on every call as `Authorization: Bearer <token>`.

Each device gets its own token, and the user can revoke them one by one from the Hub. A token that goes unused for one year expires by itself.

### 2.3 When access is lost
- **`401 unauthorized`** on any call: the token was revoked, or the app was deleted in the Hub. Clear the token, stop syncing, and show "Reconnect to Hub". Keep the local data.
- **TLS failure after it used to work:** the Hub's CA was regenerated. The user has to pair again, which yields a new fingerprint.

---

## 3. Conventions

- **Base path:** `{baseUrl}/api/v1/apps/me`. All routes below are relative to it.
- **JSON** is UTF-8. Unknown fields may appear in responses at any time, so ignore them.
- **Errors** always return `{"error": "<message, in English (in Spanish before Hub 2.22)>", "code": "<machine code>"}`:

| HTTP | `code` | Meaning |
|---|---|---|
| 400 | `bad_request`, `bad_json` | Invalid name, id, body or parameter |
| 401 | `unauthorized` | Token missing, revoked or expired, or the app was deleted |
| 403 | `library_disabled` | The user gave the app no library space (section 12) |
| 404 | `not_found` | No such file or version |
| 409 | `exists` | A library move would overwrite something (section 12.6) |
| 411 | `length_required` | A binary upload without `Content-Length` |
| 412 | `conflict` | A file precondition failed (see 4.3). The body is different, see below |
| 413 | `too_large` | Over the per-file limit (files) or 256 KB (one record) |
| 415 | `not_zip` | Asked for the inside of a library file that isn't an EPUB, CBZ or ZIP |
| 416 | `range` | A `Range` that starts past the end of the file |
| 500 | `internal` | Server bug. Details are in the Hub's log only |
| 507 | `quota`, `no_space` | The app's quota is full, or the phone is low on space |

- **Timestamps** are milliseconds since the Unix epoch, in server time.
- **Revisions** (`rev`) are integers that only go up.

---

## 4. Files

**Names** must match `^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$`, for example `config.json` or `training.db`. Names are flat: there are no folders.

**Default limits** (the user can change them per app in the Hub):
- Quota: 200 MB, counting **all stored versions**.
- Max file size: 100 MB.
- Versions kept per file: 10.

### 4.1 List
```http
GET /files
→ 200 [ { "name": "config.json", "rev": 3, "size": 2210, "sha256": "…", "updatedAt": 1764800000000, "updatedBy": "PC", "versions": 3 } ]
```

### 4.2 Download
```http
GET /files/config.json
If-None-Match: "3"            ← optional: the rev you already have
→ 200 <bytes>   ETag: "4"   X-Hub-Rev: 4
→ 304           (you are up to date)
→ 404           (no such file)
```
- `.json` files are served as `application/json`.
- `.txt` files are served as `text/plain`.
- Anything else is served as `application/octet-stream`.

### 4.3 Upload (create or replace)

Send the whole file in one `PUT`. The body can be either of these:
- **Binary:** `Content-Type: application/octet-stream`. `Content-Length` is required (chunked uploads are rejected with 411). Use this for databases.
- **Text/JSON:** any other content type, up to 8 MB. Handy for config files.

Pick one precondition:

| Header | Effect |
|---|---|
| `If-Match: "3"` | Only write if the current rev is 3. **Recommended** for every update |
| `If-Match: *` | Only write if the file exists |
| `If-None-Match: *` | Only write if the file does **not** exist (first upload) |
| none | Write unconditionally (last writer wins) |

```http
PUT /files/config.json
Content-Type: application/json
If-Match: "3"

{ "theme": "dark", … }
```
Responses:
- `201`: the file was created. The body is the file info, with `ETag: "1"`.
- `200`: the file was updated (`rev` + 1). **If the content is byte-identical to the current version, no new revision is created and you get the current `rev` back.** That makes it safe to upload on every change.
- `412`: the precondition failed. Nothing was written. The body tells you what the server has now:
  ```json
  { "error": "The file changed on the server (another device modified it)", "code": "conflict",
    "current": { "name": "config.json", "rev": 4, "size": 2301, "sha256": "…", "updatedAt": 1764800300000, "updatedBy": "Phone", "versions": 4 } }
  ```
  `current` is `null` if the file doesn't exist.
- `413` or `507`: see the error table in section 3.

### 4.4 Delete
```http
DELETE /files/config.json
If-Match: "4"                 ← optional
→ 204   or   412 (same body as above)
```
Deleting removes the file and all of its versions.

### 4.5 Versions (read-only for apps)
```http
GET /files/training.db/versions          → 200 [ { "rev": 14, "size": …, "sha256": …, "updatedAt": …, "updatedBy": "Phone" }, … ]   (newest first)
GET /files/training.db/versions/12       → 200 <bytes of rev 12>
```
Restoring a version is done by the user in the Hub: it is saved as a **new** revision, so the app simply sees the file change. An app can also "restore" by itself by downloading an old version and `PUT`ting it.

---

## 5. Records

Records are JSON values (usually objects) organized in **collections**. They sync with a change cursor and per-record conflict detection.

**Naming rules**
- Collection: `^[A-Za-z0-9_-]{1,40}$`, for example `workouts`.
- Record id: `^[A-Za-z0-9._:-]{1,100}$`, for example a UUID.
- Each record is at most **256 KB** of JSON.

Each record has a `rev`. It changes on every write and is also what the cursor is built on.

> ⚠️ **Use globally unique ids, such as UUIDs, for anything you sync.** SQLite `AUTOINCREMENT` ids collide as soon as two devices create rows.

### 5.1 Pull changes
```http
GET /records?since=<cursor>&limit=1000        (since=0 or omitted: full copy; limit 1–5000, default 1000)
→ 200
{
  "cursor": 48213,
  "full": false,
  "more": false,
  "records": [
    { "collection": "workouts", "id": "6f1c…", "rev": 48190, "data": { "name": "Legs", "date": "2026-12-03" }, "deleted": false, "updatedAt": 1764800000000 },
    { "collection": "sets",     "id": "a93b…", "rev": 48213, "data": null, "deleted": true, "updatedAt": 1764800100000 }
  ]
}
```
- **`full: true`** means this page starts a **complete copy**: it holds every live record and no tombstones. You get it when `since=0`, or when this device hasn't pulled for more than **80 days**. Deletions are only remembered for 90 days, so after that long the server can't send you just the changes. When you see `full: true`, discard your local synced data and rebuild it from this page and the following ones. **Push your pending changes first** (see 5.4).
- **`more: true`** means there is more to fetch: call again with `since=<cursor>` right away. Only the first page can have `full: true`.
- **Save `cursor`** after applying each page, and send it on the next pull.
- Your own writes come back to you in later pulls too. That's harmless: just upsert them.
- Records with `deleted: true` that you never had can be ignored.

### 5.2 Push changes
```http
POST /records
Content-Type: application/json

{
  "changes": [
    { "collection": "workouts", "id": "6f1c…", "baseRev": 48190, "data": { "name": "Legs (heavy)", "date": "2026-12-03" } },
    { "collection": "sets",     "id": "c04d…", "baseRev": 0,     "data": { "workout": "6f1c…", "reps": 5, "kg": 100 } },
    { "collection": "sets",     "id": "a93b…", "baseRev": 48100, "deleted": true }
  ],
  "force": false
}
```
- Send at most **500 changes** per request.
- **`baseRev`** is the `rev` you last saw for that record:
  - `0`: the record is new. It conflicts if the record already exists on the server.
  - `null` or omitted: don't check, just write (last writer wins).
- **`deleted: true`** deletes the record. For a write, `data` is required.
- **`force: true`** applies every change even if it conflicts.
- The request is validated as a whole: one invalid name returns `400` and **nothing** is applied.

Response `200`:
```json
{
  "applied":   [ { "collection": "workouts", "id": "6f1c…", "rev": 48230 }, { "collection": "sets", "id": "c04d…", "rev": 48231 } ],
  "conflicts": [ { "collection": "sets", "id": "a93b…", "rev": 48205, "data": { … }, "deleted": false, "updatedAt": … } ]
}
```
- `applied`: store each new `rev` as the record's base rev.
- `conflicts`: these changes were **not** applied. Each entry shows the record as it is now on the server. You then choose one of three things:
  - **Server wins:** overwrite the local row with that record.
  - **Client wins:** resend the change with `baseRev` set to that record's `rev`, or use `force`.
  - **Merge:** combine both versions yourself.

The push response does not move your pull cursor. Keep pulling from your own saved cursor.

### 5.3 Local bookkeeping (SQLite example)
Add these to each synced table, or keep them in a side table:
```sql
id         TEXT PRIMARY KEY,         -- UUID
sync_rev   INTEGER NOT NULL DEFAULT 0,  -- last rev seen from the server (0 = never synced)
dirty      INTEGER NOT NULL DEFAULT 0,  -- changed locally since the last push
deleted    INTEGER NOT NULL DEFAULT 0   -- soft delete; hard-delete after the push succeeds
```
Store the pull cursor in a key/value table, for example `sync_state(key, value)`.

### 5.4 Sync loop (records)
```
sync():
  1. PUSH  rows WHERE dirty=1, in batches of 500, with baseRev = sync_rev
           applied  → sync_rev = rev, dirty = 0 (hard-delete rows with deleted=1)
           conflict → apply your policy (simplest: server wins → overwrite row, dirty = 0)
  2. PULL  loop: page = GET /records?since=cursor
           if page.full: delete all local synced rows that are not dirty (start of a full copy)
           for r in page.records:
               if local row is dirty: skip (it was just pushed; the next round settles it)
               elif r.deleted: delete local row
               else: upsert row from r.data, sync_rev = r.rev, dirty = 0
           cursor = page.cursor  (persist it)
           until not page.more
```
Run `sync()` at these moments:
- when the app starts or comes to the foreground;
- a couple of seconds after local edits (debounced);
- when an `appdata` event with key `records` arrives (see section 6).

Since you never use two devices at the same moment, conflicts should be very rare. The server-wins policy is fine.

---

## 6. Live events (optional)

Keep one connection open so the app hears about changes made on other devices:
```http
GET /events?heartbeat=300
Accept: text/event-stream
```
`heartbeat` (optional, seconds, 15–900, default 30) sets how often the server sends a ping when
there is nothing else to send. Longer is easier on both batteries; 300 is a good value.
The response is a Server-Sent Events stream:
```
id: 1764800000123
event: hello
data: {"id":1764800000123,"type":"hello","atMs":1764800000123}

: ping                                         ← heartbeat comment (every `heartbeat` seconds)

id: 1764800000456
event: appdata
data: {"id":1764800000456,"type":"appdata","atMs":1764800000456,"key":"file:config.json","body":"5"}
```
- **`key: "file:<name>"`**: that file changed. `body` holds the new rev, or `"deleted"`.
- **`key: "records"`**: records changed. `body` holds the server's current cursor, which is informational only. Run your normal pull.

How to handle the stream:
- You never get events for changes **you** made with the same token, and never events of other apps or of the Hub itself.
- Events are **not** replayed. After connecting or reconnecting, check for changes once: do a pull, or a conditional `GET` of your files.
- If nothing arrives for about three heartbeats (100 s with the default 30 s; 15 min with `heartbeat=300`), not even a ping, treat the connection as dead and reconnect with backoff (1 s, 2 s, 4 s… up to 60 s). When the server phone is asleep no pings go out at all, so a short timeout only makes you reconnect (and wake the server) over and over.
- On Android this needs a foreground service to survive in the background. For most apps, syncing on start, on resume and after edits is enough without events.

---

## 7. Recipes

### 7.1 Bong: one `config.json` shared by every device
State to keep locally: `configRev`, which is 0 if the config was never synced.

```
on start / on resume:
    GET /files/config.json  with If-None-Match: "<configRev>"
      304 → nothing to do
      200 → replace local config with the body; configRev = X-Hub-Rev
      404 → first device: PUT with If-None-Match: * (upload the local config)

on local change (debounce ~2 s):
    PUT /files/config.json  with If-Match: "<configRev>"
      200/201 → configRev = response.rev
      412     → someone changed it elsewhere: GET it, re-apply this device's edit on top
                (or merge key by key), PUT again with If-Match = the rev you just got
```

### 7.2 conservativeOverload, stage 1: SQLite snapshot as a file
State to keep locally: `dbRev` and `localDirty`. Set `localDirty` to true on every DB write.

```
upload (on pause/background, or ~10 s after the last write):
    1. make a consistent copy:   VACUUM INTO '/tmp/training-upload.db'
       (or the SQLite backup API; never upload the live file while it has a WAL)
    2. PUT /files/training.db  Content-Type: application/octet-stream  If-Match: "<dbRev>"
         200/201 → dbRev = rev; localDirty = false
         412     → another device uploaded meanwhile → see "both changed" below

on start / resume:
    GET /files/training.db  with If-None-Match: "<dbRev>"
      304 → up to date
      200 and not localDirty → close the DB, replace the file, reopen; dbRev = X-Hub-Rev
      200 and localDirty     → both changed: ask the user which copy to keep
                               ("this device" → PUT with If-Match = the new rev; "server" → replace local).
                               Whatever is overwritten stays in the version history.
```
This mode is ideal while only one device edits at a time, for example logging at the gym on the phone and reviewing on the PC. The Hub keeps the last 10 snapshots, so a bad upload can always be undone from the Hub.

### 7.3 conservativeOverload, stage 2: records
Map each synced table to a collection, for example `workouts`, `exercises` and `sets`. Map each row to a record: the id is a UUID and `data` holds the row as JSON. Then follow 5.3 and 5.4.

Migrating from stage 1:
1. Do one full push of all rows with `baseRev` = null.
2. Pull from `since=0`.
3. Stop uploading the snapshot. You can keep uploading it occasionally as a backup if you like.

---

## 8. Code

### 8.1 Kotlin / Android (OkHttp)
```kotlin
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLDecoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.*

data class HubLink(val baseUrl: String, val code: String, val fingerprint: String)

fun parseHubLink(text: String): HubLink? {
    val t = text.trim()
    if (!t.startsWith("hub://app?")) return null
    val q = t.substringAfter('?').split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    return HubLink(q["u"] ?: return null, q["c"] ?: return null, q["f"]?.lowercase() ?: return null)
}

/** Step 1 of pairing: download the CA (unverified) and accept it only if the fingerprint matches. */
fun fetchPinnedCa(link: HubLink): String {
    val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(c: Array<X509Certificate>, a: String) {}
        override fun checkServerTrusted(c: Array<X509Certificate>, a: String) {}
        override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
    }
    val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), null) }
    val probe = OkHttpClient.Builder().sslSocketFactory(ctx.socketFactory, trustAll).hostnameVerifier { _, _ -> true }.build()
    val pem = probe.newCall(Request.Builder().url("${link.baseUrl}/api/v1/tls/ca.crt").build()).execute().use { it.body!!.string() }
    val der = parseCert(pem).encoded
    val fp = MessageDigest.getInstance("SHA-256").digest(der).joinToString("") { "%02x".format(it) }
    require(fp == link.fingerprint) { "Fingerprint mismatch: this is not your Hub" }
    return pem
}

fun parseCert(pem: String) = CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate

/** Client that trusts ONLY the Hub's CA. */
fun pinnedClient(caPem: String): OkHttpClient {
    val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("hub", parseCert(caPem)) }
    val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        .trustManagers.filterIsInstance<X509TrustManager>().first()
    val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
    return OkHttpClient.Builder().sslSocketFactory(ctx.socketFactory, tm).build()
}

class HubAppClient(private val baseUrl: String, caPem: String, private val token: String) {
    private val http = pinnedClient(caPem)
    private fun url(path: String) = "$baseUrl/api/v1/apps/me$path"
    private fun req(path: String) = Request.Builder().url(url(path)).header("Authorization", "Bearer $token")

    /** Returns (rev, bytes) or null if unchanged (304) / missing (404). */
    fun download(name: String, knownRev: Long): Pair<Long, ByteArray>? =
        http.newCall(req("/files/$name").apply { if (knownRev > 0) header("If-None-Match", "\"$knownRev\"") }.build()).execute().use { r ->
            when (r.code) {
                304, 404 -> null
                200 -> r.header("X-Hub-Rev")!!.toLong() to r.body!!.bytes()
                else -> error("HTTP ${r.code}: ${r.body?.string()}")
            }
        }

    sealed interface PutResult { data class Ok(val rev: Long) : PutResult; data class Conflict(val currentRev: Long?) : PutResult }

    /** Uploads a file; baseRev = 0 means "create only". */
    fun upload(name: String, file: File, baseRev: Long): PutResult {
        val body = file.asRequestBody("application/octet-stream".toMediaType())
        val b = req("/files/$name").put(body)
        if (baseRev > 0) b.header("If-Match", "\"$baseRev\"") else b.header("If-None-Match", "*")
        return http.newCall(b.build()).execute().use { r ->
            val text = r.body!!.string()
            when (r.code) {
                200, 201 -> PutResult.Ok(Regex("\"rev\":(\\d+)").find(text)!!.groupValues[1].toLong())
                412 -> PutResult.Conflict(Regex("\"current\":\\{[^}]*\"rev\":(\\d+)").find(text)?.groupValues?.get(1)?.toLong())
                else -> error("HTTP ${r.code}: $text")
            }
        }
    }

    fun pullRecords(since: Long): String =
        http.newCall(req("/records?since=$since").build()).execute().use { it.body!!.string() } // parse with kotlinx.serialization

    fun pushRecords(json: String): String =
        http.newCall(req("/records").post(json.toRequestBody("application/json".toMediaType())).build()).execute().use { it.body!!.string() }
}
```
Pairing itself is a normal `POST {baseUrl}/api/v1/apps/pair` with the pinned client. Copying the data classes from section 9 into the app (with `@Serializable`) gives typed parsing.

### 8.2 Python (PC version), using `requests`
```python
import hashlib, os, ssl, urllib.parse, requests

APP_ID = "conservative-overload"

def parse_link(link: str):
    q = urllib.parse.parse_qs(urllib.parse.urlparse(link).query)
    return q["u"][0], q["c"][0], q["f"][0].lower()

def pair(link: str, device_name: str, ca_path: str):
    base, code, fp = parse_link(link)
    pem = requests.get(f"{base}/api/v1/tls/ca.crt", verify=False, timeout=10).text   # only unverified call
    if hashlib.sha256(ssl.PEM_cert_to_DER_cert(pem)).hexdigest() != fp:
        raise RuntimeError("Fingerprint mismatch: this is not your Hub")
    with open(ca_path, "w") as f:
        f.write(pem)
    r = requests.post(f"{base}/api/v1/apps/pair", verify=ca_path, timeout=10,
                      json={"code": code, "appId": APP_ID, "appName": "conservativeOverload", "deviceName": device_name})
    r.raise_for_status()
    return base, r.json()["token"]          # store token with 0600 perms or in the OS keyring

class Hub:
    def __init__(self, base, token, ca_path):
        self.s = requests.Session()
        self.s.verify = ca_path             # trust ONLY the Hub's CA
        self.s.headers["Authorization"] = f"Bearer {token}"
        self.api = f"{base}/api/v1/apps/me"

    def download(self, name, known_rev=0):
        h = {"If-None-Match": f'"{known_rev}"'} if known_rev else {}
        r = self.s.get(f"{self.api}/files/{name}", headers=h, timeout=30)
        if r.status_code in (304, 404):
            return None
        r.raise_for_status()
        return int(r.headers["X-Hub-Rev"]), r.content

    def upload(self, name, path, base_rev):
        h = {"Content-Type": "application/octet-stream"}
        h["If-Match" if base_rev else "If-None-Match"] = f'"{base_rev}"' if base_rev else "*"
        with open(path, "rb") as f:                      # requests sends Content-Length for files
            r = self.s.put(f"{self.api}/files/{name}", data=f, headers=h, timeout=120)
        if r.status_code == 412:
            return ("conflict", (r.json().get("current") or {}).get("rev"))
        r.raise_for_status()
        return ("ok", r.json()["rev"])

    def pull(self, since):
        r = self.s.get(f"{self.api}/records", params={"since": since}, timeout=60)
        r.raise_for_status()
        return r.json()

    def push(self, changes):
        r = self.s.post(f"{self.api}/records", json={"changes": changes}, timeout=60)
        r.raise_for_status()
        return r.json()

    def events(self):
        with self.s.get(f"{self.api}/events", params={"heartbeat": 300}, stream=True, timeout=(10, 900)) as r:
            for line in r.iter_lines(decode_unicode=True):
                if line and line.startswith("data:"):
                    yield line[5:].strip()      # JSON: {"type": "appdata", "key": "file:…", …}

# Consistent SQLite snapshot before uploading:
#   sqlite3.connect("training.db").execute("VACUUM INTO ?", ("/tmp/training-upload.db",))
```

### 8.3 curl (for testing)
```bash
B=https://100.88.14.7:8443; T=<token>; CA=hub-ca.pem
curl --cacert $CA -H "Authorization: Bearer $T" $B/api/v1/apps/me
curl --cacert $CA -H "Authorization: Bearer $T" -H 'If-None-Match: *' -X PUT \
     -H 'Content-Type: application/json' --data-binary @config.json $B/api/v1/apps/me/files/config.json
curl --cacert $CA -H "Authorization: Bearer $T" "$B/api/v1/apps/me/records?since=0"
curl --cacert $CA -H "Authorization: Bearer $T" -N $B/api/v1/apps/me/events
```

---

## 9. Data types (JSON)
```kotlin
AppSummary      { id, name, createdAt, quotaBytes, maxFileBytes, maxVersions, usedBytes, fileCount, recordCount, clients: [AppClientInfo],
                  libraryQuotaBytes, libraryUsedBytes, libraryCount, protocol }
AppClientInfo   { id, name, createdAt, lastSeenAt, listening, current }
AppFileInfo     { name, rev, size, sha256, updatedAt, updatedBy, versions }
AppFileVersion  { rev, size, sha256, updatedAt, updatedBy }
AppFileConflict { error, code: "conflict", current: AppFileInfo? }
AppRecord       { collection, id, rev, data: JSON?, deleted, updatedAt }
AppRecordsPage  { cursor, full, more, records: [AppRecord] }
AppRecordChange { collection, id, baseRev: Long?, data: JSON?, deleted = false }
AppRecordsPush  { changes: [AppRecordChange], force = false }
AppRecordsResult{ applied: [{ collection, id, rev }], conflicts: [AppRecord] }
AppLibraryItem  { path, size, sha256, contentType, rev, createdAt, updatedAt, updatedBy }
AppLibraryEntry { name, size, compressedSize, contentType }          ← inside an EPUB / CBZ / ZIP
AppLibraryMove  { from, to, overwrite = false }
AppLibraryTicketRequest { path, ttlMinutes = 360 }  →  AppLibraryTicket { url, expiresAt }
AppLibraryConflict { error, code: "conflict", current: AppLibraryItem? }
```
`GET /me` returns the app's `AppSummary`, with `current: true` on this device's client. It is useful for showing "connected to Hub as Phone".

`protocol` (Hub 2.21+; missing on older Hubs) is the version of this contract the Hub speaks: **1**. Additions that old clients can ignore (a new field, a new route) don't change it; a change that old clients would get wrong does, and is described here first.

The canonical Kotlin definitions are in `shared/src/main/kotlin/dev/personalhub/shared/Apps.kt` in the Personal Hub repository.

---

## 10. Security and privacy notes
- **Network path:** traffic goes over Tailscale and HTTPS, with the CA pinned by the app. The server certificate only covers the Hub's Tailscale (and future WireGuard) IPs, so always use the `u` address from the link.
- **Storage:** data is stored on the Hub phone, in the Hub app's private storage. It is included in the Hub's full backup (files with all their versions, records and the library), and the backup can be restored on the same phone or on a new one (see "Moving the Hub" below).
- **Optional end-to-end encryption:** the server never inspects file contents. For extra secrecy, encrypt before uploading, for example with AES-GCM and a key derived from a passphrase. The Hub then only stores ciphertext. Records must stay JSON, but `data` can be `{"enc": "<base64>"}`.
- **Revoking access:** do it in the Hub (Apps → app → device → **Disconnect**). It takes effect at once, and that device's live connection is closed.
- **Moving the Hub (full backup and restore, v2.14):** a restore keeps every record with the same `rev` and every file with its versions, so cursors and `baseRev` stay valid.
  - Restored on the **same** Hub (same CA): every app keeps working, nothing to do.
  - Restored on **another** phone: the Hub has a new CA and a new address, so each device has to pair again (the user taps *Connect app*). Pairing again with the same `appId` lands in the same space with all its data: just pull (`since=0` or your old cursor; both work) and push your pending changes. Treat a TLS failure against the pinned CA like a `401`: show "Reconnect to Hub" and keep the local data.

---

## 11. Relays (querying an internet service through the Hub)

Some services refuse requests from a browser (an extension gets `403`), or are better called from one place with a cache. An app can ask the Hub to make those queries for it. The user approves each one first: until then, nothing goes out.

### 11.1 Ask for a relay

```http
POST /relays
{ "id": "mangaupdates",
  "baseUrl": "https://api.mangaupdates.com",
  "routes": [ { "method": "GET",  "path": "/v1/series/{id}" },
              { "method": "POST", "path": "/v1/series/search" } ],
  "reason": "Search series and check for new chapters",
  "minIntervalMs": 1000,
  "cacheSeconds": 1800 }
```
Response: the relay with its `status`: `pending`, `approved` or `denied`.

- **Send it every time the app starts.** If nothing changed, the status stays as it was (no new prompt for the user). If anything changed (another address, other routes, other limits), it goes back to `pending` and the user has to approve it again. `reason` can change freely.
- `id`: fixed in your code, `^[a-z0-9][a-z0-9-]{0,39}$`. Up to 10 relays per app.
- `baseUrl`: `https://` plus a public domain name, with no path (`https://api.example.com`). No IP addresses, no `localhost`, `.local`, `.lan`, `.internal`, `.ts.net`…
- `routes`: 1 to 20. `GET` or `POST`, and a path whose segments are fixed (`A–Z a–z 0–9 . _ ~ -`) or a whole-segment parameter (`{id}`). A parameter matches one segment of the same characters (no `/`, `%`, `.` or `..`).
- `minIntervalMs`: at least 500 (default 1000). `cacheSeconds`: 0 to 86 400 (default 1800).
- When an app asks, the Hub's devices get a notification ("Mant wants to query api.mangaupdates.com") and the request shows up at the top of **Apps** in the panel and the phone app, with the routes and limits. The user can switch an approved relay off later, or delete it.
- `GET /relays` lists the app's relays with their status.

### 11.2 Use it

```http
GET  /relay/{id}/{path}?{query}
POST /relay/{id}/{path}           ← JSON body, up to 8 KB
```
For example `GET /relay/mangaupdates/v1/series/42` → `GET https://api.mangaupdates.com/v1/series/42`.

- The response is the service's own: status, body and `Content-Type`, up to 2 MB. `X-Upstream-Status` repeats the service's status; `X-Relay-Cache` is `hit` (from the cache) or `miss` (it went out).
- Only the method, the path, the query (re-encoded, up to 1 KB) and the JSON body go out, with the Hub's own `User-Agent`. Your token and your headers are never forwarded.
- `404 relay_unknown`: the app didn't ask for that relay. `403 relay_pending`: the user hasn't approved it yet. `403 relay_denied`: the user rejected it or switched it off. `403 route_not_allowed`: not one of the approved routes. `403 relay_private_address`: the name resolves to a private, local or Tailscale address (the Hub never queries its own network). `413 too_large`: body over 8 KB.
- **Pacing:** at most one query every `minIntervalMs` for that relay; extra calls wait their turn.
- **Cache:** `2xx` answers are kept for `cacheSeconds`, so repeated checks don't go out. Errors are never cached.
- **Refusals:** if the service answers `403`, `429` or `503`, the Hub stops asking for a while (1 h for 403, `Retry-After` for 429, 15 min otherwise). Meanwhile you get `503 upstream_paused` with `Retry-After` (seconds); wait that long instead of retrying.
- `502 upstream_unreachable`: the Hub couldn't reach the service (no internet). This does not pause anything. `502 upstream_too_large`: the answer was over 2 MB.
- No redirects are followed. The Hub only queries when an app asks; there is no background polling.

### 11.3 The old MangaUpdates routes (Mant)

From v2.8 to v2.23 the Hub had two fixed MangaUpdates queries for Mant, with no approval (through the same engine since v2.18). **Hub 2.24 removes them**: Mant 0.3.3 (Android) and 0.7.3 (extension) ask for the `mangaupdates` relay above instead, and fall back to these only while it waits for approval, on a Hub that still has them:

```http
POST /mangaupdates/series/search          ← only search, page (1–10), perpage (1–25) and type (up to 5) are forwarded
GET  /mangaupdates/series/{id}
```
Same rules: one query per second, 30-minute cache, pause on refusals.

A browser extension can't pin the CA the way an Android app does (section 2.2). For the extension to reach `https://<tailscale-ip>:8443`, the PC must trust the Hub's CA, as it does for the web panel. The CA is name-constrained to the Tailscale ranges, so trusting it doesn't let it vouch for other sites.

---

## 12. Library (files to stream)

The library is for files that live **only on the server** and that the app opens from there: books (EPUB, PDF), comics (CBZ), audiobooks, videos. Compared with section 4:

| | Files (section 4) | Library |
|---|---|---|
| Versions | Last N, restorable | None: replacing overwrites |
| Names | Flat, `[A-Za-z0-9._-]` | Folders and any name: `Novels/Volume 1 (2024).epub` |
| Reading | Whole file | Whole, **in parts** (`Range`), or entry by entry inside an EPUB/CBZ |
| Content type | `application/octet-stream` (except `.json`, `.txt`) | By extension: `application/pdf`, `application/epub+zip`, `audio/mp4`… |
| Space | The app's quota | Its own quota, set by the user |

### 12.1 Space

The user sets the library space per app in the Hub (**Apps → the app → Limits → Library**). It defaults to 1 GB, and **0 turns the library off**. Uploads then fail with `403 library_disabled`, but what is already stored can still be read. `GET /me` returns `libraryQuotaBytes`, `libraryUsedBytes` and `libraryCount`, so the app can show free space and ask the user for more.

One upload can be up to 2 GB. The library is included in the Hub's full backup (Server → Full backup).

### 12.2 Paths

- Folders are separated by `/`. Each segment is 1–255 characters, with no empty segments, no `.` or `..`, and no `\` or control characters. Up to 1024 characters in total. Paths are case-sensitive.
- In URLs, **percent-encode each segment** (JavaScript: `path.split('/').map(encodeURIComponent).join('/')`). A space is `%20`, and a `+` must be `%2B`.
- Folders aren't stored by themselves: they exist while something is inside.

### 12.3 Routes

All relative to `{baseUrl}/api/v1/apps/me`:

| Method and route | What it does |
|---|---|
| `GET /library?prefix=Novels/` | List (everything, or what starts with `prefix`), sorted by path |
| `PUT /library/{path}` | Upload or replace |
| `GET /library/{path}` | Read: whole, or a part with `Range` |
| `HEAD /library/{path}` | Same headers as `GET` (size, type, rev), no body |
| `GET /library/{path}?download=1` | Same, but marked as a download (`Content-Disposition: attachment`) |
| `GET /library-zip/{path}` | List the files inside an EPUB, CBZ or ZIP |
| `GET /library-zip/{path}?entry=OEBPS/ch1.xhtml` | One file from inside it |
| `POST /library-move` | Move or rename a file or a whole folder |
| `DELETE /library/{path}` | Delete a file (`?recursive=1` deletes a folder) |
| `POST /library-ticket` | A signed link to read a file without the token |

A list item (`AppLibraryItem`):
```json
{ "path": "Novels/Volume 1.epub", "size": 4812330, "sha256": "…", "contentType": "application/epub+zip",
  "rev": 1, "createdAt": 1764800000000, "updatedAt": 1764800000000, "updatedBy": "PC" }
```

### 12.4 Upload

```http
PUT /library/Novels/Volume%201.epub
Content-Type: application/octet-stream
Content-Length: 4812330
If-None-Match: *                     ← optional, same preconditions as section 4.3 (If-Match: "rev")
X-Hub-Content-Type: application/epub+zip   ← optional; otherwise it's guessed from the extension

<bytes>
```
- `201` with the item if it's new, `200` if it replaced something (`rev` + 1). Uploading identical bytes again changes nothing.
- `412 conflict` if a precondition fails. The body is `{"error", "code", "current"}` with the item on the server.
- `507 quota` when the library is full, `507 no_space` when the phone is low on space, `403 library_disabled` when the library is off.

### 12.5 Reading in parts (streaming)

`GET /library/{path}` always answers with `Accept-Ranges: bytes`, `ETag: "<rev>"` and `X-Hub-Rev`.

```http
GET /library/Notes/R%C3%A9sum%C3%A9%204.pdf
Range: bytes=0-65535
→ 206 Partial Content
  Content-Range: bytes 0-65535/2204118
  Content-Type: application/pdf
```
- `Range: bytes=start-end`, `bytes=start-` (until the end) or `bytes=-N` (the last N bytes, which is where a PDF keeps its index). One range per request.
- No `Range` means `200` with the whole file. A range past the end gives `416`.
- `If-None-Match: "<rev>"` gives `304` when you already have that version.
- To know the size first, use `HEAD`, or ask for `bytes=0-0` and read the total from `Content-Range`.

**PDF.** PDF.js streams by itself if you give it the URL and the token:
```js
const doc = await pdfjsLib.getDocument({
  url: `${base}/api/v1/apps/me/library/${encodePath(path)}`,
  httpHeaders: { Authorization: `Bearer ${token}` },
  disableAutoFetch: true,   // only the pages that are shown
  disableStream: true,      // use range requests, not one long download
  rangeChunkSize: 65536,
}).promise;
```
On Android, `PdfRenderer` needs a local, seekable file. Either show the PDF with PDF.js in a WebView (see the EPUB example below for how to pass the token), or download it to the app's cache first (section 12.7) and open it from there.

**Audio and video.** Players seek with `Range` on their own. With Media3 / ExoPlayer, use the pinned OkHttp client from section 8.1:
```kotlin
val dataSource = OkHttpDataSource.Factory(pinnedClient(caPem))
    .setDefaultRequestProperties(mapOf("Authorization" to "Bearer $token"))
val player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(dataSource)).build()
player.setMediaItem(MediaItem.fromUri("$baseUrl/api/v1/apps/me/library/${encodePath(path)}"))
```

**EPUB, CBZ, ZIP: entry by entry.** An EPUB is a ZIP of XHTML, CSS, images and fonts. The Hub can open it and hand out one inner file at a time, so the reader never downloads the whole book:
```http
GET /library-zip/Novels/Volume%201.epub
→ 200 [ { "name": "META-INF/container.xml", "size": 250, "compressedSize": 180, "contentType": "application/xml" },
        { "name": "OEBPS/content.opf", … }, { "name": "OEBPS/Text/ch1.xhtml", "contentType": "application/xhtml+xml", … }, … ]

GET /library-zip/Novels/Volume%201.epub?entry=OEBPS/Text/ch1.xhtml
→ 200 <the chapter>   Content-Type: application/xhtml+xml   ETag: "<rev>-<crc>"
```
How a reader opens a book:
1. Read `META-INF/container.xml` and take the `full-path` of the `rootfile`, for example `OEBPS/content.opf`.
2. Read the OPF. Its `manifest` lists every file, and its `spine` gives the reading order.
3. Load each chapter when it's needed. The chapter's CSS, images and fonts are entries too, and their paths are relative to the chapter.

Entries come whole (no `Range`), since they're small and compressed. Names are matched exactly as listed. CBZ works the same way: each page is an image entry.

In an Android **WebView**, the simplest approach is a made-up origin that the app answers itself, so relative links inside the book resolve by themselves:
```kotlin
// The book is shown from https://book.local/<entry>; each request is fetched from the Hub with the token.
webView.webViewClient = object : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        if (url.host != "book.local") return null
        val entry = url.path!!.removePrefix("/")
        val r = http.newCall(
            Request.Builder()
                .url("$baseUrl/api/v1/apps/me/library-zip/${encodePath(bookPath)}?entry=${URLEncoder.encode(entry, "UTF-8")}")
                .header("Authorization", "Bearer $token").build()
        ).execute()
        if (!r.isSuccessful) { r.close(); return WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), null) }
        val type = r.header("Content-Type")!!.substringBefore(';')
        // Don't pass on the Hub's Content-Security-Policy: it's meant for browsers opening the Hub directly.
        return WebResourceResponse(type, "utf-8", r.body!!.byteStream())
    }
}
webView.loadUrl("https://book.local/OEBPS/Text/ch1.xhtml")
```
A reading engine that opens ZIP files over HTTP ranges can also open the `.epub` URL directly (`GET /library/{path}` supports `Range`).

Every library response carries `Content-Security-Policy: sandbox`, so if someone opens a book in the browser from the Hub's address, its HTML can't run scripts there. Apps read the content and should ignore that header.

### 12.6 Move, rename, delete

```http
POST /library-move
{ "from": "Novels/Volume 1.epub", "to": "Finished/Volume 1.epub" }       ← one file
{ "from": "Novels", "to": "Archive/Novels", "overwrite": false }  ← a whole folder
→ 200 [ …the moved items, with rev + 1… ]
```
- If something already exists at a destination, you get `409 exists`. Send `"overwrite": true` to replace it.
- `DELETE /library/{path}` deletes a file. With `If-Match: "<rev>"` it only deletes that version (otherwise `412`). For a folder, add `?recursive=1`.

### 12.7 Download (keep a copy on the device)

- `GET /library/{path}` with no `Range` gives the whole file. Add `?download=1` if a browser should save it instead of showing it.
- **Resume** an interrupted download with `Range: bytes=<bytes you already have>-`, and check the result against `sha256` from the list.
- For Android's `DownloadManager` (or anything else that can't send the `Authorization` header), ask for a signed link:
```http
POST /library-ticket
{ "path": "Audiolibros/Cap 1.m4b", "ttlMinutes": 360 }
→ 200 { "url": "/api/v1/apps/library-t/1764821600000.Xk3…/reader/Audiobooks/Ch%201.m4b", "expiresAt": 1764821600000 }
```
The full address is `baseUrl + url`. It works without a token until `expiresAt` (1 minute to 24 hours, 6 hours by default), supports `Range` and `?download=1`, and only opens that one file. Anyone holding the link can read the file until it expires, so don't share it. The device still needs Tailscale and the Hub's CA, like any other request.

### 12.8 Live events and caching

- With the live channel (section 6) open, other devices of the app get `key: "library:<path>"`, with `body` = the new rev, or `"deleted"`. A move sends `deleted` for the old path and the new rev for the new one.
- Cache what you read by `rev`. A file's content never changes without its `rev` changing, and inner EPUB entries carry `ETag: "<rev>-<crc>"`.

### 12.9 Helper

```kotlin
/** Percent-encodes each segment of a library path for use in a URL. */
fun encodePath(path: String) = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
```
```js
const encodePath = (p) => p.split('/').map(encodeURIComponent).join('/');
```

---

## 13. Activity (weekly summary shown in the Hub)

The Hub has an **Activity** section that shows, for each connected app, a summary of what was done this week. To appear there, an app uploads a file named exactly **`activity.json`** to its space, using the normal file API (section 4):

```http
PUT /files/activity.json
Content-Type: application/json

{ …the app's own summary… }
```

- **The format is the app's own.** The Hub stores the file as it is. Since v2.17 the Hub's server turns it into a card for the panel and the phone app, with one adapter per known app (13.1); any other JSON is shown as a list of key → value rows, so a new app appears right away and gets its own card later. The app never sends layout, only its data.
- **Up to 64 KB.** A bigger file, or one that isn't valid JSON, shows an error on its card.
- **Include the week** as `weekStart` (or `week.start`), as `YYYY-MM-DD` for its Monday. When the file is from another week, the card says so instead of passing it off as this week's.
- **Write only what was done, never when you wrote it.** Then uploading the same week twice gives identical bytes, and the Hub keeps a single version (section 4: identical content creates no new revision).
- **Upload it when something changes** (a finished workout, a chapter read), or at most on start, on resume and after edits. There's no need to upload it on a timer.
- When the file changes, the Hub's own devices are notified and the section refreshes by itself.

### 13.1 Known formats

**Soma** (`appId: "soma"`), sleep and heart rate from a Huawei watch. Uploaded every hour; it also keeps a daily `health.db.gz` backup in its space.
```json
{ "weekStart": "2026-12-14", "day": "2026-12-18",
  "sleep": {
    "week":   { "nights": 4, "asleepMinutes": 428, "bedtime": "23:53", "wake": "07:18" },
    "nights": [ { "date": "2026-12-15", "bedtime": "23:41", "wake": "07:02", "asleepMinutes": 441, "awakeMinutes": 20, "napMinutes": 0 } ] },
  "heartRate": {
    "week":  { "avg": 66, "min": 47, "max": 131 },
    "days":  [ { "date": "2026-12-15", "avg": 66, "min": 49, "max": 124 } ],
    "today": { "bpm": [ 58, 57, null, 56 ] } } }
```
A night belongs to the day you wake up on (`date`), and `bedtime` may be the evening before. `week` is `null` when nothing was measured. Days and nights without data are left out, never filled in. `today.bpm` is one place per minute of `day` from 00:00 to the last reading, `null` where there is none. The card draws it in 15-minute steps and breaks the line where a step is empty.

**Mant** (`appId: "mant"`), reading per type: manga and novel chapters, anime episodes.
```json
{ "day": "2026-12-17", "weekStart": "2026-12-14",
  "today": { "manga": 3, "anime": 1, "novel": 0 },
  "week":  { "manga": 20, "anime": 4, "novel": 0 } }
```
`today` only counts when `day` is today. Other types added later are shown too, with their key as the label.

**Samt** (`appId: "samt"`), what was watched: series episodes and movies. Same shape as Mant, with other keys:
```json
{ "day": "2026-12-17", "weekStart": "2026-12-14",
  "today": { "series": 3, "movies": 1 },
  "week":  { "series": 12, "movies": 2 } }
```
When the keys are only `series` and/or `movies`, the card is titled "Series and films".

**Books Center** (`appId: "books-center"`), pages read per day, books in progress, and books finished this month and this year:
```json
{ "day": "2026-12-20", "weekStart": "2026-12-14",
  "pages": { "today": 34, "week": 147,
             "days": { "2026-12-14": 40, "2026-12-15": 0, "2026-12-16": 51, "2026-12-17": 22, "2026-12-20": 34 } },
  "month": { "key": "2026-12", "books": [ { "title": "Ficciones", "authors": ["Jorge Luis Borges"], "finishedOn": "2026-12-05" } ] },
  "year":  { "key": "2026",    "books": [ { "title": "La tregua", "authors": ["Mario Benedetti"], "finishedOn": "2026-03-14" } ] },
  "reading": [ { "title": "The Wise Man's Fear", "page": 412, "totalPages": 1342, "percent": 30.7 } ] }
```
`days` goes from Monday up to `day`; a missing day counts as 0. `month.books` and `year.books` are ordered by `finishedOn`; the card shows the last 5 of the year and lets you expand the rest. `reading` is optional (up to 3 books, most recent first).

**GAPT** (`appId: "gapt"`), time played per day and platform, and the most played games of the week:
```json
{ "day": "2026-12-20", "weekStart": "2026-12-14",
  "minutes": { "today": 95, "week": 610,
               "days": { "2026-12-14": { "pc": 120, "android": 15 }, "2026-12-15": {}, "2026-12-20": { "pc": 60, "android": 35 } } },
  "games": [ { "title": "Elden Ring", "platforms": ["pc"], "today": 60, "week": 340, "goal": "Beat Malenia" },
             { "title": "Balatro", "platforms": ["pc", "android"], "today": 20, "week": 150 } ] }
```
Whole minutes. `days` goes from Monday up to `day`, with the minutes per platform (`pc`, `android`, `other`; others are shown with their key as the label). The card stacks them per day. `games` is at most 6, most minutes first; `goal` (optional) is the first open goal of that game.

**ConservativeOverload** (`appId: "conservative-overload"`), the week's routines against their weekly target:
```json
{ "week": { "start": "2026-12-14", "end": "2026-12-20", "program": "PPL", "type": "load", "cycleWeek": 3, "cycleLength": 4 },
  "routines": [
    { "name": "Upper A",    "category": "Gym", "done": 0, "target": 1, "complete": false, "days": [] },
    { "name": "Forearms A", "category": "Gym", "done": 1, "target": 2, "complete": false, "days": ["2026-12-16"] } ] }
```
`type` is `load` or `deload`. `target` can be fractional (0.5 means every other week), and `cycleWeek` and `cycleLength` are optional.

The Hub picks the adapter by the app's `appId` first and, if that adapter doesn't recognize the JSON (or there is none), by the **shape** of the JSON. Keep these fields as they are; adding fields is fine. For a new app, describe its format here and write its adapter in the Hub repo, in `extensions/<appId>/server/` (see `extensions/README.md`): the panel and the phone app need no changes.

