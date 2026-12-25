package com.vijayyaso.navgesture.recents

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache

/**
 * In-memory cache for Android-native task snapshots only.
 *
 * Preview pixels may enter this cache only after they have been returned by Shizuku's
 * `IActivityTaskManager.getTaskSnapshot()` path. There is deliberately no Accessibility
 * screenshot, MediaProjection, package-level thumbnail, or synthetic preview fallback.
 */
internal class TaskPreviewCache {

    private val maxCacheBytes: Int = (Runtime.getRuntime().maxMemory() / 6L)
        .toInt()
        .coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES)

    private val taskCache = object : LruCache<String, Bitmap>(maxCacheBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }

    /** Returns only the native snapshot previously cached for this exact task ID. */
    fun get(record: RecentTaskRecord): Bitmap? =
        taskCache.get(record.cacheKey)?.takeIf { !it.isRecycled }

    /** Stores a native task snapshot under its exact task key (`task:<taskId>`). */
    fun putTaskSnapshot(cacheKey: String, bitmap: Bitmap) {
        if (cacheKey.startsWith("task:") && !bitmap.isRecycled) {
            taskCache.put(cacheKey, bitmap)
        } else {
            bitmap.recycle()
        }
    }

    fun remove(record: RecentTaskRecord) {
        taskCache.remove(record.cacheKey)
    }

    fun trimMemory() {
        taskCache.trimToSize(maxCacheBytes / 2)
    }

    fun clear() {
        taskCache.evictAll()
    }

    fun shutdown() {
        clear()
    }

    /** Decodes JPEG bytes returned by Shizuku's native TaskSnapshot call. */
    fun decodeJpegBytes(bytes: ByteArray): Bitmap? = try {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    } catch (error: Throwable) {
        Log.w(TAG, "Native TaskSnapshot JPEG decode failed", error)
        null
    }

    private companion object {
        const val TAG = "NavGesture"
        const val MIN_CACHE_BYTES = 16 * 1024 * 1024
        const val MAX_CACHE_BYTES = 48 * 1024 * 1024
    }
}
