// Copyright (C) 2026  Henrique Almeida <me@h3nc4.com>
// Copyright (C) 2026  Victor Eduardo (@victoresidoro)
//
// This file is part of HyperGesture.
//
// This program is free software: you can redistribute it and/or modify
// it under the terms of the GNU General Public License as published by
// the Free Software Foundation, either version 3 of the License, or
// (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.
//
// You should have received a copy of the GNU General Public License
// along with this program.  If not, see <https://www.gnu.org/licenses/>.

package com.vijayyaso.navgesture.gesture

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Tracks one finger on one screen edge. Contains no Android types on purpose: that is the
 * whole reason gesture recognition can be tested on a plain JVM.
 *
 * [GestureConfiguration.maximumArmDurationMs] gates only the pre-arm phase; once armed a
 * gesture may be held indefinitely, or swipe-and-hold for Recents would be discarded.
 *
 * The bottom edge copies the POCO launcher (`NavStubView`, `GestureHomeCalculator`) rather
 * than timing a hold. A follow point chases a damped "pivot" of the finger a quarter of the
 * way every frame; the swipe has paused when it catches up. A pause counts only past the
 * Recents line, so a slow Home swipe that hesitates near the bottom stays Home. The pause
 * primes Recents, with a tick: the release decides, and a fast upward flick is still Home.
 * A sideways drag during the rise opens the app list instead, since the phone's own
 * Recents gesture is a still finger and this one never is.
 *
 * Released low and not moving up, a bottom swipe reverts to the app it started on, as POCO's
 * does in its safe area.
 *
 * A bottom touch that starts in a corner with a shortcut, and travels up and inward on a
 * diagonal, becomes that corner's shortcut instead. The test runs before every other rule
 * and has no time limit, since a slow, careful diagonal is exactly what it is for.
 *
 * Arming has deliberately no minimum-velocity threshold, which would penalise the slow,
 * deliberate swipes a careful user makes.
 *
 * Past the long line (travel from DOWN, re-read on every MOVE) a side swipe runs its zone's
 * long action, when one is set; pulled back under it, the short action again.
 *
 * A side zone's wait action runs when the armed finger stays within the slop for the wait
 * time, judged by a frame poll; moving on past the slop returns to the band.
 */
