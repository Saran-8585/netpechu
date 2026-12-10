# Netpechu

Private, end-to-end encrypted chat that any community can self-host. Android app + small relay server.
Product decisions: [SPEC.md](SPEC.md).

```
android/  Kotlin + Jetpack Compose app, libsignal
server/   Node 24 + TypeScript (run directly, no build step), Fastify, Postgres
deploy/   Docker Compose: server + Postgres + Caddy (HTTPS)
```

## Self-host

1. Point a domain at your server.
2. `cd deploy && cp .env.example .env`, then set `DOMAIN` and `POSTGRES_PASSWORD`.
3. `docker compose up -d --build`
4. Create an invite for the first person:
   `docker compose exec server node src/cli.ts invite --uses 10 --days 7`
5. Reset a forgotten password (prints a new one, logs out all sessions):
   `docker compose exec server node src/cli.ts reset-password <username>`

Optional, both set in `deploy/.env`:

- **Email** (verify link after sign up, "forgot password" links): set `SMTP_URL` and `SMTP_FROM`.
  Without it, the app's reset button gets `email_disabled` and admins reset passwords with the CLI.
- **Push** (phones wake up when a message arrives): create a Firebase project, add an Android app
  `org.netpechu.app`, download a service-account key (Project settings › Service accounts),
  save it as `deploy/secrets/fcm.json` and set `FCM_SERVICE_ACCOUNT_FILE=/secrets/fcm.json`.
  Pushes carry no content, only "wake up"; Google still sees when your users get messages.
  The app must be built against the same Firebase project (see "Build the app" below).

## Build the app

Push only works when the app and the server use the same Firebase project, so each community
builds its own APK. From the Firebase Android app's `google-services.json`, pass:

```bash
cd android && ./gradlew :app:assembleRelease \
  -Pnetpechu.fcm.projectId=... -Pnetpechu.fcm.appId=... \
  -Pnetpechu.fcm.apiKey=... -Pnetpechu.fcm.senderId=... \
  -Pnetpechu.versionCode=1 -Pnetpechu.versionName=0.1.0
```

Leave the `fcm` properties out for an app without push: it still gets messages instantly while open.
To sign the release, set `NETPECHU_KEYSTORE`, `NETPECHU_KEYSTORE_PASSWORD`, `NETPECHU_KEY_ALIAS`
and `NETPECHU_KEY_PASSWORD`. Release APK is about 38 MB (arm64, armv7, x86_64).

## What the server can and can't see

It never sees message text or media: phones encrypt with the Signal Protocol before sending.
It does see who messages whom, when, message sizes, group membership, and IP addresses.

## Develop

Server (needs Node ≥ 24.7 and a Postgres):

```bash
cd server && npm install
npm run typecheck
TEST_DATABASE_URL=postgres://postgres:pass@localhost:5432/postgres npm test   # wipes that database
DATABASE_URL=postgres://... npm start
```

Android (JDK 17 to build, JDK 21 for unit tests, Android SDK platform 37):

```bash
cd android && ./gradlew :app:assembleDebug :app:testDebugUnitTest
./gradlew :app:connectedDebugAndroidTest   # SQLCipher storage, needs an emulator or phone
```

Debug builds allow plain HTTP, so an emulator can use a local server at `http://10.0.2.2:8080`.
`LiveBot` is a scripted second user for manual end-to-end checks against a running server:

```bash
NETPECHU_E2E_SERVER=http://localhost:8080 NETPECHU_E2E_INVITE=<code> NETPECHU_E2E_USER=bot \
  ./gradlew :app:testDebugUnitTest --tests '*LiveBot*'
```

It echoes texts, confirms media decrypts, answers in groups, and stops on "done" or after 10 minutes.
`LiveE2ETest` is the unattended version (three scripted clients, same variables, invite with 3+ uses); CI runs it nightly.

## Status

v1 feature-complete:

- Server: invites, accounts, sessions, optional SMTP (verify and reset), optional FCM wake-up,
  prekey directory (incl. Kyber), ciphertext relay with delete-on-ack, WebSocket live delivery,
  groups with admins, encrypted media blobs, retention sweep, admin CLI.
- App: every screen in the design, Signal sessions (PQXDH), Tamil text, photos, files, voice notes,
  groups (pairwise fan-out), delivery and read ticks, safety code with QR, key-change warning,
  offline queue, SQLCipher storage, encrypted backup file.

Checked end to end on an Android 16 emulator against a local server: sign up, log in, direct
chat, group chat, photo, voice note, file, receipts, safety code, backup then erase then restore.
The full Compose stack runs behind Caddy TLS (local CA). Not yet checked: real FCM push, real
SMTP, Let's Encrypt on a public domain, a real phone.

## Licence

AGPL-3.0-only. See [LICENSE](LICENSE).
