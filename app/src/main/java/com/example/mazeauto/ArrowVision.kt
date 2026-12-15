package com.example.mazeauto

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.*

data class DetectedArrow(
    val x: Float,
    val y: Float,
    val direction: Direction,
    val confidence: Double
)

/**
 * Experimental arrowhead detector for this game's dark navy arrow glyphs.
 *
 * It detects triangular arrowheads as contours and estimates their pointing
 * direction from the triangle tip vs. the base midpoint. It intentionally does
 * not infer curved-track connectivity: that needs a validated centerline graph.
 */
class ArrowVision {
    fun detect(bitmap: Bitmap, board: Rect): List<DetectedArrow> {
        val rgba = Mat()
        Utils.bitmapToMat(bitmap, rgba)
        val crop = Mat(rgba, board)
        val gray = Mat()
        Imgproc.cvtColor(crop, gray, Imgproc.COLOR_RGBA2GRAY)
        val binary = Mat()
        Imgproc.threshold(gray, binary, 90.0, 255.0, Imgproc.THRESH_BINARY_INV)
        val contours = ArrayList<MatOfPoint>()
        Imgproc.findContours(binary, contours, Mat(), Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)

        val result = mutableListOf<DetectedArrow>()
        for (contour in contours) {
            val area = Imgproc.contourArea(contour)
            if (area < 18.0 || area > 950.0) continue
            val points = contour.toArray()
            if (points.size !in 3..12) continue
            val approx = MatOfPoint2f()
            Imgproc.approxPolyDP(MatOfPoint2f(*points), approx,
                Imgproc.arcLength(MatOfPoint2f(*points), true) * 0.12, true)
            val poly = approx.toArray()
            if (poly.size != 3) continue

            // Triangle tip is the vertex farthest from the midpoint of the other two.
            var tipIndex = -1
            var best = -1.0
            for (i in poly.indices) {
                val a = poly[(i + 1) % 3]
                val b = poly[(i + 2) % 3]
                val midX = (a.x + b.x) / 2.0
                val midY = (a.y + b.y) / 2.0
                val d = hypot(poly[i].x - midX, poly[i].y - midY)
                if (d > best) { best = d; tipIndex = i }
            }
            if (tipIndex < 0) continue
            val tip = poly[tipIndex]
            val a = poly[(tipIndex + 1) % 3]
            val b = poly[(tipIndex + 2) % 3]
            val baseX = (a.x + b.x) / 2.0
            val baseY = (a.y + b.y) / 2.0
            val dx = tip.x - baseX
            val dy = tip.y - baseY
            if (hypot(dx, dy) < 4.0) continue
            val dir = if (abs(dx) > abs(dy)) {
                if (dx > 0) Direction.RIGHT else Direction.LEFT
            } else {
                if (dy > 0) Direction.DOWN else Direction.UP
            }
            val moments = Imgproc.moments(contour)
            if (abs(moments.m00) < 0.001) continue
            result.add(DetectedArrow(
                (board.x + moments.m10 / moments.m00).toFloat(),
                (board.y + moments.m01 / moments.m00).toFloat(),
                dir,
                0.55
            ))
        }
        crop.release(); rgba.release(); gray.release(); binary.release()
        contours.forEach { it.release() }
        return deduplicate(result)
    }

    private fun deduplicate(input: List<DetectedArrow>): List<DetectedArrow> {
        val out = mutableListOf<DetectedArrow>()
        for (a in input.sortedByDescending { it.confidence }) {
            if (out.none { hypot((it.x-a.x).toDouble(), (it.y-a.y).toDouble()) < 13.0 }) out.add(a)
        }
        return out
    }
}
