# Git, CI, secrets and artifacts

How this project works with git and GitHub Actions. The rules apply to people and to assistants
(Claude, etc.) alike. If something here conflicts with a specific request, ask first.

The SDK ships two libraries from one repo: **`kotlin/`** (Gradle, JVM/Android) and **`ts/`** (npm
package). They are not published to a registry: apps add this repository as a **git submodule pinned
to a tag** (see `README.md`). CI tests both on every push:

```bash
(cd ts && npm ci && npm test && npm run typecheck)
(cd kotlin && ./gradlew --no-daemon test)
```

This repository is **public** and needs **no secrets**: there is nothing to sign. Sections 5 and 8
below keep the general rules, but in practice a "release" is a `vX.Y.Z` tag.

---

## 1. Branches

| Branch | Purpose | What CI does |
|---|---|---|
| `main` | What works. Every push is a usable version | Tests both clients |
| `dev/<topic>` | Work in progress (`dev/events`, `dev/fix-sync`) | Tests both clients |
| `ci-logs` | Written by CI: the log of the latest build | Nothing. Never edited by hand |
| Tags `vX.Y.Z` | Fixed versions: what apps pin their submodule to | Tests. `release.yml` creates the tag and its release (section 8) |

- Small things (a text, a one-line fix) can go straight to `main`.
- Big things go in `dev/<topic>` and land on `main` **as a single commit** (`git merge --squash`),
  with a message that explains the whole change. The "WIP" commits stay on the work branch.
- **Push the work branch often**: after every finished task and before anything long or risky.
  A session can end at any moment and its working copy with it; only what's pushed survives.
  `docs/PROGRESS.md` goes in the same commits (`CLAUDE.md`, progress log).
- After merging, **delete the work branch** with `delete-branches.yml`: *Actions → delete branches → Run
  workflow* (or `gh workflow run delete-branches.yml`). It deletes every branch except `main`, `ci-logs` and
  the ones listed in *keep*, so list any `dev/<topic>` still in progress there.
- `main`'s history is never rewritten (`push --force`), except to remove a secret (section 5).

## 2. Commits

- Short title (up to ~72 characters) saying **what changes**, not which file was touched. If
  needed, a body with a list:
  ```
  2.7: lower battery use on the server

  - Live channel heartbeat chosen by the client (5 min on the phone and the web panel).
  - Wake locks are released 3 s after the last piece of work.
  ```
- One commit, one coherent change that builds. Don't mix a fix with a redesign.
- If only docs change, add `[skip ci]` to the message: no build and no release for a text edit.
- If an assistant is used, its commits carry the appropriate co-author line.
- Before every commit: `git status` and `git diff --cached --stat`. Look at **what** is being
  committed (section 4).

## 3. Versions

- The version lives in **one place**, `version.properties` (`sdk.version`), and both clients read it.
- Semantic versioning: `1.1.0` for something new, `1.0.1` for a fix, `2.0.0` when an app has to change
  its code to update.
- It changes in the same commit that justifies it, and every version is tagged (section 8).

## 4. What never goes into the repository

This goes into `.gitignore` from the first commit:

```gitignore
# Keys and secrets: never in the repository
*.p12
*.jks
*.keystore
*.pem
*.key
keystore/
keystore.properties
key.properties
.env
.env.*
!.env.example
*-secrets.txt
service-account*.json
# If the project doesn't need it versioned (comments in .gitignore go on their own line):
google-services.json

# Build outputs and dependencies
build/
dist/
node_modules/
.gradle/
local.properties
```

A quick check of what's staged, before pushing:

```bash
git diff --cached --name-only | grep -Ei '\.(p12|jks|keystore|pem|key)$|(^|/)\.env|secret|service-account' \
  && echo "⚠️  Check this: the commit seems to include a secret"
```

If such a file is already tracked, adding it to `.gitignore` **is not enough**: it's still in the
history (section 5).

## 5. Secrets

This repository has **none**, and must not need any: it is public, CI only runs tests, and nothing is
signed. Test fixtures use certificates, tokens and addresses made up for the tests.

