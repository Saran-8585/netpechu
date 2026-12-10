import { buildApp } from './app.ts';
import { config } from './config.ts';
import { connect, migrate } from './db.ts';
import { smtpMail } from './mail.ts';
import { fcmPush } from './push.ts';
import { sweep } from './sweep.ts';

const db = connect(config.databaseUrl);
await migrate(db);

const app = await buildApp({
  db,
  mediaDir: config.mediaDir,
  mediaMaxBytes: config.mediaMaxBytes,
  publicUrl: config.publicUrl,
  groupMaxMembers: config.groupMaxMembers,
  mail: config.smtpUrl ? smtpMail(config.smtpUrl, config.smtpFrom) : undefined,
  push: config.fcmServiceAccount ? await fcmPush(config.fcmServiceAccount) : undefined,
  logger: true,
});
app.log.info({ email: !!config.smtpUrl, push: !!config.fcmServiceAccount }, 'optional features');

const runSweep = () =>
  sweep(db, config.mediaDir, config.mediaRetentionDays, config.envelopeRetentionDays)
    .catch(e => app.log.error(e, 'retention sweep failed'));
await runSweep();
setInterval(runSweep, 60 * 60 * 1000).unref();

await app.listen({ host: '0.0.0.0', port: config.port });

for (const sig of ['SIGINT', 'SIGTERM'] as const) {
  process.once(sig, async () => {
    await app.close();
    await db.end();
  });
}
