package org.netpechu.app.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.netpechu.app.core.Messenger
import org.netpechu.app.ui.ErrorText
import org.netpechu.app.ui.Field
import org.netpechu.app.ui.LocalNetpechuColors
import org.netpechu.app.ui.Nav
import org.netpechu.app.ui.Notice
import org.netpechu.app.ui.Primary
import org.netpechu.app.ui.Screen
import org.netpechu.app.ui.Secondary
import org.netpechu.app.ui.rememberAction

@Composable
private fun Form(title: String, intro: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold))
        Text(intro, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        content()
    }
}

@Composable
fun SignUpScreen(messenger: Messenger, nav: Nav, onSignedIn: () -> Unit) {
    var server by rememberSaveable { mutableStateOf(messenger.savedServer.orEmpty()) }
    var invite by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val action = rememberAction()
    Form("Join Netpechu", "Private chat for our group. Nobody else, not even the server, can read it.") {
        Field("Server", server, { server = it }, keyboard = KeyboardType.Uri, hint = "The address your group's admin gave you, e.g. chat.example.org")
        Field("Invite code", invite, { invite = it })
        Field("Username", username, { username = it.lowercase() }, hint = "3–32 letters, numbers, dots or underscores")
        Field("Email", email, { email = it }, keyboard = KeyboardType.Email)
        Field("Password", password, { password = it }, password = true, hint = "Pick one you use nowhere else. It only logs you in; it never unlocks your messages.")
        ErrorText(action)
        Primary("Create account", action, enabled = server.isNotBlank() && invite.isNotBlank() && username.length >= 3 && email.contains('@') && password.length >= 10) {
            action.run {
                messenger.signUp(server, invite, username, email, password)
                onSignedIn()
                val acc = messenger.account.value
                nav.reset(if (acc != null && acc.emailEnabled && !acc.emailVerified) Screen.VerifyEmail else Screen.Chats)
            }
        }
        Secondary("Already have an account? Log in") { nav.back() || run { nav.reset(Screen.LogIn()); true } }
    }
}

@Composable
fun LogInScreen(messenger: Messenger, nav: Nav, onSignedIn: () -> Unit, message: String? = null) {
    var server by rememberSaveable { mutableStateOf(messenger.savedServer.orEmpty()) }
    var username by rememberSaveable { mutableStateOf(messenger.savedUsername.orEmpty()) }
    var password by remember { mutableStateOf("") }
    val action = rememberAction()
    Form("Welcome back", "Log in to pick up where your friends left off.") {
        if (message != null) Notice(message, tone = LocalNetpechuColors.current.verified)
        Field("Server", server, { server = it }, keyboard = KeyboardType.Uri)
        Field("Username", username, { username = it.lowercase() })
        Field("Password", password, { password = it }, password = true)
        Secondary("Forgot password?") { nav.go(Screen.Reset) }
        Notice("On a new phone, old messages come back only if you restore a backup. Your keys lived on the old one.")
        ErrorText(action)
        Primary("Log in", action, enabled = server.isNotBlank() && username.isNotBlank() && password.isNotEmpty()) {
            action.run {
                messenger.logIn(server, username, password)
                onSignedIn()
                nav.reset(Screen.Chats)
            }
        }
        Secondary("New here? Create an account") { nav.go(Screen.SignUp) }
        Secondary("Restore from backup") { nav.go(Screen.Restore) }
    }
}

@Composable
fun ResetScreen(messenger: Messenger, nav: Nav) {
    var server by rememberSaveable { mutableStateOf(messenger.savedServer.orEmpty()) }
    var email by rememberSaveable { mutableStateOf("") }
    var sent by rememberSaveable { mutableStateOf(false) }
    val action = rememberAction()
    Form("Reset password", "Enter your email and we'll send a link to set a new password.") {
        Field("Server", server, { server = it }, keyboard = KeyboardType.Uri)
        Field("Email", email, { email = it }, keyboard = KeyboardType.Email)
        Notice("Your chats stay safe. A new password doesn't touch the keys on your phone.")
        Notice("Didn't ask for a reset? Ignore the email and tell the group.", tone = LocalNetpechuColors.current.warning, icon = false)
        if (sent) Notice("If that email has an account, a link is on its way. It works for one hour.", tone = LocalNetpechuColors.current.verified, icon = false)
        ErrorText(action)
        Primary("Send reset link", action, enabled = server.isNotBlank() && email.contains('@')) {
            action.run { messenger.requestReset(server, email); sent = true }
        }
        Secondary("Back to log in") { nav.back() }
    }
}

@Composable
fun VerifyEmailScreen(messenger: Messenger, nav: Nav) {
    val account by messenger.account.collectAsState()
    var wait by remember { mutableIntStateOf(42) }
    val action = rememberAction()
    LaunchedEffect(wait > 0) { while (wait > 0) { delay(1000); wait-- } }
    LaunchedEffect(account?.emailVerified) { if (account?.emailVerified == true) nav.reset(Screen.Chats) }
    Form("Check your email", "We sent a verification link to") {
        Text(account?.email.orEmpty(), style = MaterialTheme.typography.titleMedium)
        Text("Tap the link on this phone to finish. Not there? Check Spam or Promotions.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        ErrorText(action)
        Primary("I've tapped the link", action) { action.run { messenger.refreshAccount() } }
        OutlinedButton(onClick = { action.run { messenger.resendVerify(); wait = 42 } }, enabled = wait == 0, modifier = Modifier.padding(0.dp)) {
            Text(if (wait > 0) "Resend in 0:%02d".format(wait) else "Resend email")
        }
        Secondary("Skip for now") { nav.reset(Screen.Chats) }
    }
}

@Composable
fun RestoreScreen(messenger: Messenger, nav: Nav) {
    val context = LocalContext.current
    var file by remember { mutableStateOf<Uri?>(null) }
    var passphrase by remember { mutableStateOf("") }
    val action = rememberAction()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file = it }
    Form("Restore from backup", "Bring your chats and keys to this phone. Your friends won't see a key change.") {
        OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }) { Text(if (file == null) "Choose backup file" else "Backup file chosen") }
        Field("Backup passphrase", passphrase, { passphrase = it }, password = true)
        ErrorText(action)
        Primary("Restore", action, enabled = file != null && passphrase.isNotEmpty()) {
            action.run {
                val bytes = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(file!!)!!.use { it.readBytes() } }
                messenger.restoreBackup(bytes, passphrase.toCharArray())
                nav.reset(Screen.LogIn("Backup restored. Log in to finish."))
            }
        }
        Secondary("Cancel") { nav.back() }
    }
}
