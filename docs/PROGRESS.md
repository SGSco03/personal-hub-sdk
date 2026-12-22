# Progress

Where the work stands, so that any session can continue with "continuá". Updated in the same commit
as the work it describes.

## Now

- **Branch:** `main` (no work branch).
- **In progress:** milestone 5, 1.0: version 1.0.0, `protocol` in `GET /me` (spec first, Hub 2.21 next).
- **Next step:** tag `v1.0.0` with its release once CI is green on `main`; then in the Hub: `protocol: 1`
  in `AppSummary`, and its `docs/APPS.md` pointing to `spec/APPS.md` here.
- **Blocked on the user:** nothing.

## Milestones

`[x]` done (commit), `[~]` in progress, `[ ]` not started.

1. [x] **Skeleton**: README, LICENSE (MIT), CLAUDE.md, GIT_AND_CI.md, `spec/APPS.md` (moved from the
   Hub), `docs/ARCHITECTURE.md`
2. [x] **TypeScript client** (`ts/`)
   - [x] `parseHubLink`, `pair` (CA fingerprint), `HubConnection`, `HubError` with kinds
   - [x] `HubClient`: me, files, records, library, relays, activity
   - [x] `events()`: SSE over fetch, heartbeat, reconnection with backoff
   - [x] `RecordSync` with `RecordStore`, `MergePolicy` (`newestWins`), `FirstSyncHook`; `MemoryRecordStore`
   - [x] Conformance runner + 13 case files (56 steps); events and version tests
3. [x] **Kotlin client** (`kotlin/`): the same, with OkHttp and the pinned CA; conformance runner (`b5d1c99`)
   - [x] Real transport and pinning tested against a local HTTPS server with a made-up CA (`0b8cb7f`)
4. [x] **CI**: both clients, `ci-logs` (with the Kotlin totals), purge-artifacts (`b5d1c99`)
5. [~] **1.0**: tag `v1.0.0`; the Hub's `docs/APPS.md` points here
6. [ ] **Apps** (each in its own repository): GAPT, Books Center, Mant, Samt, Soma

## Log

Newest first: date · what changed · commit · CI.

- 2026-12-22 · 1.0.0 on `main` (squash of `dev/v1`) · see `git log` · pending
- 2026-12-22 · 1.0.0: `protocol` in `AppSummary` (spec, both clients, a conformance step) · `dev/v1` · green
- 2026-12-22 · OkHttp transport and pinning tested with a local HTTPS server (68 Kotlin tests) · `0b8cb7f` · green
- 2026-12-22 · Test totals in the CI log, a self-test of the Kotlin runner, `HubLink`/`HubPairing` names in TS, docs · `8bfaeeb` · green
- 2026-12-22 · Kotlin client (OkHttp, pinned CA, coroutines), its conformance runner, and CI · `b5d1c99` · green
- 2026-12-22 · TypeScript client and the conformance cases (59 tests green locally) · `dev/v1`
- 2026-12-22 · Skeleton and the contract moved from the Hub · `5473b84`
