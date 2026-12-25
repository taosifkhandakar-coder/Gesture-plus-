// Copyright (C) 2026  Henrique Almeida <me@h3nc4.com>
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

package com.vijayyaso.navgesture.service

import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.widget.Toast
import com.vijayyaso.navgesture.R
import com.vijayyaso.navgesture.shizuku.ShizukuManager
import com.vijayyaso.navgesture.demo.DemoMiss
import com.vijayyaso.navgesture.demo.DemoResult
import com.vijayyaso.navgesture.gesture.AppListStyle
import com.vijayyaso.navgesture.gesture.FavouriteList
import com.vijayyaso.navgesture.gesture.ScreenEdge
import com.vijayyaso.navgesture.gesture.SwitcherCancel
import com.vijayyaso.navgesture.gesture.SwitcherSelection
import com.vijayyaso.navgesture.gesture.SwitcherView
import com.vijayyaso.navgesture.gesture.SlideTravel
import com.vijayyaso.navgesture.gesture.TouchSample
import com.vijayyaso.navgesture.gesture.TrackerAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Owns the app list: one held selector stream, or the touch-mode panel left open after it,
 * including the cancellable metadata lookup.
 *
 * [style] decides what a lift does: Drag opens the selected app, Tap leaves the list open
 * for touching, and Both opens the app only if the finger moved the selection at least one
 * step (step count not zero), else leaves the list open.
 *
 * A list opened while live practice held the gate opens no app: a pick is reported to the page
 * through [practiceReport], and every other way the list closes reports a cancel, once per list.
 */
