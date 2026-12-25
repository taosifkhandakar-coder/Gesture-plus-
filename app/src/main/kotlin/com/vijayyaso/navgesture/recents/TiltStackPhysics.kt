package com.vijayyaso.navgesture.recents

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Pure-Kotlin continuous 3D Tilt Stack geometry and velocity-based fling/spring physics.
 *
 * Tuned so 5 cards are clearly visible simultaneously in portrait mode (1 prominent center card,
 * 2 tilted cards peeking cleanly on the left, and 2 tilted cards peeking cleanly on the right)
 * while both the card stack and bottom icon dock read from a single continuous [scrollPosition].
 */
internal object TiltStackPhysics {

    /** Maximum tilt angle (degrees) applied to outer neighboring cards around the Y axis. */
    const val MAX_TILT_DEG = 28f

    /** Exponential decay constant (1/s). Lower values carry more momentum on fast flings. */
    const val DECAY_RATE = 2.65f

    /** Speed threshold (cards/sec) below which exponential decay hands off to the snap spring. */
    const val SPRING_HANDOFF_SPEED = 0.55f

    /** Critically damped spring angular frequency (rad/s) for settling onto a card. */
    const val SPRING_OMEGA = 15.5f

    /** Rubber-band multiplier when dragging beyond the first or last card. */
    const val OVERSCROLL_RESISTANCE = 0.24f

    /** Maximum rubber-band overscroll distance in card units. */
    const val MAX_OVERSCROLL_CARDS = 0.45f

    /** Card height fraction dragged upward to dismiss regardless of velocity. */
    const val DISMISS_DISTANCE_FRACTION = 0.19f

    /** Minimum upward drag fraction when paired with an upward flick. */
    const val DISMISS_FLICK_MIN_FRACTION = 0.08f

    /** Upward velocity (card-heights/sec) that qualifies as a dismiss flick. */
    const val DISMISS_FLICK_VELOCITY = 1.15f

    /** Maximum velocity cap (cards/sec) so extreme swipes stay controllable. */
    const val MAX_FLING_VELOCITY = 22f

    /** Visible distance from center card (in card index units). */
    const val MAX_VISIBLE_DELTA = 3.25f

    /** Continuous transform computed for a card at [delta] = `index - scrollPosition`. */
    data class CardTransform(
        /** Horizontal offset from center, as a fraction of usable screen width. */
        val offsetXFraction: Float,
        /** Uniform card scale (`1.0` at center, shrinking smoothly behind). */
        val scale: Float,
        /** Perspective Y rotation in degrees (`0` at center). */
        val rotationYDeg: Float,
        /** Opacity (`0..1`). */
        val alpha: Float,
        /** Brightness multiplier (`1.0` at center, dimmed for neighboring cards). */
        val brightness: Float,
        /** Normalized depth priority (`1.0` at center, decreasing outward). */
        val depth: Float,
        /** Whether this card should be bound and rendered this frame. */
        val visible: Boolean,
    )

    /** Mutable physics state stepped once per frame during fling or spring settle. */
    data class MotionState(
        var position: Float = 0f,
        var velocity: Float = 0f,
        var phase: Phase = Phase.IDLE,
        var targetIndex: Int = 0,
    )

    enum class Phase { IDLE, DECAY, SPRING }

