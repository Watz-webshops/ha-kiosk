package io.hakiosk.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity

/** Checklist so the kiosk starts by itself after a reboot or an update. */
class StartupCheckActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        render()
        askAutoUpdateOnce()
    }

    /** First start: ask straight away to allow automatic updates from Home Assistant. */
    private fun askAutoUpdateOnce() {
        val prefs = Prefs(this)
        if (prefs.autoUpdateAsked || Updater.installAllowed(this)) return
        prefs.autoUpdateAsked = true
        android.app.AlertDialog.Builder(this)
            .setTitle("Automatisch bijwerken toestaan?")
            .setMessage(
                "Dan zet Home Assistant nieuwe versies van HA Kiosk vanzelf op deze tablet. " +
                    "Android vraagt hiervoor één keer de toestemming 'Onbekende apps installeren' voor HA Kiosk: " +
                    "zet ze aan en tik op Terug."
            )
            .setPositiveButton("Toestaan") { _, _ -> openUnknownSources() }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun openUnknownSources() {
        Foreground.pauseReopen()
        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
    }

    @SuppressLint("BatteryLife")
    private fun render() {
        val form = Form(this)
        form.title("Automatisch opstarten")
        form.text("Zodat HA Kiosk vanzelf opent na een herstart of update. Tik op een knop, zet de toestemming aan en kom terug.")

        fun row(ok: Boolean, label: String, hint: String, button: String?, open: (() -> Unit)?) {
            form.text((if (ok) "✅  " else "❌  ") + label, 17f, if (ok) Color.parseColor("#8BC34A") else Color.WHITE)
            form.text(hint, 13f)
            if (!ok && button != null && open != null) form.button(button) { runCatching(open) }
        }

        row(
            Launcher.overlayAllowed(this), "Weergeven boven andere apps",
            "Nodig om na een herstart vanzelf te openen.", "Toestaan",
        ) { Foreground.pauseReopen(); startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }

        row(
            Launcher.batteryUnrestricted(this), "Batterij: niet beperkt",
            "Anders legt Android (vooral Samsung) de app in de slaapstand.", "Niet beperken",
        ) { Foreground.pauseReopen(); startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) }

        row(
            Updater.installAllowed(this), "Automatisch bijwerken (onbekende apps installeren)",
            "Zodat Home Assistant nieuwe versies vanzelf op deze tablet zet.", "Toestaan",
        ) { openUnknownSources() }

        row(
            Launcher.isDefaultHome(this), "Startscherm (optioneel)",
            "Aanbevolen voor een wandtablet: de thuisknop brengt je dan terug naar de kiosk.", "Kiezen",
        ) { Foreground.pauseReopen(); startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }

        row(
            !Launcher.deviceSecure(this), "Geen pincode-schermvergrendeling",
            "Een kiosk hoort geen pincode, patroon of vingerafdruk te vragen. Kies bij Schermvergrendeling: Geen of Vegen. " +
                "Staat er toch een code op: zet bij 'App vastzetten' de optie 'Pincode vragen voor losmaken' uit.",
            "Schermvergrendeling openen",
        ) { Foreground.pauseReopen(); startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }

        row(
            Kiosk.isDeviceOwner(this), "Device owner (optioneel)",
            "Volledig vergrendelen en stil updaten. Eenmalig via een computer:\nadb shell dpm set-device-owner $packageName/.AdminReceiver",
            null, null,
        )

        form.text(if (Launcher.autostartOk(this)) "Automatisch opstarten: in orde." else "Automatisch opstarten: nog niet in orde.", 16f,
            if (Launcher.autostartOk(this)) Color.parseColor("#8BC34A") else Color.parseColor("#FFC107"))
        form.button("Klaar") {
            Prefs(this).startupCheckDone = true
            finish()
        }
        setContentView(form.root)
    }
}