internal class EdgeSwitcherController(
    private val panel: SwitcherPanelOverlay,
    private val switcher: AppSwitcher,
    private val favourites: () -> List<String>,
    private val density: Float,
    private val style: AppListStyle,
    private val stepDp: Float,
    private val adaptiveSpeed: Boolean,
    private val practiceReport: (PracticeEvent) -> Unit,
    private val haptic: (Int) -> Unit,
) {
    private val context = switcher.context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val icons = LruCache<String, Drawable>(24)
    private var load: Job? = null
    private var generation = 0L
    /** True when this list shows recent apps; false when it shows favourites. */
    private var recents = true
    private var origin: TouchSample? = null
    private var latest: TouchSample? = null
    /** Sideways travel since the open point, with speed gain when that setting is on. */
    private var travel = SlideTravel(adaptiveSpeed)
    /** Both lists are resolved at prepare time; the drag direction picks one at open. */
    private var recentsWithCurrent: List<PanelApp>? = null
    private var recentsWithoutCurrent: List<PanelApp>? = null
    private var favouriteApps: List<PanelApp>? = null
    private var apps: List<PanelApp>? = null
    private var opened = false
    /** The finger has lifted and the panel waits for a touch. */
    private var touchMode = false
    private var steps = 0
    private var selected: Int? = null
    /** The app the row last highlighted, so a tick follows each visible change. */
    private var lastShown: Int? = null
    /** The practice gate was on when this list opened, so it reports instead of launching. */
    private var practice = false
    /** This list already told the practice page how it ended. */
    private var reported = false

    private val idleTimeout = Runnable {
        Log.i(TAG, "SWITCHER_TIMEOUT")
        cancel()
    }

    init {
        panel.onPick = ::onPick
        panel.onLongPick = { index -> floatAppFromSwitcher(index, "long_press") }
        panel.onDragToFloat = { index -> floatAppFromSwitcher(index, "drag") }
        panel.onDismiss = {
            Log.i(TAG, "SWITCHER_DISMISSED")
            cancel()
        }
        panel.onTouchStart = ::onPanelTouchStart
    }

    private fun selectedList(): List<PanelApp>? = if (recents) {
        if (style == AppListStyle.TAP || touchMode) recentsWithCurrent else recentsWithoutCurrent
    } else {
        favouriteApps
    }

    /** True while the touch-mode panel waits for a touch. */
    val waitingForTouch: Boolean get() = opened && touchMode

    /**
     * Called once a bottom swipe arms, before it can pause. The drag direction is not known
     * yet, so both lists load in the background and the open picks one.
     */
    fun prepare(edge: ScreenEdge) {
        cancel()
        if (edge != ScreenEdge.BOTTOM) return
        startLoad()
    }

    /** [practice] is the overlay's reading of the gate for the touch that opened the list. */
    fun open(action: TrackerAction.OpenSwitcher, practice: Boolean) {
        if (action.edge != ScreenEdge.BOTTOM || opened) return
        this.practice = practice
        reported = false
        origin = action.origin
        latest = action.origin
        travel = SlideTravel(adaptiveSpeed).apply {
            start(action.origin.xPx / density, action.origin.timestampMs)
        }
        recents = action.recents
        steps = 0
        opened = true
        touchMode = false
        apps = selectedList()
        render()
        // A distinct buzz at once: the row may still say "Loading apps", and this is the
        // only sign the short drag landed.
        haptic(HapticFeedbackConstants.CONFIRM)
        Log.i(TAG, "SWITCHER_OPEN bottom ${if (recents) "recents" else "favourites"} ${style.name}")
    }

    /**
     * Opens the list straight into touch mode, from a corner shortcut. The finger has
     * already lifted, and no arm loaded the lists, so this loads its own.
     */
    fun openForTouch(recents: Boolean) {
        cancel()
        practice = false
        reported = false
        this.recents = recents
        opened = true
        touchMode = true
        startLoad()
        render()
        armIdleTimeout()
        Log.i(TAG, "SWITCHER_OPEN corner ${if (recents) "recents" else "favourites"}")
    }

    fun move(sample: TouchSample) {
        if (!opened || touchMode) return
        latest = sample
        if (cancelledBySlideDown(sample)) return
        travel.add(sample.xPx / density, sample.timestampMs)
        if (style != AppListStyle.TAP) updateSelection()
    }

    /**
     * Sliding back down to the edge gives up: close without opening anything. A finger that
     * runs off the glass may cross the line only in its UP, so the lift checks it too.
     */
    private fun cancelledBySlideDown(sample: TouchSample): Boolean {
        val openedAt = origin?.yPx ?: return false
        if (!SwitcherCancel.isCancel(openedAt, sample.yPx, panel.screenHeightPx.toFloat(), density)) return false
        Log.i(TAG, "SWITCHER_CANCEL")
        cancel()
        return true
    }

    fun release(sample: TouchSample) {
        if (!opened || touchMode) {
            if (!touchMode) cancel()
            return
        }
        latest = sample
        if (cancelledBySlideDown(sample)) return
        travel.add(sample.xPx / density, sample.timestampMs)
        if (style != AppListStyle.TAP) updateSelection()
        if (!style.opensOnLift(steps)) {
            touchMode = true
            selected = null
            apps = selectedList()
            render()
            armIdleTimeout()
            Log.i(TAG, "SWITCHER_TOUCH_MODE")
            if (practice) practiceReport(PracticeEvent.ListWaiting)
            return
        }
        launchAndClose(selected)
    }

    /** A new edge touch closes a panel left open for touching. */
    fun onStreamStart() {
        if (waitingForTouch) {
            Log.i(TAG, "SWITCHER_CLOSED_BY_GESTURE")
            cancel()
        }
    }

    /** Closes the list. A practice list that has not reported yet reports a cancel. */
    fun cancel() {
        if (practice && !reported) {
            reported = true
            practiceReport(PracticeEvent.Missed(DemoMiss.Cancelled))
        }
        practice = false
        generation++
        load?.cancel()
        load = null
        handler.removeCallbacks(idleTimeout)
        origin = null
        latest = null
        recentsWithCurrent = null
        recentsWithoutCurrent = null
        favouriteApps = null
        apps = null
        steps = 0
        selected = null
        lastShown = null
        opened = false
        touchMode = false
        panel.hide()
    }

    private fun onPick(index: Int) {
        if (!waitingForTouch) return
        launchAndClose(index)
    }

    private fun floatAppFromSwitcher(index: Int, source: String) {
        if (!waitingForTouch) return
        val app = apps?.getOrNull(index) ?: return
        if (practice || PracticeSession.isActive()) {
            reported = true
            cancel()
            Log.i(TAG, "PRACTICE_CAUGHT AppListFloating($source) ${app.packageName}")
            practiceReport(PracticeEvent.Caught(DemoResult.AppPicked(index), app.label))
            return
        }
        val packageName = app.packageName
        cancel()
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                val isForeground = switcher.currentAppPackage() == packageName
                ShizukuManager.startNativeFloatingApp(context, packageName, isForeground)
            }
            if (ok) {
                Log.i(TAG, "SWITCHER_LAUNCHED_FLOATING_NATIVE($source) $packageName")
            } else {
                Toast.makeText(context, R.string.toast_floating_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun launchAndClose(index: Int?) {
        // Read before cancel() clears the list.
        val app = index?.let { apps?.getOrNull(it) }
        if (practice || PracticeSession.isActive()) {
            // The pick is this list's report, so the close below must not report a cancel too.
            reported = true
            cancel()
            if (index != null && app != null) {
                Log.i(TAG, "PRACTICE_CAUGHT AppList ${app.packageName}")
                practiceReport(PracticeEvent.Caught(DemoResult.AppPicked(index), app.label))
            } else {
                practiceReport(PracticeEvent.Missed(DemoMiss.Cancelled))
            }
            return
        }
        val packageName = app?.packageName
        // Hide before starting another activity, even if metadata arrived only just now.
        cancel()
        if (packageName != null && switcher.launch(packageName)) {
            haptic(HapticFeedbackConstants.CONFIRM)
            Log.i(TAG, "SWITCHER_LAUNCHED $packageName")
        }
    }

    /**
     * A touch on the open panel. The idle timer restarts on every touch, so a list opened in
     * practice could outlive the page; once the gate is off, this touch closes it instead, and
     * no app opens.
     */
    private fun onPanelTouchStart() {
        if (practice && !PracticeSession.isActive()) {
            Log.i(TAG, "SWITCHER_CLOSED practice ended")
            reported = true
            cancel()
            return
        }
        if (waitingForTouch) armIdleTimeout()
    }

    private fun armIdleTimeout() {
        handler.removeCallbacks(idleTimeout)
        handler.postDelayed(idleTimeout, IDLE_TIMEOUT_MS)
    }

    private fun startLoad() {
        val token = generation
        val savedFavourites = favourites().toList()
        load = scope.launch {
            val resolved = try {
                withContext(Dispatchers.IO) {
                    val manager = context.packageManager
                    val homes = switcher.homePackages()
                    fun resolve(packages: List<String>) = packages.distinct().mapNotNull { packageName ->
                        runCatching {
                            val info = manager.getApplicationInfo(packageName, 0)
                            val icon = icons.get(packageName) ?: manager.getApplicationIcon(info).also {
                                icons.put(packageName, it)
                            }
                            PanelApp(packageName, manager.getApplicationLabel(info).toString(), icon)
                        }.getOrNull()
                    }
                    val favouriteNow = FavouriteList.usable(savedFavourites) {
                        it != context.packageName && it !in homes &&
                            manager.getLaunchIntentForPackage(it) != null
                    }
                    val recentList = switcher.recentApps()
                    val recentPanel = resolve(recentList.packages)
                    // The app in front now is left out: switching to it does nothing. A package
                    // that failed to resolve is dropped, so check the first one survived.
                    val hasCurrent = recentList.currentFirst &&
                        recentPanel.firstOrNull()?.packageName == recentList.packages.firstOrNull()
                    Loaded(
                        recentsWithCurrent = recentPanel,
                        recentsWithoutCurrent = if (hasCurrent) recentPanel.drop(1) else recentPanel,
                        favourites = resolve(favouriteNow),
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "Could not load app switcher", failure)
                null
            }
            // A cancelled lookup may finish its blocking package query after a new DOWN.
            if (token != generation) return@launch
            if (resolved != null) {
                recentsWithCurrent = resolved.recentsWithCurrent
                recentsWithoutCurrent = resolved.recentsWithoutCurrent
                favouriteApps = resolved.favourites
                if (opened) {
                    // The open may have run before this lookup finished, so take the list now.
                    apps = selectedList()
                    render()
                }
            }
        }
    }

    private fun render() {
        val list = apps
        Log.i(
            TAG,
            "SWITCHER_ROWS ${if (recents) "recents" else "favourites"} " +
                (list?.joinToString(",") { it.packageName } ?: "loading"),
        )
        when (val view = SwitcherView.of(list?.size, touchMode, style, steps)) {
            SwitcherView.Loading -> panel.showMessage(context.getString(R.string.switcher_loading), touchMode)
            SwitcherView.Empty -> panel.showMessage(context.getString(
                if (recents) R.string.switcher_no_recents else R.string.switcher_no_favourites,
            ), touchMode)
            SwitcherView.Grid -> panel.showGrid(list.orEmpty(), touchMode)
            // The row opens on the step a lift would open, so a list that arrives mid-drag does not jump.
            is SwitcherView.Row -> {
                panel.showRow(list.orEmpty(), view.steps)
                updateSelection()
            }
        }
    }

    private fun updateSelection() {
        if (origin == null) return
        steps = SwitcherSelection.steps(travel.dp, stepDp, steps)
        val effective = style.effectiveSteps(steps)
        selected = SwitcherSelection.indexFor(effective, apps?.size ?: 0)
        // What the row highlights is what a lift opens: in Both, nothing until a step is slid.
        val shown = selected.takeIf { style.showsSelection(steps) }
        if (shown != lastShown) {
            lastShown = shown
            Log.i(TAG, "SWITCHER_SELECTED $shown")
            haptic(HapticFeedbackConstants.CLOCK_TICK)
        }
        panel.select(effective, shown)
    }

    private class Loaded(
        val recentsWithCurrent: List<PanelApp>,
        val recentsWithoutCurrent: List<PanelApp>,
        val favourites: List<PanelApp>,
    )

    private companion object {
        const val TAG = "NavGesture"

        /** A touch-mode panel left alone this long closes itself; any touch on it restarts it. */
        const val IDLE_TIMEOUT_MS = 10_000L
    }
}
