package com.vijayyaso.navgesture.shizuku

import com.vijayyaso.navgesture.shizuku.FloatingWindowBounds.RectPx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FloatingWindowBoundsTest {

    @Test
    fun portraitScreenPortraitAppUsesExactFiveToEightRatio() {
        // 1080x2400 -> FW=1058, FH=1692 (1058 * 8 / 5), L=11, TOP=354
        assertEquals(
            RectPx(left = 11, top = 354, right = 1069, bottom = 2046),
            FloatingWindowBounds.compute(1080, 2400, landscapeOnlyApp = false),
        )
    }

    @Test
    fun landscapeScreenPortraitAppLeavesVerticalMarginAndKeepsRatio() {
        // 2400x1080 -> maxH=1080*88/100=950, FW=950*5/8=593, L=903, TOP=65
        assertEquals(
            RectPx(left = 903, top = 65, right = 1496, bottom = 1015),
            FloatingWindowBounds.compute(2400, 1080, landscapeOnlyApp = false),
        )
    }

    @Test
    fun landscapeOnlyAppRetainsEightToFiveRatioOnPortraitScreen() {
        // 1080x2400 -> FW=1058, FH=1058*5/8=661, L=11, TOP=869
        assertEquals(
            RectPx(left = 11, top = 869, right = 1069, bottom = 1530),
            FloatingWindowBounds.compute(1080, 2400, landscapeOnlyApp = true),
        )
    }

    @Test
    fun landscapeOnlyAppRetainsEightToFiveRatioOnLandscapeScreen() {
        // 2400x1080 -> clamped to maxH=950, FW=950*8/5=1520, L=440, TOP=65
        assertEquals(
            RectPx(left = 440, top = 65, right = 1960, bottom = 1015),
            FloatingWindowBounds.compute(2400, 1080, landscapeOnlyApp = true),
        )
    }

    @Test
    fun findTaskIdMatchesFirstPackageAndStopsWithoutPrefixCollision() {
        val lines = sequenceOf(
            "  Task{aaa #12 type=standard A=10100:com.whatsapp.w4b U=0 visible=true}",
            "    realActivity=com.whatsapp.w4b/.Main",
            "  Task{bbb #277 type=standard A=10200:com.whatsapp U=0 visible=true mode=freeform}",
            "    realActivity=com.whatsapp/.Main",
            "  Task{ccc #999 type=standard A=10200:com.whatsapp U=0 visible=false}",
        )
        assertEquals(277, FloatingWindowBounds.findTaskId(lines, "com.whatsapp"))
        assertNull(FloatingWindowBounds.findTaskId(lines, "com.openai.chatgpt"))
    }

    @Test
    fun findFreeformTaskIdSkipsFullscreenTasks() {
        val lines = sequenceOf(
            "  Task{aaa #41 type=standard A=10200:com.whatsapp U=0 visible=true mode=fullscreen}",
            "    realActivity=com.whatsapp/.Main",
            "  Task{bbb #85 type=standard A=10200:com.whatsapp U=0 visible=true mode=freeform}",
            "    realActivity=com.whatsapp/.Main",
        )
        assertEquals(85, FloatingWindowBounds.findFreeformTaskId(lines, "com.whatsapp"))

        val fullscreenOnly = sequenceOf(
            "  Task{aaa #41 type=standard A=10200:com.supercell.clashofclans U=0 visible=true mode=fullscreen}",
            "    realActivity=com.supercell.clashofclans/.GameApp",
        )
        assertNull(FloatingWindowBounds.findFreeformTaskId(fullscreenOnly, "com.supercell.clashofclans"))
    }
}
