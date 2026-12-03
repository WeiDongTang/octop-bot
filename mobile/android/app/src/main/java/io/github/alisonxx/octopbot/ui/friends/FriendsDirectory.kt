package io.github.alisonxx.octopbot.ui.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.net.FriendChat
import io.github.alisonxx.octopbot.net.FriendsProtocol
import io.github.alisonxx.octopbot.net.Person
import io.github.alisonxx.octopbot.ui.common.AccountAvatar
import io.github.alisonxx.octopbot.ui.common.relativeTime
import io.github.alisonxx.octopbot.ui.theme.LocalPalette

/** The red count on the 好友 switch and the friends rows. */
val BadgeRed = Color(0xFFFF3B30)

@Composable
fun FriendAvatar(person: Person, size: Dp) {
    AccountAvatar(person.displayName.ifBlank { "?" }, person.avatarUrl.ifBlank { null }, size)
}

@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    if (count <= 0) return
    val label = stringResource(R.string.friends_badge, count)
    Box(
        modifier
            .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
            .clip(CircleShape)
            .background(BadgeRed)
            .padding(horizontal = 5.dp)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(if (count > 99) "99+" else count.toString(), color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

/** "Bot · 好友" at the top of the drawer; the 好友 side carries the red count. */
@Composable
fun DirectoryTabs(friendsTab: Boolean, badge: Int, onSelect: (friends: Boolean) -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.raised)
            .padding(3.dp),
    ) {
        listOf(false to R.string.friends_tab_bots, true to R.string.friends_tab).forEach { (friends, label) ->
            val selected = friends == friendsTab
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (selected) palette.segment else Color.Transparent)
                    .clickable { onSelect(friends) }
                    .padding(vertical = 7.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) palette.text else palette.secondary,
                )
                if (friends && badge > 0) {
                    Spacer(Modifier.width(5.dp))
                    CountBadge(badge)
                }
            }
        }
    }
}

/** The 好友 side of the drawer: requests, add, blocked; recent friend chats; every friend A–Z. */
@Composable
fun FriendsDirectory(
    friends: List<Person>,
    chats: List<FriendChat>,
    pendingRequests: Int,
    loaded: Boolean,
    query: String,
    /** The main area's route: "friend:<id>" or "profile:<id>". */
    selected: String?,
    onChat: (String) -> Unit,
    onProfile: (String) -> Unit,
    onRequests: () -> Unit,
    onAdd: () -> Unit,
    onBlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    if (!loaded) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) }
        return
    }
    val byId = friends.associateBy { it.userId }
    val text = query.trim()
    fun matches(person: Person) = text.isEmpty() ||
        person.displayName.contains(text, ignoreCase = true) || person.remark.contains(text, ignoreCase = true)
    val recent = chats
        .filter { it.peer != null && it.lastAt != null && matches(byId[it.peer.userId] ?: it.peer) }
        .sortedByDescending { it.lastAt }
    val sections = FriendsProtocol.groupByInitial(friends.filter(::matches)) { it.shownName }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 12.dp)) {
        if (text.isEmpty()) {
            item(key = "tool-requests") { ToolRow(Icons.Rounded.Group, stringResource(R.string.friends_new), pendingRequests, onRequests) }
            item(key = "tool-add") { ToolRow(Icons.Rounded.PersonAdd, stringResource(R.string.friends_add), 0, onAdd) }
            item(key = "tool-blocked") { ToolRow(Icons.Rounded.Block, stringResource(R.string.friends_blocked_list), 0, onBlocked) }
        }
        if (recent.isNotEmpty()) {
            item(key = "recent-header") { Heading(stringResource(R.string.friends_recent)) }
            items(recent, key = { "chat-" + it.id }) { chat ->
                val peer = byId[chat.peer!!.userId] ?: chat.peer
                PersonRow(
                    person = peer,
                    title = peer.shownName,
                    subtitle = chat.preview,
                    time = chat.lastAt?.let { relativeTime(FriendsProtocol.millis(it)) },
                    unread = if (chat.muted) 0 else chat.unread,
                    selected = selected == "friend:" + peer.userId,
                    onClick = { onChat(peer.userId) },
                )
            }
        }
        if (sections.isEmpty()) {
            if (text.isEmpty()) item(key = "empty") {
                Text(
                    stringResource(R.string.friends_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.secondary,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp),
                )
            }
        } else {
            sections.forEach { (letter, people) ->
                item(key = "letter-$letter") { Heading(letter) }
                items(people, key = { "friend-" + it.userId }) { friend ->
                    PersonRow(
                        person = friend,
                        title = friend.shownName,
                        subtitle = friend.displayName.takeIf { friend.remark.isNotBlank() },
                        time = null,
                        unread = 0,
                        selected = selected == "profile:" + friend.userId,
                        onClick = { onProfile(friend.userId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = LocalPalette.current.secondary,
        modifier = Modifier.padding(start = 10.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun ToolRow(icon: ImageVector, title: String, count: Int, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(palette.raised), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = palette.text, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        CountBadge(count)
    }
}

@Composable
private fun PersonRow(
    person: Person,
    title: String,
    subtitle: String?,
    time: String?,
    unread: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) palette.raised else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FriendAvatar(person, 38.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrEmpty()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (unread > 0) palette.text else palette.secondary,
                    fontWeight = if (unread > 0) FontWeight.Medium else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (time != null || unread > 0) {
            Spacer(Modifier.width(6.dp))
            Column(horizontalAlignment = Alignment.End) {
                time?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = palette.secondary) }
                if (unread > 0) {
                    Spacer(Modifier.size(3.dp))
                    CountBadge(unread)
                }
            }
        }
    }
}
