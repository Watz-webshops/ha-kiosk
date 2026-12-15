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
    data class ConfirmInstall(val intent: Intent) : UiCommand()
    /** Settings changed from HA: reload the dashboard if it changed, re-apply the kiosk lock. */
    data class SettingsChanged(val dashboardChanged: Boolean) : UiCommand()
}

/** What the screen reports back, sent on to Home Assistant by the service. */
data class ScreenState(val screenOn: Boolean = true, val brightness: Int = -1, val url: String = "")

/** In-process message bus between the service and the activity. */
object Bus {
    val ui = MutableSharedFlow<UiCommand>(extraBufferCapacity = 16)
    val screen = MutableStateFlow(ScreenState())
    val motion = MutableStateFlow(false)
    val connection = MutableStateFlow("Niet verbonden")
}
