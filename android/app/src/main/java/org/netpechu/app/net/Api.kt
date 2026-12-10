package org.netpechu.app.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(val status: Int, val error: String) : IOException("HTTP $status $error")

/** Blocking client for the Netpechu server. Call from a background thread. */
class Api(baseUrl: String, var token: String? = null) {
    val baseUrl = baseUrl.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }

    private val json = "application/json".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val req = Request.Builder().url(baseUrl + path)
            .method(method, body?.toString()?.toRequestBody(json) ?: if (method == "POST" || method == "PUT") "{}".toRequestBody(json) else null)
            .apply { token?.let { header("Authorization", "Bearer $it") } }
            .build()
        http.newCall(req).execute().use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) {
                throw ApiException(res.code, runCatching { JSONObject(text).optString("error") }.getOrNull().orEmpty().ifEmpty { res.message })
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        }
    }

    fun health() = call("GET", "/health")

    fun signUp(invite: String, username: String, email: String, password: String) = call(
        "POST", "/v1/accounts",
        JSONObject().put("invite", invite).put("username", username).put("email", email).put("password", password),
    )

    fun logIn(username: String, password: String) = call("POST", "/v1/sessions", JSONObject().put("username", username).put("password", password))
    fun logOut() = call("DELETE", "/v1/sessions/current")
    fun me() = call("GET", "/v1/me")
    fun resendVerify() = call("POST", "/v1/email/verify/resend")
    fun requestReset(email: String) = call("POST", "/v1/password-reset", JSONObject().put("email", email))
    fun setPushToken(token: String?) = call("PUT", "/v1/push-token", JSONObject().put("fcmToken", token ?: JSONObject.NULL))

    fun uploadKeys(keys: JSONObject) = call("PUT", "/v1/keys", keys)
    fun preKeyCount() = call("GET", "/v1/keys/count").getInt("oneTimePreKeys")
    fun bundle(username: String) = call("GET", "/v1/keys/$username")

    fun user(username: String) = call("GET", "/v1/users/$username")
    fun account(id: String) = call("GET", "/v1/accounts/$id")
    fun createInvite(uses: Int, days: Int) = call("POST", "/v1/invites", JSONObject().put("uses", uses).put("days", days)).getString("code")

    fun send(messages: List<Pair<String, String>>) = call(
        "POST", "/v1/messages",
        JSONObject().put("messages", JSONArray(messages.map { (to, body) -> JSONObject().put("to", to).put("body", body) })),
    )

    fun inbox(): JSONArray = call("GET", "/v1/messages").getJSONArray("messages")
    fun ack(ids: List<String>) = call("POST", "/v1/messages/ack", JSONObject().put("ids", JSONArray(ids)))

    fun createGroup(members: List<String>) = call("POST", "/v1/groups", JSONObject().put("members", JSONArray(members)))
    fun group(id: String) = call("GET", "/v1/groups/$id")
    fun addMember(groupId: String, accountId: String) = call("POST", "/v1/groups/$groupId/members", JSONObject().put("accountId", accountId))
    fun removeMember(groupId: String, accountId: String) = call("DELETE", "/v1/groups/$groupId/members/$accountId")
    fun setRole(groupId: String, accountId: String, role: String) = call("PUT", "/v1/groups/$groupId/members/$accountId", JSONObject().put("role", role))

    fun uploadMedia(bytes: ByteArray): String {
        val req = Request.Builder().url("$baseUrl/v1/media")
            .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .header("Authorization", "Bearer $token").build()
        http.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw ApiException(res.code, "upload_failed")
            return JSONObject(res.body.string()).getString("id")
        }
    }

    /** Null when the server already deleted it (past retention). */
    fun downloadMedia(id: String): ByteArray? {
        val req = Request.Builder().url("$baseUrl/v1/media/$id").header("Authorization", "Bearer $token").build()
        http.newCall(req).execute().use { res ->
            if (res.code == 410 || res.code == 404) return null
            if (!res.isSuccessful) throw ApiException(res.code, "download_failed")
            return res.body.bytes()
        }
    }

    fun openSocket(listener: WebSocketListener): WebSocket {
        val wsUrl = baseUrl.replaceFirst("http", "ws") + "/v1/ws"
        return http.newWebSocket(Request.Builder().url(wsUrl).header("Authorization", "Bearer $token").build(), listener)
    }
}
