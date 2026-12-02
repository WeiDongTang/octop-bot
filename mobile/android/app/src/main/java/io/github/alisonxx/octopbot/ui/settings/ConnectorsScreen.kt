package io.github.alisonxx.octopbot.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.alisonxx.octopbot.ui.common.dismissKeyboardOnBlankTap
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.app.AppViewModel
import io.github.alisonxx.octopbot.app.SessionState
import io.github.alisonxx.octopbot.app.describe
import io.github.alisonxx.octopbot.net.AddMethod
import io.github.alisonxx.octopbot.net.ApiException
import io.github.alisonxx.octopbot.net.CatalogConnector
import io.github.alisonxx.octopbot.net.ConnectorField
import io.github.alisonxx.octopbot.net.ConnectorInstance
import io.github.alisonxx.octopbot.net.ConnectorState
import io.github.alisonxx.octopbot.net.ConnectorsProtocol
import io.github.alisonxx.octopbot.net.OAuthOutcome
import io.github.alisonxx.octopbot.net.ServerBackend
import io.github.alisonxx.octopbot.net.ServerConnectors
import io.github.alisonxx.octopbot.ui.common.BackButton
import io.github.alisonxx.octopbot.ui.common.LowBalanceColor
import io.github.alisonxx.octopbot.ui.common.TopBar
import io.github.alisonxx.octopbot.ui.common.TopBarTitle
import io.github.alisonxx.octopbot.ui.onboarding.FormField
import io.github.alisonxx.octopbot.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

// Settings → Connections (server mode): the account's connectors, shared by every Bot (mobile/PROTOCOL.md §E).

/** Adding [entry], or reconnecting [instance] (then the credentials are PATCHed onto it). */
private data class Connect(val entry: CatalogConnector, val instance: ConnectorInstance?)

/** A browser sign-in the screen is waiting on. */
private data class OAuthWait(val connect: Connect, val stateId: String)

private val CATEGORY_NAMES = mapOf(
    "office" to R.string.connectors_category_office,
    "knowledge" to R.string.connectors_category_knowledge,
    "travel" to R.string.connectors_category_travel,
    "productivity" to R.string.connectors_category_productivity,
    "media" to R.string.connectors_category_media,
    "professional" to R.string.connectors_category_professional,
    "self_hosted" to R.string.connectors_category_self_hosted,
)

private val SwitchGreen = Color(0xFF34C759)
private val OkGreen = Color(0xFF34C759)
/** After coming back from the browser, poll this much longer before giving up. */
private const val RETURN_GRACE_MS = 6_000L

