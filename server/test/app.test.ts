// Integration test. Needs a throwaway Postgres: TEST_DATABASE_URL=postgres://... npm test
import { mkdtemp, readdir } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import assert from 'node:assert/strict';
import { buildApp } from '../src/app.ts';
import { connect, migrate, type Db } from '../src/db.ts';
import { sweep } from '../src/sweep.ts';

const url = process.env.TEST_DATABASE_URL;
let db: Db;
let app: Awaited<ReturnType<typeof buildApp>>;
let mediaDir: string;
const mails: { to: string; text: string }[] = [];
const pushes: string[] = [];
const settle = () => new Promise(r => setTimeout(r, 50)); // fire-and-forget mail/push
const linkToken = (text: string) => text.match(/token=([A-Za-z0-9_-]+)/)![1]!;

before(async () => {
  if (!url) return;
  db = connect(url);
  await db.query('DROP SCHEMA public CASCADE; CREATE SCHEMA public');
  await migrate(db);
  mediaDir = await mkdtemp(join(tmpdir(), 'netpechu-media-'));
  app = await buildApp({
    db, mediaDir, mediaMaxBytes: 1024 * 1024, publicUrl: 'https://chat.test',
    mail: async (to, _subject, text) => { mails.push({ to, text }); },
    push: async (token) => { pushes.push(token); return token !== 'dead'; },
  });
});
after(async () => { await app?.close(); await db?.end(); });

const key = (n: number) => Buffer.alloc(33, n).toString('base64');
const keys = (n: number) => ({
  identityKey: key(n), registrationId: n,
  signedPreKey: { keyId: 1, publicKey: key(n), signature: key(n) },
  kyberPreKey: { keyId: 1, publicKey: key(n), signature: key(n) },
  oneTimePreKeys: [{ keyId: 1, publicKey: key(n) }],
});

async function signUp(username: string, invite: string) {
  const res = await app.inject({ method: 'POST', url: '/v1/accounts', payload: { invite, username, email: `${username}@example.com`, password: 'correct horse battery' } });
  return res;
}

test('sign up, key exchange, relay, ack, media expiry', { skip: !url && 'TEST_DATABASE_URL not set' }, async () => {
  await db.query("INSERT INTO invites (code, max_uses) VALUES ('inv', 2)");

  assert.equal((await signUp('nobody', 'wrong')).statusCode, 403);
  const a = (await signUp('divya', 'inv')).json();
  const b = (await signUp('karthik', 'inv')).json();
  assert.equal((await signUp('meena', 'inv')).statusCode, 403, 'invite used up');

  const asA = { authorization: `Bearer ${a.token}` };
  const asB = { authorization: `Bearer ${b.token}` };
  assert.equal((await app.inject({ method: 'GET', url: '/v1/messages' })).statusCode, 401);

  assert.equal((await app.inject({ method: 'PUT', url: '/v1/keys', headers: asB, payload: keys(2) })).statusCode, 204);
  const bundle = (await app.inject({ method: 'GET', url: '/v1/keys/karthik', headers: asA })).json();
  assert.equal(bundle.accountId, b.accountId);
  assert.equal(bundle.oneTimePreKey.keyId, 1);
  const again = (await app.inject({ method: 'GET', url: '/v1/keys/karthik', headers: asA })).json();
  assert.equal(again.oneTimePreKey, null, 'one-time prekey consumed');

  const body = Buffer.from('ciphertext').toString('base64');
  assert.equal((await app.inject({ method: 'POST', url: '/v1/messages', headers: asA, payload: { messages: [{ to: b.accountId, body }] } })).statusCode, 202);
  const inbox = (await app.inject({ method: 'GET', url: '/v1/messages', headers: asB })).json().messages;
  assert.deepEqual(inbox.map((m: any) => [m.from, m.body]), [[a.accountId, body]]);
  await app.inject({ method: 'POST', url: '/v1/messages/ack', headers: asB, payload: { ids: [inbox[0].id] } });
  assert.equal((await app.inject({ method: 'GET', url: '/v1/messages', headers: asB })).json().messages.length, 0);

  const up = await app.inject({ method: 'POST', url: '/v1/media', headers: { ...asA, 'content-type': 'application/octet-stream' }, payload: Buffer.from([1, 2, 3]) });
  assert.equal(up.statusCode, 201);
  const mediaUrl = `/v1/media/${up.json().id}`;
  const big = await app.inject({ method: 'POST', url: '/v1/media', headers: { ...asA, 'content-type': 'application/octet-stream' }, payload: Buffer.alloc(1024 * 1024 + 1) });
  assert.equal(big.statusCode, 413);
  assert.deepEqual((await readdir(mediaDir)).filter(f => f.endsWith('.part')), []);
  assert.deepEqual([...(await app.inject({ method: 'GET', url: mediaUrl, headers: asB })).rawPayload], [1, 2, 3]);
  await db.query("UPDATE media SET created_at = now() - interval '16 days'");
  await sweep(db, mediaDir, 15, 30);
  assert.equal((await app.inject({ method: 'GET', url: mediaUrl, headers: asB })).statusCode, 410);

  const login = await app.inject({ method: 'POST', url: '/v1/sessions', payload: { username: 'divya', password: 'wrong password!' } });
  assert.equal(login.statusCode, 401);
});

