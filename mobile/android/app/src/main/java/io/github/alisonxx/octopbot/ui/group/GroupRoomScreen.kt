package io.github.alisonxx.octopbot.ui.group

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.alisonxx.octopbot.ui.common.dismissKeyboardOnTapInside
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.app.AppViewModel
import io.github.alisonxx.octopbot.app.GroupRoom
import io.github.alisonxx.octopbot.app.GroupRoomState
import io.github.alisonxx.octopbot.app.SessionState
import io.github.alisonxx.octopbot.character.BotCharacter
import io.github.alisonxx.octopbot.character.GroupCharacter
import io.github.alisonxx.octopbot.model.BotMotion
import io.github.alisonxx.octopbot.model.BotProfile
import io.github.alisonxx.octopbot.model.GroupDraft
import io.github.alisonxx.octopbot.model.GroupMessage
import io.github.alisonxx.octopbot.model.GroupSummary
import io.github.alisonxx.octopbot.model.Look
import io.github.alisonxx.octopbot.model.Timeline
import io.github.alisonxx.octopbot.net.Mentions
import io.github.alisonxx.octopbot.net.ServerBackend
import io.github.alisonxx.octopbot.ui.chat.Composer
import io.github.alisonxx.octopbot.ui.chat.MarkdownText
import io.github.alisonxx.octopbot.ui.chat.TimeSeparator
import io.github.alisonxx.octopbot.ui.chat.TypingDots
import io.github.alisonxx.octopbot.ui.chat.rememberDictation
import io.github.alisonxx.octopbot.ui.common.BackOrDrawerButton
import io.github.alisonxx.octopbot.ui.common.BottomFade
import io.github.alisonxx.octopbot.ui.common.TopBar
import io.github.alisonxx.octopbot.ui.common.chatText
import io.github.alisonxx.octopbot.ui.common.rememberHaptics
import io.github.alisonxx.octopbot.ui.theme.LocalPalette
import io.github.alisonxx.octopbot.ui.theme.OctopTheme
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.Dp
import io.github.alisonxx.octopbot.model.GroupBot
import io.github.alisonxx.octopbot.model.GroupMembers
import io.github.alisonxx.octopbot.model.GroupPerson
import io.github.alisonxx.octopbot.net.FriendsProtocol
import io.github.alisonxx.octopbot.net.ServerProtocol
import io.github.alisonxx.octopbot.ui.common.AccountAvatar
import io.github.alisonxx.octopbot.ui.friends.FriendAvatar
import io.github.alisonxx.octopbot.ui.friends.FriendSheet

/** Who is in the room, as the timeline and the @ picker need it. */
class RoomCast(
    /** The group's Bots (mine first), as profiles: my own from the directory, others' from the members list. */
    val bots: List<BotProfile>,
    /** [bots] plus my other Bots, so past members' messages still get a face. */
    val known: List<BotProfile>,
    val members: GroupMembers?,
) {
    val groupBots: Map<String, GroupBot> = members?.bots.orEmpty().associateBy { it.agentId }
    val people: Map<String, GroupPerson> = members?.people.orEmpty().associateBy { it.lynxceId }
    /** People I can @: active, not me. */
    val mentionable: List<GroupPerson> = members?.people.orEmpty().filter { !it.isMe && !it.pending }
    private val botNames = bots.map { it.name }.toSet()

    /** The owner's name for a Bot someone else brought, else null. */
    fun ownerOf(agentId: String?): String? {
        val info = agentId?.let(groupBots::get) ?: return null
        if (info.mine) return null
        return info.ownerId?.let { people[it]?.displayName }
    }

    /** What @ inserts for a person: their name, or their id when the name is empty or taken by a Bot or another person. */
    fun token(person: GroupPerson): String =
        if (person.displayName.isBlank() || person.displayName in botNames ||
            mentionable.any { it !== person && it.displayName == person.displayName }
        ) person.lynxceId else person.displayName

    /** Mentions handles for people: a name shared with a Bot calls the Bot, so the person needs @id. */
    fun peopleHandles(): List<Mentions.Member> =
        mentionable.map { Mentions.Member(it.lynxceId, if (it.displayName in botNames) "" else it.displayName) }

    companion object {
        fun of(group: GroupSummary, members: GroupMembers?, mine: List<BotProfile>): RoomCast {
            val bots = members?.bots?.map { bot ->
                mine.firstOrNull { it.id == bot.agentId } ?: BotProfile(bot.agentId, bot.name, look = bot.look)
            }?.sortedByDescending { bot -> members.bots.first { it.agentId == bot.id }.mine }
                ?: group.memberIds.mapNotNull { id -> mine.firstOrNull { it.id == id } }
            return RoomCast(bots, bots + mine.filter { own -> bots.none { it.id == own.id } }, members)
        }
    }
}

