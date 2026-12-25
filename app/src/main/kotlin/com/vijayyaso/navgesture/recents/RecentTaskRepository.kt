package com.vijayyaso.navgesture.recents

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.util.Log
import android.util.LruCache
import com.vijayyaso.navgesture.shizuku.ShizukuManager
import com.vijayyaso.navgesture.shizuku.ShizukuStatus
import org.json.JSONArray

/**
 * Task-oriented repository for One UI 7 Tilt Stack Recent Apps.
 *
 * Source priority:
 * 1. Direct Shizuku `IActivityTaskManager.getRecentTasks` (zero legacy/closed ghost tasks).
 * 2. Shizuku `dumpsys activity recents` filtered strictly via `Visible recent tasks`.
 * No UsageStats synthetic-task fallback is used: every card must represent a real Android task
 * with a real task ID so focus, dismissal, and native TaskSnapshot retrieval remain task-based.
 *
 * Protects locked apps from single removal and Close all.
 */
internal class RecentTaskRepository(private val context: Context) {

    private val iconCache = LruCache<String, Drawable>(48)
    private val labelCache = LruCache<String, String>(64)

    /** Resolves all known home/launcher packages (dynamic query + common OEM launchers). */
    fun homePackages(): Set<String> {
        val queried = runCatching {
            context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                0,
            ).mapNotNull { it.activityInfo?.packageName }.toSet()
        }.getOrDefault(emptySet())
        return queried + KNOWN_LAUNCHERS
    }

    /** Resolves real Android recent tasks on a background thread through Shizuku. */
    fun loadRecentTasks(lockedPackages: Set<String> = emptySet()): List<RecentTaskRecord> {
        if (ShizukuManager.refreshStatus() != ShizukuStatus.READY) return emptyList()
        val excluded = homePackages() + SYSTEM_EXCLUDED
        val nativeTasks = loadFromShizukuNative(excluded, lockedPackages)
        if (nativeTasks != null) return nativeTasks
        return loadFromShizukuDumpsys(excluded, lockedPackages) ?: emptyList()
    }

    fun restoreTask(record: RecentTaskRecord): Boolean {
        if (record.taskId >= 0 && ShizukuManager.refreshStatus() == ShizukuStatus.READY) {
            if (ShizukuManager.focusTask(context, record.taskId)) {
                Log.i(TAG, "RECENTS_RESTORED_TASK id=${record.taskId} pkg=${record.packageName}")
                return true
            }
            val cmp = record.componentName
            if (!cmp.isNullOrBlank() && SAFE_COMPONENT.matches(cmp)) {
                val start = ShizukuManager.execCommand(
                    context,
                    arrayOf("am", "start", "-n", cmp, "-f", LAUNCH_FLAGS_HEX),
                )
                if (start != null && start.isSuccess && !start.output.contains("Error:", ignoreCase = true)) {
                    Log.i(TAG, "RECENTS_RESTORED_CMP cmp=$cmp")
                    return true
                }
            }
        }
        return launchViaIntent(record)
    }

    /**
     * Normally closes a task by removing it from Android's recent-task list without calling
     * `am force-stop`, matching native Recents swipe-up behavior. Refuses to close locked tasks.
     */
    fun removeTask(record: RecentTaskRecord, remainingTasks: List<RecentTaskRecord>): Boolean {
        if (record.isLocked) {
            Log.i(TAG, "RECENTS_REMOVE_SKIPPED_LOCKED pkg=${record.packageName}")
            return false
        }
        if (ShizukuManager.refreshStatus() != ShizukuStatus.READY) return false
        val ok = ShizukuManager.removeAndStopTask(
            context = context,
            taskId = record.taskId,
            packageName = record.packageName,
            forceStopPkg = false,
        )
        Log.i(
            TAG,
            "RECENTS_REMOVE_TASK_NORMAL id=${record.taskId} pkg=${record.packageName} ok=$ok",
        )
        return ok
    }

    /** Normally closes every unlocked recent task without force-stopping any packages. */
    fun removeAllTasks(records: List<RecentTaskRecord>, lockedPackages: Set<String>): Boolean {
        val unlocked = records.filterNot { it.isLocked || it.packageName in lockedPackages }
        if (unlocked.isEmpty()) return true
        if (ShizukuManager.refreshStatus() != ShizukuStatus.READY) return false
        val protected = protectedPackages() + lockedPackages
        val safePackages = unlocked
            .map { it.packageName }
            .distinct()
            .filterNot { it in protected }
        if (safePackages.isEmpty()) return false
        val ok = ShizukuManager.clearAllRecentTasks(context, safePackages)
        Log.i(TAG, "RECENTS_CLEAR_ALL_NORMAL unlocked=${unlocked.size} pkgs=${safePackages.size} ok=$ok")
        return ok
    }

    private fun loadFromShizukuNative(
        excluded: Set<String>,
        lockedPackages: Set<String>,
    ): List<RecentTaskRecord>? {
        val rawJson = ShizukuManager.getActiveRecentTasksJson(context) ?: return null
        val parsed = runCatching {
            val array = JSONArray(rawJson)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val taskId = obj.optInt("taskId", -1)
                    val pkg = obj.optString("packageName")
                    if (taskId < 0 || pkg.isBlank()) continue
                    if (pkg == context.packageName || pkg in excluded) continue
                    val cmp = obj.optString("componentName").takeIf { it.isNotBlank() }
                    val lastActive = obj.optLong("lastActiveTime", 0L)
                    add(
                        RecentsDumpsysParser.ParsedRecentTask(
                            taskId = taskId,
                            packageName = pkg,
                            componentName = cmp,
                            lastActiveTime = lastActive,
                        ),
                    )
                }
            }
        }.getOrNull() ?: return null

        return hydrateRecords(parsed, lockedPackages)
    }

    private fun loadFromShizukuDumpsys(
        excluded: Set<String>,
        lockedPackages: Set<String>,
    ): List<RecentTaskRecord>? {
        val dump = ShizukuManager.execCommand(
            context,
            arrayOf("dumpsys", "activity", "recents"),
        ) ?: return null
        if (!dump.isSuccess || dump.output.isBlank()) return null

        val parsed = RecentsDumpsysParser.parse(
            output = dump.output,
            selfPackage = context.packageName,
            excludedPackages = excluded,
        )
        return hydrateRecords(parsed, lockedPackages)
    }

    private fun hydrateRecords(
        parsed: List<RecentsDumpsysParser.ParsedRecentTask>,
        lockedPackages: Set<String>,
    ): List<RecentTaskRecord> {
        if (parsed.isEmpty()) return emptyList()
        val pm = context.packageManager
        return parsed.mapNotNull { entry ->
            val info = runCatching { pm.getApplicationInfo(entry.packageName, 0) }.getOrNull()
                ?: return@mapNotNull null
            val label = labelCache.get(entry.packageName)
                ?: pm.getApplicationLabel(info).toString().also { labelCache.put(entry.packageName, it) }
            val icon = iconCache.get(entry.packageName)
                ?: runCatching { pm.getApplicationIcon(info) }.getOrNull()?.also {
                    iconCache.put(entry.packageName, it)
                }
            RecentTaskRecord(
                taskId = entry.taskId,
                packageName = entry.packageName,
                componentName = entry.componentName,
                label = label,
                icon = icon,
                preview = null,
                lastActiveTime = entry.lastActiveTime,
                isLocked = entry.packageName in lockedPackages,
            )
        }
    }

    private fun launchViaIntent(record: RecentTaskRecord): Boolean = runCatching {
        val intent = if (!record.componentName.isNullOrBlank()) {
            ComponentName.unflattenFromString(record.componentName)?.let { cmp ->
                Intent(Intent.ACTION_MAIN).apply {
                    component = cmp
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED,
                    )
                }
            }
        } else {
            null
        } ?: context.packageManager.getLaunchIntentForPackage(record.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        } ?: return false

        context.startActivity(intent)
        true
    }.onFailure {
        Log.w(TAG, "Failed to restore task ${record.packageName}", it)
    }.getOrDefault(false)

    private fun protectedPackages(): Set<String> =
        homePackages() + SYSTEM_EXCLUDED + context.packageName + SHIZUKU_PACKAGE

    private companion object {
        const val TAG = "NavGesture"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val LAUNCH_FLAGS_HEX = "0x10300000"
        val SAFE_COMPONENT = Regex("""^[A-Za-z0-9._]+/[A-Za-z0-9._$]+$""")

        val KNOWN_LAUNCHERS = setOf(
            "com.miui.home",
            "com.mi.android.globallauncher",
            "com.miui.personalassistant",
            "com.android.launcher",
            "com.android.launcher2",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.sec.android.app.launcher",
            "ginlemon.flowerfree",
        )

        val SYSTEM_EXCLUDED = setOf(
            "com.android.systemui",
            "com.miui.securitycenter",
            "com.miui.securityadd",
            "com.miui.securitycore",
            "com.lbe.security.miui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
        )
    }
}
