package io.hakiosk.app

import android.app.ActivityManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/** PIN-protected settings, opened by tapping the top-left corner of the kiosk 5 times. */
class SettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)  // never ask the device PIN/fingerprint to reach the kiosk settings
        val prefs = Prefs(this)
        val form = Form(this)
        form.title("HA Kiosk instellingen")
        form.text("Versie ${BuildConfig.VERSION_NAME} · ${Bus.connection.value}")

        val url = form.field("Adres van Home Assistant", prefs.haUrl, InputType.TYPE_TEXT_VARIATION_URI)
        val path = form.field("Dashboard (pad of volledige URL)", prefs.dashboardPath)
        val timeout = form.field("Scherm uit na … seconden zonder aanraking/beweging (0 = nooit)", prefs.screenTimeoutSec.toString(), InputType.TYPE_CLASS_NUMBER)
        val motion = form.toggle("Scherm aan bij beweging (camera)", prefs.motionEnabled)
        val sensitivity = form.field("Gevoeligheid beweging (1-10)", prefs.motionSensitivity.toString(), InputType.TYPE_CLASS_NUMBER)
        val lock = form.toggle("Kiosk vergrendelen (app niet verlaten)", prefs.kioskLock)
        val saver = form.field("Screensaver (klok) na … seconden (0 = uit)", prefs.screensaverTimeoutSec.toString(), InputType.TYPE_CLASS_NUMBER)
        val maintenance = form.toggle("Onderhoudsmodus (ontgrendeld, geen timers)", prefs.maintenance)
        val zoom = form.field("Zoom dashboard in % (50-150, 100 = normaal)", prefs.zoom.toString(), InputType.TYPE_CLASS_NUMBER)
        val layout = form.field("Dashboardbreedte in px, uitzoomen (0 = uit)", prefs.layoutWidth.toString(), InputType.TYPE_CLASS_NUMBER)
        val pin = form.field("Pincode voor dit menu", prefs.pin, InputType.TYPE_CLASS_NUMBER)

        form.button("Opslaan") {
            prefs.haUrl = url.text.toString()
            prefs.dashboardPath = path.text.toString().trim()
            prefs.screenTimeoutSec = timeout.text.toString().toIntOrNull() ?: 0
            prefs.motionEnabled = motion.isChecked
            prefs.motionSensitivity = sensitivity.text.toString().toIntOrNull() ?: 5
            prefs.kioskLock = lock.isChecked
            prefs.screensaverTimeoutSec = saver.text.toString().toIntOrNull() ?: 0
            prefs.maintenance = maintenance.isChecked
            val newZoom = zoom.text.toString().toIntOrNull() ?: 100
            val newLayout = layout.text.toString().toIntOrNull() ?: 0
            // A fixed width wins over zoom: a changed zoom switches it off, else the zoom has no effect.
            prefs.layoutWidth = if (newZoom != prefs.zoom && newLayout == prefs.layoutWidth) 0 else newLayout
            prefs.zoom = newZoom
            if (pin.text.length >= 4) prefs.pin = pin.text.toString()
            if (!lock.isChecked && isInLockTask()) runCatching { stopLockTask() }
            KioskService.start(this, restart = true)
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_RELOAD, true))
            finish()
        }

        form.text("Status", 18f)
        val owner = Kiosk.isDeviceOwner(this)
        form.text(
            if (owner) "Device owner: ja. Vergrendeling en updates werken zonder vragen."
            else "Device owner: nee. Voor volledige vergrendeling eenmalig via adb:\nadb shell dpm set-device-owner $packageName/.AdminReceiver",
        )

        form.button("Automatisch opstarten controleren") {
            startActivity(Intent(this, StartupCheckActivity::class.java))
        }
        form.button("Zoeken naar update") {
            lifecycleScope.launch {
                Toast.makeText(this@SettingsActivity, Updater.installIfNewer(this@SettingsActivity, prefs).message, Toast.LENGTH_LONG).show()
            }
        }
        form.button("Opnieuw koppelen") {
            prefs.token = ""
            if (isInLockTask()) runCatching { stopLockTask() }
            startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        form.button("Kiosk verlaten") {
            prefs.kioskLock = false
            if (isInLockTask()) runCatching { stopLockTask() }
            finishAffinity()
        }
        if (owner) {
            form.button("Device owner verwijderen") {
                prefs.kioskLock = false
                if (isInLockTask()) runCatching { stopLockTask() }
                Kiosk.clearDeviceOwner(this)
                Toast.makeText(this, "Device owner verwijderd", Toast.LENGTH_LONG).show()
                recreate()
            }
        }
        setContentView(form.root)
    }

    private fun isInLockTask(): Boolean =
        getSystemService(ActivityManager::class.java).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
}
