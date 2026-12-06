package com.zerolag.livestudio.util

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.util.Locale

/**
 * Helper to open OEM-specific autostart / app-launch / background battery screens
 * so Dual Mic AccessibilityService stays alive, falling back safely to App Info.
 */
object OemBackgroundSettings {

    internal fun getCandidateIntents(
        context: Context,
        manufacturer: String = Build.MANUFACTURER ?: ""
    ): List<Intent> {
        val appPackage = context.packageName
        val oem = manufacturer.trim().lowercase(Locale.US)
        val intents = mutableListOf<Intent>()

        fun addComponent(pkg: String, cls: String, configure: (Intent.() -> Unit)? = null) {
            val intent = Intent().apply {
                component = ComponentName(pkg, cls)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                configure?.invoke(this)
            }
            intents.add(intent)
        }

        when {
            oem.contains("xiaomi") || oem.contains("redmi") || oem.contains("poco") -> {
                addComponent(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
                addComponent(
                    "com.miui.powerkeeper",
                    "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"
                ) {
                    putExtra("package_name", appPackage)
                    putExtra("package_label", "KU LIVE")
                }
                addComponent(
                    "com.miui.securitycenter",
                    "com.miui.powercenter.PowerSettings"
                )
            }

            oem.contains("oppo") || oem.contains("realme") -> {
                addComponent(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                )
                addComponent(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.startupapp.StartupAppListActivity"
                )
                addComponent(
                    "com.oplus.battery",
                    "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
                )
                addComponent(
                    "com.oppo.safe",
                    "com.oppo.safe.permission.startup.StartupAppListActivity"
                )
                addComponent(
                    "com.coloros.oppoguardelf",
                    "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"
                )
            }

            oem.contains("vivo") || oem.contains("iqoo") -> {
                addComponent(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
                )
                addComponent(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"
                )
                addComponent(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.BgStartUpManagerActivity"
                )
                addComponent(
                    "com.vivo.abe",
                    "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"
                )
            }

            oem.contains("samsung") -> {
                addComponent(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.battery.ui.BatteryActivity"
                )
                addComponent(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.ui.battery.BatteryActivity"
                )
                addComponent(
                    "com.samsung.android.sm",
                    "com.samsung.android.sm.battery.ui.BatteryActivity"
                )
                addComponent(
                    "com.samsung.android.sm_cn",
                    "com.samsung.android.sm.ui.ram.AutoRunActivity"
                )
            }

            oem.contains("huawei") || oem.contains("honor") -> {
                addComponent(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"
                )
                addComponent(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.optimize.process.ProtectActivity"
                )
                addComponent(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"
                )
            }

            oem.contains("oneplus") -> {
                addComponent(
                    "com.oneplus.security",
                    "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"
                )
                addComponent(
                    "com.oplus.battery",
                    "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"
                )
                addComponent(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity"
                )
            }
        }

        return intents
    }

    internal fun buildAppDetailsFallbackIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    private fun resolveActivityCompat(pm: PackageManager, intent: Intent): ResolveInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun openBackgroundSettings(
        context: Context,
        manufacturer: String = Build.MANUFACTURER ?: "",
        starter: (Intent) -> Unit = { intent -> context.startActivity(intent) }
    ): Boolean {
        val pm = context.packageManager
        val candidates = getCandidateIntents(context, manufacturer)
        for (intent in candidates) {
            val resolved = resolveActivityCompat(pm, intent)
            if (resolved != null) {
                try {
                    starter(intent)
                    return true
                } catch (_: SecurityException) {
                    // Protected/non-exported OEM screen on this OS version -> continue to next candidate
                } catch (_: Throwable) {
                    // Activity launch failed -> continue to next candidate
                }
            }
        }

        val fallback = buildAppDetailsFallbackIntent(context)
        if (resolveActivityCompat(pm, fallback) != null) {
            try {
                starter(fallback)
                return true
            } catch (_: SecurityException) {
            } catch (_: Throwable) {
            }
        }
        return try {
            starter(fallback)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }
}
