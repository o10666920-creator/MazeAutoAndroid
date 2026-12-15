package com.example.mazeauto

import android.media.Image
import java.util.concurrent.atomic.AtomicLong

/**
 * Live frame pipeline entry point.
 *
 * The supplied game screenshot shows a dense set of outlined tracks and arrowheads.
 * Correctly deriving each curved track's centerline and its blockers requires
 * board-specific vision calibration. Until that detector has been validated,
 * this class intentionally emits no tap commands (fail closed).
 */
object MazeFramePipeline {
    private val frameCount = AtomicLong(0)
    @Volatile var lastFrameTimestamp: Long = 0
        private set

    fun onFrame(image: Image) {
        frameCount.incrementAndGet()
        lastFrameTimestamp = System.currentTimeMillis()
        // TODO calibrated implementation:
        // 1. Convert Image.Plane RGBA buffer to grayscale.
        // 2. Detect board bounds and normalize coordinates.
        // 3. Detect arrowheads + direction.
        // 4. Skeletonize track interiors and trace each arrow's directed route.
        // 5. Intersect traced routes with other arrowheads to build ArrowDependency.
        // 6. Use MazeSolver.solve(), tap one candidate, then wait for a fresh frame.
    }

    fun framesReceived(): Long = frameCount.get()
}
