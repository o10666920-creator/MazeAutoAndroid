
package com.example.mazeauto

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.*
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot

data class DetectedArrow(
    val x: Float,
    val y: Float,
    val direction: Direction,
    val confidence: Double
)

class ArrowVision {

    fun detect(bitmap: Bitmap, board: Rect): List<DetectedArrow> {
        if (bitmap.isRecycled) return emptyList()

        val left = board.x.coerceIn(0, bitmap.width)
        val top = board.y.coerceIn(0, bitmap.height)
        val width = board.width.coerceAtMost(bitmap.width - left)
        val height = board.height.coerceAtMost(bitmap.height - top)

        if (width <= 0 || height <= 0) return emptyList()

        val rgba = Mat()
        val crop = Mat()
        val gray = Mat()
        val binary = Mat()

        try {
            Utils.bitmapToMat(bitmap, rgba)

            val roi = rgba.submat(Rect(left, top, width, height))
            roi.copyTo(crop)
            roi.release()

            Imgproc.cvtColor(crop, gray, Imgproc.COLOR_RGBA2GRAY)

            Imgproc.threshold(
                gray,
                binary,
                125.0,
                255.0,
                Imgproc.THRESH_BINARY_INV
            )

            val results = mutableListOf<DetectedArrow>()

            val scales = doubleArrayOf(0.8, 1.0, 1.2)

            for (direction in Direction.values()) {
                for (scale in scales) {
                    val template = createTemplate(direction, scale)
                    val result = Mat()

                    try {
                        if (binary.cols() < template.cols() ||
                            binary.rows() < template.rows()) {
                            continue
                        }

                        Imgproc.matchTemplate(
                            binary,
                            template,
                            result,
                            Imgproc.TM_CCOEFF_NORMED
                        )

                        for (attempt in 0 until 12) {
                            val match = Core.minMaxLoc(result)
                            val score = match.maxVal

                            if (score < 0.72) break
                            val x = match.maxLoc.x + template.cols() / 2.0
                            val y = match.maxLoc.y + template.rows() / 2.0

                            results.add(
                                DetectedArrow(
                                    (left + x).toFloat(),
                                    (top + y).toFloat(),
                                    direction,
                                    score
                                )
                            )

                            val cx = match.maxLoc.x.toInt()
                            val cy = match.maxLoc.y.toInt()
                            val radius = 18

                            val x1 = (cx - radius).coerceAtLeast(0)
                            val y1 = (cy - radius).coerceAtLeast(0)
                            val x2 = (cx + radius).coerceAtMost(
                                result.cols() - 1
                            )
                            val y2 = (cy + radius).coerceAtMost(
                                result.rows() - 1
                            )

                            if (x2 > x1 && y2 > y1) {
                                result.submat(
                                    y1, y2 + 1,
                                    x1, x2 + 1
                                ).setTo(Scalar(-1.0))
                            }
                        }
                    } finally {
                        template.release()
                        result.release()
                    }
                }
            }

            return deduplicate(results)

        } finally {
            rgba.release()
            crop.release()
            gray.release()
            binary.release()
        }
    }

    private fun createTemplate(
        direction: Direction,
        scale: Double
    ): Mat {
        val size = (23 * scale).toInt().coerceAtLeast(15)
        val template = Mat.zeros(
            size,
            size,
            CvType.CV_8UC1
        )

        val center = size / 2.0
        val tip = size * 0.88
        val base = size * 0.15
        val half = size * 0.38

        val points = when (direction) {
            Direction.RIGHT -> arrayOf(
                Point(tip, center),
                Point(base, center - half),
                Point(base, center + half)
            )

            Direction.LEFT -> arrayOf(
                Point(size - tip, center),
                Point(size - base, center - half),
                Point(size - base, center + half)
            )

            Direction.DOWN -> arrayOf(
                Point(center, tip),
                Point(center - half, base),
                Point(center + half, base)
            )

            Direction.UP -> arrayOf(
                Point(center, size - tip),
                Point(center - half, size - base),
                Point(center + half, size - base)
            )
        }

        val polygon = MatOfPoint(*points)

        try {
            Imgproc.fillConvexPoly(
                template,
                polygon,
                Scalar(255.0)
            )
        } finally {
            polygon.release()
        }

        return template
    }

    private fun deduplicate(
        input: List<DetectedArrow>
    ): List<DetectedArrow> {
        val output = mutableListOf<DetectedArrow>()

        for (arrow in input.sortedByDescending { it.confidence }) {
            val duplicate = output.any {
                hypot(
                    (it.x - arrow.x).toDouble(),
                    (it.y - arrow.y).toDouble()
                ) < 30.0
            }

            if (!duplicate) {
                output.add(arrow)
            }
        }

        return output.sortedWith(
            compareBy<DetectedArrow> { it.y }
                .thenBy { it.x }
        )
    }
}
