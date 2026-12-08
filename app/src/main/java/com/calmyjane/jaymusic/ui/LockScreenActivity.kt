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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import com.calmyjane.jaymusic.R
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
 * turns off. If JayMusic was not on screen before locking, it goes to the background as soon as
 * the phone is unlocked. Swipe up reveals the library (the normal view) below it.
 */
class LockScreenActivity : ComponentActivity() {

    private lateinit var player: PlayerConnection

    /** Whether the phone is locked; shown in the player (swipe-up action and hint). */
    private var locked by mutableStateOf(false)

    /** Drawn plain black while moving to the background after unlocking (no flash of the UI). */
    private var hidden by mutableStateOf(false)

    /** Reacts as soon as the keyguard goes away, before the unlock broadcast (Android 13+). */
    private var keyguardListener: Any? = null

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_PRESENT) return
            locked = false
            leaveIfNotWanted()
        }
    }

    /** Opened on the lock screen while JayMusic was not on screen: leave once unlocked. */
    private val leaveAfterUnlock: Boolean get() = intent.getBooleanExtra(EXTRA_LEAVE, false)

    /**
     * After unlocking: JayMusic was not open before the phone was locked, so go to the
     * background and let the home screen or the previous app come back. Called from every
     * unlock signal (whichever comes first) and when the player becomes visible while unlocked
     * (e.g. it was started late), so it never stays by accident.
     */
    private fun leaveIfNotWanted() {
        if (!leaveAfterUnlock) return
        intent.putExtra(EXTRA_LEAVE, false) // Done; coming back to the app later shows it normally.
        hidden = true
        moveTaskToBack(true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The screen turned off again before the phone was unlocked: the player itself was on
        // screen then, which must not count as "JayMusic was open", so keep leaving after unlock.
        if (leaveAfterUnlock && getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            intent.putExtra(EXTRA_LEAVE, true)
        }
        setIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (!locked) leaveIfNotWanted()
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val listener = KeyguardManager.KeyguardLockedStateListener { isLocked ->
                locked = isLocked
                if (!isLocked) leaveIfNotWanted()
            }
            getSystemService(KeyguardManager::class.java).addKeyguardLockedStateListener(mainExecutor, listener)
            keyguardListener = listener
        }

        setContent {
            JayMusicTheme(ThemeMode.DARK) {
                if (hidden) {
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black),
                    )
                } else {
                    LockScreenPlayer(
                        container = container,
                        player = player,
                        scope = lifecycleScope,
                        locked = locked,
                        onOpenLibrary = { openNormalView(settings = false) },
                        onOpenSettings = { openNormalView(settings = true) },
                        onUnlock = { unlock(then = null) },
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        hidden = false
        isShowing = true
    }

    override fun onStop() {
        isShowing = false
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(unlockReceiver)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (keyguardListener as? KeyguardManager.KeyguardLockedStateListener)?.let {
                getSystemService(KeyguardManager::class.java).removeKeyguardLockedStateListener(it)
            }
        }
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
                    if (then != null) then() else leaveIfNotWanted()
                }
            },
        )
    }

    /**
     * Swipe up (library) or the gear (settings): the player slides up and away, revealing the
     * normal view below it. Unlocks first if needed.
     */
    private fun openNormalView(settings: Boolean) {
        unlock {
            // The normal view is usually right below in the same task; if the player was opened
            // on its own (from the background), or settings are wanted, start / update it.
            if (isTaskRoot || settings) {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_OPEN_SETTINGS, settings)
                        .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                )
            }
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.hold, R.anim.player_slide_out_up)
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

        private const val EXTRA_LEAVE = "leave_after_unlock"

        /**
         * @param leaveAfterUnlock opened for the lock screen while JayMusic was not on screen:
         *   go to the background once the phone is unlocked.
         * @param animated slide down from the top (swipe down in the library), else no animation.
         */
        fun intent(context: Context, leaveAfterUnlock: Boolean = false, animated: Boolean = false): Intent =
            Intent(context, LockScreenActivity::class.java)
                .putExtra(EXTRA_LEAVE, leaveAfterUnlock)
                // Same task as the rest of the app (one entry in the recent apps); an open player
                // is brought to the front instead of opening a second one.
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
                .apply { if (!animated) addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION) }

        /** Options for [intent] with `animated = true`: the player slides down over the library. */
        fun slideInOptions(context: Context): Bundle =
            android.app.ActivityOptions.makeCustomAnimation(context, R.anim.player_slide_in_down, R.anim.hold).toBundle()
    }
}
