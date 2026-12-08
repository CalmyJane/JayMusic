package com.calmyjane.jaymusic.ui.lockscreen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material3.Slider
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.compose.ui.res.painterResource
import com.calmyjane.jaymusic.AppContainer
import com.calmyjane.jaymusic.R
import com.calmyjane.jaymusic.data.PlaylistSummary
import com.calmyjane.jaymusic.data.TrackEntity
import com.calmyjane.jaymusic.playback.PlayerConnection
import com.calmyjane.jaymusic.ui.components.NameDialog
import com.calmyjane.jaymusic.ui.components.RatingBar
import com.calmyjane.jaymusic.ui.components.formatDuration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * Lock screen player, modelled on car-mode players (e.g. Spotify's car view): the two most used
 * actions, previous and next, are the largest targets at the top half; the queue sits in the middle
 * like a "now playing" list; play/pause is a wide bar at the bottom with small shuffle/repeat
 * toggles. It is also the app's main screen. Swipe up: unlock when locked, else the player slides
 * up and reveals the library; the gear at the top opens the settings.
 */

private val Gray = Color(0xFFBDBDBD)
private val DimGray = Color(0xFF616161)
private val Separator = Color(0xFF2C2C2C)
private val CurrentRow = Color(0xFF1E1E1E)

@Composable
fun LockScreenPlayer(
    container: AppContainer,
    player: PlayerConnection,
    scope: CoroutineScope,
    /** Whether the phone is locked right now (changes the swipe-up action and its hint). */
    locked: Boolean,
    onOpenLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onUnlock: () -> Unit,
) {
    val state by player.state.collectAsStateWithLifecycle()
    val index by container.library.trackIndex.collectAsStateWithLifecycle()
    val track = state.currentPath?.let(index::get)
    var searching by rememberSaveable { mutableStateOf(false) }
    var playlistFor by remember { mutableStateOf<TrackEntity?>(null) }
    var menuFor by remember { mutableStateOf<PlayerConnection.QueueEntry?>(null) }
    val swipeThreshold = with(LocalDensity.current) { 80.dp.toPx() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Empty black areas: swipe up unlocks (locked) or opens the library (unlocked).
            .pointerInput(searching, locked) {
                if (searching) return@pointerInput
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = { if (total < -swipeThreshold) (if (locked) onUnlock() else onOpenLibrary()) },
                ) { change, dragAmount ->
                    total += dragAmount
                    change.consume()
                }
            },
    ) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp),
        ) {
            // Header: logo, current time, add to playlist, search; rating below.
            Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_logo),
                    contentDescription = "JayMusic",
                    tint = Color.White,
                    modifier = Modifier.padding(start = 4.dp, end = 14.dp).size(26.dp),
                )
                Clock(Modifier.weight(1f))
                IconButton(onClick = onOpenSettings, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = Gray, modifier = Modifier.size(24.dp))
                }
                IconButton(onClick = { track?.let { playlistFor = it } }, enabled = track != null, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add to playlist", tint = Color.White, modifier = Modifier.size(28.dp))
                }
                IconButton(onClick = { searching = true }, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Filled.Search, contentDescription = "Search", tint = Color.White, modifier = Modifier.size(32.dp))
                }
            }
            Box(Modifier.fillMaxWidth().height(40.dp), contentAlignment = Alignment.CenterStart) {
                val error = state.error
                if (error != null) {
                    Text(error, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFFF8A80), maxLines = 2)
                } else if (track != null) {
                    RatingBar(track.rating, { value -> scope.launch { container.library.setRating(track.path, value) } }, starSize = 26.dp)
                }
            }

            // Up next.
            // Compact controls give the list more room. Every time the player comes on screen
            // (e.g. on the lock screen) it starts with the big buttons again.
            var compact by rememberSaveable { mutableStateOf(false) }
            LifecycleEventEffect(Lifecycle.Event.ON_START) { compact = false }
            // Offline, songs that are not on the phone are skipped; they are shown dimmed.
            val connectionState by container.connection.state.collectAsStateWithLifecycle()
            val cached by container.mediaCache.entries.collectAsStateWithLifecycle()
            val online = connectionState is com.calmyjane.jaymusic.remote.ServerConnection.State.Online ||
                connectionState is com.calmyjane.jaymusic.remote.ServerConnection.State.Connecting
            QueueList(
                player,
                state,
                // Full screen width: no side margins, no rounded frame.
                Modifier.weight(1.3f).fillMaxWidth().bleed(12.dp),
                isPlayable = { path -> online || cached[path]?.complete == true },
                onMenu = { menuFor = it },
            )

            Progress(player, state.isPlaying, state.currentPath, state.durationMs)

            // Previous / next: the biggest targets, right above play/pause (thumb reach). Between
            // them a slim handle squeezes the controls down (or back up).
            Row(
                Modifier.fillMaxWidth().then(if (compact) Modifier.height(70.dp) else Modifier.weight(1f)).padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val bigIcon = if (compact) 44.dp else 112.dp
                BigButton(Icons.Filled.SkipPrevious, "Previous", Modifier.weight(1f).fillMaxHeight(), iconSize = bigIcon, onClick = player::previous)
                CompactHandle(compact, Modifier.fillMaxHeight()) { compact = !compact }
                BigButton(Icons.Filled.SkipNext, "Next", Modifier.weight(1f).fillMaxHeight(), iconSize = bigIcon, onClick = player::next)
            }

            // Play/pause bar with small toggles.
            Row(
                Modifier.fillMaxWidth().height(if (compact) 64.dp else 88.dp).padding(vertical = if (compact) 4.dp else 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SmallToggle(Icons.Filled.Shuffle, if (state.shuffle) "Shuffle on" else "Shuffle off", state.shuffle) {
                    player.setShuffle(!state.shuffle)
                }
                BigButton(
                    icon = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    label = if (state.isPlaying) "Pause" else "Play",
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    filled = true,
                    iconSize = if (compact) 40.dp else 56.dp,
                    onClick = player::togglePlayPause,
                )
                SmallToggle(
                    if (state.repeatMode == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                    when (state.repeatMode) {
                        Player.REPEAT_MODE_ONE -> "Repeat one"
                        Player.REPEAT_MODE_ALL -> "Repeat all"
                        else -> "Repeat off"
                    },
                    state.repeatMode != Player.REPEAT_MODE_OFF,
                    onClick = player::cycleRepeat,
                )
            }

            // Swipe hint.
            Column(Modifier.fillMaxWidth().height(36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = DimGray, modifier = Modifier.size(20.dp))
                Text(if (locked) "Swipe up to unlock" else "Swipe up for library", style = MaterialTheme.typography.labelSmall, color = DimGray)
            }
        }

        if (searching) {
            SearchOverlay(
                container = container,
                onDismiss = { searching = false },
                onPlayNow = { player.playNow(it); searching = false },
                onPlayNext = { player.playNext(it) },
                onAddToPlaylist = { playlistFor = it },
            )
        }
    }

    menuFor?.let { entry ->
        QueueEntryMenu(
            container,
            entry,
            scope,
            player,
            currentIndex = player.upcoming(0).firstOrNull()?.index,
            onAddToPlaylist = { playlistFor = it },
            onDismiss = { menuFor = null },
        )
    }
    playlistFor?.let { selected ->
        PlaylistPicker(
            container = container,
            onDismiss = { playlistFor = null },
            onPick = { playlist ->
                scope.launch { container.library.addToPlaylist(playlist.playlist.id, listOf(selected.path)) }
                playlistFor = null
            },
            onCreate = { name ->
                scope.launch {
                    val id = container.library.createPlaylist(name)
                    container.library.addToPlaylist(id, listOf(selected.path))
                }
                playlistFor = null
            },
        )
    }
}

