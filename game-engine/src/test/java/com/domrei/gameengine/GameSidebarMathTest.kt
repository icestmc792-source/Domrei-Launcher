package com.domrei.gameengine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameSidebarMathTest {
    @Test
    fun clampFractionAndResolutionScaleEnforceBounds() {
        assertEquals(0.08f, GameSidebarMath.clampFraction(-0.5f), 0.001f)
        assertEquals(0.92f, GameSidebarMath.clampFraction(1.4f), 0.001f)
        assertEquals(0.5f, GameSidebarMath.clampFraction(Float.NaN), 0.001f)

        assertEquals(25, GameSidebarMath.clampResolutionScale(10))
        assertEquals(75, GameSidebarMath.clampResolutionScale(75))
        assertEquals(150, GameSidebarMath.clampResolutionScale(150))
        assertEquals(200, GameSidebarMath.clampResolutionScale(250))
    }

    @Test
    fun nearestEdgeForPointSnapsToClosestEdge() {
        val (leftEdge, leftFrac) = GameSidebarMath.nearestEdgeForPoint(40f, 540f, 1920f, 1080f)
        assertEquals(GameSidebarEdge.LEFT, leftEdge)
        assertEquals(0.5f, leftFrac, 0.001f)

        val (rightEdge, rightFrac) = GameSidebarMath.nearestEdgeForPoint(1880f, 270f, 1920f, 1080f)
        assertEquals(GameSidebarEdge.RIGHT, rightEdge)
        assertEquals(0.25f, rightFrac, 0.001f)

        val (topEdge, topFrac) = GameSidebarMath.nearestEdgeForPoint(960f, 20f, 1920f, 1080f)
        assertEquals(GameSidebarEdge.TOP, topEdge)
        assertEquals(0.5f, topFrac, 0.001f)

        val (bottomEdge, bottomFrac) = GameSidebarMath.nearestEdgeForPoint(960f, 1060f, 1920f, 1080f)
        assertEquals(GameSidebarEdge.BOTTOM, bottomEdge)
        assertEquals(0.5f, bottomFrac, 0.001f)
    }

    @Test
    fun handleAndPanelCoordinatesStayInsideViewport() {
        val (hx, hy) = GameSidebarMath.computeHandleTopLeftPx(
            edge = GameSidebarEdge.RIGHT,
            edgeFraction = 0.5f,
            handleWidthPx = 46,
            handleHeightPx = 88,
            screenWidthPx = 1920,
            screenHeightPx = 1080,
        )
        assertEquals(1874, hx)
        assertEquals(496, hy)

        val (px, py) = GameSidebarMath.computePanelTopLeftPx(
            edge = GameSidebarEdge.LEFT,
            edgeFraction = 0.5f,
            panelWidthPx = 280,
            panelHeightPx = 200,
            screenWidthPx = 1920,
            screenHeightPx = 1080,
            edgeGapPx = 14,
            safeMarginPx = 10,
        )
        assertEquals(14, px)
        assertEquals(440, py)
    }

    @Test
    fun morphCornerRadiiAndOutwardSwipeMatchEditorToolbox() {
        assertArrayEquals(
            floatArrayOf(0f, 0f, 16f, 16f, 16f, 16f, 0f, 0f),
            GameSidebarMath.computeMorphCornerRadiiPx(GameSidebarEdge.LEFT, 0f, 16f),
            0.001f,
        )
        assertArrayEquals(
            floatArrayOf(16f, 16f, 0f, 0f, 0f, 0f, 16f, 16f),
            GameSidebarMath.computeMorphCornerRadiiPx(GameSidebarEdge.RIGHT, 0f, 16f),
            0.001f,
        )
        assertArrayEquals(
            floatArrayOf(0f, 0f, 0f, 0f, 16f, 16f, 16f, 16f),
            GameSidebarMath.computeMorphCornerRadiiPx(GameSidebarEdge.TOP, 0f, 16f),
            0.001f,
        )
        assertArrayEquals(
            floatArrayOf(16f, 16f, 16f, 16f, 0f, 0f, 0f, 0f),
            GameSidebarMath.computeMorphCornerRadiiPx(GameSidebarEdge.BOTTOM, 0f, 16f),
            0.001f,
        )

        assertEquals(15f, GameSidebarMath.lerp(10f, 20f, 0.5f), 0.001f)
        assertTrue(GameSidebarMath.isOutwardSwipe(GameSidebarEdge.LEFT, -25f, 0f, 20f))
        assertFalse(GameSidebarMath.isOutwardSwipe(GameSidebarEdge.LEFT, 25f, 0f, 20f))
        assertTrue(GameSidebarMath.isOutwardSwipe(GameSidebarEdge.BOTTOM, 0f, 25f, 20f))
    }

    @Test
    fun computeFpsCalculatesFramesPerSecondCleanly() {
        assertEquals(60, GameSidebarMath.computeFps(30, 500_000_000L))
        assertEquals(120, GameSidebarMath.computeFps(60, 500_000_000L))
        assertEquals(0, GameSidebarMath.computeFps(0, 500_000_000L))
        assertEquals(0, GameSidebarMath.computeFps(10, 0L))
    }

    @Test
    fun sidebarCategoriesIncludeDisplayThenControls() {
        assertEquals(
            listOf(GameSidebarCategory.DISPLAY, GameSidebarCategory.CONTROLS),
            GameSidebarCategory.entries,
        )
    }

    @Test
    fun animatedDropdownPanelHeightInterpolatesAndClampsWithinPanelBounds() {
        assertEquals(
            200,
            GameSidebarMath.computeAnimatedDropdownPanelHeightPx(
                collapsedPanelHeightPx = 200,
                expandedPanelHeightPx = 360,
                dropdownProgress = 0f,
                minHeightPx = 110,
                maxHeightPx = 420,
            ),
        )
        assertEquals(
            280,
            GameSidebarMath.computeAnimatedDropdownPanelHeightPx(
                collapsedPanelHeightPx = 200,
                expandedPanelHeightPx = 360,
                dropdownProgress = 0.5f,
                minHeightPx = 110,
                maxHeightPx = 420,
            ),
        )
        assertEquals(
            360,
            GameSidebarMath.computeAnimatedDropdownPanelHeightPx(
                collapsedPanelHeightPx = 200,
                expandedPanelHeightPx = 360,
                dropdownProgress = 1.15f,
                minHeightPx = 110,
                maxHeightPx = 420,
            ),
        )
        assertEquals(
            340,
            GameSidebarMath.computeAnimatedDropdownPanelHeightPx(
                collapsedPanelHeightPx = 200,
                expandedPanelHeightPx = 400,
                dropdownProgress = 1f,
                minHeightPx = 110,
                maxHeightPx = 340,
            ),
        )
    }

    @Test
    fun panelOpacityAlphaMatchesNinetyPercent() {
        assertEquals(230, GameSidebarMath.PANEL_OPACITY_ALPHA_90)
    }
}
