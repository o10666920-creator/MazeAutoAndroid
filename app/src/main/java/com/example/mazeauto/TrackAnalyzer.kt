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
     * Label connected dark strokes once. Only components that contain a
     * detected arrowhead can block another arrow; maze borders and UI lines
     * are ignored. This avoids treating every dark pixel as an obstacle.
     */
    fun findOpenArrows(
        arrows: List<DetectedArrow>,
        bitmap: Bitmap,
        bounds: MazeBoardBounds
    ): List<DetectedArrow> {
        if (bitmap.isRecycled || arrows.isEmpty() || bounds.width <= 0 || bounds.height <= 0) return emptyList()
        val rgba = org.opencv.core.Mat()
        val gray = org.opencv.core.Mat()
        val binary = org.opencv.core.Mat()
        val labels = org.opencv.core.Mat()
        try {
            org.opencv.android.Utils.bitmapToMat(bitmap, rgba)
            val roi = rgba.submat(org.opencv.core.Rect(bounds.left, bounds.top, bounds.width, bounds.height))
            try {
                org.opencv.imgproc.Imgproc.cvtColor(roi, gray, org.opencv.imgproc.Imgproc.COLOR_RGBA2GRAY)
            } finally { roi.release() }
            org.opencv.imgproc.Imgproc.threshold(gray, binary, 125.0, 255.0, org.opencv.imgproc.Imgproc.THRESH_BINARY_INV)
            org.opencv.imgproc.Imgproc.connectedComponents(binary, labels, 8, org.opencv.core.CvType.CV_32S)

            val componentByArrow = arrows.associateWith { arrow ->
                var bestLabel = 0
                var bestDistance = Int.MAX_VALUE
                val cx = arrow.x.toInt() - bounds.left
                val cy = arrow.y.toInt() - bounds.top
                for (radius in 0..12) {
                    for (dy in -radius..radius) for (dx in -radius..radius) {
                        if (kotlin.math.abs(dx) != radius && kotlin.math.abs(dy) != radius) continue
                        val x = cx + dx
                        val y = cy + dy
                        if (x !in 0 until labels.cols() || y !in 0 until labels.rows()) continue
                        val label = labels.get(y, x)?.get(0)?.toInt() ?: 0
                        if (label > 0) {
                            val distance = dx * dx + dy * dy
                            if (distance < bestDistance) { bestDistance = distance; bestLabel = label }
                        }
                    }
                    if (bestLabel > 0) break
                }
                bestLabel
            }
            val arrowComponents = componentByArrow.values.filter { it > 0 }.toSet()
            if (arrowComponents.isEmpty()) return emptyList()
            val scale = (bounds.width.toFloat() / 840f).coerceIn(0.65f, 2.4f)
            return arrows.filter { arrow ->
                val own = componentByArrow[arrow] ?: 0
                if (own <= 0) return@filter false
                val (dx, dy) = when (arrow.direction) {
                    Direction.UP -> 0f to -1f
                    Direction.RIGHT -> 1f to 0f
                    Direction.DOWN -> 0f to 1f
                    Direction.LEFT -> -1f to 0f
                }
                val maxDistance = when (arrow.direction) {
                    Direction.UP -> arrow.y - bounds.top
                    Direction.DOWN -> bounds.bottom - arrow.y
                    Direction.LEFT -> arrow.x - bounds.left
                    Direction.RIGHT -> bounds.right - arrow.x
                }
                var distance = 18f * scale
                var blocked = false
                while (distance < maxDistance && !blocked) {
                    val x = (arrow.x + dx * distance).toInt() - bounds.left
                    val y = (arrow.y + dy * distance).toInt() - bounds.top
                    if (x in 0 until labels.cols() && y in 0 until labels.rows()) {
                        for (side in -3..3) {
                            val sx = if (dx == 0f) x + side else x
                            val sy = if (dy == 0f) y + side else y
                            if (sx !in 0 until labels.cols() || sy !in 0 until labels.rows()) continue
                            val label = labels.get(sy, sx)?.get(0)?.toInt() ?: 0
                            if (label > 0 && label != own && label in arrowComponents) { blocked = true; break }
                        }
                    }
                    distance += max(1, (2f * scale).toInt())
                }
                !blocked
            }
        } finally {
            rgba.release(); gray.release(); binary.release(); labels.release()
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
