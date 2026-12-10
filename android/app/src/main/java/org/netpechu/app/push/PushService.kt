package org.netpechu.app.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.netpechu.app.NetpechuApp

/** The server's push holds no content, only "wake up": fetch and decrypt on the phone. */
class PushService : FirebaseMessagingService() {
    private val messenger get() = (application as NetpechuApp).messenger

    override fun onMessageReceived(message: RemoteMessage) {
        // High-priority FCM gives us about 10 seconds of runtime.
        runBlocking { withTimeoutOrNull(9_000) { runCatching { messenger.fetch() } } }
    }

    @Deprecated("Firebase 26 prefers onRegistered; see NetpechuApp.registerPush")
    override fun onNewToken(token: String) {
        runBlocking { messenger.setPushToken(token) }
    }
}