class GestureTracker(
    private val edge: ScreenEdge,
    private val configuration: GestureConfiguration,
    private val density: Float,
    /** Display x of the handle's centre, where a long press counts, or null for the whole edge. */
    private val handleCenterXPx: Float? = null,
    /** Full display height; the POCO constants scale with it. */
    private val screenHeightPx: Float = REFERENCE_HEIGHT_PX,
    /** Full display width, which places the corners; null turns corner shortcuts off. */
    private val screenWidthPx: Float? = null,
) {

    // What an armed gesture became, as one field.
    private sealed interface Arm {
        /** Armed; on the bottom edge Recents is not yet primed, on a side [band] names the action. */
        data object Rising : Arm

        /** Paused past the Recents line: the release is Recents unless it is a flick. */
        data object Primed : Arm

        /** The app selector owns movement and release until the stream ends. */
        data object Switcher : Arm

        /** A long press already fired mid-gesture, so the release does nothing. */
        data object Fired : Arm

        /** A side swipe pulled back inside the trigger, which re-arms if pushed out again. */
        data object Retracted : Arm

        /** A corner diagonal passed its trigger; the release fires the corner's shortcut. */
        data class Corner(val side: BottomCorner) : Arm
    }

    // The corner this touch started in, when that corner has a shortcut.
    private var corner: BottomCorner? = null

    // A corner touch outlived the arm window. Only the corner test may still claim it.
    private var armTimedOut = false

    // The DOWN sample, kept after tracking ends so a release can still be explained: the arm
    // timeout stops the gesture and the UP behind it still reports a rejection reason.
    private var start: TouchSample? = null

    // The same sample while the gesture is live, and null when nothing is tracked. One field
    // rather than a boolean next to a nullable, which could disagree with it.
    private var tracked: TouchSample? = null

    // Null until the gesture arms.
    private var arm: Arm? = null

    // A still touch that may yet become a long press. Once the finger strays it stays cleared,
    // and a slow swipe that pauses later cannot start one.
    private var longPressPending = false

    // The latest sample, and the recent ones the release velocity is measured over.
    private var latest: TouchSample? = null
    private val recent = ArrayDeque<TouchSample>()

    // The follow point, in pivot coordinates, and when it was last advanced.
    private var tailX = 0f
    private var tailY = 0f
    private var tailAtMs = 0L

    // The zone this touch started in, read at DOWN.
    private var zone = SwipeZone.WHOLE

    // The band an armed side swipe was last reported in, so only a change is reported again.
    private var band = SwipeKind.SHORT

    // Where a side swipe's still clock runs from, while its zone has a wait action: the sample
    // that armed it, or the last MOVE that went more than the touch slop from the one before.
    private var stillAnchor: TouchSample? = null

    // The wait action is pending: the finger stood still for the wait time.
    private var waiting = false

    // The bottom swipe crossed 50% of screen height while its FAR_UP slot has an action.
    private var bottomFarUp = false

    // The bottom always arms, since its pause and app-list drag need the rise. A side arms
    // only when its zone holds an action, the same rule that installs its strip.
    private val armsHere: Boolean
        get() = edge == ScreenEdge.BOTTOM || configuration.slots.zoneInUse(edge, zone)

    private val shortAction: GestureAction.Run
        get() = slotRun(SlotId.Edge(edge, zone, SwipeKind.SHORT))

    private val pauseRun: GestureAction.Run
        get() = slotRun(SlotId.Edge(ScreenEdge.BOTTOM, SwipeZone.WHOLE, SwipeKind.PAUSE))

    private val farUpRun: GestureAction.Run
        get() = slotRun(SlotId.Edge(ScreenEdge.BOTTOM, SwipeZone.WHOLE, SwipeKind.FAR_UP))

    private val hasFarUp: Boolean
        get() = edge == ScreenEdge.BOTTOM && farUpRun.action != SwipeAction.None

    // With no pause action a bottom pause is a plain short swipe, so nothing polls for it.
    private val pausePolls: Boolean
        get() = edge == ScreenEdge.BOTTOM && pauseRun.action != SwipeAction.None

    // A side zone polls only when it has a wait action, so Back's timing is untouched otherwise.
    private val waitPolls: Boolean
        get() = edge != ScreenEdge.BOTTOM && runFor(SwipeKind.WAIT).action != SwipeAction.None

    private val armPollMs: Long?
        get() = if (pausePolls || waitPolls) FRAME_MS else null

    private val longPressAction: GestureAction? =
        if (edge == ScreenEdge.BOTTOM && configuration.circleToSearchEnabled) {
            GestureAction.CircleToSearch
        } else {
            null
        }

    private val minimumDistancePx: Float
        get() = density * when (edge) {
            ScreenEdge.BOTTOM -> configuration.bottomMinimumSwipeDistanceDp
            ScreenEdge.LEFT, ScreenEdge.RIGHT -> configuration.sideMinimumSwipeDistanceDp
        }

    private val recentsLinePx: Float
        get() = screenHeightPx * configuration.recentsLinePercent / 100f

    private val farUpLinePx: Float
        get() = screenHeightPx * GestureConfiguration.FAR_UP_LINE_PERCENT / 100f

    private val longLinePx: Float
        get() = density * configuration.longLineDp

    // POCO's pixel constants were written for a 2400px-tall screen, so they scale with it.
    private val tailGapPx: Float get() = screenHeightPx * TAIL_GAP_OF_HEIGHT
    private val liftPx: Float get() = screenHeightPx * LIFT_OF_HEIGHT

    private val longPressSlopPx: Float get() = configuration.platform.touchSlopDp * density

    // Only the bottom handle takes a long press, and it stays strict like Launcher3's.
    private val holdSlopPx: Float
        get() = longPressSlopPx

    // A deliberate sideways drag, well past the drift of an ordinary Home swipe.
    private val switcherDragPx: Float
        get() = density * SWITCHER_DRAG_DP

    private val handleHalfWidthPx: Float
        get() = density / 2f * maxOf(
            configuration.platform.handleWidthDp,
            PlatformDefaults.MIN_TOUCH_TARGET_DP,
        )

    fun onDown(sample: TouchSample): TrackerAction {
        start = sample
        tracked = sample
        arm = null
        latest = sample
        recent.clear()
        recent.addLast(sample)
        tailX = pivotX(sample)
        tailY = pivotY(sample)
        tailAtMs = sample.timestampMs
        corner = cornerAt(sample)
        // Side strips are centred on the screen, so its middle splits a side into halves.
        zone = configuration.slots.zoneAt(edge, sample.yPx, screenHeightPx / 2f)
        band = SwipeKind.SHORT
        bottomFarUp = false
        stopWaiting()
        armTimedOut = false
        longPressPending = edge == ScreenEdge.BOTTOM &&
            longPressAction != null && overHandle(sample)
        return if (longPressPending) {
            TrackerAction.ScheduleLongPress(configuration.effectiveCircleToSearchHoldMs)
        } else {
            TrackerAction.None
        }
    }

    fun onMove(sample: TouchSample): TrackerAction {
        if (arm == Arm.Switcher || arm is Arm.Corner) return TrackerAction.None
        val origin = tracked ?: return TrackerAction.None
        if (longPressPending && strayedBeyondSlop(origin, sample)) longPressPending = false
        // The tail chases the pivot as it stood until now, then the pivot moves.
        advanceTail(sample.timestampMs)
        remember(sample)
        val state = arm
        // Before the arm rules: a 60-degree diagonal never arms Home (45-degree cone), and
        // would otherwise be replayed to the app.
        val side = corner
        if (side != null && (state == null || state == Arm.Rising) && isCornerSwipe(side, origin, sample)) {
            arm = Arm.Corner(side)
            longPressPending = false
            return TrackerAction.CornerReady(side)
        }
        if (armTimedOut) return TrackerAction.None
        return if (state == null) whileArming(origin, sample) else whileArmed(origin, state, sample)
    }

    private fun whileArming(origin: TouchSample, sample: TouchSample): TrackerAction {
        // A pending long press holds the arm window open, or a system touch and hold delay
        // of 1000 or 1500 ms would be cut off by it and never fire.
        if (!longPressPending &&
            sample.timestampMs - origin.timestampMs > configuration.maximumArmDurationMs
        ) {
            if (corner != null) {
                // Still a corner swipe in the making; nothing else may claim it now.
                armTimedOut = true
                return TrackerAction.None
            }
            tracked = null
            return TrackerAction.Unused(RejectionReason.TOO_SLOW_TO_ARM)
        }
        if (!armsHere || !hasArmed(origin, sample)) return TrackerAction.None

        arm = Arm.Rising
        // One MOVE can land past the long line, so the arm reports the band it lands in.
        band = bandAt(origin, sample)
        stillAnchor = sample.takeIf { waitPolls }
        return TrackerAction.Armed(scheduleHoldMs = armPollMs, pending = runFor(band).action)
    }

    private fun whileArmed(origin: TouchSample, state: Arm, sample: TouchSample): TrackerAction {
        // A sideways drag during the rise is the app-list gesture. A still finger is not,
        // so the phone's own Recents keeps the pause. The sideways travel must also beat
        // the rise: a slow, wavy swipe up wobbles a long way sideways, and that must still
        // reach Recents instead of opening the list.
        if (state == Arm.Rising && edge == ScreenEdge.BOTTOM &&
            configuration.edgeAppListEnabled
        ) {
            val sideways = abs(sample.xPx - origin.xPx)
            val rise = abs(origin.yPx - sample.yPx)
            if (sideways >= switcherDragPx && sideways > rise) {
                arm = Arm.Switcher
                // Right opens recent apps and left opens favourites, unless the user swapped them.
                return TrackerAction.OpenSwitcher(
                    ScreenEdge.BOTTOM,
                    sample,
                    recents = (sample.xPx >= origin.xPx) != configuration.swapAppLists,
                )
            }
        }
        if (edge != ScreenEdge.BOTTOM) return followSide(origin, state, sample)
        // Crossing 50% of the screen height selects the third bottom action; pulling back
        // below it restores whichever normal bottom action (Home or Recents) was active.
        if (hasFarUp && (state == Arm.Rising || state == Arm.Primed)) {
            val pastFar = travelFrom(origin, sample) >= farUpLinePx
            if (pastFar != bottomFarUp) {
                bottomFarUp = pastFar
                return if (pastFar) {
                    TrackerAction.Pending(farUpRun.action, SwipeKind.FAR_UP)
                } else if (state == Arm.Primed) {
                    TrackerAction.Pending(pauseRun.action, SwipeKind.PAUSE)
                } else {
                    TrackerAction.Pending(shortAction.action, SwipeKind.SHORT)
                }
            }
        }
        // A primed or fired gesture owns the release.
        if (state != Arm.Rising) return TrackerAction.None
        return TrackerAction.None
    }

    // A back swipe is judged by where the finger is, against the same distance that armed it,
    // so pulling back inside the trigger disarms it and pushing out again re-arms it.
    private fun followSide(origin: TouchSample, state: Arm, sample: TouchSample): TrackerAction {
        val retracted = state is Arm.Retracted
        val past = isPastTrigger(origin, sample)
        if (retracted && past) {
            arm = Arm.Rising
            band = bandAt(origin, sample)
            // A re-arm starts the still clock again, from here.
            stillAnchor = sample.takeIf { waitPolls }
            return TrackerAction.Armed(scheduleHoldMs = armPollMs, pending = runFor(band).action)
        }
        if (!retracted && !past) {
            arm = Arm.Retracted
            stopWaiting()
            return TrackerAction.Disarmed
        }
        if (retracted) return TrackerAction.None
        // A move past the slop restarts the still clock, and a wait already reached gives way
        // to the band the finger is in now, with the poll started again.
        val anchor = stillAnchor
        if (anchor != null && strayedBeyondSlop(anchor, sample)) {
            stillAnchor = sample
            if (waiting) {
                waiting = false
                band = bandAt(origin, sample)
                return TrackerAction.Pending(runFor(band).action, band, scheduleHoldMs = FRAME_MS)
            }
        }
        // While the wait is pending only a move past the slop changes the action.
        if (waiting) return TrackerAction.None
        // Armed and still past the trigger: crossing the long line either way changes the action.
        val now = bandAt(origin, sample)
        if (now != band) {
            band = now
            return TrackerAction.Pending(runFor(now).action, now)
        }
        return TrackerAction.None
    }

    /**
     * Polled every frame while a bottom swipe is rising, or a side swipe with a wait action is
     * armed, because a finger held still sends no MOVE at all.
     */
    fun onHoldElapsed(nowMs: Long): TrackerAction {
        if (edge != ScreenEdge.BOTTOM) return waitElapsed(nowMs)
        if (!pausePolls || arm != Arm.Rising || bottomFarUp) return TrackerAction.None
        val origin = tracked ?: return TrackerAction.None
        val sample = latest ?: return TrackerAction.None
        advanceTail(nowMs)
        val pastLine = travelFrom(origin, sample) >= recentsLinePx
        val slow = speedDpPerMs(nowMs) < HOLD_MAX_DP_PER_MS
        if (pastLine && slow && tailDistance(sample) < tailGapPx) {
            arm = Arm.Primed
            return TrackerAction.Pending(pauseRun.action, SwipeKind.PAUSE)
        }
        return TrackerAction.RearmHold(FRAME_MS)
    }

    // Judged from timestamps only. The poll stops once the wait is reached, or after a retract.
    private fun waitElapsed(nowMs: Long): TrackerAction {
        if (!waitPolls || arm != Arm.Rising || waiting) return TrackerAction.None
        val anchor = stillAnchor ?: return TrackerAction.None
        if (nowMs - anchor.timestampMs < configuration.waitMs) return TrackerAction.RearmHold(FRAME_MS)
        waiting = true
        return TrackerAction.Pending(runFor(SwipeKind.WAIT).action, SwipeKind.WAIT)
    }

    /** Fires only for a touch still down, unarmed and within the slop since DOWN. */
    fun onLongPressElapsed(): TrackerAction {
        if (!longPressPending || arm != null) return TrackerAction.None
        val action = longPressAction ?: return TrackerAction.None
        longPressPending = false
        // Marked fired, so the release is consumed rather than read as Home or replayed.
        arm = Arm.Fired
        return TrackerAction.Fire(action, edge)
    }

    fun onUp(sample: TouchSample): TrackerAction {
        val origin = tracked
        val state = arm
        tracked = null
        longPressPending = false

        if (state is Arm.Corner) return TrackerAction.Fire(cornerRun(state.side), edge)
        if (state == Arm.Switcher || state is Arm.Fired) return TrackerAction.None
        if (origin == null) return TrackerAction.Unused(rejectionFor(start, sample))
        remember(sample)
        // A DOWN then UP with no MOVE between can still be a whole corner diagonal.
        val side = corner
        if (side != null && (state == null || state == Arm.Rising) && isCornerSwipe(side, origin, sample)) {
            return TrackerAction.Fire(cornerRun(side), edge)
        }
        if (state != null) {
            // The release point decides, so a swipe brought back to the edge in one batched
            // event reverts as surely as one that disarmed on the way.
            if (edge != ScreenEdge.BOTTOM && !isPastTrigger(origin, sample)) return TrackerAction.Reverted
            if (edge == ScreenEdge.BOTTOM && isPulledBack(origin, sample)) return TrackerAction.Reverted
            if (edge == ScreenEdge.BOTTOM && hasFarUp && bottomFarUp && travelFrom(origin, sample) >= farUpLinePx) {
                return fire(farUpRun)
            }
            if (state == Arm.Primed) {
                val flick = upwardDpPerMs(sample.timestampMs) > configuration.homeFlickDpPerMs
                return fire(if (flick) shortAction else pauseRun)
            }
            // A reached wait runs, unless the lift itself moved on past the slop, as a MOVE would.
            val anchor = stillAnchor
            if (waiting && anchor != null && !strayedBeyondSlop(anchor, sample)) return fire(runFor(SwipeKind.WAIT))
            return fire(runFor(bandAt(origin, sample)))
        }

        if (armTimedOut) return TrackerAction.Unused(RejectionReason.TOO_SLOW_TO_ARM)
        // A stream can arrive as DOWN then UP with no MOVE between - event batching under
        // load does this, and a slow emulator does it reliably. The release is still a
        // swipe if it clears the threshold on its own, so judge it by the same rule.
        if (sample.timestampMs - origin.timestampMs <= configuration.maximumArmDurationMs) {
            if (armsHere && hasArmed(origin, sample)) return fire(runFor(bandAt(origin, sample)))
        }
        return TrackerAction.Unused(rejectionFor(origin, sample))
    }

    fun onCancel() {
        start = null
        tracked = null
        arm = null
        corner = null
        armTimedOut = false
        zone = SwipeZone.WHOLE
        band = SwipeKind.SHORT
        bottomFarUp = false
        stopWaiting()
        longPressPending = false
        latest = null
        recent.clear()
    }

    private fun stopWaiting() {
        stillAnchor = null
        waiting = false
    }

    private fun slotRun(slot: SlotId.Edge): GestureAction.Run =
        GestureAction.Run(slot, configuration.slots[slot])

    private fun runFor(kind: SwipeKind): GestureAction.Run = slotRun(SlotId.Edge(edge, zone, kind))

    /** LONG past the long line on sides; FAR_UP past 50% screen height on bottom when configured. */
    private fun bandAt(origin: TouchSample, sample: TouchSample): SwipeKind = when {
        edge == ScreenEdge.BOTTOM -> {
            if (hasFarUp && travelFrom(origin, sample) >= farUpLinePx) SwipeKind.FAR_UP else SwipeKind.SHORT
        }
        travelFrom(origin, sample) < longLinePx -> SwipeKind.SHORT
        runFor(SwipeKind.LONG).action == SwipeAction.None -> SwipeKind.SHORT
        else -> SwipeKind.LONG
    }

    // An empty slot runs nothing, so the touch goes back to the app underneath.
    private fun fire(run: GestureAction.Run): TrackerAction =
        if (run.action == SwipeAction.None) {
            TrackerAction.Unused(RejectionReason.SLOT_EMPTY)
        } else {
            TrackerAction.Fire(run, edge)
        }

    private fun cornerRun(side: BottomCorner): GestureAction.Run =
        GestureAction.Run(SlotId.Corner(side), configuration.shortcutFor(side))

    /** The bottom corner [sample] starts in, if that corner has a shortcut. */
    private fun cornerAt(sample: TouchSample): BottomCorner? {
        if (edge != ScreenEdge.BOTTOM) return null
        val width = screenWidthPx ?: return null
        // Capped in dp, so landscape does not turn a large share of the bottom into corners.
        val zone = minOf(width * CORNER_ZONE_OF_WIDTH, density * CORNER_ZONE_MAX_DP)
        val side = when {
            sample.xPx <= zone -> BottomCorner.LEFT
            sample.xPx >= width - zone -> BottomCorner.RIGHT
            else -> return null
        }
        return side.takeIf { configuration.shortcutFor(it) != SwipeAction.None }
    }

    /** Up and inward, long enough, and between [CORNER_MIN_DEGREES] and [CORNER_MAX_DEGREES]. */
    private fun isCornerSwipe(side: BottomCorner, origin: TouchSample, sample: TouchSample): Boolean {
        val inward = when (side) {
            BottomCorner.LEFT -> sample.xPx - origin.xPx
            BottomCorner.RIGHT -> origin.xPx - sample.xPx
        }
        val up = origin.yPx - sample.yPx
        if (inward <= 0f || up <= 0f) return false
        if (hypot(inward, up) < density * CORNER_DISTANCE_DP) return false
        val degreesFromVertical = Math.toDegrees(atan2(inward, up).toDouble())
        return degreesFromVertical in CORNER_MIN_DEGREES..CORNER_MAX_DEGREES
    }

    /** Low on the screen and not rising: POCO's safe area with no fast pull up. */
    private fun isPulledBack(origin: TouchSample, sample: TouchSample): Boolean =
        travelFrom(origin, sample) < recentsLinePx * RETURN_LINE_SHARE &&
            upwardDpPerMs(sample.timestampMs) <= 0f

    private fun remember(sample: TouchSample) {
        latest = sample
        recent.addLast(sample)
        // One sample older than the window stays, as the anchor the velocity is measured from.
        while (recent.size > 1 && sample.timestampMs - recent[1].timestampMs >= VELOCITY_WINDOW_MS) {
            recent.removeFirst()
        }
    }

    /** POCO's `updateTail`: a quarter of the gap closed per 16ms frame, kept frame-rate free. */
    private fun advanceTail(nowMs: Long) {
        val sample = latest ?: return
        val elapsed = nowMs - tailAtMs
        if (elapsed <= 0L) return
        val kept = TAIL_KEEP_PER_FRAME.pow(elapsed.toFloat() / FRAME_MS)
        tailX = pivotX(sample) + (tailX - pivotX(sample)) * kept
        tailY = pivotY(sample) + (tailY - pivotY(sample)) * kept
        tailAtMs = nowMs
    }

    private fun tailDistance(sample: TouchSample): Float =
        hypot(pivotX(sample) - tailX, pivotY(sample) - tailY)

    /** POCO's pivot: half the sideways travel, and the upward travel eased by a cubic. */
    private fun pivotX(sample: TouchSample): Float {
        val down = start ?: return sample.xPx
        return (sample.xPx + down.xPx) / 2f
    }

    private fun pivotY(sample: TouchSample): Float {
        val down = start ?: return sample.yPx
        val progress = ((down.yPx - sample.yPx) / screenHeightPx).coerceIn(0f, 1f)
        return -(1f - (1f - progress).pow(3)) * liftPx
    }

    /**
     * Measured up to [nowMs], not to the last sample: a finger held still sends nothing, so
     * the time since its last MOVE has to count as standing still.
     */
    private fun speedDpPerMs(nowMs: Long): Float {
        val anchor = anchorFor(nowMs) ?: return 0f
        val last = latest ?: return 0f
        val elapsed = nowMs - anchor.timestampMs
        if (elapsed <= 0L) return 0f
        return hypot(last.xPx - anchor.xPx, last.yPx - anchor.yPx) / elapsed / density
    }

    private fun upwardDpPerMs(nowMs: Long): Float {
        val anchor = anchorFor(nowMs) ?: return 0f
        val last = latest ?: return 0f
        val elapsed = nowMs - anchor.timestampMs
        if (elapsed <= 0L) return 0f
        return (anchor.yPx - last.yPx) / elapsed / density
    }

    /** The newest sample at least a window old, or the oldest one kept. */
    private fun anchorFor(nowMs: Long): TouchSample? =
        recent.lastOrNull { nowMs - it.timestampMs >= VELOCITY_WINDOW_MS } ?: recent.firstOrNull()

    // Launcher3 aborts a handle long press past the platform touch slop, as a distance. The
    // side still clock uses the same slop.
    private fun strayedBeyondSlop(reference: TouchSample, sample: TouchSample): Boolean {
        val dx = sample.xPx - reference.xPx
        val dy = sample.yPx - reference.yPx
        return dx * dx + dy * dy > holdSlopPx * holdSlopPx
    }

    private fun overHandle(sample: TouchSample): Boolean {
        val center = handleCenterXPx ?: return true
        return abs(sample.xPx - center) <= handleHalfWidthPx
    }

    private fun hasArmed(origin: TouchSample, sample: TouchSample): Boolean {
        val travelPx = travelFrom(origin, sample)
        if (travelPx < minimumDistancePx) return false
        val offAxisPx = offAxisFrom(origin, sample)
        return abs(offAxisPx) <= travelPx * configuration.offAxisToleranceRatio
    }

    private fun isPastTrigger(origin: TouchSample, sample: TouchSample): Boolean =
        travelFrom(origin, sample) >= minimumDistancePx

    /** Positive inward, negative outward. */
    private fun travelFrom(origin: TouchSample, sample: TouchSample): Float = when (edge) {
        ScreenEdge.LEFT -> sample.xPx - origin.xPx
        ScreenEdge.RIGHT -> origin.xPx - sample.xPx
        ScreenEdge.BOTTOM -> origin.yPx - sample.yPx
    }

    private fun offAxisFrom(origin: TouchSample, sample: TouchSample): Float = when (edge) {
        ScreenEdge.LEFT, ScreenEdge.RIGHT -> sample.yPx - origin.yPx
        ScreenEdge.BOTTOM -> sample.xPx - origin.xPx
    }

    private fun rejectionFor(origin: TouchSample?, sample: TouchSample): RejectionReason {
        if (origin == null) return RejectionReason.NO_MOVEMENT
        val travelPx = travelFrom(origin, sample)
        val offAxisPx = abs(offAxisFrom(origin, sample))
        val movedAtAll = abs(travelPx) > 0f || offAxisPx > 0f
        return when {
            !movedAtAll -> RejectionReason.NO_MOVEMENT
            travelPx < 0f -> RejectionReason.WRONG_DIRECTION
            travelPx < minimumDistancePx -> RejectionReason.INSUFFICIENT_MOVEMENT
            offAxisPx > travelPx * configuration.offAxisToleranceRatio -> RejectionReason.OFF_AXIS
            sample.timestampMs - origin.timestampMs > configuration.maximumArmDurationMs ->
                RejectionReason.TOO_SLOW_TO_ARM
            // A whole swipe on a zone with nothing set.
            !armsHere -> RejectionReason.SLOT_EMPTY
            else -> RejectionReason.INSUFFICIENT_MOVEMENT
        }
    }

    companion object {
        /** Sideways travel that turns a bottom swipe into the app list. Short on purpose. */
        const val SWITCHER_DRAG_DP = 40f

        /** Share of the screen width, from each side, where a bottom touch is a corner start. */
        const val CORNER_ZONE_OF_WIDTH = 0.12f

        /** The most a corner zone may span, about 47 dp on a typical portrait phone. */
        const val CORNER_ZONE_MAX_DP = 56f

        /** Diagonal travel that triggers a corner shortcut; under [SWITCHER_DRAG_DP] on purpose. */
        const val CORNER_DISTANCE_DP = 32f

        /** Steeper than this from straight up is a normal Home or Recents swipe. */
        const val CORNER_MIN_DEGREES = 30.0

        /** Flatter than this is the sideways app-list drag. */
        const val CORNER_MAX_DEGREES = 75.0

        /** POCO samples its tail once per 60Hz frame. */
        const val FRAME_MS = 16L

        /** The screen height POCO's pixel constants were written for. */
        const val REFERENCE_HEIGHT_PX = 2400f

        /** `updateTail` closes a quarter of the gap per frame, keeping three quarters. */
        private const val TAIL_KEEP_PER_FRAME = 0.75f

        /** `isPauseWhileSwipeUp`'s 25px tail gap on a 2400px screen. */
        private const val TAIL_GAP_OF_HEIGHT = 25f / REFERENCE_HEIGHT_PX

        /** `updatePivotLoc` lifts the pivot at most 444px on a 2400px screen. */
        private const val LIFT_OF_HEIGHT = 444f / REFERENCE_HEIGHT_PX

        /** `isToAppHoldState` also needs the finger slower than `density` px/ms. */
        private const val HOLD_MAX_DP_PER_MS = 1f

        /** A release below this share of the line, not moving up, goes back to the app. */
        private const val RETURN_LINE_SHARE = 0.5f

        /** The span the release velocity is measured over. */
        private const val VELOCITY_WINDOW_MS = 80L
    }
}
