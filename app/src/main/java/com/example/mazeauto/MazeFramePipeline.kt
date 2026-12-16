
package com.example.mazeauto

import android.graphics.Bitmap
import android.graphics.Color
import android.media.Image
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

data class MazeBoardBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

object MazeFramePipeline {

    private val frameCount = AtomicLong(0)
    private val frameLock = Any()

    @Volatile
    var lastFrameTimestamp: Long = 0
        private set

    @Volatile
    var lastFrameWidth: Int = 0
        private set

    @Volatile
    var lastFrameHeight: Int = 0
        private set

    @Volatile
    var lastBoardBounds: MazeBoardBounds? = null
        private set

    private var latestPixels: IntArray? = null

    fun onFrame(image: Image) {
        val width = image.width
        val height = image.height
        val plane = image.planes.firstOrNull() ?: return

        val buffer: ByteBuffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        if (pixelStride < 4) return

        val pixels = IntArray(width * height)
        val base = buffer.position()

        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = base + y * rowStride + x * pixelStride
                if (offset + 3 >= buffer.limit()) continue

                val r = buffer.get(offset).toInt() and 0xFF
                val g = buffer.get(offset + 1).toInt() and 0xFF
                val b = buffer.get(offset + 2).toInt() and 0xFF
                val a = buffer.get(offset + 3).toInt() and 0xFF

                pixels[y * width + x] =
                    (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val bounds = detectBoardBounds(pixels, width, height)

        synchronized(frameLock) {
            latestPixels = pixels
            lastFrameWidth = width
            lastFrameHeight = height
            lastFrameTimestamp = System.currentTimeMillis()
            lastBoardBounds = bounds
        }

        frameCount.incrementAndGet()
    }

    private fun detectBoardBounds(
        pixels: IntArray,
        width: Int,
        height: Int
    ): MazeBoardBounds? {
        val columnCounts = IntArray(width)
        val rowCounts = IntArray(height)

        for (y in 0 until height step 2) {
            for (x in 0 until width step 2) {
                val color = pixels[y * width + x]

                val r = Color.red(color)
                val g = Color.green(color)
                val b = Color.blue(color)

                if (r < 65 && g < 65 && b < 100) {
                    columnCounts[x] += 1
                    rowCounts[y] += 1
                }
            }
        }

        // UI icons and short lines are excluded by requiring
        // long, continuous maze-line activity in each axis.
        val columnThreshold = height * 0.075 / 2.0
        val rowThreshold = width * 0.075 / 2.0

        val activeColumns = columnCounts.indices.filter {
            columnCounts[it] >= columnThreshold
        }

        val activeRows = rowCounts.indices.filter {
            rowCounts[it] >= rowThreshold
        }

        if (activeColumns.isEmpty() || activeRows.isEmpty()) return null

        val minX = activeColumns.first()
        val maxX = activeColumns.last()
        val minY = activeRows.first()
        val maxY = activeRows.last()

        if (maxX - minX < width * 0.45) return null
        if (maxY - minY < height * 0.45) return null

        val margin = 4

        return MazeBoardBounds(
            (minX - margin).coerceAtLeast(0),
            (minY - margin).coerceAtLeast(0),
            (maxX + margin).coerceAtMost(width - 1),
            (maxY + margin).coerceAtMost(height - 1)
        )
    }

    fun latestBitmap(): Bitmap? {
        synchronized(frameLock) {
            val pixels = latestPixels ?: return null
            if (lastFrameWidth <= 0 || lastFrameHeight <= 0) return null

            return Bitmap.createBitmap(
                pixels,
                lastFrameWidth,
                lastFrameHeight,
                Bitmap.Config.ARGB_8888
            )
        }
    }

    fun framesReceived(): Long = frameCount.get()
}
