package io.hakiosk.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log

/**
 * The device's own charge limit ("Battery protection", "Protect battery", "Conservation mode").
 *
 * Android has no public API for it, so it lives in a vendor-specific system setting. Writing
 * Settings.Global/Secure needs WRITE_SECURE_SETTINGS, which only adb can grant:
 *   adb shell pm grant io.hakiosk.app android.permission.WRITE_SECURE_SETTINGS
 *
 * A setting is named "table:key", e.g. "global:protect_battery". The app scans the three tables for
 * likely names and reports them to HA, so the right one can be picked per device.
 */
object ChargeLimit {
    private const val TAG = "ChargeLimit"
    val TABLES = listOf("global", "secure", "system")

    /** Known names, with the value for "limit on" and "limit off". Best guesses: vendors change them. */
    data class Known(val ref: String, val on: String, val off: String)

    val KNOWN = listOf(
        Known("global:protect_battery", "1", "0"), // Samsung One UI 3-6: "Protect battery" (85 %)
        Known("global:battery_protection", "1", "0"),
        Known("secure:battery_protection", "1", "0"),
        Known("system:battery_protection", "1", "0"),
        Known("system:protect_battery", "1", "0"),
        Known("secure:charge_optimization_mode", "1", "0"), // Pixel "Charging optimization"
        Known("global:battery_conservation_mode", "1", "0"),
        Known("system:conservation_mode", "1", "0"), // Lenovo (guess)
    )

    private val PATTERN = Regex(
        "(?i)(protect.*batt|batt.*protect|batt.*(limit|care|health|conserv|saver_charg)|charg.*(limit|optim|protect|control|stop|level|max)|conservation|smart_charg|adaptive_charg)",
    )
    private val VALID_REF = Regex("^(global|secure|system):[A-Za-z0-9_.\\-]{1,100}$")

    fun validRef(ref: String) = VALID_REF.matches(ref)

    fun canWrite(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Settings whose name looks like a charge limit, as "table:key" to value. */
    fun scan(ctx: Context): Map<String, String?> {
        val found = linkedMapOf<String, String?>()
        for (table in TABLES) {
            runCatching {
                ctx.contentResolver.query(Uri.parse("content://settings/$table"), arrayOf("name", "value"), null, null, null)
                    ?.use { c ->
                        while (c.moveToNext()) {
                            val name = c.getString(0) ?: continue
                            if (PATTERN.containsMatchIn(name)) found["$table:$name"] = c.getString(1)
                        }
                    }
            }.onFailure { Log.d(TAG, "scan $table: ${it.message}") }
        }
        for (k in KNOWN) if (k.ref !in found) read(ctx, k.ref)?.let { found[k.ref] = it }
        return found.entries.take(40).associate { it.key to it.value }
    }

    /** The setting to use: the configured one, else the first known one that exists on this device. */
    fun pick(configured: String, found: Map<String, String?>): String? =
        configured.takeIf { validRef(it) } ?: KNOWN.firstOrNull { it.ref in found }?.ref

    /** Default on/off values for a setting. */
    fun values(ref: String): Pair<String, String> =
        KNOWN.firstOrNull { it.ref == ref }?.let { it.on to it.off } ?: ("1" to "0")

    private val PERCENT_KEY = Regex("(?i)(level|limit|percent|threshold|max|stop)")

    /** A charge percentage the device reports in one of the found settings, if any. */
    fun limitPercent(found: Map<String, String?>): Int? =
        found.entries.firstOrNull { (k, v) -> PERCENT_KEY.containsMatchIn(k.substringAfter(':')) && v?.toIntOrNull() in 50..100 }
            ?.value?.toIntOrNull()

    /** Plain-language reading of the setting, in Dutch. */
    fun describe(ref: String?, value: String?, on: String, off: String, found: Map<String, String?>): String {
        if (ref == null) return "Geen laadbegrenzing-instelling gevonden"
        val pct = limitPercent(found)
        val state = when (value) {
            null -> "niet ingesteld (standaard: uit)"
            on -> "aan"
            off -> "uit"
            else -> "waarde $value"
        }
        val stops = when {
            value != on -> ""
            pct != null -> ", stopt bij $pct %"
            ref == "global:protect_battery" -> ", stopt bij 85 % (One UI 6.1+: 80 %)"
            else -> ""
        }
        return "Batterijbescherming $state$stops ($ref)"
    }

    fun read(ctx: Context, ref: String): String? {
        if (!validRef(ref)) return null
        val (table, key) = ref.split(":", limit = 2)
        val cr = ctx.contentResolver
        return runCatching {
            when (table) {
                "global" -> Settings.Global.getString(cr, key)
                "secure" -> Settings.Secure.getString(cr, key)
                else -> Settings.System.getString(cr, key)
            }
        }.getOrNull()
    }

    fun write(ctx: Context, ref: String, value: String): Boolean {
        if (!validRef(ref) || !canWrite(ctx)) return false
        val (table, key) = ref.split(":", limit = 2)
        val cr = ctx.contentResolver
        return runCatching {
            when (table) {
                "global" -> Settings.Global.putString(cr, key, value)
                "secure" -> Settings.Secure.putString(cr, key, value)
                else -> Settings.System.putString(cr, key, value)
            }
        }.onFailure { Log.w(TAG, "write $ref=$value: ${it.message}") }.getOrDefault(false)
    }
}
