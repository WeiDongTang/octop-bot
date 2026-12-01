package io.github.alisonxx.octopbot.ui.onboarding

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.provider.Settings
import android.view.Surface
import android.view.TextureView
import androidx.annotation.RawRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

/**
 * The sign-in page's team, animated: a short silent clip (made from the launch art) played forward and back in a
 * loop. A TextureView, not a SurfaceView, so the page can fade its edges into the background. The clip has no sound
 * track and the player is muted, so it never takes audio focus from music the user is playing.
 */
@Composable
fun HeroVideo(@RawRes clip: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val loop = remember(clip) { LoopingClip(context, clip) }
    DisposableEffect(loop) { onDispose { loop.release() } }
    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            TextureView(viewContext).apply {
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) =
                        loop.attach(Surface(texture))

                    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                        loop.detach()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                }
            }
        },
    )
}

/** True when the user turned animations off (Developer options or Accessibility "Remove animations"). */
fun animationsOff(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/** One looping muted player; survives its surface going away and coming back (the app in the background). */
private class LoopingClip(context: Context, @RawRes clip: Int) {
    private val player = MediaPlayer()
    private var prepared = false
    private var surface: Surface? = null

    init {
        runCatching {
            player.setDataSource(context, Uri.parse("android.resource://${context.packageName}/$clip"))
            player.isLooping = true
            player.setVolume(0f, 0f)
            player.setOnPreparedListener {
                prepared = true
                if (surface != null) it.start()
            }
            player.prepareAsync()
        }
    }

    fun attach(next: Surface) {
        surface?.release()
        surface = next
        runCatching {
            player.setSurface(next)
            if (prepared) player.start()
        }
    }

    fun detach() {
        runCatching {
            if (prepared) player.pause()
            player.setSurface(null)
        }
        surface?.release()
        surface = null
    }

    fun release() {
        runCatching { player.release() }
        surface?.release()
        surface = null
    }
}
