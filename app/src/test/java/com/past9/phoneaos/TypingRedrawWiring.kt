package com.past9.phoneaos

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import com.past9.phoneaos.agent.AgentStatus
import com.past9.phoneaos.data.ChatItem
import com.past9.phoneaos.ui.screens.ChatActions
import com.past9.phoneaos.ui.screens.ChatScreen

/** The chat wired to the draft the way MainActivity wires it. */
@Composable
internal fun chatWithDraft(items: List<ChatItem>, draft: MutableState<String>, actions: ChatActions) =
    ChatScreen(items, AgentStatus(), "Hina", "Sam", false, { draft.value }, { draft.value = it }, actions)
