package com.example.mazeauto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ObstacleRaySamplerTest {

    @Test
    fun detectsSinglePixelDiagonalWallCrossingHorizontalExitRay() {
        val width = 100
        val height = 100
        val mask = BooleanArray(width * height)
        // A diagonal wall can contribute only one dark pixel to a sampled
        // horizontal cross-section. It must still block the exit.
        mask[51 * width + 50] = true

        assertTrue(
            ObstacleRaySampler.hasDarkStroke(
                mask, width, height, 50, 50, 1f, 0f, 8
            )
        )
    }

    @Test
    fun detectsSinglePixelWallCrossingVerticalExitRay() {
        val width = 100
        val height = 100
        val mask = BooleanArray(width * height)
        mask[50 * width + 49] = true

        assertTrue(
            ObstacleRaySampler.hasDarkStroke(
                mask, width, height, 50, 50, 0f, 1f, 8
            )
        )
    }

    @Test
    fun ignoresDarkPixelOutsideSamplingLane() {
        val width = 100
        val height = 100
        val mask = BooleanArray(width * height)
        mask[70 * width + 50] = true

        assertFalse(
            ObstacleRaySampler.hasDarkStroke(
                mask, width, height, 50, 50, 1f, 0f, 8
            )
        )
    }

    @Test
    fun treatsInvalidMaskAsBlocked() {
        assertTrue(
            ObstacleRaySampler.hasDarkStroke(
                BooleanArray(10), 100, 100, 50, 50, 1f, 0f, 8
            )
        )
    }

    @Test
    fun rejectsZeroLengthRayInsteadOfMarkingItClear() {
        assertFalse(
            TrackAnalyzer.isRayObservable(
                localX = 50f, localY = 99f, maxDistance = 0f,
                width = 100, height = 100, minimumDistance = 8f
            )
        )
    }

    @Test
    fun rejectsRayTooShortToInspect() {
        assertFalse(
            TrackAnalyzer.isRayObservable(
                localX = 50f, localY = 95f, maxDistance = 4f,
                width = 100, height = 100, minimumDistance = 8f
            )
        )
    }

    @Test
    fun rejectsArrowTipOutsideBoard() {
        assertFalse(
            TrackAnalyzer.isRayObservable(
                localX = 50f, localY = 101f, maxDistance = 0f,
                width = 100, height = 100, minimumDistance = 8f
            )
        )
    }

    @Test
    fun acceptsRayWithEnoughObservableDistance() {
        assertTrue(
            TrackAnalyzer.isRayObservable(
                localX = 50f, localY = 50f, maxDistance = 40f,
                width = 100, height = 100, minimumDistance = 8f
            )
        )
    }

}