/** Seek bar: drag anywhere to jump in the song, also while paused. */
/** Current time, updated every few seconds; respects the phone's 12/24 h setting. */
@Composable
private fun Clock(modifier: Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val format = remember { android.text.format.DateFormat.getTimeFormat(context) }
    var now by remember { mutableStateOf(format.format(java.util.Date())) }
    LaunchedEffect(Unit) {
        while (true) {
            now = format.format(java.util.Date())
            delay(5_000)
        }
    }
    Text(now, style = MaterialTheme.typography.headlineMedium, color = Color.White, maxLines = 1, modifier = modifier)
}

@Composable
private fun Progress(player: PlayerConnection, isPlaying: Boolean, path: String?, durationMs: Long) {
    var position by remember { mutableLongStateOf(player.positionMs()) }
    var seeking by remember { mutableStateOf(false) }
    var seekValue by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying, path) {
        position = player.positionMs()
        while (isPlaying) {
            delay(500)
            position = player.positionMs()
        }
    }
    val duration = durationMs.coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().height(52.dp), verticalArrangement = Arrangement.Center) {
        Slider(
            value = if (seeking) seekValue else (position.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { seeking = true; seekValue = it },
            onValueChangeFinished = {
                val target = (seekValue * duration).toLong()
                player.seekTo(target)
                position = target
                seeking = false
            },
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color(0xFF303030),
            ),
            modifier = Modifier.fillMaxWidth().height(32.dp),
        )
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
            Text(formatDuration(if (seeking) (seekValue * duration).toLong() else position), style = MaterialTheme.typography.labelSmall, color = Gray)
            Spacer(Modifier.weight(1f))
            Text(formatDuration(durationMs), style = MaterialTheme.typography.labelSmall, color = Gray)
        }
    }
}

