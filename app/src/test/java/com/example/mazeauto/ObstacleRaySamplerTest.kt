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
}
