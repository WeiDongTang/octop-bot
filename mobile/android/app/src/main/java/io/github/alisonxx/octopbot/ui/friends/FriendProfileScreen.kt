package io.github.alisonxx.octopbot.ui.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.app.AppViewModel
import io.github.alisonxx.octopbot.net.Person
import io.github.alisonxx.octopbot.ui.common.BackOrDrawerButton
import io.github.alisonxx.octopbot.ui.common.TopBar
import io.github.alisonxx.octopbot.ui.common.TopBarTitle
import io.github.alisonxx.octopbot.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException

/** Someone's card: chat, remark, remove, block, report — or ask them to be my friend. */
@Composable
fun FriendProfileScreen(model: AppViewModel, userId: String, onChat: (String) -> Unit, onRequests: () -> Unit) {
    val api by model.friends.api.collectAsState()
    val friendsApi = api ?: return
    val friends by model.friends.friends.collectAsState()
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    val friend = friends.firstOrNull { it.userId == userId }
    var card by remember(userId) { mutableStateOf<Person?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var remark by remember(userId) { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<String?>(null) }
    var reporting by remember { mutableStateOf(false) }
    // Also reload when the friends list changes elsewhere (unblocked from the list, accepted, removed).
    LaunchedEffect(userId, reload, friend) {
        try {
            card = friendsApi.card(userId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            model.failed(error)
        }
    }
    fun run(done: String, action: suspend () -> Unit) {
        scope.attempt(model) {
            action()
            model.notice(done)
            model.friends.refreshFriends()
            model.friends.refreshChats()
            reload++
        }
    }
    val saved = stringResource(R.string.friends_saved)
    val removed = stringResource(R.string.friends_removed)
    val unblocked = stringResource(R.string.friends_unblocked)
    val blockedDone = stringResource(R.string.friends_blocked_done)
    val nowFriends = stringResource(R.string.friends_now_friends)
    val sent = stringResource(R.string.friends_sent)

    Column(Modifier.fillMaxSize().imePadding()) {
        TopBar(leading = { BackOrDrawerButton {} }) { TopBarTitle(stringResource(R.string.friends_profile)) }
        val person = card
        if (person == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp) }
            return@Column
        }
        val isFriend = person.relation == "friend"
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FriendAvatar(person, 72.dp)
                Spacer(Modifier.width(16.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(friend?.remark?.ifBlank { null } ?: person.displayName, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    if (!friend?.remark.isNullOrBlank()) {
                        Text(stringResource(R.string.friends_nickname, person.displayName), color = palette.secondary, style = MaterialTheme.typography.bodyMedium)
                    }
                    sourceLabel(friend?.source)?.let { Text(it, color = palette.secondary, style = MaterialTheme.typography.bodySmall) }
                    if (person.blocked) {
                        Text(
                            stringResource(R.string.friends_blocked),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.error).padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }
            when {
                isFriend -> {
                    Button(
                        onClick = { onChat(userId) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                    ) { Text(stringResource(R.string.friends_message)) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = remark ?: friend?.remark.orEmpty(),
                            onValueChange = { remark = it.take(40) },
                            placeholder = { Text(stringResource(R.string.friends_remark_placeholder)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(
                            enabled = remark != null,
                            onClick = {
                                val value = remark.orEmpty().trim()
                                run(saved) { friendsApi.setRemark(userId, value) }
                                remark = null
                            },
                        ) { Text(stringResource(R.string.friends_save_remark)) }
                    }
                }
                person.relation == "pending_in" -> Button(
                    onClick = onRequests,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
                ) { Text(stringResource(R.string.friends_review_request)) }
                !person.blocked -> RequestBlock(model, friendsApi, person, null) { auto ->
                    model.notice(if (auto) nowFriends else sent)
                    model.friends.refreshAll()
                    reload++
                }
            }
            if (person.relation != "self") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val danger = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    if (isFriend) OutlinedButton(onClick = { confirm = "remove" }, colors = danger) { Text(stringResource(R.string.friends_remove)) }
                    if (person.blocked) {
                        OutlinedButton(onClick = { run(unblocked) { friendsApi.unblock(userId) } }) { Text(stringResource(R.string.friends_unblock)) }
                    } else {
                        OutlinedButton(onClick = { confirm = "block" }, colors = danger) { Text(stringResource(R.string.friends_block)) }
                    }
                    TextButton(onClick = { reporting = true }) {
                        Text(stringResource(R.string.friends_report), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        confirm?.let { action ->
            AlertDialog(
                onDismissRequest = { confirm = null },
                text = {
                    Text(
                        if (action == "remove") stringResource(R.string.friends_remove_confirm, friend?.shownName ?: person.displayName)
                        else stringResource(R.string.friends_block_confirm),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = null
                        if (action == "remove") run(removed) { friendsApi.remove(userId) } else run(blockedDone) { friendsApi.block(userId) }
                    }) {
                        Text(
                            stringResource(if (action == "remove") R.string.friends_remove else R.string.friends_block),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.common_cancel)) } },
            )
        }
        if (reporting) ReportSheet(model, person, onDismiss = { reporting = false })
    }
}

@Composable
private fun sourceLabel(source: String?): String? = when (source) {
    "phone" -> stringResource(R.string.friends_source_phone)
    "qr" -> stringResource(R.string.friends_source_qr)
    "link" -> stringResource(R.string.friends_source_link)
    "org" -> stringResource(R.string.friends_source_org)
    else -> null
}
