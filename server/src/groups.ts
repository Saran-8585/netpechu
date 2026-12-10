import type { FastifyInstance } from 'fastify';
import type { Db } from './db.ts';
import { newInviteCode } from './crypto.ts';

const uuid = { type: 'string', format: 'uuid' } as const;
const groupParams = { type: 'object', properties: { id: uuid, accountId: uuid } } as const;

interface Member { accountId: string; username: string; role: 'admin' | 'member' }

/** Users, invites and group membership. Register inside the authenticated scope. */
export function socialRoutes(app: FastifyInstance, db: Db, groupMaxMembers: number) {
  async function members(groupId: string): Promise<Member[]> {
    const { rows } = await db.query<Member>(
      `SELECT m.account_id AS "accountId", a.username, m.role FROM group_members m
       JOIN accounts a ON a.id = m.account_id WHERE m.group_id = $1 ORDER BY m.joined_at`, [groupId],
    );
    return rows;
  }

  async function roleOf(groupId: string, accountId: string): Promise<string | undefined> {
    return (await db.query<{ role: string }>('SELECT role FROM group_members WHERE group_id = $1 AND account_id = $2', [groupId, accountId])).rows[0]?.role;
  }

  app.get<{ Params: { username: string } }>('/v1/users/:username', async (req, reply) => {
    const row = (await db.query('SELECT id, username FROM accounts WHERE username = $1', [req.params.username])).rows[0];
    return row ? { accountId: row.id, username: row.username } : reply.code(404).send({ error: 'not_found' });
  });

  app.get<{ Params: { id: string } }>('/v1/accounts/:id', { schema: { params: { type: 'object', properties: { id: uuid } } } }, async (req, reply) => {
    const row = (await db.query('SELECT id, username FROM accounts WHERE id = $1', [req.params.id])).rows[0];
    return row ? { accountId: row.id, username: row.username } : reply.code(404).send({ error: 'not_found' });
  });

  // Any member can invite friends to the server.
  app.post<{ Body: { uses?: number; days?: number } }>('/v1/invites', {
    schema: { body: { type: 'object', properties: { uses: { type: 'integer', minimum: 1, maximum: 20 }, days: { type: 'integer', minimum: 1, maximum: 30 } } } },
  }, async (req, reply) => {
    const code = newInviteCode();
    await db.query(
      "INSERT INTO invites (code, created_by, max_uses, expires_at) VALUES ($1, $2, $3, now() + make_interval(days => $4))",
      [code, req.accountId, req.body?.uses ?? 1, req.body?.days ?? 7],
    );
    return reply.code(201).send({ code });
  });

  app.post<{ Body: { members: string[] } }>('/v1/groups', {
    schema: { body: { type: 'object', required: ['members'], properties: { members: { type: 'array', maxItems: 1000, items: uuid } } } },
  }, async (req, reply) => {
    const others = [...new Set(req.body.members)].filter(m => m !== req.accountId);
    if (groupMaxMembers && others.length + 1 > groupMaxMembers) return reply.code(422).send({ error: 'too_many_members' });
    const client = await db.connect();
    try {
      await client.query('BEGIN');
      const id = (await client.query<{ id: string }>('INSERT INTO groups DEFAULT VALUES RETURNING id')).rows[0]!.id;
      await client.query("INSERT INTO group_members (group_id, account_id, role) VALUES ($1, $2, 'admin')", [id, req.accountId]);
      await client.query(
        "INSERT INTO group_members (group_id, account_id, role) SELECT $1, unnest($2::uuid[]), 'member'", [id, others],
      );
      await client.query('COMMIT');
      return reply.code(201).send({ groupId: id, members: await members(id) });
    } catch (e: any) {
      await client.query('ROLLBACK');
      if (e.code === '23503') return reply.code(404).send({ error: 'unknown_member' });
      throw e;
    } finally {
      client.release();
    }
  });

  app.get('/v1/groups', async (req) => {
    const { rows } = await db.query<{ group_id: string }>('SELECT group_id FROM group_members WHERE account_id = $1', [req.accountId]);
    return { groups: await Promise.all(rows.map(async r => ({ groupId: r.group_id, members: await members(r.group_id) }))) };
  });

  app.get<{ Params: { id: string } }>('/v1/groups/:id', { schema: { params: groupParams } }, async (req, reply) => {
    if (!(await roleOf(req.params.id, req.accountId))) return reply.code(404).send({ error: 'not_found' });
    return { groupId: req.params.id, members: await members(req.params.id) };
  });

  app.post<{ Params: { id: string }; Body: { accountId: string } }>('/v1/groups/:id/members', {
    schema: { params: groupParams, body: { type: 'object', required: ['accountId'], properties: { accountId: uuid } } },
  }, async (req, reply) => {
    if ((await roleOf(req.params.id, req.accountId)) !== 'admin') return reply.code(403).send({ error: 'admin_only' });
    if (groupMaxMembers && (await members(req.params.id)).length >= groupMaxMembers) return reply.code(422).send({ error: 'too_many_members' });
    try {
      await db.query("INSERT INTO group_members (group_id, account_id, role) VALUES ($1, $2, 'member') ON CONFLICT DO NOTHING", [req.params.id, req.body.accountId]);
    } catch (e: any) {
      if (e.code === '23503') return reply.code(404).send({ error: 'unknown_member' });
      throw e;
    }
    return { groupId: req.params.id, members: await members(req.params.id) };
  });

  app.put<{ Params: { id: string; accountId: string }; Body: { role: 'admin' | 'member' } }>('/v1/groups/:id/members/:accountId', {
    schema: { params: groupParams, body: { type: 'object', required: ['role'], properties: { role: { enum: ['admin', 'member'] } } } },
  }, async (req, reply) => {
    if ((await roleOf(req.params.id, req.accountId)) !== 'admin') return reply.code(403).send({ error: 'admin_only' });
    await db.query('UPDATE group_members SET role = $1 WHERE group_id = $2 AND account_id = $3', [req.body.role, req.params.id, req.params.accountId]);
    await keepAnAdmin(req.params.id);
    return { groupId: req.params.id, members: await members(req.params.id) };
  });

  // Admins remove anyone; anyone can remove themselves (leave).
  app.delete<{ Params: { id: string; accountId: string } }>('/v1/groups/:id/members/:accountId', { schema: { params: groupParams } }, async (req, reply) => {
    const self = req.params.accountId === req.accountId;
    if (!self && (await roleOf(req.params.id, req.accountId)) !== 'admin') return reply.code(403).send({ error: 'admin_only' });
    await db.query('DELETE FROM group_members WHERE group_id = $1 AND account_id = $2', [req.params.id, req.params.accountId]);
    await keepAnAdmin(req.params.id);
    await db.query('DELETE FROM groups WHERE id = $1 AND NOT EXISTS (SELECT 1 FROM group_members WHERE group_id = $1)', [req.params.id]);
    return reply.code(204).send();
  });

  /** A group with members but no admin promotes its longest-standing member. */
  async function keepAnAdmin(groupId: string) {
    await db.query(
      `UPDATE group_members SET role = 'admin' WHERE group_id = $1 AND account_id = (
         SELECT account_id FROM group_members WHERE group_id = $1 ORDER BY joined_at LIMIT 1)
       AND NOT EXISTS (SELECT 1 FROM group_members WHERE group_id = $1 AND role = 'admin')`, [groupId],
    );
  }
}
