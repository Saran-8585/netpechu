# CI/CD plan

Status: done: CI (`.github/workflows/ci.yml`), release (`release.yml`), Dependabot and the Compose image switch.
The image gets an SBOM and provenance attestation rather than a cosign signature.
Nightly (`nightly.yml`): emulator device tests, plus `LiveE2ETest` (three scripted clients) against the server image.
Community builds with push: `community-apk.yml`. CodeQL and gitleaks: `security.yml`.
Still to do in repo settings once on GitHub: branch protection, the `release` environment and its secrets.
Assumes GitHub + GitHub Actions (free for public repos). Images go to GHCR, APKs to GitHub Releases.

## 1. On every pull request and push to `main` (CI)

Three jobs that run in parallel. Path filters skip a job when its folder did not change.

| Job | Runs on | Steps | Time |
|-----|---------|-------|------|
| `server` | ubuntu, Postgres 17 service container | `npm ci`, `npm run typecheck`, `npm test` with `TEST_DATABASE_URL` pointed at the service | ~1 min |
| `android` | ubuntu, JDK 17 + 21, Gradle cache | `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` | ~6 min |
| `compose` | ubuntu | `docker build server/`, `docker compose config` with `.env.example` | ~1 min |

Upload the debug APK as a workflow artifact (7-day retention) so reviewers can install it.

**Emulator tests.** `connectedDebugAndroidTest` covers SQLCipher. Run it nightly and on `main` only, through
`reactivecircus/android-emulator-runner` (KVM on ubuntu runners, about 8 minutes). Skip it on PRs.

**Live end-to-end.** This is nightly too. Start the server from the built image and run `LiveBot` against it
as a second user, so it checks the server image and the JVM crypto client together. No UI driving, because
that is too flaky for CI.

## 2. Release (CD), triggered by a tag `v*`

One version for both parts, for example `v0.2.0`. `versionCode` comes from the run number or from
`major*10000 + minor*100 + patch`.

1. **Server image.** Build multi-arch (amd64 and arm64, since many self-hosters use a Pi or ARM VPS) and push to
   `ghcr.io/<owner>/netpechu-server:0.2.0`, `:0.2` and `:latest`. Sign it with cosign (keyless) and attach an SBOM.
2. **Android release.** Build `assembleRelease` signed with the project keystore, then attach the APK and its
   SHA-256 to the GitHub Release. This APK is built **without FCM**, because push needs each community's own
   Firebase project. It is the "works out of the box, no push" build.
3. **Release notes.** Generate them from PR titles (GitHub's built-in generator).
4. **Compose file.** Switch `deploy/docker-compose.yml` from `build: ../server` to
   `image: ghcr.io/<owner>/netpechu-server:${NETPECHU_VERSION:-latest}`. Self-hosters then upgrade with
   `docker compose pull && docker compose up -d`, and migrations run on start.

## 3. Community builds with push

Communities that want push need an APK built against their own Firebase project. Offer a reusable
workflow `build-community-apk.yml` (workflow_dispatch) that a community runs in their fork. It takes
these inputs or secrets:

- `FCM_PROJECT_ID`, `FCM_APP_ID`, `FCM_API_KEY`, `FCM_SENDER_ID`, passed as `-Pnetpechu.fcm.*`
- `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, decoded to a temporary file and passed
  as the `NETPECHU_*` environment variables

The output is a signed APK as an artifact. No secrets ever go in the repo.

## 4. Secrets (repo settings, environment `release` with required reviewer)

| Secret | Used by |
|--------|---------|
| `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` | release APK signing |
| `GITHUB_TOKEN` (built in, `packages: write`) | GHCR push |

Keep a second, offline copy of the keystore. Losing it means users must uninstall to update.

## 5. Repo hygiene

- Dependabot for npm, Gradle, GitHub Actions and Docker base images, grouped weekly.
- Pin every action to a commit SHA.
- Protect `main`: CI must pass and at least one review is required.
- CodeQL for TypeScript and Kotlin, run weekly.
- `gitleaks` on PRs, because the project handles keys.

## 6. Optional: deploy our own instance

If we run a public demo or reference server, add a `deploy` job after the release. It SSHes to the host with a
deploy key, then runs `docker compose pull && docker compose up -d`, then polls `/health`. It runs in an
environment with manual approval. Skip this if we only ship software.

## Later

- F-Droid listing: needs reproducible builds and an FCM-free flavour, which the no-push release APK already is.
- Play Store: needs a Firebase project owned by us and a privacy policy. Out of scope for v1.

## Order of work

1. `git init`, first commit, push to GitHub.
2. CI workflow (section 1 without the nightly jobs).
3. Release workflow plus the compose switch to the GHCR image.
4. Dependabot, branch protection, CodeQL and gitleaks.
5. Nightly emulator and LiveBot job.
6. Community APK workflow.
