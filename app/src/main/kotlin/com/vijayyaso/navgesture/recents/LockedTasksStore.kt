package com.vijayyaso.navgesture.recents

import android.content.Context

/**
 * Persists user-locked apps in One UI 7 Recent Apps so locked apps survive swipe-up attempts,
 * Close all, and app/service restarts until explicitly unlocked.
 */
internal class LockedTasksStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    @Volatile
    private var cachedLocked: Set<String> = readFromDisk()

    fun isLocked(packageName: String): Boolean = packageName in cachedLocked

    fun lockedPackages(): Set<String> = cachedLocked

    /** Toggles lock state for [packageName] and returns the new locked state. */
    fun toggle(packageName: String): Boolean {
        synchronized(lock) {
            val updated = cachedLocked.toMutableSet()
            val nowLocked = if (packageName in updated) {
                updated.remove(packageName)
                false
            } else {
                updated.add(packageName)
                true
            }
            cachedLocked = updated.toSet()
            prefs.edit().putStringSet(KEY_LOCKED_PACKAGES, updated).apply()
            return nowLocked
        }
    }

    /** Sets lock state explicitly for [packageName]. */
    fun setLocked(packageName: String, locked: Boolean) {
        synchronized(lock) {
            val updated = cachedLocked.toMutableSet()
            val changed = if (locked) updated.add(packageName) else updated.remove(packageName)
            if (!changed) return
            cachedLocked = updated.toSet()
            prefs.edit().putStringSet(KEY_LOCKED_PACKAGES, updated).apply()
        }
    }

    /** Replaces the entire local lock set (used when syncing from HyperOS `locked_apps`). */
    fun replaceAll(packages: Set<String>) {
        synchronized(lock) {
            if (packages == cachedLocked) return
            cachedLocked = packages.toSet()
            prefs.edit().putStringSet(KEY_LOCKED_PACKAGES, cachedLocked.toMutableSet()).apply()
        }
    }

    private fun readFromDisk(): Set<String> =
        prefs.getStringSet(KEY_LOCKED_PACKAGES, null)?.toSet().orEmpty()

    private companion object {
        const val PREFS_NAME = "recents_lock_prefs"
        const val KEY_LOCKED_PACKAGES = "locked_packages"
    }
}