test('email verify, password reset, push wake-ups', { skip: !url && 'TEST_DATABASE_URL not set' }, async () => {
  await db.query("INSERT INTO invites (code, max_uses) VALUES ('inv2', 3)");
  mails.length = 0;
  const a = (await signUp('arun', 'inv2')).json();
  const b = (await signUp('meena', 'inv2')).json();
  await settle();
  const asA = { authorization: `Bearer ${a.token}` };

  // Verify link: works once.
  const verifyUrl = `/verify?token=${linkToken(mails.find(m => m.to === 'arun@example.com')!.text)}`;
  assert.match((await app.inject({ method: 'GET', url: verifyUrl })).body, /Email verified/);
  assert.equal((await app.inject({ method: 'GET', url: '/v1/me', headers: asA })).json().emailVerified, true);
  assert.match((await app.inject({ method: 'GET', url: verifyUrl })).body, /Link expired/);

  // Reset: same 202 for unknown email; link sets a new password and logs out old sessions.
  mails.length = 0;
  assert.equal((await app.inject({ method: 'POST', url: '/v1/password-reset', payload: { email: 'nobody@example.com' } })).statusCode, 202);
  assert.equal((await app.inject({ method: 'POST', url: '/v1/password-reset', payload: { email: 'ARUN@example.com' } })).statusCode, 202);
  await settle();
  assert.equal(mails.length, 1);
  const token = linkToken(mails[0]!.text);
  assert.match((await app.inject({ method: 'GET', url: `/reset?token=${token}` })).body, /name="token" value="/);
  const form = (password: string) => ({ method: 'POST' as const, url: '/reset', headers: { 'content-type': 'application/x-www-form-urlencoded' }, payload: new URLSearchParams({ token, password }).toString() });
  assert.equal((await app.inject(form('short'))).statusCode, 400);
  assert.match((await app.inject(form('a brand new password'))).body, /Password changed/);
  assert.equal((await app.inject({ method: 'GET', url: '/v1/me', headers: asA })).statusCode, 401, 'old session gone');
  assert.equal((await app.inject(form('another new password'))).statusCode, 400, 'link is single-use');
  assert.equal((await app.inject({ method: 'POST', url: '/v1/sessions', payload: { username: 'arun', password: 'a brand new password' } })).statusCode, 200);

  // Push: wake-up sent; a dead token is forgotten.
  const asB = { authorization: `Bearer ${b.token}` };
  const login = (await app.inject({ method: 'POST', url: '/v1/sessions', payload: { username: 'arun', password: 'a brand new password' } })).json();
  await app.inject({ method: 'PUT', url: '/v1/push-token', headers: asB, payload: { fcmToken: 'dead' } });
  pushes.length = 0;
  const body = Buffer.from('x').toString('base64');
  await app.inject({ method: 'POST', url: '/v1/messages', headers: { authorization: `Bearer ${login.token}` }, payload: { messages: [{ to: b.accountId, body }] } });
  await settle();
  assert.deepEqual(pushes, ['dead']);
  assert.equal((await db.query('SELECT fcm_token FROM accounts WHERE id = $1', [b.accountId])).rows[0].fcm_token, null);
});

test('groups, user lookup, member invites, live socket', { skip: !url && 'TEST_DATABASE_URL not set' }, async () => {
  await db.query("INSERT INTO invites (code, max_uses) VALUES ('inv3', 3)");
  const [x, y, z] = [(await signUp('xavi', 'inv3')).json(), (await signUp('yasmin', 'inv3')).json(), (await signUp('zara', 'inv3')).json()];
  const as = (u: { token: string }) => ({ authorization: `Bearer ${u.token}` });

  assert.equal((await app.inject({ method: 'GET', url: '/v1/users/yasmin', headers: as(x) })).json().accountId, y.accountId);
  assert.equal((await app.inject({ method: 'GET', url: `/v1/accounts/${z.accountId}`, headers: as(x) })).json().username, 'zara');

  const code = (await app.inject({ method: 'POST', url: '/v1/invites', headers: as(x), payload: { uses: 1 } })).json().code;
  const newbie = await signUp('newbie', code);
  assert.equal(newbie.statusCode, 201);

  const g = (await app.inject({ method: 'POST', url: '/v1/groups', headers: as(x), payload: { members: [y.accountId] } })).json();
  const roles = (r: any) => Object.fromEntries(r.members.map((m: any) => [m.username, m.role]));
  assert.deepEqual(roles(g), { xavi: 'admin', yasmin: 'member' });
  assert.equal((await app.inject({ method: 'POST', url: `/v1/groups/${g.groupId}/members`, headers: as(y), payload: { accountId: z.accountId } })).statusCode, 403, 'members cannot add');
  assert.deepEqual(roles((await app.inject({ method: 'POST', url: `/v1/groups/${g.groupId}/members`, headers: as(x), payload: { accountId: z.accountId } })).json()), { xavi: 'admin', yasmin: 'member', zara: 'member' });
  assert.equal((await app.inject({ method: 'GET', url: `/v1/groups/${g.groupId}`, headers: as(newbie.json()) })).statusCode, 404, 'non-members see nothing');

  // Last admin leaves: the longest-standing member becomes admin.
  assert.equal((await app.inject({ method: 'DELETE', url: `/v1/groups/${g.groupId}/members/${x.accountId}`, headers: as(x) })).statusCode, 204);
  assert.deepEqual(roles((await app.inject({ method: 'GET', url: `/v1/groups/${g.groupId}`, headers: as(y) })).json()), { yasmin: 'admin', zara: 'member' });
  assert.equal((await app.inject({ method: 'GET', url: '/v1/groups', headers: as(z) })).json().groups.length, 1);

  // Live socket gets a nudge instead of a push.
  await app.ready();
  const ws = await app.injectWS('/v1/ws', { headers: as(y) });
  const got = new Promise<string>(r => ws.once('message', (d: Buffer) => r(d.toString())));
  pushes.length = 0;
  await app.inject({ method: 'POST', url: '/v1/messages', headers: as(z), payload: { messages: [{ to: y.accountId, body: 'eA==' }] } });
  assert.equal(await got, '{"type":"new"}');
  assert.deepEqual(pushes, []);
  ws.terminate();
});
