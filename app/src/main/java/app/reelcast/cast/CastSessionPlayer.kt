@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.reelcast.cast

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * A Media3 [Player] that mirrors the TV cast session held by [CastManager].
 *
 * It does no playback itself. It lets a MediaSession (and so the media notification, the lock screen,
 * headset buttons and the phone's volume keys) show what the TV is playing and control it.
 */
class CastSessionPlayer(
    private val cast: CastManager,
    private val seekStepMs: () -> Long,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    /** Video frame used as artwork on the notification and lock screen. */
    var artwork: ByteArray? = null
        set(value) { field = value; invalidateState() }

    /** Call when the cast session changed so the notification and lock screen catch up. */
    fun refresh() = invalidateState()

    override fun getState(): State {
        val step = seekStepMs()
        val b = State.Builder()
            .setAvailableCommands(COMMANDS)
            .setDeviceInfo(DEVICE_INFO)
            .setSeekBackIncrementMs(step)
            .setSeekForwardIncrementMs(step)
        val s = cast.session.value ?: return b.setPlaybackState(Player.STATE_IDLE).build()

        val meta = MediaMetadata.Builder()
            .setTitle(s.media.title)
            .setDisplayTitle(s.media.title)
            .setArtist("On ${s.renderer.friendlyName}")
            .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
            .apply { artwork?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .build()
        val item = MediaItemData.Builder(s.media.uri.toString())
            .setMediaItem(
                MediaItem.Builder().setMediaId(s.media.uri.toString()).setUri(s.media.uri).setMediaMetadata(meta).build()
            )
            .setMediaMetadata(meta)
            .setDurationUs(if (s.durationMs > 0) s.durationMs * 1000 else C.TIME_UNSET)
            .setIsSeekable(true)
            .build()

        val (state, playWhenReady) = when (s.phase) {
            CastPhase.Connecting, CastPhase.WaitingForTv, CastPhase.Buffering -> Player.STATE_BUFFERING to true
            CastPhase.Playing -> Player.STATE_READY to true
            CastPhase.Paused -> Player.STATE_READY to false
            CastPhase.Stopped, CastPhase.Finished, CastPhase.Error -> Player.STATE_ENDED to false
        }
        val position = if (state == Player.STATE_READY && playWhenReady) {
            PositionSupplier.getExtrapolating(s.positionMs, 1f)
        } else {
            PositionSupplier.getConstant(s.positionMs)
        }
        return b.setPlaylist(listOf(item))
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(position)
            .setPlaybackState(state)
            .setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setDeviceVolume(s.volume ?: 0)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        cast.setPlaying(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (positionMs != C.TIME_UNSET) {
            val dur = cast.session.value?.durationMs ?: 0
            cast.seekTo(if (dur > 0) positionMs.coerceIn(0, dur - 1000) else positionMs.coerceAtLeast(0))
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        cast.stopCasting()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetDeviceVolume(deviceVolume: Int, flags: Int): ListenableFuture<*> {
        cast.setVolume(deviceVolume)
        return Futures.immediateVoidFuture()
    }

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        cast.setVolume((cast.session.value?.volume ?: 0) + VOLUME_STEP)
        return Futures.immediateVoidFuture()
    }

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> {
        cast.setVolume((cast.session.value?.volume ?: 0) - VOLUME_STEP)
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    companion object {
        private const val VOLUME_STEP = 2

        private val DEVICE_INFO = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMinVolume(0)
            .setMaxVolume(100)
            .build()

        private val COMMANDS = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_BACK,
                Player.COMMAND_SEEK_FORWARD,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_DEVICE_VOLUME,
                Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
                Player.COMMAND_RELEASE,
            )
            .build()
    }
}
