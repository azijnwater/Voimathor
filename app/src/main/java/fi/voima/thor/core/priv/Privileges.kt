package fi.voima.thor.core.priv

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import fi.voima.thor.core.root.RootClient

/**
 * The elevated access Voimathor needs, granted in one onboarding step: PServer (root), overlays (the panel and power's
 * in-game overlay), usage access (game detection), notifications and the battery exemption (the foreground service),
 * and secure settings (the panel).
 * With PServer present, [grantAll] grants everything in one pass; each item also has a manual fallback.
 */
enum class Grant(val title: String, val why: String) {
    PSERVER("Root access", "Built into the Thor. Clocks, fan, radios and screens"),
    OVERLAY("Display over other apps", "Bottom screen panel and in-game overlay"),
    USAGE("Usage access", "Per-game settings"),
    NOTIFICATIONS("Notifications", "Keeps Voimathor running"),
    BATTERY("Unrestricted battery", "Keeps Voimathor running during sleep"),
    SECURE_SETTINGS("Write secure settings", "Bottom screen toggles"),
    SYSTEM_SETTINGS("Modify system settings", "Display modes and brightness"),
    BLUETOOTH("Nearby devices", "Bluetooth toggle"),
}

object Privileges {
    fun status(context: Context): Map<Grant, Boolean> = Grant.entries.associateWith { has(context, it) }

    fun has(context: Context, g: Grant): Boolean = when (g) {
        Grant.PSERVER -> RootClient.shared.available()
        Grant.OVERLAY -> Settings.canDrawOverlays(context)
        Grant.USAGE -> appOpAllowed(context, AppOpsManager.OPSTR_GET_USAGE_STATS)
        Grant.NOTIFICATIONS -> context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        Grant.BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        Grant.SECURE_SETTINGS -> context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        Grant.SYSTEM_SETTINGS -> Settings.System.canWrite(context)
        Grant.BLUETOOTH -> context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }

    private fun appOpAllowed(context: Context, op: String): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(op, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }

    /** Grants everything through PServer. Returns the grants still missing afterwards. Run off the main thread. */
    fun grantAll(context: Context): Set<Grant> {
        val pkg = context.packageName
        val statements = mutableListOf(
            "appops set $pkg SYSTEM_ALERT_WINDOW allow",
            "appops set $pkg GET_USAGE_STATS allow",
            "pm grant $pkg android.permission.POST_NOTIFICATIONS",
            "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
            "dumpsys deviceidle whitelist +$pkg",
            // The bottom-screen panel needs these too.
            "appops set $pkg WRITE_SETTINGS allow",
            "pm grant $pkg android.permission.BLUETOOTH_CONNECT",
            // Sleep delays of a minute or more use exact alarms.
            "appops set $pkg SCHEDULE_EXACT_ALARM allow",
            // The updater installs new versions over the app without a prompt.
            "appops set $pkg REQUEST_INSTALL_PACKAGES allow",
        )
        RootClient.shared.runAll(statements)
        return status(context).filterValues { !it }.keys
    }

    fun manualIntent(context: Context, g: Grant): Intent? {
        val pkgUri = Uri.parse("package:${context.packageName}")
        return when (g) {
            Grant.PSERVER, Grant.SECURE_SETTINGS -> null
            Grant.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri)
            Grant.USAGE -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            Grant.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            Grant.BATTERY -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri)
            Grant.SYSTEM_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkgUri)
            Grant.BLUETOOTH -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri)
        }?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

