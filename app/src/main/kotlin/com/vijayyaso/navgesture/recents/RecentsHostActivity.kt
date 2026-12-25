package com.vijayyaso.navgesture.recents

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.vijayyaso.navgesture.diagnostics.FailureLog
import com.vijayyaso.navgesture.service.ScreenGeometry
import java.lang.ref.WeakReference

/**
 * In-process coordination bridge connecting [OneUi7RecentsController] with the live
 * translucent [RecentsHostActivity] without serializing Bitmaps or Drawables across Binder.
 */
internal object RecentsHostBridge {
    var tasks: List<RecentTaskRecord> = emptyList()
    var onTaskSelected: ((RecentTaskRecord) -> Unit)? = null
    var onTaskDismissed: ((RecentTaskRecord, List<RecentTaskRecord>) -> Unit)? = null
    var onCloseAll: ((List<RecentTaskRecord>, List<RecentTaskRecord>) -> Unit)? = null
    var onToggleLock: ((RecentTaskRecord) -> Unit)? = null
    var onMenuAction: ((RecentTaskRecord, RecentsActionMenuView.Action) -> Unit)? = null
    var onDismissed: (() -> Unit)? = null
    var onLaunchFailed: (() -> Unit)? = null

    private var activityRef: WeakReference<RecentsHostActivity>? = null

    val isVisible: Boolean
        get() = activityRef?.get()?.let { !it.isFinishing && !it.isDestroyed } == true

    fun attach(activity: RecentsHostActivity) {
        activityRef = WeakReference(activity)
    }

    fun detach(activity: RecentsHostActivity) {
        if (activityRef?.get() === activity) {
            activityRef = null
        }
    }

    fun updateTasks(updated: List<RecentTaskRecord>) {
        tasks = updated
        activityRef?.get()?.updateTasks(updated)
    }

    fun updatePreview(cacheKey: String, bitmap: Bitmap) {
        tasks = tasks.map { record ->
            if (record.cacheKey == cacheKey) record.copy(preview = bitmap) else record
        }
        activityRef?.get()?.updatePreview(cacheKey, bitmap)
    }

    fun updateTaskLock(packageName: String, isLocked: Boolean) {
        tasks = tasks.map { record ->
            if (record.packageName == packageName) record.copy(isLocked = isLocked) else record
        }
        activityRef?.get()?.updateTaskLock(packageName, isLocked)
    }

    fun updateGeometry(geometry: ScreenGeometry) {
        activityRef?.get()?.updateGeometry(geometry)
    }

    fun close() {
        activityRef?.get()?.finishWithoutAnimation()
    }
}

/**
 * Lightweight translucent, non-history Activity hosting [RecentsRootView].
 *
 * Launching this Activity forces Android to genuinely pause (`onPause()`) the foreground app
 * while keeping a blurred backdrop, hardware acceleration, proper window insets, and native
 * Back handling. Excluded from Recents (`excludeFromRecents="true"`).
 */
class RecentsHostActivity : Activity() {

    private var rootView: RecentsRootView? = null
    private var backCallback: OnBackInvokedCallback? = null
    private var closing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            suppressTransitions()
            configurePreContentWindow()

            val geometry = safeGeometry()
            val view = RecentsRootView(this, geometry).apply {
                setCallbacks(
                    onSelect = { record ->
                        animateOutAndFinish { RecentsHostBridge.onTaskSelected?.invoke(record) }
                    },
                    onDismissTask = { record, remaining ->
                        RecentsHostBridge.onTaskDismissed?.invoke(record, remaining)
                    },
                    onCloseAllClick = { removedUnlocked, keptLocked ->
                        if (keptLocked.isEmpty()) {
                            animateOutAndFinish {
                                RecentsHostBridge.onCloseAll?.invoke(removedUnlocked, emptyList())
                            }
                        } else {
                            RecentsHostBridge.onCloseAll?.invoke(removedUnlocked, keptLocked)
                        }
                    },
                    onToggleLock = { record ->
                        RecentsHostBridge.onToggleLock?.invoke(record)
                    },
                    onMenuAction = { record, action ->
                        animateOutAndFinish { RecentsHostBridge.onMenuAction?.invoke(record, action) }
                    },
                    onOutsideOrBack = {
                        animateOutAndFinish { RecentsHostBridge.onDismissed?.invoke() }
                    },
                )
                setTasks(RecentsHostBridge.tasks, resetPosition = true)
                alpha = 0f
                scaleX = 0.96f
                scaleY = 0.96f
            }

