
package com.example.mazeauto

import android.media.Image
import java.util.concurrent.atomic.AtomicLong

/**
 * Live frame pipeline entry point.
 * Captures frame statistics for on-device diagnostics.
 */
object MazeFramePipeline {
    private val frameCount = AtomicLong(0)

    @Volatile
    var lastFrameTimestamp: Long = 0
        private set

    @Volatile
    var lastFrameWidth: Int = 0
        private set

    @Volatile
    var lastFrameHeight: Int = 0
        private set

    fun onFrame(image: Image) {
        frameCount.incrementAndGet()
        lastFrameTimestamp = System.currentTimeMillis()
        lastFrameWidth = image.width
        lastFrameHeight = image.height
    }

    fun framesReceived(): Long = frameCount.get()
}