/**
 * "Up next": tap to jump, long-press and drag to reorder (the list scrolls when dragging to an
 * edge), long-press without moving for the song menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueList(
    player: PlayerConnection,
    state: com.calmyjane.jaymusic.playback.PlayerUiState,
    modifier: Modifier,
    isPlayable: (String) -> Boolean,
    onMenu: (PlayerConnection.QueueEntry) -> Unit,
) {
    val entries = remember(state) { player.upcoming(80) }
    /** Song under the finger when it went down; a tap only counts if it is still the same song. */
    var pressedKey by remember { mutableStateOf<Any?>(null) }
    var display by remember(entries) { mutableStateOf(entries) }
    val listState = rememberLazyListState()
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    val edge = with(LocalDensity.current) { 56.dp.toPx() }
    val moveSlop = with(LocalDensity.current) { 12.dp.toPx() }
    LaunchedEffect(state.currentPath) { if (draggingKey == null) listState.scrollToItem(0) }

    fun keyOf(e: PlayerConnection.QueueEntry) = "${e.index}:${e.mediaId}"

    /** Key of the row at [y]; exact hit only, so a tap on the line between two songs is none. */
    fun keyAt(y: Float): Any? = listState.layoutInfo.visibleItemsInfo
        .firstOrNull { y.toInt() in it.offset until (it.offset + it.size) }?.key

    /** Swaps the dragged row with the row under its center. */
    fun swapIfNeeded() {
        val info = listState.layoutInfo.visibleItemsInfo
        val dragged = info.firstOrNull { it.key == draggingKey } ?: return
        val center = dragged.offset + dragOffset + dragged.size / 2
        val target = info.firstOrNull {
            it.key != draggingKey && it.index >= 1 && center.toInt() in it.offset..(it.offset + it.size)
        } ?: return
        // Layout info can lag behind the list for a frame (e.g. right after a queue update).
        if (dragged.index !in display.indices || target.index !in display.indices) return
        display = display.toMutableList().apply { add(target.index, removeAt(dragged.index)) }
        dragOffset += dragged.offset - target.offset
    }

    // Auto-scroll while a row is dragged near the top or bottom edge.
    LaunchedEffect(draggingKey) {
        while (draggingKey != null) {
            val info = listState.layoutInfo
            val dragged = info.visibleItemsInfo.firstOrNull { it.key == draggingKey }
            if (dragged != null) {
                val top = dragged.offset + dragOffset
                val bottom = top + dragged.size
                val speed = when {
                    top < info.viewportStartOffset + edge -> -12f
                    bottom > info.viewportEndOffset - edge -> 12f
                    else -> 0f
                }
                if (speed != 0f) {
                    val consumed = listState.scrollBy(speed)
                    dragOffset += consumed
                    swapIfNeeded()
                }
            }
            delay(16)
        }
    }

    Column(
        modifier
            .drawBehind {
                val line = 1.dp.toPx()
                drawRect(DimGray, size = Size(size.width, line))
                drawRect(DimGray, topLeft = Offset(0f, size.height - line), size = Size(size.width, line))
            }
            // Taps and long presses inside the queue must not close the player.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Row(Modifier.fillMaxWidth().height(28.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = Gray, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("UP NEXT", style = MaterialTheme.typography.labelSmall, color = Gray)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                // Tap = play. A long press is handled below (menu or drag), never as a tap.
                .pointerInput(entries) {
                    detectTapGestures(
                        onLongPress = { },
                        onPress = { offset ->
                            pressedKey = if (listState.isScrollInProgress) null else keyAt(offset.y)
                        },
                        onTap = { offset ->
                            if (draggingKey != null || listState.isScrollInProgress) return@detectTapGestures
                            // The list must not have moved under the finger (scrolling, queue
                            // update): the song at the release point must be the one pressed.
                            val key = keyAt(offset.y)
                            if (key == null || key != pressedKey) return@detectTapGestures
                            display.firstOrNull { keyOf(it) == key }?.let(player::skipTo)
                        },
                    )
                }
                .pointerInput(entries) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull {
                            offset.y.toInt() in it.offset..(it.offset + it.size)
                        }
                        draggingKey = item?.key as? String
                        dragOffset = 0f
                        dragDistance = 0f
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        dragDistance += kotlin.math.abs(amount.y)
                        // The playing song stays on top.
                        if (draggingKey != null && display.firstOrNull()?.let(::keyOf) != draggingKey) {
                            dragOffset += amount.y
                            swapIfNeeded()
                        }
                    },
                    onDragEnd = {
                        val key = draggingKey
                        draggingKey = null
                        dragOffset = 0f
                        val entry = entries.firstOrNull { keyOf(it) == key } ?: return@detectDragGesturesAfterLongPress
                        if (dragDistance < moveSlop) {
                            onMenu(entry)
                            return@detectDragGesturesAfterLongPress
                        }
                        val oldPos = entries.indexOf(entry)
                        val newPos = display.indexOfFirst { keyOf(it) == key }
                        if (newPos >= 1 && newPos != oldPos) {
                            player.moveInQueue(entry.index, entries[newPos].index, after = newPos > oldPos)
                        }
                    },
                    onDragCancel = {
                        draggingKey = null
                        dragOffset = 0f
                        display = entries
                    },
                )
            },
        ) {
            items(display, key = { keyOf(it) }) { entry ->
                val dragging = keyOf(entry) == draggingKey
                val rowModifier = Modifier
                    .zIndex(if (dragging) 1f else 0f)
                    .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
                if (entry.isCurrent) {
                    QueueRow(entry, dragging, isPlayable(entry.mediaId), rowModifier)
                } else {
                    // Swipe left to remove the song from the queue.
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value == SwipeToDismissBoxValue.EndToStart) {
                                player.removeFromQueue(entry.index)
                                true
                            } else {
                                false
                            }
                        },
                    )
                    SwipeToDismissBox(
                        state = dismissState,
                        enableDismissFromStartToEnd = false,
                        modifier = rowModifier,
                        backgroundContent = {
                            Box(
                                Modifier.fillMaxSize().background(Color(0xFF2A2A2A)).padding(horizontal = 16.dp),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                Icon(Icons.Filled.RemoveCircleOutline, contentDescription = "Remove", tint = Color.White)
                            }
                        },
                    ) {
                        QueueRow(entry, dragging, isPlayable(entry.mediaId), Modifier)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QueueRow(entry: PlayerConnection.QueueEntry, dragging: Boolean, playable: Boolean, modifier: Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(
                when {
                    dragging -> Color(0xFF262626)
                    entry.isCurrent -> CurrentRow
                    else -> Color.Black
                },
            )
            .drawBehind {
                // Playing song: white bar on the left. Others: thin separator line at the bottom.
                if (entry.isCurrent) {
                    drawRect(Color.White, size = Size(3.dp.toPx(), size.height))
                }
                val line = 1.dp.toPx()
                drawRect(Separator, topLeft = Offset(0f, size.height - line), size = Size(size.width, line))
            }
            .padding(horizontal = 12.dp)
            .graphicsLayer { alpha = if (playable || entry.isCurrent) 1f else 0.4f },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.isCurrent) {
            Icon(Icons.Filled.Equalizer, contentDescription = "Playing", tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                entry.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (entry.isCurrent) FontWeight.Black else FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                // Long names scroll by instead of being cut off.
                modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
            )
            Text(
                entry.artist,
                style = MaterialTheme.typography.bodySmall,
                color = Gray,
                maxLines = 1,
                modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
            )
        }
        if (!playable && !entry.isCurrent) {
            Icon(Icons.Filled.CloudOff, contentDescription = "Not on the phone", tint = Gray, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        if (!entry.isCurrent) {
            Icon(Icons.Filled.DragHandle, contentDescription = null, tint = DimGray, modifier = Modifier.size(20.dp))
        }
    }
}

/** Menu for a song in the queue (long-press without moving). */
@Composable
private fun QueueEntryMenu(
    container: AppContainer,
    entry: PlayerConnection.QueueEntry,
    scope: CoroutineScope,
    player: PlayerConnection,
    /** Queue index of the playing song, for "play next". */
    currentIndex: Int?,
    onAddToPlaylist: (TrackEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    val rules by container.library.folderRules.collectAsStateWithLifecycle()
    val index by container.library.trackIndex.collectAsStateWithLifecycle()
    val track = index[entry.mediaId]
    val excludedBy = rules.excludedBy(entry.mediaId)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (track != null) {
                    RatingBar(
                        track.rating,
                        { value -> scope.launch { container.library.setRating(track.path, value) } },
                        starSize = 32.dp,
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                MenuRow(Icons.Filled.PlayArrow, "Play now") { player.skipTo(entry); onDismiss() }
                if (!entry.isCurrent && currentIndex != null) {
                    MenuRow(Icons.Filled.SkipNext, "Play next") {
                        player.moveInQueue(entry.index, currentIndex, after = true)
                        onDismiss()
                    }
                }
                if (track != null) {
                    MenuRow(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") { onDismiss(); onAddToPlaylist(track) }
                }
                when {
                    excludedBy == null -> MenuRow(Icons.Filled.CloudOff, "Never download") {
                        scope.launch { container.library.setFolderExcluded(entry.mediaId, true) }
                        onDismiss()
                    }
                    excludedBy == entry.mediaId -> MenuRow(Icons.Outlined.CloudDownload, "Allow download") {
                        scope.launch { container.library.setFolderExcluded(entry.mediaId, false) }
                        onDismiss()
                    }
                    else -> Text("Never downloaded (folder ${excludedBy.substringAfterLast('/')})", color = Gray)
                }
                if (!entry.isCurrent) {
                    MenuRow(Icons.Filled.RemoveCircleOutline, "Remove from queue") { player.removeFromQueue(entry.index); onDismiss() }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(52.dp).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null)
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun BigButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier,
    filled: Boolean = false,
    iconSize: Dp = 112.dp,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier
            .background(if (filled) Color.White else Color(0xFF141414), shape)
            .border(2.dp, Color.White, shape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = if (filled) Color.Black else Color.White, modifier = Modifier.size(iconSize))
    }
}

/**
 * Slim handle between previous and next: arrow down squeezes the controls to the bottom so the
 * list gets more room, arrow up brings the big buttons back.
 */
@Composable
private fun CompactHandle(compact: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .width(30.dp)
            .clickable(onClick = onClick)
            .semantics { contentDescription = if (compact) "Bigger controls" else "Smaller controls" },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(24.dp)
                .fillMaxHeight(if (compact) 0.8f else 0.45f)
                .border(1.5.dp, DimGray, shape),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                if (compact) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null,
                tint = Gray,
                modifier = Modifier.size(20.dp),
            )
            if (!compact) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = null, tint = DimGray, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/**
 * Shuffle/repeat toggle. The touch area is the full height of the play bar and wider than the
 * icon, so a slightly-off tap still hits it instead of the "tap empty area to close" background.
 */
@Composable
private fun SmallToggle(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Box(
        Modifier
            .width(68.dp)
            .fillMaxHeight()
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .background(if (active) Color.White else Color.Black, shape)
                .border(2.dp, if (active) Color.White else DimGray, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (active) Color.Black else Color.White, modifier = Modifier.size(26.dp))
        }
    }
}

/** Quick search: jump to a song, queue it next or add it to a playlist. */
@Composable
private fun SearchOverlay(
    container: AppContainer,
    onDismiss: () -> Unit,
    onPlayNow: (TrackEntity) -> Unit,
    onPlayNext: (TrackEntity) -> Unit,
    onAddToPlaylist: (TrackEntity) -> Unit,
) {
    BackHandler(onBack = onDismiss)
    val tracks by container.library.allTracks.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var queued by remember { mutableStateOf(setOf<String>()) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    val results = remember(query, tracks) {
        val terms = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
        if (terms.isEmpty()) {
            tracks.filter { it.lastPlayedAt > 0 }.sortedByDescending { it.lastPlayedAt }.take(30)
        } else {
            tracks.asSequence().filter { t ->
                terms.all { term ->
                    t.title.lowercase().contains(term) ||
                        t.artist?.lowercase()?.contains(term) == true ||
                        t.album?.lowercase()?.contains(term) == true
                }
            }.take(100).toList()
        }
    }

    Column(
        Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding().imePadding()
            // Swallow taps so they do not close the player underneath.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White) }
            TextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search songs, artists, albums") },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, contentDescription = "Clear") }
                    }
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color(0xFF1C1C1C),
                    unfocusedContainerColor = Color(0xFF1C1C1C),
                ),
                modifier = Modifier.weight(1f).focusRequester(focus),
            )
        }
        Text(
            if (query.isBlank()) "RECENTLY PLAYED" else "${results.size}${if (results.size == 100) "+" else ""} RESULTS",
            style = MaterialTheme.typography.labelMedium,
            color = Gray,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(results, key = { it.path }) { track ->
                Row(
                    Modifier.fillMaxWidth().height(64.dp).clickable { onPlayNow(track) }.padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(track.title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(track.artist, track.album).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = Gray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    val isQueued = track.path in queued
                    IconButton(
                        onClick = {
                            onPlayNext(track)
                            queued = queued + track.path
                        },
                        enabled = !isQueued,
                    ) {
                        Icon(
                            if (isQueued) Icons.Filled.Equalizer else Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = if (isQueued) "Plays next" else "Play next",
                            tint = if (isQueued) DimGray else Color.White,
                        )
                    }
                    IconButton(onClick = { onAddToPlaylist(track) }) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, contentDescription = "Add to playlist", tint = Color.White)
                    }
                }
                HorizontalDivider(color = Color(0xFF1C1C1C))
            }
        }
    }
}

