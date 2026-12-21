package com.example.mazeauto

/** Prevents stale/duplicate detections from authorizing unsafe autoplay taps. */
object ArrowCountSafety {
    fun isPlausible(initialCount: Int, removedCount: Int, detectedCount: Int): Boolean {
        if (initialCount < 0 || removedCount < 0 || detectedCount < 0) return false
        if (initialCount == 0) return true
        val expectedRemaining = (initialCount - removedCount).coerceAtLeast(0)
        return detectedCount <= expectedRemaining
    }
}
