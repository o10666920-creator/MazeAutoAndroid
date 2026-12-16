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

    fun isPathClear(
        arrow: DetectedArrow,
        bitmap: Bitmap,
        bounds: MazeBoardBounds
    ): Boolean {
        if (bitmap.isRecycled || bounds.width <= 0 || bounds.height <= 0) {
            return false
        }

        val scale = (bounds.width.toFloat() / 840f).coerceIn(0.65f, 2.4f)
        // DetectedArrow is the center of the matched arrow template. Start
        // just beyond the template's forward arrowhead tip.
        val startOffset = 17f * scale
        val step = max(2, (2f * scale).toInt())
        val halfCorridor = max(2, (4f * scale).toInt())

        val (dx, dy) = when (arrow.direction) {
            Direction.UP -> 0f to -1f
            Direction.RIGHT -> 1f to 0f
            Direction.DOWN -> 0f to 1f
            Direction.LEFT -> -1f to 0f
        }

        var distance = startOffset
        val maxDistance = when (arrow.direction) {
            Direction.UP -> arrow.y - bounds.top
            Direction.DOWN -> bounds.bottom - arrow.y
            Direction.LEFT -> arrow.x - bounds.left
            Direction.RIGHT -> bounds.right - arrow.x
        }

        while (distance < maxDistance) {
            val cx = (arrow.x + dx * distance).toInt()
            val cy = (arrow.y + dy * distance).toInt()

            for (side in -halfCorridor..halfCorridor step max(1, halfCorridor / 2)) {
                val x = if (dx == 0f) cx + side else cx
                val y = if (dy == 0f) cy + side else cy

                if (x < bounds.left || x >= bounds.right ||
                    y < bounds.top || y >= bounds.bottom ||
                    x < 0 || x >= bitmap.width ||
                    y < 0 || y >= bitmap.height) continue

                val color = bitmap.getPixel(x, y)
                val red = (color shr 16) and 0xFF
                val green = (color shr 8) and 0xFF
                val blue = color and 0xFF

                // The maze strokes are near-black on a white background.
                if (red < 90 && green < 90 && blue < 120) {
                    return false
                }
            }
            distance += step
        }
        return true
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
