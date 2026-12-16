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

        // Read only the maze crop. Pale gray/purple # guide lines are
        // deliberately excluded; dark navy maze strokes remain obstacles.
        val pixels = IntArray(bounds.width * bounds.height)
        bitmap.getPixels(pixels, 0, bounds.width, bounds.left, bounds.top, bounds.width, bounds.height)
        val mask = BooleanArray(pixels.size)
        for (i in pixels.indices) {
            val color = pixels[i]
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val bl = android.graphics.Color.blue(color)
            val maxChannel = maxOf(r, g, bl)
            val minChannel = minOf(r, g, bl)
            val luminance = (299 * r + 587 * g + 114 * bl) / 1000
            val darkMazeInk = luminance < 105 && maxChannel < 145
            // The game may color a selected/blocked arrow red. Treat red
            // strokes as obstacles too, but never classify the pale grid as ink.
            val redMazeInk = r > 125 && r > g * 1.35 && r > bl * 1.25 && minChannel < 150
            mask[i] = darkMazeInk || redMazeInk
        }

        val scaleX = bounds.width.toFloat() / 840f
        val scaleY = bounds.height.toFloat() / 840f
        val scale = ((scaleX + scaleY) * 0.5f).coerceIn(0.5f, 3f)
        val templateSize = 36f * scale
        val tipOffset = templateSize * 0.38f
        val step = max(1f, scale)
        val corridor = max(2, (2.5f * scale).toInt())
        val requiredRun = max(2, (2f * scale).toInt())

        return arrows.filter { arrow ->
            val (dx, dy) = when (arrow.direction) {
                Direction.UP -> 0f to -1f
                Direction.RIGHT -> 1f to 0f
                Direction.DOWN -> 0f to 1f
                Direction.LEFT -> -1f to 0f
            }

            // ArrowVision stores template center, not its point. Start just
            // beyond the real arrow tip so the arrowhead cannot block itself.
            val originX = arrow.x + dx * tipOffset
            val originY = arrow.y + dy * tipOffset
            val maxDistance = when (arrow.direction) {
                Direction.UP -> originY - bounds.top
                Direction.DOWN -> bounds.bottom - originY
                Direction.LEFT -> originX - bounds.left
                Direction.RIGHT -> bounds.right - originX
            }.coerceAtLeast(0f)

            var distance = 3f * scale
            var consecutiveHits = 0
            var blocked = false
            while (distance < maxDistance - 3f * scale && !blocked) {
                val px = (originX + dx * distance).toInt() - bounds.left
                val py = (originY + dy * distance).toInt() - bounds.top
                var inkAcrossRay = 0
                var validAcrossRay = 0

                for (offset in -corridor..corridor) {
                    val x = if (dx == 0f) px + offset else px
                    val y = if (dy == 0f) py + offset else py
                    if (x !in 0 until bounds.width || y !in 0 until bounds.height) continue
                    validAcrossRay++
                    if (mask[y * bounds.width + x]) inkAcrossRay++
                }

                // A true stroke occupies several adjacent pixels and persists
                // for multiple samples along the travel direction. Isolated
                // antialiasing/noise does not count as a blocking line.
                val hit = validAcrossRay > 0 && inkAcrossRay >= max(2, validAcrossRay / 3)
                consecutiveHits = if (hit) consecutiveHits + 1 else 0
                if (consecutiveHits >= requiredRun) blocked = true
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