            rootView = view
            setContentView(view)
            configurePostContentWindow()
            RecentsHostBridge.attach(this)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching {
                    val cb = OnBackInvokedCallback {
                        if (rootView?.dismissMenuIfOpen() != true) {
                            animateOutAndFinish { RecentsHostBridge.onDismissed?.invoke() }
                        }
                    }
                    backCallback = cb
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                        cb,
                    )
                }
            }

            view.requestFocus()
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(ENTER_DURATION_MS)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        } catch (t: Throwable) {
            FailureLog.record(this, "RecentsHostActivity.onCreate", t)
            RecentsHostBridge.onLaunchFailed?.invoke()
            finishWithoutAnimation()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        rootView?.updateGeometry(safeGeometry())
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!closing) {
            finishWithoutAnimation()
        }
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backCallback?.let { runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) } }
            backCallback = null
        }
        rootView?.dispose()
        rootView = null
        RecentsHostBridge.detach(this)
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (rootView?.dismissMenuIfOpen() != true) {
            animateOutAndFinish { RecentsHostBridge.onDismissed?.invoke() }
        }
    }

    internal fun updateTasks(updated: List<RecentTaskRecord>) {
        if (!closing) rootView?.setTasks(updated, resetPosition = false)
    }

    internal fun updatePreview(cacheKey: String, bitmap: Bitmap) {
        if (!closing) rootView?.updatePreview(cacheKey, bitmap)
    }

    internal fun updateTaskLock(packageName: String, isLocked: Boolean) {
        if (!closing) rootView?.updateTaskLock(packageName, isLocked)
    }

    internal fun updateGeometry(geometry: ScreenGeometry) {
        if (!closing) rootView?.updateGeometry(geometry)
    }

    internal fun finishWithoutAnimation() {
        if (isFinishing || isDestroyed) return
        closing = true
        rootView?.stopMotion()
        runCatching { finish() }
        suppressTransitions()
    }

    private fun animateOutAndFinish(after: () -> Unit) {
        if (closing) return
        closing = true
        val view = rootView
        if (view == null) {
            after()
            finishWithoutAnimation()
            return
        }
        view.stopMotion()
        view.animate()
            .alpha(0f)
            .scaleX(0.95f)
            .scaleY(0.95f)
            .setDuration(EXIT_DURATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                after()
                runCatching { finish() }
                suppressTransitions()
            }
            .start()
    }

    private fun safeGeometry(): ScreenGeometry = runCatching {
        ScreenGeometry.current(this, windowManager)
    }.getOrElse {
        val dm = resources.displayMetrics
        ScreenGeometry(
            widthPx = dm.widthPixels.coerceAtLeast(1),
            heightPx = dm.heightPixels.coerceAtLeast(1),
            density = dm.density.coerceAtLeast(1f),
            navLeftPx = 0,
            navRightPx = 0,
            navBottomPx = 0,
        )
    }

    private fun configurePreContentWindow() {
        runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.apply {
                    blurBehindRadius = (BLUR_RADIUS_DP * resources.displayMetrics.density).toInt().coerceIn(20, 96)
                    dimAmount = BACKDROP_DIM_AMOUNT
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
    }

    private fun configurePostContentWindow() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                window.setDecorFitsSystemWindows(false)
                window.decorView.post {
                    runCatching {
                        window.insetsController?.setSystemBarsAppearance(
                            0,
                            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                        )
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun suppressTransitions() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
                overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                overridePendingTransition(0, 0)
            }
        }
    }

    private companion object {
        const val BLUR_RADIUS_DP = 28f
        const val BACKDROP_DIM_AMOUNT = 0.52f
        const val ENTER_DURATION_MS = 180L
        const val EXIT_DURATION_MS = 140L
    }
}
