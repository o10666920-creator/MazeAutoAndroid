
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
                // Normalize every detected maze crop to a fixed 4:5 canvas.
                // This is an analysis-only transform; taps are mapped back to
                // the original screen coordinates below.
                Imgproc.resize(roi, crop, Size(840.0, 1050.0), 0.0, 0.0, Imgproc.INTER_AREA)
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

            // The reference game screenshot is 1160 px wide with an
            // approximately 840 px maze board. MediaProjection may capture
            // the same screen at a larger physical resolution (e.g. 1848 px),
            // so scale the arrow template from the detected board width.
            val boardScale = 1.0
            val scales = doubleArrayOf(
                boardScale * 0.88,
                boardScale,
                boardScale * 1.12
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

                        for (attempt in 0 until 12) {
                            val match = Core.minMaxLoc(result)
                            val score = match.maxVal

                            if (score < 0.76) break

                            val normalizedX = match.maxLoc.x +
                                template.cols() / 2.0
                            val normalizedY = match.maxLoc.y +
                                template.rows() / 2.0
                            val x = normalizedX * width.toDouble() / 840.0
                            val y = normalizedY * height.toDouble() / 1050.0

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
                            val radius = 22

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
        input: List<DetectedArrow>
    ): List<DetectedArrow> {
        val output = mutableListOf<DetectedArrow>()

        for (arrow in input.sortedByDescending { it.confidence }) {
            val duplicate = output.any {
                hypot(
                    (it.x - arrow.x).toDouble(),
                    (it.y - arrow.y).toDouble()
                ) < 32.0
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
