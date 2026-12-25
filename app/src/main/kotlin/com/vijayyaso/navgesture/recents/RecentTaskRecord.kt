package com.vijayyaso.navgesture.recents

import android.graphics.Bitmap
import android.graphics.drawable.Drawable

/**
 * Represents a single recent task inside the One UI 7 Tilt Stack switcher.
 *
 * Identity is keyed by [taskId] (never solely by [packageName]) so multiple separate tasks
 * belonging to the same application (e.g. two Chrome windows) remain distinct cards.
 * Only real task IDs returned through Shizuku are represented; preview and task actions never
 * use package-only synthetic entries.
 */
internal data class RecentTaskRecord(
    val taskId: Int,
    val packageName: String,
    val componentName: String?,
    val label: String,
    val icon: Drawable?,
    val preview: Bitmap?,
    val lastActiveTime: Long = 0L,
    val isLocked: Boolean = false,
) {
    /** Stable key for task-specific preview caching and selection retention. */
    val cacheKey: String
        get() = if (taskId >= 0) "task:$taskId" else "pkg:$packageName"
}
