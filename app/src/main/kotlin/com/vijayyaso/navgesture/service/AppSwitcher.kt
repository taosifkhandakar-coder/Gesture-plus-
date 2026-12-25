// Copyright (C) 2026  Henrique Almeida <me@h3nc4.com>
//
// This file is part of HyperGesture.
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.
//
// You should have received a copy of the GNU General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

package com.vijayyaso.navgesture.service

import android.app.ActivityManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.util.Log
import com.vijayyaso.navgesture.gesture.RecentApps

/**
 * Walks the apps the user came from, which Android exposes to nobody: there is no global
 * action for it, so the order is read from usage events and the app is launched outright.
 *
 * Starting an activity from here is a background start, allowed only because the service
 * holds a visible accessibility overlay. Measured on HyperOS as
 * `BAL_ALLOW_NON_APP_VISIBLE_WINDOW`, so the edge strips are what make this legal.
 *
 * Needs the usage access the user grants in Settings, and reports [lastFailure] when it is
 * missing so the diagnostics panel can say so rather than the gesture looking broken.
 */
class AppSwitcher(internal val context: Context) {

    /**
     * Launches a selected app and reports failures to the diagnostics panel. This is the only way
     * an app is started, so the practice backstop sits here.
     */
    fun launch(packageName: String): Boolean {
        if (PracticeSession.blocks("launch", packageName)) return false
        return runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) {
                val message = "app switch: $packageName has no launcher entry"
                lastFailure = message
                Log.w(TAG, message)
                return false
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            // HyperOS supplies the slide animation; an activity trampoline added 190ms.
            context.startActivity(intent)
        }.onFailure { throwable ->
            lastFailure = "app switch: starting $packageName threw ${throwable.javaClass.name}"
            Log.w(TAG, "startActivity($packageName) threw", throwable)
        }.onSuccess {
            lastFailure = null
            Log.i(TAG, "ACTION_PERFORMED launch $packageName")
        }.isSuccess
    }

    /**
     * Apps by when each was last in front, newest first, every package once. Our own package
     * is dropped, and so is anything with no launcher entry: the home screen resumes between
     * every pair of apps and advertises CATEGORY_HOME rather than CATEGORY_LAUNCHER, so
     * leaving it in makes a step land on a package that cannot be started.
     */
    fun recentApps(): RecentList {
        val usage = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return RecentList(emptyList(), false)
        val now = System.currentTimeMillis()
        // Apps the user can still return to: recent ones whose process is alive. Clearing the
        // system recents kills those processes, so the row empties with it.
        val alive = runningPackages()
        val homes = homePackages()
        val short = recentApps(usage, now - TRAIL_WINDOW_MS, now, alive, homes)
            ?: return RecentList(emptyList(), false)
        if (!RecentApps.tooFew(short.packages, short.currentFirst)) return short
        // A long stay in one app leaves no resume in the short window; a day's events only
        // add older apps after the short list's, under the same filters.
        return recentApps(usage, now - WIDE_WINDOW_MS, now, alive, homes) ?: short
    }

    /**
     * Returns the package of the most recently resumed launchable app (excluding self, home
     * launchers, and MIUI housekeeping), used to float the currently open app.
     */
    fun currentAppPackage(): String? {
        val recent = recentApps()
        return if (recent.currentFirst) recent.packages.firstOrNull() else null
    }

    private fun recentApps(
        usage: UsageStatsManager,
        from: Long,
        now: Long,
        alive: Set<String>,
        homes: Set<String>,
    ): RecentList? {
        val events = runCatching { usage.queryEvents(from, now) }.getOrNull() ?: return null
        val resumed = mutableListOf<String>()
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType != UsageEvents.Event.ACTIVITY_RESUMED) continue
            resumed.add(event.packageName ?: continue)
        }
        val recent = if (alive.isEmpty()) resumed else resumed.filter { it in alive }
        Log.i(
            TAG,
            "SWITCHER_POOL window=${(now - from) / 60_000}min usage=${resumed.size} " +
                "running=${alive.size} kept=${recent.size}",
        )
        val ordered = RecentApps.order(
            recent.filterNot { it in HOUSEKEEPING },
            context.packageName,
            homes,
        ) { packageName ->
            context.packageManager.getLaunchIntentForPackage(packageName) != null
        }.take(MAX_APPS)
        // The raw newest event, before any filter: when it was dropped the user is in an app
        // the list hides, and the first listed app is not the current one.
        return RecentList(ordered, RecentApps.currentIsFirst(resumed, ordered))
    }

    /** [packages] newest first; [currentFirst] says the first one is the app in front now. */
    data class RecentList(val packages: List<String>, val currentFirst: Boolean)

    /**
     * Packages with a live process. Android hides other apps' processes from ordinary
     * callers on newer releases; an unusable answer (only ourselves) is treated as unknown.
     */
    @Suppress("DEPRECATION")
    private fun runningPackages(): Set<String> = runCatching {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return emptySet()
        val packages = manager.runningAppProcesses.orEmpty()
            .flatMap { it.pkgList?.toList().orEmpty() }
            .toSet()
        if (packages.size <= 1) emptySet() else packages
    }.getOrDefault(emptySet())

    internal fun homePackages(): Set<String> =
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            0,
        ).mapNotNull { it.activityInfo?.packageName }.toSet()

    companion object {
        private const val TAG = "NavGesture"
        private const val TRAIL_WINDOW_MS = 30L * 60L * 1000L

        /** Read only when the short window gives too few apps; heavier, so never first. */
        private const val WIDE_WINDOW_MS = 24L * 60L * 60L * 1000L

        /** A row, not a list: the panel shows six, so anything past eight is unreachable. */
        private const val MAX_APPS = 8

        /**
         * MIUI starts these itself, for scans and installs, so they would sit in the row
         * permanently without the user ever opening them.
         */
        private val HOUSEKEEPING = setOf(
            "com.miui.securitycenter",
            "com.miui.securityadd",
            "com.miui.securitycore",
            "com.lbe.security.miui",
        )

        @Volatile
        var lastFailure: String? = null
            private set
    }
}
