package io.github.alisonxx.octopbot.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.character.BotCharacter
import io.github.alisonxx.octopbot.model.BotProfile
import io.github.alisonxx.octopbot.net.Person
import io.github.alisonxx.octopbot.net.ServerProtocol
import io.github.alisonxx.octopbot.ui.friends.FriendAvatar
import io.github.alisonxx.octopbot.ui.common.accentOf
import io.github.alisonxx.octopbot.ui.common.rememberHaptics
import io.github.alisonxx.octopbot.ui.theme.LocalPalette
import kotlinx.coroutines.launch

/** What the new-group sheet hands over: Bots, Lynxce friend ids, the admin (null = none) and the reply mode. */
data class NewGroup(val name: String, val bots: List<BotProfile>, val people: List<String>, val adminId: String?, val replyMode: String)

/** Reply modes on offer: a group with people never answers with every Bot (`all_members`). */
fun replyModes(withPeople: Boolean): List<String> =
    if (withPeople) listOf("mention_only", "admin_first") else listOf("admin_first", "all_members", "mention_only")

/**
 * Server mode: name a group and pick Bots, or (where friends are available, [friends] not null) Lynxce friends
 * and/or my Bots. A Bots-only group needs two Bots; a group with a friend may have none and no admin.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewGroupSheet(
    bots: List<BotProfile>,
    friends: List<Person>?,
    onCreate: suspend (NewGroup) -> Boolean,
    onDismiss: () -> Unit,
) {
    val palette = LocalPalette.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf(listOf<String>()) }
    var people by rememberSaveable { mutableStateOf(listOf<String>()) }
    var friendsTab by rememberSaveable { mutableStateOf(friends != null) }
    var search by rememberSaveable { mutableStateOf("") }
    var replyMode by rememberSaveable { mutableStateOf("admin_first") }
    var chosenAdmin by rememberSaveable { mutableStateOf<String?>(null) }
    var noAdmin by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(false) }
    val members = bots.filter { it.id in picked }
    val withPeople = people.isNotEmpty()
    val mentionOnly = replyMode == "mention_only"
    val admin = when {
        members.isEmpty() -> null
        chosenAdmin in picked -> chosenAdmin
        noAdmin && mentionOnly -> null
        else -> ServerProtocol.defaultAdmin(members)
    }
    val valid = name.isNotBlank() && (if (withPeople) true else members.size >= 2) && (mentionOnly || admin != null)
    val pickable = friends.orEmpty().filter { !it.blocked }
    fun choosePeople(next: List<String>) {
        // The first friend switches to "reply when @-mentioned", like the web.
        if (next.isNotEmpty() && people.isEmpty() && !mentionOnly) replyMode = "mention_only"
        if (next.isEmpty() && replyMode !in replyModes(false)) replyMode = "admin_first"
        people = next
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.surface,
        contentColor = palette.text,
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.groups_new), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (saving) {
                    CircularProgressIndicator(modifier = Modifier.padding(end = 12.dp).size(20.dp), strokeWidth = 2.dp)
                } else {
                    TextButton(
                        onClick = {
                            haptics.tap()
                            saving = true
                            scope.launch {
                                if (onCreate(NewGroup(name, members, people, admin, replyMode))) onDismiss()
                                saving = false
                            }
                        },
                        enabled = valid,
                    ) { Text(stringResource(R.string.common_save), style = MaterialTheme.typography.titleSmall) }
                }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp)) {
                item(key = "name") {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.groups_name)) },
                        placeholder = { Text(stringResource(R.string.groups_name_placeholder)) },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = palette.background,
                            focusedContainerColor = palette.background,
                            unfocusedBorderColor = palette.hairline,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                if (friends != null) {
                    item(key = "tabs") {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)) {
                            listOf(R.string.groups_tab_friends to true, R.string.groups_tab_bots to false).forEachIndexed { index, (label, value) ->
                                SegmentedButton(
                                    selected = friendsTab == value,
                                    onClick = { friendsTab = value },
                                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                                ) { Text(stringResource(label)) }
                            }
                        }
                    }
                }
                if (people.isNotEmpty() || members.isNotEmpty()) {
                    item(key = "chips") {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            people.forEach { id ->
                                val friend = pickable.firstOrNull { it.userId == id } ?: return@forEach
                                Chip(onRemove = { choosePeople(people - id) }) {
                                    FriendAvatar(friend, 18.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text(friend.shownName, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            members.forEach { bot ->
                                Chip(onRemove = { picked = picked - bot.id }) {
                                    BotCharacter(bot.look, 18.dp, seed = bot.id)
                                    Spacer(Modifier.width(6.dp))
                                    Text(bot.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
                if (friends != null && friendsTab) {
                    item(key = "search") {
                        OutlinedTextField(
                            value = search,
                            onValueChange = { search = it },
                            placeholder = { Text(stringResource(R.string.groups_search_friends)) },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedContainerColor = palette.background,
                                focusedContainerColor = palette.background,
                                unfocusedBorderColor = palette.hairline,
                            ),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                        )
                    }
                    val needle = search.trim()
                    val shown = pickable.filter { needle.isEmpty() || it.shownName.contains(needle, true) || it.displayName.contains(needle, true) }
                    if (shown.isEmpty()) {
                        item(key = "no-friends") {
                            Text(
                                stringResource(R.string.groups_no_friends),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.secondary,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                            )
                        }
                    }
                    items(shown, key = { "friend-" + it.userId }) { friend ->
                        val selected = friend.userId in people
                        PickRow(selected, palette.accent, onClick = {
                            haptics.tap()
                            choosePeople(if (selected) people - friend.userId else people + friend.userId)
                        }) {
                            FriendAvatar(friend, 34.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(friend.shownName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                    }
                } else {
                    if (friends == null) {
                        item(key = "members-title") {
                            Text(
                                if (members.isNotEmpty()) "${stringResource(R.string.groups_members)} · ${members.size}"
                                else stringResource(R.string.groups_members),
                                style = MaterialTheme.typography.labelLarge,
                                color = palette.secondary,
                                modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 4.dp),
                            )
                        }
                    }
                    items(bots, key = { "bot-" + it.id }) { bot ->
                        val selected = bot.id in picked
                        PickRow(selected, accentOf(bot.look), onClick = {
                            haptics.tap()
                            picked = if (selected) picked - bot.id else picked + bot.id
                        }) {
                            BotCharacter(bot.look, 34.dp, seed = bot.id)
                            Spacer(Modifier.width(12.dp))
                            Text(bot.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        }
                    }
                }
                settings(
                    withPeople = withPeople,
                    replyMode = replyMode,
                    onReplyMode = { replyMode = it },
                    members = members,
                    admin = admin,
                    onAdmin = { id ->
                        chosenAdmin = id
                        noAdmin = id == null
                    },
                )
            }
        }
    }
}

/** Reply mode and admin; with people, the "Bots see everything" note. */
private fun LazyListScope.settings(
    withPeople: Boolean,
    replyMode: String,
    onReplyMode: (String) -> Unit,
    members: List<BotProfile>,
    admin: String?,
    onAdmin: (String?) -> Unit,
) {
    item(key = "reply-mode") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingTitle(stringResource(R.string.groups_reply_mode))
            Options(
                replyModes(withPeople).map { mode ->
                    mode to stringResource(
                        when (mode) {
                            "all_members" -> R.string.groups_reply_all_members
                            "mention_only" -> R.string.groups_reply_mention_only
                            else -> R.string.groups_reply_admin_first
                        },
                    )
                },
                selected = replyMode,
                onSelect = onReplyMode,
            )
            if (members.isNotEmpty()) {
                SettingTitle(stringResource(R.string.groups_admin))
                val noAdmin = stringResource(R.string.groups_no_admin)
                Options(
                    members.map { it.id to it.name } + if (replyMode == "mention_only") listOf("" to noAdmin) else emptyList(),
                    selected = admin.orEmpty(),
                    onSelect = { onAdmin(it.ifEmpty { null }) },
                )
                if (withPeople) Note(stringResource(R.string.groups_admin_optional))
            }
            if (withPeople) {
                Note(stringResource(R.string.groups_bots_see_all))
                Note(stringResource(R.string.groups_pending_hint))
            }
        }
    }
}

@Composable
private fun SettingTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = LocalPalette.current.secondary, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalPalette.current.secondary)
}

/** One choice of several, as pills. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    val palette = LocalPalette.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (on) palette.onAccent else palette.text,
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (on) palette.accent else palette.raised)
                    .clickable { onSelect(value) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun Chip(onRemove: () -> Unit, content: @Composable () -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(palette.raised)
            .clickable(onClick = onRemove)
            .padding(start = 6.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Rounded.Close, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(14.dp))
    }
}

@Composable
private fun PickRow(selected: Boolean, ink: Color, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { content() }
        Box(
            Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(if (selected) ink else Color.Transparent)
                .border(1.5.dp, if (selected) ink else palette.hairline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
    }
}
