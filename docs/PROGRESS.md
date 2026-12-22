# Progress

Where the work stands, so that any session can continue with "continuá". Updated in the same commit
as the work it describes.

## Now

- **Branch:** `main` (no work branch).
- **In progress:** nothing. 1.1.0 is on `main`.
- **Next step:** milestone 6, the apps, each in its own repository. Here, only fixes that a migration
  turns up (with a conformance case, in both clients).
- **Blocked on the user:**
  - The tags and their releases (this session can't push tags or create releases): `v1.0.0` on
    `f22989a` and `v1.0.1` and `v1.1.0` on their commits (`git log --oneline`). For each:
    `git tag -a vX.Y.Z <commit> -m "Personal Hub SDK X.Y.Z" && git push origin vX.Y.Z`, then
    `gh release create vX.Y.Z --title X.Y.Z --notes-from-tag`. Apps pin the commits already; the tags name them.
  - Deleting the branch `dev/v1` (`git push origin --delete dev/v1`): this session can't delete branches.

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
6. [~] **Apps** (on 1.1.0 or 1.0.0): GAPT, Books Center, Soma, Samt, Mant done; Bong pending (its extension has no build step)
    (each in its own repository): GAPT, Books Center, Mant, Samt, Soma

## Log

Newest first: date · what changed · commit · CI.

- 2026-12-22 · 1.1.0: `events()` takes `maxBackoffMs` (Books Center waits up to 5 minutes offline, for the battery) · `eee9dda` · green
- 2026-12-22 · 1.0.1: Kotlin `HubLink.parse` returns null for a broken escape (`%zz`) instead of throwing; conformance step (found migrating Books Center) · `f628017` · green
- 2026-12-22 · 1.0.0 on `main` (squash of `dev/v1`) · `f22989a` · green
- 2026-12-22 · 1.0.0: `protocol` in `AppSummary` (spec, both clients, a conformance step) · `dev/v1` · green
- 2026-12-22 · OkHttp transport and pinning tested with a local HTTPS server (68 Kotlin tests) · `0b8cb7f` · green
- 2026-12-22 · Test totals in the CI log, a self-test of the Kotlin runner, `HubLink`/`HubPairing` names in TS, docs · `8bfaeeb` · green
- 2026-12-22 · Kotlin client (OkHttp, pinned CA, coroutines), its conformance runner, and CI · `b5d1c99` · green
- 2026-12-22 · TypeScript client and the conformance cases (59 tests green locally) · `dev/v1`
- 2026-12-22 · Skeleton and the contract moved from the Hub · `5473b84`
