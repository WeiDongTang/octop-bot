package io.github.alisonxx.octopbot.ui.friends

import android.content.ClipData
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.app.AppViewModel
import io.github.alisonxx.octopbot.net.FriendRequest
import io.github.alisonxx.octopbot.net.FriendsApi
import io.github.alisonxx.octopbot.net.FriendsProtocol
import io.github.alisonxx.octopbot.net.MyCard
import io.github.alisonxx.octopbot.net.Person
import io.github.alisonxx.octopbot.ui.common.shareText
import io.github.alisonxx.octopbot.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Run a friends call; a failure becomes the snackbar's localized message. */
internal fun CoroutineScope.attempt(model: AppViewModel, done: () -> Unit = {}, block: suspend () -> Unit) = launch {
    try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        model.failed(error)
    } finally {
        done()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FriendSheet(onDismiss: () -> Unit, title: String, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.surface,
        contentColor = palette.text,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                // A list that empties (the last unblock, a withdrawn request) must not shrink the sheet:
                // an expanded sheet whose content shrinks can slide away without being dismissed.
                .heightIn(min = 420.dp)
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
internal fun PersonLine(person: Person, subtitle: String? = null, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        FriendAvatar(person, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(person.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = LocalPalette.current.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing()
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = LocalPalette.current.secondary)
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun Tabs(first: Int, second: Int, onFirst: Boolean, onSelect: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf(first to true, second to false).forEachIndexed { index, (label, value) ->
            SegmentedButton(selected = onFirst == value, onClick = { onSelect(value) }, shape = SegmentedButtonDefaults.itemShape(index, 2)) {
                Text(stringResource(label))
            }
        }
    }
}

/**
 * Ask someone to be my friend, with an optional note; or the state of our relation. Shared by Add friend and
 * a stranger's profile. [onSent] gets whether Lynxce made us friends at once.
 */
@Composable
internal fun RequestBlock(model: AppViewModel, api: FriendsApi, card: Person, source: String?, onSent: (Boolean) -> Unit) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var note by remember(card.userId) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    when (card.relation) {
        "self" -> Hint(stringResource(R.string.friends_self))
        "friend" -> Text(stringResource(R.string.friends_already), color = Color(0xFF34C759), style = MaterialTheme.typography.labelLarge)
        "pending_out" -> Text(stringResource(R.string.friends_waiting), color = palette.secondary, style = MaterialTheme.typography.labelLarge)
        else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (card.relation != "pending_in") {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(120) },
                    placeholder = { Text(stringResource(R.string.friends_note_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Button(
                onClick = {
                    busy = true
                    scope.attempt(model, done = { busy = false }) { onSent(api.sendRequest(card.userId, note.trim(), source)) }
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.onAccent),
            ) {
                Text(stringResource(if (card.relation == "pending_in") R.string.friends_accept_them else R.string.friends_send_request))
            }
        }
    }
}

/** Add a friend by phone number or invite link, and share my own card. */
@Composable
fun AddFriendSheet(model: AppViewModel, onDismiss: () -> Unit, onOpenProfile: (String) -> Unit) {
    val api by model.friends.api.collectAsState()
    val friendsApi = api ?: return
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    var findTab by remember { mutableStateOf(true) }
    var phone by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    /** Searched: the card (or null when nobody matched) and how we found it. */
    var found by remember { mutableStateOf<Pair<Person?, String>?>(null) }
    var mine by remember { mutableStateOf<MyCard?>(null) }
    val badLink = stringResource(R.string.friends_bad_link)
    val copied = stringResource(R.string.friends_copied)
    val nowFriends = stringResource(R.string.friends_now_friends)
    val sent = stringResource(R.string.friends_sent)

    LaunchedEffect(findTab) {
        if (!findTab && mine == null) scope.attempt(model) { mine = friendsApi.myCard() }
    }
    fun search(byPhone: Boolean) {
        found = null
        val userId = if (byPhone) null else FriendsProtocol.parseFriendLink(link)
        if (!byPhone && userId == null) {
            model.notice(badLink)
            return
        }
        searching = true
        scope.attempt(model, done = { searching = false }) {
            found = if (byPhone) friendsApi.searchPhone(phone.trim()) to "phone" else friendsApi.card(userId!!) to "link"
        }
    }

    FriendSheet(onDismiss, stringResource(R.string.friends_add)) {
        Tabs(R.string.friends_find_tab, R.string.friends_my_card, findTab) { findTab = it }
        if (findTab) {
            SearchRow(
                value = phone,
                onValueChange = { phone = it.filter { c -> c.isDigit() || c in "+ -" }.take(20) },
                placeholder = stringResource(R.string.friends_phone_placeholder),
                action = stringResource(R.string.friends_search),
                keyboard = KeyboardType.Phone,
                busy = searching,
                onGo = { if (phone.isNotBlank()) search(true) },
            )
            SearchRow(
                value = link,
                onValueChange = { link = it },
                placeholder = stringResource(R.string.friends_link_placeholder),
                action = stringResource(R.string.friends_open),
                keyboard = KeyboardType.Uri,
                busy = false,
                onGo = { if (link.isNotBlank()) search(false) },
            )
            Hint(stringResource(R.string.friends_find_hint))
            found?.let { (card, source) ->
                if (card == null) {
                    Text(stringResource(R.string.friends_not_found), color = palette.secondary, style = MaterialTheme.typography.bodyMedium)
                } else {
                    PersonLine(card) {
                        TextButton(onClick = { onDismiss(); onOpenProfile(card.userId) }) { Text(stringResource(R.string.friends_profile)) }
                    }
                    RequestBlock(model, friendsApi, card, source) { auto ->
                        model.notice(if (auto) nowFriends else sent)
                        model.friends.refreshAll()
                        onDismiss()
                    }
                }
            }
        } else {
            val card = mine
            if (card == null) Loading() else {
                PersonLine(card.person)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { QrCode(card.qrPayload, 184) }
                Hint(stringResource(R.string.friends_qr_hint))
                Text(card.inviteUrl, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Octop Bot", card.inviteUrl)))
                            model.notice(copied)
                        }
                    }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.friends_copy_link)) }
                    OutlinedButton(onClick = { shareText(context, card.inviteUrl) }, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.friends_share_link))
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchRow(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    action: String,
    keyboard: KeyboardType,
    busy: Boolean,
    onGo: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            placeholder = { Text(placeholder) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onGo() }),
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else TextButton(onClick = onGo) { Text(action) }
    }
}

/** A QR code of [text], black on white so any scanner reads it in dark mode too. */
@Composable
fun QrCode(text: String, sizeDp: Int) {
    val matrix = remember(text) {
        runCatching { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 1)) }.getOrNull()
    } ?: return
    Canvas(
        Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(8.dp),
    ) {
        val cell = size.width / matrix.width
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

/** Friend requests I received and sent. */
@Composable
fun RequestsSheet(model: AppViewModel, onDismiss: () -> Unit, onProfile: (String) -> Unit) {
    val api by model.friends.api.collectAsState()
    val friendsApi = api ?: return
    val pending by model.friends.pendingRequests.collectAsState()
    val scope = rememberCoroutineScope()
    var inbox by remember { mutableStateOf(true) }
    var rows by remember { mutableStateOf<List<FriendRequest>?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(inbox, pending, reload) {
        try {
            rows = friendsApi.requests(inbox)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            rows = emptyList()
            model.failed(error)
        }
    }
    fun act(row: FriendRequest, action: suspend () -> Unit) {
        busy = row.id
        scope.attempt(model, done = { busy = null; reload++ }) {
            action()
            model.friends.refreshFriends()
            model.friends.refreshChats()
        }
    }
    FriendSheet(onDismiss, stringResource(R.string.friends_new)) {
        Tabs(R.string.friends_inbox, R.string.friends_outbox, inbox) { inbox = it; rows = null }
        val list = rows
        when {
            list == null -> Loading()
            list.isEmpty() -> Hint(stringResource(R.string.friends_no_requests))
            else -> list.forEach { row ->
                PersonLine(row.peer, row.message) {
                    TextButton(onClick = { onDismiss(); onProfile(row.peer.userId) }) { Text(stringResource(R.string.friends_profile)) }
                    when {
                        busy == row.id -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        row.status != "pending" -> Text(
                            when (row.status) {
                                "accepted" -> stringResource(R.string.friends_status_accepted)
                                "rejected" -> stringResource(R.string.friends_status_rejected)
                                "cancelled" -> stringResource(R.string.friends_status_cancelled)
                                else -> row.status
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = LocalPalette.current.secondary,
                        )
                        row.inbox -> Row {
                            TextButton(onClick = { act(row) { friendsApi.reject(row.id) } }) { Text(stringResource(R.string.friends_reject)) }
                            Button(
                                onClick = { act(row) { friendsApi.accept(row.id) } },
                                colors = ButtonDefaults.buttonColors(containerColor = LocalPalette.current.accent, contentColor = LocalPalette.current.onAccent),
                            ) { Text(stringResource(R.string.friends_accept)) }
                        }
                        else -> TextButton(onClick = { act(row) { friendsApi.cancel(row.id) } }) { Text(stringResource(R.string.friends_withdraw)) }
                    }
                }
            }
        }
    }
}

/** People I blocked. */
@Composable
fun BlockedSheet(model: AppViewModel, onDismiss: () -> Unit) {
    val api by model.friends.api.collectAsState()
    val friendsApi = api ?: return
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<Person>?>(null) }
    var reload by remember { mutableStateOf(0) }
    LaunchedEffect(reload) {
        try {
            rows = friendsApi.blocked()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            rows = emptyList()
            model.failed(error)
        }
    }
    FriendSheet(onDismiss, stringResource(R.string.friends_blocked_list)) {
        Hint(stringResource(R.string.friends_blocked_hint))
        val list = rows
        when {
            list == null -> Loading()
            list.isEmpty() -> Hint(stringResource(R.string.friends_no_blocked))
            else -> list.forEach { person ->
                PersonLine(person) {
                    OutlinedButton(onClick = {
                        scope.attempt(model, done = { reload++ }) {
                            friendsApi.unblock(person.userId)
                            model.friends.refreshFriends()
                        }
                    }) { Text(stringResource(R.string.friends_unblock)) }
                }
            }
        }
    }
}

/** Report someone to Lynxce: one of five reasons and optional details. */
@Composable
fun ReportSheet(model: AppViewModel, person: Person, onDismiss: () -> Unit) {
    val api by model.friends.api.collectAsState()
    val friendsApi = api ?: return
    val scope = rememberCoroutineScope()
    var reason by remember { mutableStateOf(0) }
    var details by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val reported = stringResource(R.string.friends_reported)
    val labels = listOf(
        R.string.friends_reason_0, R.string.friends_reason_1, R.string.friends_reason_2, R.string.friends_reason_3, R.string.friends_reason_4,
    )
    FriendSheet(onDismiss, stringResource(R.string.friends_report_title, person.displayName)) {
        Column(Modifier.clip(RoundedCornerShape(14.dp))) {
            labels.forEachIndexed { index, label ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .selectable(selected = reason == index, onClick = { reason = index }, role = Role.RadioButton)
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = reason == index, onClick = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        OutlinedTextField(
            value = details,
            onValueChange = { details = it.take(1000) },
            placeholder = { Text(stringResource(R.string.friends_report_details)) },
            minLines = 3,
            modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
        )
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = {
                busy = true
                scope.attempt(model, done = { busy = false }) {
                    friendsApi.report(person.userId, FriendsProtocol.REPORT_REASONS[reason], details.trim())
                    model.notice(reported)
                    onDismiss()
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = Color.White),
        ) { Text(stringResource(R.string.friends_report)) }
    }
}
