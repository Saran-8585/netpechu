package org.netpechu.app.ui

import androidx.compose.runtime.mutableStateListOf

sealed interface Screen {
    data class LogIn(val message: String? = null) : Screen
    data object SignUp : Screen
    data object Reset : Screen
    data object Restore : Screen
    data object VerifyEmail : Screen
    data object Chats : Screen
    data class Chat(val id: String) : Screen
    data object NewChat : Screen
    data object NewGroup : Screen
    data class GroupSettings(val id: String) : Screen
    data class SafetyCode(val accountId: String) : Screen
    data class Verified(val accountId: String) : Screen
    data object Settings : Screen
}

/** A plain back stack. */
class Nav(start: Screen) {
    val stack = mutableStateListOf(start)
    val current get() = stack.last()
    fun go(s: Screen) { stack.add(s) }
    fun back(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
    fun reset(s: Screen) { stack.clear(); stack.add(s) }
    /** Replaces the top screen (e.g. Safety code → Verified, so Back returns to the chat). */
    fun replace(s: Screen) { stack[stack.lastIndex] = s }
}
