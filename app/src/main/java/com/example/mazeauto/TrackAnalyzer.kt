package com.example.mazeauto

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/**
 * Checks the actual captured pixels in front of an arrowhead.
 * The arrow itself is behind its head; anything dark in the forward ray
 * indicates another maze stroke crossing the arrow's straight exit path.
 */
object TrackAnalyzer {

    /**
     * Tests the actual straight exit ray against every visible maze stroke.
     * Track artwork is drawn as thin outlined tubes, so connected-component
     * ownership is unreliable: the two tube edges may be separate components
     * and the arrowhead center may lie in white space. A ray mask test avoids
     * that failure mode.
     */
    fun findOpenArrows(
        arrows: List<DetectedArrow>,
        bitmap: Bitmap,
        bounds: MazeBoardBounds
    ): List<DetectedArrow> {
        if (bitmap.isRecycled || arrows.isEmpty() || bounds.width <= 0 || bounds.height <= 0) return emptyList()

        val pixels = IntArray(bounds.width * bounds.height)
        bitmap.getPixels(
            pixels, 0, bounds.width,
            bounds.left, bounds.top,
            bounds.width, bounds.height
        )

        // Use a binary mask of dark/colored track strokes. Red selected arrows
        // are included as obstacles as well as the normal navy strokes.
        val mask = BooleanArray(pixels.size)
        for (i in pixels.indices) {
            val color = pixels[i]
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val b = android.graphics.Color.blue(color)
            val luminance = (299 * r + 587 * g + 114 * b) / 1000
            mask[i] = luminance < 155 && (maxOf(r, g, b) < 205)
        }

        val scale = (bounds.width.toFloat() / 840f).coerceIn(0.65f, 2.4f)
        val step = 1f * scale
        val corridor = max(2, (2.5f * scale).toInt())
        val tipOffset = 0.38f * 36f * scale

        return arrows.filter { arrow ->
            val (dx, dy) = when (arrow.direction) {
                Direction.UP -> 0f to -1f
                Direction.RIGHT -> 1f to 0f
                Direction.DOWN -> 0f to 1f
                Direction.LEFT -> -1f to 0f
            }

            // DetectedArrow is the template center. The arrow tip is 38% of
            // template size toward its facing direction.
            val originX = arrow.x + dx * tipOffset
            val originY = arrow.y + dy * tipOffset
            val edgeDistance = when (arrow.direction) {
                Direction.UP -> originY - bounds.top
                Direction.DOWN -> bounds.bottom - originY
                Direction.LEFT -> originX - bounds.left
                Direction.RIGHT -> bounds.right - originX
            }

            var distance = 4f * scale
            var consecutiveHitSamples = 0
            var blocked = false
            while (distance < edgeDistance - 3f * scale && !blocked) {
                val cx = (originX + dx * distance).toInt() - bounds.left
                val cy = (originY + dy * distance).toInt() - bounds.top
                var darkHits = 0

                for (offset in -corridor..corridor) {
                    val x = if (dx == 0f) cx + offset else cx
                    val y = if (dy == 0f) cy + offset else cy
                    if (x !in 0 until bounds.width || y !in 0 until bounds.height) continue
                    if (mask[y * bounds.width + x]) darkHits++
                }

                // Require a small continuous stroke, not an isolated noisy pixel.
                consecutiveHitSamples = if (darkHits >= 2) consecutiveHitSamples + 1 else 0
                if (consecutiveHitSamples >= max(2, (2f * scale).toInt())) blocked = true
                distance += step
            }
            !blocked
        }
    }

    // Retained for the on-screen diagnostic solver. Autoplay uses the
    // pixel-ray test above instead of center-to-center alignment guesses.
    fun findDependencies(
        arrows: List<ArrowNode>,
        boardWidth: Int,
        boardHeight: Int
    ): List<ArrowDependency> {
        if (arrows.size < 2 || boardWidth <= 0 || boardHeight <= 0) return emptyList()
        val rowTolerance = (boardHeight.toFloat() / 120f).coerceIn(8f, 24f)
        val columnTolerance = (boardWidth.toFloat() / 120f).coerceIn(8f, 24f)
        val result = linkedSetOf<ArrowDependency>()

        for (arrow in arrows) {
            for (other in arrows) {
                if (arrow.id == other.id) continue
                val blocks = when (arrow.direction) {
                    Direction.RIGHT -> kotlin.math.abs(other.centerY - arrow.centerY) <= rowTolerance && other.centerX > arrow.centerX
                    Direction.LEFT -> kotlin.math.abs(other.centerY - arrow.centerY) <= rowTolerance && other.centerX < arrow.centerX
                    Direction.DOWN -> kotlin.math.abs(other.centerX - arrow.centerX) <= columnTolerance && other.centerY > arrow.centerY
                    Direction.UP -> kotlin.math.abs(other.centerX - arrow.centerX) <= columnTolerance && other.centerY < arrow.centerY
                }
                if (blocks) result.add(ArrowDependency(arrow.id, other.id))
            }
        }
        return result.toList()
    }
}
