package com.vijayyaso.navgesture.recents

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.vijayyaso.navgesture.R

/**
 * Minimal frosted-dark action menu displayed on tap-and-hold of a centered preview card.
 * Exposes App info, Floating window, Split screen, and Lock/Unlock with crisp vector icons.
 */
@SuppressLint("ViewConstructor")
internal class RecentsActionMenuView(
    context: Context,
    private val density: Float,
) : LinearLayout(context) {

    enum class Action { APP_INFO, FLOATING_WINDOW, SPLIT_SCREEN, TOGGLE_LOCK }

    private var currentRecord: RecentTaskRecord? = null
    private var onAction: ((RecentTaskRecord, Action) -> Unit)? = null
    private val lockRowLabel: TextView
    private val lockRowIcon: MenuIconView

    init {
        orientation = VERTICAL
        background = MenuCardDrawable(density)
        elevation = 64f * density
        val padV = (6f * density).toInt()
        setPadding(0, padV, 0, padV)

        addRow(context.getString(R.string.recents_app_info), IconKind.INFO, Action.APP_INFO)
        addDivider()
        addRow(context.getString(R.string.recents_floating_window), IconKind.FLOATING, Action.FLOATING_WINDOW)
        addDivider()
        addRow(context.getString(R.string.recents_split_screen), IconKind.SPLIT, Action.SPLIT_SCREEN)
        addDivider()

        val (iconView, labelView) = addRow(
            context.getString(R.string.recents_lock),
            IconKind.LOCK,
            Action.TOGGLE_LOCK,
        )
        lockRowIcon = iconView
        lockRowLabel = labelView
    }

    fun bind(record: RecentTaskRecord, onAction: (RecentTaskRecord, Action) -> Unit) {
        currentRecord = record
        this.onAction = onAction
        lockRowLabel.text = context.getString(
            if (record.isLocked) R.string.recents_unlock else R.string.recents_lock,
        )
        lockRowIcon.kind = if (record.isLocked) IconKind.UNLOCK else IconKind.LOCK
        lockRowIcon.invalidate()
    }

    private fun addRow(label: String, kind: IconKind, action: Action): Pair<MenuIconView, TextView> {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (48f * density).toInt()
            val padH = (18f * density).toInt()
            val padV = (12f * density).toInt()
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            background = RowRippleDrawable()
            contentDescription = label
            setOnClickListener {
                val rec = currentRecord ?: return@setOnClickListener
                onAction?.invoke(rec, action)
            }
        }
        val icon = MenuIconView(context, density, kind)
        val iconSize = (20f * density).toInt()
        row.addView(icon, LayoutParams(iconSize, iconSize).apply {
            marginEnd = (14f * density).toInt()
        })

        val text = TextView(context).apply {
            this.text = label
            setTextColor(Color.WHITE)
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        row.addView(text, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return icon to text
    }

    private fun addDivider() {
        val divider = View(context).apply {
            setBackgroundColor(0x1AFFFFFF)
        }
        val marginH = (16f * density).toInt()
        addView(
            divider,
            LayoutParams(LayoutParams.MATCH_PARENT, (0.75f * density).toInt().coerceAtLeast(1)).apply {
                marginStart = marginH
                marginEnd = marginH
            },
        )
    }

    enum class IconKind { INFO, FLOATING, SPLIT, LOCK, UNLOCK }

    private class MenuCardDrawable(density: Float) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE81C1E26.toInt() }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = 0x33FFFFFF
        }
        private val radius = 20f * density
        private val rect = RectF()

        override fun draw(canvas: Canvas) {
            val inset = stroke.strokeWidth / 2f
            rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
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

    private class RowRippleDrawable : Drawable() {
        private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
        private var pressed = false

        override fun isStateful(): Boolean = true

        override fun onStateChange(state: IntArray): Boolean {
            val nowPressed = state.contains(android.R.attr.state_pressed)
            if (nowPressed != pressed) {
                pressed = nowPressed
                invalidateSelf()
                return true
            }
            return false
        }

        override fun draw(canvas: Canvas) {
            if (pressed) canvas.drawRect(bounds, highlight)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    @SuppressLint("ViewConstructor")
    private class MenuIconView(
        context: Context,
        private val density: Float,
        var kind: IconKind,
    ) : View(context) {

        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.75f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xEBFFFFFF.toInt()
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xEBFFFFFF.toInt()
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val cx = w / 2f
            val cy = h / 2f
            val p = 2f * density

            when (kind) {
                IconKind.INFO -> {
                    val r = minOf(w, h) / 2f - p
                    canvas.drawCircle(cx, cy, r, strokePaint)
                    canvas.drawCircle(cx, cy - r * 0.36f, 1.15f * density, fillPaint)
                    canvas.drawLine(cx, cy - r * 0.05f, cx, cy + r * 0.44f, strokePaint)
                }
                IconKind.FLOATING -> {
                    rect.set(p, p + 1f * density, w - p, h - p - 1f * density)
                    canvas.drawRoundRect(rect, 3f * density, 3f * density, strokePaint)
                    rect.set(cx - 0.5f * density, p + 3.5f * density, w - p - 2.5f * density, cy + 0.5f * density)
                    canvas.drawRoundRect(rect, 1.6f * density, 1.6f * density, fillPaint)
                }
                IconKind.SPLIT -> {
                    rect.set(p, p + 1f * density, w - p, h - p - 1f * density)
                    canvas.drawRoundRect(rect, 3f * density, 3f * density, strokePaint)
                    canvas.drawLine(p, cy, w - p, cy, strokePaint)
                }
                IconKind.LOCK -> drawPadlock(canvas, w, h, locked = true)
                IconKind.UNLOCK -> drawPadlock(canvas, w, h, locked = false)
            }
        }

        private fun drawPadlock(canvas: Canvas, w: Float, h: Float, locked: Boolean) {
            val bodyW = w * 0.62f
            val bodyH = h * 0.44f
            val bodyL = (w - bodyW) / 2f
            val bodyT = h * 0.44f
            val shackleR = bodyW * 0.28f
            val shackleCx = w / 2f
            val shackleCy = bodyT - 1f * density
            rect.set(shackleCx - shackleR, shackleCy - shackleR, shackleCx + shackleR, shackleCy + shackleR)
            if (locked) {
                canvas.drawArc(rect, 180f, 180f, false, strokePaint)
                canvas.drawLine(shackleCx - shackleR, shackleCy, shackleCx - shackleR, bodyT, strokePaint)
                canvas.drawLine(shackleCx + shackleR, shackleCy, shackleCx + shackleR, bodyT, strokePaint)
            } else {
                canvas.drawArc(rect, 180f, 150f, false, strokePaint)
                canvas.drawLine(shackleCx - shackleR, shackleCy, shackleCx - shackleR, bodyT, strokePaint)
            }
            rect.set(bodyL, bodyT, bodyL + bodyW, bodyT + bodyH)
            canvas.drawRoundRect(rect, 2.6f * density, 2.6f * density, strokePaint)
            canvas.drawCircle(w / 2f, bodyT + bodyH * 0.50f, 1.3f * density, fillPaint)
        }
    }
}
