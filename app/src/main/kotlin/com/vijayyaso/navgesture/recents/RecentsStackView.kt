package com.vijayyaso.navgesture.recents

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.service.ScreenGeometry
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fullscreen hardware-accelerated One UI 7 Tilt Stack view shared by both
 * [RecentsHostActivity] (primary, pauses the background app) and [OneUi7RecentsOverlay]
 * (fallback overlay).
 *
 * - Sizes cards from the real display aspect ratio so phone apps look naturally tall and sleek.
 * - Adapts each card's rounded silhouette to its snapshot's actual aspect ratio so landscape
 *   apps/games in portrait recents keep their original ratio without cropping or stretching.
 * - Shows 5 cards simultaneously (prominent center card + 2 tilted cards on left & right).
 */
@SuppressLint("ViewConstructor")
internal class RecentsRootView(
    context: Context,
    private var geometry: ScreenGeometry,
) : FrameLayout(context), Choreographer.FrameCallback {

    private val density = geometry.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private var tasks: List<RecentTaskRecord> = emptyList()
    private var selectedTaskKey: String? = null
    private var lastTickIndex: Int = -1

    private val motion = TiltStackPhysics.MotionState()
    private var frameScheduled = false
    private var lastFrameNs = 0L

    private var onSelect: ((RecentTaskRecord) -> Unit)? = null
    private var onDismissTask: ((RecentTaskRecord, List<RecentTaskRecord>) -> Unit)? = null
    private var onCloseAllClick: ((List<RecentTaskRecord>, List<RecentTaskRecord>) -> Unit)? = null
    private var onToggleLock: ((RecentTaskRecord) -> Unit)? = null
    private var onMenuAction: ((RecentTaskRecord, RecentsActionMenuView.Action) -> Unit)? = null
    private var onOutsideOrBack: (() -> Unit)? = null

    private var cardWidthPx = 0
    private var cardHeightPx = 0
    private var cardCenterYPx = 0f
    private var dockTopPx = 0
    private var dockHeightPx = 0
    private var safeTopPx = 0
    private var safeBottomPx = 0
    private var safeLeftPx = 0
    private var safeRightPx = 0

    private enum class DragMode { NONE, HORIZONTAL, VERTICAL_DISMISS, VERTICAL_LOCK }
    private var dragMode = DragMode.NONE
    private var dragOriginOnDock = false
    private var downX = 0f
    private var downY = 0f
    private var dragStartPosition = 0f
    private var verticalDragPx = 0f
    private var velocityTracker: VelocityTracker? = null
    private var dismissingCardIndex: Int = -1
    private var lockingCardIndex: Int = -1
    private var verticalAnimator: ValueAnimator? = null
    private var closeAllAnimator: ValueAnimator? = null
    private var closeAllProgress = 0f
    private var closeAllClosingKeys: Set<String> = emptySet()

    private var menuVisible = false
    private var longPressTriggered = false
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong().coerceIn(360L, 550L)
    private val longPressRunnable = Runnable {
        if (menuVisible || tasks.isEmpty() || closeAllAnimator != null || dragMode != DragMode.NONE) {
            return@Runnable
        }
        val centerIdx = TiltStackPhysics.nearestIndex(motion.position, tasks.size)
        val record = tasks.getOrNull(centerIdx) ?: return@Runnable
        longPressTriggered = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        openActionMenu(record)
    }

    private val cardPool = Array(MAX_CARD_SLOTS) { CardSlotView(context, density) }
    private val slotTaskIndex = IntArray(MAX_CARD_SLOTS) { -1 }

    private val dockView = IconDockView(context, density)

    private val closeAllPill = TextView(context).apply {
        text = context.getString(R.string.recents_close_all)
        setTextColor(Color.WHITE)
        textSize = 14f
        gravity = Gravity.CENTER
        isAllCaps = false
        setPadding(
            (28f * density).toInt(),
            (12f * density).toInt(),
            (28f * density).toInt(),
            (12f * density).toInt(),
        )
        minHeight = (48f * density).toInt()
        minimumHeight = (48f * density).toInt()
        background = CloseAllPillDrawable(density)
        contentDescription = context.getString(R.string.recents_close_all)
        setOnClickListener { triggerCloseAll() }
    }

    private val emptyCardFrame = View(context).apply {
        background = EmptyOutlineDrawable(density)
        visibility = GONE
    }

    private val actionScrim = View(context).apply {
        setBackgroundColor(0x5A000000)
        alpha = 0f
        visibility = GONE
        isClickable = true
        z = 56f * density
        setOnClickListener { dismissMenuIfOpen() }
    }

    private val actionMenu = RecentsActionMenuView(context, density).apply {
        visibility = GONE
        alpha = 0f
        scaleX = 0.92f
        scaleY = 0.92f
        elevation = 64f * density
        translationZ = 64f * density
    }

    init {
        setBackgroundColor(BACKDROP_COLOR)
        isFocusable = true
        isFocusableInTouchMode = true
        clipChildren = false
        clipToPadding = false

        addView(emptyCardFrame)
        cardPool.forEach { card ->
            card.visibility = GONE
            addView(card)
        }
        addView(dockView)
        addView(closeAllPill)
        addView(actionScrim)
        addView(actionMenu)

        setOnApplyWindowInsetsListener { _, insets ->
            val sys = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            safeLeftPx = sys.left
            safeRightPx = sys.right
            safeTopPx = sys.top
            safeBottomPx = sys.bottom
            computeLayoutMetrics()
            requestLayout()
            renderFrame()
            insets
        }

        computeLayoutMetrics()
    }

    fun setCallbacks(
        onSelect: (RecentTaskRecord) -> Unit,
        onDismissTask: (RecentTaskRecord, List<RecentTaskRecord>) -> Unit,
        onCloseAllClick: (List<RecentTaskRecord>, List<RecentTaskRecord>) -> Unit,
        onToggleLock: (RecentTaskRecord) -> Unit,
        onMenuAction: (RecentTaskRecord, RecentsActionMenuView.Action) -> Unit,
        onOutsideOrBack: () -> Unit,
    ) {
        this.onSelect = onSelect
        this.onDismissTask = onDismissTask
        this.onCloseAllClick = onCloseAllClick
        this.onToggleLock = onToggleLock
        this.onMenuAction = onMenuAction
        this.onOutsideOrBack = onOutsideOrBack
    }

    fun updateGeometry(updated: ScreenGeometry) {
        geometry = updated
        computeLayoutMetrics()
        requestLayout()
        renderFrame()
    }

    fun setTasks(updated: List<RecentTaskRecord>, resetPosition: Boolean) {
        val previousKey = selectedTaskKey
        tasks = updated
        if (tasks.isEmpty()) {
            motion.position = 0f
            motion.velocity = 0f
            motion.phase = TiltStackPhysics.Phase.IDLE
            selectedTaskKey = null
            lastTickIndex = -1
            closeAllPill.visibility = GONE
            emptyCardFrame.visibility = VISIBLE
        } else {
            emptyCardFrame.visibility = GONE
            closeAllPill.visibility = VISIBLE
            val maxIdx = tasks.lastIndex
            if (resetPosition) {
                motion.position = 0f
                motion.velocity = 0f
                motion.phase = TiltStackPhysics.Phase.IDLE
                motion.targetIndex = 0
            } else {
                val preservedIndex = previousKey?.let { key -> tasks.indexOfFirst { it.cacheKey == key } } ?: -1
                val targetIdx = if (preservedIndex >= 0) preservedIndex else motion.position.roundToInt().coerceIn(0, maxIdx)
                motion.position = motion.position.coerceIn(0f, maxIdx.toFloat())
                motion.targetIndex = targetIdx
            }
            val activeIdx = TiltStackPhysics.nearestIndex(motion.position, tasks.size)
            selectedTaskKey = tasks[activeIdx].cacheKey
            lastTickIndex = activeIdx
        }
        dockView.setTasks(tasks)
        renderFrame()
    }

    fun updatePreview(cacheKey: String, bitmap: Bitmap) {
        val index = tasks.indexOfFirst { it.cacheKey == cacheKey }
        if (index < 0) return
        tasks = tasks.toMutableList().also { list ->
            list[index] = list[index].copy(preview = bitmap)
        }
        renderFrame()
    }

    fun updateTaskLock(packageName: String, isLocked: Boolean) {
        var changed = false
        tasks = tasks.map { record ->
            if (record.packageName == packageName && record.isLocked != isLocked) {
                changed = true
                record.copy(isLocked = isLocked)
            } else {
                record
            }
        }
        if (changed) {
            dockView.setTasks(tasks)
            renderFrame()
        }
    }

    fun dismissMenuIfOpen(): Boolean {
        if (!menuVisible) return false
        menuVisible = false
        actionScrim.animate().cancel()
        actionMenu.animate().cancel()
        actionScrim.animate()
            .alpha(0f)
            .setDuration(120L)
            .withEndAction {
                if (!menuVisible) actionScrim.visibility = GONE
            }
            .start()
        actionMenu.animate()
            .alpha(0f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .setDuration(120L)
            .withEndAction {
                if (!menuVisible) actionMenu.visibility = GONE
            }
            .start()
        return true
    }

    private fun openActionMenu(record: RecentTaskRecord) {
        menuVisible = true
        actionMenu.bind(record) { target, action ->
            dismissMenuIfOpen()
            if (action == RecentsActionMenuView.Action.TOGGLE_LOCK) {
                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                onToggleLock?.invoke(target)
            } else {
                onMenuAction?.invoke(target, action)
            }
        }
        actionScrim.animate().cancel()
        actionMenu.animate().cancel()
        actionScrim.z = 56f * density
        actionMenu.elevation = 64f * density
        actionMenu.translationZ = 64f * density
        actionScrim.bringToFront()
        actionMenu.bringToFront()
        actionScrim.visibility = VISIBLE
        actionMenu.visibility = VISIBLE
        actionScrim.alpha = 0f
        actionMenu.alpha = 0f
        actionMenu.scaleX = 0.92f
        actionMenu.scaleY = 0.92f
        actionScrim.animate()
            .alpha(1f)
            .setDuration(140L)
            .start()
        actionMenu.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(150L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .start()
    }

    fun stopMotion() {
        removeCallbacks(longPressRunnable)
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(this)
            frameScheduled = false
        }
        verticalAnimator?.cancel()
        verticalAnimator = null
        closeAllAnimator?.cancel()
        closeAllAnimator = null
        closeAllClosingKeys = emptySet()
        motion.phase = TiltStackPhysics.Phase.IDLE
        motion.velocity = 0f
    }

    fun dispose() {
        stopMotion()
        actionScrim.animate().cancel()
        actionMenu.animate().cancel()
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            if (!dismissMenuIfOpen()) {
                onOutsideOrBack?.invoke()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun computeLayoutMetrics() {
        val fullW = geometry.widthPx.coerceAtLeast(1).toFloat()
        val fullH = geometry.heightPx.coerceAtLeast(1).toFloat()
        val w = (width.takeIf { it > 0 } ?: geometry.widthPx) - safeLeftPx - safeRightPx
        val h = (height.takeIf { it > 0 } ?: geometry.heightPx) - safeTopPx - safeBottomPx
        val landscape = w > h

        // Match real display aspect ratio so phone cards are tall and sleek (not boxy/wide)
        // and leave clean horizontal breathing room for 2 tilted cards on each side (5 total).
        if (landscape) {
            val screenAspect = (max(fullW, fullH) / min(fullW, fullH)).coerceIn(1.35f, 2.35f)
            val targetH = h * 0.56f
            val targetW = (targetH * screenAspect).coerceAtMost(w * 0.52f)
            cardWidthPx = targetW.roundToInt().coerceAtLeast(1)
            cardHeightPx = (targetW / screenAspect).roundToInt().coerceAtLeast(1)
        } else {
            val screenAspect = (min(fullW, fullH) / max(fullW, fullH)).coerceIn(0.38f, 0.72f)
            val maxW = w * 0.56f
            val targetH = (h * 0.58f).coerceAtMost(maxW / screenAspect)
            cardHeightPx = targetH.roundToInt().coerceAtLeast(1)
            cardWidthPx = (targetH * screenAspect).roundToInt().coerceAtLeast(1)
        }

        dockHeightPx = (DOCK_HEIGHT_DP * density).toInt()
        val closeAllHeight = (48f * density).toInt()
        val gapCardToDock = (if (landscape) 12f else 24f) * density
        val gapDockToPill = (if (landscape) 8f else 18f) * density
        val totalClusterHeight = cardHeightPx + gapCardToDock + dockHeightPx + gapDockToPill + closeAllHeight
        val clusterTop = safeTopPx + ((h - totalClusterHeight) / 2f).coerceAtLeast(8f * density)

        cardCenterYPx = clusterTop + cardHeightPx / 2f
        dockTopPx = (clusterTop + cardHeightPx + gapCardToDock).toInt()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        computeLayoutMetrics()

        val cardWSpec = MeasureSpec.makeMeasureSpec(cardWidthPx, MeasureSpec.EXACTLY)
        val cardHSpec = MeasureSpec.makeMeasureSpec(cardHeightPx, MeasureSpec.EXACTLY)
        emptyCardFrame.measure(cardWSpec, cardHSpec)
        cardPool.forEach { it.measure(cardWSpec, cardHSpec) }

        dockView.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(dockHeightPx, MeasureSpec.EXACTLY),
        )
        closeAllPill.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST),
            MeasureSpec.makeMeasureSpec((48f * density).toInt(), MeasureSpec.EXACTLY),
        )
        actionScrim.measure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY),
        )
        val menuW = min((w - safeLeftPx - safeRightPx) * 0.64f, 224f * density).toInt().coerceAtLeast(1)
        actionMenu.measure(
            MeasureSpec.makeMeasureSpec(menuW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val w = right - left
        val h = bottom - top
        val usableCenterX = safeLeftPx + (w - safeLeftPx - safeRightPx) / 2f
        val cardL = (usableCenterX - cardWidthPx / 2f).toInt()
        val cardT = (cardCenterYPx - cardHeightPx / 2f).toInt()

        emptyCardFrame.layout(cardL, cardT, cardL + cardWidthPx, cardT + cardHeightPx)
        cardPool.forEach { card ->
            card.layout(cardL, cardT, cardL + cardWidthPx, cardT + cardHeightPx)
        }
        dockView.layout(0, dockTopPx, w, dockTopPx + dockHeightPx)

        val pillGap = (if (geometry.landscape) 8f else 18f) * density
        val pillTop = (dockTopPx + dockHeightPx + pillGap).toInt()
        val pillW = closeAllPill.measuredWidth
        val pillH = closeAllPill.measuredHeight
        val pillLeft = (usableCenterX - pillW / 2f).toInt()
        closeAllPill.layout(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)

        actionScrim.layout(0, 0, w, h)
        val menuW = actionMenu.measuredWidth
        val menuH = actionMenu.measuredHeight
        val menuL = (usableCenterX - menuW / 2f).toInt()
        val minMenuT = safeTopPx + (16f * density).toInt()
        val maxMenuT = (h - safeBottomPx - menuH - (16f * density).toInt()).coerceAtLeast(minMenuT)
        val menuT = (cardCenterYPx - menuH / 2f).toInt().coerceIn(minMenuT, maxMenuT)
        actionMenu.layout(menuL, menuT, menuL + menuW, menuT + menuH)

        if (changed) renderFrame()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (menuVisible) return false
        if (isPointInView(ev.x, ev.y, closeAllPill) && closeAllPill.visibility == VISIBLE) {
            return false
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (closeAllAnimator != null || menuVisible) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopMotion()
                velocityTracker?.recycle()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                downX = event.x
                downY = event.y
                dragStartPosition = motion.position
                verticalDragPx = 0f
                dismissingCardIndex = -1
                lockingCardIndex = -1
                dragMode = DragMode.NONE
                longPressTriggered = false
                dragOriginOnDock = isPointInView(event.x, event.y, dockView)
                if (!dragOriginOnDock && isPointInCenteredCard(event.x, event.y)) {
                    postDelayed(longPressRunnable, longPressTimeoutMs)
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (longPressTriggered) return true
                velocityTracker?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY

                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    removeCallbacks(longPressRunnable)
                }

                if (dragMode == DragMode.NONE && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    if (tasks.isNotEmpty() && !dragOriginOnDock && dy < -touchSlop && abs(dy) > abs(dx) * 1.25f) {
                        dragMode = DragMode.VERTICAL_DISMISS
                        dismissingCardIndex = TiltStackPhysics.nearestIndex(motion.position, tasks.size)
                    } else if (tasks.isNotEmpty() && !dragOriginOnDock && dy > touchSlop && abs(dy) > abs(dx) * 1.25f) {
                        dragMode = DragMode.VERTICAL_LOCK
                        lockingCardIndex = TiltStackPhysics.nearestIndex(motion.position, tasks.size)
                    } else if (tasks.isNotEmpty()) {
                        dragMode = DragMode.HORIZONTAL
                    }
                }

                when (dragMode) {
                    DragMode.HORIZONTAL -> {
                        val unitPx = if (dragOriginOnDock) {
                            dockView.iconStepPx.coerceAtLeast(1f)
                        } else {
                            (cardWidthPx * 0.56f).coerceAtLeast(1f)
                        }
                        val rawPos = dragStartPosition - (dx / unitPx)
                        motion.position = TiltStackPhysics.applyOverscroll(rawPos, tasks.lastIndex)
                        updateSelectionTick()
                        renderFrame()
                    }
                    DragMode.VERTICAL_DISMISS -> {
                        val isLocked = tasks.getOrNull(dismissingCardIndex)?.isLocked == true
                        verticalDragPx = if (isLocked) {
                            dy.coerceAtMost(0f) * 0.22f
                        } else {
                            dy.coerceAtMost(0f)
                        }
                        renderFrame()
                    }
                    DragMode.VERTICAL_LOCK -> {
                        verticalDragPx = (dy.coerceAtLeast(0f) * 0.45f)
                            .coerceAtMost(cardHeightPx * 0.24f)
                        renderFrame()
                    }
                    DragMode.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val vy = velocityTracker?.yVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                if (longPressTriggered) {
                    longPressTriggered = false
                    dragMode = DragMode.NONE
                    return true
                }

                when (dragMode) {
                    DragMode.HORIZONTAL -> {
                        val unitPx = if (dragOriginOnDock) {
                            dockView.iconStepPx.coerceAtLeast(1f)
                        } else {
                            (cardWidthPx * 0.56f).coerceAtLeast(1f)
                        }
                        TiltStackPhysics.startFling(
                            motion,
                            motion.position,
                            -(vx / unitPx),
                            tasks.lastIndex,
                        )
                        scheduleFrame()
                    }
                    DragMode.VERTICAL_DISMISS -> {
                        val idx = dismissingCardIndex
                        val record = tasks.getOrNull(idx)
                        val dragUpFraction = (-verticalDragPx) / cardHeightPx.coerceAtLeast(1)
                        val velUpPerSec = (-vy) / cardHeightPx.coerceAtLeast(1)
                        if (record != null && record.isLocked) {
                            performHapticFeedback(HapticFeedbackConstants.REJECT)
                            animateVerticalSnapBack()
                        } else if (record != null && TiltStackPhysics.shouldDismiss(dragUpFraction, velUpPerSec)) {
                            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            animateDismissCard(idx)
                        } else {
                            animateVerticalSnapBack()
                        }
                    }
                    DragMode.VERTICAL_LOCK -> {
                        val idx = lockingCardIndex
                        val record = tasks.getOrNull(idx)
                        val dragDownFraction = verticalDragPx / cardHeightPx.coerceAtLeast(1)
                        val velDownPerSec = vy / cardHeightPx.coerceAtLeast(1)
                        if (record != null && TiltStackPhysics.shouldToggleLock(dragDownFraction, velDownPerSec)) {
                            performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                            onToggleLock?.invoke(record)
                        }
                        animateVerticalSnapBack()
                    }
                    DragMode.NONE -> handleTap(event.x, event.y)
                }
                dragMode = DragMode.NONE
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                longPressTriggered = false
                velocityTracker?.recycle()
                velocityTracker = null
                if (dragMode == DragMode.VERTICAL_DISMISS || dragMode == DragMode.VERTICAL_LOCK) {
                    animateVerticalSnapBack()
                } else if (tasks.isNotEmpty()) {
                    TiltStackPhysics.springTo(
                        motion,
                        TiltStackPhysics.nearestIndex(motion.position, tasks.size),
                        tasks.lastIndex,
                    )
                    scheduleFrame()
                }
                dragMode = DragMode.NONE
                return true
            }
        }
        return true
    }

    private fun isPointInCenteredCard(x: Float, y: Float): Boolean {
        if (tasks.isEmpty()) return false
        val cardTop = cardCenterYPx - cardHeightPx / 2f
        val cardBottom = cardCenterYPx + cardHeightPx / 2f
        if (y !in cardTop..cardBottom) return false
        val usableW = (width - safeLeftPx - safeRightPx).toFloat().coerceAtLeast(1f)
        val usableCenterX = safeLeftPx + usableW / 2f
        val centerLeft = usableCenterX - cardWidthPx / 2f
        return x in centerLeft..(centerLeft + cardWidthPx)
    }

    private fun handleTap(x: Float, y: Float) {
        if (tasks.isEmpty()) {
            onOutsideOrBack?.invoke()
            return
        }

        val centerIdx = TiltStackPhysics.nearestIndex(motion.position, tasks.size)

        if (isPointInView(x, y, dockView)) {
            val tappedDockIdx = dockView.indexAt(x, motion.position)
            if (tappedDockIdx != null && tappedDockIdx in tasks.indices) {
                if (tappedDockIdx == centerIdx) {
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    onSelect?.invoke(tasks[tappedDockIdx])
                } else {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    TiltStackPhysics.springTo(motion, tappedDockIdx, tasks.lastIndex)
                    scheduleFrame()
                }
            }
            return
        }

        val cardTop = cardCenterYPx - cardHeightPx / 2f
        val cardBottom = cardCenterYPx + cardHeightPx / 2f
        if (y in cardTop..cardBottom) {
            val usableW = (width - safeLeftPx - safeRightPx).toFloat().coerceAtLeast(1f)
            val usableCenterX = safeLeftPx + usableW / 2f
            val centerLeft = usableCenterX - cardWidthPx / 2f
            val centerRight = centerLeft + cardWidthPx
            if (x in centerLeft..centerRight) {
                performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                onSelect?.invoke(tasks[centerIdx])
                return
            }

            // Tap on inner (±1) vs outer (±2) tilted peeking cards centers that exact card.
            val distFromCenter = abs(x - usableCenterX)
            val step = if (distFromCenter > usableW * 0.40f) 2 else 1
            val target = if (x < centerLeft) {
                (centerIdx - step).coerceAtLeast(0)
            } else {
                (centerIdx + step).coerceAtMost(tasks.lastIndex)
            }
            if (target != centerIdx) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                TiltStackPhysics.springTo(motion, target, tasks.lastIndex)
                scheduleFrame()
                return
            }
        }

        onOutsideOrBack?.invoke()
    }

    private fun animateDismissCard(index: Int) {
        val startY = verticalDragPx
        val targetY = -(cardHeightPx * 1.15f)
        verticalAnimator?.cancel()
        verticalAnimator = ValueAnimator.ofFloat(startY, targetY).apply {
            duration = 200L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                verticalDragPx = it.animatedValue as Float
                renderFrame()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    verticalAnimator = null
                    val removed = tasks.getOrNull(index)
                    dismissingCardIndex = -1
                    verticalDragPx = 0f
                    if (removed != null) {
                        removeTaskAt(index, removed)
                    } else {
                        renderFrame()
                    }
                }
            })
            start()
        }
    }

    private fun animateVerticalSnapBack() {
        val startY = verticalDragPx
        verticalAnimator?.cancel()
        verticalAnimator = ValueAnimator.ofFloat(startY, 0f).apply {
            duration = 210L
            interpolator = OvershootInterpolator(0.9f)
            addUpdateListener {
                verticalDragPx = it.animatedValue as Float
                renderFrame()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    verticalAnimator = null
                    dismissingCardIndex = -1
                    lockingCardIndex = -1
                    verticalDragPx = 0f
                    renderFrame()
                }
            })
            start()
        }
    }

    private fun removeTaskAt(index: Int, removed: RecentTaskRecord) {
        if (removed.isLocked) return
        val updated = tasks.toMutableList().also { if (index in it.indices) it.removeAt(index) }
        tasks = updated
        dockView.setTasks(updated)
        if (updated.isEmpty()) {
            motion.position = 0f
            motion.velocity = 0f
            motion.phase = TiltStackPhysics.Phase.IDLE
            selectedTaskKey = null
            closeAllPill.visibility = GONE
            emptyCardFrame.visibility = VISIBLE
            renderFrame()
            onDismissTask?.invoke(removed, emptyList())
            postDelayed({ onOutsideOrBack?.invoke() }, 160L)
            return
        }
        val newTarget = index.coerceIn(0, updated.lastIndex)
        motion.position = motion.position.coerceIn(0f, updated.lastIndex.toFloat())
        selectedTaskKey = updated[newTarget].cacheKey
        TiltStackPhysics.springTo(motion, newTarget, updated.lastIndex)
        scheduleFrame()
        renderFrame()
        onDismissTask?.invoke(removed, updated)
    }

    private fun triggerCloseAll() {
        if (closeAllAnimator != null || menuVisible) return
        val snapshot = tasks.toList()
        if (snapshot.isEmpty()) {
            onOutsideOrBack?.invoke()
            return
        }
        val unlocked = snapshot.filterNot { it.isLocked }
        val locked = snapshot.filter { it.isLocked }
        if (unlocked.isEmpty()) {
            performHapticFeedback(HapticFeedbackConstants.REJECT)
            return
        }
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        stopMotion()
        closeAllClosingKeys = unlocked.map { it.cacheKey }.toSet()
        closeAllAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220L
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener {
                closeAllProgress = it.animatedValue as Float
                renderFrame()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    closeAllAnimator = null
                    closeAllProgress = 0f
                    closeAllClosingKeys = emptySet()
                    tasks = locked
                    dockView.setTasks(locked)
                    if (locked.isEmpty()) {
                        motion.position = 0f
                        motion.velocity = 0f
                        motion.phase = TiltStackPhysics.Phase.IDLE
                        selectedTaskKey = null
                        closeAllPill.visibility = GONE
                        emptyCardFrame.visibility = VISIBLE
                    } else {
                        val clamped = motion.position.roundToInt().coerceIn(0, locked.lastIndex)
                        motion.position = clamped.toFloat()
                        motion.velocity = 0f
                        motion.phase = TiltStackPhysics.Phase.IDLE
                        selectedTaskKey = locked[clamped].cacheKey
                        lastTickIndex = clamped
                        closeAllPill.visibility = VISIBLE
                        emptyCardFrame.visibility = GONE
                    }
                    renderFrame()
                    onCloseAllClick?.invoke(unlocked, locked)
                }
            })
            start()
        }
    }

    private fun scheduleFrame() {
        if (frameScheduled) return
        frameScheduled = true
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        val dtSec = if (lastFrameNs == 0L) 1f / 60f else (frameTimeNanos - lastFrameNs) / 1_000_000_000f
        lastFrameNs = frameTimeNanos
        val keepGoing = TiltStackPhysics.step(motion, dtSec, tasks.lastIndex)
        updateSelectionTick()
        renderFrame()
        if (keepGoing) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private fun updateSelectionTick() {
        if (tasks.isEmpty()) return
        val idx = TiltStackPhysics.nearestIndex(motion.position, tasks.size)
        if (idx != lastTickIndex) {
            lastTickIndex = idx
            selectedTaskKey = tasks[idx].cacheKey
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun renderFrame() {
        val w = (width.takeIf { it > 0 } ?: geometry.widthPx) - safeLeftPx - safeRightPx
        val h = (height.takeIf { it > 0 } ?: geometry.heightPx) - safeTopPx - safeBottomPx
        val landscape = w > h
        val usableW = w.toFloat()

        slotTaskIndex.fill(-1)
        cardPool.forEach { it.visibility = GONE }

        if (tasks.isNotEmpty()) {
            val center = motion.position.roundToInt().coerceIn(0, tasks.lastIndex)
            val halfPool = MAX_CARD_SLOTS / 2
            val startIdx = max(0, center - halfPool)
            val endIdx = min(tasks.lastIndex, center + halfPool)

            var slot = 0
            for (taskIdx in startIdx..endIdx) {
                if (slot >= MAX_CARD_SLOTS) break
                val delta = taskIdx - motion.position
                val tf = TiltStackPhysics.cardTransform(delta, landscape)
                if (!tf.visible) continue

                val card = cardPool[slot]
                slotTaskIndex[slot] = taskIdx
                slot++

                val task = tasks[taskIdx]
                val isDismissingThis = taskIdx == dismissingCardIndex
                val isLockingThis = taskIdx == lockingCardIndex
                val isClosingThis = closeAllProgress > 0f && task.cacheKey in closeAllClosingKeys

                val lockProgress = if (isLockingThis && verticalDragPx > 0f) {
                    (verticalDragPx / (cardHeightPx * 0.11f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val badgeAlpha = when {
                    isLockingThis && task.isLocked -> (1f - lockProgress * 0.65f).coerceIn(0.35f, 1f)
                    isLockingThis && !task.isLocked -> lockProgress
                    task.isLocked -> 1f
                    else -> 0f
                }

                card.bind(
                    preview = task.preview,
                    isCentered = abs(delta) < 0.35f,
                    lockBadgeAlpha = badgeAlpha,
                    previewUnlocked = isLockingThis && task.isLocked && lockProgress >= 0.85f,
                )
                card.visibility = VISIBLE
                card.translationX = tf.offsetXFraction * usableW
                card.scaleX = tf.scale
                card.scaleY = tf.scale
                card.rotationY = tf.rotationYDeg
                card.cameraDistance = CAMERA_DISTANCE_DP * density
                card.z = tf.depth * 28f * density

                val extraY = when {
                    isClosingThis -> -(cardHeightPx * 0.85f * closeAllProgress)
                    isDismissingThis || isLockingThis -> verticalDragPx
                    else -> 0f
                }
                val dismissFade = when {
                    isClosingThis -> (1f - closeAllProgress).coerceIn(0f, 1f)
                    isDismissingThis -> (1f - (abs(verticalDragPx) / (cardHeightPx * 0.9f))).coerceIn(0.15f, 1f)
                    else -> 1f
                }
                card.translationY = extraY
                card.alpha = (tf.alpha * dismissFade).coerceIn(0f, 1f)
                card.setBrightness(tf.brightness)
            }
        }

        val dockFade = if (closeAllClosingKeys.size == tasks.size && closeAllProgress > 0f) {
            closeAllProgress
        } else {
            0f
        }
        dockView.updatePosition(motion.position, dockFade)
    }

    private fun isPointInView(x: Float, y: Float, view: View): Boolean =
        x >= view.left && x <= view.right && y >= view.top && y <= view.bottom

    /**
     * Pooled preview card that preserves each app's original snapshot aspect ratio.
     * When a snapshot differs in orientation (e.g. a landscape game inside portrait recents),
     * the rounded card frame, clip outline, and border adapt cleanly to the bitmap's exact ratio.
     */
    private class CardSlotView(
        context: Context,
        private val density: Float,
    ) : View(context) {

        private val cornerRadiusPx = CARD_CORNER_DP * density
        private var bitmap: Bitmap? = null
        private var brightness: Float = 1f
        private var centered: Boolean = false
        private var lockBadgeAlpha: Float = 0f
        private var showUnlockedPreview: Boolean = false

        private val surfacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD_FALLBACK_BG }
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * density
            color = 0x2EFFFFFF
        }
        private val lockPillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xC911131A.toInt() }
        private val lockPillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = 0x52FFFFFF
        }
        private val lockStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.65f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.WHITE
        }
        private val lockFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
        private val cardRect = RectF()
        private val outlineRect = RectF()
        private val srcRect = Rect()
        private val borderRect = RectF()
        private val badgeRect = RectF()
        private var activeRadius = cornerRadiusPx

        init {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val vw = view.width.toFloat()
                    val vh = view.height.toFloat()
                    if (vw <= 0f || vh <= 0f) return
                    computeCardRect(vw, vh, outlineRect)
                    val rw = outlineRect.width()
                    val rh = outlineRect.height()
                    if (rw <= 0f || rh <= 0f) return
                    val radius = activeRadius.coerceAtMost(min(rw, rh) * 0.18f).coerceAtLeast(0f)
                    outline.setRoundRect(
                        outlineRect.left.toInt(),
                        outlineRect.top.toInt(),
                        outlineRect.right.toInt().coerceAtLeast(outlineRect.left.toInt() + 1),
                        outlineRect.bottom.toInt().coerceAtLeast(outlineRect.top.toInt() + 1),
                        radius,
                    )
                }
            }
            clipToOutline = true
        }

        fun bind(
            preview: Bitmap?,
            isCentered: Boolean,
            lockBadgeAlpha: Float,
            previewUnlocked: Boolean,
        ) {
            val alphaChanged = abs(this.lockBadgeAlpha - lockBadgeAlpha) > 0.01f
            if (bitmap !== preview || centered != isCentered || alphaChanged || showUnlockedPreview != previewUnlocked) {
                val aspectChanged = bitmap?.let { it.width to it.height } != preview?.let { it.width to it.height }
                bitmap = preview
                centered = isCentered
                this.lockBadgeAlpha = lockBadgeAlpha
                this.showUnlockedPreview = previewUnlocked
                borderPaint.color = if (isCentered) 0x4AFFFFFF else 0x22FFFFFF
                if (aspectChanged) invalidateOutline()
                invalidate()
            }
        }

        fun setBrightness(value: Float) {
            val clamped = value.coerceIn(0.35f, 1f)
            if (abs(clamped - brightness) > 0.005f) {
                brightness = clamped
                invalidate()
            }
        }

        private fun computeCardRect(w: Float, h: Float, out: RectF) {
            val bmp = bitmap
            if (bmp == null || bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0 || w <= 0f || h <= 0f) {
                activeRadius = cornerRadiusPx
                out.set(0f, 0f, w, h)
                return
            }
            val bmpAspect = bmp.width.toFloat() / bmp.height.toFloat()
            val slotAspect = w / h
            // Same orientation / near-native ratio fills the phone card cleanly with zero gaps.
            if (abs(bmpAspect - slotAspect) <= 0.12f) {
                activeRadius = cornerRadiusPx
                out.set(0f, 0f, w, h)
                return
            }
            // Different orientation (e.g. landscape game in portrait recents): preserve original ratio.
            val fittedW: Float
            val fittedH: Float
            if (bmpAspect > slotAspect) {
                fittedW = w
                fittedH = (w / bmpAspect).coerceIn(h * 0.18f, h)
            } else {
                fittedH = h
                fittedW = (h * bmpAspect).coerceIn(w * 0.18f, w)
            }
            val left = (w - fittedW) / 2f
            val top = (h - fittedH) / 2f
            activeRadius = (CARD_CORNER_DP * 0.72f) * density
            out.set(left, top, left + fittedW, top + fittedH)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            computeCardRect(w, h, cardRect)
            val radius = activeRadius.coerceAtMost(min(cardRect.width(), cardRect.height()) * 0.18f)

            canvas.drawRoundRect(cardRect, radius, radius, surfacePaint)

            val bmp = bitmap
            if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                // Draw full image inside its ratio-matched rounded rect (no harsh cropping/distortion).
                srcRect.set(0, 0, bmp.width, bmp.height)
                canvas.drawBitmap(bmp, srcRect, cardRect, bitmapPaint)
            }

            if (brightness < 0.99f) {
                dimPaint.alpha = ((1f - brightness) * 255f).toInt().coerceIn(0, 170)
                canvas.drawRoundRect(cardRect, radius, radius, dimPaint)
            }

            val halfStroke = borderPaint.strokeWidth / 2f
            borderRect.set(
                cardRect.left + halfStroke,
                cardRect.top + halfStroke,
                cardRect.right - halfStroke,
                cardRect.bottom - halfStroke,
            )
            canvas.drawRoundRect(borderRect, radius, radius, borderPaint)

            if (lockBadgeAlpha > 0.02f) {
                drawLockBadge(canvas, lockBadgeAlpha, unlocked = showUnlockedPreview)
            }
        }

        private fun drawLockBadge(canvas: Canvas, alpha: Float, unlocked: Boolean) {
            val pillRadius = 15f * density
            val margin = 12f * density
            val cx = cardRect.right - margin - pillRadius
            val cy = cardRect.top + margin + pillRadius

            lockPillFillPaint.alpha = (alpha * 205f).toInt().coerceIn(0, 255)
            lockPillStrokePaint.alpha = (alpha * 90f).toInt().coerceIn(0, 255)
            lockStrokePaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
            lockFillPaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)

            canvas.drawCircle(cx, cy, pillRadius, lockPillFillPaint)
            canvas.drawCircle(cx, cy, pillRadius, lockPillStrokePaint)

            val iconSize = 14f * density
            val bodyW = iconSize * 0.68f
            val bodyH = iconSize * 0.48f
            val bodyL = cx - bodyW / 2f
            val bodyT = cy - iconSize * 0.06f
            val shackleR = bodyW * 0.29f
            val shackleCy = bodyT - 0.6f * density
            badgeRect.set(cx - shackleR, shackleCy - shackleR, cx + shackleR, shackleCy + shackleR)
            if (unlocked) {
                canvas.drawArc(badgeRect, 180f, 145f, false, lockStrokePaint)
                canvas.drawLine(cx - shackleR, shackleCy, cx - shackleR, bodyT, lockStrokePaint)
            } else {
                canvas.drawArc(badgeRect, 180f, 180f, false, lockStrokePaint)
                canvas.drawLine(cx - shackleR, shackleCy, cx - shackleR, bodyT, lockStrokePaint)
                canvas.drawLine(cx + shackleR, shackleCy, cx + shackleR, bodyT, lockStrokePaint)
            }
            badgeRect.set(bodyL, bodyT, bodyL + bodyW, bodyT + bodyH)
            canvas.drawRoundRect(badgeRect, 2f * density, 2f * density, lockStrokePaint)
            canvas.drawCircle(cx, bodyT + bodyH * 0.50f, 1.1f * density, lockFillPaint)
        }
    }

    /** Synchronized bottom icon dock (strictly app icons only, zero text labels). */
    private class IconDockView(
        context: Context,
        private val density: Float,
    ) : View(context) {

        private var tasks: List<RecentTaskRecord> = emptyList()
        private var position = 0f
        private var fadeProgress = 0f

        val iconStepPx = DOCK_STEP_DP * density
        private val baseIconPx = DOCK_ICON_DP * density

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x331E2028 }
        private val activeRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
            color = 0xD9FFFFFF.toInt()
        }
        private val activeFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
        private val lockDotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE611131A.toInt() }
        private val lockDotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = 0xB3FFFFFF.toInt()
        }
        private val lockGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.15f * density
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        private val ringRect = RectF()
        private val lockRect = RectF()

        fun setTasks(list: List<RecentTaskRecord>) {
            tasks = list
            invalidate()
        }

        fun updatePosition(scrollPosition: Float, closeProgress: Float) {
            if (abs(scrollPosition - position) > 0.001f || abs(closeProgress - fadeProgress) > 0.001f) {
                position = scrollPosition
                fadeProgress = closeProgress
                invalidate()
            }
        }

        fun indexAt(touchX: Float, scrollPosition: Float): Int? {
            if (tasks.isEmpty()) return null
            val centerX = width / 2f
            val relative = (touchX - centerX) / iconStepPx
            val idx = (scrollPosition + relative).roundToInt()
            return idx.takeIf { it in tasks.indices }
        }

        override fun onDraw(canvas: Canvas) {
            if (tasks.isEmpty()) return
            val centerX = width / 2f
            val centerY = height / 2f
            val globalAlpha = (1f - fadeProgress).coerceIn(0f, 1f)

            val halfVisible = ((width / 2f) / iconStepPx).toInt() + 2
            val centerIdx = position.roundToInt()
            val start = max(0, centerIdx - halfVisible)
            val end = min(tasks.lastIndex, centerIdx + halfVisible)

            for (index in start..end) {
                val delta = index - position
                val absD = abs(delta)
                val x = centerX + delta * iconStepPx
                val distFade = (1f - (absD - 3.5f).coerceAtLeast(0f) / 2.2f).coerceIn(0f, 1f)
                val alphaFactor = distFade * globalAlpha
                if (alphaFactor <= 0.02f) continue

                val focus = (1f - absD).coerceIn(0f, 1f)
                val scale = 0.84f + focus * 0.28f
                val size = baseIconPx * scale
                val half = size / 2f

                if (focus > 0.05f) {
                    val pad = 5f * density
                    ringRect.set(x - half - pad, centerY - half - pad, x + half + pad, centerY + half + pad)
                    val radius = (size + pad * 2f) * 0.30f
                    activeFillPaint.alpha = (focus * 46f * globalAlpha).toInt()
                    activeRingPaint.alpha = (focus * 220f * globalAlpha).toInt()
                    canvas.drawRoundRect(ringRect, radius, radius, activeFillPaint)
                    canvas.drawRoundRect(ringRect, radius, radius, activeRingPaint)
                }

                val task = tasks[index]
                val icon: Drawable? = task.icon
                if (icon != null) {
                    icon.setBounds(
                        (x - half).toInt(),
                        (centerY - half).toInt(),
                        (x + half).toInt(),
                        (centerY + half).toInt(),
                    )
                    icon.alpha = ((0.62f + focus * 0.38f) * alphaFactor * 255f).toInt().coerceIn(0, 255)
                    icon.draw(canvas)
                    icon.alpha = 255
                } else {
                    ringRect.set(x - half, centerY - half, x + half, centerY + half)
                    bgPaint.alpha = (alphaFactor * 180f).toInt()
                    canvas.drawRoundRect(ringRect, size * 0.28f, size * 0.28f, bgPaint)
                }

                if (task.isLocked) {
                    val dotR = 7f * density
                    val bx = x + half - 1.5f * density
                    val by = centerY - half + 1.5f * density
                    lockDotFill.alpha = (alphaFactor * 235f).toInt().coerceIn(0, 255)
                    lockDotStroke.alpha = (alphaFactor * 190f).toInt().coerceIn(0, 255)
                    lockGlyphPaint.alpha = (alphaFactor * 255f).toInt().coerceIn(0, 255)
                    canvas.drawCircle(bx, by, dotR, lockDotFill)
                    canvas.drawCircle(bx, by, dotR, lockDotStroke)
                    val bw = 6.2f * density
                    val bh = 4.5f * density
                    val bl = bx - bw / 2f
                    val bt = by - 0.5f * density
                    val sr = bw * 0.30f
                    lockRect.set(bx - sr, bt - sr, bx + sr, bt + sr)
                    canvas.drawArc(lockRect, 180f, 180f, false, lockGlyphPaint)
                    lockRect.set(bl, bt, bl + bw, bt + bh)
                    canvas.drawRoundRect(lockRect, 1.2f * density, 1.2f * density, lockGlyphPaint)
                }
            }
        }
    }

    private class CloseAllPillDrawable(density: Float) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = 0x38FFFFFF
        }
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val b = bounds
            val inset = stroke.strokeWidth / 2f
            rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
            val radius = rect.height() / 2f
            canvas.drawRoundRect(rect, radius, radius, fill)
            canvas.drawRoundRect(rect, radius, radius, stroke)
        }

        override fun setAlpha(alpha: Int) {
            fill.alpha = alpha
            stroke.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class EmptyOutlineDrawable(private val density: Float) : Drawable() {
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            color = 0x2EFFFFFF
        }
        private val rect = RectF()
        private val radius = CARD_CORNER_DP * density

        override fun draw(canvas: Canvas) {
            val b = bounds
            val inset = 2f * density
            rect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset)
            canvas.drawRoundRect(rect, radius, radius, stroke)
        }

        override fun setAlpha(alpha: Int) { stroke.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val MAX_CARD_SLOTS = 9
        private const val CARD_CORNER_DP = 28f
        private const val CAMERA_DISTANCE_DP = 1280f * 3.8f
        private const val DOCK_HEIGHT_DP = 68f
        private const val DOCK_ICON_DP = 44f
        private const val DOCK_STEP_DP = 62f
        private const val BACKDROP_COLOR = 0x99000000.toInt()
        private const val CARD_FALLBACK_BG = 0xFF1A1C22.toInt()
    }
}