@Composable
fun ConnectorsScreen(model: AppViewModel, onBack: () -> Unit) {
    val session by model.session.collectAsStateWithLifecycle()
    val server = (session as? SessionState.Ready)?.backend as? ServerBackend ?: return
    val api = remember(server) { ServerConnectors(server) }
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val palette = LocalPalette.current

    var instances by remember { mutableStateOf<List<ConnectorInstance>?>(null) }
    var catalog by remember { mutableStateOf<List<CatalogConnector>?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableStateOf(0) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var form by remember { mutableStateOf<Connect?>(null) }
    var wait by remember { mutableStateOf<OAuthWait?>(null) }
    var returnedAt by remember { mutableStateOf<Long?>(null) }
    var starting by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(api, reload) {
        loadError = null
        try {
            val loadedCatalog = api.catalog()
            instances = api.instances()
            catalog = loadedCatalog
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            loadError = resources.describe(error)
        }
    }

    fun openWeb(url: String?) {
        val target = url ?: api.webPage
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, target.toUri())) }
    }

    suspend fun finish(connect: Connect, credentials: JsonObject) {
        val instance = connect.instance
        if (instance != null) api.updateCredentials(instance.id, credentials)
        else api.create(connect.entry.kind, connect.entry.name, credentials)
        model.notice(resources.getString(R.string.connectors_done, connect.entry.name))
        reload++
    }

    fun connect(connect: Connect) {
        when (ConnectorsProtocol.method(connect.entry)) {
            AddMethod.OAuth -> {
                if (starting != null) return
                starting = connect.entry.kind
                scope.launch {
                    try {
                        val (url, state) = api.startOAuth(connect.entry.kind)
                        returnedAt = null
                        wait = OAuthWait(connect, state)
                        openBrowserSheet(context, url)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        model.notice(resources.describe(error))
                    } finally {
                        starting = null
                    }
                }
            }
            is AddMethod.Form -> form = connect
            AddMethod.Web -> openWeb(connect.entry.guideUrl)
        }
    }

    // A Custom Tab stops this activity; coming back means the user closed it (signed in or not).
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var away = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> away = true
                Lifecycle.Event.ON_START -> if (away) {
                    away = false
                    if (wait != null) returnedAt = System.currentTimeMillis()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Polls while the screen is open: up to 5 minutes, or briefly after the browser is closed.
    LaunchedEffect(wait) {
        val pending = wait ?: return@LaunchedEffect
        val started = System.currentTimeMillis()
        try {
            val outcome = ConnectorsProtocol.poll(
                fetch = {
                    try {
                        api.oauthPending(pending.stateId)
                    } catch (error: ApiException) {
                        if (error.kind == ApiException.Kind.Network) null else throw error
                    }
                },
                deadline = { minOf(started + ConnectorsProtocol.POLL_TIMEOUT_MS, returnedAt?.plus(RETURN_GRACE_MS) ?: Long.MAX_VALUE) },
                now = System::currentTimeMillis,
            )
            when (outcome) {
                is OAuthOutcome.Ok -> finish(pending.connect, outcome.credentials)
                is OAuthOutcome.Failed -> model.notice(outcome.message ?: resources.getString(R.string.connectors_oauth_failed))
                null -> if (returnedAt == null) model.notice(resources.getString(R.string.connectors_oauth_timeout))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            model.notice(resources.describe(error))
        }
        wait = null
    }

    Column(Modifier.fillMaxSize()) {
        TopBar(leading = { BackButton(onBack) }) { TopBarTitle(stringResource(R.string.settings_connections)) }
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .navigationBarsPadding(),
        ) {
            Text(
                stringResource(R.string.connectors_body),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.secondary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
            )
            val connected = instances
            val entries = catalog
            when {
                loadError != null -> Column(Modifier.padding(vertical = 16.dp)) {
                    Text(loadError.orEmpty(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { reload++ }) { Text(stringResource(R.string.chat_retry), color = palette.text) }
                }
                connected == null || entries == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
                else -> {
                    val colors = entries.associate { it.kind to it.color }
                    SectionTitle(stringResource(R.string.connectors_connected))
                    Card {
                        if (connected.isEmpty()) {
                            Text(
                                stringResource(R.string.connectors_connected_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.secondary,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                        connected.forEachIndexed { index, instance ->
                            if (index > 0) Divider()
                            val state = ConnectorsProtocol.state(instance)
                            ConnectorRow(
                                kind = instance.kind,
                                name = instance.displayName,
                                color = colors[instance.kind],
                                subtitle = stringResource(
                                    when (state) {
                                        ConnectorState.Available -> R.string.connectors_state_available
                                        ConnectorState.Off -> R.string.connectors_state_off
                                        ConnectorState.Attention -> R.string.connectors_state_attention
                                    },
                                ),
                                subtitleColor = if (state == ConnectorState.Attention) LowBalanceColor else null,
                                onClick = { selectedId = instance.id },
                            ) { Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.secondary) }
                        }
                    }
                    ConnectorsProtocol.addable(entries, connected).forEach { (category, group) ->
                        SectionTitle(CATEGORY_NAMES[category]?.let { stringResource(it) } ?: category.ifBlank { stringResource(R.string.connectors_add) })
                        Card {
                            group.forEachIndexed { index, entry ->
                                if (index > 0) Divider()
                                val web = ConnectorsProtocol.method(entry) == AddMethod.Web
                                ConnectorRow(entry.kind, entry.name, entry.color, entry.description, onClick = { connect(Connect(entry, null)) }) {
                                    when {
                                        starting == entry.kind -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                        web -> Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(stringResource(R.string.connectors_web_only), style = MaterialTheme.typography.labelMedium, color = palette.secondary)
                                            Spacer(Modifier.width(4.dp))
                                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, tint = palette.secondary, modifier = Modifier.size(16.dp))
                                        }
                                        else -> Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = palette.secondary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }

    val selected = instances?.firstOrNull { it.id == selectedId }
    if (selected != null) {
        InstanceSheet(
            instance = selected,
            color = catalog?.firstOrNull { it.kind == selected.kind }?.color,
            api = api,
            onDismiss = { selectedId = null },
            onChanged = { changed -> instances = instances?.map { if (it.id == changed.id) changed else it } },
            onReconnect = {
                selectedId = null
                val entry = catalog?.firstOrNull { it.kind == selected.kind }
                if (entry == null) openWeb(null) else connect(Connect(entry, selected))
            },
            onRemoved = {
                selectedId = null
                model.notice(resources.getString(R.string.connectors_removed, selected.displayName))
                reload++
            },
        )
    }
    form?.let { target ->
        val fields = (ConnectorsProtocol.method(target.entry) as? AddMethod.Form)?.fields.orEmpty()
        CredentialsDialog(
            connect = target,
            fields = fields,
            onDismiss = { form = null },
            onHowTo = { openWeb(target.entry.guideUrl) },
            onSave = { credentials -> finish(target, credentials); form = null },
        )
    }
    wait?.let { pending ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.connectors_connect_title, pending.connect.entry.name), style = MaterialTheme.typography.titleMedium) },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(14.dp))
                    Text(stringResource(R.string.connectors_oauth_waiting))
                }
            },
            confirmButton = { TextButton(onClick = { wait = null }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

/** OAuth pages open in a Custom Tab, so finishing comes back to the app; a plain browser if there is none. */
private fun openBrowserSheet(context: Context, url: String) {
    val uri = url.toUri()
    try {
        CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, uri)
    } catch (_: ActivityNotFoundException) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = LocalPalette.current.secondary,
        modifier = Modifier.padding(start = 16.dp, top = 22.dp, bottom = 6.dp),
    )
}

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(LocalPalette.current.surface), content = content)
}

@Composable
private fun Divider() {
    HorizontalDivider(color = LocalPalette.current.hairline.copy(alpha = 0.6f), modifier = Modifier.padding(start = 60.dp))
}

/**
 * The connector's logo (`drawable/connector_<kind>`, synced from the web app by
 * `mobile/scripts/sync-assets.sh`), or the catalog colour as a rounded square with the name's
 * first character when there is none.
 */
@Composable
private fun ConnectorBadge(kind: String, name: String, color: String?, size: Int = 32) {
    val context = LocalContext.current
    val logo = remember(kind) { ConnectorsProtocol.logoResource(context, kind) }
    if (logo != 0) {
        Image(
            painterResource(logo),
            contentDescription = null,
            modifier = Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.25f).dp)),
        )
        return
    }
    val fill = ConnectorsProtocol.argb(color)?.let { Color(it) } ?: LocalPalette.current.raised
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.25f).dp)).background(fill),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            ConnectorsProtocol.initial(name),
            color = if (color == null) LocalPalette.current.text else Color.White,
            fontWeight = FontWeight.Bold,
            style = if (size > 36) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
