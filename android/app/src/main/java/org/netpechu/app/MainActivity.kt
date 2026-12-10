package org.netpechu.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import org.netpechu.app.core.Messenger
import org.netpechu.app.ui.Nav
import org.netpechu.app.ui.NetpechuTheme
import org.netpechu.app.ui.Screen
import org.netpechu.app.ui.screens.ChatListScreen
import org.netpechu.app.ui.screens.ChatScreen
import org.netpechu.app.ui.screens.GroupSettingsScreen
import org.netpechu.app.ui.screens.LogInScreen
import org.netpechu.app.ui.screens.NewChatScreen
import org.netpechu.app.ui.screens.NewGroupScreen
import org.netpechu.app.ui.screens.ResetScreen
import org.netpechu.app.ui.screens.RestoreScreen
import org.netpechu.app.ui.screens.SafetyCodeScreen
import org.netpechu.app.ui.screens.SettingsScreen
import org.netpechu.app.ui.screens.SignUpScreen
import org.netpechu.app.ui.screens.VerifiedScreen
import org.netpechu.app.ui.screens.VerifyEmailScreen

class MainActivity : ComponentActivity() {
    /** Chat to open from a tapped notification. */
    private val openChat = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        openChat.value = intent.getStringExtra(EXTRA_CHAT)
        val app = application as NetpechuApp
        setContent { NetpechuTheme { Surface(color = MaterialTheme.colorScheme.background) { App(app, openChat.value) { openChat.value = null } } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openChat.value = intent.getStringExtra(EXTRA_CHAT)
    }

    companion object { const val EXTRA_CHAT = "chat" }
}

@Composable
private fun App(app: NetpechuApp, openChat: String?, onOpened: () -> Unit) {
    val messenger: Messenger = app.messenger
    val nav = remember { Nav(if (messenger.signedIn) Screen.Chats else Screen.LogIn()) }
    val account by messenger.account.collectAsState()
    val onSignedIn = { app.registerPush(); messenger.startLive() }

    LaunchedEffect(Unit) { if (messenger.signedIn) { app.registerPush(); runCatching { messenger.refreshAccount() } } }
    // Server rejected our session (password reset elsewhere): back to log in.
    LaunchedEffect(account) { if (account == null && messenger.signedIn.not() && nav.current !is Screen.LogIn && nav.current !in authScreens) nav.reset(Screen.LogIn()) }
    LaunchedEffect(openChat) { if (openChat != null && messenger.signedIn) { nav.reset(Screen.Chats); nav.go(Screen.Chat(openChat)); onOpened() } }
    BackHandler(enabled = nav.stack.size > 1) { nav.back() }

    when (val s = nav.current) {
        is Screen.LogIn -> LogInScreen(messenger, nav, onSignedIn, s.message)
        Screen.SignUp -> SignUpScreen(messenger, nav, onSignedIn)
        Screen.Reset -> ResetScreen(messenger, nav)
        Screen.Restore -> RestoreScreen(messenger, nav)
        Screen.VerifyEmail -> VerifyEmailScreen(messenger, nav)
        Screen.Chats -> ChatListScreen(messenger, nav)
        is Screen.Chat -> ChatScreen(messenger, nav, s.id)
        Screen.NewChat -> NewChatScreen(messenger, nav)
        Screen.NewGroup -> NewGroupScreen(messenger, nav)
        is Screen.GroupSettings -> GroupSettingsScreen(messenger, nav, s.id)
        is Screen.SafetyCode -> SafetyCodeScreen(messenger, nav, s.accountId)
        is Screen.Verified -> VerifiedScreen(messenger, nav, s.accountId)
        Screen.Settings -> SettingsScreen(messenger, nav, app.pushEnabled)
    }
}

private val authScreens = setOf(Screen.SignUp, Screen.Reset, Screen.Restore)
