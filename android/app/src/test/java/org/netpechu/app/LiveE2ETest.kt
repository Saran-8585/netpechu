package org.netpechu.app

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.netpechu.app.crypto.Aead
import org.netpechu.app.crypto.Crypto
import org.netpechu.app.crypto.MemoryKv
import org.netpechu.app.crypto.SignalStore
import org.netpechu.app.crypto.randomBytes
import org.netpechu.app.net.Api
import java.util.Base64
import java.util.UUID

/**
 * Three scripted clients talk through a real server: the app's own Api and Crypto, no UI.
 *   NETPECHU_E2E_SERVER=http://localhost:8080 NETPECHU_E2E_INVITE=<code with 3+ uses> ./gradlew :app:testDebugUnitTest --tests '*LiveE2E*'
 * Skipped when the variables are unset, so the normal unit-test run stays offline. The nightly workflow sets them.
 */
class LiveE2ETest {
    private val b64e = Base64.getEncoder()
    private val b64d = Base64.getDecoder()

    private inner class Client(server: String, invite: String) {
        val api = Api(server)
        val crypto = Crypto(SignalStore(MemoryKv()))
        val username = "e2e_" + UUID.randomUUID().toString().take(8)
        val id: String

        init {
            val res = api.signUp(invite, username, "$username@example.com", "e2e password 123")
            api.token = res.getString("token")
            api.uploadKeys(crypto.createIdentity(5))
            id = res.getString("accountId")
        }

        fun send(to: Client, content: JSONObject) {
            if (!crypto.hasSession(to.id)) crypto.startSession(api.bundle(to.username))
            api.send(listOf(to.id to b64e.encodeToString(crypto.encrypt(to.id, content.toString().toByteArray()))))
        }

        /** Waits for exactly one envelope, decrypts it, acks it. Also checks the server only ever held ciphertext. */
        fun receiveOne(plainMustNotAppear: String? = null): Pair<String, JSONObject> {
            repeat(50) {
                val inbox = api.inbox()
                if (inbox.length() > 0) {
                    assertEquals(1, inbox.length())
                    val env = inbox.getJSONObject(0)
                    val body = b64d.decode(env.getString("body"))
                    if (plainMustNotAppear != null) assertFalse(String(body, Charsets.ISO_8859_1).contains(plainMustNotAppear))
                    val content = JSONObject(String(crypto.decrypt(env.getString("from"), body)))
                    api.ack(listOf(env.getString("id")))
                    return env.getString("from") to content
                }
                Thread.sleep(200)
            }
            error("$username got nothing")
        }
    }

    private fun text(t: String) = JSONObject().put("v", 1).put("id", UUID.randomUUID().toString()).put("kind", "text").put("text", t)

    @Test
    fun directGroupAndMedia() {
        val server = System.getenv("NETPECHU_E2E_SERVER")
        val invite = System.getenv("NETPECHU_E2E_INVITE")
        assumeTrue("set NETPECHU_E2E_SERVER and NETPECHU_E2E_INVITE to run", server != null && invite != null)
        val a = Client(server!!, invite!!)
        val b = Client(server, invite)
        val c = Client(server, invite)

        // Direct: first message sets up the session (PQXDH prekey message), reply goes the other way.
        a.send(b, text("வணக்கம் நண்பா"))
        val (from, hello) = b.receiveOne(plainMustNotAppear = "நண்பா")
        assertEquals(a.id, from)
        assertEquals("வணக்கம் நண்பா", hello.getString("text"))
        b.send(a, text("hi back"))
        assertEquals("hi back", a.receiveOne("hi back").second.getString("text"))

        // Media: server stores an opaque blob; the key rides inside the E2E message.
        val photo = randomBytes(50_000)
        val key = randomBytes(32)
        val mediaId = a.api.uploadMedia(Aead.seal(key, photo))
        a.send(b, JSONObject().put("v", 1).put("id", "m1").put("kind", "media")
            .put("media", JSONObject().put("id", mediaId).put("key", b64e.encodeToString(key))))
        val media = b.receiveOne().second.getJSONObject("media")
        assertArrayEquals(photo, Aead.open(b64d.decode(media.getString("key")), b.api.downloadMedia(media.getString("id"))!!))

        // Group: server keeps membership; messages fan out pairwise.
        val groupId = a.api.createGroup(listOf(b.id, c.id)).getString("groupId")
        assertEquals(3, c.api.group(groupId).getJSONArray("members").length())
        for (to in listOf(b, c)) a.send(to, text("group hello").put("group", groupId))
        for (to in listOf(b, c)) assertEquals(groupId, to.receiveOne("group hello").second.getString("group"))

        // Acked envelopes are gone.
        for (cl in listOf(a, b, c)) assertEquals(0, cl.api.inbox().length())
    }
}
