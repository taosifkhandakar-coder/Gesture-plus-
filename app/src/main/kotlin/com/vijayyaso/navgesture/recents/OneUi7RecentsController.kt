package com.vijayyaso.navgesture.recents

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.diagnostics.FailureLog
import com.vijayyaso.navgesture.service.ScreenGeometry
import com.vijayyaso.navgesture.shizuku.ShizukuManager
import com.vijayyaso.navgesture.shizuku.ShizukuShellService
import com.vijayyaso.navgesture.shizuku.ShizukuStatus
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates the standalone One UI 7 Tilt Stack Recent Apps experience.
 *
 * Key guarantees:
 * - Launches translucent [RecentsHostActivity] so Android genuinely **pauses** the foreground
 *   app when entering Recents (falls back to [OneUi7RecentsOverlay] if launching fails).
 * - Fetches previews only from Android's native Shizuku `TaskSnapshot` API, keyed by `taskId`.
 * - Never substitutes Accessibility screenshots, MediaProjection frames, or generated previews.
 * - Leaves a card preview empty when Android withholds a snapshot (for example, secure content or
 *   a denied `READ_FRAME_BUFFER` permission).
 * - Guards all coroutine work with a [CoroutineExceptionHandler] logging to [FailureLog] so a
 *   Recents error can never kill the accessibility service or app process.
 */
