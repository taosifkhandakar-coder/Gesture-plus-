package com.vijayyaso.navgesture.shizuku

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.system.exitProcess

/**
 * Runs inside the Shizuku privileged process (shell UID).
 *
 * Provides:
 * - [startNativeSmallFreeform]: calls HyperOS's native
 *   `android.util.MiuiMultiWindowUtils.startSmallFreeformForControlCenter(Context)` for the
 *   currently open app.
 * - [launchFloating]: launches a specific package in freeform mode via
 *   `am start -n <component> --windowingMode 5` and resizes it to the requested aspect ratio.
 * - [getActiveRecentTasksJson], [getTaskSnapshotBundle], [focusTask], [removeAndStopTask],
 *   and [clearAllRecentTasks]: direct `IActivityTaskManager` / `IActivityManager` calls for
 *   accurate recent tasks, high-resolution `TaskSnapshot` frames, and genuine task closing.
 */
class ShizukuShellService() : IShellUserService.Stub() {

    private var injectedContext: Context? = null

    @Volatile
    private var snapshotPermissionDenied = false

    constructor(context: Context) : this() {
        injectedContext = context
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(args: Array<out String>?): String {
        if (args.isNullOrEmpty()) return "exit=2\nempty command"
        return runCommand(args)
    }

    override fun launchFloating(
        component: String?,
        packageName: String?,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): String {
        if (component.isNullOrBlank() || packageName.isNullOrBlank()) {
            return "error: missing component or package"
        }
        if (!SAFE_COMPONENT.matches(component) || !SAFE_PACKAGE.matches(packageName)) {
            return "error: invalid component or package"
        }

        val startResult = runCommand(
            arrayOf("am", "start", "-n", component, "--windowingMode", WINDOWING_MODE_FREEFORM),
        )
        if (!startResult.startsWith("exit=0") || startResult.contains("Error:", ignoreCase = true)) {
            return "error: start failed ($startResult)"
        }

        val taskId = waitForTaskId(packageName)
            ?: return "error: could not detect task for $packageName"

        return resizeTask(taskId, left, top, right, bottom)
    }

    override fun resizeFloating(
        packageName: String?,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): String {
        if (packageName.isNullOrBlank() || !SAFE_PACKAGE.matches(packageName)) {
            return "error: invalid package"
        }
        val taskId = streamFindTaskId(packageName, requireFreeform = true)
            ?: return "not_freeform"
        return resizeTask(taskId, left, top, right, bottom)
    }

    override fun startNativeSmallFreeform(): String = runCatching {
        val sysContext = resolveSystemContext()
        val clazz = Class.forName(MIUI_MULTI_WINDOW_UTILS)
        val method = clazz.getDeclaredMethod(NATIVE_SMALL_FREEFORM_METHOD, Context::class.java).apply {
            isAccessible = true
        }
        val result = method.invoke(null, sysContext)
        if (result is Boolean && !result) {
            "error: $NATIVE_SMALL_FREEFORM_METHOD returned false"
        } else {
            "ok result=${result ?: "void"}"
        }
    }.getOrElse { throwable ->
        val root = (throwable as? InvocationTargetException)?.targetException ?: throwable
        "error: ${root.javaClass.simpleName}: ${root.message}"
    }

    override fun floatAppNative(
        component: String?,
        packageName: String?,
        alreadyForeground: Boolean,
    ): String {
        if (!alreadyForeground) {
            if (component.isNullOrBlank() || packageName.isNullOrBlank()) {
                return "error: missing component or package"
            }
            if (!SAFE_COMPONENT.matches(component) || !SAFE_PACKAGE.matches(packageName)) {
                return "error: invalid component or package"
            }
            val startResult = runCommand(arrayOf("am", "start", "-n", component))
            if (!startResult.startsWith("exit=0") || startResult.contains("Error:", ignoreCase = true)) {
                return "error: start failed ($startResult)"
            }
            runCatching { Thread.sleep(FOREGROUND_SETTLE_MS) }
        }
        return startNativeSmallFreeform()
    }

    /**
     * Queries `IActivityTaskManager.getRecentTasks(64, RECENT_IGNORE_UNAVAILABLE, userId)` directly
     * so closed/excluded legacy tasks are omitted. Returns `""` on API failure so callers can
     * distinguish an error from a genuinely empty list (`"[]"`).
     */
    @SuppressLint("PrivateApi")
    override fun getActiveRecentTasksJson(): String {
        return try {
            val atm = resolveActivityTaskManager() ?: return ""
            val userId = resolveCurrentUserId()
            val rawTasks = invokeGetRecentTasks(atm, MAX_RECENT_TASKS, RECENT_IGNORE_UNAVAILABLE, userId)
                ?: return ""
            val json = JSONArray()
            val seenIds = HashSet<Int>()

            for (info in rawTasks) {
                if (info == null) continue
                val taskId = readIntField(info, "taskId", -1)
                    .let { if (it >= 0) it else readIntField(info, "id", -1) }
                if (taskId < 0 || !seenIds.add(taskId)) continue

                val activityType = readActivityType(info)
                if (activityType == ACTIVITY_TYPE_HOME ||
                    activityType == ACTIVITY_TYPE_RECENTS ||
                    activityType == ACTIVITY_TYPE_ASSISTANT ||
                    activityType == ACTIVITY_TYPE_DREAM
                ) {
                    continue
                }

                val baseIntent = readField(info, "baseIntent") as? Intent
                if (baseIntent != null && (baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0) {
                    continue
                }

                val component = readComponentName(info, "realActivity")
                    ?: readComponentName(info, "origActivity")
                    ?: readComponentName(info, "topActivity")
                    ?: readComponentName(info, "baseActivity")
                    ?: baseIntent?.component

                val pkg = component?.packageName ?: baseIntent?.`package` ?: continue
                if (pkg.isBlank() || !SAFE_PACKAGE.matches(pkg)) continue

                val componentStr = component?.flattenToShortString().orEmpty()
                val lastActive = readLongField(info, "lastActiveTime", 0L)
                val isRunning = readBooleanField(info, "isRunning", false)
                val numActivities = readIntField(info, "numActivities", 0)

                json.put(
                    JSONObject().apply {
                        put("taskId", taskId)
                        put("packageName", pkg)
                        put("componentName", componentStr)
                        put("lastActiveTime", lastActive)
                        put("isRunning", isRunning)
                        put("numActivities", numActivities)
                    },
                )
            }
            json.toString()
        } catch (throwable: Throwable) {
            val root = (throwable as? InvocationTargetException)?.targetException ?: throwable
            Log.w(TAG, "getActiveRecentTasksJson failed: ${root.javaClass.simpleName}: ${root.message}")
            ""
        }
    }

    /**
     * Fetches an Android-native Recents preview for [taskId].
     *
     * ActivityTaskManager.takeTaskSnapshot(updateCache=false) is tried first for a currently
     * visible task, followed by WindowManager.snapshotTaskForRecents() and the cached
     * ActivityTaskManager.getTaskSnapshot() path for background tasks. Every route returns
     * Android TaskSnapshot content and remains subject to READ_FRAME_BUFFER and system policy.
     * No display screenshot, MediaProjection, Accessibility capture, or generated placeholder is used.
     */
    @SuppressLint("PrivateApi")
    override fun getTaskSnapshotBundle(taskId: Int, highRes: Boolean): Bundle? {
        if (taskId < 0) return snapshotFailureBundle("Invalid task ID: $taskId")
        if (snapshotPermissionDenied) return snapshotFailureBundle(FAILURE_READ_FRAME_BUFFER)

        var stage = "resolve_window_manager"
        val attempts = mutableListOf<String>()
        return try {
            val atm = resolveActivityTaskManager()
                ?: return snapshotFailureBundle("ActivityTaskManager unavailable")

            // FIRST: ask Android for a fresh real-content snapshot. This is particularly
            // important for the app currently in the foreground: takeTaskSnapshot() requires
            // task.isVisible(), so callers must request it before launching their Recents UI.
            stage = "takeTaskSnapshot_visible_task"
            val freshTaskSnapshot = invokeTakeTaskSnapshot(atm, taskId)
            if (freshTaskSnapshot != null) {
                val freshJpeg = encodeTaskSnapshotToJpeg(freshTaskSnapshot, highRes)
                if (freshJpeg != null) {
                    Log.d(TAG, "takeTaskSnapshot($taskId, updateCache=false) returned a usable native preview")
                    val orientation = invokeNoArg(freshTaskSnapshot, "getOrientation") as? Int ?: 0
                    val rotation = invokeNoArg(freshTaskSnapshot, "getRotation") as? Int ?: 0
                    return snapshotBundle(freshJpeg, orientation, rotation)
                }
                attempts += "takeTaskSnapshot returned a TaskSnapshot but its HardwareBuffer could not be encoded"
            } else {
                attempts += "takeTaskSnapshot returned null (task may not be visible) or is unavailable"
            }

            // SECOND: use WindowManager's native Recents snapshot entry point. It may be able
            // to return a snapshot for tasks which have already transitioned to the background.
            stage = "snapshotTaskForRecents"
            val freshBitmap = try {
                invokeSnapshotTaskForRecents(taskId)
            } catch (throwable: Throwable) {
                val root = unwrapSnapshotFailure(throwable)
                if (root is SecurityException) throw root
                attempts += "snapshotTaskForRecents failed: ${root.javaClass.simpleName}: ${root.message ?: "no detail"}"
                Log.w(TAG, "snapshotTaskForRecents($taskId) failed", root)
                null
            }
            if (freshBitmap != null) {
                stage = "encode_snapshotTaskForRecents_bitmap"
                val freshJpeg = encodeBitmapToJpeg(freshBitmap, highRes)
                if (freshJpeg != null) {
                    Log.d(TAG, "snapshotTaskForRecents($taskId) returned a usable native preview")
                    return snapshotBundle(freshJpeg)
                }
                attempts += "snapshotTaskForRecents returned a Bitmap but JPEG encoding failed"
            } else if (attempts.none { it.startsWith("snapshotTaskForRecents failed") }) {
                attempts += "snapshotTaskForRecents returned null or is unavailable"
            }

            // THIRD: read Android's own cached TaskSnapshot, including disk-restored snapshots.
            stage = "getTaskSnapshot_cached"
            val cachedSnapshot = invokeGetTaskSnapshot(atm, taskId, isLowRes = !highRes)
            if (cachedSnapshot != null) {
                val cachedJpeg = encodeTaskSnapshotToJpeg(cachedSnapshot, highRes)
                if (cachedJpeg != null) {
                    Log.d(TAG, "getTaskSnapshot($taskId) returned a usable native preview")
                    val colorOrientation = invokeNoArg(cachedSnapshot, "getOrientation") as? Int ?: 0
                    val colorRotation = invokeNoArg(cachedSnapshot, "getRotation") as? Int ?: 0
                    return snapshotBundle(cachedJpeg, colorOrientation, colorRotation)
                }
                attempts += "getTaskSnapshot returned an object but its HardwareBuffer could not be encoded"
            } else {
                attempts += "getTaskSnapshot returned null or no compatible method was available"
            }

            val detail = attempts.joinToString("; ").take(MAX_FAILURE_DETAIL_CHARS)
            Log.w(TAG, "Native preview unavailable for task=$taskId: $detail")
            snapshotFailureBundle(detail.ifBlank { FAILURE_TASK_SNAPSHOT_UNAVAILABLE })
        } catch (throwable: Throwable) {
            val root = unwrapSnapshotFailure(throwable)
            if (root is SecurityException) {
                snapshotPermissionDenied = true
                Log.w(TAG, "Native TaskSnapshot blocked by READ_FRAME_BUFFER permission at $stage", root)
                snapshotFailureBundle(FAILURE_READ_FRAME_BUFFER)
            } else {
                val detail = "stage=$stage ${root.javaClass.simpleName}: ${root.message ?: "no detail"}"
                Log.w(TAG, "getTaskSnapshotBundle($taskId) failed: $detail", root)
                snapshotFailureBundle(detail.take(MAX_FAILURE_DETAIL_CHARS))
            }
        }
    }

    private fun encodeTaskSnapshotToJpeg(snapshot: Any, highRes: Boolean): ByteArray? {
        val buffer = readHardwareBuffer(snapshot) ?: return null
        val colorSpace = invokeNoArg(snapshot, "getColorSpace") as? ColorSpace
        return encodeBufferToJpeg(buffer, colorSpace, highRes)
    }

    private fun unwrapSnapshotFailure(throwable: Throwable): Throwable {
        var current = throwable
        val seen = HashSet<Throwable>()
        while (seen.add(current)) {
            val next = when (current) {
                is InvocationTargetException -> current.targetException
                else -> current.cause?.takeIf { it is SecurityException }
            } ?: break
            current = next
        }
        return current
    }

    private fun snapshotBundle(bytes: ByteArray, orientation: Int = 0, rotation: Int = 0): Bundle =
        Bundle().apply {
            putByteArray(KEY_JPEG_BYTES, bytes)
            putInt(KEY_ORIENTATION, orientation)
            putInt(KEY_ROTATION, rotation)
        }

    /** Calls WindowManager's native Recents snapshot entry point (present in Android 17 AOSP). */
    @SuppressLint("PrivateApi")
    private fun invokeSnapshotTaskForRecents(taskId: Int): Bitmap? {
        val wm = resolveWindowManager() ?: run {
            Log.w(TAG, "WindowManager Binder unavailable for native Recents snapshot")
            return null
        }
        val method = wm.javaClass.methods.firstOrNull {
            it.name == "snapshotTaskForRecents" && it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        } ?: run {
            Log.w(TAG, "WindowManager does not expose snapshotTaskForRecents(int) on this build")
            return null
        }
        return method.invoke(wm, taskId) as? Bitmap
    }

    @SuppressLint("PrivateApi")
    private fun resolveWindowManager(): Any? {
        runCatching {
            val global = Class.forName("android.view.WindowManagerGlobal")
            val getService = global.getDeclaredMethod("getWindowManagerService").apply {
                isAccessible = true
            }
            getService.invoke(null)?.let { return it }
        }
        return runCatching {
            val serviceManager = Class.forName("android.os.ServiceManager")
            val binder = serviceManager.getMethod("getService", String::class.java)
                .invoke(null, "window") as? IBinder ?: return@runCatching null
            val stub = Class.forName("android.view.IWindowManager\$Stub")
            stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.getOrNull()
    }

    /** Copies the native TaskSnapshot bitmap to software memory and encodes it for Shizuku IPC. */
    private fun encodeBitmapToJpeg(bitmap: Bitmap, highRes: Boolean): ByteArray? {
        var software: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
            val source = bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            software = source
            val maxDim = if (highRes) SNAPSHOT_MAX_DIM_HIGH else SNAPSHOT_MAX_DIM_LOW
            val scale = (maxDim.toFloat() / max(source.width, source.height).toFloat())
                .coerceAtMost(1f)
            val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
            val outputBitmap = if (targetW == source.width && targetH == source.height) {
                source
            } else {
                Bitmap.createScaledBitmap(source, targetW, targetH, true)
            }
            scaled = outputBitmap
            val out = ByteArrayOutputStream(64 * 1024)
            val quality = if (highRes) 88 else 78
            if (!outputBitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) return null
            if (out.size() > MAX_BINDER_JPEG_BYTES) {
                out.reset()
                outputBitmap.compress(Bitmap.CompressFormat.JPEG, 70, out)
            }
            return out.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_BINDER_JPEG_BYTES }
        } catch (throwable: Throwable) {
            Log.d(TAG, "encodeBitmapToJpeg failed: ${throwable.javaClass.simpleName}: ${throwable.message}")
            return null
        } finally {
            if (scaled != null && scaled !== software && !scaled.isRecycled) scaled.recycle()
            if (software != null && !software.isRecycled) software.recycle()
            runCatching { if (!bitmap.isRecycled) bitmap.recycle() }
        }
    }

    private fun snapshotFailureBundle(reason: String = FAILURE_READ_FRAME_BUFFER): Bundle = Bundle().apply {
        putString(KEY_FAILURE_REASON, reason)
    }

    private fun encodeBufferToJpeg(
        buffer: HardwareBuffer,
        colorSpace: ColorSpace?,
        highRes: Boolean,
    ): ByteArray? {
        try {
            if (buffer.isClosed || buffer.width <= 0 || buffer.height <= 0) return null
            if ((buffer.usage and HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE) == 0L) return null
            val safeCs = if (colorSpace != null && colorSpace.model == ColorSpace.Model.RGB) {
                colorSpace
            } else {
                null
            }
            val wrapped = Bitmap.wrapHardwareBuffer(buffer, safeCs) ?: return null
            return try {
                val software = wrapped.copy(Bitmap.Config.ARGB_8888, false) ?: return null
                try {
                    val maxDim = if (highRes) SNAPSHOT_MAX_DIM_HIGH else SNAPSHOT_MAX_DIM_LOW
                    val scale = (maxDim.toFloat() / max(software.width, software.height).toFloat())
                        .coerceAtMost(1f)
                    val targetW = (software.width * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (software.height * scale).roundToInt().coerceAtLeast(1)
                    val scaled = if (targetW == software.width && targetH == software.height) {
                        software
                    } else {
                        Bitmap.createScaledBitmap(software, targetW, targetH, true)
                    }
                    try {
                        val out = ByteArrayOutputStream(64 * 1024)
                        val initialQuality = if (highRes) 88 else 78
                        if (!scaled.compress(Bitmap.CompressFormat.JPEG, initialQuality, out)) {
                            return null
                        }
                        if (out.size() > MAX_BINDER_JPEG_BYTES) {
                            out.reset()
                            scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)
                        }
                        out.toByteArray().takeIf { it.isNotEmpty() && it.size <= MAX_BINDER_JPEG_BYTES }
                    } finally {
                        if (scaled !== software) scaled.recycle()
                    }
                } finally {
                    software.recycle()
                }
            } finally {
                wrapped.recycle()
            }
        } catch (throwable: Throwable) {
            Log.d(TAG, "encodeBufferToJpeg failed: ${throwable.javaClass.simpleName}: ${throwable.message}")
            return null
        } finally {
            runCatching { buffer.close() }
        }
    }

    /** Brings [taskId] to the front via `IActivityTaskManager` or `am task focus`. */
    @SuppressLint("PrivateApi")
    override fun focusTask(taskId: Int): Boolean {
        if (taskId < 0) return false
        val focusedViaAtm = runCatching {
            val atm = resolveActivityTaskManager() ?: return@runCatching false
            val setFocused = atm.javaClass.methods.firstOrNull {
                it.name == "setFocusedTask" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (setFocused != null) {
                setFocused.invoke(atm, taskId)
                return@runCatching true
            }
            false
        }.getOrDefault(false)

        if (focusedViaAtm) {
            // Also call moveTaskToFront when available so the task rises above other full-screen tasks.
            runCatching {
                val focusCmd = runCommand(arrayOf("am", "task", "focus", taskId.toString()))
                return focusCmd.startsWith("exit=0") && !focusCmd.contains("Error", ignoreCase = true)
            }
        }

        val cmd = runCommand(arrayOf("am", "task", "focus", taskId.toString()))
        return cmd.startsWith("exit=0") && !cmd.contains("Error", ignoreCase = true)
    }

    /**
     * Removes [taskId] from Android's recent tasks and, when [forceStopPkg] is true, genuinely
     * stops [packageName] so the app stays closed instead of lingering in the background.
     */
    @SuppressLint("PrivateApi")
    override fun removeAndStopTask(
        taskId: Int,
        packageName: String?,
        forceStopPkg: Boolean,
    ): Boolean {
        var removed = false
        if (taskId >= 0) {
            removed = removeTaskById(taskId)
        }
        var stopped = false
        if (forceStopPkg && !packageName.isNullOrBlank() && SAFE_PACKAGE.matches(packageName)) {
            stopped = forceStopPackageInternal(packageName)
        }
        Log.i(TAG, "REMOVE_AND_STOP id=$taskId pkg=$packageName removed=$removed stopped=$stopped")
        return removed || stopped
    }

    /**
     * Performs a normal close on visible recent tasks whose packages appear in [packagesToStop]
     * using `IActivityTaskManager.removeTask(taskId)` (without `am force-stop`).
     * Strictly refuses to remove anything when [packagesToStop] is empty so locked apps
     * (and NavGesture/Shizuku) can never be wiped accidentally.
     */
    @SuppressLint("PrivateApi")
    override fun clearAllRecentTasks(packagesToStop: Array<out String>?): Boolean {
        if (packagesToStop.isNullOrEmpty()) return false
        val targetPkgs = packagesToStop.toSet()
        var anyAction = false
        val atm = runCatching { resolveActivityTaskManager() }.getOrNull()
        val userId = resolveCurrentUserId()

        if (atm != null) {
            val rawTasks = runCatching {
                invokeGetRecentTasks(atm, MAX_RECENT_TASKS, RECENT_IGNORE_UNAVAILABLE, userId)
            }.getOrNull().orEmpty()

            for (info in rawTasks) {
                if (info == null) continue
                val taskId = readIntField(info, "taskId", -1)
                    .let { if (it >= 0) it else readIntField(info, "id", -1) }
                if (taskId < 0) continue

                val activityType = readActivityType(info)
                if (activityType == ACTIVITY_TYPE_HOME ||
                    activityType == ACTIVITY_TYPE_RECENTS ||
                    activityType == ACTIVITY_TYPE_ASSISTANT ||
                    activityType == ACTIVITY_TYPE_DREAM
                ) {
                    continue
                }

                val baseIntent = readField(info, "baseIntent") as? Intent
                val pkg = (readComponentName(info, "realActivity")
                    ?: readComponentName(info, "baseActivity")
                    ?: baseIntent?.component)?.packageName
                    ?: baseIntent?.`package`
                    ?: continue

                if (pkg in targetPkgs) {
                    if (removeTaskById(taskId)) anyAction = true
                }
            }
        }

        Log.i(TAG, "CLEAR_ALL_RECENTS_NORMAL count=${targetPkgs.size} ok=$anyAction")
        return anyAction
    }

    /**
     * Reports the actual live top-resumed task and package so the client never captures a home
     * screen or wrong app screenshot and saves it under a stale foreground package name.
     */
    @SuppressLint("PrivateApi")
    override fun getTopResumedJson(): String {
        runCatching {
            val atm = resolveActivityTaskManager() ?: return@runCatching
            val method = atm.javaClass.methods.firstOrNull {
                it.name == "getFocusedRootTaskInfo" && it.parameterTypes.isEmpty()
            } ?: atm.javaClass.methods.firstOrNull {
                it.name == "getFocusedStackInfo" && it.parameterTypes.isEmpty()
            } ?: return@runCatching
            val info = method.invoke(atm) ?: return@runCatching
            val taskId = readIntField(info, "taskId", -1)
            val topActivity = readComponentName(info, "topActivity")
                ?: readComponentName(info, "realActivity")
                ?: readComponentName(info, "baseActivity")
            val pkg = topActivity?.packageName.orEmpty()
            val activityType = readActivityType(info)
            if (pkg.isNotBlank()) {
                return JSONObject().apply {
                    put("taskId", taskId)
                    put("packageName", pkg)
                    put("activityType", activityType)
                }.toString()
            }
        }
        return streamTopResumedFromDumpsys()
    }

    private fun streamTopResumedFromDumpsys(): String = runCatching {
        val process = ProcessBuilder("dumpsys", "activity", "activities")
            .redirectErrorStream(true)
            .start()
        try {
            val resumedRegex = Regex("""(?:topResumedActivity|mResumedActivity|ResumedActivity)[:=].*?\s([A-Za-z0-9._]+)/[A-Za-z0-9._$]+""")
            val taskIdRegex = Regex("""\bt(\d+)\b""")
            process.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val match = resumedRegex.find(line) ?: continue
                    val pkg = match.groupValues[1]
                    val taskId = taskIdRegex.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                    return JSONObject().apply {
                        put("taskId", taskId)
                        put("packageName", pkg)
                        put("activityType", 0)
                    }.toString()
                }
            }
            ""
        } finally {
            process.destroy()
        }
    }.getOrDefault("")

