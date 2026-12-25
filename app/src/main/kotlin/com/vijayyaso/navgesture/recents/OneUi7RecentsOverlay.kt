package com.vijayyaso.navgesture.recents

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import com.vijayyaso.navgesture.service.ScreenGeometry

/**
 * Fallback `TYPE_ACCESSIBILITY_OVERLAY` host for [RecentsRootView] used only when launching
 * [RecentsHostActivity] is blocked by the system.
 */
internal class OneUi7RecentsOverlay(
    private val context: Context,
    private val windowManager: WindowManager,
) {
    var onTaskSelected: ((RecentTaskRecord) -> Unit)? = null
    var onTaskDismissed: ((RecentTaskRecord, List<RecentTaskRecord>) -> Unit)? = null
    var onCloseAll: ((List<RecentTaskRecord>, List<RecentTaskRecord>) -> Unit)? = null
    var onToggleLock: ((RecentTaskRecord) -> Unit)? = null
    var onMenuAction: ((RecentTaskRecord, RecentsActionMenuView.Action) -> Unit)? = null
    var onDismissed: (() -> Unit)? = null

    private var rootView: RecentsRootView? = null
    private var attached = false
    private var dismissing = false

    val isVisible: Boolean get() = attached && !dismissing

    fun show(tasks: List<RecentTaskRecord>, geometry: ScreenGeometry) {
        dismissing = false
        val existing = rootView
        if (attached && existing != null) {
            existing.updateGeometry(geometry)
            existing.setTasks(tasks, resetPosition = false)
            return
        }

        val view = RecentsRootView(context, geometry).apply {
            setCallbacks(
                onSelect = { record -> animateOutAndRun { onTaskSelected?.invoke(record) } },
                onDismissTask = { record, remaining -> onTaskDismissed?.invoke(record, remaining) },
                onCloseAllClick = { removedUnlocked, keptLocked ->
                    if (keptLocked.isEmpty()) {
                        animateOutAndRun { onCloseAll?.invoke(removedUnlocked, emptyList()) }
                    } else {
                        onCloseAll?.invoke(removedUnlocked, keptLocked)
                    }
                },
                onToggleLock = { record -> onToggleLock?.invoke(record) },
                onMenuAction = { record, action ->
                    animateOutAndRun { onMenuAction?.invoke(record, action) }
                },
                onOutsideOrBack = { animateOutAndRun { onDismissed?.invoke() } },
            )
            setTasks(tasks, resetPosition = true)
            alpha = 0f
            scaleX = 0.96f
            scaleY = 0.96f
        }

        val params = buildWindowParams(geometry.density)
        runCatching {
            windowManager.addView(view, params)
            rootView = view
            attached = true
            view.requestFocus()
            view.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(ENTER_DURATION_MS)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }.onFailure {
            Log.e(TAG, "Could not add One UI 7 Recents overlay", it)
            rootView = null
            attached = false
        }
    }

    fun updateTasks(tasks: List<RecentTaskRecord>) {
        if (!attached || dismissing) return
        rootView?.setTasks(tasks, resetPosition = false)
    }

    fun updatePreview(cacheKey: String, bitmap: Bitmap) {
        if (!attached || dismissing) return
        rootView?.updatePreview(cacheKey, bitmap)
    }

    fun updateTaskLock(packageName: String, isLocked: Boolean) {
        if (!attached || dismissing) return
        rootView?.updateTaskLock(packageName, isLocked)
    }

    fun updateGeometry(geometry: ScreenGeometry) {
        if (!attached) return
        rootView?.updateGeometry(geometry)
    }

    fun hideImmediate() {
        val view = rootView
        rootView = null
        attached = false
        dismissing = false
        if (view != null) {
            view.dispose()
            runCatching { windowManager.removeView(view) }
        }
    }

    private fun animateOutAndRun(after: () -> Unit) {
        if (!attached || dismissing) return
        dismissing = true
        val view = rootView ?: run {
            dismissing = false
            after()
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
                if (rootView === view) hideImmediate()
                after()
            }
            .start()
    }

    private fun buildWindowParams(density: Float): WindowManager.LayoutParams {
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            fitInsetsTypes = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = (BLUR_RADIUS_DP * density).toInt().coerceIn(20, 96)
            }
            dimAmount = BACKDROP_DIM_AMOUNT
        }
    }

    private companion object {
        const val TAG = "NavGesture"
        const val BLUR_RADIUS_DP = 28f
        const val BACKDROP_DIM_AMOUNT = 0.52f
        const val ENTER_DURATION_MS = 180L
        const val EXIT_DURATION_MS = 150L
    }
}
