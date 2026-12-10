import { argon2, createHash, randomBytes, timingSafeEqual } from 'node:crypto';
import { promisify } from 'node:util';

const argon2Async = promisify(argon2);
// OWASP minimum for Argon2id: 19 MiB memory, 2 passes, 1 lane.
const PARAMS = { parallelism: 1, tagLength: 32, memory: 19456, passes: 2 };

/** Returns "argon2id$<salt b64>$<hash b64>". */
export async function hashPassword(password: string): Promise<string> {
  const nonce = randomBytes(16);
  const tag = await argon2Async('argon2id', { ...PARAMS, message: password, nonce });
  return `argon2id$${nonce.toString('base64')}$${tag.toString('base64')}`;
}

export async function verifyPassword(password: string, stored: string): Promise<boolean> {
  const [alg, salt, hash] = stored.split('$');
  if (alg !== 'argon2id' || !salt || !hash) return false;
  const expected = Buffer.from(hash, 'base64');
  const tag = await argon2Async('argon2id', { ...PARAMS, message: password, nonce: Buffer.from(salt, 'base64') });
  return tag.length === expected.length && timingSafeEqual(tag, expected);
}

export function newToken(): string {
  return randomBytes(32).toString('base64url');
}

export function hashToken(token: string): Buffer {
  return createHash('sha256').update(token).digest();
}

export function newInviteCode(): string {
  return randomBytes(9).toString('base64url');
}