@Composable
fun GroupRoomScreen(model: AppViewModel, groupId: String, onBack: () -> Unit) {
    val session by model.session.collectAsStateWithLifecycle()
    val server = (session as? SessionState.Ready)?.backend as? ServerBackend ?: return
    val groups by model.groups.collectAsStateWithLifecycle()
    val bots by model.bots.collectAsStateWithLifecycle()
    val friendsApi by model.friends.api.collectAsStateWithLifecycle()
    val friendList by model.friends.friends.collectAsStateWithLifecycle()
    val group = groups.firstOrNull { it.id == groupId } ?: return
    val room = viewModel(key = "group-$groupId") { GroupRoom(server, groupId, model, onRead = { model.groupRead(groupId) }) }
    val state by room.state.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf("") }
    var info by rememberSaveable { mutableStateOf(false) }
    /** "invite" or "bots" while a picker is open. */
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    val cast = RoomCast.of(group, state.members, bots)
    val dictation = rememberDictation(model.voiceInput, server) { heard ->
        draft = listOf(draft.trimEnd(), heard).filter { it.isNotEmpty() }.joinToString(" ")
    }
    val haptics = rememberHaptics()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val copied = stringResource(R.string.common_copied)
    val reported = stringResource(R.string.friends_reported)
    GroupRoomContent(
        group = group,
        members = cast.bots,
        cast = cast,
        state = state,
        draft = draft,
        onDraftChange = { draft = it },
        dictating = dictation.active,
        onDictate = dictation.toggle,
        onSend = {
            if (room.send(draft, cast.bots.map { Mentions.Member(it.id, it.name) }, cast.peopleHandles())) {
                haptics.tap()
                draft = ""
            }
        },
        onRetry = room::retry,
        onCopy = { text ->
            haptics.tap()
            scope.launch {
                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Octop Bot", text)))
                model.notice(copied)
            }
        },
        onReport = { message, reason ->
            room.change({ it.reportGroupMessage(groupId, message.id, reason) }) { model.notice(reported) }
        },
        onBack = onBack,
        onInfo = {
            room.loadInfo(owner = group.isOwner)
            info = true
        },
    )
    if (info) {
        GroupInfoSheet(
            group = group,
            cast = cast,
            state = state,
            canInviteFriends = friendsApi != null,
            onInvite = { info = false; picker = "invite" },
            onBringBots = { info = false; picker = "bots" },
            onRemovePerson = { person ->
                room.change({ it.removeGroupPerson(groupId, person.lynxceId) }) { model.refreshDirectory() }
            },
            onRemoveBot = { bot ->
                room.change({ it.removeGroupBot(groupId, bot.agentId) }) { model.refreshDirectory() }
            },
            onLeave = {
                room.change({ it.leaveGroup(groupId) }) {
                    info = false
                    model.refreshDirectory()
                }
            },
            onAllowInvite = { on ->
                room.change({ it.setGroupMemberInvite(groupId, on) }) { model.refreshDirectory() }
            },
            onDismiss = { info = false },
        )
    }
    when (picker) {
        "invite" -> {
            val present = state.members?.people.orEmpty().map { it.lynxceId }.toSet()
            PickSheet(
                title = stringResource(R.string.groups_invite_title),
                empty = stringResource(R.string.groups_no_friends),
                options = friendList.filter { !it.blocked && it.userId !in present }.map { friend ->
                    PickOption(friend.userId, friend.shownName) { FriendAvatar(friend, 34.dp) }
                },
                onDone = { ids ->
                    picker = null
                    room.change({ it.addGroupPeople(groupId, ids) }) { pending ->
                        model.notice(
                            if (pending.isEmpty()) resources.getString(R.string.groups_invited)
                            else resources.getQuantityString(R.plurals.groups_invited_pending, pending.size, pending.size),
                        )
                        model.refreshDirectory()
                    }
                },
                onDismiss = { picker = null },
            )
        }
        "bots" -> {
            val present = cast.bots.map { it.id }.toSet()
            PickSheet(
                title = stringResource(R.string.groups_bring_title),
                empty = stringResource(R.string.groups_no_bots_to_bring),
                options = bots.filter { it.canSend && it.id !in present }.map { bot ->
                    PickOption(bot.id, bot.name) { BotCharacter(bot.look, 34.dp, seed = bot.id) }
                },
                onDone = { ids ->
                    picker = null
                    room.change({ it.addGroupBots(groupId, ids) }) { model.refreshDirectory() }
                },
                onDismiss = { picker = null },
            )
        }
    }
}

