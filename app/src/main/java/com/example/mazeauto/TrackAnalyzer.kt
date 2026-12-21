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

        // The game grid is only a visual guide. It is not the obstacle map.
        // A dark maze stroke in front of an arrowhead is the actual blocker.
        val darkInk = BooleanArray(pixels.size)
        for (i in pixels.indices) {
            val color = pixels[i]
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val b = android.graphics.Color.blue(color)
            // Include anti-aliased edges and softened dark-navy strokes. Use a
            // conservative color threshold so faint/anti-aliased obstacle edges
            // cannot silently turn a blocked exit into a clear one.
            darkInk[i] = r < 165 && g < 165 && b < 190
        }

        val scale = (bounds.width.toFloat() / 840f).coerceIn(0.5f, 3f)
        // DetectedArrow coordinates are the center of the triangular head.
        // Begin just beyond its tip, then scan the straight exit lane to edge.
        val tipOffset = 17f * scale
        // Start beyond the triangular head and scan densely to the board edge.
        // The maze walls are outlined tubes, so a cross-section may contain
        // two separated dark edges rather than a solid run of pixels.
        val step = max(0.5f, 0.5f * scale)
        // Sample a wider perpendicular lane. One dark pixel is sufficient:
        // thin/diagonal obstacle edges and slight head-center offsets must
        // still block the exit. This intentionally prefers false-blocked
        // candidates over unsafe false-clear clicks.
        val halfWidth = max(10, (16f * scale).toInt())

        fun hasDarkStroke(x: Int, y: Int, dx: Float, dy: Float): Boolean =
            ObstacleRaySampler.hasDarkStroke(
                darkInk, bounds.width, bounds.height, x, y, dx, dy, halfWidth
            )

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
            val maxDistance = when (arrow.direction) {
                Direction.UP -> localY
                Direction.DOWN -> bounds.height - 1f - localY
                Direction.LEFT -> localX
                Direction.RIGHT -> bounds.width - 1f - localX
            }.coerceAtLeast(0f)

            // If the arrow tip is already outside the detected board, or
            // there is only a tiny fragment of ray left, we have not actually
            // inspected an exit lane. Treat it as unknown/blocked, never clear.
            // This prevents maxDistance == 0 from becoming a false-safe path.
            val minimumObservableDistance = max(8f * scale, step * 4f)
            val rayObservable = isRayObservable(
                localX, localY, maxDistance, bounds.width, bounds.height,
                minimumObservableDistance
            )

            var blockedAt: Float? = null
            var d = 1f * scale
            // A wall may cross the exit lane at only one narrow point.
            // Evaluate each cross-section independently; do not require
            // consecutive hits along the ray, which misses diagonal walls.
            while (rayObservable && d < maxDistance && blockedAt == null) {
                val x = (localX + dx * d).toInt()
                val y = (localY + dy * d).toInt()
                if (hasDarkStroke(x, y, dx, dy)) blockedAt = d
                d += step
            }

            val endDistance = blockedAt ?: if (rayObservable) maxDistance else 0f
            PathCheck(
                arrow = arrow,
                clear = rayObservable && blockedAt == null,
                startX = startX,
                startY = startY,
                endX = bounds.left + localX + dx * endDistance,
                endY = bounds.top + localY + dy * endDistance
            )
        }
    }

    internal fun isRayObservable(
        localX: Float,
        localY: Float,
        maxDistance: Float,
        width: Int,
        height: Int,
        minimumDistance: Float
    ): Boolean = width > 0 && height > 0 &&
        localX >= 0f && localX < width &&
        localY >= 0f && localY < height &&
        maxDistance.isFinite() && maxDistance >= minimumDistance && minimumDistance > 0f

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

/** Conservative cross-section sampler for a straight arrow exit ray. */
internal object ObstacleRaySampler {
    fun hasDarkStroke(
        darkInk: BooleanArray,
        width: Int,
        height: Int,
        x: Int,
        y: Int,
        dx: Float,
        dy: Float,
        halfWidth: Int
    ): Boolean {
        if (width <= 0 || height <= 0 || darkInk.size < width * height) return true
        for (offset in -halfWidth..halfWidth) {
            val sx = if (dx == 0f) x + offset else x
            val sy = if (dy == 0f) y + offset else y
            if (sx in 0 until width && sy in 0 until height && darkInk[sy * width + sx]) {
                return true
            }
        }
        return false
    }
}

/**
 * Autoplay may select only a positively verified path. Unknown and blocked
 * paths are never eligible, regardless of solver ordering or confidence.
 */
object AutoPlayCandidateSelector {
    fun select(
        checks: List<TrackAnalyzer.PathCheck>,
        minimumConfidence: Double = 0.58
    ): TrackAnalyzer.PathCheck? = checks
        .asSequence()
        .filter { it.clear == true && it.arrow.confidence >= minimumConfidence }
        .maxByOrNull { it.arrow.confidence }
}
