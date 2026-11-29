package com.calmyjane.jaymusic.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.calmyjane.jaymusic.cache.MediaCache
import com.calmyjane.jaymusic.data.TrackEntity
import com.calmyjane.jaymusic.remote.ServerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

/** Everything the UI shows about playback. */
data class PlayerUiState(
    val connected: Boolean = false,
    val currentPath: String? = null,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val artwork: ByteArray? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val durationMs: Long = 0,
    val shuffle: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val queueSize: Int = 0,
    /** Changes whenever the queue or its order changes, so queue views refresh. */
    val queueVersion: Int = 0,
    /** Why the current song cannot be played, if it failed. */
    val error: String? = null,
) {
    val hasMedia: Boolean get() = currentPath != null

    // ByteArray uses identity equality; good enough for change detection here.
    override fun equals(other: Any?): Boolean = other is PlayerUiState &&
        connected == other.connected && currentPath == other.currentPath && title == other.title &&
        artist == other.artist && album == other.album && artwork === other.artwork &&
        isPlaying == other.isPlaying && isBuffering == other.isBuffering && durationMs == other.durationMs &&
        shuffle == other.shuffle && repeatMode == other.repeatMode && queueSize == other.queueSize &&
        queueVersion == other.queueVersion && error == other.error

    override fun hashCode(): Int = currentPath.hashCode() * 31 + isPlaying.hashCode()
}

/** Result of a play request; the UI shows a hint when songs had to be left out. */
sealed interface PlayResult {
    data object Started : PlayResult
    data class StartedOffline(val skipped: Int) : PlayResult
    data object NothingAvailable : PlayResult
    /** The song that was tapped is not on the phone and the NAS is not reachable. */
    data class NotAvailable(val title: String) : PlayResult
}

/**
 * UI-side handle to the [PlaybackService] through a [MediaController]. The controller connects
 * asynchronously within milliseconds; commands issued before that are queued.
 */
