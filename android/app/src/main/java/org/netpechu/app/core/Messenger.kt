package org.netpechu.app.core

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.netpechu.app.crypto.Aead
import org.netpechu.app.crypto.BackupFormat
import org.netpechu.app.crypto.Crypto
import org.netpechu.app.crypto.SignalStore
import org.netpechu.app.crypto.randomBytes
import org.netpechu.app.data.Chat
import org.netpechu.app.data.Db
import org.netpechu.app.data.DbKey
import org.netpechu.app.data.Member
import org.netpechu.app.data.Message
import org.netpechu.app.net.Api
import org.netpechu.app.net.ApiException
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** What the UI needs to know about the signed-in account. */
data class Account(val accountId: String, val username: String, val email: String, val emailVerified: Boolean, val emailEnabled: Boolean)

/**
 * The app's engine: account, Signal sessions, sending, receiving, groups, media and backup.
 * All database and crypto work runs on one serial dispatcher, because libsignal stores are not thread-safe.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Messenger(private val context: Context) {
    private val serial = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dbFile get() = context.getDatabasePath("netpechu.db").also { it.parentFile?.mkdirs() }
    private val mediaDir get() = File(context.filesDir, "media").also { it.mkdirs() }

    private var db = Db(dbFile, DbKey.getOrCreate(context))
    private var crypto = newCrypto()
    private var api: Api? = null

    /** Bumped after every change the UI might show. Screens re-query when it changes. */
    val changes = MutableStateFlow(0L)
    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online
    private val _account = MutableStateFlow<Account?>(null)
    val account: StateFlow<Account?> = _account

    /** Set by the app to show a notification for an incoming message when the app is in the background. */
    var onIncoming: (Chat, Message) -> Unit = { _, _ -> }

    private fun newCrypto() = Crypto(SignalStore(db, ::identityChanged))
    private fun changed() { changes.value++ }
    private val me get() = db.setting("accountId") ?: error("not signed in")

    init {
        loadSaved()
        val token = db.setting("token")
        val server = db.setting("server")
        if (token != null && server != null) {
            api = Api(server, token)
            _account.value = cachedAccount()
        }
    }

    val signedIn get() = api != null
    // Cached: the UI reads these on the main thread, and erase/restore briefly close the database.
    @Volatile var savedServer: String? = null
        private set
    @Volatile var savedUsername: String? = null
        private set
    private fun loadSaved() { savedServer = db.setting("server"); savedUsername = db.setting("username") }

    private fun cachedAccount() = Account(
        db.setting("accountId") ?: "", db.setting("username") ?: "", db.setting("email") ?: "",
        db.setting("emailVerified") == "1", db.setting("emailEnabled") == "1",
    )

    // ---------------------------------------------------------------- account

    suspend fun signUp(server: String, invite: String, username: String, email: String, password: String) = withContext(serial) {
        check(!crypto.store.hasIdentity) { "This phone still holds another account. Log out first." }
        val client = Api(server)
        val res = client.signUp(invite.trim(), username.trim().lowercase(), email.trim(), password)
        finishLogin(client, res, username.trim().lowercase())
    }

    suspend fun logIn(server: String, username: String, password: String) = withContext(serial) {
        val client = Api(server)
        val res = client.logIn(username.trim().lowercase(), password)
        val restoredFor = db.setting("accountId")
        if (crypto.store.hasIdentity && restoredFor != null && restoredFor != res.getString("accountId")) {
            throw IllegalStateException("This phone holds another account's chats. Log out of it first.")
        }
        finishLogin(client, res, username.trim().lowercase())
    }

    private fun finishLogin(client: Api, res: JSONObject, username: String) {
        client.token = res.getString("token")
        // Same identity after a backup restore: re-publish keys. Otherwise this phone is new: fresh identity.
        client.uploadKeys(if (crypto.store.hasIdentity) crypto.keysUpload(100) else crypto.createIdentity(100))
        db.setSetting("server", client.baseUrl)
        db.setSetting("token", client.token)
        db.setSetting("accountId", res.getString("accountId"))
        db.setSetting("username", username)
        loadSaved()
        api = client
        refreshAccount(client)
        changed()
    }

    private fun refreshAccount(client: Api) {
        val me = client.me()
        db.setSetting("email", me.getString("email"))
        db.setSetting("emailVerified", if (me.getBoolean("emailVerified")) "1" else "0")
        db.setSetting("emailEnabled", if (me.getBoolean("emailEnabled")) "1" else "0")
        _account.value = cachedAccount()
    }

    suspend fun refreshAccount() = withContext(serial) { api?.let { refreshAccount(it) } }
    suspend fun resendVerify() = withContext(Dispatchers.IO) { api!!.resendVerify() }
    suspend fun requestReset(server: String, email: String) = withContext(Dispatchers.IO) { Api(server).requestReset(email.trim()) }
    suspend fun createInvite(): String = withContext(Dispatchers.IO) { api!!.createInvite(uses = 1, days = 7) }

    /** Logs out and erases everything on this phone: chats, keys, media. */
    suspend fun logOutAndErase() = withContext(serial) {
        runCatching { api?.logOut() }
        stopLive()
        api = null
        _account.value = null
        db.close()
        context.deleteDatabase("netpechu.db")
        mediaDir.deleteRecursively()
        DbKey.clear(context)
        db = Db(dbFile, DbKey.getOrCreate(context))
        loadSaved()
        crypto = newCrypto()
        changed()
    }

    suspend fun setPushToken(token: String?) = withContext(Dispatchers.IO) { runCatching { api?.setPushToken(token) } }

    // ---------------------------------------------------------------- backup

    suspend fun writeBackup(passphrase: CharArray): ByteArray = withContext(serial) {
        BackupFormat.write(passphrase, mapOf("db" to dbFile.readBytes(), "dbKey" to DbKey.getOrCreate(context)))
    }

    /** Replaces this phone's (empty) data with a backup. The person then logs in with their password. */
    suspend fun restoreBackup(file: ByteArray, passphrase: CharArray) = withContext(serial) {
        check(api == null) { "Log out before restoring a backup." }
        val entries = BackupFormat.read(passphrase, file)
        db.close()
        dbFile.writeBytes(entries.getValue("db"))
        DbKey.set(context, entries.getValue("dbKey"))
        db = Db(dbFile, entries.getValue("dbKey"))
        db.setSetting("token", null) // log in again on this phone
        loadSaved()
        crypto = newCrypto()
        changed()
    }

    // ---------------------------------------------------------------- reading

    suspend fun chats() = withContext(serial) { db.chats() }
    suspend fun chat(id: String) = withContext(serial) { db.chat(id) }
    suspend fun messages(chatId: String) = withContext(serial) { db.messages(chatId) }
    suspend fun members(groupId: String) = withContext(serial) { db.members(groupId) }
    suspend fun isVerified(accountId: String) = withContext(serial) { db.isVerified(accountId) }
    suspend fun safetyCode(accountId: String) = withContext(serial) { crypto.safetyCode(me, accountId) }

    /** Marks a chat read and tells senders. */
    suspend fun openChat(chatId: String) = withContext(serial) {
        val unread = db.unreadIncoming(chatId)
        db.markRead(chatId)
        if (unread.isNotEmpty()) {
            db.markIncomingRead(unread.map { it.first })
            unread.groupBy({ it.second }, { it.first }).forEach { (sender, ids) -> sendReceipt(sender, ids, "read") }
        }
        changed()
    }

    // ---------------------------------------------------------------- verification

    suspend fun verifyScan(accountId: String, scanned: String): Boolean = withContext(serial) {
        crypto.scannedMatches(me, accountId, scanned).also { ok ->
            if (ok) { db.setVerified(accountId, true); db.setKeyChanged(accountId, false); changed() }
        }
    }

    suspend fun dismissKeyChange(chatId: String) = withContext(serial) { db.setKeyChanged(chatId, false); changed() }

    private fun identityChanged(accountId: String) {
        val name = db.username(accountId) ?: "Contact"
        db.setVerified(accountId, false)
        if (db.chat(accountId) != null) {
            db.setKeyChanged(accountId, true)
            system(accountId, "$name's key changed at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())}")
        }
    }

    // ---------------------------------------------------------------- chats and groups

    /** Opens (or creates) the 1-to-1 chat with a username. Returns the chat id (their account id). */
    suspend fun startChat(username: String): String = withContext(serial) {
        val user = api!!.user(username.trim().lowercase())
        val id = user.getString("accountId")
        require(id != me) { "That's you." }
        db.saveContact(id, user.getString("username"))
        db.ensureChat(id, "direct", user.getString("username"))
        changed()
        id
    }

    suspend fun createGroup(name: String, usernames: List<String>): String = withContext(serial) {
        val ids = usernames.map { api!!.user(it.trim().lowercase()).getString("accountId") }
        val res = api!!.createGroup(ids)
        val groupId = res.getString("groupId")
        db.upsertChat(groupId, "group", name.trim())
        db.setMembers(groupId, parseMembers(res))
        groupEvent(groupId, "created", null)
        groupId
    }

    suspend fun renameGroup(groupId: String, name: String) = withContext(serial) {
        db.upsertChat(groupId, "group", name.trim())
        groupEvent(groupId, "renamed", null)
    }

    suspend fun addMember(groupId: String, username: String) = withContext(serial) {
        val user = api!!.user(username.trim().lowercase())
        db.setMembers(groupId, parseMembers(api!!.addMember(groupId, user.getString("accountId"))))
        groupEvent(groupId, "added", user.getString("accountId"))
    }

    suspend fun removeMember(groupId: String, accountId: String) = withContext(serial) {
        api!!.removeMember(groupId, accountId)
        val before = db.members(groupId)
        db.setMembers(groupId, parseMembers(api!!.group(groupId)))
        groupEvent(groupId, "removed", accountId, extraRecipients = before.filter { it.accountId == accountId })
    }

    suspend fun setRole(groupId: String, accountId: String, admin: Boolean) = withContext(serial) {
        db.setMembers(groupId, parseMembers(api!!.setRole(groupId, accountId, if (admin) "admin" else "member")))
        groupEvent(groupId, if (admin) "promoted" else "demoted", accountId)
    }

    suspend fun leaveGroup(groupId: String) = withContext(serial) {
        groupEvent(groupId, "left", me)
        api!!.removeMember(groupId, me)
        db.deleteChat(groupId)
        changed()
    }

    private fun parseMembers(res: JSONObject): List<Member> {
        val arr = res.getJSONArray("members")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { Member(it.getString("accountId"), it.getString("username"), it.getString("role")) }
    }

    private fun groupEvent(groupId: String, type: String, who: String?, extraRecipients: List<Member> = emptyList()) {
        val whoName = who?.let { db.username(it) ?: if (it == me) db.setting("username") else null }
        val content = content("group", groupId).put("event", JSONObject().put("type", type).put("who", who).put("whoName", whoName))
        system(groupId, eventText(type, db.setting("username") ?: "You", whoName, mine = true))
        runCatching { deliver(groupId, content, extraRecipients) }.onFailure { Log.w(TAG, "group event not delivered", it) }
    }

    private fun eventText(type: String, actor: String, whoName: String?, mine: Boolean): String {
        val a = if (mine) "You" else actor
        return when (type) {
            "created" -> "$a made this group. Messages are end-to-end encrypted."
            "renamed" -> "$a renamed the group."
            "added" -> "$a added $whoName."
            "removed" -> "$a removed $whoName. New messages are hidden from them."
            "left" -> "$actor left. New messages are hidden from them."
            "promoted" -> "$a made $whoName an admin."
            "demoted" -> "$whoName is no longer an admin."
            else -> "Group updated."
        }
    }

    // ---------------------------------------------------------------- sending

    private fun content(kind: String, groupId: String?) = JSONObject()
        .put("v", 1).put("id", UUID.randomUUID().toString()).put("at", System.currentTimeMillis()).put("kind", kind)
        .apply { if (groupId != null) put("group", groupId).put("groupName", db.chat(groupId)?.title) }

    suspend fun sendText(chatId: String, text: String) = withContext(serial) {
        val chat = db.chat(chatId) ?: return@withContext
        val c = content("text", chatId.takeIf { chat.isGroup }).put("text", text.trim())
        db.addMessage(Message(c.getString("id"), chatId, me, "You", true, "text", text.trim(), null, "sending", c.getLong("at")), text.trim())
        changed()
        trySend(chatId, c)
    }

    /** Encrypts the file on the phone, uploads the ciphertext, then sends the key inside the E2E message. */
    suspend fun sendMedia(chatId: String, uri: Uri, mime: String, name: String, durationMs: Long = 0) {
        val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
        sendMediaBytes(chatId, bytes, mime, name, durationMs)
    }

    suspend fun sendMediaBytes(chatId: String, bytes: ByteArray, mime: String, name: String, durationMs: Long = 0) {
        val key = randomBytes(32)
        val (msgId, groupId) = withContext(serial) {
            val chat = db.chat(chatId) ?: return@withContext null
            val id = UUID.randomUUID().toString()
            File(mediaDir, id).writeBytes(bytes)
            val media = JSONObject().put("mime", mime).put("name", name).put("size", bytes.size).put("dur", durationMs).put("uploading", true)
            db.addMessage(Message(id, chatId, me, "You", true, "media", "", media.toString(), "sending", System.currentTimeMillis()), preview(mime))
            changed()
            id to chatId.takeIf { chat.isGroup }
        } ?: return
        // Upload outside the serial lane so receiving isn't blocked by a big file.
        val mediaId = runCatching { withContext(Dispatchers.IO) { api!!.uploadMedia(Aead.seal(key, bytes)) } }.getOrElse {
            withContext(serial) { db.setStatus(msgId, "failed"); changed() }
            return
        }
        withContext(serial) {
            val media = JSONObject().put("id", mediaId).put("key", Base64.encodeToString(key, Base64.NO_WRAP))
                .put("mime", mime).put("name", name).put("size", bytes.size).put("dur", durationMs)
            db.setMedia(msgId, media.toString())
            val c = content("media", groupId).put("id", msgId).put("media", media)
            trySend(chatId, c)
        }
    }

    private fun preview(mime: String) = when {
        mime.startsWith("image/") -> "Photo"
        mime.startsWith("audio/") -> "Voice message"
        else -> "File"
    }

    private fun trySend(chatId: String, c: JSONObject) {
        val id = c.getString("id")
        runCatching { deliver(chatId, c) }
            .onSuccess { db.setStatus(id, "sent") }
            .onFailure { Log.w(TAG, "send failed, will retry", it); db.setStatus(id, "failed") }
        changed()
    }

    /** Encrypts [c] separately for every recipient (pairwise sessions) and sends one request. */
    private fun deliver(chatId: String, c: JSONObject, extraRecipients: List<Member> = emptyList()) {
        val chat = db.chat(chatId)
        val recipients = if (chat?.isGroup == true || c.has("group")) {
            (db.members(chatId) + extraRecipients).map { it.accountId }.distinct().filter { it != me }
        } else listOf(chatId)
        if (recipients.isEmpty()) return
        val plain = c.toString().toByteArray()
        api!!.send(recipients.map { to ->
            ensureSession(to)
            to to Base64.encodeToString(crypto.encrypt(to, plain), Base64.NO_WRAP)
        })
    }

    // shortcut: pairwise fan-out costs one encryption per member; switch groups to sender keys past ~100 members.
    private fun ensureSession(accountId: String) {
        if (crypto.hasSession(accountId)) return
        val username = db.username(accountId) ?: api!!.account(accountId).getString("username").also { db.saveContact(accountId, it) }
        crypto.startSession(api!!.bundle(username))
    }

    private fun sendReceipt(to: String, ids: List<String>, status: String) {
        val c = content("receipt", null).put("receipt", JSONObject().put("status", status).put("ids", JSONArray(ids)))
        runCatching { ensureSession(to); api!!.send(listOf(to to Base64.encodeToString(crypto.encrypt(to, c.toString().toByteArray()), Base64.NO_WRAP))) }
    }

    /** Resends my messages that never reached the server (offline queue). */
    private fun retryPending() {
        for (chat in db.chats()) for (m in db.messages(chat.id)) {
            if (!m.mine || m.status !in setOf("sending", "failed")) continue
            val group = chat.id.takeIf { chat.isGroup }
            val c = when (m.kind) {
                "text" -> content("text", group).put("id", m.id).put("text", m.text)
                "media" -> JSONObject(m.media ?: continue).takeIf { it.has("id") }?.let { content("media", group).put("id", m.id).put("media", it) } ?: continue
                else -> continue
            }
            c.put("at", m.at)
            runCatching { deliver(chat.id, c) }.onSuccess { db.setStatus(m.id, "sent") }
        }
        changed()
    }

    // ---------------------------------------------------------------- receiving

    /** Fetches, decrypts and stores everything waiting on the server. Safe to call often. */
    suspend fun fetch() = withContext(serial) {
        val client = api ?: return@withContext
        while (true) {
            val batch = client.inbox()
            if (batch.length() == 0) break
            val ids = mutableListOf<String>()
            val delivered = mutableMapOf<String, MutableList<String>>()
            for (i in 0 until batch.length()) {
                val env = batch.getJSONObject(i)
                val from = env.getString("from")
                runCatching {
                    val c = JSONObject(String(crypto.decrypt(from, Base64.decode(env.getString("body"), Base64.NO_WRAP))))
                    handle(from, c)?.let { delivered.getOrPut(from) { mutableListOf() } += it }
                }.onFailure {
                    Log.w(TAG, "could not decrypt", it)
                    db.ensureChat(from, "direct", db.username(from) ?: "Unknown")
                    system(from, "A message couldn't be decrypted.")
                }
                ids += env.getString("id")
            }
            client.ack(ids)
            delivered.forEach { (sender, msgIds) -> sendReceipt(sender, msgIds, "delivered") }
            changed()
        }
        runCatching { if (client.preKeyCount() < 20) client.uploadKeys(crypto.keysUpload(100)) }
    }

    /** Stores one decrypted message. Returns its id if a delivery receipt is due. */
    private fun handle(from: String, c: JSONObject): String? {
        val senderName = db.username(from) ?: runCatching { api!!.account(from).getString("username") }.getOrDefault("Unknown").also { db.saveContact(from, it) }
        val groupId = c.optString("group").ifEmpty { null }
        val chatId = groupId ?: from
        when (c.getString("kind")) {
            "receipt" -> {
                val r = c.getJSONObject("receipt")
                val ids = r.getJSONArray("ids")
                for (i in 0 until ids.length()) db.setStatus(ids.getString(i), r.getString("status"))
                return null
            }
            "group" -> {
                val event = c.getJSONObject("event")
                syncGroup(groupId ?: return null, c.optString("groupName"))
                val type = event.getString("type")
                val who = event.optString("who").ifEmpty { null }
                if ((type == "removed" && who == me)) {
                    system(groupId, "$senderName removed you from this group.")
                } else {
                    system(groupId, eventText(type, senderName, event.optString("whoName").ifEmpty { null }, mine = false))
                }
                return null
            }
        }
        if (groupId != null) syncGroup(groupId, c.optString("groupName")) else db.ensureChat(from, "direct", senderName)
        val kind = c.getString("kind")
        val text = c.optString("text")
        val media = c.optJSONObject("media")?.toString()
        val msg = Message(c.getString("id"), chatId, from, senderName, false, kind, text, media, "received", c.optLong("at", System.currentTimeMillis()))
        db.addMessage(msg, if (kind == "media") preview(c.getJSONObject("media").optString("mime")) else text)
        db.chat(chatId)?.let { onIncoming(it, msg) }
        return msg.id
    }

    /** Makes sure a group exists locally with fresh membership and the latest name. */
    private fun syncGroup(groupId: String, name: String) {
        val existing = db.chat(groupId)
        if (existing == null || name.isNotEmpty() && name != existing.title) db.upsertChat(groupId, "group", name.ifEmpty { existing?.title ?: "Group" })
        runCatching { db.setMembers(groupId, parseMembers(api!!.group(groupId))) }
    }

    private fun system(chatId: String, text: String) {
        db.addMessage(Message(UUID.randomUUID().toString(), chatId, "", "", false, "system", text, null, "read", System.currentTimeMillis()), text)
    }

    // ---------------------------------------------------------------- media files

    /** Decrypted media for a message, downloading it once. Null if it expired on the server. */
    suspend fun mediaFile(messageId: String): File? {
        val local = File(mediaDir, messageId)
        if (local.exists()) return local
        val m = withContext(serial) { db.message(messageId) } ?: return null
        val media = JSONObject(m.media ?: return null)
        if (media.optBoolean("expired") || !media.has("id")) return null
        val sealed = withContext(Dispatchers.IO) { api!!.downloadMedia(media.getString("id")) }
        if (sealed == null) {
            withContext(serial) { db.setMedia(messageId, media.put("expired", true).toString()); changed() }
            return null
        }
        withContext(Dispatchers.IO) { local.writeBytes(Aead.open(Base64.decode(media.getString("key"), Base64.NO_WRAP), sealed)) }
        return local
    }

    // ---------------------------------------------------------------- live connection

    private var socket: WebSocket? = null
    private var liveJob: Job? = null

    /** While the app is open: keep a socket, fetch on every nudge, resend the offline queue on reconnect. */
    fun startLive() {
        if (liveJob?.isActive == true || api == null) return
        liveJob = scope.launch {
            var backoff = 1_000L
            while (api != null) {
                val closed = kotlinx.coroutines.CompletableDeferred<Unit>()
                socket = api!!.openSocket(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        _online.value = true
                        backoff = 1_000L
                        scope.launch { runCatching { fetch(); withContext(serial) { retryPending() } } }
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) { scope.launch { runCatching { fetch() } } }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed.complete(Unit) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (response?.code == 401) scope.launch { withContext(serial) { api = null; db.setSetting("token", null); _account.value = null; changed() } }
                        closed.complete(Unit)
                    }
                })
                closed.await()
                _online.value = false
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000)
            }
        }
    }

    fun stopLive() {
        liveJob?.cancel()
        socket?.close(1000, null)
        socket = null
        _online.value = false
    }

    companion object {
        private const val TAG = "Messenger"
        fun friendly(e: Throwable): String = when {
            e is ApiException && e.error == "invalid_invite" -> "That invite code is wrong, used up or expired."
            e is ApiException && e.error == "taken" -> "That username or email is already taken."
            e is ApiException && e.error == "bad_credentials" -> "Wrong username or password."
            e is ApiException && e.error == "not_found" -> "No one with that username."
            e is ApiException && e.error == "email_disabled" -> "This server doesn't send email. Ask the person who runs it to reset your password."
            e is ApiException && e.error == "admin_only" -> "Only group admins can do that."
            e is ApiException && e.status == 429 -> "Too many tries. Wait a minute and try again."
            e is ApiException && e.status == 400 -> "Check what you typed and try again."
            e is javax.crypto.AEADBadTagException -> "Wrong passphrase, or the backup file is damaged."
            e is java.net.UnknownHostException -> "Can't find that server. Check the address."
            e is java.io.IOException -> "Can't reach the server. Check your connection."
            else -> e.message ?: "Something went wrong."
        }
    }
}
