import { generateKeyPairSync, createVerify } from 'node:crypto';
import { writeFile, mkdtemp } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fcmPush } from '../src/push.ts';

test('FCM sender signs a valid JWT, caches the token, reports dead tokens', async () => {
  const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const file = join(await mkdtemp(join(tmpdir(), 'fcm-')), 'sa.json');
  await writeFile(file, JSON.stringify({
    project_id: 'proj', client_email: 'svc@proj.iam', private_key: privateKey.export({ type: 'pkcs8', format: 'pem' }),
  }));

  const calls: { url: string; init: RequestInit }[] = [];
  const fakeFetch = (async (url: string, init: RequestInit) => {
    calls.push({ url, init });
    if (url.includes('oauth2')) return Response.json({ access_token: 'AT', expires_in: 3600 });
    const { message } = JSON.parse(init.body as string);
    return new Response('{}', { status: message.token === 'gone' ? 404 : 200 });
  }) as typeof fetch;

  const push = await fcmPush(file, fakeFetch);
  assert.equal(await push('live'), true);
  assert.equal(await push('gone'), false);

  const authCalls = calls.filter(c => c.url.includes('oauth2'));
  assert.equal(authCalls.length, 1, 'access token cached');
  const jwt = new URLSearchParams(authCalls[0]!.init.body as URLSearchParams).get('assertion')!;
  const [h, p, sig] = jwt.split('.');
  assert.ok(createVerify('RSA-SHA256').update(`${h}.${p}`).verify(publicKey, sig!, 'base64url'));
  assert.equal(JSON.parse(Buffer.from(p!, 'base64url').toString()).iss, 'svc@proj.iam');

  const send = calls.find(c => c.url.endsWith('/projects/proj/messages:send'))!;
  assert.equal((send.init.headers as Record<string, string>).authorization, 'Bearer AT');
  assert.deepEqual(JSON.parse(send.init.body as string).message.data, { wake: '1' });
});
