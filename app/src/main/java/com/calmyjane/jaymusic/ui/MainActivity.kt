package com.calmyjane.jaymusic.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.calmyjane.jaymusic.AppVisibility
import com.calmyjane.jaymusic.appContainer
import com.calmyjane.jaymusic.ui.screens.ExclusionsScreen
import com.calmyjane.jaymusic.ui.screens.LibraryScreen
import com.calmyjane.jaymusic.ui.screens.LockScreenSettingsScreen
import com.calmyjane.jaymusic.ui.screens.MiniPlayer
import com.calmyjane.jaymusic.ui.screens.PlayerScreen
import com.calmyjane.jaymusic.ui.screens.PlaylistDetailScreen
import com.calmyjane.jaymusic.ui.screens.PlaylistsScreen
import com.calmyjane.jaymusic.ui.screens.ServerScreen
import com.calmyjane.jaymusic.ui.screens.SettingsScreen
import com.calmyjane.jaymusic.ui.theme.JayMusicTheme
import com.calmyjane.jaymusic.ui.theme.isDarkTheme

class MainActivity : ComponentActivity() {

    /**
     * The big player is the app's main screen: opening the app (also coming back from another
     * app) shows it. Library, playlists and settings are behind it (its library button or back).
     */
    override fun onStart() {
        super.onStart()
        val skip = skipNextStartCheck
        skipNextStartCheck = false
        // More than this activity visible = we are coming back from the big player itself.
        // Also not while a settings page is open (e.g. coming back from a permission screen).
        if (skip || onSubPage || AppVisibility.started > 1) return
        val settings = applicationContext.appContainer.settings.state.value
        // Not before the NAS is set up: that happens in the normal view.
        if (settings.lockScreenPlayer && settings.isConfigured) {
            startActivity(LockScreenActivity.intent(this))
        }
    }


    private val vm: MainViewModel by viewModels()

    /** Bumped when the player's gear asks for the settings tab. */
    private var settingsRequests by mutableIntStateOf(0)

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_SETTINGS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_SETTINGS)
            settingsRequests++
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** A page on top of a tab is open (server, lock screen setup, ...). */
    var onSubPage = false

    /** Recreated (e.g. rotation): the first start is not a return to the app. */
    private var skipNextStartCheck = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        skipNextStartCheck = savedInstanceState != null
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            val dark = isDarkTheme(settings.theme)
            LaunchedEffect(dark) {
                val style = if (dark) {
                    SystemBarStyle.dark(android.graphics.Color.BLACK)
                } else {
                    SystemBarStyle.light(android.graphics.Color.WHITE, android.graphics.Color.BLACK)
                }
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            JayMusicTheme(settings.theme) {
                AppRoot(vm, settingsRequests)
            }
        }
    }

    companion object {
        const val EXTRA_OPEN_SETTINGS = "open_settings"
    }
}

private enum class Tab(val label: String) { LIBRARY("Library"), PLAYLISTS("Playlists"), SETTINGS("Settings") }

/** Pages opened on top of a tab. */
private sealed interface Page {
    data class Playlist(val id: Long) : Page
    data object Exclusions : Page
    data object Server : Page
    data object LockScreen : Page
}

@Composable
private fun AppRoot(vm: MainViewModel, settingsRequests: Int) {
    var tab by rememberSaveable { mutableStateOf(Tab.LIBRARY) }
    var page by remember { mutableStateOf<Page?>(null) }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        vm.messages.collect { snackbar.showSnackbar(it) }
    }

    LaunchedEffect(settingsRequests) {
        if (settingsRequests > 0) {
            tab = Tab.SETTINGS
            page = null
            playerOpen = false
        }
    }

    // Pulling down past the top of a list brings the big player back (it slides in from above).
    val pullThreshold = with(LocalDensity.current) { 120.dp.toPx() }
    val pullToPlayer = remember(context, pullThreshold) {
        object : NestedScrollConnection {
            var pulled = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f) {
                    pulled = 0f
                    return Offset.Zero
                }
                pulled += available.y
                if (pulled >= pullThreshold) {
                    pulled = Float.NEGATIVE_INFINITY // once per gesture
                    context.startActivity(
                        LockScreenActivity.intent(context, animated = true),
                        LockScreenActivity.slideInOptions(context),
                    )
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                pulled = 0f
                return Velocity.Zero
            }
        }
    }

    BackHandler(enabled = page != null && !playerOpen) { page = null }
    LaunchedEffect(page) { (context as? MainActivity)?.onSubPage = page != null }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            modifier = if (playerOpen) Modifier else Modifier.nestedScroll(pullToPlayer),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                Column {
                    MiniPlayer(vm, onOpen = { playerOpen = true })
                    NavigationBar(containerColor = MaterialTheme.colorScheme.background) {
                        Tab.entries.forEach { t ->
                            NavigationBarItem(
                                selected = tab == t && page == null,
                                onClick = { tab = t; page = null },
                                icon = {
                                    Icon(
                                        when (t) {
                                            Tab.LIBRARY -> Icons.Filled.LibraryMusic
                                            Tab.PLAYLISTS -> Icons.AutoMirrored.Filled.QueueMusic
                                            Tab.SETTINGS -> Icons.Filled.Settings
                                        },
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(t.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.background,
                                    indicatorColor = MaterialTheme.colorScheme.onBackground,
                                ),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            when (val p = page) {
                is Page.Playlist -> PlaylistDetailScreen(vm, p.id, padding, onBack = { page = null })
                Page.Exclusions -> ExclusionsScreen(vm, padding, onBack = { page = null })
                Page.Server -> ServerScreen(vm, padding, onBack = { page = null })
                Page.LockScreen -> LockScreenSettingsScreen(vm, padding, onBack = { page = null })
                null -> when (tab) {
                    Tab.LIBRARY -> LibraryScreen(vm, padding)
                    Tab.PLAYLISTS -> PlaylistsScreen(vm, padding, onOpen = { page = Page.Playlist(it) })
                    Tab.SETTINGS -> SettingsScreen(
                        vm,
                        padding,
                        onOpenServer = { page = Page.Server },
                        onOpenExclusions = { page = Page.Exclusions },
                        onOpenLockScreen = { page = Page.LockScreen },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = playerOpen,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
        ) {
            BackHandler { playerOpen = false }
            PlayerScreen(vm, onClose = { playerOpen = false })
        }
    }
}
