function num(name: string, fallback: number): number {
  const v = process.env[name];
  if (v === undefined || v === '') return fallback;
  const n = Number(v);
  if (!Number.isFinite(n) || n < 0) throw new Error(`${name} must be a non-negative number`);
  return n;
}

export const config = {
  port: num('PORT', 8080),
  databaseUrl: process.env.DATABASE_URL ?? 'postgres://netpechu:netpechu@localhost:5432/netpechu',
  mediaDir: process.env.MEDIA_DIR ?? './data/media',
  mediaMaxBytes: num('MEDIA_MAX_MB', 100) * 1024 * 1024,
  mediaRetentionDays: num('MEDIA_RETENTION_DAYS', 15),
  envelopeRetentionDays: num('ENVELOPE_RETENTION_DAYS', 30),
  groupMaxMembers: num('GROUP_MAX_MEMBERS', 0),
  publicUrl: (process.env.PUBLIC_URL ?? 'http://localhost:8080').replace(/\/$/, ''),
  // Optional. Unset: no email verify or reset by email; admins reset passwords with the CLI.
  smtpUrl: process.env.SMTP_URL || undefined,
  smtpFrom: process.env.SMTP_FROM ?? 'Netpechu <netpechu@localhost>',
  // Optional. Path to a Firebase service-account JSON. Unset: no push, phones poll.
  fcmServiceAccount: process.env.FCM_SERVICE_ACCOUNT_FILE || undefined,
};
