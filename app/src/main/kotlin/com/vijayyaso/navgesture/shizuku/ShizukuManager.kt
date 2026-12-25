package com.vijayyaso.navgesture.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import com.vijayyaso.navgesture.BuildConfig
import com.vijayyaso.navgesture.recents.HyperOsLockedAppsCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

enum class ShizukuStatus {
    NOT_RUNNING,
    NEEDS_PERMISSION,
    READY,
}

/**
 * Manages Shizuku binding and fast single-call floating-window launches.
 *
 * Delegates launch + resize to [ShizukuShellService] over one Binder call, preserves the aspect
 * ratio of landscape-only apps (e.g. Clash of Clans), and resynchronizes the active floating
 * window when the display rotates between portrait and landscape.
 */
object ShizukuManager {

    private const val TAG = "NavGesture"
    private const val REQUEST_CODE_PERMISSION = 4102
    private const val BIND_TIMEOUT_SECONDS = 3L
    private const val SERVICE_VERSION = 9

    private val statusState = MutableStateFlow(ShizukuStatus.NOT_RUNNING)
    val status: StateFlow<ShizukuStatus> = statusState.asStateFlow()

    @Volatile
    private var lastFailure: String? = null

    @Volatile
    private var lastTaskSnapshotFailure: String? = null

    @Volatile
    private var lastFloatingPackage: String? = null

    @Volatile
    private var lastFloatingLandscapeOnly: Boolean = false

    private var listenersRegistered = false
    private val serviceLock = Any()

    @Volatile
    private var shellService: IShellUserService? = null

    @Volatile
    private var bindLatch: CountDownLatch? = null

