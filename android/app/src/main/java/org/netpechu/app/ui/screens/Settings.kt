package org.netpechu.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.netpechu.app.core.Messenger
import org.netpechu.app.ui.Bar
import org.netpechu.app.ui.ErrorText
import org.netpechu.app.ui.Field
import org.netpechu.app.ui.LocalNetpechuColors
import org.netpechu.app.ui.Nav
import org.netpechu.app.ui.Notice
import org.netpechu.app.ui.Primary
import org.netpechu.app.ui.Screen
import org.netpechu.app.ui.rememberAction

@Composable
fun SettingsScreen(messenger: Messenger, nav: Nav, pushEnabled: Boolean) {
    val context = LocalContext.current
    val account by messenger.account.collectAsState()
    var invite by remember { mutableStateOf<String?>(null) }
    var pass by remember { mutableStateOf("") }
    var pass2 by remember { mutableStateOf("") }
    var backupDone by remember { mutableStateOf(false) }
    var confirmLogOut by remember { mutableStateOf(false) }
    val inviteAction = rememberAction()
    val backupAction = rememberAction()
    val logOutAction = rememberAction()

    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        uri ?: return@rememberLauncherForActivityResult
        backupAction.run {
            val bytes = messenger.writeBackup(pass.toCharArray())
            withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) } }
            pass = ""; pass2 = ""; backupDone = true
        }
    }

    Scaffold(topBar = { Bar("Settings", onBack = { nav.back() }) }, containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            Modifier.fillMaxSize().padding(inner).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Account", style = MaterialTheme.typography.titleMedium)
            Text("${account?.username} · ${messenger.savedServer}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (account?.emailEnabled == true) {
                if (account?.emailVerified == true) Text("${account?.email} · verified", color = LocalNetpechuColors.current.verified)
                else TextButton(onClick = { nav.go(Screen.VerifyEmail) }) { Text("Verify ${account?.email}") }
            }
            if (!pushEnabled) Notice("This build has no push notifications. New messages arrive while Netpechu is open.", icon = false)

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Text("Invite friends", style = MaterialTheme.typography.titleMedium)
            Text("Make a one-time code that works for 7 days.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            invite?.let { code ->
                SelectionContainer { Text(code, style = MaterialTheme.typography.titleLarge) }
                OutlinedButton(onClick = {
                    val text = "Join me on Netpechu, our private chat.\nServer: ${messenger.savedServer}\nInvite code: $code"
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share invite"))
                }) { Text("Share invite") }
            }
            ErrorText(inviteAction)
            Primary("Create invite code", inviteAction) { inviteAction.run { invite = messenger.createInvite() } }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Text("Backup", style = MaterialTheme.typography.titleMedium)
            Text("Saves your chats and keys to one file, locked with a passphrase. Keep it somewhere safe: anyone with the file and passphrase can read your chats.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Field("Passphrase", pass, { pass = it }, password = true, hint = "At least 12 characters. If you forget it, the backup can't be opened.")
            Field("Passphrase again", pass2, { pass2 = it }, password = true)
            if (backupDone) Notice("Backup saved.", tone = LocalNetpechuColors.current.verified, icon = false)
            ErrorText(backupAction)
            Primary("Create backup", backupAction, enabled = pass.length >= 12 && pass == pass2) { saveBackup.launch("netpechu-backup.npb") }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            ErrorText(logOutAction)
            TextButton(onClick = { confirmLogOut = true }) { Text("Log out and erase this phone", color = MaterialTheme.colorScheme.error) }
        }
    }

    if (confirmLogOut) AlertDialog(
        onDismissRequest = { confirmLogOut = false },
        title = { Text("Log out?") },
        text = { Text("This erases every chat, photo and key on this phone. It can't be undone. Make a backup first if you want them back.") },
        confirmButton = {
            TextButton(onClick = { confirmLogOut = false; logOutAction.run { messenger.logOutAndErase(); nav.reset(Screen.LogIn()) } }) {
                Text("Erase and log out", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = { confirmLogOut = false }) { Text("Cancel") } },
    )
}
