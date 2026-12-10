import { createSign } from 'node:crypto';
import { readFile } from 'node:fs/promises';

/** Sends a wake-up. Resolves false when the token is dead and should be forgotten. */
export type Push = (fcmToken: string) => Promise<boolean>;

interface ServiceAccount { project_id: string; client_email: string; private_key: string; token_uri?: string }

const b64url = (v: object) => Buffer.from(JSON.stringify(v)).toString('base64url');

/** FCM HTTP v1 sender, authenticated with a Firebase service-account JSON file. */
export async function fcmPush(serviceAccountFile: string, fetchFn: typeof fetch = fetch): Promise<Push> {
  const sa: ServiceAccount = JSON.parse(await readFile(serviceAccountFile, 'utf8'));
  const tokenUri = sa.token_uri ?? 'https://oauth2.googleapis.com/token';
  let access: { token: string; expires: number } | undefined;

  async function accessToken(): Promise<string> {
    const now = Math.floor(Date.now() / 1000);
    if (access && access.expires > now + 60) return access.token;
    const unsigned = `${b64url({ alg: 'RS256', typ: 'JWT' })}.${b64url({
      iss: sa.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging', aud: tokenUri, iat: now, exp: now + 3600,
    })}`;
    const jwt = `${unsigned}.${createSign('RSA-SHA256').update(unsigned).sign(sa.private_key, 'base64url')}`;
    const res = await fetchFn(tokenUri, {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer', assertion: jwt }),
    });
    if (!res.ok) throw new Error(`FCM auth failed: ${res.status}`);
    const json = await res.json() as { access_token: string; expires_in: number };
    access = { token: json.access_token, expires: now + json.expires_in };
    return access.token;
  }

  return async (fcmToken) => {
    const res = await fetchFn(`https://fcm.googleapis.com/v1/projects/${sa.project_id}/messages:send`, {
      method: 'POST',
      headers: { authorization: `Bearer ${await accessToken()}`, 'content-type': 'application/json' },
      // No message content: the app wakes up and fetches ciphertext itself.
      body: JSON.stringify({ message: { token: fcmToken, data: { wake: '1' }, android: { priority: 'high', ttl: '86400s' } } }),
    });
    if (res.ok) return true;
    if (res.status === 404) return false; // UNREGISTERED: app uninstalled or token rotated
    throw new Error(`FCM send failed: ${res.status} ${await res.text()}`);
  };
}
