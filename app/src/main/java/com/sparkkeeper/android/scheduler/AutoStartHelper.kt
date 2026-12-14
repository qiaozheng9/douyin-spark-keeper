package com.sparkkeeper.android.scheduler

import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

enum class AutoStartStatus {
    GRANTED,
    DENIED,
    UNKNOWN,
}

/**
 * Helper to detect (where supported, e.g. Xiaomi HyperOS / MIUI) and jump directly
 * to the vendor's background auto-start management screen, with fallback to App Details.
 */
object AutoStartHelper {
    private const val MIUI_OP_AUTO_START = 10008

    fun queryStatus(context: Context): AutoStartStatus {
        val brand = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
        if (brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")) {
            return queryMiuiAutoStart(context)
        }
        return AutoStartStatus.UNKNOWN
    }

    private fun queryMiuiAutoStart(context: Context): AutoStartStatus {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val method = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
            )
            val result = method.invoke(appOps, MIUI_OP_AUTO_START, Process.myUid(), context.packageName) as Int
            if (result == AppOpsManager.MODE_ALLOWED) AutoStartStatus.GRANTED else AutoStartStatus.DENIED
        } catch (_: Exception) {
            AutoStartStatus.UNKNOWN
        }
    }

    fun openAutoStartSettings(context: Context) {
        val candidates = buildVendorIntents(context)
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                if (context.packageManager.resolveActivity(intent, 0) != null) {
                    context.startActivity(intent)
                    return
                }
            } catch (_: Exception) {
                continue
            }
        }
        // Try launching directly in case package visibility restricted resolveActivity
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return
            } catch (_: Exception) {
                continue
            }
        }
        openAppDetails(context)
    }

    private fun buildVendorIntents(context: Context): List<Intent> {
        val pkg = context.packageName
        return listOf(
            // Xiaomi / Redmi (HyperOS & MIUI)
            Intent("miui.intent.action.OP_AUTO_START").apply {
                addCategory(Intent.CATEGORY_DEFAULT)
            },
            Intent().setComponent(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity",
                ),
            ),
            // Huawei / Honor (HarmonyOS / EMUI / MagicOS)
            Intent().setComponent(
                ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                ),
            ),
            Intent().setComponent(
                ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity",
                ),
            ),
            Intent().setComponent(
                ComponentName(
                    "com.hihonor.systemmanager",
                    "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                ),
            ),
            // OPPO / OnePlus / Realme (ColorOS)
            Intent().setComponent(
                ComponentName(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity",
                ),
            ),
            Intent().setComponent(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                ),
            ),
            Intent().setComponent(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.startupapp.StartupAppListActivity",
                ),
            ),
            // vivo / iQOO (OriginOS / FuntouchOS)
            Intent().setComponent(
                ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                ),
            ),
            Intent().setComponent(
                ComponentName(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager",
                ),
            ),
            // Meizu
            Intent().setComponent(
                ComponentName(
                    "com.meizu.safe",
                    "com.meizu.safe.permission.SmartBGActivity",
                ),
            ),
            // Samsung
            Intent().setComponent(
                ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.battery.ui.BatteryActivity",
                ),
            ),
            // Fallback: App details page
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$pkg")
            },
        )
    }

    private fun openAppDetails(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
        }
    }
}