    private fun removeTaskById(taskId: Int): Boolean {
        val removedViaAtm = runCatching {
            val atm = resolveActivityTaskManager() ?: return@runCatching false
            val method = atm.javaClass.methods.firstOrNull {
                it.name == "removeTask" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: return@runCatching false
            val res = method.invoke(atm, taskId)
            res is Boolean && res
        }.getOrDefault(false)

        if (removedViaAtm) return true

        val stackCmd = runCommand(arrayOf("am", "stack", "remove", taskId.toString()))
        if (stackCmd.startsWith("exit=0") && !stackCmd.contains("Error", ignoreCase = true)) {
            return true
        }

        val taskCmd = runCommand(arrayOf("am", "task", "remove", taskId.toString()))
        return taskCmd.startsWith("exit=0") && !taskCmd.contains("Error", ignoreCase = true)
    }

    @SuppressLint("PrivateApi")
    private fun forceStopPackageInternal(packageName: String): Boolean {
        val userId = resolveCurrentUserId()
        val stoppedViaAm = runCatching {
            val am = resolveActivityManager() ?: return@runCatching false
            val method = am.javaClass.methods.firstOrNull {
                it.name == "forceStopPackage" && it.parameterTypes.size == 2 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType
            } ?: return@runCatching false
            method.invoke(am, packageName, userId)
            true
        }.getOrDefault(false)

        if (stoppedViaAm) return true

        val cmd = runCommand(arrayOf("am", "force-stop", packageName))
        return cmd.startsWith("exit=0") && !cmd.contains("Error", ignoreCase = true)
    }

    @SuppressLint("PrivateApi")
    private fun resolveActivityTaskManager(): Any? {
        runCatching {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val getService = atmClass.getDeclaredMethod("getService").apply { isAccessible = true }
            getService.invoke(null)?.let { return it }
        }
        return runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "activity_task") as? IBinder
                ?: return@runCatching null
            val stub = Class.forName("android.app.IActivityTaskManager\$Stub")
            stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.getOrNull()
    }