@Composable
fun GroupRoomContent(
    group: GroupSummary,
    members: List<BotProfile>,
    state: GroupRoomState,
    draft: String,
    onDraftChange: (String) -> Unit,
    dictating: Boolean,
    onDictate: () -> Unit,
    onSend: () -> Unit,
    onBack: () -> Unit,
    onInfo: () -> Unit,
    onCopy: (String) -> Unit,
    onRetry: (String) -> Unit = {},
    cast: RoomCast = RoomCast(members, members, state.members),
    /** Report someone else's message with one of [FriendsProtocol.REPORT_REASONS]. */
    onReport: (GroupMessage, String) -> Unit = { _, _ -> },
) {
    val palette = LocalPalette.current
    val density = LocalDensity.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var composerHeight by remember { mutableStateOf(96.dp) }
    val list = rememberLazyListState()
    // Local echoes are shown as user rows after the server's messages until the server lists them.
    val failed = state.pending.filter { it.failed }.map { it.id }.toSet()
    val sendingIds = state.pending.filterNot { it.failed }.map { it.id }.toSet()
    val timeline = state.messages + state.pending.map { GroupMessage(it.id, "user", null, it.text, it.createdAt, it.requestId) }
    val separators = remember(timeline) { Timeline.separators(timeline.map { it.createdAt }) }
    var followsLatest by remember(group.id) { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow {
            list.isScrollInProgress to (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset < 24)
        }.collect { (scrolling, atEnd) -> if (scrolling) followsLatest = atEnd }
    }
    LaunchedEffect(timeline.size, state.drafts.size) {
        if (followsLatest && (timeline.isNotEmpty() || state.drafts.isNotEmpty())) list.animateScrollToItem(0)
    }
    val scrolledUp by remember {
        derivedStateOf {
            (timeline.isNotEmpty() || state.drafts.isNotEmpty()) &&
                (list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 240)
        }
    }
    val query = Mentions.activeQuery(draft)
    val suggestions = query?.let { q -> mentionOptions(cast, q) }.orEmpty()
    val headcount = members.size + if (group.collaborative) cast.members?.people.orEmpty().size else 0
    fun mentionChip(bot: BotProfile) {
        haptics.tap()
        val prefix = if (draft.isEmpty() || draft.endsWith(" ")) "" else " "
        onDraftChange("$draft$prefix@${bot.name} ")
    }

    Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                titleInset = 64.dp,
                leading = { BackOrDrawerButton(onBack) },
                trailing = {
                    IconButton(onClick = onInfo) { Icon(Icons.Outlined.Info, contentDescription = stringResource(R.string.groups_info)) }
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GroupCharacter(members.map { it.id to it.look }, 30.dp)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(group.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            pluralStringResource(R.plurals.groups_member_count, headcount, headcount),
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.secondary,
                        )
                    }
                }
            }
            state.goal?.takeIf { group.isOwner }?.let { goal ->
                Row(
                    Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(palette.surface)
                        .clickable(onClick = onInfo)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Flag, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        goal.title,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (timeline.isEmpty() && state.drafts.isEmpty()) {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 24.dp, end = 24.dp, bottom = composerHeight + 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy((-10).dp)) {
                        members.take(5).forEach { bot ->
                            BotCharacter(bot.look, 60.dp, seed = bot.id)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringResource(R.string.groups_start),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.secondary,
                        textAlign = TextAlign.Center,
                    )
                    val callable = members.filter { bot -> cast.groupBots[bot.id]?.let { it.mine || it.acceptsGuests } != false }
                    if (callable.isNotEmpty()) {
                        Spacer(Modifier.height(18.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(callable.take(6), key = { it.id }) { member ->
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(20.dp))
                                        .background(palette.surface)
                                        .clickable { mentionChip(member) }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BotCharacter(member.look, 20.dp, seed = member.id)
                                    Spacer(Modifier.width(6.dp))
                                    Text("@${member.name}", style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    state = list,
                    reverseLayout = true,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = composerHeight + 12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.Bottom),
                    modifier = Modifier.weight(1f).fillMaxWidth().dismissKeyboardOnTapInside(),
                ) {
                    items(state.drafts.asReversed(), key = { "draft-" + it.agentId }) { draft ->
                        BotMessage(cast, draft.agentId, draft.text, live = true)
                    }
                    itemsIndexed(timeline.asReversed(), key = { _, message -> message.id }) { index, message ->
                        Column {
                            if (separators.getOrElse(timeline.lastIndex - index) { false }) TimeSeparator(message.createdAt)
                            when {
                                message.role == "event" -> EventLine(message.text)
                                message.role == "user" && !message.fromMe -> {
                                    val person = cast.people[message.senderId]
                                        ?: GroupPerson(message.senderId.orEmpty(), message.senderId.orEmpty())
                                    MessageMenu(message.text, onCopy, onReport = { reason -> onReport(message, reason) }) {
                                        PersonMessage(person, message.text)
                                    }
                                }
                                else -> MessageMenu(message.text, onCopy) {
                                    when (message.role) {
                                        "user" -> UserMessage(
                                            message.text,
                                            sending = message.id in sendingIds,
                                            failed = message.id in failed,
                                            onRetry = {
                                                haptics.tap()
                                                message.requestId?.let(onRetry)
                                            },
                                        )
                                        "error" -> Text(
                                            message.text,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.padding(start = 40.dp),
                                        )
                                        else -> BotMessage(
                                            cast,
                                            message.agentId.orEmpty(),
                                            message.text,
                                            live = false,
                                            guest = ServerProtocol.isGuestTurn(
                                                message,
                                                cast.groupBots[message.agentId],
                                                state.messages,
                                                group.collaborative,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = scrolledUp,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = composerHeight + 12.dp),
        ) {
            IconButton(
                onClick = {
                    haptics.tap()
                    followsLatest = true
                    scope.launch { list.animateScrollToItem(0) }
                },
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(palette.raised),
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.chat_jump_latest))
            }
        }
        BottomFade(composerHeight + 16.dp, Modifier.align(Alignment.BottomCenter))
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { composerHeight = with(density) { it.height.toDp() } }
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            if (suggestions.isNotEmpty()) {
                MentionPicker(suggestions, sections = group.collaborative) { token ->
                    haptics.tap()
                    onDraftChange(draft.dropLast(query!!.length + 1) + "@" + token + " ")
                }
            }
            Composer(
                text = draft,
                onTextChange = onDraftChange,
                images = emptyList(),
                onRemoveImage = {},
                streaming = false,
                dictating = dictating,
                placeholder = stringResource(R.string.groups_placeholder),
                onPickPhotos = {},
                onTakePhoto = {},
                onSend = onSend,
                onStop = {},
                onDictate = onDictate,
                allowPhotos = false,
            )
        }
    }
}

/** One line of the @ picker: a person (notified) or a Bot (called; others' Bots run as guests, closed ones can't). */
sealed interface MentionOption {
    val token: String

    data class Person(val person: GroupPerson, override val token: String) : MentionOption
    /** [owner]: the name of whoever brought someone else's Bot. */
    data class Bot(val bot: BotProfile, val owner: String?, val theirs: Boolean, val closed: Boolean) : MentionOption {
        override val token: String get() = bot.name
    }
}

/** People first, then my Bots, then other people's Bots, filtered by what follows the `@`. */
fun mentionOptions(cast: RoomCast, query: String): List<MentionOption> {
    fun matches(name: String, id: String) = name.startsWith(query, ignoreCase = true) || id.startsWith(query)
    val people = cast.mentionable.filter { matches(it.displayName, it.lynxceId) }.map { MentionOption.Person(it, cast.token(it)) }
    val bots = cast.bots.filter { matches(it.name, it.id) }.map { bot ->
        val info = cast.groupBots[bot.id]
        val theirs = info != null && !info.mine
        MentionOption.Bot(bot, cast.ownerOf(bot.id), theirs, closed = theirs && info?.acceptsGuests == false)
    }
    return people + bots.filterNot { it.theirs } + bots.filter { it.theirs }
}

@Composable
private fun MentionPicker(options: List<MentionOption>, sections: Boolean, onPick: (String) -> Unit) {
    val palette = LocalPalette.current
    Column(
        Modifier
            .padding(bottom = 8.dp)
            .heightIn(max = 300.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(palette.raised)
            .verticalScroll(rememberScrollState()),
    ) {
        var section: Int? = null
        options.forEach { option ->
            val heading = when {
                option is MentionOption.Person -> R.string.groups_mention_people
                option is MentionOption.Bot && option.theirs -> R.string.groups_mention_theirs
                else -> R.string.groups_mention_mine
            }
            if (sections && heading != section) {
                section = heading
                Text(
                    stringResource(heading),
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.secondary,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
                )
            }
            val closed = option is MentionOption.Bot && option.closed
            Row(
                Modifier
                    .fillMaxWidth()
                    .alpha(if (closed) 0.45f else 1f)
                    .clickable(enabled = !closed) { onPick(option.token) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (option) {
                    is MentionOption.Person -> {
                        PersonAvatar(option.person, 26.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(option.person.displayName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (sections) Hint(stringResource(R.string.groups_mention_person))
                    }
                    is MentionOption.Bot -> {
                        BotCharacter(option.bot.look, 26.dp, seed = option.bot.id)
                        Spacer(Modifier.width(10.dp))
                        Text(option.owner?.let { stringResource(R.string.groups_bot_of, it, option.bot.name) } ?: option.bot.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (sections) {
                            Hint(
                                stringResource(
                                    when {
                                        option.closed -> R.string.groups_mention_closed
                                        option.theirs -> R.string.groups_mention_guest_hint
                                        else -> R.string.groups_mention_mine_hint
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = LocalPalette.current.secondary, modifier = Modifier.padding(start = 8.dp))
}

@Composable
fun PersonAvatar(person: GroupPerson, size: Dp) {
    AccountAvatar(person.displayName.ifBlank { "?" }, person.avatarUrl.ifBlank { null }, size)
}

/** A system line: someone joined or left, brought or took a Bot. */
@Composable
private fun EventLine(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = LocalPalette.current.secondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
    )
}

/** Long-press: copy; for someone else's message also report it (one of five reasons). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageMenu(text: String, onCopy: (String) -> Unit, onReport: ((String) -> Unit)? = null, content: @Composable () -> Unit) {
    val haptics = rememberHaptics()
    var menu by remember { mutableStateOf(false) }
    var reasons by remember { mutableStateOf(false) }
    val labels = listOf(
        R.string.friends_reason_0, R.string.friends_reason_1, R.string.friends_reason_2, R.string.friends_reason_3, R.string.friends_reason_4,
    )
    Box(Modifier.combinedClickable(onClick = {}, onLongClick = { haptics.longPress(); reasons = false; menu = true })) {
        content()
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (!reasons) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.common_copy)) },
                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                    onClick = {
                        menu = false
                        onCopy(text)
                    },
                )
                if (onReport != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.groups_report_title)) },
                        leadingIcon = { Icon(Icons.Outlined.Report, null) },
                        onClick = { reasons = true },
                    )
                }
            } else {
                Text(
                    stringResource(R.string.groups_report_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalPalette.current.secondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
                labels.forEachIndexed { index, label ->
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        onClick = {
                            menu = false
                            onReport?.invoke(FriendsProtocol.REPORT_REASONS[index])
                        },
                    )
                }
            }
        }
    }
}

/** The user's message; a local echo is dimmed while sending, and a failed one offers a retry. */
@Composable
private fun UserMessage(text: String, sending: Boolean = false, failed: Boolean = false, onRetry: () -> Unit = {}) {
    val palette = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(start = 48.dp), horizontalAlignment = Alignment.End) {
        Text(
            text,
            style = chatText(MaterialTheme.typography.bodyLarge),
            modifier = Modifier
                .alpha(if (sending) 0.7f else 1f)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.surface)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
        if (failed) {
            Row(
                Modifier
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.groups_not_sent), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Someone else's message: on the left, with their avatar and name. */
@Composable
private fun PersonMessage(person: GroupPerson, text: String) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(end = 48.dp)) {
        PersonAvatar(person, 30.dp)
        Spacer(Modifier.width(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(person.displayName, style = MaterialTheme.typography.labelLarge, color = palette.secondary)
            Text(
                text,
                style = chatText(MaterialTheme.typography.bodyLarge),
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.surface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun BotMessage(cast: RoomCast, agentId: String, text: String, live: Boolean, guest: Boolean = false) {
    val palette = LocalPalette.current
    val bot = cast.known.firstOrNull { it.id == agentId }
    val name = bot?.name ?: agentId
    Row(Modifier.fillMaxWidth()) {
        BotCharacter(bot?.look ?: Look.fallback, 30.dp, motion = if (live) BotMotion.Working else BotMotion.Idle, seed = agentId)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    cast.ownerOf(agentId)?.let { stringResource(R.string.groups_bot_of, it, name) } ?: name,
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (guest) Tag(stringResource(R.string.groups_guest))
            }
            if (text.isBlank()) TypingDots(Modifier.padding(top = 6.dp)) else MarkdownText(text)
        }
    }
}

@Composable
private fun Tag(text: String) {
    val palette = LocalPalette.current
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = palette.secondary,
        modifier = Modifier
            .padding(start = 6.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(palette.raised)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupInfoSheet(
    group: GroupSummary,
    cast: RoomCast,
    state: GroupRoomState,
    /** Friends are available here (Octop Bot cloud). */
    canInviteFriends: Boolean,
    onInvite: () -> Unit,
    onBringBots: () -> Unit,
    onRemovePerson: (GroupPerson) -> Unit,
    onRemoveBot: (GroupBot) -> Unit,
    onLeave: () -> Unit,
    onAllowInvite: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalPalette.current
    val owner = group.isOwner
    val roster = state.members
    val showPeople = roster != null && (group.collaborative || roster.canInvite)
    /** A remove or leave waiting for confirmation. */
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = palette.surface, contentColor = palette.text) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(group.name, style = MaterialTheme.typography.titleLarge)
            // Goals run on the owner's account; groups with friends get them later.
            if (owner && !group.collaborative) {
                InfoTitle(stringResource(R.string.groups_goal))
                Text(state.goal?.let { "${it.title} · ${it.status}" } ?: stringResource(R.string.groups_no_goal), style = MaterialTheme.typography.bodyLarge)
            }
            if (showPeople) {
                InfoTitle(stringResource(R.string.groups_people_title, roster.people.size))
                roster.people.forEach { person ->
                    val question = stringResource(R.string.groups_remove_confirm, person.displayName)
                    InfoRow(
                        avatar = { PersonAvatar(person, 28.dp) },
                        name = person.displayName,
                        tags = listOfNotNull(
                            stringResource(R.string.groups_me).takeIf { person.isMe },
                            stringResource(R.string.groups_owner).takeIf { person.isOwner },
                            stringResource(R.string.groups_pending).takeIf { person.pending },
                        ),
                        onRemove = if (owner && !person.isOwner) ({ confirm = Confirm(question, leave = false) { onRemovePerson(person) } }) else null,
                    )
                }
                if (roster.canInvite && canInviteFriends) ActionRow(Icons.Rounded.PersonAdd, stringResource(R.string.groups_invite), onInvite)
                if (owner) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.groups_allow_invite), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Switch(checked = roster.allowMemberInvite, onCheckedChange = onAllowInvite)
                    }
                }
            }
            InfoTitle(if (showPeople) stringResource(R.string.groups_bots_title, cast.bots.size) else stringResource(R.string.groups_members))
            cast.bots.forEach { bot ->
                val info = cast.groupBots[bot.id]
                val question = stringResource(R.string.groups_remove_confirm, bot.name)
                InfoRow(
                    avatar = { BotCharacter(bot.look, 28.dp, seed = bot.id) },
                    name = bot.name,
                    subtitle = cast.ownerOf(bot.id)?.takeIf { showPeople }?.let { stringResource(R.string.groups_brought_by, it) },
                    tags = listOfNotNull(stringResource(R.string.groups_admin).takeIf { bot.id == group.adminId }),
                    onRemove = if (showPeople && info != null && (owner || info.mine)) ({ confirm = Confirm(question, leave = false) { onRemoveBot(info) } }) else null,
                )
            }
            if (showPeople) ActionRow(Icons.Rounded.Add, stringResource(R.string.groups_bring_bots), onBringBots)
            if (owner) {
                InfoTitle(stringResource(R.string.groups_memory))
                if (state.memory.isBlank()) {
                    Text(stringResource(R.string.groups_memory_empty), color = palette.secondary)
                } else {
                    MarkdownText(state.memory)
                }
            } else {
                val title = stringResource(R.string.groups_leave_title, group.name)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.groups_leave),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.raised)
                        .clickable { confirm = Confirm(title, leave = true, onLeave) }
                        .padding(vertical = 14.dp),
                )
            }
            Spacer(Modifier.padding(bottom = 16.dp))
        }
    }
    confirm?.let { (question, leaving, action) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = if (leaving) ({ Text(question) }) else null,
            text = { Text(if (leaving) stringResource(R.string.groups_leave_confirm) else question) },
            confirmButton = {
                TextButton(onClick = { confirm = null; action() }) {
                    Text(stringResource(if (leaving) R.string.groups_leave else R.string.groups_remove), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

private data class Confirm(val question: String, val leave: Boolean, val action: () -> Unit)

@Composable
private fun InfoRow(
    avatar: @Composable () -> Unit,
    name: String,
    subtitle: String? = null,
    tags: List<String> = emptyList(),
    onRemove: (() -> Unit)? = null,
) {
    val palette = LocalPalette.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        avatar()
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                tags.forEach { Tag(it) }
            }
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.secondary)
        }
        if (onRemove != null) {
            IconButton(onClick = onRemove) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.groups_remove) + " " + name, tint = palette.secondary)
            }
        }
    }
}

@Composable
private fun ActionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    val palette = LocalPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).clip(CircleShape).background(palette.raised), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = palette.text, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun InfoTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = LocalPalette.current.secondary, modifier = Modifier.padding(top = 8.dp))
}

class PickOption(val id: String, val name: String, val avatar: @Composable () -> Unit)

/** Pick several friends or Bots and add them. */
@Composable
private fun PickSheet(title: String, empty: String, options: List<PickOption>, onDone: (List<String>) -> Unit, onDismiss: () -> Unit) {
    val palette = LocalPalette.current
    var picked by remember { mutableStateOf(listOf<String>()) }
    FriendSheet(onDismiss, title) {
        if (options.isEmpty()) {
            Text(empty, style = MaterialTheme.typography.bodyMedium, color = palette.secondary)
        }
        options.forEach { option ->
            val selected = option.id in picked
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { picked = if (selected) picked - option.id else picked + option.id }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                option.avatar()
                Spacer(Modifier.width(12.dp))
                Text(option.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Checkbox(checked = selected, onCheckedChange = null)
            }
        }
        Button(
            onClick = { onDone(picked) },
            enabled = picked.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
        ) { Text(stringResource(R.string.groups_add)) }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF000000, heightDp = 800)
@Composable
private fun GroupRoomPreview() {
    val chief = BotProfile("chief", "Chief", look = Look.chief, isChief = true)
    val researcher = BotProfile("r1", "Researcher", look = Look("acorn", "violet"))
    val members = GroupMembers(
        people = listOf(GroupPerson("me", "Alex", role = "owner", isMe = true), GroupPerson("u2", "林晓")),
        bots = listOf(
            GroupBot("chief", "Chief", Look.chief, ownerId = "me"),
            GroupBot("r1", "Researcher", Look("acorn", "violet"), ownerId = "u2", mine = false),
        ),
    )
    OctopTheme(dark = true) {
        GroupRoomContent(
            group = GroupSummary("g", "Launch Team", null, listOf("chief", "r1"), replyMode = "mention_only", collaborative = true),
            members = listOf(chief, researcher),
            state = GroupRoomState(
                messages = listOf(
                    GroupMessage("0", "event", null, "林晓 joined", 0, event = "people"),
                    GroupMessage("1", "user", null, "@Researcher what do users say about onboarding?", 0, "q1", senderId = "u2", fromMe = false),
                    GroupMessage("2", "assistant", "r1", "Most feedback mentions the **sign-in step** being long.", 0, "q1"),
                ),
                drafts = listOf(GroupDraft("chief", "Let's shorten it to one screen and")),
                members = members,
            ),
            draft = "@",
            onDraftChange = {},
            dictating = false,
            onDictate = {},
            onSend = {},
            onBack = {},
            onInfo = {},
            onCopy = {},
        )
    }
}
