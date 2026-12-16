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

        // The game draws pale blue-gray guide lines behind the dark maze.
        // A guide line runs parallel to an arrow's travel direction. It is
        // continuous when the lane is clear and disappears where a dark
        // maze stroke covers it. Therefore inspect guide-line continuity,
        // rather than treating every dark pixel as an obstacle.
        val pixels = IntArray(bounds.width * bounds.height)
        bitmap.getPixels(pixels, 0, bounds.width, bounds.left, bounds.top, bounds.width, bounds.height)
        val guide = BooleanArray(pixels.size)
        for (i in pixels.indices) {
            val color = pixels[i]
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val b = android.graphics.Color.blue(color)
            guide[i] = r in 185..250 && g in 185..250 &&
                b in 200..255 && b >= r + 3 && kotlin.math.abs(r - g) <= 22
        }

        val scale = (bounds.width.toFloat() / 840f).coerceIn(0.5f, 3f)
        val tipOffset = 13.68f * scale
        val startOffset = 19f * scale
        val longitudinalStep = max(1f, 1.5f * scale)
        val laneSearch = max(5, (12f * scale).toInt())
        val sampleHalfWidth = max(1, (2f * scale).toInt())
        val brokenRunRequired = max(4f * scale, 5f)

        fun guideHits(x: Int, y: Int, dx: Float, dy: Float): Int {
            var hits = 0
            for (offset in -sampleHalfWidth..sampleHalfWidth) {
                val sx = if (dx == 0f) x + offset else x
                val sy = if (dy == 0f) y + offset else y
                if (sx in 0 until bounds.width && sy in 0 until bounds.height &&
                    guide[sy * bounds.width + sx]) hits++
            }
            return hits
        }

        return arrows.filter { arrow ->
            val (dx, dy) = when (arrow.direction) {
                Direction.UP -> 0f to -1f
                Direction.RIGHT -> 1f to 0f
                Direction.DOWN -> 0f to 1f
                Direction.LEFT -> -1f to 0f
            }

            val originX = arrow.x + dx * tipOffset
            val originY = arrow.y + dy * tipOffset
            val localX = (originX - bounds.left).toInt()
            val localY = (originY - bounds.top).toInt()

            // Find the guide line nearest the arrow's centerline. Lock onto
            // this one line so a neighboring grid row/column cannot hide a gap.
            var laneOffset = 0
            var bestLaneHits = -1
            for (offset in -laneSearch..laneSearch) {
                val x = if (dx == 0f) localX + offset else localX
                val y = if (dy == 0f) localY + offset else localY
                val hits = guideHits(x, y, dx, dy)
                if (hits > bestLaneHits) {
                    bestLaneHits = hits
                    laneOffset = offset
                }
            }
            if (bestLaneHits <= 0) {
                // No reliable guide line beside this arrow: fail closed.
                false
            } else {
                val laneX = if (dx == 0f) localX + laneOffset else localX
                val laneY = if (dy == 0f) localY + laneOffset else localY
                val maxDistance = when (arrow.direction) {
                    Direction.UP -> laneY.toFloat()
                    Direction.DOWN -> (bounds.height - 1 - laneY).toFloat()
                    Direction.LEFT -> laneX.toFloat()
                    Direction.RIGHT -> (bounds.width - 1 - laneX).toFloat()
                }.coerceAtLeast(0f)

                var distance = startOffset
                var brokenDistance = 0f
                var blocked = false
                var sawGuideAfterArrow = false
                while (distance < maxDistance - 3f * scale && !blocked) {
                    val x = (laneX + dx * distance).toInt()
                    val y = (laneY + dy * distance).toInt()
                    val hits = guideHits(x, y, dx, dy)
                    if (hits > 0) {
                        sawGuideAfterArrow = true
                        brokenDistance = 0f
                    } else if (sawGuideAfterArrow) {
                        brokenDistance += longitudinalStep
                        if (brokenDistance >= brokenRunRequired) blocked = true
                    }
                    distance += longitudinalStep
                }
                sawGuideAfterArrow && !blocked
            }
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