    @SuppressLint("PrivateApi")
    private fun resolveActivityManager(): Any? {
        runCatching {
            val amClass = Class.forName("android.app.ActivityManager")
            val getService = amClass.getDeclaredMethod("getService").apply { isAccessible = true }
            getService.invoke(null)?.let { return it }
        }
        return runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "activity") as? IBinder
                ?: return@runCatching null
            val stub = Class.forName("android.app.IActivityManager\$Stub")
            stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        }.getOrNull()
    }

    @SuppressLint("PrivateApi")
    private fun resolveCurrentUserId(): Int = runCatching {
        val amClass = Class.forName("android.app.ActivityManager")
        amClass.getMethod("getCurrentUser").invoke(null) as? Int ?: 0
    }.getOrDefault(0)

    private fun invokeGetRecentTasks(atm: Any, maxNum: Int, flags: Int, userId: Int): List<*>? {
        val method = atm.javaClass.methods.firstOrNull {
            it.name == "getRecentTasks" && it.parameterTypes.size == 3
        } ?: return null
        val slice = method.invoke(atm, maxNum, flags, userId) ?: return null
        if (slice is List<*>) return slice
        return runCatching {
            slice.javaClass.getMethod("getList").invoke(slice) as? List<*>
        }.getOrNull()
    }

    private fun invokeGetTaskSnapshot(atm: Any, taskId: Int, isLowRes: Boolean): Any? {
        val methods = atm.javaClass.methods.filter { it.name == "getTaskSnapshot" }
        // Android 17 exposes (int, boolean); some Android 14-16 builds expose the 3-arg variant.
        val threeArg = methods.firstOrNull {
            it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                it.parameterTypes[2] == Boolean::class.javaPrimitiveType
        }
        if (threeArg != null) {
            invokeSnapshotMethod(atm, threeArg, taskId, isLowRes, false)?.let { return it }
            invokeSnapshotMethod(atm, threeArg, taskId, !isLowRes, false)?.let { return it }
            if (!isLowRes) {
                invokeSnapshotMethod(atm, threeArg, taskId, false, true)?.let { return it }
            }
        }

        val twoArg = methods.firstOrNull {
            it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType
        }
        if (twoArg != null) {
            invokeSnapshotMethod(atm, twoArg, taskId, isLowRes)?.let { return it }
            invokeSnapshotMethod(atm, twoArg, taskId, !isLowRes)?.let { return it }
        }
        return null
    }

    /** Android 17's explicit fresh-snapshot API; all calls remain subject to system permissions. */
    private fun invokeTakeTaskSnapshot(atm: Any, taskId: Int): Any? {
        val methods = atm.javaClass.methods.filter { it.name == "takeTaskSnapshot" }
        val twoArg = methods.firstOrNull {
            it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                it.parameterTypes[1] == Boolean::class.javaPrimitiveType
        }
        if (twoArg != null) {
            // updateCache=false requests a fresh real-content snapshot without persisting it.
            // Do not retry with updateCache=true: that path may be replaced by an app-theme
            // snapshot on builds where Recents policy disallows capturing real app content.
            invokeSnapshotMethod(atm, twoArg, taskId, false)?.let { return it }
        }
        val oneArg = methods.firstOrNull {
            it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
        }
        if (oneArg != null) invokeSnapshotMethod(atm, oneArg, taskId)?.let { return it }
        return null
    }

    /** Do not swallow SecurityException: callers need to distinguish permission denial from no snapshot. */
    private fun invokeSnapshotMethod(target: Any, method: java.lang.reflect.Method, vararg args: Any): Any? {
        return try {
            method.invoke(target, *args)
        } catch (throwable: Throwable) {
            val root = unwrapSnapshotFailure(throwable)
            if (root is SecurityException) throw root
            Log.d(TAG, "${method.name} invocation failed: ${root.javaClass.simpleName}: ${root.message}")
            null
        }
    }

    private fun readHardwareBuffer(snapshot: Any): HardwareBuffer? {
        val hb = invokeNoArg(snapshot, "getHardwareBuffer")
        if (hb is HardwareBuffer && !hb.isClosed) return hb
        return null
    }

    private fun invokeNoArg(target: Any, name: String): Any? = runCatching {
        target.javaClass.getMethod(name).invoke(target)
    }.getOrNull()

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            runCatching {
                val field = cls.getDeclaredField(name).apply { isAccessible = true }
                return field.get(target)
            }
            cls = cls.superclass
        }
        return null
    }

    private fun readIntField(target: Any, name: String, default: Int): Int =
        (readField(target, name) as? Number)?.toInt() ?: default

    private fun readLongField(target: Any, name: String, default: Long): Long =
        (readField(target, name) as? Number)?.toLong() ?: default

    private fun readBooleanField(target: Any, name: String, default: Boolean): Boolean =
        readField(target, name) as? Boolean ?: default

    private fun readComponentName(target: Any, name: String): android.content.ComponentName? =
        readField(target, name) as? android.content.ComponentName

    private fun readActivityType(taskInfo: Any): Int = runCatching {
        val config = readField(taskInfo, "configuration") ?: return@runCatching 0
        val winConfig = readField(config, "windowConfiguration") ?: return@runCatching 0
        val method = winConfig.javaClass.getMethod("getActivityType")
        (method.invoke(winConfig) as? Int) ?: 0
    }.getOrDefault(0)

    @SuppressLint("PrivateApi")
    private fun resolveSystemContext(): Context {
        injectedContext?.let { return it }
        if (Looper.getMainLooper() == null) {
            runCatching { Looper.prepareMainLooper() }
        }
        val atClass = Class.forName("android.app.ActivityThread")
        val currentMethod = atClass.getDeclaredMethod("currentActivityThread").apply {
            isAccessible = true
        }
        val thread = currentMethod.invoke(null) ?: run {
            val systemMain = atClass.getDeclaredMethod("systemMain").apply {
                isAccessible = true
            }
            systemMain.invoke(null)
        } ?: error("ActivityThread unavailable")

        val getSystemContext = atClass.getDeclaredMethod("getSystemContext").apply {
            isAccessible = true
        }
        return getSystemContext.invoke(thread) as? Context
            ?: error("getSystemContext returned null")
    }

    private fun resizeTask(taskId: Int, left: Int, top: Int, right: Int, bottom: Int): String {
        val resizeResult = runCommand(
            arrayOf(
                "am",
                "task",
                "resize",
                taskId.toString(),
                left.toString(),
                top.toString(),
                right.toString(),
                bottom.toString(),
            ),
        )
        if (!resizeResult.startsWith("exit=0") || resizeResult.contains("Error", ignoreCase = true)) {
            return "error: resize failed ($resizeResult)"
        }
        return "ok task=$taskId bounds=$left,$top,$right,$bottom"
    }

    private fun waitForTaskId(packageName: String): Int? {
        for (delayMs in POLL_DELAYS_MS) {
            runCatching { Thread.sleep(delayMs) }
            val taskId = streamFindTaskId(packageName, requireFreeform = false)
            if (taskId != null) return taskId
        }
        return null
    }

    /**
     * Reads `dumpsys activity activities` line-by-line and terminates it immediately on the first
     * matching task ID so the full dump never gets buffered or sent over Binder.
     */
    private fun streamFindTaskId(packageName: String, requireFreeform: Boolean): Int? = runCatching {
        val process = ProcessBuilder("dumpsys", "activity", "activities")
            .redirectErrorStream(true)
            .start()
        try {
            process.inputStream.bufferedReader().useLines { lines ->
                if (requireFreeform) {
                    FloatingWindowBounds.findFreeformTaskId(lines, packageName)
                } else {
                    FloatingWindowBounds.findTaskId(lines, packageName)
                }
            }
        } finally {
            process.destroy()
        }
    }.getOrNull()

    private fun runCommand(args: Array<out String>): String = runCatching {
        val process = ProcessBuilder(*args)
            .redirectErrorStream(true)
            .start()
        val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            return "exit=124\ncommand timed out"
        }
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        "exit=${process.exitValue()}\n$output"
    }.getOrElse { error ->
        "exit=1\n${error.javaClass.simpleName}: ${error.message}"
    }

    companion object {
        const val KEY_JPEG_BYTES = "jpegBytes"
        const val KEY_FAILURE_REASON = "failureReason"
        const val FAILURE_READ_FRAME_BUFFER = "READ_FRAME_BUFFER denied"
        const val FAILURE_ACTIVITY_TASK_MANAGER_UNAVAILABLE = "ActivityTaskManager unavailable"
        const val FAILURE_TASK_SNAPSHOT_UNAVAILABLE = "No native task snapshot returned"
        const val FAILURE_HARDWARE_BUFFER_UNAVAILABLE = "Native snapshot has no hardware buffer"
        const val FAILURE_SNAPSHOT_ENCODING_FAILED = "Native snapshot encoding failed"
        private const val MAX_FAILURE_DETAIL_CHARS = 700
        const val KEY_BUFFER = "buffer"
        const val KEY_COLOR_SPACE_ID = "colorSpaceId"
        const val KEY_ORIENTATION = "orientation"
        const val KEY_ROTATION = "rotation"
        const val KEY_CONTENT_INSETS = "contentInsets"

        private const val TAG = "NavGesture"
        private const val SNAPSHOT_MAX_DIM_HIGH = 1080
        private const val SNAPSHOT_MAX_DIM_LOW = 720
        private const val MAX_BINDER_JPEG_BYTES = 512 * 1024
        private const val COMMAND_TIMEOUT_SECONDS = 5L
        private const val WINDOWING_MODE_FREEFORM = "5"
        private const val MIUI_MULTI_WINDOW_UTILS = "android.util.MiuiMultiWindowUtils"
        private const val NATIVE_SMALL_FREEFORM_METHOD = "startSmallFreeformForControlCenter"
        private const val FOREGROUND_SETTLE_MS = 320L
        private const val MAX_RECENT_TASKS = 64
        private const val RECENT_IGNORE_UNAVAILABLE = 0x0002
        private const val ACTIVITY_TYPE_HOME = 2
        private const val ACTIVITY_TYPE_RECENTS = 3
        private const val ACTIVITY_TYPE_ASSISTANT = 4
        private const val ACTIVITY_TYPE_DREAM = 5
        // Gentle backoff totaling 2.0s max: resizes quickly when warm without hammering system_server.
        private val POLL_DELAYS_MS = longArrayOf(350L, 450L, 550L, 650L)
        private val SAFE_COMPONENT = Regex("^[A-Za-z0-9._/$]+$")
        private val SAFE_PACKAGE = Regex("^[A-Za-z0-9._]+$")
    }
}
