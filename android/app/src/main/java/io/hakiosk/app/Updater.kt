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
    suspend fun installIfNewer(ctx: Context, prefs: Prefs, force: Boolean = false): String = withContext(Dispatchers.IO) {
        val available = check(prefs) ?: return@withContext "Geen update-informatie van Home Assistant"
        if (!force && available.versionCode <= BuildConfig.VERSION_CODE) return@withContext "Al de nieuwste versie"

        val bytes = client.newCall(Request.Builder().url(prefs.haUrl + available.path).build()).execute().use { r ->
            if (!r.isSuccessful) return@withContext "Download mislukt (${r.code})"
            r.body!!.bytes()
        }
        if (available.sha256.isNotEmpty()) {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            if (!digest.equals(available.sha256, ignoreCase = true)) return@withContext "Controle (sha256) mislukt"
        }

        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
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
        "Versie ${available.versionName} wordt geïnstalleerd"
    }

    private const val TAG = "Updater"
}
