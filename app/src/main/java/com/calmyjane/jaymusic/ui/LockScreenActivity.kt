package com.calmyjane.jaymusic.ui

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.calmyjane.jaymusic.appContainer
import com.calmyjane.jaymusic.data.ThemeMode
import com.calmyjane.jaymusic.playback.LockScreenLauncher
import com.calmyjane.jaymusic.playback.PlayerConnection
import com.calmyjane.jaymusic.ui.lockscreen.LockScreenPlayer
import com.calmyjane.jaymusic.ui.theme.JayMusicTheme

/**
 * Full screen player with very large buttons; the app's main screen and shown on top of the lock
 * screen.
 *
 * Android's own lock screen media controls are drawn by the system and their size cannot be
 * changed by apps (some manufacturers make them tiny). This activity opens when the app is
 * started, and the [com.calmyjane.jaymusic.playback.PlaybackService] opens it when the screen
 * turns off or the phone is unlocked; it stays after unlocking until the user leaves it (back,
 * library).
 */
class LockScreenActivity : ComponentActivity() {

    private lateinit var player: PlayerConnection

    /** Whether the phone is locked; shown in the player (swipe-up action and hint). */
    private var locked by mutableStateOf(false)

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT) return
            locked = false
            // Opened over another app: get out of the way once the phone is unlocked. Opened from
            // JayMusic (app start, or locked while JayMusic was on screen): stay.
            if (!stayAfterUnlock) finish()
        }
    }

    private val stayAfterUnlock: Boolean get() = intent.getBooleanExtra(EXTRA_STAY, false)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Once asked to stay after unlocking, a later automatic start does not undo that.
        if (stayAfterUnlock) intent.putExtra(EXTRA_STAY, true)
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastCreatedAt = android.os.SystemClock.elapsedRealtime()
        showOnLockScreen()
        LockScreenLauncher.dismissNotification(this)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.BLACK), SystemBarStyle.dark(android.graphics.Color.BLACK))

        val container = applicationContext.appContainer
        player = PlayerConnection(this, container.mediaCache, container.connection, lifecycleScope)
        player.connect()
        ContextCompat.registerReceiver(
            this,
            unlockReceiver,
            IntentFilter(Intent.ACTION_USER_PRESENT),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        setContent {
            JayMusicTheme(ThemeMode.DARK) {
                LockScreenPlayer(
                    container = container,
                    player = player,
                    scope = lifecycleScope,
                    locked = locked,
                    onOpenLibrary = ::openLibrary,
                    onUnlock = { unlock(then = null) },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        isShowing = true
    }

    override fun onStop() {
        isShowing = false
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(unlockReceiver)
        player.release()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun showOnLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
    }

    /**
     * Swipe up while locked: asks for the PIN / fingerprint like the normal lock screen does.
     * Afterwards the player stays if it belongs to the app, else the app below comes back.
     */
    private fun unlock(then: (() -> Unit)?) {
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!keyguard.isKeyguardLocked) {
            locked = false
            then?.invoke()
            return
        }
        keyguard.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    locked = false
                    if (then != null) then() else if (!stayAfterUnlock) finish()
                }
            },
        )
    }

    /** Library, playlists and settings: the normal app view (unlocks first if needed). */
    private fun openLibrary() {
        unlock {
            // The normal view is usually right below in the same task; if the player was opened
            // on its own (from the background), start it first.
            if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    companion object {
        /** True while the player is on screen, so it is not opened twice. */
        @Volatile
        var isShowing = false
            private set

        /** elapsedRealtime of the last onCreate, to tell whether a start request worked. */
        @Volatile
        var lastCreatedAt = 0L
            private set

        private const val EXTRA_STAY = "stay_after_unlock"

        /** @param stayAfterUnlock keep showing after the phone is unlocked (opened by the user). */
        fun intent(context: Context, stayAfterUnlock: Boolean = false): Intent =
            Intent(context, LockScreenActivity::class.java)
                .putExtra(EXTRA_STAY, stayAfterUnlock)
                // Same task as the rest of the app (one entry in the recent apps); an open player
                // is brought to the front instead of opening a second one.
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION,
                )
    }
}
