package com.calmyjane.jaymusic.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.calmyjane.jaymusic.AppContainer
import com.calmyjane.jaymusic.AppVisibility
import com.calmyjane.jaymusic.CrashLog
import com.calmyjane.jaymusic.JayMusicApp
import com.calmyjane.jaymusic.R
import com.calmyjane.jaymusic.ui.MainActivity
import androidx.core.content.ContextCompat
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Plays music in the background and publishes the media session that drives the notification
 * and the big lock screen player (play/pause, previous, next, shuffle and repeat buttons).
 *
 * Responsiveness rules implemented here:
 * - Upcoming songs (in shuffle order, if enabled) are downloaded ahead of time.
 * - When offline, songs that are not on the phone are skipped instantly.
 * - When a song does not start within [STALL_TIMEOUT_MS] (slow server), the next downloaded song
 *   is played instead of waiting.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var container: AppContainer
    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null

    private var prefetchJob: Job? = null
    private var stallJob: Job? = null
    private var saveJob: Job? = null

    /** Song whose play was already counted, so it is counted once per listen. */
    private var countedPath: String? = null
    private var currentPath: String? = null
    private var currentItem: MediaItem? = null
    private val taggedPaths = HashSet<String>()
    private var consecutiveErrors = 0
    private var lastPlaybackState = Player.STATE_IDLE

    override fun onCreate() {
        super.onCreate()
        container = (application as JayMusicApp).container
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(container.mediaCache.playbackDataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Start playing after half a second of audio instead of the default 2.5 s.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(30_000, 120_000, 500, 1_500)
                    .build(),
            )
            .build()
        player.addListener(PlayerListener())

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        mediaSession = MediaSession.Builder(this, HistoryPlayer(player))
            .setSessionActivity(openApp)
            .setCallback(SessionCallback())
            .setMediaButtonPreferences(mediaButtons())
            .build()

        restoreQueue()
        startTicker()
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** elapsedRealtime when playback last stopped (pause, end); 0 while playing. */
    private var stoppedPlayingAt = 0L

    /**
     * Opens the big lock screen player when the screen turns off/on: while music plays, while it
     * was paused only a little while ago, or whenever the app itself was on screen.
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!container.settings.state.value.lockScreenPlayer) return
            if (player.mediaItemCount == 0) return
            val appVisible = AppVisibility.wasVisibleRecently()
            val recentlyPlaying = player.playWhenReady ||
                android.os.SystemClock.elapsedRealtime() - stoppedPlayingAt < RECENTLY_PLAYING_MS
            if (!appVisible && !recentlyPlaying) return
            when (intent.action) {
                // Locked from within the app: the player also stays after unlocking.
                Intent.ACTION_SCREEN_OFF -> LockScreenLauncher.onScreenOff(this@PlaybackService, stayAfterUnlock = appVisible)
                Intent.ACTION_SCREEN_ON -> LockScreenLauncher.onScreenOn(this@PlaybackService)
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = mediaSession?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        unregisterReceiver(screenReceiver)
        saveQueueNow()
        container.mediaCache.protectedPaths = emptySet()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        scope.cancel()
        super.onDestroy()
    }

    // Lock screen / notification buttons

    private fun mediaButtons(): List<CommandButton> {
        val shuffle = player.shuffleModeEnabled
        val shuffleButton = CommandButton.Builder(if (shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF)
            .setDisplayName(getString(if (shuffle) R.string.shuffle_on else R.string.shuffle_off))
            .setSessionCommand(SessionCommand(if (shuffle) CMD_SHUFFLE_OFF else CMD_SHUFFLE_ON, Bundle.EMPTY))
            .build()
        val repeatIcon = when (player.repeatMode) {
            Player.REPEAT_MODE_ONE -> CommandButton.ICON_REPEAT_ONE
            Player.REPEAT_MODE_ALL -> CommandButton.ICON_REPEAT_ALL
            else -> CommandButton.ICON_REPEAT_OFF
        }
        val repeatButton = CommandButton.Builder(repeatIcon)
            .setDisplayName("Repeat")
            .setSessionCommand(SessionCommand(CMD_CYCLE_REPEAT, Bundle.EMPTY))
            .build()
        // Previous and next are pinned to their usual places so shuffle/repeat never replace them.
        val previousButton = CommandButton.Builder(CommandButton.ICON_PREVIOUS)
            .setDisplayName("Previous")
            .setPlayerCommand(Player.COMMAND_SEEK_TO_PREVIOUS)
            .setSlots(CommandButton.SLOT_BACK)
            .build()
        val nextButton = CommandButton.Builder(CommandButton.ICON_NEXT)
            .setDisplayName("Next")
            .setPlayerCommand(Player.COMMAND_SEEK_TO_NEXT)
            .setSlots(CommandButton.SLOT_FORWARD)
            .build()
        return listOf(previousButton, nextButton, shuffleButton, repeatButton)
    }

    // Play history

    /**
     * Songs actually played (also ones skipped after a few seconds), most recent last, so
     * "previous" goes back in time, with and without shuffle, also across newly started lists.
     */
    private val history = ArrayDeque<MediaItem>()

    /**
     * Song the user picked directly (tap in the queue, "play now"). It is never skipped just
     * because it takes long to start: the user asked for exactly this song.
     */
    private var pickedPath: String? = null

    /** Picked song that was already retried once after a playback error. */
    private var retriedPath: String? = null

    /** Song we are going back to; its transition must not be added to the history. */
    private var backTarget: String? = null

    /**
     * Wanted play order while shuffle is on, as song ids. The queue itself always keeps the order
     * the list was started with (so turning shuffle off goes back to it); shuffle only sets
     * ExoPlayer's shuffle order. This list is re-applied whenever the queue changes, so the
     * "up next" songs never get reshuffled by themselves while skipping.
     */
    private var shuffleIds: MutableList<String> = mutableListOf()

    /** True while restoring the saved queue; its order must not be changed. */
    private var restoring = false

    /**
     * Wraps the player for the media session (app, notification, lock screen, headset):
     * "previous" returns to the song that was really played before, even if it is no longer in
     * the queue (it is put back right before the current song).
     */
    private inner class HistoryPlayer(player: Player) : ForwardingPlayer(player) {
        override fun seekToPrevious() {
            if (currentPosition > RESTART_THRESHOLD_MS || !goBackInHistory()) super.seekToPrevious()
        }

        override fun seekToPreviousMediaItem() {
            if (!goBackInHistory()) super.seekToPreviousMediaItem()
        }

        /** Only direct jumps from controllers arrive here; the service's own seeks bypass it. */
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            pickedPath = runCatching { player.getMediaItemAt(mediaItemIndex).mediaId }.getOrNull()
            retriedPath = null
            CrashLog.note("Jump to #$mediaItemIndex = ${describe(pickedPath)}")
            super.seekTo(mediaItemIndex, positionMs)
        }

        override fun hasPreviousMediaItem(): Boolean = history.isNotEmpty() || super.hasPreviousMediaItem()

        override fun getAvailableCommands(): Player.Commands {
            val commands = super.getAvailableCommands()
            return if (history.isNotEmpty() && player.mediaItemCount > 0) {
                commands.buildUpon().add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM).add(Player.COMMAND_SEEK_TO_PREVIOUS).build()
            } else {
                commands
            }
        }

        override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)
    }

    /**
     * Goes back to the last played song. It is placed right before the current song in play
     * order (inserted if it is not in the queue any more), so "next" afterwards returns to the
     * song we came from.
     */
    private fun goBackInHistory(): Boolean {
        if (player.mediaItemCount == 0) return false
        val currentId = player.currentMediaItem?.mediaId
        while (history.isNotEmpty()) {
            val item = history.removeLast()
            if (item.mediaId == currentId) continue
            // Offline, songs that are not on the phone cannot be played.
            if (!container.connection.mayStream && !container.mediaCache.isComplete(item.mediaId)) continue
            backTarget = item.mediaId
            val target = placeBeforeCurrent(item)
            player.seekTo(target, 0)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            return true
        }
        return false
    }

    /** Puts [item] directly before the current song in play order; returns its queue index. */
    private fun placeBeforeCurrent(item: MediaItem): Int {
        val existing = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == item.mediaId }
        if (player.shuffleModeEnabled) {
            val index = existing ?: player.mediaItemCount.also { player.addMediaItem(item) }
            val current = player.currentMediaItemIndex
            val order = currentPlayOrder()
            order.remove(index)
            order.add(order.indexOf(current).coerceAtLeast(0), index)
            shuffleIds = order.mapTo(mutableListOf()) { player.getMediaItemAt(it).mediaId }
            applyShuffleOrder()
            return index
        }
        val current = player.currentMediaItemIndex
        if (existing == null) {
            player.addMediaItem(current, item)
            return current
        }
        return when {
            existing == current - 1 -> existing
            existing < current -> (current - 1).also { player.moveMediaItem(existing, it) }
            else -> current.also { player.moveMediaItem(existing, it) }
        }
    }

    /** Drag and drop in the queue view: puts [from] before or after [to] in play order. */
    private fun moveInPlayOrder(from: Int, to: Int, after: Boolean) {
        val count = player.mediaItemCount
        if (from !in 0 until count || to !in 0 until count || from == to) return
        if (player.shuffleModeEnabled) {
            val order = currentPlayOrder()
            order.remove(from)
            order.add(order.indexOf(to) + if (after) 1 else 0, from)
            shuffleIds = order.mapTo(mutableListOf()) { player.getMediaItemAt(it).mediaId }
            applyShuffleOrder()
        } else {
            // moveMediaItem inserts at the index in the list without the moved item.
            val target = when {
                after && from > to -> to + 1
                !after && from < to -> to - 1
                else -> to
            }
            player.moveMediaItem(from, target)
        }
        schedulePrefetch()
    }

    /** Queue indices in the order ExoPlayer will play them right now. */
    private fun currentPlayOrder(): MutableList<Int> {
        val timeline = player.currentTimeline
        val order = ArrayList<Int>(player.mediaItemCount)
        var i = timeline.getFirstWindowIndex(player.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && order.size < player.mediaItemCount) {
            order += i
            i = timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return order
    }

    /**
     * Makes ExoPlayer's shuffle order match [shuffleIds]. Removed songs are dropped, songs added
     * later go to the end. Does nothing if the order already matches (so calling it from
     * onTimelineChanged does not loop).
     */
    private fun applyShuffleOrder() {
        val count = player.mediaItemCount
        if (!player.shuffleModeEnabled || count == 0) return
        val indicesById = HashMap<String, ArrayDeque<Int>>()
        for (i in 0 until count) indicesById.getOrPut(player.getMediaItemAt(i).mediaId) { ArrayDeque() }.addLast(i)
        val order = ArrayList<Int>(count)
        for (id in shuffleIds) indicesById[id]?.removeFirstOrNull()?.let(order::add)
        val used = order.toHashSet()
        for (i in 0 until count) if (i !in used) order += i
        shuffleIds = order.mapTo(mutableListOf()) { player.getMediaItemAt(it).mediaId }
        if (order != currentPlayOrder()) {
            player.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order.toIntArray(), System.nanoTime()))
        }
    }

    /** A new list was started (from the app): shuffle it if shuffle is on. */
    private fun onNewList(path: String?) {
        // The song that was tapped counts as picked: it is never replaced by another one just
        // because it is slow to start or fails once.
        if (path != null) {
            pickedPath = path
            retriedPath = null
            CrashLog.note("New list from ${describe(path)}, now at ${describe(player.currentMediaItem?.mediaId)}")
            if (player.currentMediaItem?.mediaId != path) {
                (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == path }
                    ?.let { player.seekTo(it, 0) }
            }
        }
        if (player.shuffleModeEnabled) shuffleUpcoming()
    }

    /** Shuffle on: the current song first, then all other songs in a new random order. */
    private fun shuffleUpcoming() {
        val count = player.mediaItemCount
        if (count == 0) return
        val current = player.currentMediaItemIndex
        val order = listOf(current) + (0 until count).filter { it != current }.shuffled()
        shuffleIds = order.mapTo(mutableListOf()) { player.getMediaItemAt(it).mediaId }
        applyShuffleOrder()
        schedulePrefetch()
    }

    /** "Play next" with shuffle on: puts the song at [index] right after the current one. */
    private fun makeNext(index: Int) {
        if (!player.shuffleModeEnabled || index !in 0 until player.mediaItemCount) return
        val order = currentPlayOrder()
        order.remove(index)
        order.add(order.indexOf(player.currentMediaItemIndex) + 1, index)
        shuffleIds = order.mapTo(mutableListOf()) { player.getMediaItemAt(it).mediaId }
        applyShuffleOrder()
        schedulePrefetch()
    }

    private fun updateMediaButtons() {
        mediaSession?.setMediaButtonPreferences(mediaButtons())
    }

    private inner class SessionCallback : MediaSession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                .add(SessionCommand(CMD_SHUFFLE_ON, Bundle.EMPTY))
                .add(SessionCommand(CMD_SHUFFLE_OFF, Bundle.EMPTY))
                .add(SessionCommand(CMD_CYCLE_REPEAT, Bundle.EMPTY))
                .add(SessionCommand(CMD_MAKE_NEXT, Bundle.EMPTY))
                .add(SessionCommand(CMD_MOVE, Bundle.EMPTY))
                .add(SessionCommand(CMD_NEW_LIST, Bundle.EMPTY))
                .build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            // A failing command must never take playback (and the app) down.
            try {
                when (customCommand.customAction) {
                    CMD_MAKE_NEXT -> makeNext(args.getInt(EXTRA_INDEX, -1))
                    CMD_NEW_LIST -> onNewList(args.getString(EXTRA_PATH))
                    CMD_MOVE -> moveInPlayOrder(args.getInt(EXTRA_FROM, -1), args.getInt(EXTRA_INDEX, -1), args.getBoolean(EXTRA_AFTER))
                    CMD_SHUFFLE_ON -> player.shuffleModeEnabled = true
                    CMD_SHUFFLE_OFF -> player.shuffleModeEnabled = false
                    CMD_CYCLE_REPEAT -> player.repeatMode = when (player.repeatMode) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                }
            } catch (e: Exception) {
                CrashLog.nonFatal("Command ${customCommand.customAction} failed", e)
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_UNKNOWN))
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems.map(MediaItems::resolve).toMutableList())

        /** Resume from the lock screen / headset button after the app was closed. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val restored = loadSavedQueue() ?: throw UnsupportedOperationException("Nothing to resume")
            MediaSession.MediaItemsWithStartPosition(restored.items, restored.index, restored.positionMs)
        }
    }

    // Player events

    private inner class PlayerListener : Player.Listener {

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val path = mediaItem?.mediaId
            val previous = currentPath
            val previousItem = currentItem
            if (previousItem != null && previous != null && previous != path) {
                if (backTarget == path) {
                    backTarget = null
                } else {
                    history.addLast(previousItem)
                    if (history.size > MAX_HISTORY) history.removeFirst()
                }
            }
            if (path != previous || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                countedPath = null
            }
            currentPath = path
            currentItem = mediaItem
            if (pickedPath != null && path != pickedPath && reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                CrashLog.note("Picked ${describe(pickedPath)} but now playing ${describe(path)}")
            }
            if (path != pickedPath) pickedPath = null
            // The previous song may now be completely stored (it was cached while streaming).
            if (previous != null && previous != path) {
                scope.launch(Dispatchers.IO) {
                    container.mediaCache.refresh(previous)
                    container.mediaCache.removeExcluded()
                    container.mediaCache.enforceBudget()
                }
            }
            skipIfUnavailable()
            schedulePrefetch()
            saveQueueSoon()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                if (player.shuffleModeEnabled) {
                    runCatching { applyShuffleOrder() }.onFailure { CrashLog.nonFatal("Keeping play order failed", it) }
                }
                schedulePrefetch()
                saveQueueSoon()
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            // Never changes the current song; only what comes next.
            if (!restoring) {
                // Reordering must never take playback down; worst case the order stays as it is.
                try {
                    // Off: ExoPlayer plays the queue in its own (start) order again.
                    if (shuffleModeEnabled) shuffleUpcoming() else shuffleIds.clear()
                } catch (e: Exception) {
                    CrashLog.nonFatal("Reordering queue for shuffle=$shuffleModeEnabled failed", e)
                }
            }
            updateMediaButtons()
            schedulePrefetch()
            saveQueueSoon()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            updateMediaButtons()
            schedulePrefetch()
            saveQueueSoon()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            stallJob?.cancel()
            // Stopped without an error = the user swiped the notification away (Media3 sends
            // "stop" for that). Shut the service down so the notification does not come back;
            // the queue is saved and restored the next time the app is opened.
            if (playbackState == Player.STATE_IDLE && lastPlaybackState != Player.STATE_IDLE && player.playerError == null) {
                lastPlaybackState = playbackState
                saveQueueNow()
                stopSelf()
                return
            }
            lastPlaybackState = playbackState
            when (playbackState) {
                Player.STATE_BUFFERING -> if (player.playWhenReady) startStallWatchdog()
                Player.STATE_READY -> {
                    consecutiveErrors = 0
                    storeDuration()
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady && player.playbackState == Player.STATE_BUFFERING) startStallWatchdog()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            stoppedPlayingAt = if (isPlaying) 0L else android.os.SystemClock.elapsedRealtime()
            if (!isPlaying) saveQueueSoon()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Playback error for $currentPath: ${error.errorCodeName}", error)
            val path = currentPath
            path?.let { scope.launch(Dispatchers.IO) { container.mediaCache.refresh(it) } }
            if (++consecutiveErrors > player.mediaItemCount.coerceAtMost(MAX_CONSECUTIVE_ERRORS)) {
                consecutiveErrors = 0
                CrashLog.note("Playback error for ${describe(path)} (${error.errorCodeName}); giving up")
                return // Give up; the user can pick something else.
            }
            // A song the user picked is tried once more after a moment. If it fails again,
            // playback stops on it (the app shows the error): another song is never started in
            // its place, which looked like the tap had picked a random song.
            if (path != null && path == pickedPath) {
                if (retriedPath != path) {
                    retriedPath = path
                    CrashLog.note("Playback error for picked ${describe(path)} (${error.errorCodeName}); retrying")
                    scope.launch {
                        delay(RETRY_DELAY_MS)
                        if (player.currentMediaItem?.mediaId == path && player.playerError != null) {
                            player.prepare()
                            player.play()
                        }
                    }
                    return
                }
                consecutiveErrors = 0
                CrashLog.note("Playback error for picked ${describe(path)} (${error.errorCodeName}) again; stopped on it")
                return
            }
            // Songs that came up by themselves: continue with a downloaded song further down the
            // queue (only wrapping around to the top with repeat all), else the next song.
            val next = nextIndex { container.mediaCache.isComplete(it) }
                ?: if (container.connection.mayStream) nextIndex { true } else null
            CrashLog.note("Playback error for ${describe(path)} (${error.errorCodeName}); skipping to ${next?.let { describe(player.getMediaItemAt(it).mediaId) }}")
            if (next != null) {
                player.seekTo(next, 0)
                player.prepare()
                player.play()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            readTags(tracks)
        }
    }

    /** Skips the current song right away if it cannot be played (offline and not on the phone). */
    private fun skipIfUnavailable() {
        val path = player.currentMediaItem?.mediaId ?: return
        if (container.connection.mayStream || container.mediaCache.isComplete(path)) return
        if (path == pickedPath) {
            // Picked while offline (it is shown dimmed): stay on it instead of jumping elsewhere.
            CrashLog.note("Picked ${describe(path)} is not on the phone and the NAS is not reachable (${container.connection.state.value}); paused")
            player.pause()
            return
        }
        val next = nextIndex { container.mediaCache.isComplete(it) }
        CrashLog.note("Offline, ${describe(path)} is not on the phone; skipping to ${next?.let { describe(player.getMediaItemAt(it).mediaId) }}")
        if (next != null) {
            player.seekTo(next, 0)
        } else {
            player.pause()
        }
    }

    private fun startStallWatchdog() {
        stallJob?.cancel()
        stallJob = scope.launch {
            delay(STALL_TIMEOUT_MS)
            val path = player.currentMediaItem?.mediaId ?: return@launch
            if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady) return@launch
            if (container.mediaCache.isComplete(path)) return@launch
            if (path == pickedPath) return@launch
            val next = nextIndex { container.mediaCache.isComplete(it) }
            CrashLog.note("${describe(path)} does not start; skipping to ${next?.let { describe(player.getMediaItemAt(it).mediaId) }}")
            next?.let { player.seekTo(it, 0) }
        }
    }

    private fun describe(path: String?): String = path?.substringAfterLast('/') ?: "nothing"

    /** Next queue index (following shuffle order) whose song satisfies [accept]. */
    /** Wraps around to the top of the queue only with repeat all. */
    private fun nextIndex(wrap: Boolean = player.repeatMode == Player.REPEAT_MODE_ALL, accept: (String) -> Boolean): Int? {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return null
        val start = player.currentMediaItemIndex
        var index = start
        val repeat = if (wrap) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        repeat(timeline.windowCount) {
            index = timeline.getNextWindowIndex(index, repeat, player.shuffleModeEnabled)
            if (index == C.INDEX_UNSET || index == start) return null
            if (accept(player.getMediaItemAt(index).mediaId)) return index
        }
        return null
    }

    // Prefetching

    private fun upcomingPaths(count: Int): List<String> {
        val timeline = player.currentTimeline
        if (timeline.isEmpty || count <= 0) return emptyList()
        val repeatMode = if (player.repeatMode == Player.REPEAT_MODE_ALL) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        val result = mutableListOf<String>()
        var index = player.currentMediaItemIndex
        while (result.size < count) {
            index = timeline.getNextWindowIndex(index, repeatMode, player.shuffleModeEnabled)
            if (index == C.INDEX_UNSET || index == player.currentMediaItemIndex) break
            result += player.getMediaItemAt(index).mediaId
        }
        return result
    }

    private fun schedulePrefetch() {
        val upcoming = upcomingPaths(container.settings.state.value.prefetchCount)
        val cache = container.mediaCache
        cache.protectedPaths = upcoming.toSet() + listOfNotNull(player.currentMediaItem?.mediaId)
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            delay(PREFETCH_DEBOUNCE_MS) // Wait until the user stops skipping.
            val rules = container.library.folderRules.value
            for (path in upcoming) {
                if (!container.connection.isOnline) break
                if (cache.isComplete(path) || rules.isExcluded(path)) continue
                val size = container.library.track(path)?.sizeBytes ?: continue
                val fits = withContext(Dispatchers.IO) { cache.makeRoomFor(path, size) }
                if (fits) cache.download(path)
            }
        }
    }

    // Library updates from playback

    private fun readTags(tracks: Tracks) {
        val path = player.currentMediaItem?.mediaId ?: return
        if (path in taggedPaths || container.library.trackIndex.value[path]?.tagsFromFile == true) return
        val builder = MediaMetadata.Builder()
        var found = false
        for (group in tracks.groups) {
            for (i in 0 until group.length) {
                val metadata = group.getTrackFormat(i).metadata ?: continue
                for (j in 0 until metadata.length()) {
                    metadata.get(j).populateMediaMetadata(builder)
                    found = true
                }
            }
        }
        if (!found) return
        val tags = builder.build()
        val title = tags.title?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val artist = tags.artist?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        val album = tags.albumTitle?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        taggedPaths += path
        scope.launch { container.library.setTags(path, title, artist, album) }

        // Show the real tags on the lock screen right away. Same URI, so playback continues.
        val index = player.currentMediaItemIndex
        val item = player.currentMediaItem ?: return
        val updated = item.mediaMetadata.buildUpon().setTitle(title).setArtist(artist).setAlbumTitle(album).build()
        player.replaceMediaItem(index, item.buildUpon().setMediaMetadata(updated).build())
    }

    private fun storeDuration() {
        val path = player.currentMediaItem?.mediaId ?: return
        val duration = player.duration
        if (duration <= 0 || duration == C.TIME_UNSET) return
        if (container.library.trackIndex.value[path]?.durationMs == duration) return
        scope.launch { container.library.setDuration(path, duration) }
    }

    /** Counts plays (after 30 s or half the song) and periodically saves the queue position. */
    private fun startTicker() {
        scope.launch {
            var ticks = 0
            while (isActive) {
                delay(TICK_MS)
                if (!player.isPlaying) continue
                val path = player.currentMediaItem?.mediaId
                if (path != null && path != countedPath) {
                    val duration = player.duration.takeIf { it > 0 } ?: Long.MAX_VALUE
                    if (player.currentPosition >= minOf(PLAY_COUNT_THRESHOLD_MS, duration / 2)) {
                        countedPath = path
                        container.library.markPlayed(path)
                    }
                }
                if (++ticks % 6 == 0) saveQueueSoon()
            }
        }
    }

    // Queue persistence

    private fun currentQueue(): SavedQueue? {
        val count = player.mediaItemCount
        if (count == 0) return null
        return SavedQueue(
            paths = List(count) { player.getMediaItemAt(it).mediaId },
            index = player.currentMediaItemIndex,
            positionMs = player.currentPosition,
            shuffle = player.shuffleModeEnabled,
            repeatMode = player.repeatMode,
            shuffleOrder = if (player.shuffleModeEnabled) shuffleIds.toList() else emptyList(),
        )
    }

    private fun saveQueueSoon() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1_000)
            val queue = currentQueue() ?: return@launch
            withContext(Dispatchers.IO) { container.queueStore.save(queue) }
        }
    }

    private fun saveQueueNow() {
        saveJob?.cancel()
        currentQueue()?.let { runCatching { container.queueStore.save(it) } }
    }

    private class RestoredQueue(val items: List<MediaItem>, val index: Int, val positionMs: Long, val saved: SavedQueue)

    private suspend fun loadSavedQueue(): RestoredQueue? {
        val saved = withContext(Dispatchers.IO) { container.queueStore.load() } ?: return null
        val tracks = container.library.tracksByPaths(saved.paths)
        if (tracks.isEmpty()) return null
        val currentPath = saved.paths.getOrNull(saved.index)
        val index = tracks.indexOfFirst { it.path == currentPath }
        return RestoredQueue(
            items = tracks.map(MediaItems::from),
            index = index.coerceAtLeast(0),
            positionMs = if (index >= 0) saved.positionMs else 0,
            saved = saved,
        )
    }

    /** Loads the last queue (paused) so the lock screen and the app show it immediately. */
    private fun restoreQueue() {
        scope.launch {
            val restored = loadSavedQueue() ?: return@launch
            if (player.mediaItemCount > 0) return@launch // The user already started something.
            player.repeatMode = restored.saved.repeatMode
            player.setMediaItems(restored.items, restored.index, restored.positionMs)
            if (restored.saved.shuffle) {
                // Keep the saved shuffle order instead of making a new one.
                restoring = true
                player.shuffleModeEnabled = true
                restoring = false
                shuffleIds = restored.saved.shuffleOrder.toMutableList()
                applyShuffleOrder()
            }
        }
    }

    companion object {
        private const val TAG = "PlaybackService"
        const val CMD_SHUFFLE_ON = "jaymusic.SHUFFLE_ON"
        const val CMD_SHUFFLE_OFF = "jaymusic.SHUFFLE_OFF"
        const val CMD_CYCLE_REPEAT = "jaymusic.CYCLE_REPEAT"
        const val CMD_MAKE_NEXT = "jaymusic.MAKE_NEXT"
        const val CMD_MOVE = "jaymusic.MOVE"
        const val CMD_NEW_LIST = "jaymusic.NEW_LIST"
        const val EXTRA_INDEX = "index"
        const val EXTRA_PATH = "path"
        const val EXTRA_FROM = "from"
        const val EXTRA_AFTER = "after"

        private const val STALL_TIMEOUT_MS = 8_000L
        private const val RETRY_DELAY_MS = 1_500L
        private const val RECENTLY_PLAYING_MS = 30 * 60_000L
        private const val PREFETCH_DEBOUNCE_MS = 700L
        private const val TICK_MS = 5_000L
        private const val PLAY_COUNT_THRESHOLD_MS = 30_000L
        private const val MAX_CONSECUTIVE_ERRORS = 10
        private const val MAX_HISTORY = 500
        private const val RESTART_THRESHOLD_MS = 3_000L
    }
}
