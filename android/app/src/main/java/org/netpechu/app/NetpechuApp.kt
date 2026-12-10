package org.netpechu.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.netpechu.app.core.Messenger
import org.netpechu.app.data.Chat
import org.netpechu.app.data.Message

class NetpechuApp : Application() {
    lateinit var messenger: Messenger
        private set
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var foreground = false
    val pushEnabled get() = BuildConfig.FCM_PROJECT_ID.isNotEmpty()

    override fun onCreate() {
        super.onCreate()
        messenger = Messenger(this)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH))
        messenger.onIncoming = ::notifyIncoming

        if (pushEnabled) {
            FirebaseApp.initializeApp(
                this,
                FirebaseOptions.Builder()
                    .setProjectId(BuildConfig.FCM_PROJECT_ID)
                    .setApplicationId(BuildConfig.FCM_APP_ID)
                    .setApiKey(BuildConfig.FCM_API_KEY)
                    .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                    .build(),
            )
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground = true; messenger.startLive() }
            override fun onStop(owner: LifecycleOwner) { foreground = false; messenger.stopLive() }
        })
    }

    /** Call after signing in: registers this phone's FCM token with the server. */
    fun registerPush() {
        if (!pushEnabled) return
        // shortcut: Firebase 26 deprecates getToken/onNewToken for register()/onRegistered; migrate once tested against a real project.
        @Suppress("DEPRECATION")
        FirebaseMessaging.getInstance().token.addOnSuccessListener { token -> scope.launch { messenger.setPushToken(token) } }
    }

    private fun notifyIncoming(chat: Chat, message: Message) {
        if (foreground) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            this, chat.id.hashCode(),
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_CHAT, chat.id).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val body = if (message.kind == "media") "Sent an attachment" else message.text
        val title = if (chat.isGroup) "${message.senderName} · ${chat.title}" else message.senderName
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(chat.id.hashCode(), n) }
    }

    companion object { const val CHANNEL = "messages" }
}
