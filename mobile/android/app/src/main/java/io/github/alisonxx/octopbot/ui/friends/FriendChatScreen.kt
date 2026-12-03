package io.github.alisonxx.octopbot.ui.friends

import android.content.ClipData
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.app.FriendChatRoom
import io.github.alisonxx.octopbot.app.AppViewModel
import io.github.alisonxx.octopbot.app.SessionState
import io.github.alisonxx.octopbot.media.Photos
import io.github.alisonxx.octopbot.model.ImageAttachment
import io.github.alisonxx.octopbot.model.Timeline
import io.github.alisonxx.octopbot.net.FriendMessage
import io.github.alisonxx.octopbot.net.FriendsProtocol
import io.github.alisonxx.octopbot.net.Person
import io.github.alisonxx.octopbot.ui.chat.Composer
import io.github.alisonxx.octopbot.ui.chat.ImageViewer
import io.github.alisonxx.octopbot.ui.chat.TimeSeparator
import io.github.alisonxx.octopbot.ui.chat.cameraUri
import io.github.alisonxx.octopbot.ui.chat.rememberDictation
import io.github.alisonxx.octopbot.ui.common.BackOrDrawerButton
import io.github.alisonxx.octopbot.ui.common.BottomFade
import io.github.alisonxx.octopbot.ui.common.TopBar
import io.github.alisonxx.octopbot.ui.common.chatText
import io.github.alisonxx.octopbot.ui.common.dismissKeyboardOnTapInside
import io.github.alisonxx.octopbot.ui.common.rememberHaptics
import io.github.alisonxx.octopbot.ui.theme.LocalPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A one-to-one chat with a Lynxce friend (the same chat as in the Lynxce app). */
@Composable
fun FriendChatScreen(model: AppViewModel, friendId: String, onProfile: () -> Unit) {
    val api by model.friends.api.collectAsState()
    val friendsApi = api ?: return
    val session by model.session.collectAsStateWithLifecycle()
    val backend = (session as? SessionState.Ready)?.backend ?: return
    val room = viewModel(key = "friend-$friendId") { FriendChatRoom(friendsApi, model.friends, friendId, model) }
    val state by room.state.collectAsStateWithLifecycle()
    val friends by model.friends.friends.collectAsState()
    val friend = friends.firstOrNull { it.userId == friendId }
    val peer: Person? = friend ?: state.peer
    val name = peer?.shownName.orEmpty()
    val palette = LocalPalette.current
    val density = LocalDensity.current
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var draft by rememberSaveable(friendId) { mutableStateOf("") }
    val images = remember { mutableStateListOf<ImageAttachment>() }
    var viewing by remember { mutableStateOf<String?>(null) }
    var reporting by remember { mutableStateOf(false) }
    var emojiOpen by rememberSaveable(friendId) { mutableStateOf(false) }
    var composerHeight by remember { mutableStateOf(96.dp) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val list = rememberLazyListState()
    val copied = stringResource(R.string.common_copied)
    val photoFailed = stringResource(R.string.chat_photo_failed)
    val dictation = rememberDictation(model.voiceInput, backend) { heard ->
        draft = listOf(draft.trimEnd(), heard).filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun addPhotos(uris: List<Uri>) {
        scope.launch {
            for (uri in uris.take(4 - images.size)) {
                val photo = Photos.load(context, uri)
                if (photo == null) Toast.makeText(context, photoFailed, Toast.LENGTH_SHORT).show() else images += photo
            }
        }
    }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(4)) { addPhotos(it) }
    var cameraTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val target = cameraTarget
        if (saved && target != null) addPhotos(listOf(target.toUri()))
    }

    // A failed send puts its text back.
    LaunchedEffect(state.restoreDraft) {
        state.restoreDraft?.let { text ->
            if (draft.isEmpty()) draft = text
            room.draftRestored()
        }
    }
    // Read up to the newest message while the chat is on screen.
    val newest = state.rows.lastOrNull { !it.pending }?.id
    LifecycleResumeEffect(newest) {
        room.markRead()
        onPauseOrDispose {}
    }
    // New messages scroll into view; unsend links disappear when their two minutes are up.
    LaunchedEffect(state.rows.size) { if (state.rows.isNotEmpty() && list.firstVisibleItemIndex < 3) list.animateScrollToItem(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }

    val rows = state.rows
    val separators = remember(rows) { Timeline.separators(rows.map { it.at }) }
    Box(Modifier.fillMaxSize().imePadding()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                titleInset = 64.dp,
                leading = { BackOrDrawerButton {} },
                trailing = {
                    IconButton(onClick = onProfile) {
                        Icon(Icons.Outlined.AccountCircle, contentDescription = stringResource(R.string.friends_profile))
                    }
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    peer?.let { FriendAvatar(it, 30.dp) }
                    Spacer(Modifier.width(8.dp))
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            when {
                state.loading -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                }
                state.failed != null -> Column(
                    Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(state.failed.orEmpty(), color = palette.secondary, textAlign = TextAlign.Center)
                    TextButton(onClick = room::open) { Text(stringResource(R.string.chat_retry)) }
                }
                else -> LazyColumn(
                    state = list,
                    reverseLayout = true,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = composerHeight + 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom),
                    modifier = Modifier.weight(1f).fillMaxWidth().dismissKeyboardOnTapInside { emojiOpen = false },
                ) {
                    itemsIndexed(rows.asReversed(), key = { _, row -> row.clientMessageId ?: row.id }) { index, row ->
                        Column {
                            if (separators.getOrElse(rows.lastIndex - index) { false }) TimeSeparator(row.at)
                            FriendRow(
                                row = row,
                                mine = FriendsProtocol.isMine(row, friendId),
                                peer = peer,
                                name = name,
                                canRecall = !row.pending && now - row.at < FriendsProtocol.RECALL_WINDOW_MS,
                                onOpenImage = { viewing = it },
                                onCopy = { text ->
                                    haptics.tap()
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Octop Bot", text)))
                                        model.notice(copied)
                                    }
                                },
                                onRecall = { room.recall(row) },
                                onReport = { reporting = true },
                            )
                        }
                    }
                    if (rows.isEmpty()) item(key = "hello") {
                        Text(
                            stringResource(R.string.friends_say_hello, name),
                            color = palette.secondary,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        )
                    }
                    if (state.hasMore) item(key = "older") {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = room::older) { Text(stringResource(R.string.friends_older)) }
                        }
                    }
                }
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
            Composer(
                text = draft,
                onTextChange = { draft = it.take(4000) },
                images = images,
                onRemoveImage = { images.remove(it) },
                streaming = false,
                dictating = dictation.active,
                placeholder = stringResource(R.string.friends_input_placeholder, name),
                onPickPhotos = { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onTakePhoto = {
                    val uri = cameraUri(context)
                    cameraTarget = uri.toString()
                    takePhoto.launch(uri)
                },
                onSend = {
                    if (room.send(draft, images.toList())) {
                        haptics.tap()
                        draft = ""
                        images.clear()
                    }
                },
                onStop = {},
                onDictate = dictation.toggle,
                enabled = state.chatId != null,
                emojiOpen = emojiOpen,
                onEmojiOpenChange = { emojiOpen = it },
            )
            if (emojiOpen) {
                EmojiPanel(
                    onInsert = { draft = (draft + it).take(4000) },
                    onDelete = { draft = FriendsProtocol.dropLastCharacter(draft) },
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
    viewing?.let { ImageViewer(it) { viewing = null } }
    if (reporting && peer != null) ReportSheet(model, peer, onDismiss = { reporting = false })
}

private val clock = DateTimeFormatter.ofPattern("HH:mm")

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FriendRow(
    row: FriendMessage,
    mine: Boolean,
    peer: Person?,
    name: String,
    canRecall: Boolean,
    onOpenImage: (String) -> Unit,
    onCopy: (String) -> Unit,
    onRecall: () -> Unit,
    onReport: () -> Unit,
) {
    val palette = LocalPalette.current
    val haptics = rememberHaptics()
    if (row.recalled || row.senderKind == "system") {
        Text(
            when {
                !row.recalled -> row.content
                mine -> stringResource(R.string.friends_you_recalled)
                else -> stringResource(R.string.friends_they_recalled, name)
            },
            style = MaterialTheme.typography.labelMedium,
            color = palette.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
        return
    }
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = if (mine) 48.dp else 0.dp, end = if (mine) 0.dp else 48.dp),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (!mine && peer != null) {
            FriendAvatar(peer, 32.dp)
            Spacer(Modifier.width(8.dp))
        }
        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
            Box {
                Column(
                    Modifier
                        .alpha(if (row.pending) 0.7f else 1f)
                        .combinedClickable(onClick = {}, onLongClick = { if (!row.pending) { haptics.longPress(); menu = true } }),
                    horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    row.images.forEach { image ->
                        val url = image.url
                        if (url == null) {
                            Text(stringResource(R.string.friends_image_unavailable), style = MaterialTheme.typography.bodySmall, color = palette.secondary)
                        } else {
                            AsyncImage(
                                model = url,
                                contentDescription = stringResource(R.string.image_open),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 180.dp, height = 140.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(palette.raised)
                                    .clickable { onOpenImage(url) },
                            )
                        }
                    }
                    if (row.content.isNotEmpty()) {
                        Text(
                            row.content,
                            style = chatText(MaterialTheme.typography.bodyLarge),
                            color = if (mine) palette.onAccent else palette.text,
                            modifier = Modifier
                                .widthIn(max = 300.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (mine) palette.accent else palette.surface)
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                        )
                    }
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (row.content.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.common_copy)) },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null) },
                            onClick = { menu = false; onCopy(row.content) },
                        )
                    }
                    if (mine && canRecall) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.friends_recall)) },
                            leadingIcon = { Icon(Icons.Rounded.Undo, null) },
                            onClick = { menu = false; onRecall() },
                        )
                    }
                    if (!mine) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.friends_report), color = MaterialTheme.colorScheme.error) },
                            leadingIcon = { Icon(Icons.Rounded.Flag, null, tint = MaterialTheme.colorScheme.error) },
                            onClick = { menu = false; onReport() },
                        )
                    }
                }
            }
            Text(
                if (row.pending) stringResource(R.string.friends_sending)
                else Instant.ofEpochMilli(row.at).atZone(ZoneId.systemDefault()).format(clock),
                style = MaterialTheme.typography.labelSmall,
                color = palette.secondary,
                modifier = Modifier.padding(top = 3.dp, start = 4.dp, end = 4.dp),
            )
        }
    }
}
