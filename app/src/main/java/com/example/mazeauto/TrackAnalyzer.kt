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
    data class PathCheck(
        val arrow: DetectedArrow,
        val clear: Boolean?,
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float
    )

    /**
     * Analyze each arrow's forward guide lane once. The returned coordinates
     * are used both for the diagnostic overlay and the autoplay decision, so
     * the colored line and the click decision cannot disagree.
     */
    fun analyzePaths(
        arrows: List<DetectedArrow>,
        bitmap: Bitmap,
        bounds: MazeBoardBounds
    ): List<PathCheck> {
        if (bitmap.isRecycled || arrows.isEmpty() || bounds.width <= 0 || bounds.height <= 0) return emptyList()

        val pixels = IntArray(bounds.width * bounds.height)
        bitmap.getPixels(pixels, 0, bounds.width, bounds.left, bounds.top, bounds.width, bounds.height)
        val guide = BooleanArray(pixels.size)
        for (i in pixels.indices) {
            val color = pixels[i]
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val b = android.graphics.Color.blue(color)
            // The only reference is the pale lavender grid produced by the
            // game's # control. Do not synthesize or infer a second grid.
            guide[i] = r in 185..250 && g in 185..250 &&
                b in 200..255 && b >= r + 3 && kotlin.math.abs(r - g) <= 22
        }

        val scale = (bounds.width.toFloat() / 840f).coerceIn(0.5f, 3f)
        val tipOffset = 13.68f * scale
        val startOffset = 3f * scale
        val step = max(1f, 1.25f * scale)
        val halfWidth = max(2, (3f * scale).toInt())
        val minEvidence = max(5, (7f * scale).toInt())
        val maxGap = max(4f * scale, 6f)

        fun gridAt(x: Int, y: Int, dx: Float, dy: Float): Boolean {
            // Sample only across the thickness of the same grid line.
            // Never slide sideways to a neighboring parallel grid line.
            for (offset in -halfWidth..halfWidth) {
                val sx = if (dx == 0f) x + offset else x
                val sy = if (dy == 0f) y + offset else y
                if (sx in 0 until bounds.width && sy in 0 until bounds.height &&
                    guide[sy * bounds.width + sx]) return true
            }
            return false
        }

        return arrows.map { arrow ->
            val (dx, dy) = when (arrow.direction) {
                Direction.UP -> 0f to -1f
                Direction.RIGHT -> 1f to 0f
                Direction.DOWN -> 0f to 1f
                Direction.LEFT -> -1f to 0f
            }

            val startX = arrow.x + dx * tipOffset
            val startY = arrow.y + dy * tipOffset
            val localX = startX - bounds.left
            val localY = startY - bounds.top
            val x0 = localX.toInt()
            val y0 = localY.toInt()
            val maxDistance = when (arrow.direction) {
                Direction.UP -> localY
                Direction.DOWN -> bounds.height - 1f - localY
                Direction.LEFT -> localX
                Direction.RIGHT -> bounds.width - 1f - localX
            }.coerceAtLeast(0f)

            // Confirm the # grid line immediately in front of the arrow tip.
            // If it is absent, the result is UNKNOWN rather than guessing.
            var initialHits = 0
            var d = startOffset
            while (d <= startOffset + 12f * scale && d < maxDistance) {
                val x = (x0 + dx * d).toInt()
                val y = (y0 + dy * d).toInt()
                if (gridAt(x, y, dx, dy)) initialHits++
                d += step
            }

            if (initialHits < minEvidence) {
                PathCheck(arrow, null, startX, startY, startX, startY)
            } else {
                var seenGrid = 0
                var missingRun = 0f
                var gapStart: Float? = null
                var blockedAt: Float? = null
                d = startOffset
                while (d < maxDistance && blockedAt == null) {
                    val x = (x0 + dx * d).toInt()
                    val y = (y0 + dy * d).toInt()
                    if (gridAt(x, y, dx, dy)) {
                        seenGrid++
                        missingRun = 0f
                        gapStart = null
                    } else if (seenGrid > 0) {
                        if (gapStart == null) gapStart = d
                        missingRun += step
                        if (missingRun >= maxGap) blockedAt = gapStart
                    }
                    d += step
                }

                val clear = seenGrid >= minEvidence && blockedAt == null &&
                    d >= maxDistance
                val result = when {
                    blockedAt != null -> false
                    clear -> true
                    else -> null
                }
                val endDistance = blockedAt ?: maxDistance
                PathCheck(
                    arrow,
                    result,
                    startX,
                    startY,
                    bounds.left + x0 + dx * endDistance,
                    bounds.top + y0 + dy * endDistance
                )
            }
        }
    }

    fun findOpenArrows(
        arrows: List<DetectedArrow>,
        bitmap: Bitmap,
        bounds: MazeBoardBounds
    ): List<DetectedArrow> = analyzePaths(arrows, bitmap, bounds)
        .filter { it.clear == true }
        .map { it.arrow }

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
