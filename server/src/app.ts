import { createReadStream, createWriteStream } from 'node:fs';
import { mkdir, rename, unlink } from 'node:fs/promises';
import { randomUUID } from 'node:crypto';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { join } from 'node:path';
import Fastify, { type FastifyReply, type FastifyRequest } from 'fastify';
import rateLimit from '@fastify/rate-limit';
import websocket, { type WebSocket } from '@fastify/websocket';
import { socialRoutes } from './groups.ts';
import type { Db } from './db.ts';
import { hashPassword, hashToken, newToken, verifyPassword } from './crypto.ts';
import type { Mail } from './mail.ts';
import type { Push } from './push.ts';

export interface AppOptions {
  db: Db;
  mediaDir: string;
  mediaMaxBytes: number;
  /** Base URL people open email links on, e.g. https://chat.example.org */
  publicUrl: string;
  /** Absent: SMTP not configured, so no email verify or reset by email. */
  mail?: Mail;
  /** Absent: FCM not configured, so phones must poll. */
  push?: Push;
  /** 0 = no cap. */
  groupMaxMembers?: number;
  logger?: boolean;
}

const page = (title: string, body: string) =>
  `<!doctype html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">` +
  `<title>${title}</title><style>body{font:16px/1.5 sans-serif;max-width:28rem;margin:3rem auto;padding:0 1rem;color:#171A21}` +
  `input,button{font:inherit;padding:.6rem;width:100%;box-sizing:border-box;margin:.25rem 0}button{background:#46598A;color:#fff;border:0;border-radius:8px}</style>` +
  `</head><body><h1>${title}</h1>${body}</body></html>`;
const tokenPattern = /^[A-Za-z0-9_-]{43}$/;

const b64 = { type: 'string', pattern: '^[A-Za-z0-9+/]+={0,2}$', maxLength: 8192 } as const;
const uuid = { type: 'string', format: 'uuid' } as const;
const preKey = {
  type: 'object',
  required: ['keyId', 'publicKey', 'signature'],
  properties: { keyId: { type: 'integer', minimum: 0 }, publicKey: b64, signature: b64 },
} as const;

declare module 'fastify' {
  interface FastifyRequest { accountId: string }
}

const buf = (s: string) => Buffer.from(s, 'base64');
const str = (b: Buffer | null) => (b ? b.toString('base64') : null);