    private var boundArgs: Shizuku.UserServiceArgs? = null

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener { refreshStatus() }
    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        synchronized(serviceLock) {
            shellService = null
            boundArgs = null
            bindLatch?.countDown()
            bindLatch = null
        }
        statusState.value = ShizukuStatus.NOT_RUNNING
    }
    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
        if (requestCode == REQUEST_CODE_PERMISSION) refreshStatus()
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            synchronized(serviceLock) {
                shellService = if (binder != null && binder.pingBinder()) {
                    IShellUserService.Stub.asInterface(binder)
                } else {
                    null
                }
                bindLatch?.countDown()
                bindLatch = null
            }
            Log.i(TAG, "SHIZUKU_SERVICE_CONNECTED")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            synchronized(serviceLock) {
                shellService = null
                bindLatch?.countDown()
                bindLatch = null
            }
            Log.i(TAG, "SHIZUKU_SERVICE_DISCONNECTED")
        }
    }

    fun ensureInitialized() {
        if (!listenersRegistered) {
            listenersRegistered = true
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
                Shizuku.addBinderDeadListener(binderDeadListener)
                Shizuku.addRequestPermissionResultListener(permissionResultListener)
            }.onFailure {
                Log.w(TAG, "Could not register Shizuku listeners", it)
            }
        }
        refreshStatus()
    }

    fun refreshStatus(): ShizukuStatus {
        val current = runCatching {
            when {
                !Shizuku.pingBinder() -> ShizukuStatus.NOT_RUNNING
                Shizuku.isPreV11() -> ShizukuStatus.NOT_RUNNING
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuStatus.READY
                else -> ShizukuStatus.NEEDS_PERMISSION
            }
        }.getOrDefault(ShizukuStatus.NOT_RUNNING)
        statusState.value = current
        return current
    }

    fun requestPermission() {
        runCatching {
            if (Shizuku.pingBinder() && !Shizuku.isPreV11() &&
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
            ) {
                Shizuku.requestPermission(REQUEST_CODE_PERMISSION)
            }
        }.onFailure {
            Log.w(TAG, "Could not request Shizuku permission", it)
        }
    }

    fun isInstalled(context: Context): Boolean = runCatching {
        context.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0)
        true
    }.getOrDefault(false)

    fun lastFailureMessage(): String? = lastFailure

    /** Parsed output from [ShizukuShellService.exec]. */
    data class ShellResult(val exitCode: Int, val output: String) {
        val isSuccess: Boolean get() = exitCode == 0
    }

    /**
     * Runs a shell command through the existing bound Shizuku [ShizukuShellService].
     * Must be called off the main thread. Reuses the existing connection and retries once if the
     * binder died.
     */
    fun execCommand(context: Context, args: Array<String>): ShellResult? {
        if (args.isEmpty()) return null
        if (refreshStatus() != ShizukuStatus.READY) return null
        val service = getOrBindService(context) ?: return null
        val raw = runCatching {
            service.exec(args)
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.exec(args)
        }.getOrElse { error ->
            Log.w(TAG, "Shizuku execCommand failed", error)
            return null
        } ?: return null

        val newline = raw.indexOf('\n')
        val header = if (newline >= 0) raw.substring(0, newline) else raw
        val body = if (newline >= 0) raw.substring(newline + 1) else ""
        val exitCode = header.removePrefix("exit=").toIntOrNull() ?: 1
        return ShellResult(exitCode = exitCode, output = body)
    }

    /** Raw `TaskSnapshot` payload returned by [getTaskSnapshotBytes]. */
    data class TaskSnapshotBytes(
        val jpegBytes: ByteArray,
        val orientation: Int,
        val rotation: Int,
    )

    /**
     * Returns raw JSON from `IActivityTaskManager.getRecentTasks` via Shizuku, or `null` when
     * Shizuku is offline / the privileged call failed (empty `"[]"` means zero active tasks).
     */
    fun getActiveRecentTasksJson(context: Context): String? {
        if (refreshStatus() != ShizukuStatus.READY) return null
        val service = getOrBindService(context) ?: return null
        val raw = runCatching {
            service.getActiveRecentTasksJson()
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.getActiveRecentTasksJson()
        }.getOrElse { error ->
            Log.w(TAG, "Shizuku getActiveRecentTasksJson failed", error)
            return null
        } ?: return null
        return raw.takeIf { it.isNotEmpty() }
    }

    /**
     * Fetches a native high-resolution `TaskSnapshot` encoded safely as JPEG bytes inside the
     * shell process (strictly keyed by [taskId]). Returns `null` on any failure.
     */
    fun getTaskSnapshotBytes(
        context: Context,
        taskId: Int,
        highRes: Boolean = true,
    ): TaskSnapshotBytes? {
        if (taskId < 0 || refreshStatus() != ShizukuStatus.READY) return null
        lastTaskSnapshotFailure = null
        val service = getOrBindService(context) ?: return null
        return runCatching {
            val bundle: Bundle = runCatching {
                service.getTaskSnapshotBundle(taskId, highRes)
            }.recoverCatching {
                synchronized(serviceLock) { shellService = null }
                val rebound = getOrBindService(context) ?: error("rebind failed")
                rebound.getTaskSnapshotBundle(taskId, highRes)
            }.getOrNull() ?: return@runCatching null

            bundle.classLoader = ShizukuManager::class.java.classLoader
            val bytes = bundle.getByteArray(ShizukuShellService.KEY_JPEG_BYTES)
                ?.takeIf { it.isNotEmpty() }
            if (bytes == null) {
                lastTaskSnapshotFailure = bundle.getString(ShizukuShellService.KEY_FAILURE_REASON)
                return@runCatching null
            }
            TaskSnapshotBytes(
                jpegBytes = bytes,
                orientation = bundle.getInt(ShizukuShellService.KEY_ORIENTATION, 0),
                rotation = bundle.getInt(ShizukuShellService.KEY_ROTATION, 0),
            )
        }.onFailure { error ->
            Log.d(TAG, "Shizuku getTaskSnapshotBytes($taskId) failed", error)
        }.getOrNull()
    }

    /** Returns the last native-snapshot failure reason, if the system supplied one. */
    fun getLastTaskSnapshotFailure(): String? = lastTaskSnapshotFailure

    /** Brings [taskId] to the foreground using `IActivityTaskManager` / `am task focus`. */
    fun focusTask(context: Context, taskId: Int): Boolean {
        if (taskId < 0 || refreshStatus() != ShizukuStatus.READY) return false
        val service = getOrBindService(context) ?: return false
        return runCatching {
            service.focusTask(taskId)
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.focusTask(taskId)
        }.getOrElse { error ->
            Log.w(TAG, "Shizuku focusTask($taskId) failed", error)
            false
        }
    }

    /** Removes [taskId] from recents and optionally force-stops [packageName]. */
    fun removeAndStopTask(
        context: Context,
        taskId: Int,
        packageName: String,
        forceStopPkg: Boolean,
    ): Boolean {
        if (refreshStatus() != ShizukuStatus.READY) return false
        val service = getOrBindService(context) ?: return false
        return runCatching {
            service.removeAndStopTask(taskId, packageName, forceStopPkg)
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.removeAndStopTask(taskId, packageName, forceStopPkg)
        }.getOrElse { error ->
            Log.w(TAG, "Shizuku removeAndStopTask($taskId, $packageName) failed", error)
            false
        }
    }

    /** Removes all visible recent tasks and force-stops all packages in [packagesToStop]. */
    fun clearAllRecentTasks(context: Context, packagesToStop: List<String>): Boolean {
        if (packagesToStop.isEmpty()) return false
        if (refreshStatus() != ShizukuStatus.READY) return false
        val service = getOrBindService(context) ?: return false
        val array = packagesToStop.toTypedArray()
        return runCatching {
            service.clearAllRecentTasks(array)
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.clearAllRecentTasks(array)
        }.getOrElse { error ->
            Log.w(TAG, "Shizuku clearAllRecentTasks failed", error)
            false
        }
    }

    /** Live top-resumed activity reported by Android via Shizuku. */
    data class TopResumedInfo(
        val taskId: Int,
        val packageName: String,
        val activityType: Int,
    ) {
        val isHomeOrSystem: Boolean
            get() = activityType == 2 || activityType == 3 || activityType == 4 || activityType == 5
    }

    /** Queries the actual foreground task & package right now. Returns `null` if unavailable. */
    fun getTopResumed(context: Context): TopResumedInfo? {
        if (refreshStatus() != ShizukuStatus.READY) return null
        val service = getOrBindService(context) ?: return null
        val raw = runCatching {
            service.getTopResumedJson()
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.getTopResumedJson()
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null

        return runCatching {
            val obj = org.json.JSONObject(raw)
            val pkg = obj.optString("packageName")
            if (pkg.isBlank()) return@runCatching null
            TopResumedInfo(
                taskId = obj.optInt("taskId", -1),
                packageName = pkg,
                activityType = obj.optInt("activityType", 0),
            )
        }.getOrNull()
    }

    /**
     * Reads Xiaomi HyperOS's `settings get system locked_apps` JSON via Shizuku and returns locked
     * package names for user `0`. Returns `null` when Shizuku is offline, the setting is missing,
     * or the payload cannot be safely parsed.
     */
    fun readHyperOsLockedApps(context: Context): Set<String>? {
        if (refreshStatus() != ShizukuStatus.READY) return null
        val result = execCommand(context, arrayOf("settings", "get", "system", "locked_apps"))
            ?: return null
        if (!result.isSuccess) return null
        return HyperOsLockedAppsCodec.parseLockedPackages(result.output, userId = 0)
    }

    /**
     * Updates Xiaomi HyperOS's `settings put system locked_apps` JSON via Shizuku for user `0`
     * while preserving all other user entries and unknown fields verbatim.
     */
    fun setHyperOsLockedApp(context: Context, packageName: String, locked: Boolean): Boolean {
        if (refreshStatus() != ShizukuStatus.READY) return false
        val readResult = execCommand(context, arrayOf("settings", "get", "system", "locked_apps"))
            ?: return false
        if (!readResult.isSuccess) return false
        val updatedJson = HyperOsLockedAppsCodec.updateLockedPackage(
            raw = readResult.output,
            packageName = packageName,
            locked = locked,
            userId = 0,
        ) ?: return false

        val putResult = execCommand(
            context,
            arrayOf("settings", "put", "system", "locked_apps", updatedJson),
        ) ?: return false
        val ok = putResult.isSuccess && !putResult.output.contains("Exception", ignoreCase = true)
        Log.i(TAG, "HYPEROS_LOCK_SYNC pkg=$packageName locked=$locked ok=$ok")
        return ok
    }

    /**
     * Calls HyperOS's native Control Center floating-window method
     * (`android.util.MiuiMultiWindowUtils.startSmallFreeformForControlCenter(Context)`) inside
     * the Shizuku shell process to float the currently open app. Must be called off the main thread.
     */
    fun startNativeFloatingCurrentApp(context: Context): Boolean {
        if (refreshStatus() != ShizukuStatus.READY) {
            lastFailure = "floating window: Shizuku is not ready"
            Log.w(TAG, lastFailure.orEmpty())
            return false
        }

        val service = getOrBindService(context) ?: run {
            lastFailure = "floating window: Shizuku service did not connect"
            Log.w(TAG, lastFailure.orEmpty())
            return false
        }

        val result = runCatching {
            service.startNativeSmallFreeform()
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.startNativeSmallFreeform()
        }.getOrElse { error ->
            lastFailure = "floating window: Shizuku native call threw ${error.javaClass.simpleName}"
            Log.w(TAG, lastFailure.orEmpty(), error)
            return false
        }

        Log.i(TAG, "SHIZUKU_NATIVE_FREEFORM result=$result")
        if (result.startsWith("ok")) {
            lastFailure = null
            return true
        }
        lastFailure = "floating window: $result"
        return false
    }

    /**
     * Opens [packageName] using HyperOS's native Control Center floating-window method.
     * When [isForeground] is false, the shell service brings [packageName] to the foreground
     * first (since `startSmallFreeformForControlCenter(Context)` floats the active app).
     * Must be called off the main thread.
     */
    fun startNativeFloatingApp(
        context: Context,
        packageName: String,
        isForeground: Boolean,
    ): Boolean {
        val componentArg = if (isForeground) {
            ""
        } else {
            val component = context.packageManager.getLaunchIntentForPackage(packageName)?.component
            if (component == null) {
                lastFailure = "floating window: $packageName has no launcher entry"
                Log.w(TAG, lastFailure.orEmpty())
                return false
            }
            component.flattenToShortString()
        }

        if (refreshStatus() != ShizukuStatus.READY) {
            lastFailure = "floating window: Shizuku is not ready"
            Log.w(TAG, lastFailure.orEmpty())
            return false
        }

        val service = getOrBindService(context) ?: run {
            lastFailure = "floating window: Shizuku service did not connect"
            Log.w(TAG, lastFailure.orEmpty())
            return false
        }

        val result = runCatching {
            service.floatAppNative(componentArg, packageName, isForeground)
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.floatAppNative(componentArg, packageName, isForeground)
        }.getOrElse { error ->
            lastFailure = "floating window: Shizuku native call threw ${error.javaClass.simpleName}"
            Log.w(TAG, lastFailure.orEmpty(), error)
            return false
        }

        Log.i(TAG, "SHIZUKU_NATIVE_APP_FREEFORM pkg=$packageName fg=$isForeground result=$result")
        if (result.startsWith("ok")) {
            lastFailure = null
            return true
        }
        lastFailure = "floating window: $result"
        return false
    }

    /**
     * Launches [packageName] in a floating window, retaining a 0.625 : 1 ratio for portrait /
     * flexible apps and a 1.6 : 1 (8 : 5) ratio for landscape-only apps.
     * Must be called from a background thread.
     */
    fun launchFloating(context: Context, packageName: String): Boolean {
        val component = context.packageManager.getLaunchIntentForPackage(packageName)?.component
        if (component == null) {
            lastFailure = "floating window: $packageName has no launcher entry"
            Log.w(TAG, lastFailure.orEmpty())
            return false
        }

        if (refreshStatus() != ShizukuStatus.READY) {
            lastFailure = "floating window: Shizuku is not ready"
            Log.w(TAG, lastFailure.orEmpty())
            return false
        }

        val landscapeOnly = isLandscapeOnlyApp(context, component)
        val (width, height) = screenSize(context)
        val bounds = FloatingWindowBounds.compute(width, height, landscapeOnlyApp = landscapeOnly)
        val componentArg = component.flattenToShortString()

        val service = getOrBindService(context) ?: run {
            lastFailure = "floating window: Shizuku service did not connect"
            Log.w(TAG, lastFailure.orEmpty())
            return false
        }

        val result = runCatching {
            service.launchFloating(componentArg, packageName, bounds.left, bounds.top, bounds.right, bounds.bottom)
        }.recoverCatching {
            synchronized(serviceLock) { shellService = null }
            val rebound = getOrBindService(context) ?: error("rebind failed")
            rebound.launchFloating(componentArg, packageName, bounds.left, bounds.top, bounds.right, bounds.bottom)
        }.getOrElse { error ->
            lastFailure = "floating window: Shizuku call threw ${error.javaClass.simpleName}"
            Log.w(TAG, lastFailure.orEmpty(), error)
            return false
        }

        Log.i(TAG, "SHIZUKU_FLOATING pkg=$packageName landscapeOnly=$landscapeOnly screen=${width}x$height result=$result")
        if (result.startsWith("ok")) {
            lastFloatingPackage = packageName
            lastFloatingLandscapeOnly = landscapeOnly
            lastFailure = null
            return true
        }
        lastFailure = "floating window: $result"
        return false
    }

    /**
     * Resynchronizes the last launched floating window when the device rotates between portrait
     * and landscape, keeping the app's proper aspect ratio. Does nothing if that task is no
     * longer running in freeform mode. Must be called from a background thread.
     */
    fun syncFloatingBoundsForRotation(context: Context) {
        val packageName = lastFloatingPackage ?: return
        if (refreshStatus() != ShizukuStatus.READY) return
        val service = shellService ?: return
        if (!runCatching { service.asBinder().pingBinder() }.getOrDefault(false)) return

        val (width, height) = screenSize(context)
        val bounds = FloatingWindowBounds.compute(
            width,
            height,
            landscapeOnlyApp = lastFloatingLandscapeOnly,
        )
        val result = runCatching {
            service.resizeFloating(packageName, bounds.left, bounds.top, bounds.right, bounds.bottom)
        }.getOrNull() ?: return

        Log.i(TAG, "SHIZUKU_FLOATING_SYNC pkg=$packageName screen=${width}x$height result=$result")
        if (result == "not_freeform") {
            lastFloatingPackage = null
        }
    }

    private fun isLandscapeOnlyApp(context: Context, component: ComponentName): Boolean = runCatching {
        val info = context.packageManager.getActivityInfo(component, 0)
        when (info.screenOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> true
            else -> false
        }
    }.getOrDefault(false)

    private fun screenSize(context: Context): Pair<Int, Int> {
        val wm = context.getSystemService(WindowManager::class.java)
        val bounds = wm?.let { runCatching { it.maximumWindowMetrics.bounds }.getOrNull() }
        val rawW = bounds?.width()?.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        val rawH = bounds?.height()?.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels

        // Align width/height strictly with DisplayManager rotation so bounds stay synced even if
        // WindowMetrics lags behind a rotation change.
        val rotation = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val isLandscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        return if (isLandscape) {
            maxOf(rawW, rawH) to minOf(rawW, rawH)
        } else {
            minOf(rawW, rawH) to maxOf(rawW, rawH)
        }
    }

    private fun getOrBindService(context: Context): IShellUserService? {
        val latch: CountDownLatch = synchronized(serviceLock) {
            shellService?.let { existing ->
                if (runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)) {
                    return existing
                }
                shellService = null
            }
            bindLatch ?: CountDownLatch(1).also { newLatch ->
                bindLatch = newLatch
                val args = Shizuku.UserServiceArgs(
                    ComponentName(context.applicationContext, ShizukuShellService::class.java),
                )
                    .daemon(false)
                    .processNameSuffix("shizuku_shell")
                    .debuggable(BuildConfig.DEBUG)
                    .version(SERVICE_VERSION)
                boundArgs = args
                runCatching {
                    Shizuku.bindUserService(args, serviceConnection)
                }.onFailure { error ->
                    Log.w(TAG, "bindUserService failed", error)
                    newLatch.countDown()
                    bindLatch = null
                    return null
                }
            }
        }
        return awaitService(latch)
    }

    private fun awaitService(latch: CountDownLatch): IShellUserService? {
        runCatching { latch.await(BIND_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        return synchronized(serviceLock) { shellService }
    }
}
