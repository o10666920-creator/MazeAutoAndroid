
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
                // Downscale uniformly to a fixed working width. This keeps
                // arrow geometry intact while greatly reducing per-frame cost.
                val workHeight = (height.toDouble() * 840.0 / width.toDouble()).coerceAtLeast(1.0)
                Imgproc.resize(roi, crop, Size(840.0, workHeight), 0.0, 0.0, Imgproc.INTER_AREA)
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

            // Templates are defined for the 840 px working image.
            val boardScale = 1.0
            // Five representative scales replace fourteen near-duplicate
            // template passes, reducing full-board matching work.
            val sizes = listOf(10, 13, 16, 19, 22)

            // The hint pill and # control overlap the board. If their
            // characteristic colors are present, mask only their covered
            // corner regions so UI artwork cannot become fake arrows.
            maskCoveredControls(bitmap, left, top, width, height, binary)

            for (direction in Direction.values()) {
                for (size in sizes) {
                    val template = createTemplate(direction, size.toDouble() / 16.0)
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

                        for (attempt in 0 until 24) {
                            val match = Core.minMaxLoc(result)
                            val score = match.maxVal

                            // Pass 1 is deliberately permissive to avoid
                            // losing real arrows. Pass 2 validates arrow shape.
                            if (score < 0.58) break

                            val x = match.maxLoc.x + template.cols() / 2.0
                            val y = match.maxLoc.y + template.rows() / 2.0

                            if (validateShape(binary, match.maxLoc.x.toInt(),
                                    match.maxLoc.y.toInt(), template)) {
                                val scaleBack = width.toDouble() / 840.0
                                results.add(
                                    DetectedArrow(
                                        (left + x * scaleBack).toFloat(),
                                        (top + y * scaleBack).toFloat(),
                                        direction,
                                        score
                                    )
                                )
                            }

                            val cx = match.maxLoc.x.toInt()
                            val cy = match.maxLoc.y.toInt()
                            val radius = (template.cols() * 0.72).toInt().coerceAtLeast(10)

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

            return deduplicate(results, 12.0)

        } finally {
            rgba.release()
            crop.release()
            gray.release()
            binary.release()
        }
    }

    private fun validateShape(
        binary: Mat,
        x: Int,
        y: Int,
        template: Mat
    ): Boolean {
        // Pass 2: compare the candidate's actual ink against the arrow mask.
        // Require both coverage of the expected arrow and enough purity to
        // reject maze corners/line crossings that only resemble an arrow.
        var expected = 0
        var matched = 0
        var actual = 0
        val templateRow = ByteArray(template.cols())
        val imageRow = ByteArray(template.cols())
        for (ty in 0 until template.rows()) {
            val py = y + ty
            if (py !in 0 until binary.rows()) continue
            template.get(ty, 0, templateRow)
            val startX = x.coerceAtLeast(0)
            val endX = (x + template.cols()).coerceAtMost(binary.cols())
            if (startX >= endX) continue
            binary.get(py, startX, imageRow)
            val offset = startX - x
            for (px in startX until endX) {
                val tx = px - x
                val isExpected = templateRow[tx].toInt() != 0
                val isInk = imageRow[px - startX].toInt() != 0
                if (isExpected) {
                    expected++
                    if (isInk) matched++
                }
                if (isInk) actual++
            }
        }
        if (expected == 0 || actual == 0) return false
        val recall = matched.toDouble() / expected
        val precision = matched.toDouble() / actual
        // The connected shaft leaks into the template box at the triangle base;
        // strict precision discarded real heads. Favor recall, then deduplicate.
        return recall >= 0.48 && precision >= 0.22
    }

    private fun maskCoveredControls(
        bitmap: Bitmap,
        left: Int,
        top: Int,
        width: Int,
        height: Int,
        binary: Mat
    ) {
        // Mask only the small on-screen control footprints. The previous
        // 20%-wide / 16%-high and 16%-wide / 18%-high rectangles removed
        // genuine arrows underneath large portions of the board corners.
        fun maskNormalizedRect(
            xFraction: Float,
            yFraction: Float,
            widthFraction: Float,
            heightFraction: Float,
            colorTest: (Int, Int, Int) -> Boolean
        ) {
            val screenLeft = (left + width * xFraction).toInt().coerceIn(left, left + width)
            val screenTop = (top + height * yFraction).toInt().coerceIn(top, top + height)
            val screenRight = (screenLeft + width * widthFraction).toInt().coerceIn(screenLeft, left + width)
            val screenBottom = (screenTop + height * heightFraction).toInt().coerceIn(screenTop, top + height)
            var hits = 0
            for (sy in screenTop until screenBottom step 2) {
                for (sx in screenLeft until screenRight step 2) {
                    val c = bitmap.getPixel(sx, sy)
                    val r = android.graphics.Color.red(c)
                    val g = android.graphics.Color.green(c)
                    val b = android.graphics.Color.blue(c)
                    if (colorTest(r, g, b)) hits++
                }
            }
            if (hits < 18) return

            // Remove only colored control pixels, never the whole rectangular
            // footprint: real arrowheads can lie behind or beside those controls.
            val workScale = width.toDouble() / 840.0
            for (sy in screenTop until screenBottom) {
                val by = ((sy - top) / workScale).toInt().coerceIn(0, binary.rows() - 1)
                for (sx in screenLeft until screenRight) {
                    val c = bitmap.getPixel(sx, sy)
                    val r = android.graphics.Color.red(c)
                    val g = android.graphics.Color.green(c)
                    val bl = android.graphics.Color.blue(c)
                    if (colorTest(r, g, bl)) {
                        val bx = ((sx - left) / workScale).toInt().coerceIn(0, binary.cols() - 1)
                        binary.put(by, bx, 0.0)
                    }
                }
            }
        }

        // Blue hint pill: confined to the upper-right edge of the board.
        maskNormalizedRect(0.86f, 0.10f, 0.14f, 0.10f) { r, g, b ->
            b > 185 && b > r * 1.30 && b > g * 1.08 && r < 175 && g < 205
        }

        // Lavender # control: confined to the lower-right corner.
        maskNormalizedRect(0.88f, 0.88f, 0.12f, 0.12f) { r, g, b ->
            r in 165..245 && g in 165..245 && b > r + 7 && b > g + 2
        }
    }

    private fun createTemplate(
        direction: Direction,
        scale: Double
    ): Mat {
        // Triangle-only template: deliberately do not draw or score the shaft.
        // At the 840px working width, real arrowheads are small, so scan a
        // wider set of sizes rather than forcing one large arrow template.
        val size = (16 * scale).toInt().coerceAtLeast(10)
        val center = size / 2.0
        val inset = (size * 0.12).coerceAtLeast(1.0)
        val base = size - inset - 1.0

        val tipPoint: Point
        val baseA: Point
        val baseB: Point

        when (direction) {
            Direction.RIGHT -> {
                tipPoint = Point(size - inset - 1.0, center)
                baseA = Point(inset, inset)
                baseB = Point(inset, size - inset - 1.0)
            }
            Direction.LEFT -> {
                tipPoint = Point(inset, center)
                baseA = Point(base, inset)
                baseB = Point(base, size - inset - 1.0)
            }
            Direction.DOWN -> {
                tipPoint = Point(center, size - inset - 1.0)
                baseA = Point(inset, inset)
                baseB = Point(size - inset - 1.0, inset)
            }
            Direction.UP -> {
                tipPoint = Point(center, inset)
                baseA = Point(inset, base)
                baseB = Point(size - inset - 1.0, base)
            }
        }

        val template = Mat.zeros(size, size, CvType.CV_8UC1)
        val polygon = MatOfPoint(tipPoint, baseA, baseB)
        try {
            Imgproc.fillConvexPoly(template, polygon, Scalar(255.0), Imgproc.LINE_AA)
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
