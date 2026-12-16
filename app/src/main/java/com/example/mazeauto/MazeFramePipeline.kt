
package com.example.mazeauto

import android.graphics.Bitmap
import android.media.Image
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

/**
 * Captures screen frames and converts RGBA image data
 * into pixels for maze analysis.
 */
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

        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = y * rowStride + x * pixelStride

                val r = buffer.get(offset).toInt() and 0xFF
                val g = buffer.get(offset + 1).toInt() and 0xFF
                val b = buffer.get(offset + 2).toInt() and 0xFF
                val a = buffer.get(offset + 3).toInt() and 0xFF

                pixels[y * width + x] =
                    (a shl 24) or
                    (r shl 16) or
                    (g shl 8) or
                    b
            }
        }

        synchronized(frameLock) {
            latestPixels = pixels
            lastFrameWidth = width
            lastFrameHeight = height
            lastFrameTimestamp = System.currentTimeMillis()
        }

        frameCount.incrementAndGet()
    }

    /**
     * Returns a bitmap snapshot of the latest captured frame.
     */
    fun latestBitmap(): Bitmap? {
        synchronized(frameLock) {
            val pixels = latestPixels ?: return null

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
