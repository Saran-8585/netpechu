package org.netpechu.app.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.netpechu.app.core.Messenger
import org.netpechu.app.data.Chat
import org.netpechu.app.ui.Avatar
import org.netpechu.app.ui.Bar
import org.netpechu.app.ui.ErrorText
import org.netpechu.app.ui.LocalNetpechuColors
import org.netpechu.app.ui.Nav
import org.netpechu.app.ui.Notice
import org.netpechu.app.ui.Primary
import org.netpechu.app.ui.Screen
import org.netpechu.app.ui.Secondary
import org.netpechu.app.ui.rememberAction
import org.netpechu.app.ui.rememberQuery

private fun qr(text: String, size: Int = 512): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { if (matrix[it % size, it / size]) 0xFF171A21.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
fun SafetyCodeScreen(messenger: Messenger, nav: Nav, accountId: String) {
    val chat by rememberQuery<Chat?>(messenger, null, accountId) { messenger.chat(accountId) }
    val code by rememberQuery<Pair<String, String>?>(messenger, null, accountId) { messenger.safetyCode(accountId) }
    val verified by rememberQuery(messenger, false, accountId) { messenger.isVerified(accountId) }
    val name = chat?.title ?: "them"
    val me by messenger.account.collectAsState()
    val action = rememberAction()
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents ?: return@rememberLauncherForActivityResult
        action.run {
            if (messenger.verifyScan(accountId, contents)) nav.replace(Screen.Verified(accountId))
            else error("The codes don't match. Don't share anything private, and check you scanned $name's phone.")
        }
    }

    Scaffold(topBar = { Bar("Safety code", onBack = { nav.back() }) }, containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) { Avatar(me?.username ?: "Me", 48); Avatar(name, 48) }
            Text("Meet $name in person and scan each other's code. If they match, nobody is sitting in the middle of your chat.",
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val c = code
            if (c == null) {
                Notice("Send $name a message first. That sets up encryption and creates your safety code.")
                return@Column
            }
            val bitmap = remember(c.second) { qr(c.second) }
            Image(bitmap.asImageBitmap(), contentDescription = "Your safety code as a QR code", modifier = Modifier.size(220.dp).clip(RoundedCornerShape(12.dp)))
            Text(
                c.first.chunked(5).chunked(4).joinToString("\n") { it.joinToString("  ") },
                fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                if (verified) "Verified" else "Not verified yet",
                color = if (verified) LocalNetpechuColors.current.verified else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.titleMedium,
            )
            ErrorText(action)
            Primary("Scan $name's code", action) {
                scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setPrompt("Scan $name's safety code").setOrientationLocked(false))
            }
            Text("Only scan in person. A code sent over chat proves nothing.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun VerifiedScreen(messenger: Messenger, nav: Nav, accountId: String) {
    val chat by rememberQuery<Chat?>(messenger, null, accountId) { messenger.chat(accountId) }
    val name = chat?.title ?: "Your friend"
    val green = LocalNetpechuColors.current.verified
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            Modifier.fillMaxSize().padding(inner).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(72.dp).clip(CircleShape).background(green).padding(16.dp))
            Text("$name is verified", style = MaterialTheme.typography.titleLarge)
            Text("Your codes matched. This chat is end to end, with nobody in between.", textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Notice("The chat header now shows a green Verified badge", tone = green, icon = false)
            Notice("If $name's key ever changes, you'll get a warning and can verify again", icon = false)
            Primary("Back to chat") { nav.back() }
            Secondary("View safety code") { nav.replace(Screen.SafetyCode(accountId)) }
        }
    }
}
