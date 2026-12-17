package io.hakiosk.app

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.security.MessageDigest

/** Downloads the APK that the HA integration serves and installs it over this app. */
object Updater {
    private val client = OkHttpClient()

    data class Result(val ok: Boolean, val message: String)

    /** Device owner installs silently; otherwise "Install unknown apps" must be allowed for this app. */
    fun installAllowed(ctx: Context) = Kiosk.isDeviceOwner(ctx) || ctx.packageManager.canRequestPackageInstalls()

    /** Package that installed this app ("installer of record"), if Android tells. */
    fun installer(ctx: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 30) ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName
        else @Suppress("DEPRECATION") ctx.packageManager.getInstallerPackageName(ctx.packageName)
    }.getOrNull()

    /** Android 14+: an app store that claimed the updates of this app (then Android always asks). */
    private fun updateOwner(ctx: Context): String? = if (Build.VERSION.SDK_INT >= 34) runCatching {
        ctx.packageManager.getInstallSourceInfo(ctx.packageName).updateOwnerPackageName
    }.getOrNull() else null

    /** Null when updates install without asking, else why Android will ask once on the tablet. */
    fun silentUpdateBlocker(ctx: Context): String? = when {
        Kiosk.isDeviceOwner(ctx) -> null
        Build.VERSION.SDK_INT < 31 -> "Android ${Build.VERSION.RELEASE} vraagt altijd een bevestiging (stil kan vanaf Android 12 of als device owner)"
        !ctx.packageManager.canRequestPackageInstalls() -> "'Onbekende apps installeren' staat uit voor HA Kiosk"
        ctx.checkSelfPermission("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION") != android.content.pm.PackageManager.PERMISSION_GRANTED ->
            "deze app-versie mist de toestemming om stil bij te werken; de volgende update vraagt nog één bevestiging"
        updateOwner(ctx).let { it != null && it != ctx.packageName } ->
            "updates van deze app zijn voorbehouden aan ${updateOwner(ctx)}"
        else -> null
    }

    data class Available(val versionCode: Int, val versionName: String, val sha256: String, val path: String)

    suspend fun check(prefs: Prefs): Available? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url("${prefs.haUrl}/api/ha_kiosk/version").build()).execute().use { r ->
                if (!r.isSuccessful) return@use null
                val o = JSONObject(r.body!!.string())
                Available(
                    o.getInt("version_code"), o.getString("version_name"),
                    o.optString("sha256"), o.getString("download_path"),
                )
            }
        }.onFailure { Log.w(TAG, "version check failed: ${it.message}") }.getOrNull()
    }

    /** Returns a human-readable result. Installs silently as device owner, else Android asks once. */
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    /** One at a time: a second request (HA's automatic update and the button together) waits for
     *  nothing and reports that an update is already running. */
    suspend fun installIfNewer(ctx: Context, prefs: Prefs, force: Boolean = false): Result {
        if (!running.compareAndSet(false, true)) return Result(true, "Update is al bezig")
        return try { installOnce(ctx, prefs, force) } finally { running.set(false) }
    }

    private suspend fun installOnce(ctx: Context, prefs: Prefs, force: Boolean): Result = withContext(Dispatchers.IO) {
        fun fail(msg: String) = Result(false, msg)
        val available = check(prefs) ?: return@withContext fail("Geen update-informatie van Home Assistant")
        if (!force && available.versionCode <= BuildConfig.VERSION_CODE) return@withContext Result(true, "Al de nieuwste versie")
        // An install is already waiting for confirmation: show that one again instead of starting a
        // second session (two sessions for the same app fail with "Session files in use").
        Bus.pendingInstall.value?.let {
            Bus.pendingInstall.value = Intent(it)
            Bus.ui.tryEmit(UiCommand.ScreenOn)
            Launcher.bringToFront(ctx)
            return@withContext Result(true, "Er wacht al een update: bevestig ze op de tablet")
        }
        if (Bus.updateStatus.value in listOf("downloading", "installing")) {
            return@withContext Result(true, "Update is al bezig")
        }
        if (!installAllowed(ctx)) {
            return@withContext fail("Sta op de tablet 'Onbekende apps installeren' toe voor HA Kiosk (zie de controlelijst)")
        }
        Bus.updateStatus.value = "downloading"

        val bytes = client.newCall(Request.Builder().url(prefs.haUrl + available.path).build()).execute().use { r ->
            if (!r.isSuccessful) return@withContext fail("Download mislukt (${r.code})")
            r.body!!.bytes()
        }
        if (available.sha256.isNotEmpty()) {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (!digest.equals(available.sha256, ignoreCase = true)) return@withContext fail("Controle (sha256) mislukt")
        }

        val installer = ctx.packageManager.packageInstaller
        // Leftover sessions of earlier attempts (dialog never answered) would block this one.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            // Android 14+: keep this app the owner of its updates, so later ones stay silent.
            if (Build.VERSION.SDK_INT >= 34) setRequestUpdateOwnership(true)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("ha-kiosk.apk", 0, bytes.size.toLong()).use { it.write(bytes); session.fsync(it) }
            val pi = PendingIntent.getBroadcast(
                ctx, sessionId, Intent(ctx, InstallResultReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pi.intentSender)
        }
        Bus.updateStatus.value = "installing"
        Result(true, "Versie ${available.versionName} wordt geïnstalleerd")
    }

    private const val TAG = "Updater"
}
