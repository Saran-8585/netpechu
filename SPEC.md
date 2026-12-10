# Netpechu — v1 spec

Private, end-to-end encrypted chat that any community can self-host.
Design: https://claude.ai/artifact/5FbEFZM3N7px1iwepcdNRe (pages: Foundations, Chat screens, Security, Account).

## Decisions

| Area | Decision |
|---|---|
| Platform | Android only. Kotlin + Jetpack Compose. |
| Distribution | Open source, self-hosted. Each community runs its own server. |
| Licence | AGPL-3.0 for app and server. |
| Encryption | libsignal (Signal Protocol): X3DH/PQXDH + Double Ratchet for 1-to-1, sender keys for groups. |
| Server | TypeScript (Node). Never sees plaintext. |
| Deploy | Docker Compose: server + Postgres + Caddy (auto HTTPS). Media on local disk, S3/R2 optional. |
| Push | FCM with empty payload ("wake up"); app fetches ciphertext over the API. |
| Joining | Invite link/code required to sign up. Find people by username. No phone numbers. |
| Devices | One phone per account, plus optional passphrase-encrypted backup file. |
| Retention | Configurable by admin. Defaults: media 15 days, undelivered messages 30 days, delivered messages deleted at once. |
| Email | SMTP optional. With SMTP: email verify + password reset. Without: no verify, admin resets passwords via CLI. |
| Groups | Creator is admin; admins add/remove/promote. Member cap set in server config (no fixed cap). |
| UI language | English UI. Tamil message text via Noto Sans Tamil. |
| Theme | Light and dark follow the phone setting. Tokens from the design's Foundations page. |

## v1 features

1. Account: sign up (invite code, username, email, password), log in, verify email, reset password.
2. Chat list with unread counts, last message preview, time.
3. 1-to-1 chat: text, sent/delivered/read ticks, offline queue, offline banner.
4. Group chat: create, add/remove members, admins, leave. Messages fan out pairwise over each member's Signal session, so a removed member simply stops receiving; no re-keying needed (system message "X left…"). Sender keys are a later optimisation for big groups.
5. Media: photos, files, voice notes. Encrypted on the phone, uploaded as opaque blobs. "Media expired" state after retention.
6. Safety code: 60-digit code + QR per contact. Scan in person to mark Verified. Key-change warning banner and system message; contact goes back to Not verified.
7. Encrypted backup: export/import a file encrypted with a user passphrase (PBKDF2-HMAC-SHA256 at 600k rounds + AES-256-GCM; Android has no built-in Argon2). Holds identity key, sessions, messages. Media files are not in it: they re-download from the server while still within retention.
8. Empty, loading and offline states as designed.

Out of scope for v1: calls, multi-device, iOS, web, disappearing messages, Tamil UI strings, UnifiedPush.

## Architecture

```
android/  Kotlin, Compose, libsignal-android, SQLCipher for local store, FCM (optional at build time)
server/   Node + TypeScript, Fastify, WebSocket, Postgres, local disk blob store (streamed uploads)
deploy/   docker-compose.yml, Caddyfile, .env.example
```

### Server responsibilities
- Accounts: username, email, Argon2id password hash, invite codes.
- Prekey directory: identity key, signed prekey, one-time prekeys (and Kyber prekeys) per account.
- Message relay: store ciphertext envelopes per recipient until fetched, then delete. Push a data-only FCM wake-up.
- Groups: membership list and admin roles only (server knows who is in a group, not what is said).
- Media: accept encrypted uploads, return an id; sweep files past retention.
- Admin CLI: create invites, reset passwords. Retention and group caps are settings in `deploy/.env`.

### Metadata the server still sees
Who talks to whom, group membership, message timing and size, IP addresses. Document this in the README; sealed sender is a later improvement.

## Design copy changes needed

- Log in screen: "On a new phone, old messages won't come back" must become "…unless you restore your backup", since backup is now in v1.
- Sign up screen: add an Invite code field.
- New screens to design: Backup (create/restore), Invite (share link), Group settings (members, admins), New chat (search username).

## Decided (were open questions)

- Group membership stays on the server: simpler admin rules; the server already sees who talks to whom.
- Backup is a file the user saves anywhere with Android's file picker. Nothing goes to the server.
- Minimum Android version: API 26 (Android 8).
- An unverified email blocks nothing; it only matters for password-reset links.
