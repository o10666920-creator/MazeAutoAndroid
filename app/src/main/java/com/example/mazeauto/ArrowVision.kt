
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

class ArrowVision {

    fun detect(bitmap: Bitmap, board: Rect): List<DetectedArrow> {
        if (bitmap.isRecycled) return emptyList()

        val safeBoard = Rect(
            board.x.coerceAtLeast(0),
            board.y.coerceAtLeast(0),
            board.width.coerceAtMost(bitmap.width - board.x.coerceAtLeast(0)),
            board.height.coerceAtMost(bitmap.height - board.y.coerceAtLeast(0))
        )

        if (safeBoard.width <= 0 || safeBoard.height <= 0) {
            return emptyList()
        }

        val rgba = Mat()
        val crop = Mat()
        val gray = Mat()
        val binary = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()

        try {
            Utils.bitmapToMat(bitmap, rgba)

            val roi = rgba.submat(safeBoard)
            roi.copyTo(crop)
            roi.release()

            Imgproc.cvtColor(crop, gray, Imgproc.COLOR_RGBA2GRAY)

            Imgproc.threshold(
                gray,
                binary,
                90.0,
                255.0,
                Imgproc.THRESH_BINARY_INV
            )

            Imgproc.findContours(
                binary,
                contours,
                hierarchy,
                Imgproc.RETR_LIST,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            val detected = mutableListOf<DetectedArrow>()

            for (contour in contours) {
                val area = Imgproc.contourArea(contour)

                if (area < 12.0 || area > 500.0) continue

                val points = contour.toArray()
                if (points.size !in 3..20) continue

                val curve = MatOfPoint2f(*points)
                val approx = MatOfPoint2f()

                try {
                    val perimeter = Imgproc.arcLength(curve, true)

                    Imgproc.approxPolyDP(
                        curve,
                        approx,
                        perimeter * 0.08,
                        true
                    )

                    val polygon = approx.toArray()
                    if (polygon.size != 3) continue

                    // Find the vertex farthest from the opposite edge.
                    var tipIndex = -1
                    var maxDistance = 0.0

                    for (i in polygon.indices) {
                        val a = polygon[(i + 1) % 3]
                        val b = polygon[(i + 2) % 3]
                        val p = polygon[i]

                        val edgeX = b.x - a.x
                        val edgeY = b.y - a.y
                        val edgeLength = hypot(edgeX, edgeY)

                        if (edgeLength < 3.0) continue

                        val distance = abs(
                            edgeX * (a.y - p.y) -
                            (a.x - p.x) * edgeY
                        ) / edgeLength

                        if (distance > maxDistance) {
                            maxDistance = distance
                            tipIndex = i
                        }
                    }

                    if (tipIndex < 0 || maxDistance < 3.0) continue

                    val tip = polygon[tipIndex]
                    val a = polygon[(tipIndex + 1) % 3]
                    val b = polygon[(tipIndex + 2) % 3]

                    val baseX = (a.x + b.x) / 2.0
                    val baseY = (a.y + b.y) / 2.0

                    val dx = tip.x - baseX
                    val dy = tip.y - baseY
                    val length = hypot(dx, dy)

                    if (length < 4.0) continue

                    // Reject diagonally ambiguous triangles.
                    val horizontalStrength = abs(dx) / length
                    val verticalStrength = abs(dy) / length

                    val direction: Direction
                    val strength: Double

                    if (horizontalStrength >= verticalStrength) {
                        direction = if (dx > 0) {
                            Direction.RIGHT
                        } else {
                            Direction.LEFT
                        }
                        strength = horizontalStrength
                    } else {
                        direction = if (dy > 0) {
                            Direction.DOWN
                        } else {
                            Direction.UP
                        }
                        strength = verticalStrength
                    }

                    if (strength < 0.78) continue

                    val moments = Imgproc.moments(contour)
                    if (abs(moments.m00) < 0.001) continue

                    val centerX =
                        safeBoard.x + moments.m10 / moments.m00

                    val centerY =
                        safeBoard.y + moments.m01 / moments.m00

                    val areaScore = (area / 60.0).coerceIn(0.0, 1.0)
                    val confidence =
                        (0.65 + strength * 0.25 + areaScore * 0.10)
                            .coerceIn(0.0, 0.99)

                    detected.add(
                        DetectedArrow(
                            centerX.toFloat(),
                            centerY.toFloat(),
                            direction,
                            confidence
                        )
                    )

                } finally {
                    curve.release()
                    approx.release()
                }
            }

            return deduplicate(detected)

        } finally {
            rgba.release()
            crop.release()
            gray.release()
            binary.release()
            hierarchy.release()
            contours.forEach { it.release() }
        }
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
                ) < 12.0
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
