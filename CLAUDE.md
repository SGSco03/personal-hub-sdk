# CLAUDE.md — Personal Hub SDK

Instructions for Claude when working on this repository. Where the work stands, and how to resume
it, is in [`docs/PROGRESS.md`](docs/PROGRESS.md): read it first, and update it with every push.

## 1. How to work with me

- **Language:** talk to me in Spanish (Rioplatense, voseo). Code, comments, docs and commit messages
  are in **English** (the apps that use this are in English).
- **Autonomy:** when a request is clear, do all the work it takes without asking at every step.
  When it's big, ambiguous, or has several design options, first answer my questions and lay out the
  decisions I need to make. I confirm, then you start.
- **Verify before calling it done:** run the tests of both clients and the conformance cases. If the
  environment can't run Gradle, verify the Kotlin side through CI (`GIT_AND_CI.md`, `ci-logs` branch).
- **Keep docs alive:** if the contract, the API or a design decision changes, update `spec/`,
  `README.md` and `docs/` in the same commit.
- **When finishing:** a short summary of what changed, and what still has to be tested in a real app.
- **Never** commit keys, passwords, tokens or certificates of a real Hub. Test fixtures use made-up ones.
- This repository is **public**. Nothing here may depend on, or reveal, anything private: no real
  addresses, tokens, fingerprints or data of the user's Hub.

## 2. Progress log: picking up where the last session stopped

The state of the work lives in `docs/PROGRESS.md`: **Now** (branch, last commit, task in progress and
the next concrete step, what's blocked on me), **Milestones** (checklists) and a **Log** (newest
first, last ~20 lines). Update it in the same commit as the work it describes, and push often: what
isn't pushed is lost with the session.

When I say "continuá": `git fetch`, check out the branch in *Now*, read `PROGRESS.md`,
`git log --oneline -10`, `git status` and the CI result of the last commit, check that the last step
really landed, tell me in two or three lines where things stand, and carry on.

## 3. Git, CI, secrets and artifacts

Follow @GIT_AND_CI.md

## 4. What it is

The client side of the [Personal Hub](spec/APPS.md) app API, for the user's own apps (Mant, Samt,
Books Center, GAPT, Soma…). The Hub is a private server on the user's phone, reached over Tailscale;
each app gets an isolated space with versioned files, synced records, a library of large files, live
events, relays to internet services, and an activity summary.

| Where | What |
|---|---|
| `spec/APPS.md` | **The contract.** The Hub implements it; the clients here follow it |
| `kotlin/` | `hub-client` for Android and the JVM (OkHttp, kotlinx.serialization, coroutines) |
| `ts/` | `@personal-hub/client` for browser extensions (fetch, no dependencies) |
| `conformance/` | Language-neutral cases (HTTP exchanges and expected results) that both clients run |
| `docs/` | `ARCHITECTURE.md` (design and reasons), `PROGRESS.md` |

Rules that must stay true:
- **Same API, same behaviour in both languages.** A change to one client goes to the other, with a
  conformance case, in the same commit.
- **The protocol is the Hub's.** The SDK never needs a Hub change to work; if the contract changes,
  `spec/APPS.md` changes first (with the Hub version that brings it).
- No UI: apps keep their own screens. The SDK gives state, actions and typed errors.

```bash
(cd ts && npm ci && npm test && npm run typecheck)
(cd kotlin && ./gradlew --no-daemon test)
```