If a secret ever reached the repository (for example a real Hub's token or CA key pasted into a test):

1. **Rotate it.** A Hub app token: revoke that device in the Hub (Apps) and connect it again. The Hub's
   CA: generate a new one in the Hub (Server → Certificate) and pair the apps again.
2. **Remove it from history** with [`git filter-repo`](https://github.com/newren/git-filter-repo) and
   `git push --force` (the only case where `main`'s history is rewritten), delete every branch and tag
   that still has it, and check that no remote ref keeps it.
3. Being public, assume it was copied: rotating is what protects you, not removing it.

## 6. CI (GitHub Actions)

- **Least privilege.** At the top of the workflow, `permissions: contents: read`. Each job asks only
  for what it uses:
  - `build`: builds and tests, read-only;
  - `release`: `contents: write`;
  - `cleanup`: `actions: write`.
- **Actions pinned by commit hash**, with the version in a comment. A tag can move, a hash can't:
  ```yaml
  - uses: actions/checkout@11d5960a326750d5838078e36cf38b85af677262 # v4.4.0
  ```
  To get the hash: `git ls-remote https://github.com/actions/checkout 'refs/tags/v4.4.0^{}'`.
- `persist-credentials: false` on the checkout of jobs that don't push.
- `concurrency` per branch with `cancel-in-progress: true`: a new push cancels the previous run.
- The build step runs with `continue-on-error: true`, and a last step **fails the job if the build
  failed**. That way the log is saved and published even when the build fails.
- **`ci-logs` branch** (optional, very useful with assistants that can't see the Actions tab): a job
  publishes `status`, `sha`, `errors.log` and `build.log` there with `git push -f`, without history.
  To check a commit: wait until `git show origin/ci-logs:sha` matches the commit, then read `status`.
- Tests and build on every push, to `main` and to `dev/**`. Nothing lands on `main` with CI red.

## 7. Artifacts and storage

Actions artifacts share **a small quota across all of the account's private repos** (500 MB on
the free plan) and, without `retention-days`, are kept for **90 days**. Once it runs out, uploads
fail, and so do the builds that depend on them. Rules:

1. **Pass files between jobs through the cache, not artifacts.** The cache has its own quota
   (10 GB per repo), and GitHub deletes entries unused for 7 days:
   ```yaml
   # producing job
   - uses: actions/cache/save@0057852bfaa89a56745cba8c7296529d2fc39830 # v4.3.0
     with:
       path: dist/*.apk
       key: bin-${{ github.run_id }}-${{ github.run_attempt }}

   # consuming job: SAME key and EXACTLY the same path (otherwise it won't be found), after checkout
   - uses: actions/cache/restore@0057852bfaa89a56745cba8c7296529d2fc39830 # v4.3.0
     with:
       path: dist/*.apk
       key: bin-${{ github.run_id }}-${{ github.run_attempt }}
       fail-on-cache-miss: true
   ```
2. **Delete the cache as soon as it's used**, with a final job:
   ```yaml
   cleanup:
     needs: [build, release]          # every job that uses the cache
     if: always()
     runs-on: ubuntu-latest
     permissions:
       actions: write
     steps:
       - shell: bash
         env:
           GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
           GH_REPO: ${{ github.repository }}
         run: gh cache delete "bin-${{ github.run_id }}-${{ github.run_attempt }}" || true
   ```
3. **What's published in a release is not also kept as an artifact.** If building and publishing
   happen in the same job, upload directly with `gh release create` / `gh release upload`.
4. **Builds of `dev/**` branches** (no release) that you want to download for testing: an artifact
   with `retention-days: 2` and `continue-on-error: true`, so a full quota doesn't fail the build.
   Any other artifact (logs, reports): `retention-days` between 1 and 7, or none if nobody reads it.
5. **A workflow to delete everything**, run by hand (`.github/workflows/purge-artifacts.yml`):
   ```yaml
   name: purge artifacts
   on:
     workflow_dispatch: {}
   permissions:
     actions: write
   jobs:
     purge:
       runs-on: ubuntu-latest
       steps:
         - shell: bash
           env:
             GH_TOKEN: ${{ secrets.GITHUB_TOKEN }}
             REPO: ${{ github.repository }}
           run: |
             n=0; bytes=0
             while read -r id size; do
               [ -z "$id" ] && continue
               gh api -X DELETE "repos/$REPO/actions/artifacts/$id" && n=$((n+1)) && bytes=$((bytes+size))
             done < <(gh api --paginate "repos/$REPO/actions/artifacts?per_page=100" --jq '.artifacts[] | "\(.id) \(.size_in_bytes)"')
             echo "Deleted $n artifacts ($((bytes/1048576)) MB)." | tee -a "$GITHUB_STEP_SUMMARY"
   ```
   If old artifacts have already piled up when you add it, also trigger it on a `push` to `main`
   with `paths: ['.github/workflows/purge-artifacts.yml']`, so it runs once by itself.

## 8. Releases

- A release is a **tag `vX.Y.Z`** on `main`, with a GitHub release whose notes come from the commits
  since the previous tag. `.github/workflows/release.yml` makes both when a change to
  `version.properties` lands on `main`; *Run workflow* with a commit tags an older version by hand.
- No binaries: apps build the SDK from source through the submodule.
- **Versioning:** the version lives in `version.properties` (`sdk.version`), and both clients report
  it. Breaking API changes bump the major version. The Hub protocol version an SDK speaks is in
  `spec/APPS.md` and in the clients (`PROTOCOL`).
- Apps move to a new tag on purpose (`git -C hub-sdk checkout vX.Y.Z` and commit the submodule).

## 9. Documentation

- Docs live in the repo, in `docs/` and `README.md`, and are updated **in the same commit** as the
  change they describe.
- `docs/TODO.md`: what's left to do. Items are crossed off in the commit that resolves them.
- Design decisions, with their reasons, go in `docs/ARCHITECTURE.md` (or equivalent).

## 10. Checklist

**Before every push**
- [ ] `git status` shows no unexpected files and nothing from section 4.
- [ ] Local tests pass, if the project has them.
- [ ] Clear commit message. `[skip ci]` if it's docs only.

**Before merging into `main`**
- [ ] CI green on the work branch.
- [ ] Version bumped if something new is published.
- [ ] Docs up to date, `docs/PROGRESS.md` included.
- [ ] `merge --squash` with a message that explains the whole change. The work branch is deleted.

**When starting a project**
- [ ] `.gitignore` from section 4.
- [ ] Workflow with least-privilege permissions, actions pinned by hash, cache instead of artifacts, and a cleanup job.
- [ ] `purge-artifacts.yml` and `delete-branches.yml`.
