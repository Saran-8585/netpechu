package org.netpechu.app.data

import android.content.ContentValues
import android.database.Cursor
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.netpechu.app.crypto.Kv
import java.io.File

data class Chat(
    val id: String, val kind: String, val title: String, val updatedAt: Long,
    val unread: Int, val preview: String, val keyChanged: Boolean,
) { val isGroup get() = kind == "group" }

data class Message(
    val id: String, val chatId: String, val senderId: String, val senderName: String, val mine: Boolean,
    val kind: String, val text: String, val media: String?, val status: String, val at: Long,
)

data class Member(val accountId: String, val username: String, val role: String)

/** Everything on the phone lives in one SQLCipher database: Signal keys and sessions, chats, messages. */
class Db(file: File, key: ByteArray) : Kv {
    init { System.loadLibrary("sqlcipher") }

    val db: SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.path, key, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, null, null,
    )

    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS kv (ns TEXT NOT NULL, k TEXT NOT NULL, v BLOB NOT NULL, PRIMARY KEY (ns, k))")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS chats (id TEXT PRIMARY KEY, kind TEXT NOT NULL, title TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL, unread INTEGER NOT NULL DEFAULT 0, preview TEXT NOT NULL DEFAULT '', key_changed INTEGER NOT NULL DEFAULT 0)",
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS messages (id TEXT PRIMARY KEY, chat_id TEXT NOT NULL, sender_id TEXT NOT NULL, sender_name TEXT NOT NULL, " +
                "mine INTEGER NOT NULL, kind TEXT NOT NULL, text TEXT NOT NULL, media TEXT, status TEXT NOT NULL, at INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS messages_chat ON messages (chat_id, at)")
        db.execSQL("CREATE TABLE IF NOT EXISTS contacts (account_id TEXT PRIMARY KEY, username TEXT NOT NULL, verified INTEGER NOT NULL DEFAULT 0)")
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS group_members (group_id TEXT NOT NULL, account_id TEXT NOT NULL, username TEXT NOT NULL, " +
                "role TEXT NOT NULL, PRIMARY KEY (group_id, account_id))",
        )
    }

    fun close() = db.close()

    inline fun <T> tx(block: () -> T): T {
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    private inline fun <T> query(sql: String, vararg args: Any?, row: (Cursor) -> T): List<T> =
        // Spread: SQLCipher's rawQuery takes Java varargs; passing the array whole binds it as one argument.
        db.rawQuery(sql, *args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

    // --- Kv (Signal store and app settings) ---
    override fun get(ns: String, key: String) = query("SELECT v FROM kv WHERE ns = ? AND k = ?", ns, key) { it.getBlob(0) }.firstOrNull()
    override fun put(ns: String, key: String, value: ByteArray) {
        db.insertWithOnConflict("kv", null, ContentValues().apply { put("ns", ns); put("k", key); put("v", value) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    override fun delete(ns: String, key: String) { db.delete("kv", "ns = ? AND k = ?", arrayOf(ns, key)) }
    override fun list(ns: String) = query("SELECT k, v FROM kv WHERE ns = ? ORDER BY k", ns) { it.getString(0) to it.getBlob(1) }

    fun setting(key: String): String? = get("app", key)?.decodeToString()
    fun setSetting(key: String, value: String?) = if (value == null) delete("app", key) else put("app", key, value.encodeToByteArray())

    // --- Chats ---
    private fun chat(c: Cursor) = Chat(c.getString(0), c.getString(1), c.getString(2), c.getLong(3), c.getInt(4), c.getString(5), c.getInt(6) == 1)
    private val chatCols = "id, kind, title, updated_at, unread, preview, key_changed"

    fun chats() = query("SELECT $chatCols FROM chats ORDER BY updated_at DESC", row = ::chat)
    fun chat(id: String) = query("SELECT $chatCols FROM chats WHERE id = ?", id, row = ::chat).firstOrNull()

    fun upsertChat(id: String, kind: String, title: String) {
        db.execSQL(
            "INSERT INTO chats (id, kind, title, updated_at) VALUES (?, ?, ?, ?) ON CONFLICT(id) DO UPDATE SET title = excluded.title",
            arrayOf<Any?>(id, kind, title, System.currentTimeMillis()),
        )
    }

    fun ensureChat(id: String, kind: String, title: String) =
        db.execSQL("INSERT OR IGNORE INTO chats (id, kind, title, updated_at) VALUES (?, ?, ?, ?)", arrayOf<Any?>(id, kind, title, System.currentTimeMillis()))

    fun deleteChat(id: String) = tx {
        db.delete("messages", "chat_id = ?", arrayOf(id))
        db.delete("chats", "id = ?", arrayOf(id))
        db.delete("group_members", "group_id = ?", arrayOf(id))
    }

    fun markRead(chatId: String) = db.execSQL("UPDATE chats SET unread = 0 WHERE id = ?", arrayOf(chatId))
    fun setKeyChanged(chatId: String, changed: Boolean) = db.execSQL("UPDATE chats SET key_changed = ? WHERE id = ?", arrayOf<Any?>(if (changed) 1 else 0, chatId))

    // --- Messages ---
    private fun message(c: Cursor) = Message(
        c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4) == 1,
        c.getString(5), c.getString(6), c.getString(7), c.getString(8), c.getLong(9),
    )
    private val msgCols = "id, chat_id, sender_id, sender_name, mine, kind, text, media, status, at"

    fun messages(chatId: String) = query("SELECT $msgCols FROM messages WHERE chat_id = ? ORDER BY at", chatId, row = ::message)
    fun message(id: String) = query("SELECT $msgCols FROM messages WHERE id = ?", id, row = ::message).firstOrNull()

    /** Inserts a message (ignored if its id exists) and bumps its chat's preview, time and unread count. */
    fun addMessage(m: Message, preview: String) = tx {
        val values = ContentValues().apply {
            put("id", m.id); put("chat_id", m.chatId); put("sender_id", m.senderId); put("sender_name", m.senderName)
            put("mine", if (m.mine) 1 else 0); put("kind", m.kind); put("text", m.text); put("media", m.media)
            put("status", m.status); put("at", m.at)
        }
        if (db.insertWithOnConflict("messages", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
            db.execSQL(
                "UPDATE chats SET preview = ?, updated_at = ?, unread = unread + ? WHERE id = ?",
                arrayOf<Any?>(preview, m.at, if (m.mine || m.kind == "system") 0 else 1, m.chatId),
            )
        }
    }

    /** Status only moves forward: sending → sent → delivered → read. "failed" replaces sending. */
    fun setStatus(id: String, status: String) {
        val order = listOf("failed", "sending", "sent", "delivered", "read")
        val current = message(id)?.status ?: return
        if (status == "failed" || order.indexOf(status) > order.indexOf(current)) {
            db.execSQL("UPDATE messages SET status = ? WHERE id = ?", arrayOf(status, id))
        }
    }

    fun setMedia(id: String, media: String) = db.execSQL("UPDATE messages SET media = ? WHERE id = ?", arrayOf(media, id))
    fun unreadIncoming(chatId: String) =
        query("SELECT id, sender_id FROM messages WHERE chat_id = ? AND mine = 0 AND kind != 'system' AND status != 'read'", chatId) { it.getString(0) to it.getString(1) }
    fun markIncomingRead(ids: List<String>) = ids.forEach { db.execSQL("UPDATE messages SET status = 'read' WHERE id = ?", arrayOf(it)) }

    // --- Contacts ---
    fun saveContact(accountId: String, username: String) =
        db.execSQL("INSERT INTO contacts (account_id, username) VALUES (?, ?) ON CONFLICT(account_id) DO UPDATE SET username = excluded.username", arrayOf(accountId, username))
    fun username(accountId: String) = query("SELECT username FROM contacts WHERE account_id = ?", accountId) { it.getString(0) }.firstOrNull()
    fun isVerified(accountId: String) = query("SELECT verified FROM contacts WHERE account_id = ?", accountId) { it.getInt(0) == 1 }.firstOrNull() ?: false
    fun setVerified(accountId: String, verified: Boolean) = db.execSQL("UPDATE contacts SET verified = ? WHERE account_id = ?", arrayOf<Any?>(if (verified) 1 else 0, accountId))

    // --- Groups ---
    fun members(groupId: String) = query("SELECT account_id, username, role FROM group_members WHERE group_id = ? ORDER BY username", groupId) {
        Member(it.getString(0), it.getString(1), it.getString(2))
    }

    fun setMembers(groupId: String, members: List<Member>) = tx {
        db.delete("group_members", "group_id = ?", arrayOf(groupId))
        for (m in members) {
            db.execSQL("INSERT INTO group_members (group_id, account_id, username, role) VALUES (?, ?, ?, ?)", arrayOf(groupId, m.accountId, m.username, m.role))
            saveContact(m.accountId, m.username)
        }
    }
}
