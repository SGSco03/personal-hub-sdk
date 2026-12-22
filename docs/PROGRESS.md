# Progress

Where the work stands, so that any session can continue with "continuá". Updated in the same commit
as the work it describes.

## Now

- **Branch:** `main` (skeleton).
- **In progress:** nothing yet.
- **Next step:** create `dev/v1` and start the TypeScript client (milestone 2), which can be tested
  locally; then the Kotlin client (milestone 3, verified through CI).
- **Blocked on the user:** nothing.

## Milestones

`[x]` done (commit), `[~]` in progress, `[ ]` not started.

1. [x] **Skeleton**: README, LICENSE (MIT), CLAUDE.md, GIT_AND_CI.md, `spec/APPS.md` (moved from the
   Hub), `docs/ARCHITECTURE.md`
2. [ ] **TypeScript client** (`ts/`)
   - [ ] `HubLink`, `HubPairing` (CA fingerprint, pair), `HubConnection`, `HubError`
   - [ ] `HubClient`: me, files, records, library, relays, activity
   - [ ] `events()`: SSE over fetch, heartbeat, reconnection
   - [ ] `RecordSync` with `RecordStore`, `MergePolicy`, `FirstSync`
   - [ ] Conformance runner + cases
3. [ ] **Kotlin client** (`kotlin/`): the same, with OkHttp and the pinned CA; conformance runner
4. [ ] **CI**: both clients, `ci-logs`, purge-artifacts
5. [ ] **1.0**: tag `v1.0.0`; the Hub's `docs/APPS.md` points here
6. [ ] **Apps** (each in its own repository): GAPT, Books Center, Mant, Samt, Soma

## Log

Newest first: date · what changed · commit · CI.

- 2026-12-22 · Skeleton and the contract moved from the Hub
