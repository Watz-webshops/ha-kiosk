package io.hakiosk.app

import android.content.Intent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** Commands for the kiosk screen (MainActivity). */
sealed class UiCommand {
    data object ScreenOn : UiCommand()
    data object ScreenOff : UiCommand()
    data object Wake : UiCommand()  // motion seen: screen on and reset the idle timer
    data class Brightness(val percent: Int) : UiCommand()
    data object Reload : UiCommand()
    data class LoadUrl(val url: String) : UiCommand()
    /** Settings changed from HA: reload the dashboard if it changed, re-apply lock, orientation. */
    data class SettingsChanged(val dashboardChanged: Boolean, val alwaysOnSwitchedOn: Boolean = false) : UiCommand()
    data object ScreensaverOn : UiCommand()
    data object ScreensaverOff : UiCommand()
    data object ToBackground : UiCommand()
    data object LoadStartUrl : UiCommand()
    data object RestartApp : UiCommand()
    data object ClearCache : UiCommand()
    data class Overlay(val text: String, val seconds: Int) : UiCommand()
    data class Screenshot(val requestId: String) : UiCommand()
    /** From HA (trusted): open the settings without asking the PIN. */
    data object OpenSettings : UiCommand()
}

/** What the screen reports back, sent on to Home Assistant by the service. */
data class ScreenState(
    val screenOn: Boolean = true,
    val brightness: Int = -1,
    val url: String = "",
    val screensaverOn: Boolean = false,
    val orientation: Int = 0,
    val dimmed: Boolean = false,
)

/** Why the idle timer was last reset ("touch", "motion", "ha") and when (epoch ms). */
data class WakeEvent(val reason: String, val at: Long)

/** Answer to a request from HA (camera snapshot, screenshot): base64 JPEG or an error. */
data class Reply(val requestId: String, val data: String?, val error: String?)

/** In-process message bus between the service and the activity. */
object Bus {
    val ui = MutableSharedFlow<UiCommand>(extraBufferCapacity = 16)
    val screen = MutableStateFlow(ScreenState())
    val motion = MutableStateFlow(false)
    val connection = MutableStateFlow("Niet verbonden")
    val wake = MutableStateFlow(WakeEvent("start", System.currentTimeMillis()))
    /** Last touch/motion/command, epoch ms. Not collected: read when sending state. */
    @Volatile var lastInteraction: Long = System.currentTimeMillis()
    val replies = MutableSharedFlow<Reply>(extraBufferCapacity = 8)
    /** Android's "install this update?" screen, waiting for the kiosk screen to show it. */
    val pendingInstall = MutableStateFlow<Intent?>(null)
    /** "", downloading, installing, waiting_for_user, installed, cancelled, failed: <reason> */
    val updateStatus = MutableStateFlow("")

    /** Reset the idle timer. The reason is published at most every 30 s per reason to keep
     *  Home Assistant from being flooded by motion events. */
    fun noteActivity(reason: String) {
        val now = System.currentTimeMillis()
        lastInteraction = now
        val last = wake.value
        if (last.reason != reason || now - last.at > 30_000) wake.value = WakeEvent(reason, now)
    }
}
