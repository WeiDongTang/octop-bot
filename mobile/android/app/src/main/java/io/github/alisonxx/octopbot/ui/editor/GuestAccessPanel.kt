package io.github.alisonxx.octopbot.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.net.ServerBackend
import io.github.alisonxx.octopbot.ui.theme.LocalPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** My Bot's switch for being @-mentioned by other people in my groups (open by default). */
@Composable
fun GuestAccessPanel(server: ServerBackend, botId: String, onError: (Throwable) -> Unit) {
    val palette = LocalPalette.current
    val scope = rememberCoroutineScope()
    var open by remember(botId) { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(botId) {
        try {
            open = server.botGuests(botId)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onError(error)
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(palette.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.groups_guests_toggle), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = open ?: true,
                enabled = open != null && !busy,
                onCheckedChange = { on ->
                    busy = true
                    scope.launch {
                        try {
                            open = server.setBotGuests(botId, on)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            onError(error)
                        } finally {
                            busy = false
                        }
                    }
                },
            )
        }
        Text(
            stringResource(R.string.groups_guests_help),
            style = MaterialTheme.typography.bodySmall,
            color = palette.secondary,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}