internal class OneUi7RecentsController(
    private val service: AccessibilityService,
    private val windowManager: WindowManager,
) {
    private val repository = RecentTaskRepository(service)
    private val previewCache = TaskPreviewCache()
    private val lockedStore = LockedTasksStore(service)
    private val overlayFallback = OneUi7RecentsOverlay(service, windowManager)
    private val handler = Handler(Looper.getMainLooper())
    private val coroutineFailures = CoroutineExceptionHandler { _, throwable ->
        FailureLog.record(service, "OneUi7Recents", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + coroutineFailures)

    @Volatile
    private var homePackagesCache: Set<String> = emptySet()

    @Volatile
    private var openedFromTaskId: Int = -1

    @Volatile
    private var closedOriginTask = false

    private var lastLoadedTasks: List<RecentTaskRecord> = emptyList()
    private var loadJob: Job? = null
    private var snapshotJob: Job? = null

    val isVisible: Boolean get() = RecentsHostBridge.isVisible || overlayFallback.isVisible

    init {
        homePackagesCache = repository.homePackages()

        val handleSelect: (RecentTaskRecord) -> Unit = { record ->
            closedOriginTask = false
            scope.launch(Dispatchers.IO) {
                runCatching { repository.restoreTask(record) }
                    .onFailure { FailureLog.record(service, "OneUi7Recents.restore", it) }
            }
        }
        val handleDismissTask: (RecentTaskRecord, List<RecentTaskRecord>) -> Unit = { record, remaining ->
            if (!record.isLocked) {
                if (record.taskId == openedFromTaskId) {
                    closedOriginTask = true
                }
                previewCache.remove(record)
                lastLoadedTasks = remaining
                scope.launch(Dispatchers.IO) {
                    val ok = runCatching { repository.removeTask(record, remaining) }
                        .onFailure { FailureLog.record(service, "OneUi7Recents.removeTask", it) }
                        .getOrDefault(false)
                    if (!ok && isVisible) {
                        val syncedLocked = ShizukuManager.readHyperOsLockedApps(service)
                        if (syncedLocked != null) lockedStore.replaceAll(syncedLocked)
                        val refreshed = runCatching {
                            repository.loadRecentTasks(lockedStore.lockedPackages())
                                .map { item -> item.copy(preview = previewCache.get(item)) }
                        }.getOrNull() ?: return@launch
                        withContext(Dispatchers.Main.immediate) {
                            lastLoadedTasks = refreshed
                            if (RecentsHostBridge.isVisible) RecentsHostBridge.updateTasks(refreshed)
                            if (overlayFallback.isVisible) overlayFallback.updateTasks(refreshed)
                        }
                    }
                }
            }
        }
        val handleCloseAll: (List<RecentTaskRecord>, List<RecentTaskRecord>) -> Unit = { removedUnlocked, keptLocked ->
            if (removedUnlocked.any { it.taskId == openedFromTaskId }) {
                closedOriginTask = true
            }
            removedUnlocked.forEach { previewCache.remove(it) }
            lastLoadedTasks = keptLocked
            val lockedNow = lockedStore.lockedPackages()
            scope.launch(Dispatchers.IO) {
                runCatching { repository.removeAllTasks(removedUnlocked, lockedNow) }
                    .onFailure { FailureLog.record(service, "OneUi7Recents.closeAll", it) }
            }
            if (keptLocked.isEmpty()) {
                closedOriginTask = false
                runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
            }
        }
        val handleToggleLock: (RecentTaskRecord) -> Unit = { record ->
            val nowLocked = lockedStore.toggle(record.packageName)
            lastLoadedTasks = lastLoadedTasks.map { item ->
                if (item.packageName == record.packageName) item.copy(isLocked = nowLocked) else item
            }
            if (RecentsHostBridge.isVisible) {
                RecentsHostBridge.updateTaskLock(record.packageName, nowLocked)
            }
            if (overlayFallback.isVisible) {
                overlayFallback.updateTaskLock(record.packageName, nowLocked)
            }
            scope.launch(Dispatchers.IO) {
                val synced = runCatching {
                    ShizukuManager.setHyperOsLockedApp(service, record.packageName, nowLocked)
                }.onFailure {
                    FailureLog.record(service, "OneUi7Recents.lockSync", it)
                }.getOrDefault(false)
                Log.i(
                    TAG,
                    "ONEUI7_RECENTS_LOCK pkg=${record.packageName} locked=$nowLocked hyperOsSynced=$synced",
                )
            }
        }
        val handleMenuAction: (RecentTaskRecord, RecentsActionMenuView.Action) -> Unit = { record, action ->
            closedOriginTask = false
            when (action) {
                RecentsActionMenuView.Action.APP_INFO -> {
                    runCatching {
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${record.packageName}"),
                        ).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        service.startActivity(intent)
                    }.onFailure {
                        FailureLog.record(service, "OneUi7Recents.appInfo", it)
                    }
                }
                RecentsActionMenuView.Action.FLOATING_WINDOW -> {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching {
                                val isForeground =
                                    ShizukuManager.getTopResumed(service)?.packageName == record.packageName
                                ShizukuManager.startNativeFloatingApp(
                                    context = service,
                                    packageName = record.packageName,
                                    isForeground = isForeground,
                                )
                            }.onFailure {
                                FailureLog.record(service, "OneUi7Recents.floating", it)
                            }.getOrDefault(false)
                        }
                        Log.i(TAG, "ONEUI7_RECENTS_FLOATING_NATIVE pkg=${record.packageName} ok=$ok")
                        if (!ok) {
                            Toast.makeText(service, R.string.toast_floating_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                RecentsActionMenuView.Action.SPLIT_SCREEN -> {
                    scope.launch(Dispatchers.IO) {
                        runCatching { repository.restoreTask(record) }
                            .onFailure { FailureLog.record(service, "OneUi7Recents.splitRestore", it) }
                        delay(SPLIT_SCREEN_RESTORE_DELAY_MS)
                        withContext(Dispatchers.Main.immediate) {
                            runCatching {
                                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                            }.onFailure {
                                FailureLog.record(service, "OneUi7Recents.splitToggle", it)
                            }
                        }
                    }
                }
                RecentsActionMenuView.Action.TOGGLE_LOCK -> handleToggleLock(record)
            }
        }
        val handleDismissed: () -> Unit = {
            closedOriginTask = false
            runCatching { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }
            Log.i(TAG, "ONEUI7_RECENTS_DISMISSED")
        }
        val handleLaunchFailed: () -> Unit = {
            handler.post {
                val tasks = lastLoadedTasks
                if (!overlayFallback.isVisible && tasks.isNotEmpty()) {
                    runCatching {
                        overlayFallback.show(tasks, ScreenGeometry.current(service, windowManager))
                    }.onFailure { FailureLog.record(service, "OneUi7Recents.fallback", it) }
                }
            }
        }

        RecentsHostBridge.onTaskSelected = handleSelect
        RecentsHostBridge.onTaskDismissed = handleDismissTask
        RecentsHostBridge.onCloseAll = handleCloseAll
        RecentsHostBridge.onToggleLock = handleToggleLock
        RecentsHostBridge.onMenuAction = handleMenuAction
        RecentsHostBridge.onDismissed = handleDismissed
        RecentsHostBridge.onLaunchFailed = handleLaunchFailed

        overlayFallback.onTaskSelected = handleSelect
        overlayFallback.onTaskDismissed = handleDismissTask
        overlayFallback.onCloseAll = handleCloseAll
        overlayFallback.onToggleLock = handleToggleLock
        overlayFallback.onMenuAction = handleMenuAction
        overlayFallback.onDismissed = handleDismissed
    }

    /**
     * Keeps the accessibility-overlay fallback from lingering after the user returns Home.
     * Preview capture is intentionally not tied to foreground events: previews come only from
     * Android's task-snapshot service when the Recent Apps surface is opened.
     */
    fun onForegroundWindowChanged(packageName: String) {
        if (!overlayFallback.isVisible) return
        val homes = homePackagesCache.ifEmpty {
            repository.homePackages().also { homePackagesCache = it }
        }
        if (packageName in homes) {
            overlayFallback.hideImmediate()
            closedOriginTask = false
        }
    }

    fun open() {
        if (isVisible) {
            hideCurrent()
            return
        }
        if (ShizukuManager.refreshStatus() != ShizukuStatus.READY) {
            Toast.makeText(service, R.string.recents_shizuku_required, Toast.LENGTH_SHORT).show()
            return
        }

        loadJob?.cancel()
        snapshotJob?.cancel()
        closedOriginTask = false

        loadJob = scope.launch {
            val foregroundTask = withContext(Dispatchers.IO) {
                ShizukuManager.getTopResumed(service)
            }
            val tasks = withContext(Dispatchers.IO) {
                runCatching {
                    val syncedLocked = ShizukuManager.readHyperOsLockedApps(service)
                    if (syncedLocked != null) {
                        lockedStore.replaceAll(syncedLocked)
                    }
                    repository.loadRecentTasks(lockedStore.lockedPackages()).map { record ->
                        record.copy(preview = previewCache.get(record))
                    }
                }.onFailure {
                    FailureLog.record(service, "OneUi7Recents.loadTasks", it)
                }.getOrDefault(emptyList())
            }

            openedFromTaskId = foregroundTask?.taskId?.takeIf { it >= 0 } ?: -1

            // Capture the app that was actually foregrounded BEFORE launching RecentsHostActivity.
            // Android 17's takeTaskSnapshot(taskId, updateCache=false) only captures visible tasks;
            // after showHost(), the previous app is no longer visible and a fresh snapshot may
            // legitimately return null. This early capture closes that lifecycle race.
            val foregroundTaskId = foregroundTask
                ?.takeIf { !it.isHomeOrSystem && it.taskId >= 0 }
                ?.taskId
            if (foregroundTaskId != null) {
                val foregroundRecord = tasks.firstOrNull { it.taskId == foregroundTaskId }
                if (foregroundRecord != null) {
                    val foregroundPreview = withContext(Dispatchers.IO) {
                        runCatching {
                            val nativeSnapshot = ShizukuManager.getTaskSnapshotBytes(
                                service,
                                foregroundTaskId,
                                highRes = true,
                            ) ?: return@runCatching null
                            previewCache.decodeJpegBytes(nativeSnapshot.jpegBytes)
                        }.onFailure {
                            FailureLog.record(service, "OneUi7Recents.foregroundPreCapture", it)
                        }.getOrNull()
                    }
                    if (foregroundPreview != null) {
                        previewCache.putTaskSnapshot(foregroundRecord.cacheKey, foregroundPreview)
                        Log.i(
                            TAG,
                            "RECENTS_FOREGROUND_NATIVE_PRECAPTURE_OK task=$foregroundTaskId " +
                                "pkg=${foregroundRecord.packageName}",
                        )
                    } else {
                        val reason = ShizukuManager.getLastTaskSnapshotFailure()
                        Log.w(
                            TAG,
                            "RECENTS_FOREGROUND_NATIVE_PRECAPTURE_MISSED task=$foregroundTaskId " +
                                "pkg=${foregroundRecord.packageName} reason=${reason ?: "no native snapshot returned"}",
                        )
                    }
                } else {
                    Log.w(
                        TAG,
                        "RECENTS_FOREGROUND_NATIVE_PRECAPTURE_SKIPPED task=$foregroundTaskId " +
                            "reason=foreground task not present in recent task list",
                    )
                }
            }

            // Attach any preview captured above before the first frame of the Recents UI is drawn.
            val tasksWithPreviews = tasks.map { record ->
                record.copy(preview = previewCache.get(record))
            }
            lastLoadedTasks = tasksWithPreviews

            Log.i(
                TAG,
                "ONEUI7_RECENTS_OPEN count=${tasksWithPreviews.size} fg=${foregroundTask?.packageName} " +
                    "preCapturedTask=$foregroundTaskId taskSnapshotSource=native-only",
            )
            showHost(tasksWithPreviews)
            loadNativeSnapshotsAsync(tasksWithPreviews, skipTaskId = foregroundTaskId)
        }
    }

    private fun showHost(tasks: List<RecentTaskRecord>) {
        RecentsHostBridge.tasks = tasks
        val launched = runCatching {
            val intent = Intent(service, RecentsHostActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS,
                )
            }
            service.startActivity(intent)
        }.onFailure {
            Log.w(TAG, "RecentsHostActivity launch failed; using accessibility overlay fallback", it)
        }.isSuccess

        if (!launched) {
            runCatching {
                overlayFallback.show(tasks, ScreenGeometry.current(service, windowManager))
            }.onFailure {
                FailureLog.record(service, "OneUi7Recents.overlayShow", it)
            }
        }
    }

    private fun loadNativeSnapshotsAsync(tasks: List<RecentTaskRecord>, skipTaskId: Int? = null) {
        if (tasks.isEmpty() || ShizukuManager.refreshStatus() != ShizukuStatus.READY) return
        snapshotJob?.cancel()
        snapshotJob = scope.launch(Dispatchers.IO) {
            // Give the previous foreground activity time to pause before asking WindowManager
            // for a fresh native Recents snapshot; the persisted TaskSnapshot is the backup path.
            delay(TASK_SNAPSHOT_SETTLE_MS)
            var snapshotMessageShown = false
            for ((index, record) in tasks.withIndex()) {
                if (record.taskId < 0 || record.taskId == skipTaskId) continue
                val highRes = index < VISIBLE_PRIORITY_COUNT
                val snapshot = ShizukuManager.getTaskSnapshotBytes(service, record.taskId, highRes = highRes)
                if (snapshot == null) {
                    val reason = ShizukuManager.getLastTaskSnapshotFailure()
                    if (!snapshotMessageShown && reason != null) {
                        snapshotMessageShown = true
                        val message = if (reason == ShizukuShellService.FAILURE_READ_FRAME_BUFFER) {
                            R.string.recents_native_snapshot_denied
                        } else {
                            R.string.recents_native_snapshot_unavailable
                        }
                        Log.w(TAG, "Native preview unavailable for task=${record.taskId} pkg=${record.packageName}: $reason")
                        FailureLog.record(
                            service,
                            "OneUi7Recents.nativeSnapshot",
                            IllegalStateException("taskId=${record.taskId} package=${record.packageName} reason=$reason"),
                        )
                        withContext(Dispatchers.Main.immediate) {
                            Toast.makeText(service, message, Toast.LENGTH_LONG).show()
                        }
                        if (reason == ShizukuShellService.FAILURE_READ_FRAME_BUFFER) break
                    }
                    continue
                }
                val bitmap = previewCache.decodeJpegBytes(snapshot.jpegBytes) ?: continue
                previewCache.putTaskSnapshot(record.cacheKey, bitmap)
                withContext(Dispatchers.Main.immediate) {
                    if (RecentsHostBridge.isVisible) {
                        RecentsHostBridge.updatePreview(record.cacheKey, bitmap)
                    }
                    if (overlayFallback.isVisible) {
                        overlayFallback.updatePreview(record.cacheKey, bitmap)
                    }
                }
            }
        }
    }

    fun onGeometryChanged(geometry: ScreenGeometry) {
        if (RecentsHostBridge.isVisible) RecentsHostBridge.updateGeometry(geometry)
        if (overlayFallback.isVisible) overlayFallback.updateGeometry(geometry)
    }

    fun onTrimMemory() {
        previewCache.trimMemory()
    }

    fun close() {
        loadJob?.cancel()
        loadJob = null
        snapshotJob?.cancel()
        snapshotJob = null
        hideCurrent()
        previewCache.shutdown()
        scope.cancel()
    }

    private fun hideCurrent() {
        RecentsHostBridge.close()
        overlayFallback.hideImmediate()
    }

    private companion object {
        const val TAG = "NavGesture"
        const val VISIBLE_PRIORITY_COUNT = 5
        const val TASK_SNAPSHOT_SETTLE_MS = 280L
        const val SPLIT_SCREEN_RESTORE_DELAY_MS = 320L
    }
}
