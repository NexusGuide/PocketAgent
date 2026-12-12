package com.pocketagent.app.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.pocketagent.app.util.DeviceQuirks

/** Battery-optimization exemption and Xiaomi (MIUI/HyperOS) Autostart helpers. */
object BackgroundHelper {
    val isXiaomi: Boolean get() = DeviceQuirks.isXiaomi(Build.MANUFACTURER, Build.BRAND)

    @SuppressLint("PrivateApi")
    private fun sysProp(name: String): String? = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String
    } catch (_: Throwable) { null }

    /** "HyperOS 1.0" / "MIUI 14" on Xiaomi phones, else null. */
    val romLabel: String? get() = if (!isXiaomi) null else DeviceQuirks.romLabel(sysProp("ro.mi.os.version.name"), sysProp("ro.miui.ui.version.name"))

    fun ignoringBatteryOptimizations(c: Context, pkg: String = c.packageName): Boolean =
        (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(pkg)

    /** System dialog "Let app always run in background?" (needs REQUEST_IGNORE_BATTERY_OPTIMIZATIONS). Falls back to the list screen. */
    @SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizations(c: Context): Boolean = tryStart(c,
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName)),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    /** MIUI/HyperOS Autostart list; falls back to the app's details screen. */
    fun openAutostart(c: Context): Boolean = tryStart(c,
        *DeviceQuirks.AUTOSTART_COMPONENTS.map { (p, cls) -> Intent().setComponent(ComponentName(p, cls)).putExtra("package_name", c.packageName) }.toTypedArray(),
        appDetails(c.packageName))

    /** Battery saver of [pkg] (e.g. Termux) on MIUI ("No restrictions"), else the app's details screen. */
    fun openAppBattery(c: Context, pkg: String, label: String): Boolean = tryStart(c,
        *(if (isXiaomi) arrayOf(Intent().setComponent(ComponentName(DeviceQuirks.BATTERY_COMPONENT.first, DeviceQuirks.BATTERY_COMPONENT.second))
            .putExtra("package_name", pkg).putExtra("package_label", label)) else emptyArray()),
        appDetails(pkg))

    fun appDetails(pkg: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))

    private fun tryStart(c: Context, vararg intents: Intent): Boolean {
        for (i in intents) {
            try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) {}
        }
        return false
    }
}
