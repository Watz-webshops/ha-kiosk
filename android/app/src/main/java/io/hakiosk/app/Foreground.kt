package io.hakiosk.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock

/** Whether one of the app's own screens is in front, and the "reopen after closing" watchdog. */
object Foreground {
    @Volatile private var started = 0
    @Volatile private var pausedUntil = 0L

    val visible: Boolean get() = started > 0

    /** Called before the app opens an Android settings screen itself (permissions): do not pull
     *  the kiosk back over it for a while. */
    fun pauseReopen(ms: Long = 180_000) {
        pausedUntil = SystemClock.elapsedRealtime() + ms
    }

    val reopenPaused: Boolean get() = SystemClock.elapsedRealtime() < pausedUntil

    fun register(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(a: Activity) { started++; pausedUntil = 0L }
        override fun onActivityStopped(a: Activity) { started = (started - 1).coerceAtLeast(0) }
        override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
        override fun onActivityResumed(a: Activity) = Unit
        override fun onActivityPaused(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit
    })

    /**
     * One watchdog tick. [awaySince] is when the app was first seen in the background (null = in
     * front or not watching). Returns the new awaySince and whether to reopen now.
     */
    fun tick(now: Long, awaySince: Long?, reopenAfterSec: Int, watching: Boolean): Pair<Long?, Boolean> {
        if (reopenAfterSec <= 0 || !watching) return null to false
        val since = awaySince ?: return now to false
        return if (now - since >= reopenAfterSec * 1000L) now to true else since to false
    }

    enum class Away { NONE, KEEP_AWAKE, BRING_BACK }

    /** What to do while another screen covers the kiosk for [awayMs] (null = kiosk in front or
     *  not watching): keep the screen awake, and after the kiosk's own screen timeout (at least
     *  60 s, so there is time to answer a prompt) bring the kiosk back. Never during an update. */
    fun awayAction(awayMs: Long?, screenTimeoutSec: Int, updating: Boolean): Away = when {
        awayMs == null -> Away.NONE
        updating || screenTimeoutSec <= 0 -> Away.KEEP_AWAKE
        awayMs >= maxOf(screenTimeoutSec, 60) * 1000L -> Away.BRING_BACK
        else -> Away.KEEP_AWAKE
    }
}