@Composable
private fun PlaylistPicker(
    container: AppContainer,
    onDismiss: () -> Unit,
    onPick: (PlaylistSummary) -> Unit,
    onCreate: (String) -> Unit,
) {
    val playlists by container.library.playlistSummaries.collectAsStateWithLifecycle(initialValue = emptyList())
    var creating by remember { mutableStateOf(false) }
    if (creating) {
        NameDialog("New playlist", "", "Create", onDismiss = { creating = false }, onConfirm = onCreate)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add to playlist") },
        text = {
            LazyColumn(Modifier.height(320.dp)) {
                item {
                    Row(
                        Modifier.fillMaxWidth().height(52.dp).clickable { creating = true },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Text("New playlist…", style = MaterialTheme.typography.titleMedium)
                    }
                }
                items(playlists, key = { it.playlist.id }) { p ->
                    Row(
                        Modifier.fillMaxWidth().height(52.dp).clickable { onPick(p) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "${p.playlist.name} (${p.trackCount})",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Start,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Lets the element extend [horizontal] beyond its parent's side padding on both sides. */
private fun Modifier.bleed(horizontal: Dp): Modifier = layout { measurable, constraints ->
    val extra = (horizontal * 2).roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra),
    )
    layout(placeable.width - extra, placeable.height) { placeable.place(-extra / 2, 0) }
}
