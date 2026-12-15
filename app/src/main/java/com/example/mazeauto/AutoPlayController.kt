package com.example.mazeauto

/**
 * Conservative controller state machine.
 *
 * It requires a board-specific route-clearance result from a validated track
 * tracer. No tap is issued merely because an arrowhead was detected.
 */
class AutoPlayController(
    private val tap: (Float, Float) -> Unit,
    private val requestFreshFrame: () -> Unit
) {
    data class Candidate(val arrow: DetectedArrow, val routeClear: Boolean, val routeConfidence: Double)

    @Volatile var enabled: Boolean = false
    @Volatile var waitingForBoardChange: Boolean = false
        private set

    fun onAnalysis(candidates: List<Candidate>) {
        if (!enabled || waitingForBoardChange) return
        val safe = candidates
            .filter { it.routeClear && it.routeConfidence >= 0.98 }
            .maxByOrNull { it.routeConfidence }
        if (safe == null) return // fail closed: uncertain board => no touch
        waitingForBoardChange = true
        tap(safe.arrow.x, safe.arrow.y)
        // The host should call onBoardSettled only after a fresh screenshot
        // confirms this arrow disappeared or the board changed.
    }

    fun onBoardSettled() {
        waitingForBoardChange = false
        if (enabled) requestFreshFrame()
    }
}