    /**
     * Computes the overlapping One UI 7 Tilt Stack transform for a card at signed index offset
     * [delta] (`index - scrollPosition`).
     *
     * In portrait (center card ~56% screen width):
     * - `delta = 0`: centered (`0.00W`), scale `1.00`, tilt `0°`, bright `1.00`, alpha `1.00`.
     * - `delta = ±1`: offset `±0.19W`, scale `0.84`, tilt `∓19°`, bright `0.82`, alpha `1.00`.
     * - `delta = ±2`: offset `±0.325W`, scale `0.70`, tilt `∓27°`, bright `0.62`, alpha `0.94`.
     * All 5 cards (`-2, -1, 0, +1, +2`) remain clearly visible simultaneously across the display.
     */
    fun cardTransform(delta: Float, isLandscape: Boolean): CardTransform {
        val absD = abs(delta)
        if (absD > MAX_VISIBLE_DELTA) {
            return CardTransform(
                offsetXFraction = sign(delta) * 0.62f,
                scale = 0.56f,
                rotationYDeg = -sign(delta) * MAX_TILT_DEG,
                alpha = 0f,
                brightness = 0.44f,
                depth = 0f,
                visible = false,
            )
        }

        // Nonlinear fan keeps center -> ±1 wider than ±1 -> ±2 so all 5 cards fit on screen cleanly.
        val spread = if (isLandscape) 0.19f else 0.165f
        val linearPart = if (isLandscape) 0.09f else 0.088f
        val easedDistance = (1f - exp(-absD * 1.15f)) * spread + absD * linearPart
        val offsetX = sign(delta) * easedDistance

        val scale = (1f - absD * 0.15f).coerceIn(0.56f, 1.0f)
        val rotationY = (-delta * (if (isLandscape) 15.0f else 17.5f))
            .let { raw ->
                // Slight progressive curve so ±1 feels ~18° and ±2 feels ~27°.
                if (absD > 1f) raw.coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG) else raw
            }
            .coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG)

        val brightness = (1f - absD * 0.185f).coerceIn(0.42f, 1.0f)
        val alpha = when {
            absD <= 1.5f -> 1f
            absD <= 2.15f -> 1f - ((absD - 1.5f) / 0.65f) * 0.08f
            absD <= MAX_VISIBLE_DELTA -> 0.92f * (1f - ((absD - 2.15f) / (MAX_VISIBLE_DELTA - 2.15f)))
            else -> 0f
        }.coerceIn(0f, 1f)
        val depth = (1f - (absD / MAX_VISIBLE_DELTA)).coerceIn(0f, 1f)

        return CardTransform(
            offsetXFraction = offsetX,
            scale = scale,
            rotationYDeg = rotationY,
            alpha = alpha,
            brightness = brightness,
            depth = depth,
            visible = alpha > 0.01f,
        )
    }

    /** Applies gentle rubber-band resistance when the user drags outside `[0, maxIndex]`. */
    fun applyOverscroll(rawPosition: Float, maxIndex: Int): Float {
        if (maxIndex <= 0) {
            return (rawPosition * OVERSCROLL_RESISTANCE)
                .coerceIn(-MAX_OVERSCROLL_CARDS, MAX_OVERSCROLL_CARDS)
        }
        val maxF = maxIndex.toFloat()
        return when {
            rawPosition < 0f -> (rawPosition * OVERSCROLL_RESISTANCE).coerceAtLeast(-MAX_OVERSCROLL_CARDS)
            rawPosition > maxF -> maxF + ((rawPosition - maxF) * OVERSCROLL_RESISTANCE).coerceAtMost(MAX_OVERSCROLL_CARDS)
            else -> rawPosition
        }
    }

    /** Starts a continuous fling from [position] with release velocity [velocityCardsPerSec]. */
    fun startFling(
        state: MotionState,
        position: Float,
        velocityCardsPerSec: Float,
        maxIndex: Int,
    ) {
        val clampedVel = velocityCardsPerSec.coerceIn(-MAX_FLING_VELOCITY, MAX_FLING_VELOCITY)
        state.position = position
        state.velocity = clampedVel
        val maxF = maxIndex.coerceAtLeast(0).toFloat()

        if (maxIndex <= 0 || position < 0f || position > maxF || abs(clampedVel) < SPRING_HANDOFF_SPEED) {
            state.phase = Phase.SPRING
            state.targetIndex = position.roundToInt().coerceIn(0, maxIndex.coerceAtLeast(0))
        } else {
            state.phase = Phase.DECAY
            val projected = position + (clampedVel / DECAY_RATE)
            state.targetIndex = projected.roundToInt().coerceIn(0, maxIndex)
        }
    }

    /** Smoothly springs directly to [targetIndex] (e.g. when tapping a neighbor card or icon). */
    fun springTo(state: MotionState, targetIndex: Int, maxIndex: Int) {
        state.targetIndex = targetIndex.coerceIn(0, maxIndex.coerceAtLeast(0))
        state.phase = Phase.SPRING
    }

    /**
     * Advances [state] by [dtSec] seconds. Returns `true` while motion is still active and
     * another frame should be requested.
     */
    fun step(state: MotionState, dtSec: Float, maxIndex: Int): Boolean {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val maxF = maxIndex.coerceAtLeast(0).toFloat()

        when (state.phase) {
            Phase.IDLE -> return false

            Phase.DECAY -> {
                val factor = exp(-DECAY_RATE * dt)
                val nextVel = state.velocity * factor
                val displacement = state.velocity * (1f - factor) / DECAY_RATE
                val nextPos = state.position + displacement
                state.position = nextPos
                state.velocity = nextVel

                val outOfBounds = nextPos < 0f || nextPos > maxF
                if (outOfBounds) {
                    state.phase = Phase.SPRING
                    state.targetIndex = nextPos.roundToInt().coerceIn(0, maxIndex.coerceAtLeast(0))
                } else if (abs(nextVel) < SPRING_HANDOFF_SPEED) {
                    state.phase = Phase.SPRING
                    val bias = sign(nextVel) * 0.18f
                    state.targetIndex = (nextPos + bias).roundToInt().coerceIn(0, maxIndex.coerceAtLeast(0))
                }
                return true
            }

            Phase.SPRING -> {
                val target = state.targetIndex.toFloat().coerceIn(0f, maxF)
                val displacement = state.position - target
                val omega = SPRING_OMEGA
                val decay = exp(-omega * dt)
                val c2 = state.velocity + omega * displacement
                val nextPos = target + (displacement + c2 * dt) * decay
                val nextVel = (state.velocity - omega * c2 * dt) * decay

                state.position = nextPos
                state.velocity = nextVel

                if (abs(nextPos - target) < 0.002f && abs(nextVel) < 0.02f) {
                    state.position = target
                    state.velocity = 0f
                    state.phase = Phase.IDLE
                    return false
                }
                return true
            }
        }
    }

    /** Decides whether releasing a vertically dragged center card should dismiss it. */
    fun shouldDismiss(dragUpFraction: Float, velocityUpPerSec: Float): Boolean {
        if (dragUpFraction >= DISMISS_DISTANCE_FRACTION) return true
        if (dragUpFraction >= DISMISS_FLICK_MIN_FRACTION && velocityUpPerSec >= DISMISS_FLICK_VELOCITY) {
            return true
        }
        return false
    }

    /** Decides whether releasing a downward-dragged center card should toggle its lock state. */
    fun shouldToggleLock(dragDownFraction: Float, velocityDownPerSec: Float): Boolean {
        if (dragDownFraction >= 0.11f) return true
        if (dragDownFraction >= 0.05f && velocityDownPerSec >= 0.90f) return true
        return false
    }

    /** Nearest valid card index to [position]. */
    fun nearestIndex(position: Float, count: Int): Int {
        if (count <= 0) return 0
        return position.roundToInt().coerceIn(0, count - 1)
    }
}
