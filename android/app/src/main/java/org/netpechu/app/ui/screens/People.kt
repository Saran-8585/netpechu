package org.netpechu.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.netpechu.app.core.Messenger
import org.netpechu.app.data.Chat
import org.netpechu.app.data.Member
import org.netpechu.app.ui.Avatar
import org.netpechu.app.ui.Bar
import org.netpechu.app.ui.ErrorText
import org.netpechu.app.ui.Field
import org.netpechu.app.ui.Nav
import org.netpechu.app.ui.Primary
import org.netpechu.app.ui.Screen
import org.netpechu.app.ui.Secondary
import org.netpechu.app.ui.rememberAction
import org.netpechu.app.ui.rememberQuery

@Composable
private fun Page(title: String, nav: Nav, content: @Composable () -> Unit) {
    Scaffold(topBar = { Bar(title, onBack = { nav.back() }) }, containerColor = MaterialTheme.colorScheme.background) { inner ->
        Column(
            Modifier.fillMaxSize().padding(inner).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) { content() }
    }
}

@Composable
fun NewChatScreen(messenger: Messenger, nav: Nav) {
    var username by rememberSaveable { mutableStateOf("") }
    val action = rememberAction()
    Page("New chat", nav) {
        Field("Their username", username, { username = it.lowercase().trim() }, hint = "Ask your friend for their Netpechu username.")
        ErrorText(action)
        Primary("Start chat", action, enabled = username.length >= 3) {
            action.run { val id = messenger.startChat(username); nav.replace(Screen.Chat(id)) }
        }
    }
}

@Composable
fun NewGroupScreen(messenger: Messenger, nav: Nav) {
    var name by rememberSaveable { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    val people = remember { mutableStateListOf<String>() }
    val action = rememberAction()
    Page("New group", nav) {
        Field("Group name", name, { name = it }, hint = "Only members see the name. The server never does.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Field("Add by username", username, { username = it.lowercase().trim() }, modifier = Modifier.weight(1f))
            TextButton(enabled = username.length >= 3, onClick = { if (username !in people) people += username; username = "" }) { Text("Add") }
        }
        people.forEach { p -> AssistChip(onClick = { people -= p }, label = { Text("$p  ✕") }) }
        ErrorText(action)
        Primary("Create group", action, enabled = name.isNotBlank() && people.isNotEmpty()) {
            action.run { val id = messenger.createGroup(name, people.toList()); nav.replace(Screen.Chat(id)) }
        }
    }
}

@Composable
fun GroupSettingsScreen(messenger: Messenger, nav: Nav, groupId: String) {
    val chat by rememberQuery<Chat?>(messenger, null, groupId) { messenger.chat(groupId) }
    val members by rememberQuery(messenger, emptyList<Member>(), groupId) { messenger.members(groupId) }
    val me by messenger.account.collectAsState()
    val iAmAdmin = members.any { it.accountId == me?.accountId && it.role == "admin" }
    var name by remember(chat?.title) { mutableStateOf(chat?.title.orEmpty()) }
    var add by remember { mutableStateOf("") }
    var confirmLeave by remember { mutableStateOf(false) }
    val action = rememberAction()

    Page(chat?.title ?: "Group", nav) {
        if (iAmAdmin) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Field("Group name", name, { name = it }, modifier = Modifier.weight(1f))
                TextButton(enabled = name.isNotBlank() && name != chat?.title, onClick = { action.run { messenger.renameGroup(groupId, name) } }) { Text("Save") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Field("Add member by username", add, { add = it.lowercase().trim() }, modifier = Modifier.weight(1f))
                TextButton(enabled = add.length >= 3, onClick = { action.run { messenger.addMember(groupId, add); add = "" } }) { Text("Add") }
            }
        }
        ErrorText(action)
        Text("${members.size} members", style = MaterialTheme.typography.titleMedium)
        members.forEach { m -> MemberRow(m, isMe = m.accountId == me?.accountId, canManage = iAmAdmin, action = action, messenger = messenger, groupId = groupId, nav = nav) }
        Spacer(Modifier.width(1.dp))
        Secondary("Leave group") { confirmLeave = true }
    }

    if (confirmLeave) AlertDialog(
        onDismissRequest = { confirmLeave = false },
        title = { Text("Leave ${chat?.title}?") },
        text = { Text("Everyone's phone will make new keys, so you won't see new messages. This chat is removed from this phone.") },
        confirmButton = { TextButton(onClick = { confirmLeave = false; action.run { messenger.leaveGroup(groupId); nav.reset(Screen.Chats) } }) { Text("Leave") } },
        dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("Cancel") } },
    )
}

@Composable
private fun MemberRow(m: Member, isMe: Boolean, canManage: Boolean, action: org.netpechu.app.ui.Action, messenger: Messenger, groupId: String, nav: Nav) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Avatar(m.username, 40)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (isMe) "${m.username} (you)" else m.username, style = MaterialTheme.typography.bodyLarge)
            if (m.role == "admin") Text("Admin", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
        if (!isMe) {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Options for ${m.username}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Message") }, onClick = { menu = false; action.run { nav.go(Screen.Chat(messenger.startChat(m.username))) } })
                DropdownMenuItem(text = { Text("View safety code") }, onClick = { menu = false; action.run { messenger.startChat(m.username); nav.go(Screen.SafetyCode(m.accountId)) } })
                if (canManage) {
                    DropdownMenuItem(
                        text = { Text(if (m.role == "admin") "Remove as admin" else "Make admin") },
                        onClick = { menu = false; action.run { messenger.setRole(groupId, m.accountId, m.role != "admin") } },
                    )
                    DropdownMenuItem(text = { Text("Remove from group") }, onClick = { menu = false; action.run { messenger.removeMember(groupId, m.accountId) } })
                }
            }
        }
    }
}
