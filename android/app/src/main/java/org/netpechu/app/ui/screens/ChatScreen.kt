package org.netpechu.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.netpechu.app.core.Messenger
import org.netpechu.app.data.Chat
import org.netpechu.app.data.Member
import org.netpechu.app.data.Message
import org.netpechu.app.ui.Avatar
import org.netpechu.app.ui.LocalNetpechuColors
import org.netpechu.app.ui.Nav
import org.netpechu.app.ui.Notice
import org.netpechu.app.ui.Screen
import org.netpechu.app.ui.rememberQuery
import java.io.File

@Composable
fun ChatScreen(messenger: Messenger, nav: Nav, chatId: String) {
    val chat by rememberQuery<Chat?>(messenger, null, chatId) { messenger.chat(chatId) }
    val messages by rememberQuery(messenger, emptyList<Message>(), chatId) { messenger.messages(chatId) }
    val members by rememberQuery(messenger, emptyList<Member>(), chatId) { messenger.members(chatId) }
    val verified by rememberQuery(messenger, false, chatId) { messenger.isVerified(chatId) }
    val online by messenger.online.collectAsState()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val c = chat ?: return

    LaunchedEffect(messages.size) {
        messenger.openChat(chatId)
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size + 1)
    }

    val colors = LocalNetpechuColors.current
    val (subtitle, subColor) = when {
        c.isGroup -> "${members.size} members · encrypted" to MaterialTheme.colorScheme.onSurfaceVariant
        c.keyChanged -> "Key changed · not verified" to colors.warning
        verified -> "Verified · encrypted" to colors.verified
        else -> "Encrypted · not verified" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Scaffold(
        topBar = {
            org.netpechu.app.ui.Bar(c.title, onBack = { nav.back() }, subtitle = subtitle, subtitleColor = subColor) {
                TextButton(onClick = { nav.go(if (c.isGroup) Screen.GroupSettings(chatId) else Screen.SafetyCode(chatId)) }) {
                    Text(if (c.isGroup) "Info" else "Verify")
                }
            }
        },
        bottomBar = { InputBar(messenger, c) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            if (!online) OfflineBanner()
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    Spacer(Modifier.size(8.dp))
                    Notice(if (c.isGroup) "Messages in this group are end-to-end encrypted. Only its members can read them."
                    else "Only you and ${c.title} can read this chat. Not even the server can.")
                }
                if (c.keyChanged) item {
                    Notice(
                        "${c.title}'s security key changed. Usually this means a new phone. Until you verify in person, don't share anything private.",
                        tone = colors.warning, icon = false,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { nav.go(Screen.SafetyCode(chatId)) }) { Text("Verify again") }
                            TextButton(onClick = { scope.launch { messenger.dismissKeyChange(chatId) } }) { Text("Later") }
                        }
                    }
                }
                items(messages, key = { it.id }) { m -> MessageRow(messenger, m, c.isGroup) }
                item { Spacer(Modifier.size(8.dp)) }
            }
        }
    }
}

@Composable
private fun MessageRow(messenger: Messenger, m: Message, group: Boolean) {
    if (m.kind == "system") {
        Text(
            m.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 24.dp),
        )
        return
    }
    val mineColor = LocalNetpechuColors.current.bubbleMine
    val bg = if (m.mine) mineColor else MaterialTheme.colorScheme.surface
    val fg = if (m.mine) Color.White else MaterialTheme.colorScheme.onSurface
    val meta = if (m.mine) Color.White.copy(alpha = 0.8f) else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.mine) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier.sizeIn(maxWidth = 300.dp).clip(RoundedCornerShape(18.dp)).background(bg).padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (group && !m.mine) Text(m.senderName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            if (m.kind == "media") MediaContent(messenger, m, fg, meta) else Text(m.text, style = MaterialTheme.typography.bodyLarge, color = fg)
            Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                Text(shortTime(m.at), style = MaterialTheme.typography.labelSmall, color = meta)
                if (m.mine) Status(m.status, meta)
            }
        }
    }
}

/** Ticks never rely on colour alone: one tick sent, two delivered, two bold ticks plus "Read". */
@Composable
private fun Status(status: String, tint: Color) {
    val (icon, label) = when (status) {
        "sending" -> Icons.Filled.Schedule to "Sending"
        "failed" -> Icons.Filled.HourglassEmpty to "Not sent yet"
        "sent" -> Icons.Filled.Done to null
        "delivered" -> Icons.Filled.DoneAll to "Delivered"
        else -> Icons.Filled.DoneAll to "Read"
    }
    Spacer(Modifier.width(4.dp))
    Icon(icon, contentDescription = label ?: "Sent", tint = if (status == "read") Color.White else tint, modifier = Modifier.size(14.dp))
    if (label != null) Text(" · $label", style = MaterialTheme.typography.labelSmall.copy(fontWeight = if (status == "read") FontWeight.Bold else FontWeight.Normal), color = tint)
}

