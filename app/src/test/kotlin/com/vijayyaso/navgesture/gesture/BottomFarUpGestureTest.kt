package com.vijayyaso.navgesture.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BottomFarUpGestureTest {

    private val farUpSlot = SlotId.Edge(ScreenEdge.BOTTOM, SwipeZone.WHOLE, SwipeKind.FAR_UP)

    @Test fun `crossing 50 percent screen height triggers far up action`() {
        val config = GestureConfiguration(
            slots = SwipeSlots().with(farUpSlot, SwipeAction.FloatingWindow),
        )
        val tracker = GestureTracker(
            edge = ScreenEdge.BOTTOM,
            configuration = config,
            density = 3f,
            screenHeightPx = 2400f,
            screenWidthPx = 1080f,
        )

        tracker.onDown(TouchSample(540f, 2380f, 0L))
        // Arm above bottom threshold.
        val armed = tracker.onMove(TouchSample(540f, 2300f, 20L))
        assertTrue(armed is TrackerAction.Armed)
        // Cross 50% of 2400px (1200px travel -> y <= 1180f).
        val pending = tracker.onMove(TouchSample(540f, 1100f, 80L))
        assertEquals(TrackerAction.Pending(SwipeAction.FloatingWindow, SwipeKind.FAR_UP), pending)
        val fired = tracker.onUp(TouchSample(540f, 1100f, 100L))
        assertEquals(
            TrackerAction.Fire(GestureAction.Run(farUpSlot, SwipeAction.FloatingWindow), ScreenEdge.BOTTOM),
            fired,
        )
    }

    @Test fun `pulling back below 50 percent returns to home`() {
        val config = GestureConfiguration(
            slots = SwipeSlots().with(farUpSlot, SwipeAction.GoogleAssistant),
        )
        val tracker = GestureTracker(
            edge = ScreenEdge.BOTTOM,
            configuration = config,
            density = 3f,
            screenHeightPx = 2400f,
            screenWidthPx = 1080f,
        )

        tracker.onDown(TouchSample(540f, 2380f, 0L))
        tracker.onMove(TouchSample(540f, 2300f, 20L))
        assertEquals(
            TrackerAction.Pending(SwipeAction.GoogleAssistant, SwipeKind.FAR_UP),
            tracker.onMove(TouchSample(540f, 1000f, 80L)),
        )
        assertEquals(
            TrackerAction.Pending(SwipeAction.Home, SwipeKind.SHORT),
            tracker.onMove(TouchSample(540f, 1500f, 120L)),
        )
        val fired = tracker.onUp(TouchSample(540f, 1500f, 140L))
        assertEquals(
            TrackerAction.Fire(
                GestureAction.Run(SlotId.Edge(ScreenEdge.BOTTOM, SwipeZone.WHOLE, SwipeKind.SHORT), SwipeAction.Home),
                ScreenEdge.BOTTOM,
            ),
            fired,
        )
    }

    @Test fun `google assistant is offered on every slot while floating window stays on bottom far up`() {
        val farUpOffered = SwipeAction.offered(emptySet(), SwipeAction.None, farUpSlot)
        assertTrue(SwipeAction.FloatingWindow in farUpOffered)
        assertTrue(SwipeAction.GoogleAssistant in farUpOffered)

        val shortOffered = SwipeAction.offered(
            emptySet(),
            SwipeAction.None,
            SlotId.Edge(ScreenEdge.BOTTOM, SwipeZone.WHOLE, SwipeKind.SHORT),
        )
        assertFalse(SwipeAction.FloatingWindow in shortOffered)
        assertTrue(SwipeAction.GoogleAssistant in shortOffered)

        val leftOffered = SwipeAction.offered(
            emptySet(),
            SwipeAction.None,
            SlotId.Edge(ScreenEdge.LEFT, SwipeZone.WHOLE, SwipeKind.SHORT),
        )
        assertFalse(SwipeAction.FloatingWindow in leftOffered)
        assertTrue(SwipeAction.GoogleAssistant in leftOffered)

        val cornerOffered = SwipeAction.offered(
            emptySet(),
            SwipeAction.None,
            SlotId.Corner(BottomCorner.RIGHT),
        )
        assertTrue(SwipeAction.GoogleAssistant in cornerOffered)

        assertEquals(SwipeAction.FloatingWindow, SwipeAction.decode("floating_window"))
        assertEquals(SwipeAction.GoogleAssistant, SwipeAction.decode("google_assistant"))
    }
}
