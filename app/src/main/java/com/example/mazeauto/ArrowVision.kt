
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
            try {
                // Keep the original aspect ratio. Stretching the board to a
                // fixed 4:5 canvas deforms arrowheads and makes orientations
                // harder to distinguish on screens with different board ratios.
                roi.copyTo(crop)
            } finally {
                roi.release()
            }

            Imgproc.cvtColor(crop, gray, Imgproc.COLOR_RGBA2GRAY)

            Imgproc.threshold(
                gray,
                binary,
                125.0,
                255.0,
                Imgproc.THRESH_BINARY_INV
            )

            val results = mutableListOf<DetectedArrow>()

            // Scale templates uniformly from the detected board dimensions.
            // The source crop remains un-stretched, preserving arrow geometry.
            val boardScale = kotlin.math.sqrt(
                (width.toDouble() / 840.0) * (height.toDouble() / 1050.0)
            ).coerceIn(0.55, 2.8)
            val scales = doubleArrayOf(
                boardScale * 0.90,
                boardScale,
                boardScale * 1.10
            )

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

                        for (attempt in 0 until 40) {
                            val match = Core.minMaxLoc(result)
                            val score = match.maxVal

                            // Reject weak partial matches: maze corners and
                            // crossings often resemble only part of an arrow.
                            if (score < 0.76) break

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
                            val radius = (template.cols() * 0.62).toInt().coerceAtLeast(14)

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

            return deduplicate(results, (20.0 * boardScale).coerceIn(16.0, 52.0))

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
        val size = (36 * scale).toInt().coerceAtLeast(25)
        val center = size / 2.0

        val template = Mat.zeros(
            size,
            size,
            CvType.CV_8UC1
        )

        val tip = size * 0.88
        val base = size * 0.55
        val half = size * 0.22
        val shaftStart = size * 0.12
        val thickness = (size * 0.12).toInt().coerceAtLeast(2)

        val tipPoint: Point
        val baseA: Point
        val baseB: Point
        val shaftA: Point
        val shaftB: Point

        when (direction) {
            Direction.RIGHT -> {
                tipPoint = Point(tip, center)
                baseA = Point(base, center - half)
                baseB = Point(base, center + half)
                shaftA = Point(shaftStart, center)
                shaftB = Point(base + 1, center)
            }

            Direction.LEFT -> {
                tipPoint = Point(size - tip, center)
                baseA = Point(size - base, center - half)
                baseB = Point(size - base, center + half)
                shaftA = Point(size - shaftStart, center)
                shaftB = Point(size - base - 1, center)
            }

            Direction.DOWN -> {
                tipPoint = Point(center, tip)
                baseA = Point(center - half, base)
                baseB = Point(center + half, base)
                shaftA = Point(center, shaftStart)
                shaftB = Point(center, base + 1)
            }

            Direction.UP -> {
                tipPoint = Point(center, size - tip)
                baseA = Point(center - half, size - base)
                baseB = Point(center + half, size - base)
                shaftA = Point(center, size - shaftStart)
                shaftB = Point(center, size - base - 1)
            }
        }

        val polygon = MatOfPoint(
            tipPoint,
            baseA,
            baseB
        )

        try {
            Imgproc.line(
                template,
                shaftA,
                shaftB,
                Scalar(255.0),
                thickness,
                Imgproc.LINE_8
            )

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
        input: List<DetectedArrow>,
        sameDirectionRadius: Double
    ): List<DetectedArrow> {
        val output = mutableListOf<DetectedArrow>()

        for (arrow in input.sortedByDescending { it.confidence }) {
            // A single physical arrow can match multiple rotated templates
            // at almost the same center, especially where maze strokes cross.
            // Keep the strongest orientation at that location. The radius is
            // tied to the scaled arrow template, not a fixed screen pixel count.
            val duplicate = output.any {
                hypot(
                    (it.x - arrow.x).toDouble(),
                    (it.y - arrow.y).toDouble()
                ) < sameDirectionRadius
            }

            if (!duplicate) output.add(arrow)
        }

        return output.sortedWith(
            compareBy<DetectedArrow> { it.y }
                .thenBy { it.x }
        )
    }
}
