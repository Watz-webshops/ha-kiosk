package io.hakiosk.app

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter

/** Device-owner helpers. Device owner is optional: set once with adb (see README). */
object Kiosk {
    fun admin(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)

    fun dpm(ctx: Context) = ctx.getSystemService(DevicePolicyManager::class.java)

    fun isDeviceOwner(ctx: Context): Boolean = dpm(ctx).isDeviceOwnerApp(ctx.packageName)

    fun isAdminActive(ctx: Context): Boolean = dpm(ctx).isAdminActive(admin(ctx))

    /** As device owner: allow lock task without prompts and make this app the home screen. */
    fun applyDeviceOwnerPolicies(ctx: Context) {
        if (!isDeviceOwner(ctx)) return
        val dpm = dpm(ctx)
        val admin = admin(ctx)
        dpm.setLockTaskPackages(admin, arrayOf(ctx.packageName))
        val filter = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addCategory(Intent.CATEGORY_DEFAULT)
        }
        dpm.addPersistentPreferredActivity(admin, filter, ComponentName(ctx, MainActivity::class.java))
    }

    /** Hand the tablet back: remove device owner (only from the PIN-protected settings). */
    fun clearDeviceOwner(ctx: Context) {
        if (!isDeviceOwner(ctx)) return
        val dpm = dpm(ctx)
        dpm.clearPackagePersistentPreferredActivities(admin(ctx), ctx.packageName)
        dpm.setLockTaskPackages(admin(ctx), arrayOf())
        @Suppress("DEPRECATION")
        dpm.clearDeviceOwnerApp(ctx.packageName)
    }
}
