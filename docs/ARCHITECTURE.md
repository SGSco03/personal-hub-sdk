# Architecture

Design of the Personal Hub SDK and the reasons behind it. The contract itself is
[`spec/APPS.md`](../spec/APPS.md).

## 1. Why it exists

Every app that connects to the Hub (Mant, Samt, Books Center, GAPT, Soma) had written the same
things, twice (Kotlin for Android, TypeScript for the browser extension): reading the `hub://app`
link, checking and pinning the Hub's CA, pairing, calling the API with its errors (401 = revoked),
syncing records (cursor, queue, pages, first sync, conflicts), files, the library, and uploading
`activity.json` only when it changed. About 1 000 lines per app, with the same bugs to fix in each.

The SDK does all of that once, in both languages, with the same API, and a conformance suite proves
that the two behave the same.

Decisions (made with the user on 22/12/2026):
- **Public repository**, used by each app as a **git submodule pinned to a tag**. No secrets in CI,
  and the sessions working on an app can read the SDK and the contract.
- **Version 1.0 covers the whole contract**: pairing and CA, files, records with the sync engine,
  live events, library, relays and activity.
- **No UI.** Apps keep their own "Connect to Hub" screens; the SDK gives state, actions and errors.
- **The contract moves here** (`spec/APPS.md`). The Hub's repository links to it.
- ConservativeOverload (Flutter) keeps its own Dart client.

## 2. Layout

```
spec/APPS.md           the contract
conformance/cases/     one JSON file per behaviour: the calls, the HTTP exchange, the result
kotlin/                Gradle project, module hub-client (package dev.personalhub.sdk)
ts/                    npm package @personal-hub/client (src/, tests/)
version.properties     sdk.version, read by both clients
```

## 3. The API (same names in both languages)

| Piece | What it does |
|---|---|
| `HubLink.parse(text)` | Reads `hub://app?u=…&c=…&f=…`: base URL, one-time code, CA fingerprint |
| `HubPairing.pair(link, app, deviceName)` | Downloads the Hub's CA, checks it against the link's fingerprint (`NotYourHub` if not), pairs, returns a `HubConnection` to store |
| `HubConnection` | `baseUrl`, `token`, `caPem`, `fingerprint`, `deviceName`, `appId`. Serializable: the app stores it as it is |
| `HubClient(connection)` | The API with the token: `me()`, `files`, `records`, `library`, `relays`, `events()`, `activity` |
| `RecordSync` | The sync engine (§4). The app gives it a `RecordStore` and, if it needs, a `MergePolicy` and a `FirstSync` hook |
| `HubError` | Every failure, with a `kind` the app turns into its own text |

Transport:
- **Kotlin:** an `OkHttpClient` that trusts **only** the pinned CA (the system's CAs are not used for
  the Hub). The only unverified request is downloading the CA while pairing, and nothing else is sent
  on it. `HubTransport` is an interface, so tests use a scripted one.
- **TypeScript:** `fetch`. A browser can't pin a CA: the PC must trust the Hub's CA (the Hub's panel
  explains how), and `HubPairing` still compares the CA the Hub serves with the link's fingerprint.
  An `Unreachable` error from a browser may mean "the CA isn't installed"; the app says so.

Where the languages differ, each does what is natural in it, with the same behaviour:

| | Kotlin | TypeScript |
|---|---|---|
| Calls | `suspend` functions | `Promise`s |
| Stopping `events()` | cancel the coroutine | an `AbortSignal` |
| Uploads | `Upload.Bytes` / `Upload.Text`, or the `ByteArray` and `String` overloads | `Uint8Array` or `string` |
| Preconditions | `Precondition.rev(n)`, `Precondition.ABSENT`, `Precondition.EXISTS` | `{ ifMatch: n }`, `{ ifNoneMatch: '*' }`, `{ ifMatch: '*' }` |
| Ranges | `ByteRange.Span(start, end)`, `ByteRange.Suffix(n)` | `[start, end]`, `{ suffix: n }` |
| Record data | `JsonObject` | plain objects |
| Error kinds | `HubErrorKind.NOT_YOUR_HUB` (its `id` is `"notYourHub"`) | `'notYourHub'` |
| Libraries that fetch by themselves (players, readers) | `HubTls.client(caPem)`: an `OkHttpClient` that trusts only the Hub's CA, plus `library.url()` or `library.ticket()` | `library.url()` with the token, or `library.ticket()` |
| `events()` and a silent connection | OkHttp's read timeout (three heartbeats) | a timer that aborts the request |

