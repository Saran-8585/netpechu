import { rm } from 'node:fs/promises';
import { join } from 'node:path';
import type { Db } from './db.ts';

/** Deletes media and undelivered envelopes older than their retention. */
export async function sweep(db: Db, mediaDir: string, mediaDays: number, envelopeDays: number): Promise<void> {
  const media = await db.query<{ id: string }>(
    "DELETE FROM media WHERE created_at < now() - make_interval(days => $1) RETURNING id", [mediaDays],
  );
  await Promise.all(media.rows.map(r => rm(join(mediaDir, r.id), { force: true })));
  await db.query("DELETE FROM envelopes WHERE created_at < now() - make_interval(days => $1)", [envelopeDays]);
  await db.query('DELETE FROM email_tokens WHERE expires_at < now()');
}
