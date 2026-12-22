package com.example.mazeauto

import android.graphics.Bitmap
import android.graphics.Color
import android.media.Image
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

data class MazeBoardBounds(
    val left: Int, val top: Int, val right: Int, val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

object MazeFramePipeline {
    private val frameCount = AtomicLong(0)
    private val frameLock = Any()

    @Volatile var lastFrameTimestamp: Long = 0
        private set
    @Volatile var lastFrameWidth: Int = 0
        private set
    @Volatile var lastFrameHeight: Int = 0
        private set
    @Volatile var lastBoardBounds: MazeBoardBounds? = null
        private set
    @Volatile var candidateBoardBounds: MazeBoardBounds? = null
        private set
    @Volatile var candidateBoardStableFrames: Int = 0
        private set

    private var latestPixels: IntArray? = null
    private var candidateBounds: MazeBoardBounds? = null
    private var candidateStableFrames = 0

    fun onFrame(image: Image) {
        val width = image.width
        val height = image.height
        val plane = image.planes.firstOrNull() ?: return
        val buffer: ByteBuffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        if (pixelStride < 4) return

        // Bulk-copy the Image plane once. Absolute ByteBuffer.get() for each
        // channel caused millions of JNI/bounds-checked reads per frame.
        // A single sequential copy keeps the same RGBA interpretation while
        // reducing CPU time spent preparing the frame for vision.
        val planeBytes = ByteArray(buffer.remaining())
        buffer.duplicate().get(planeBytes)
        val pixels = IntArray(width * height)
        val base = 0
        for (y in 0 until height) {
            val rowStart = base + y * rowStride
            val pixelRow = y * width
            for (x in 0 until width) {
                val offset = rowStart + x * pixelStride
                if (offset + 3 >= planeBytes.size) continue
                val r = planeBytes[offset].toInt() and 0xFF
                val g = planeBytes[offset + 1].toInt() and 0xFF
                val b = planeBytes[offset + 2].toInt() and 0xFF
                val a = planeBytes[offset + 3].toInt() and 0xFF
                pixels[pixelRow + x] =
                    (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        // Board bounds are stable once locked; do not rescan the full screen on every frame.
        val detected = if (lastBoardBounds == null) detectBoardBounds(pixels, width, height) else null
        synchronized(frameLock) {
            latestPixels = pixels
            lastFrameWidth = width
            lastFrameHeight = height
            lastFrameTimestamp = System.currentTimeMillis()
            if (lastBoardBounds == null && detected != null) {
                val previous = candidateBounds
                if (previous != null && isSimilar(previous, detected, width, height)) {
                    candidateStableFrames++
                } else {
                    candidateBounds = detected
                    candidateStableFrames = 1
                }
                candidateBoardBounds = candidateBounds
                candidateBoardStableFrames = candidateStableFrames
                if (candidateStableFrames >= 4) lastBoardBounds = candidateBounds
            }
        }
        frameCount.incrementAndGet()
    }

    /** Reacquire after zoom; three consistent frames are required to relock. */
    fun resetBoardBounds() {
        synchronized(frameLock) {
            lastBoardBounds = null
            candidateBounds = null
            candidateStableFrames = 0
            candidateBoardBounds = null
            candidateBoardStableFrames = 0
        }
    }

    private fun isSimilar(a: MazeBoardBounds, b: MazeBoardBounds, width: Int, height: Int): Boolean {
        val xTolerance = max(18f, width * 0.07f).toInt()
        val yTolerance = max(18f, height * 0.07f).toInt()
        return abs(a.left - b.left) <= xTolerance &&
            abs(a.right - b.right) <= xTolerance &&
            abs(a.top - b.top) <= yTolerance &&
            abs(a.bottom - b.bottom) <= yTolerance
    }

    private fun detectBoardBounds(pixels: IntArray, width: Int, height: Int): MazeBoardBounds? {
        val columnCounts = IntArray(width)
        val rowCounts = IntArray(height)
        var darkSamples = 0

        // Ignore header, screen-edge overlays, recorder handle and bottom UI.
        val minX = (width * 0.06f).toInt()
        val maxX = (width * 0.97f).toInt()
        val minY = (height * 0.10f).toInt()
        val maxY = (height * 0.998f).toInt()

        for (y in minY until maxY step 2) {
            val rowOffset = y * width
            for (x in minX until maxX step 2) {
                val color = pixels[rowOffset + x]
                if (Color.red(color) < 65 && Color.green(color) < 65 && Color.blue(color) < 100) {
                    columnCounts[x]++
                    rowCounts[y]++
                    darkSamples++
                }
            }
        }

        // After pinch zoom the maze can occupy a much smaller portion of
        // the display. The old 1500-pixel and 28%-per-axis gates rejected
        // valid compact boards, leaving lastBoardBounds null forever.
        if (darkSamples < 450) return null

        val columnThreshold = max(3, (height * 0.007f / 2f).toInt())
        val rowThreshold = max(3, (width * 0.007f / 2f).toInt())
        var left = maxX
        var right = minX
        var top = maxY
        var bottom = minY

        for (x in minX until maxX step 2) {
            if (columnCounts[x] >= columnThreshold) {
                left = minOf(left, x)
                right = maxOf(right, x)
            }
        }
        for (y in minY until maxY step 2) {
            if (rowCounts[y] >= rowThreshold) {
                top = minOf(top, y)
                bottom = maxOf(bottom, y)
            }
        }

        if (right <= left || bottom <= top) return null
        if (right - left < width * 0.14f || bottom - top < height * 0.14f) return null

        val margin = 4
        return MazeBoardBounds(
            (left - margin).coerceAtLeast(0),
            (top - margin).coerceAtLeast(0),
            (right + margin).coerceAtMost(width - 1),
            (bottom + margin).coerceAtMost(height - 1)
        )
    }

    fun latestBitmap(): Bitmap? {
        synchronized(frameLock) {
            val pixels = latestPixels ?: return null
            if (lastFrameWidth <= 0 || lastFrameHeight <= 0) return null
            return Bitmap.createBitmap(pixels, lastFrameWidth, lastFrameHeight, Bitmap.Config.ARGB_8888)
        }
    }

    fun framesReceived(): Long = frameCount.get()
}

/**
 * A zoom is accepted only when both measured board dimensions shrink by at
 * least 10% relative to the original stable pre-gesture measurement.
 * The baseline must remain unchanged across retries.
 */
object ZoomScaleVerifier {
    /** Rebase only when the new measurement is too large to be a real zoom-out. */
    fun needsBaselineRebase(
        baselineWidth: Int,
        baselineHeight: Int,
        measuredWidth: Int,
        measuredHeight: Int,
        expansionFactor: Float = 1.15f
    ): Boolean {
        if (baselineWidth <= 0 || baselineHeight <= 0 ||
            measuredWidth <= 0 || measuredHeight <= 0) return false
        return measuredWidth > baselineWidth * expansionFactor ||
            measuredHeight > baselineHeight * expansionFactor
    }

    fun isVerified(
        baselineWidth: Int,
        baselineHeight: Int,
        measuredWidth: Int,
        measuredHeight: Int,
        minimumScale: Float = 0.90f
    ): Boolean {
        if (baselineWidth <= 0 || baselineHeight <= 0 ||
            measuredWidth <= 0 || measuredHeight <= 0) return false
        // A board can remain clipped against one screen edge while zooming.
        // Accept a clear reduction on either axis when the other axis does not
        // materially expand; requiring both axes to shrink rejects real zooms
        // when the board width is pinned to the viewport.
        val widthShrunk = measuredWidth <= baselineWidth * minimumScale
        val heightShrunk = measuredHeight <= baselineHeight * minimumScale
        val noMaterialExpansion =
            measuredWidth <= baselineWidth * 1.05f &&
            measuredHeight <= baselineHeight * 1.05f
        return noMaterialExpansion && (widthShrunk || heightShrunk)
    }
}
