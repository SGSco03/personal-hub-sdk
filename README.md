# Personal Hub SDK

Clients for the [Personal Hub](spec/APPS.md) app API, in **Kotlin** (Android / JVM) and **TypeScript**
(browser extensions), with the same API in both and a shared conformance suite.

The Hub is a personal server: each app that connects gets its own isolated space with versioned
files, synced records, a library of large files, live events, relays to internet services, and an
activity summary. The contract is [`spec/APPS.md`](spec/APPS.md).

> Version **1.0.0**, protocol 1 (Hub 2.21). Where the work stands: [`docs/PROGRESS.md`](docs/PROGRESS.md).

## Use it in an app

Add this repository as a submodule pinned to a tag:

```bash
git submodule add https://github.com/SGSco03/personal-hub-sdk hub-sdk
git -C hub-sdk checkout v1.0.0
git add hub-sdk .gitmodules && git commit -m "Add the Personal Hub SDK 1.0.0"
```

CI checks it out with `actions/checkout` and `submodules: true` (no token needed: it's public).

**Kotlin** (`settings.gradle.kts`):

```kotlin
includeBuild("hub-sdk/kotlin")
```
```kotlin
dependencies { implementation("dev.personalhub.sdk:hub-client") }
```

**TypeScript** (`package.json`):

```json
"dependencies": { "@personal-hub/client": "file:hub-sdk/ts" }
```

## What it does

| Piece | |
|---|---|
| `HubLink.parse` | Reads the `hub://app?…` link from the Hub's Apps page |
| `HubPairing.pair` | Checks the Hub's CA against the link and pairs; returns a `HubConnection` to store |
| `HubClient` | Files, records, library, relays, events, activity, with typed errors (`HubError.kind`) |
| `RecordSync` | The sync engine: push, pull, first sync and conflicts, over your own storage |

Design and reasons: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md).

### Kotlin

```kotlin
val link = HubLink.parse(scanned) ?: return showError("That's not a Hub link")
val paired = HubPairing.pair(link, AppIdentity("books", "Books Center"), deviceName = "Tablet")
store(paired.connection)                      // HubSdkJson.encodeToString(paired.connection)

val hub = HubClient(connection) { markDisconnected() }   // trusts only the Hub's CA
val sync = RecordSync(hub.records, myRecordStore)
syncState = sync.sync(connection.baseUrl, syncState).state
hub.activity.publish(activityJson, lastSent)
scope.launch { hub.events({ if (it.key == "records") requestSync() }, onOpen = ::requestSync) }

// Keeping the token: sealed with a key the Android Keystore never hands out (1.2.0).
val sealer = TokenSealing.androidKeystore()
prefs.token = sealer.seal(paired.connection.token)
val stored = TokenSealing.read(prefs.token, sealer)   // null: not paired (or the Keystore lost the key)
if (stored?.needsReseal == true) prefs.token = sealer.seal(stored.token)   // a plain one from before
```

### TypeScript

```ts
const link = HubLink.parse(pasted);
if (!link) throw new Error("That's not a Hub link");
const { connection } = await HubPairing.pair(link, { appId: 'books', appName: 'Books Center' }, 'Brave');

const hub = new HubClient(connection, { onRevoked: markDisconnected });
const sync = new RecordSync(hub.records, myRecordStore);
syncState = (await sync.sync(connection.baseUrl, syncState)).state;
await hub.activity.publish(activityJson, lastSent);
hub.events((e) => { if (e.key === 'records') requestSync(); }, { onOpen: requestSync, signal });
```

Errors are `HubError`s: show your own text for each `kind` (`unreachable`, `revoked`, `quota`…).

## License

MIT.
