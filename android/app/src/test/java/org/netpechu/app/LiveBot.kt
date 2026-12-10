package org.netpechu.app

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.netpechu.app.crypto.Aead
import org.netpechu.app.crypto.Crypto
import org.netpechu.app.crypto.MemoryKv
import org.netpechu.app.crypto.SignalStore
import org.netpechu.app.net.Api
import java.util.Base64
import java.util.UUID

/**
 * Manual end-to-end check against a running server: a scripted second user that answers the real app.
 *   NETPECHU_E2E_SERVER=http://localhost:8080 NETPECHU_E2E_INVITE=<code> ./gradlew :app:testDebugUnitTest --tests '*LiveBot*'
 * It signs up as $NETPECHU_E2E_USER (default "bot"), then for up to 10 minutes echoes every text, confirms media decrypts, replies in groups,
 * and stops when it receives "done". Skipped when the variables are unset (e.g. in CI).
 */
class LiveBot {
    private val b64e = Base64.getEncoder()
    private val b64d = Base64.getDecoder()

    @Test
    fun answerTheApp() {
        val server = System.getenv("NETPECHU_E2E_SERVER")
        assumeTrue("set NETPECHU_E2E_SERVER to run", server != null)
        val api = Api(server!!)
        val crypto = Crypto(SignalStore(MemoryKv()) { println("BOT identity changed for $it") })
        val name = System.getenv("NETPECHU_E2E_USER") ?: "bot"
        val res = api.signUp(System.getenv("NETPECHU_E2E_INVITE"), name, "$name@example.com", "bot password 123")
        api.token = res.getString("token")
        api.uploadKeys(crypto.createIdentity(20))
        println("BOT ready as $name (${res.getString("accountId")})")

        fun send(to: String, content: JSONObject) {
            api.send(listOf(to to b64e.encodeToString(crypto.encrypt(to, content.toString().toByteArray()))))
        }
        fun content(kind: String) = JSONObject().put("v", 1).put("id", UUID.randomUUID().toString()).put("at", System.currentTimeMillis()).put("kind", kind)

        val deadline = System.currentTimeMillis() + 10 * 60_000
        while (System.currentTimeMillis() < deadline) {
            val inbox = api.inbox()
            val ids = mutableListOf<String>()
            for (i in 0 until inbox.length()) {
                val env = inbox.getJSONObject(i)
                ids += env.getString("id")
                val from = env.getString("from")
                val c = JSONObject(String(crypto.decrypt(from, b64d.decode(env.getString("body")))))
                println("BOT got ${c.getString("kind")} from $from: $c")
                if (c.getString("kind") !in setOf("text", "media")) continue
                send(from, content("receipt").put("receipt", JSONObject().put("status", "delivered").put("ids", listOf(c.getString("id")))))

                val reply = if (c.getString("kind") == "media") {
                    val m = c.getJSONObject("media")
                    val plain = Aead.open(b64d.decode(m.getString("key")), api.downloadMedia(m.getString("id"))!!)
                    "got ${m.getString("mime")} ${m.getString("name")} ${plain.size} bytes"
                } else "echo: ${c.getString("text")}"
                val group = c.optString("group").ifEmpty { null }
                val out = content("text").put("text", reply)
                if (group != null) {
                    out.put("group", group).put("groupName", c.optString("groupName"))
                    val members = api.group(group).getJSONArray("members")
                    for (j in 0 until members.length()) {
                        val to = members.getJSONObject(j).getString("accountId")
                        if (to == res.getString("accountId")) continue
                        if (!crypto.hasSession(to)) crypto.startSession(api.bundle(members.getJSONObject(j).getString("username")))
                        send(to, out)
                    }
                } else send(from, out)
                println("BOT replied: $reply")
                if (c.optString("text") == "done") { api.ack(ids); return }
            }
            if (ids.isNotEmpty()) api.ack(ids)
            Thread.sleep(1000)
        }
        error("BOT timed out")
    }
}
