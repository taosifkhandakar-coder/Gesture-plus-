package com.vijayyaso.navgesture.recents

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TiltStackPhysicsTest {

    @Test fun `center card is full scale, flat, bright, and on top`() {
        val center = TiltStackPhysics.cardTransform(delta = 0f, isLandscape = false)
        assertEquals(0f, center.offsetXFraction, 0.0001f)
        assertEquals(1f, center.scale, 0.0001f)
        assertEquals(0f, center.rotationYDeg, 0.0001f)
        assertEquals(1f, center.brightness, 0.0001f)
        assertEquals(1f, center.alpha, 0.0001f)
        assertEquals(1f, center.depth, 0.0001f)
        assertTrue(center.visible)
    }

    @Test fun `neighboring cards tilt, shrink, dim, and overlap progressively behind center`() {
        val firstRight = TiltStackPhysics.cardTransform(delta = 1f, isLandscape = false)
        val secondRight = TiltStackPhysics.cardTransform(delta = 2f, isLandscape = false)
        assertTrue(firstRight.offsetXFraction > 0f)
        assertTrue(secondRight.offsetXFraction > firstRight.offsetXFraction)
        // Nonlinear overlap: gap from card 1 to card 2 is tighter than center to card 1.
        assertTrue((secondRight.offsetXFraction - firstRight.offsetXFraction) < firstRight.offsetXFraction)
        assertTrue(firstRight.scale < 1f && secondRight.scale < firstRight.scale)
        assertTrue(firstRight.brightness < 1f && secondRight.brightness < firstRight.brightness)
        assertTrue(firstRight.depth > secondRight.depth)
        assertTrue(firstRight.rotationYDeg < 0f)
        val firstLeft = TiltStackPhysics.cardTransform(delta = -1f, isLandscape = false)
        assertTrue(firstLeft.rotationYDeg > 0f)
    }

    @Test fun `five cards remain clearly visible simultaneously across screen width`() {
        val deltas = listOf(-2f, -1f, 0f, 1f, 2f)
        val transforms = deltas.map { TiltStackPhysics.cardTransform(it, isLandscape = false) }
        assertTrue("All 5 cards must be visible", transforms.all { it.visible && it.alpha >= 0.85f })
        // Outer ±2 cards stay inside half-screen offset so both peeking sides show simultaneously.
        assertTrue(abs(transforms.first().offsetXFraction) < 0.40f)
        assertTrue(abs(transforms.last().offsetXFraction) < 0.40f)
        // Strict symmetry around center.
        assertEquals(-transforms[0].offsetXFraction, transforms[4].offsetXFraction, 0.0001f)
        assertEquals(-transforms[1].offsetXFraction, transforms[3].offsetXFraction, 0.0001f)
    }

    @Test fun `fast fling travels noticeably further than slow swipe and settles to idle`() {
        val maxIdx = 14
        val slowState = TiltStackPhysics.MotionState()
        TiltStackPhysics.startFling(slowState, position = 0f, velocityCardsPerSec = 1.2f, maxIndex = maxIdx)
        repeat(180) { TiltStackPhysics.step(slowState, 1f / 60f, maxIdx) }

        val fastState = TiltStackPhysics.MotionState()
        TiltStackPhysics.startFling(fastState, position = 0f, velocityCardsPerSec = 14f, maxIndex = maxIdx)
        repeat(240) { TiltStackPhysics.step(fastState, 1f / 60f, maxIdx) }

        assertEquals(TiltStackPhysics.Phase.IDLE, slowState.phase)
        assertEquals(TiltStackPhysics.Phase.IDLE, fastState.phase)
        assertTrue(
            "expected fast fling (${fastState.position}) > slow swipe (${slowState.position})",
            fastState.position > slowState.position + 3f,
        )
    }

    @Test fun `overscroll applies rubber band resistance beyond bounds`() {
        val pulledStart = TiltStackPhysics.applyOverscroll(-1.0f, maxIndex = 5)
        assertTrue(pulledStart < 0f && pulledStart > -0.5f)
        val pulledEnd = TiltStackPhysics.applyOverscroll(6.0f, maxIndex = 5)
        assertTrue(pulledEnd > 5f && pulledEnd < 5.5f)
    }

    @Test fun `dismiss threshold combines distance and upward velocity`() {
        assertTrue(TiltStackPhysics.shouldDismiss(dragUpFraction = 0.22f, velocityUpPerSec = 0f))
        assertTrue(TiltStackPhysics.shouldDismiss(dragUpFraction = 0.10f, velocityUpPerSec = 1.5f))
        assertFalse(TiltStackPhysics.shouldDismiss(dragUpFraction = 0.06f, velocityUpPerSec = 0.2f))
    }

    @Test fun `lock toggle threshold responds to deliberate pull or downward flick`() {
        assertTrue(TiltStackPhysics.shouldToggleLock(dragDownFraction = 0.12f, velocityDownPerSec = 0f))
        assertTrue(TiltStackPhysics.shouldToggleLock(dragDownFraction = 0.06f, velocityDownPerSec = 1.0f))
        assertFalse(TiltStackPhysics.shouldToggleLock(dragDownFraction = 0.04f, velocityDownPerSec = 0.2f))
        assertFalse(TiltStackPhysics.shouldToggleLock(dragDownFraction = 0.08f, velocityDownPerSec = 0.5f))
    }

    @Test fun `extreme fling stays bounded within valid range`() {
        val state = TiltStackPhysics.MotionState()
        TiltStackPhysics.startFling(state, position = 1f, velocityCardsPerSec = 99f, maxIndex = 4)
        var guard = 0
        while (TiltStackPhysics.step(state, 1f / 60f, 4) && guard < 400) {
            guard++
        }
        assertEquals(TiltStackPhysics.Phase.IDLE, state.phase)
        assertTrue(abs(state.position - 4f) < 0.01f)
    }
}
