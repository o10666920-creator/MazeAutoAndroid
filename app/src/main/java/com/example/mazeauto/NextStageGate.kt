package com.example.mazeauto

/**
 * Requires two consecutive non-empty arrow detections before accepting a
 * newly appeared board, avoiding transitions/animations being treated as a stage.
 */
class NextStageGate(private val requiredFrames: Int = 2) {
    private var consecutiveFrames = 0

    init {
        require(requiredFrames > 0)
    }

    fun observe(detectedArrowCount: Int): Boolean {
        if (detectedArrowCount <= 0) {
            consecutiveFrames = 0
            return false
        }
        consecutiveFrames++
        return consecutiveFrames >= requiredFrames
    }

    fun reset() {
        consecutiveFrames = 0
    }
}
