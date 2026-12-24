# Progress

Where the work stands, so that any session can continue with "continuá". Updated in the same commit
as the work it describes.

## Now

- **Branch:** `main`.
- **Done:** 2.0.0, `TokenSealing.read` and `StoredToken` removed (every app keeps its token sealed
  and opens it with `TokenSealer.open`).
  - [x] 2.0.0 with tests and docs; CI green on `dev/2.0` (`3388b2d`)
  - [x] Squash to `main`; `release.yml` tags `v2.0.0`
  - [x] Apps on 2.0.0: GAPT, Mant, Samt (from 1.2.0), Books Center, Soma, Bong (from 1.1.0), each green on its `dev/sdk-2`
- **Next step:** none. New work starts a new plan here.
- **Blocked on the user:**
  - Deleting the branches `dev/v1`, `dev/sealed-token` and `dev/2.0` (`git push origin --delete <branch>`): this session can't delete branches.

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
5. [x] **1.0**: version 1.0.0 (`f22989a`); the Hub's `docs/APPS.md` points here (Hub 2.21). Tag `v1.0.0`: by the user
6. [x] **Apps** (all on 2.0.0 since 2026-12-24): GAPT, Books Center, Soma, Samt, Mant and Bong done (Bong bundles the TS client with esbuild)
    (each in its own repository): GAPT, Books Center, Mant, Samt, Soma

## Log

Newest first: date · what changed · commit · CI.

- 2026-12-24 · Every app on 2.0.0 (GAPT, Mant, Samt, Books Center, Soma, Bong) · — · green in each app
- 2026-12-24 · 2.0.0: `TokenSealing.read` and `StoredToken` removed; README pins `v2.0.0` · `3388b2d` · green
- 2026-12-23 · The shared record store (cleanup round, item 9) is dropped: each app keeps its own store, on purpose · — · docs only
- 2026-12-23 · 1.2.0: `TokenSealing` (sealed token with the Android Keystore, plain tokens read and flagged); error messages are English since Hub 2.22 · squash of `dev/sealed-token` · green on the branch
- 2026-12-22 · The Hub's screen names in English (Hub 2.22), and the conformance cases' example messages and paths in English · — · —
- 2026-12-22 · Tags and releases `v1.0.0`, `v1.0.1`, `v1.1.0` (release.yml, run by hand) · `f22989a` `f628017` `eee9dda` · —
- 2026-12-22 · `release.yml`: tags and releases each version when version.properties changes on main · `main` · —
- 2026-12-22 · 1.1.0: `events()` takes `maxBackoffMs` (Books Center waits up to 5 minutes offline, for the battery) · `eee9dda` · green
- 2026-12-22 · 1.0.1: Kotlin `HubLink.parse` returns null for a broken escape (`%zz`) instead of throwing; conformance step (found migrating Books Center) · `f628017` · green
- 2026-12-22 · 1.0.0 on `main` (squash of `dev/v1`) · `f22989a` · green
- 2026-12-22 · 1.0.0: `protocol` in `AppSummary` (spec, both clients, a conformance step) · `dev/v1` · green
- 2026-12-22 · OkHttp transport and pinning tested with a local HTTPS server (68 Kotlin tests) · `0b8cb7f` · green
- 2026-12-22 · Test totals in the CI log, a self-test of the Kotlin runner, `HubLink`/`HubPairing` names in TS, docs · `8bfaeeb` · green
- 2026-12-22 · Kotlin client (OkHttp, pinned CA, coroutines), its conformance runner, and CI · `b5d1c99` · green
- 2026-12-22 · TypeScript client and the conformance cases (59 tests green locally) · `dev/v1`
- 2026-12-22 · Skeleton and the contract moved from the Hub · `5473b84`