Errors (`HubErrorKind`): `notConnected`, `unreachable`, `notYourHub`, `revoked` (401: the app must
connect again; the SDK marks the connection as lost), `noCode`, `badCode`, `conflict` (412/409, with
the current version), `quota`, `noSpace`, `tooLarge`, `libraryDisabled`, `notFound`, `paused`
(503 `upstream_paused`, with `retryAfterSec`), `relayPending`, `relayDenied`, `relayUnknown`,
`routeNotAllowed`, `relayBlocked`, `upstream` (502), `exists` (409 on a library move), `badRequest`, `server` (5xx), `other`. Each carries `status`, the Hub's `code` and
message.

## 4. RecordSync

The same engine the apps had, made generic:

- **Bookkeeping per record** (`SyncRow`: collection, id, `rev` = the Hub's last known revision,
  `dirty`, `gone`, `changedAt`), kept by the app's `RecordStore` next to its data.
- **Push**: dirty rows in batches of 500 with `baseRev`. Conflicts go to the `MergePolicy`: keep the
  Hub's version, keep (and re-send) the local data, or delete. A second round sends what the local
  side won with `force`. A record created and removed before it reached the Hub is just dropped.
- **Pull**: pages from the cursor; skips what is dirty here (the next push settles it) and our own
  writes coming back. A `full` copy (device away for months) removes what the Hub no longer has.
- **First sync** with a Hub (or a different Hub): pull everything, then settle each local record
  against the Hub's by id. Apps whose ids differ between devices (Mant matches works by title) give a
  `FirstSync` hook that can map local records to remote ones before that.
- **State** (`SyncState`: hub, cursor, lastSyncAt) is returned to the app to store.
- Default `MergePolicy`: newest wins, by the record's `updatedAt` field if it has one, otherwise by
  when it changed locally / on the Hub.

## 4b. Keeping the token

The token is the app's key to its space on the Hub, so it isn't kept in plain text:

- `TokenSealer` with `AesGcmSealer` (AES-256-GCM, a random IV per seal). The text is
  `sealed:v1:` + base64(IV + ciphertext + tag); the prefix names the format. Every app keeps it sealed
  from the start: 2.0.0 dropped `TokenSealing.read`, which also took the plain tokens apps saved before
  1.2.0.
- `TokenSealing.androidKeystore()` takes the key from the Android Keystore (created the first time,
  never exported). The SDK is a plain JVM library, so it reaches the Android key spec by name; on the
  JVM it fails instead of sealing with anything else.
- A sealed token that can't be opened (the Keystore loses keys after some system updates) reads as
  "not paired": the user pairs again, and the app's data isn't touched.
- Browsers have no keystore: the TypeScript client leaves the token in the extension's storage, which
  only the extension can read.

## 4c. No shared record store (decided 2026-12-23)

Each app keeps its own local store and its own small adapter to `RecordStore`, and the SDK doesn't offer
one. GAPT, Mant and Samt keep very similar stores on Android, but the apps are meant to change
independently, and on the extensions each one keeps its own IndexedDB tables with the indexes its
screens read. The rules that must be the same everywhere (revisions, conflicts, deletions) already
live in the SDK's sync engine; what stays in the apps is storage.

## 5. Conformance

`conformance/cases/*.json` describe behaviours without a language: the calls an app makes, each HTTP
request the client must send (method, path, headers that matter, body), the Hub's scripted answer,
and the result or error expected. The Kotlin and TypeScript tests load every case and run it against
a scripted transport. A case that passes in one client and fails in the other is a bug.
