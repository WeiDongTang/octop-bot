package io.github.alisonxx.octopbot.ui.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.alisonxx.octopbot.R
import io.github.alisonxx.octopbot.net.FriendsProtocol
import io.github.alisonxx.octopbot.ui.theme.LocalPalette

/** Common emoji in a grid under the composer, where the keyboard would be; the corner button deletes back. */
@Composable
fun EmojiPanel(onInsert: (String) -> Unit, onDelete: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPalette.current
    Box(
        modifier
            .fillMaxWidth()
            .height(240.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(palette.raised),
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(8),
            contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 56.dp),
        ) {
            items(FriendsProtocol.EMOJI) { emoji ->
                Text(
                    emoji,
                    fontSize = 26.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onInsert(emoji) }
                        .padding(vertical = 6.dp),
                )
            }
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = palette.background,
            shadowElevation = 2.dp,
            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
        ) {
            IconButton(onClick = onDelete, modifier = Modifier.size(width = 56.dp, height = 40.dp)) {
                Icon(Icons.AutoMirrored.Outlined.Backspace, contentDescription = stringResource(R.string.friends_emoji_delete), tint = palette.text)
            }
        }
    }
}