export async function buildApp(opts: AppOptions) {
  const { db } = opts;
  const app = Fastify({ logger: opts.logger ?? false });
  await app.register(rateLimit, { global: false });
  await app.register(websocket);
  await mkdir(opts.mediaDir, { recursive: true });

  app.decorateRequest('accountId', '');
  async function auth(req: FastifyRequest, reply: FastifyReply) {
    const token = req.headers.authorization?.match(/^Bearer (.+)$/)?.[1];
    const row = token
      ? (await db.query<{ account_id: string }>('SELECT account_id FROM sessions WHERE token_hash = $1', [hashToken(token)])).rows[0]
      : undefined;
    if (!row) return reply.code(401).send({ error: 'unauthorized' });
    req.accountId = row.account_id;
  }

  async function newSession(accountId: string): Promise<string> {
    const token = newToken();
    await db.query('INSERT INTO sessions (token_hash, account_id) VALUES ($1, $2)', [hashToken(token), accountId]);
    return token;
  }

  const authLimit = { rateLimit: { max: 10, timeWindow: '1 minute' } };

  app.get('/health', async () => ({ ok: true }));

  app.post<{ Body: { invite: string; username: string; email: string; password: string } }>('/v1/accounts', {
    config: authLimit,
    schema: {
      body: {
        type: 'object',
        required: ['invite', 'username', 'email', 'password'],
        properties: {
          invite: { type: 'string', maxLength: 64 },
          username: { type: 'string', pattern: '^[a-z0-9_.]{3,32}$' },
          email: { type: 'string', format: 'email', maxLength: 254 },
          password: { type: 'string', minLength: 10, maxLength: 256 },
        },
      },
    },
  }, async (req, reply) => {
    const { invite, username, email, password } = req.body;
    const passwordHash = await hashPassword(password);
    const client = await db.connect();
    try {
      await client.query('BEGIN');
      const used = await client.query(
        `UPDATE invites SET uses = uses + 1
         WHERE code = $1 AND uses < max_uses AND (expires_at IS NULL OR expires_at > now()) RETURNING code`,
        [invite],
      );
      if (used.rowCount === 0) {
        await client.query('ROLLBACK');
        return reply.code(403).send({ error: 'invalid_invite' });
      }
      const { rows } = await client.query<{ id: string }>(
        'INSERT INTO accounts (username, email, password_hash) VALUES ($1, lower($2), $3) RETURNING id',
        [username, email, passwordHash],
      );
      await client.query('COMMIT');
      const accountId = rows[0]!.id;
      sendVerify(accountId, email.toLowerCase());
      return reply.code(201).send({ accountId, token: await newSession(accountId) });
    } catch (e: any) {
      await client.query('ROLLBACK');
      if (e.code === '23505') return reply.code(409).send({ error: 'taken' });
      throw e;
    } finally {
      client.release();
    }
  });

  app.post<{ Body: { username: string; password: string } }>('/v1/sessions', {
    config: authLimit,
    schema: {
      body: {
        type: 'object',
        required: ['username', 'password'],
        properties: { username: { type: 'string', maxLength: 32 }, password: { type: 'string', maxLength: 256 } },
      },
    },
  }, async (req, reply) => {
    const row = (await db.query<{ id: string; password_hash: string }>(
      'SELECT id, password_hash FROM accounts WHERE username = $1', [req.body.username],
    )).rows[0];
    if (!row || !(await verifyPassword(req.body.password, row.password_hash))) {
      return reply.code(401).send({ error: 'bad_credentials' });
    }
    return { accountId: row.id, token: await newSession(row.id) };
  });

  /** Fire-and-forget FCM wake-ups. Dead tokens are cleared so we stop sending to them. */
  // shortcut: in-process socket map, so only one server instance; use Postgres LISTEN/NOTIFY to run several.
  const live = new Map<string, Set<WebSocket>>();

  /** Tells recipients new messages are waiting: over their open socket, else by FCM push. */
  function wake(accountIds: string[]) {
    const offline: string[] = [];
    for (const id of new Set(accountIds)) {
      const sockets = live.get(id);
      if (sockets?.size) for (const s of sockets) s.send('{"type":"new"}');
      else offline.push(id);
    }
    const push = opts.push;
    if (!push || offline.length === 0) return;
    (async () => {
      const { rows } = await db.query<{ id: string; fcm_token: string }>(
        'SELECT id, fcm_token FROM accounts WHERE id = ANY($1::uuid[]) AND fcm_token IS NOT NULL', [offline],
      );
      await Promise.all(rows.map(async r => {
        try {
          if (!(await push(r.fcm_token))) await db.query('UPDATE accounts SET fcm_token = NULL WHERE id = $1 AND fcm_token = $2', [r.id, r.fcm_token]);
        } catch (e) {
          app.log.warn(e, 'push failed');
        }
      }));
    })().catch(e => app.log.error(e, 'push lookup failed'));
  }

  async function emailToken(accountId: string, kind: 'verify' | 'reset', hours: number): Promise<string> {
    const token = newToken();
    await db.query(
      "INSERT INTO email_tokens (token_hash, account_id, kind, expires_at) VALUES ($1, $2, $3, now() + make_interval(hours => $4))",
      [hashToken(token), accountId, kind, hours],
    );
    return token;
  }

  /** Atomically consumes a token; returns its account or undefined if unknown, used or expired. */
  async function useEmailToken(token: string, kind: 'verify' | 'reset'): Promise<string | undefined> {
    const { rows } = await db.query<{ account_id: string; live: boolean }>(
      'DELETE FROM email_tokens WHERE token_hash = $1 AND kind = $2 RETURNING account_id, expires_at > now() AS live',
      [hashToken(token), kind],
    );
    return rows[0]?.live ? rows[0].account_id : undefined;
  }

  function sendVerify(accountId: string, email: string) {
    const mail = opts.mail;
    if (!mail) return;
    (async () => {
      const token = await emailToken(accountId, 'verify', 7 * 24);
      await mail(email, 'Verify your Netpechu email',
        `Tap this link on your phone to verify your email:\n\n${opts.publicUrl}/verify?token=${token}\n\nIf you didn't sign up, ignore this email.`);
    })().catch(e => app.log.error(e, 'verify email failed'));
  }

  // Links from emails are opened in a browser, so these routes answer with small HTML pages.
  app.addHook('onSend', async (req, reply) => {
    if (req.url.startsWith('/verify') || req.url.startsWith('/reset')) {
      reply.header('referrer-policy', 'no-referrer'); // the token is in the URL
      reply.header('content-security-policy', "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'");
    }
  });
  app.addContentTypeParser('application/x-www-form-urlencoded', { parseAs: 'string', bodyLimit: 4096 },
    (_req, body, done) => done(null, Object.fromEntries(new URLSearchParams(body as string))));

  app.get<{ Querystring: { token?: string } }>('/verify', async (req, reply) => {
    const token = req.query.token ?? '';
    const accountId = tokenPattern.test(token) ? await useEmailToken(token, 'verify') : undefined;
    if (accountId) await db.query('UPDATE accounts SET email_verified = true WHERE id = $1', [accountId]);
    return reply.type('text/html').send(accountId
      ? page('Email verified', '<p>You can go back to Netpechu.</p>')
      : page('Link expired', '<p>This link was already used or has expired. Ask the app to send a new one.</p>'));
  });

  app.post<{ Body: { email: string } }>('/v1/password-reset', {
    config: authLimit,
    schema: { body: { type: 'object', required: ['email'], properties: { email: { type: 'string', maxLength: 254 } } } },
  }, async (req, reply) => {
    const mail = opts.mail;
    if (!mail) return reply.code(501).send({ error: 'email_disabled' });
    const row = (await db.query<{ id: string; email: string }>('SELECT id, email FROM accounts WHERE email = lower($1)', [req.body.email])).rows[0];
    if (row) {
      const token = await emailToken(row.id, 'reset', 1);
      mail(row.email, 'Reset your Netpechu password',
        `Open this link within an hour to set a new password:\n\n${opts.publicUrl}/reset?token=${token}\n\n` +
        `Your chats stay safe: a new password doesn't touch the keys on your phone.\nDidn't ask for this? Ignore this email.`,
      ).catch(e => app.log.error(e, 'reset email failed'));
    }
    return reply.code(202).send(); // same answer either way, so this can't be used to find accounts
  });

  app.get<{ Querystring: { token?: string } }>('/reset', async (req, reply) => {
    const token = req.query.token ?? '';
    if (!tokenPattern.test(token)) return reply.code(400).type('text/html').send(page('Link expired', '<p>This link is not valid.</p>'));
    return reply.type('text/html').send(page('Set a new password',
      `<form method="post" action="/reset"><input type="hidden" name="token" value="${token}">` +
      `<label for="pw">New password (at least 10 characters)</label>` +
      `<input id="pw" name="password" type="password" minlength="10" maxlength="256" required autocomplete="new-password">` +
      `<button type="submit">Save password</button></form>`));
  });

  app.post<{ Body: { token?: string; password?: string } }>('/reset', { config: authLimit }, async (req, reply) => {
    const { token = '', password = '' } = req.body ?? {};
    if (password.length < 10 || password.length > 256) {
      return reply.code(400).type('text/html').send(page('Try again', '<p>Use 10 to 256 characters. Go back and try again.</p>'));
    }
    const accountId = tokenPattern.test(token) ? await useEmailToken(token, 'reset') : undefined;
    if (!accountId) return reply.code(400).type('text/html').send(page('Link expired', '<p>This link was already used or has expired.</p>'));
    await db.query('UPDATE accounts SET password_hash = $1 WHERE id = $2', [await hashPassword(password), accountId]);
    await db.query('DELETE FROM sessions WHERE account_id = $1', [accountId]);
    return reply.type('text/html').send(page('Password changed', '<p>Log in to Netpechu with your new password.</p>'));
  });

  app.register(async (authed) => {
    authed.addHook('preHandler', auth);
    socialRoutes(authed, db, opts.groupMaxMembers ?? 0);

    // Live channel while the app is open. Server sends {"type":"new"}; the app then GETs /v1/messages.
    authed.get('/v1/ws', { websocket: true }, (socket, req) => {
      const id = req.accountId;
      let set = live.get(id);
      if (!set) live.set(id, set = new Set());
      set.add(socket);
      socket.on('close', () => { set!.delete(socket); if (set!.size === 0) live.delete(id); });
    });

    authed.delete('/v1/sessions/current', async (req, reply) => {
      const token = req.headers.authorization!.slice('Bearer '.length);
      await db.query('DELETE FROM sessions WHERE token_hash = $1', [hashToken(token)]);
      return reply.code(204).send();
    });

    authed.post('/v1/email/verify/resend', { config: authLimit }, async (req, reply) => {
      if (!opts.mail) return reply.code(501).send({ error: 'email_disabled' });
      const row = (await db.query<{ email: string; email_verified: boolean }>('SELECT email, email_verified FROM accounts WHERE id = $1', [req.accountId])).rows[0]!;
      if (!row.email_verified) sendVerify(req.accountId, row.email);
      return reply.code(202).send();
    });

    authed.get('/v1/me', async (req) => {
      const row = (await db.query('SELECT id, username, email, email_verified FROM accounts WHERE id = $1', [req.accountId])).rows[0]!;
      return { accountId: row.id, username: row.username, email: row.email, emailVerified: row.email_verified, emailEnabled: !!opts.mail };
    });

    authed.put<{ Body: { fcmToken: string | null } }>('/v1/push-token', {
      schema: { body: { type: 'object', required: ['fcmToken'], properties: { fcmToken: { type: ['string', 'null'], maxLength: 4096 } } } },
    }, async (req, reply) => {
      await db.query('UPDATE accounts SET fcm_token = $1 WHERE id = $2', [req.body.fcmToken, req.accountId]);
      return reply.code(204).send();
    });

    // Upload identity key, signed prekey, Kyber last-resort prekey and a batch of one-time prekeys.
    authed.put<{
      Body: {
        identityKey: string; registrationId: number;
        signedPreKey: { keyId: number; publicKey: string; signature: string };
        kyberPreKey: { keyId: number; publicKey: string; signature: string };
        oneTimePreKeys: { keyId: number; publicKey: string }[];
      };
    }>('/v1/keys', {
      schema: {
        body: {
          type: 'object',
          required: ['identityKey', 'registrationId', 'signedPreKey', 'kyberPreKey', 'oneTimePreKeys'],
          properties: {
            identityKey: b64,
            registrationId: { type: 'integer', minimum: 1, maximum: 16380 },
            signedPreKey: preKey,
            kyberPreKey: preKey,
            oneTimePreKeys: {
              type: 'array', maxItems: 200,
              items: { type: 'object', required: ['keyId', 'publicKey'], properties: { keyId: { type: 'integer', minimum: 0 }, publicKey: b64 } },
            },
          },
        },
      },
    }, async (req, reply) => {
      const b = req.body;
      const id = req.accountId;
      const client = await db.connect();
      try {
        await client.query('BEGIN');
        const prev = (await client.query<{ identity_key: Buffer | null }>('SELECT identity_key FROM accounts WHERE id = $1', [id])).rows[0];
        if (prev?.identity_key && !prev.identity_key.equals(buf(b.identityKey))) {
          // New identity (new phone or restored without backup): old prekeys are useless.
          await client.query('DELETE FROM one_time_prekeys WHERE account_id = $1', [id]);
        }
        await client.query('UPDATE accounts SET identity_key = $1, registration_id = $2 WHERE id = $3', [buf(b.identityKey), b.registrationId, id]);
        for (const [table, k] of [['signed_prekeys', b.signedPreKey], ['kyber_prekeys', b.kyberPreKey]] as const) {
          await client.query(
            `INSERT INTO ${table} (account_id, key_id, public_key, signature) VALUES ($1, $2, $3, $4)
             ON CONFLICT (account_id) DO UPDATE SET key_id = $2, public_key = $3, signature = $4`,
            [id, k.keyId, buf(k.publicKey), buf(k.signature)],
          );
        }
        for (const k of b.oneTimePreKeys) {
          await client.query(
            'INSERT INTO one_time_prekeys (account_id, key_id, public_key) VALUES ($1, $2, $3) ON CONFLICT DO NOTHING',
            [id, k.keyId, buf(k.publicKey)],
          );
        }
        await client.query('COMMIT');
      } catch (e) {
        await client.query('ROLLBACK');
        throw e;
      } finally {
        client.release();
      }
      return reply.code(204).send();
    });

    authed.get('/v1/keys/count', async (req) => {
      const { rows } = await db.query<{ n: string }>('SELECT count(*) AS n FROM one_time_prekeys WHERE account_id = $1', [req.accountId]);
      return { oneTimePreKeys: Number(rows[0]!.n) };
    });

    // Prekey bundle for starting a session. Consumes one one-time prekey if any are left.
    authed.get<{ Params: { username: string } }>('/v1/keys/:username', async (req, reply) => {
      const acc = (await db.query<{ id: string; identity_key: Buffer | null; registration_id: number | null }>(
        'SELECT id, identity_key, registration_id FROM accounts WHERE username = $1', [req.params.username],
      )).rows[0];
      if (!acc?.identity_key) return reply.code(404).send({ error: 'not_found' });
      const [spk, kpk, otk] = await Promise.all([
        db.query('SELECT key_id, public_key, signature FROM signed_prekeys WHERE account_id = $1', [acc.id]),
        db.query('SELECT key_id, public_key, signature FROM kyber_prekeys WHERE account_id = $1', [acc.id]),
        db.query(
          `DELETE FROM one_time_prekeys WHERE (account_id, key_id) = (
             SELECT account_id, key_id FROM one_time_prekeys WHERE account_id = $1 LIMIT 1 FOR UPDATE SKIP LOCKED
           ) RETURNING key_id, public_key`, [acc.id],
        ),
      ]);
      const s = spk.rows[0], k = kpk.rows[0], o = otk.rows[0];
      if (!s || !k) return reply.code(404).send({ error: 'not_found' });
      return {
        accountId: acc.id,
        registrationId: acc.registration_id,
        identityKey: str(acc.identity_key),
        signedPreKey: { keyId: s.key_id, publicKey: str(s.public_key), signature: str(s.signature) },
        kyberPreKey: { keyId: k.key_id, publicKey: str(k.public_key), signature: str(k.signature) },
        oneTimePreKey: o ? { keyId: o.key_id, publicKey: str(o.public_key) } : null,
      };
    });

    // One ciphertext per recipient. Group messages fan out client-side (sender keys).
    authed.post<{ Body: { messages: { to: string; body: string }[] } }>('/v1/messages', {
      schema: {
        body: {
          type: 'object', required: ['messages'],
          properties: {
            messages: {
              type: 'array', minItems: 1, maxItems: 1000,
              items: { type: 'object', required: ['to', 'body'], properties: { to: uuid, body: { ...b64, maxLength: 262144 } } },
            },
          },
        },
      },
    }, async (req, reply) => {
      const msgs = req.body.messages;
      try {
        await db.query(
          `INSERT INTO envelopes (recipient_id, sender_id, body)
           SELECT to_id, $1, body FROM unnest($2::uuid[], $3::bytea[]) AS m(to_id, body)`,
          [req.accountId, msgs.map(m => m.to), msgs.map(m => buf(m.body))],
        );
      } catch (e: any) {
        if (e.code === '23503') return reply.code(404).send({ error: 'unknown_recipient' });
        throw e;
      }
      wake(msgs.map(m => m.to));
      return reply.code(202).send();
    });

    authed.get('/v1/messages', async (req) => {
      const { rows } = await db.query<{ id: string; sender_id: string; body: Buffer; created_at: Date }>(
        'SELECT id, sender_id, body, created_at FROM envelopes WHERE recipient_id = $1 ORDER BY id LIMIT 100', [req.accountId],
      );
      return { messages: rows.map(r => ({ id: r.id, from: r.sender_id, body: str(r.body), sentAt: r.created_at })) };
    });

    // Delivered: delete at once.
    authed.post<{ Body: { ids: string[] } }>('/v1/messages/ack', {
      schema: { body: { type: 'object', required: ['ids'], properties: { ids: { type: 'array', maxItems: 1000, items: { type: 'string', pattern: '^[0-9]+$' } } } } },
    }, async (req, reply) => {
      await db.query('DELETE FROM envelopes WHERE recipient_id = $1 AND id = ANY($2::bigint[])', [req.accountId, req.body.ids]);
      return reply.code(204).send();
    });

    // Media streams to disk, so a big upload never sits in memory. Fastify's bodyLimit does not apply to raw streams.
    authed.addContentTypeParser('application/octet-stream', (_req, payload, done) => done(null, payload));

    authed.post<{ Body: NodeJS.ReadableStream }>('/v1/media', async (req, reply) => {
      if (req.headers['content-type'] !== 'application/octet-stream') return reply.code(415).send({ error: 'expected application/octet-stream' });
      if (Number(req.headers['content-length'] ?? 0) > opts.mediaMaxBytes) return reply.code(413).send({ error: 'too_large' });
      const id = randomUUID();
      const path = join(opts.mediaDir, id);
      let size = 0;
      const limit = new Transform({
        transform(chunk: Buffer, _enc, next) {
          size += chunk.length;
          next(size > opts.mediaMaxBytes ? new Error('too_large') : null, chunk);
        },
      });
      try {
        await pipeline(req.body, limit, createWriteStream(`${path}.part`));
        await rename(`${path}.part`, path);
        await db.query('INSERT INTO media (id, uploader_id, size) VALUES ($1, $2, $3)', [id, req.accountId, size]);
      } catch (e) {
        await unlink(`${path}.part`).catch(() => {});
        await unlink(path).catch(() => {});
        if ((e as Error).message === 'too_large') return reply.code(413).send({ error: 'too_large' });
        throw e;
      }
      return reply.code(201).send({ id });
    });

    authed.get<{ Params: { id: string } }>('/v1/media/:id', { schema: { params: { type: 'object', properties: { id: uuid } } } }, async (req, reply) => {
      const { rows } = await db.query<{ size: string }>('SELECT size FROM media WHERE id = $1', [req.params.id]);
      if (!rows[0]) return reply.code(410).send({ error: 'expired' });
      return reply.type('application/octet-stream').header('content-length', rows[0].size).send(createReadStream(join(opts.mediaDir, req.params.id)));
    });
  });

  return app;
}