class PlayerConnection(
    private val context: Context,
    private val cache: MediaCache,
    private val connection: ServerConnection,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var controller: MediaController? = null
    private var queueVersion = 0
    private val pending = mutableListOf<(MediaController) -> Unit>()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) queueVersion++
            publish(player)
        }
    }

    fun connect() {
        if (controller != null) return
        scope.launch {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val c = MediaController.Builder(context, token).buildAsync().await()
            controller = c
            c.addListener(listener)
            publish(c)
            pending.forEach { it(c) }
            pending.clear()
        }
    }

    fun release() {
        controller?.removeListener(listener)
        controller?.release()
        controller = null
        _state.value = PlayerUiState()
    }

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null) action(c) else pending += action
    }

    private fun publish(player: Player) {
        val metadata = player.mediaMetadata
        val item = player.currentMediaItem
        _state.value = PlayerUiState(
            connected = true,
            currentPath = item?.mediaId,
            title = (metadata.title ?: item?.mediaMetadata?.title)?.toString().orEmpty(),
            artist = metadata.artist?.toString().orEmpty(),
            album = metadata.albumTitle?.toString().orEmpty(),
            artwork = metadata.artworkData,
            isPlaying = player.isPlaying,
            isBuffering = player.playbackState == Player.STATE_BUFFERING,
            durationMs = player.duration.coerceAtLeast(0),
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            queueSize = player.mediaItemCount,
            queueVersion = queueVersion,
            error = player.playerError?.let { e ->
                val name = (metadata.title ?: item?.mediaMetadata?.title)?.toString().orEmpty()
                "Could not play \"$name\" (${e.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')})"
            },
        )
    }

    /** Current position; polled by the UI while visible. */
    fun positionMs(): Long = controller?.currentPosition ?: 0

    /**
     * Plays [tracks] starting at [startIndex] (a random song if it is negative). The shuffle mode
     * is not changed: with shuffle on, the songs after the first one come in random order.
     * When offline, songs that are not on the phone are left out, so playback starts instantly
     * with what is available.
     */
    fun play(tracks: List<TrackEntity>, startIndex: Int = 0): PlayResult {
        if (tracks.isEmpty()) return PlayResult.NothingAvailable
        val (playable, skipped) = if (connection.mayStream) {
            tracks to 0
        } else {
            val available = tracks.filter { cache.isComplete(it.path) }
            available to (tracks.size - available.size)
        }
        if (playable.isEmpty()) return PlayResult.NothingAvailable
        val start = tracks.getOrNull(startIndex)
        val index = if (start == null) playable.indices.random() else playable.indexOfFirst { it.path == start.path }
        // Never start a different song than the one that was tapped.
        if (index < 0) return PlayResult.NotAvailable(start?.title.orEmpty())
        val startPath = playable[index].path
        val items = playable.map(MediaItems::from)
        withController { c ->
            c.setMediaItems(items, index, 0)
            // Lets the service remember the list order and shuffle it if shuffle is on.
            c.sendCustomCommand(
                SessionCommand(PlaybackService.CMD_NEW_LIST, Bundle.EMPTY),
                Bundle().apply { putString(PlaybackService.EXTRA_PATH, startPath) },
            )
            c.prepare()
            c.play()
        }
        return if (skipped > 0) PlayResult.StartedOffline(skipped) else PlayResult.Started
    }

    /** Plays [track] after the current song, also when shuffle is on. */
    fun playNext(track: TrackEntity) = withController { c ->
        if (c.mediaItemCount == 0) {
            play(listOf(track))
        } else {
            insertAfterCurrent(c, track)
        }
    }

    /** Plays [tracks] after the current song, in this order. */
    fun playNextAll(tracks: List<TrackEntity>) = withController { c ->
        if (tracks.isEmpty()) return@withController
        if (c.mediaItemCount == 0) {
            play(tracks)
            return@withController
        }
        c.addMediaItems(c.currentMediaItemIndex + 1, tracks.map(MediaItems::from))
        c.sendCustomCommand(SessionCommand(PlaybackService.CMD_MAKE_NEXT, Bundle.EMPTY), Bundle.EMPTY)
    }

    /** Appends [tracks] to the end of the queue. */
    fun addAllToQueue(tracks: List<TrackEntity>) = withController { c ->
        if (tracks.isEmpty()) return@withController
        if (c.mediaItemCount == 0) play(tracks) else c.addMediaItems(tracks.map(MediaItems::from))
    }

    /** Plays [track] now: jumps to it if it is in the queue, otherwise inserts it and jumps. */
    fun playNow(track: TrackEntity) = withController { c ->
        if (c.mediaItemCount == 0) {
            play(listOf(track))
            return@withController
        }
        val existing = (0 until c.mediaItemCount).firstOrNull { c.getMediaItemAt(it).mediaId == track.path }
        val index = existing ?: insertAfterCurrent(c, track)
        c.seekTo(index, 0)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    private fun insertAfterCurrent(c: MediaController, track: TrackEntity): Int {
        val index = c.currentMediaItemIndex + 1
        c.addMediaItem(index, MediaItems.from(track))
        // With shuffle on, the service moves the new item right behind the current one.
        c.sendCustomCommand(
            SessionCommand(PlaybackService.CMD_MAKE_NEXT, Bundle.EMPTY),
            Bundle().apply { putInt(PlaybackService.EXTRA_INDEX, index) },
        )
        return index
    }

    fun addToQueue(track: TrackEntity) = withController { c ->
        if (c.mediaItemCount == 0) play(listOf(track)) else c.addMediaItem(MediaItems.from(track))
    }

    fun togglePlayPause() = withController { c ->
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_IDLE) c.prepare()
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition(0)
            c.play()
        }
    }

    fun next() = withController { it.seekToNextMediaItem() }

    /** Restarts the song if more than 3 s in, otherwise goes to the previous song. */
    fun previous() = withController { it.seekToPrevious() }

    fun seekTo(positionMs: Long) = withController { it.seekTo(positionMs) }

    fun setShuffle(enabled: Boolean) = withController {
        it.sendCustomCommand(
            SessionCommand(if (enabled) PlaybackService.CMD_SHUFFLE_ON else PlaybackService.CMD_SHUFFLE_OFF, Bundle.EMPTY),
            Bundle.EMPTY,
        )
    }

    fun cycleRepeat() = withController {
        it.sendCustomCommand(SessionCommand(PlaybackService.CMD_CYCLE_REPEAT, Bundle.EMPTY), Bundle.EMPTY)
    }

    /** One song of the queue as shown in the queue view. */
    data class QueueEntry(val index: Int, val mediaId: String, val title: String, val artist: String, val isCurrent: Boolean)

    /**
     * The current song and the next [count] songs in play order (respecting shuffle), so the
     * queue view shows what will really play next.
     */
    fun upcoming(count: Int): List<QueueEntry> {
        val c = controller ?: return emptyList()
        // The controller's state can be briefly inconsistent while the service changes the queue
        // (e.g. fast shuffle taps); never let that take the screen down.
        return try {
            val timeline = c.currentTimeline
            if (timeline.isEmpty) return emptyList()
            val windowCount = timeline.windowCount
            val repeat = if (c.repeatMode == Player.REPEAT_MODE_ALL) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
            val result = mutableListOf<QueueEntry>()
            val seen = HashSet<Int>()
            var index = c.currentMediaItemIndex
            while (index in 0 until windowCount && index < c.mediaItemCount && seen.add(index) && result.size <= count) {
                val item = c.getMediaItemAt(index)
                result += QueueEntry(
                    index = index,
                    mediaId = item.mediaId,
                    title = item.mediaMetadata.title?.toString().orEmpty(),
                    artist = item.mediaMetadata.artist?.toString().orEmpty(),
                    isCurrent = index == c.currentMediaItemIndex,
                )
                index = timeline.getNextWindowIndex(index, repeat, c.shuffleModeEnabled)
            }
            result
        } catch (e: RuntimeException) {
            com.calmyjane.jaymusic.CrashLog.nonFatal("Reading the queue failed", e)
            emptyList()
        }
    }

    /**
     * Moves the song at queue index [from] next to the song at [to] in play order: after it when
     * [after], else before it. Works with and without shuffle.
     */
    fun moveInQueue(from: Int, to: Int, after: Boolean) = withController {
        it.sendCustomCommand(
            SessionCommand(PlaybackService.CMD_MOVE, Bundle.EMPTY),
            Bundle().apply {
                putInt(PlaybackService.EXTRA_FROM, from)
                putInt(PlaybackService.EXTRA_INDEX, to)
                putBoolean(PlaybackService.EXTRA_AFTER, after)
            },
        )
    }

    fun removeFromQueue(index: Int) = withController { it.removeMediaItem(index) }

    /**
     * Jumps to the queue entry [entry]. Its index is checked against its song first: if the queue
     * changed since the list was drawn (e.g. a song was removed), the song is looked up by id
     * instead, so a tap never starts a different song.
     */
    fun skipTo(entry: QueueEntry) = withController { c ->
        val count = c.mediaItemCount
        val index = if (entry.index in 0 until count && c.getMediaItemAt(entry.index).mediaId == entry.mediaId) {
            entry.index
        } else {
            (0 until count).firstOrNull { c.getMediaItemAt(it).mediaId == entry.mediaId } ?: return@withController
        }
        if (index == c.currentMediaItemIndex) return@withController
        com.calmyjane.jaymusic.CrashLog.note("Queue tap: ${entry.title} (#${entry.index}, playing #$index)")
        c.seekTo(index, 0)
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }
}