private fun ConnectorRow(
    kind: String,
    name: String,
    color: String?,
    subtitle: String,
    subtitleColor: Color? = null,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConnectorBadge(kind, name, color)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subtitleColor ?: LocalPalette.current.secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

/** Use in chats, Test, Reconnect and Disconnect for one connected account. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InstanceSheet(
    instance: ConnectorInstance,
    color: String?,
    api: ServerConnectors,
    onDismiss: () -> Unit,
    onChanged: (ConnectorInstance) -> Unit,
    onReconnect: () -> Unit,
    onRemoved: () -> Unit,
) {
    val palette = LocalPalette.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var toggling by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    /** (ok, text) of the last test or failed action. */
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    val state = ConnectorsProtocol.state(instance)

    fun setOpen(open: Boolean) {
        if (toggling) return
        toggling = true
        result = null
        onChanged(instance.copy(defaultOpen = open))
        scope.launch {
            try {
                api.setDefaultOpen(instance.id, open)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onChanged(instance)
                result = false to resources.describe(error)
            } finally {
                toggling = false
            }
        }
    }

    fun test() {
        if (testing) return
        testing = true
        result = null
        scope.launch {
            try {
                val (ok, error) = api.test(instance.id)
                result = ok to if (ok) resources.getString(R.string.connectors_test_ok) else error ?: resources.getString(R.string.connectors_test_failed)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                result = false to resources.describe(error)
            } finally {
                testing = false
            }
        }
    }

    fun remove() {
        removing = true
        result = null
        scope.launch {
            try {
                api.delete(instance.id)
                onRemoved()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                result = false to resources.describe(error)
            } finally {
                removing = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.background,
        contentColor = palette.text,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).navigationBarsPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) {
                ConnectorBadge(instance.kind, instance.displayName, color, 44)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(instance.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (state == ConnectorState.Attention) {
                        Text(stringResource(R.string.connectors_state_attention), style = MaterialTheme.typography.bodySmall, color = LowBalanceColor)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Card {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !toggling) { setOpen(!instance.defaultOpen) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.connectors_use_in_chats), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(
                        checked = instance.defaultOpen,
                        onCheckedChange = ::setOpen,
                        enabled = !toggling,
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = SwitchGreen, checkedBorderColor = SwitchGreen),
                    )
                }
            }
            Text(
                stringResource(R.string.connectors_use_in_chats_footer),
                style = MaterialTheme.typography.bodySmall,
                color = palette.secondary,
                modifier = Modifier.padding(start = 16.dp, top = 6.dp, end = 16.dp),
            )
            Spacer(Modifier.height(16.dp))
            Card {
                SheetAction(stringResource(R.string.connectors_test), busy = testing, onClick = ::test)
                HorizontalDivider(color = palette.hairline.copy(alpha = 0.6f), modifier = Modifier.padding(start = 16.dp))
                SheetAction(stringResource(R.string.connectors_reconnect), onClick = onReconnect)
                HorizontalDivider(color = palette.hairline.copy(alpha = 0.6f), modifier = Modifier.padding(start = 16.dp))
                SheetAction(stringResource(R.string.connectors_disconnect), busy = removing, danger = true) { confirmRemove = true }
            }
            result?.let { (ok, text) ->
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (ok) OkGreen else MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text(stringResource(R.string.connectors_disconnect_confirm, instance.displayName), style = MaterialTheme.typography.titleMedium) },
            text = { Text(stringResource(R.string.connectors_disconnect_body)) },
            confirmButton = {
                TextButton(onClick = { confirmRemove = false; remove() }) {
                    Text(stringResource(R.string.connectors_disconnect), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}

@Composable
private fun SheetAction(title: String, busy: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = !busy, onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            color = if (danger) MaterialTheme.colorScheme.error else LocalPalette.current.text,
            modifier = Modifier.weight(1f),
        )
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
}

/** The label of a built-in field (catalog fields bring their own). */
@Composable
private fun fieldLabel(field: ConnectorField): String {
    val base = field.label ?: when (field.key) {
        "token" -> stringResource(R.string.connectors_field_token)
        "api_key" -> "API Key"
        "client_id" -> "Client ID"
        "email" -> stringResource(R.string.connectors_field_email)
        "password" -> stringResource(R.string.connectors_field_password)
        else -> field.key
    }
    return if (field.required) base else stringResource(R.string.connectors_optional, base)
}

/** The credentials form: the hint, a "How to get it" link, the fields, and Save. */
@Composable
private fun CredentialsDialog(
    connect: Connect,
    fields: List<ConnectorField>,
    onDismiss: () -> Unit,
    onHowTo: () -> Unit,
    onSave: suspend (JsonObject) -> Unit,
) {
    val palette = LocalPalette.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val values = remember { mutableStateMapOf<String, String>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val canSave = ConnectorsProtocol.complete(fields, values)
    val entry = connect.entry

    fun save() {
        if (busy || !canSave) return
        busy = true
        error = null
        scope.launch {
            try {
                onSave(ConnectorsProtocol.credentials(fields, values))
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = resources.describe(failure)
            } finally {
                busy = false
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().dismissKeyboardOnBlankTap().background(MaterialTheme.colorScheme.background).imePadding()) {
            TopBar(
                leading = { IconButton(onClick = onDismiss, enabled = !busy) { Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_cancel)) } },
                trailing = {
                    if (busy) {
                        CircularProgressIndicator(Modifier.padding(end = 16.dp).size(20.dp), strokeWidth = 2.dp)
                    } else {
                        TextButton(onClick = ::save, enabled = canSave) {
                            Text(stringResource(R.string.connectors_save), fontWeight = FontWeight.SemiBold, color = if (canSave) palette.text else palette.secondary)
                        }
                    }
                },
            ) {
                TopBarTitle(stringResource(if (connect.instance != null) R.string.connectors_reconnect_title else R.string.connectors_connect_title, entry.name))
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                    ConnectorBadge(entry.kind, entry.name, entry.color, 40)
                    Spacer(Modifier.width(12.dp))
                    Text(entry.description, style = MaterialTheme.typography.bodyMedium, color = palette.secondary)
                }
                entry.authHint?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (entry.guideUrl != null) {
                    Row(
                        Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onHowTo).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.connectors_how_to), style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                    }
                }
                fields.forEachIndexed { index, field ->
                    val last = index == fields.lastIndex
                    FormField(
                        values[field.key].orEmpty(),
                        { values[field.key] = it; error = null },
                        fieldLabel(field),
                        keyboardType = when {
                            field.type == "url" -> KeyboardType.Uri
                            field.key == "email" -> KeyboardType.Email
                            else -> KeyboardType.Text
                        },
                        password = field.secret,
                        imeAction = if (last) ImeAction.Done else ImeAction.Next,
                        onDone = ::save,
                        placeholder = field.placeholder,
                    )
                    val help = field.help ?: if (field.type == "tags") stringResource(R.string.connectors_tags_hint) else null
                    help?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = palette.secondary, modifier = Modifier.padding(start = 4.dp)) }
                }
                error?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(palette.surface).padding(12.dp).fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
