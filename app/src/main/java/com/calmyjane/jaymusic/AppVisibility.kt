package com.calmyjane.jaymusic

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock

/** Tracks whether one of the app's screens is visible, to decide how the big player behaves. */
object AppVisibility : Application.ActivityLifecycleCallbacks {

    /** Number of the app's activities that are started (visible) right now. */
    @Volatile
    var started = 0
        private set

    /** elapsedRealtime when an activity of the app was last stopped. */
    @Volatile
    private var lastStoppedAt = 0L

    /**
     * The app was on screen just now. The screen-off broadcast can arrive after the visible
     * activity was already stopped, so "just now" includes the last two seconds.
     */
    fun wasVisibleRecently(): Boolean = started > 0 || SystemClock.elapsedRealtime() - lastStoppedAt < 2_000

    override fun onActivityStarted(activity: Activity) {
        started++
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        lastStoppedAt = SystemClock.elapsedRealtime()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
