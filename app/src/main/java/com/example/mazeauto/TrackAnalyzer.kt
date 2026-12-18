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
            guide[i] = r in 185..250 && g in 185..250 &&
                b in 200..255 && b >= r + 3 && kotlin.math.abs(r - g) <= 22
        }

        val scale = (bounds.width.toFloat() / 840f).coerceIn(0.5f, 3f)
        val tipOffset = 13.68f * scale
        val startOffset = 20f * scale
        val step = max(1f, 1.5f * scale)
        val laneSearch = max(6, (14f * scale).toInt())
        val sampleHalfWidth = max(1, (2f * scale).toInt())
        val minimumEvidence = max(4, (5f * scale).toInt())
        val maxAllowedGap = max(5f * scale, 7f)

        fun hasGuide(x: Int, y: Int, dx: Float, dy: Float): Boolean {
            for (offset in -sampleHalfWidth..sampleHalfWidth) {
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
            val startScreenX = arrow.x + dx * tipOffset
            val startScreenY = arrow.y + dy * tipOffset
            val originX = startScreenX - bounds.left
            val originY = startScreenY - bounds.top
            val baseX = originX.toInt()
            val baseY = originY.toInt()
            val maxDistance = when (arrow.direction) {
                Direction.UP -> originY
                Direction.DOWN -> bounds.height - 1f - originY
                Direction.LEFT -> originX
                Direction.RIGHT -> bounds.width - 1f - originX
            }.coerceAtLeast(0f)

            // Select the guide lane immediately in front of this arrow.
            // Do not choose the lane with the most pixels over the entire ray:
            // that can jump to a neighboring parallel grid line and falsely
            // classify this arrow as clear/blocked.
            var bestOffset = 0
            var bestLocalHits = -1
            for (offset in -laneSearch..laneSearch) {
                var localHits = 0
                var distance = 2f * scale
                val localEnd = 14f * scale
                while (distance <= localEnd) {
                    val x = (baseX + dx * distance + if (dx == 0f) offset else 0).toInt()
                    val y = (baseY + dy * distance + if (dy == 0f) offset else 0).toInt()
                    if (hasGuide(x, y, dx, dy)) localHits++
                    distance += step
                }
                if (localHits > bestLocalHits) {
                    bestLocalHits = localHits
                    bestOffset = offset
                }
            }

            val laneX = baseX + if (dx == 0f) bestOffset else 0
            val laneY = baseY + if (dy == 0f) bestOffset else 0
            val uncertainEndX = bounds.left + laneX + dx * maxDistance
            val uncertainEndY = bounds.top + laneY + dy * maxDistance

            if (bestHits < minimumEvidence) {
                PathCheck(arrow, null, startScreenX, startScreenY, uncertainEndX, uncertainEndY)
            } else {
                var distance = startOffset
                var missingRun = 0f
                var missingStart: Float? = null
                var guideSamples = 0
                var blockedAt: Float? = null
                while (distance < maxDistance - 3f * scale && blockedAt == null) {
                    val x = (laneX + dx * distance).toInt()
                    val y = (laneY + dy * distance).toInt()
                    if (hasGuide(x, y, dx, dy)) {
                        guideSamples++
                        missingRun = 0f
                        missingStart = null
                    } else if (guideSamples > 0) {
                        if (missingStart == null) missingStart = distance
                        missingRun += step
                        if (missingRun >= maxAllowedGap) blockedAt = missingStart
                    }
                    distance += step
                }
                val clear = guideSamples >= minimumEvidence && blockedAt == null
                val endDistance = if (clear) maxDistance else (blockedAt ?: maxDistance)
                PathCheck(
                    arrow,
                    if (guideSamples < minimumEvidence) null else clear,
                    startScreenX,
                    startScreenY,
                    bounds.left + laneX + dx * endDistance,
                    bounds.top + laneY + dy * endDistance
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
