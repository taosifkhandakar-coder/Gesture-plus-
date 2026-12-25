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

package com.vijayyaso.navgesture.gesture

import org.junit.Assert.assertEquals
import org.junit.Test

class GestureSettingsResetTest {

    private val defaults = GestureConfiguration()

    private val customised = GestureConfiguration(
        edgeWidthDp = 40f,
        sideEdgeHeightPercent = 55,
        sideEdgeTrim = SideEdgeTrim.TOP,
        sideMinimumSwipeDistanceDp = 50f,
        bottomMinimumSwipeDistanceDp = 30f,
        maximumArmDurationMs = 2000L,
        recentsLinePercent = 20f,
        homeFlickDpPerMs = 0.8f,
        offAxisToleranceRatio = 0.5f,
        edgeAppListEnabled = false,
        appListStyle = AppListStyle.TAP,
        switcherStepDp = 60f,
        switcherAdaptiveSpeed = false,
        leftCornerShortcut = SwipeAction.Screenshot,
        rightCornerShortcut = SwipeAction.OpenApp("org.example.camera"),
        slots = SwipeSlots(rightSplit = true)
            .with(SlotId.Edge(ScreenEdge.LEFT, SwipeZone.WHOLE, SwipeKind.SHORT), SwipeAction.None)
            .with(SlotId.Edge(ScreenEdge.BOTTOM, SwipeZone.WHOLE, SwipeKind.SHORT), SwipeAction.Notifications)
            .with(SlotId.Edge(ScreenEdge.RIGHT, SwipeZone.TOP_HALF, SwipeKind.LONG), SwipeAction.Screenshot),
        longSwipeDp = 200f,
        waitMs = 600L,
        hapticFeedbackEnabled = false,
        hideGestureBar = true,
        landscapeConfirmEnabled = false,
        circleToSearchEnabled = true,
        bottomHoldAction = BottomHoldAction.GOOGLE_ASSISTANT,
        circleToSearchFollowsSystemTiming = false,
        circleToSearchHoldMs = 900L,
    )

    @Test
    fun `a reset restores the gesture screen's values and keeps every other screen's`() {
        val expected = defaults.copy(
            homeFlickDpPerMs = 0.8f,
            offAxisToleranceRatio = 0.5f,
            edgeAppListEnabled = false,
            appListStyle = AppListStyle.TAP,
            switcherStepDp = 60f,
            switcherAdaptiveSpeed = false,
            leftCornerShortcut = SwipeAction.Screenshot,
            rightCornerShortcut = SwipeAction.OpenApp("org.example.camera"),
            hideGestureBar = true,
            circleToSearchEnabled = true,
            bottomHoldAction = BottomHoldAction.GOOGLE_ASSISTANT,
            circleToSearchFollowsSystemTiming = false,
            circleToSearchHoldMs = 900L,
        )

        assertEquals(expected, customised.withGestureSettingsOf(defaults))
    }

    @Test
    fun `undo after a reset gives back every previous value`() {
        val reset = customised.withGestureSettingsOf(defaults)

        assertEquals(customised, reset.withGestureSettingsOf(customised))
    }

    @Test
    fun `a reset gives every swipe its default action and its undo gives them back`() {
        val reset = customised.withGestureSettingsOf(defaults)

        assertEquals(SwipeSlots(), reset.slots)
        assertEquals(defaults.longSwipeDp, reset.longSwipeDp, 0f)
        assertEquals(defaults.waitMs, reset.waitMs)
        val undone = reset.withGestureSettingsOf(customised)
        assertEquals(customised.slots, undone.slots)
        assertEquals(200f, undone.longSwipeDp, 0f)
        assertEquals(600L, undone.waitMs)
    }

    @Test
    fun `a gesture bar change made after the reset survives its undo`() {
        val reset = customised.withGestureSettingsOf(defaults).copy(hideGestureBar = false)

        assertEquals(customised.copy(hideGestureBar = false), reset.withGestureSettingsOf(customised))
    }
}
