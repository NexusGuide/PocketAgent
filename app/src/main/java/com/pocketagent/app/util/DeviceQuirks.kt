package com.pocketagent.app.util

/** Vendor-specific background restrictions (pure parts unit-tested). */
object DeviceQuirks {
    private val xiaomiNames = setOf("xiaomi", "redmi", "poco", "blackshark")

    /** Xiaomi, Redmi and POCO phones (MIUI / HyperOS) kill background apps unless Autostart is on. */
    fun isXiaomi(manufacturer: String?, brand: String?): Boolean =
        listOfNotNull(manufacturer, brand).any { it.trim().lowercase() in xiaomiNames }

    /** "HyperOS 1.0", "MIUI 14" or null, from ro.mi.os.version.name / ro.miui.ui.version.name. */
    fun romLabel(hyperOs: String?, miui: String?): String? = when {
        !hyperOs.isNullOrBlank() -> "HyperOS " + hyperOs.trim().removePrefix("OS")
        !miui.isNullOrBlank() -> "MIUI " + miui.trim().removePrefix("V").removePrefix("v")
        else -> null
    }

    /** Security-center screens for Autostart, most specific first (the caller falls back to app details). */
    val AUTOSTART_COMPONENTS = listOf(
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        "com.miui.securitycenter" to "com.miui.appmanager.ApplicationsDetailsActivity",
        "com.miui.powerkeeper" to "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
    )

    /** Battery-saver screen of one app on MIUI ("No restrictions"). Extras: package_name, package_label. */
    val BATTERY_COMPONENT = "com.miui.powerkeeper" to "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
}
