import { parseArgs } from 'node:util';
import { config } from './config.ts';
import { hashPassword, newInviteCode } from './crypto.ts';
import { connect, migrate } from './db.ts';

const usage = `Usage:
  npm run cli -- invite [--uses N] [--days N]      Create an invite code
  npm run cli -- reset-password <username>         Set a new random password and print it`;

const { values, positionals } = parseArgs({
  allowPositionals: true,
  options: { uses: { type: 'string', default: '1' }, days: { type: 'string', default: '7' } },
});

const db = connect(config.databaseUrl);
try {
  await migrate(db);
  const [cmd, arg] = positionals;
  if (cmd === 'invite') {
    const code = newInviteCode();
    await db.query(
      "INSERT INTO invites (code, max_uses, expires_at) VALUES ($1, $2, now() + make_interval(days => $3))",
      [code, Number(values.uses), Number(values.days)],
    );
    console.log(code);
  } else if (cmd === 'reset-password' && arg) {
    const password = newInviteCode() + newInviteCode();
    const res = await db.query('UPDATE accounts SET password_hash = $1 WHERE username = $2 RETURNING id', [await hashPassword(password), arg]);
    if (res.rowCount === 0) throw new Error(`no account named ${arg}`);
    await db.query('DELETE FROM sessions WHERE account_id = $1', [res.rows[0].id]);
    console.log(password);
  } else {
    console.error(usage);
    process.exitCode = 2;
  }
} finally {
  await db.end();
}