@Composable
private fun MediaContent(messenger: Messenger, m: Message, fg: Color, meta: Color) {
    val media = remember(m.media) { JSONObject(m.media ?: "{}") }
    val mime = media.optString("mime")
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    if (media.optBoolean("expired")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Warning, null, tint = meta, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column {
                Text("Media expired", color = fg, style = MaterialTheme.typography.bodyLarge)
                Text("Files leave the server after the time its admin set", color = meta, style = MaterialTheme.typography.bodySmall)
            }
        }
        return
    }
    val file by produceState<File?>(null, m.id, m.media) { value = runCatching { messenger.mediaFile(m.id) }.getOrNull() }
    when {
        mime.startsWith("image/") -> {
            val bitmap by produceState<android.graphics.Bitmap?>(null, file) {
                value = file?.let { f -> withContext(Dispatchers.IO) { decodeScaled(f, 1080) } }
            }
            val b = bitmap
            if (b != null) Image(b.asImageBitmap(), contentDescription = "Photo", contentScale = ContentScale.Crop,
                modifier = Modifier.size(240.dp, 240.dp * b.height / b.width.coerceAtLeast(1)).clip(RoundedCornerShape(12.dp)))
            else Text("Photo · loading", color = meta, style = MaterialTheme.typography.bodySmall)
        }
        mime.startsWith("audio/") -> VoicePlayer(file, media.optLong("dur"), fg, meta)
        else -> Row(
            Modifier.clickable(enabled = file != null) { scope.launch { file?.let { openFile(context, it, media.optString("name"), mime) } } }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, tint = fg)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(media.optString("name", "File"), color = fg, style = MaterialTheme.typography.bodyLarge)
                Text("${mime.substringAfter('/').uppercase()} · ${android.text.format.Formatter.formatShortFileSize(context, media.optLong("size"))}", color = meta, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private fun decodeScaled(file: File, maxSide: Int): android.graphics.Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
}

private suspend fun openFile(context: android.content.Context, file: File, name: String, mime: String) {
    // Hand other apps a temporary copy with its real name; the cache folder is cleared by the system.
    val shared = withContext(Dispatchers.IO) {
        File(context.cacheDir, "shared").apply { mkdirs() }.resolve(name.replace('/', '_').ifEmpty { "file" }).also { file.copyTo(it, overwrite = true) }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", shared)
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
private fun VoicePlayer(file: File?, durationMs: Long, fg: Color, meta: Color) {
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { player?.release() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = file != null, onClick = {
            val p = player ?: MediaPlayer().apply {
                setDataSource(file!!.path); prepare(); setOnCompletionListener { playing = false }
            }.also { player = it }
            if (playing) p.pause() else p.start()
            playing = !playing
        }) { Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = if (playing) "Pause" else "Play voice message", tint = fg) }
        Text("%d:%02d".format(durationMs / 60000, durationMs / 1000 % 60), color = meta, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun InputBar(messenger: Messenger, chat: Chat) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable(chat.id) { mutableStateOf("") }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordFile by remember { mutableStateOf<File?>(null) }
    var recordStart by remember { mutableLongStateOf(0L) }
    var elapsed by remember { mutableLongStateOf(0L) }

    fun sendUri(uri: android.net.Uri?) {
        uri ?: return
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: "file"
        scope.launch { runCatching { messenger.sendMedia(chat.id, uri, mime, name) } }
    }

    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { sendUri(it) }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { sendUri(it) }

    fun startRecording() {
        val f = File(context.cacheDir, "voice-${System.currentTimeMillis()}.m4a")
        val r = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()).apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(64_000)
            setOutputFile(f.path)
            prepare(); start()
        }
        recorder = r; recordFile = f; recordStart = System.currentTimeMillis()
    }
    fun stopRecording(send: Boolean) {
        val r = recorder ?: return
        val f = recordFile
        val dur = System.currentTimeMillis() - recordStart
        runCatching { r.stop() }
        r.release()
        recorder = null; recordFile = null
        if (send && f != null && dur > 700) scope.launch {
            runCatching { messenger.sendMediaBytes(chat.id, withContext(Dispatchers.IO) { f.readBytes() }, "audio/mp4", "voice.m4a", dur) }
            f.delete()
        } else f?.delete()
    }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) startRecording() }

    LaunchedEffect(recorder) { while (recorder != null) { elapsed = System.currentTimeMillis() - recordStart; delay(250) } }
    DisposableEffect(Unit) { onDispose { stopRecording(send = false) } }

    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding().imePadding().padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recorder != null) {
            IconButton(onClick = { stopRecording(send = false) }) { Icon(Icons.Filled.Close, contentDescription = "Cancel recording") }
            Text("Recording %d:%02d".format(elapsed / 60000, elapsed / 1000 % 60), modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
            IconButton(onClick = { stopRecording(send = true) }) { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send voice message", tint = MaterialTheme.colorScheme.primary) }
            return@Row
        }
        IconButton(onClick = { pickFile.launch(arrayOf("*/*")) }) { Icon(Icons.Filled.AttachFile, contentDescription = "Attach file") }
        IconButton(onClick = { pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
            Icon(Icons.Filled.Image, contentDescription = "Send photo")
        }
        TextField(
            value = text, onValueChange = { text = it }, placeholder = { Text("Message ${chat.title}") },
            modifier = Modifier.weight(1f), maxLines = 5, shape = RoundedCornerShape(24.dp),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            ),
        )
        // Mic turns into Send as soon as there is text.
        if (text.isBlank()) {
            IconButton(onClick = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
                else askMic.launch(Manifest.permission.RECORD_AUDIO)
            }) { Icon(Icons.Filled.Mic, contentDescription = "Record voice message") }
        } else {
            IconButton(onClick = { val t = text; text = ""; scope.launch { messenger.sendText(chat.id, t) } }) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = MaterialTheme.colorScheme.primary)
            }
        }
    }
}
