# Personal Hub SDK

Clients for the [Personal Hub](spec/APPS.md) app API, in **Kotlin** (Android / JVM) and **TypeScript**
(browser extensions), with the same API in both and a shared conformance suite.

The Hub is a personal server: each app that connects gets its own isolated space with versioned
files, synced records, a library of large files, live events, relays to internet services, and an
activity summary. The contract is [`spec/APPS.md`](spec/APPS.md).

> Status: **in development** (towards 1.0). See [`docs/PROGRESS.md`](docs/PROGRESS.md).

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

## License

MIT.
