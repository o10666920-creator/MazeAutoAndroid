package com.example.mazeauto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Headless game simulator for the arrow-removal rules.
 *
 * Each arrow is a straight lane. An edge A -> B means B occupies A's
 * forward lane, so A cannot be removed until B has disappeared.
 * The simulator only accepts a tap when no blocker remains, exactly like
 * the game's remove-or-stay rule.
 */
class MazeGameSimulationTest {

    private data class SimArrow(val id: Int, val direction: Direction)

    private class ArrowMaze(private val arrows: List<SimArrow>,
                            private val blockers: List<ArrowDependency>) {
        private val remaining = arrows.map { it.id }.toMutableSet()
        var acceptedTaps = 0
            private set
        var rejectedTaps = 0
            private set

        fun canRemove(id: Int): Boolean =
            id in remaining && blockers.none {
                it.blockedArrowId == id && it.blockerArrowId in remaining
            }

        fun tap(id: Int): Boolean {
            if (!canRemove(id)) {
                rejectedTaps++
                return false
            }
            remaining.remove(id)
            acceptedTaps++
            return true
        }

        fun remainingCount() = remaining.size
        fun remainingIds() = remaining.toSet()
    }

    @Test
    fun handBuiltCrossingLanesRemoveInValidOrder() {
        // A is blocked by B; B is blocked by C; D is independent.
        val arrows = listOf(
            SimArrow(0, Direction.RIGHT),
            SimArrow(1, Direction.UP),
            SimArrow(2, Direction.LEFT),
            SimArrow(3, Direction.DOWN)
        )
        val dependencies = listOf(
            ArrowDependency(0, 1),
            ArrowDependency(1, 2)
        )
        val game = ArrowMaze(arrows, dependencies)
        val plan = MazeSolver.solve(
            arrows.map { ArrowNode(it.id, it.id * 10f, it.id * 10f, it.direction) },
            dependencies
        )

        assertTrue("Expected a complete solution", plan.complete)
        plan.orderedArrowIds.forEach { assertTrue("Solver proposed blocked arrow $it", game.tap(it)) }
        assertEquals(0, game.remainingCount())
        assertEquals(0, game.rejectedTaps)
        assertEquals(4, game.acceptedTaps)
    }

    @Test
    fun randomAcyclicGamesWithUpTo150ArrowsClearWithoutRejectedTaps() {
        val random = Random(6502026)
        repeat(250) { trial ->
            val count = random.nextInt(100, 151)
            val arrows = (0 until count).map {
                SimArrow(it, Direction.values()[random.nextInt(4)])
            }

            // Generate a DAG: a lower-index arrow may be blocked only by a
            // higher-index arrow. This guarantees at least one valid sequence.
            val dependencies = buildList {
                for (blocked in 0 until count) {
                    for (blocker in blocked + 1 until count) {
                        if (random.nextFloat() < 0.025f) {
                            add(ArrowDependency(blocked, blocker))
                        }
                    }
                }
            }
            val game = ArrowMaze(arrows, dependencies)
            val plan = MazeSolver.solve(
                arrows.map { ArrowNode(it.id, it.id.toFloat(), (it.id % 17).toFloat(), it.direction) },
                dependencies
            )

            assertTrue("Trial $trial: solver incorrectly reported a deadlock", plan.complete)
            plan.orderedArrowIds.forEach { id ->
                assertTrue("Trial $trial: invalid tap on arrow $id", game.tap(id))
            }
            assertEquals("Trial $trial: arrows remain", 0, game.remainingCount())
            assertEquals("Trial $trial: rejected taps", 0, game.rejectedTaps)
            assertEquals(count, game.acceptedTaps)
        }
    }

    @Test
    fun cyclicMazeIsReportedAsStuckInsteadOfMakingUnsafeTaps() {
        val arrows = listOf(
            ArrowNode(0, 0f, 0f, Direction.RIGHT),
            ArrowNode(1, 10f, 0f, Direction.LEFT),
            ArrowNode(2, 20f, 0f, Direction.UP)
        )
        val dependencies = listOf(
            ArrowDependency(0, 1),
            ArrowDependency(1, 0),
            ArrowDependency(2, 1)
        )
        val result = MazeSolver.solve(arrows, dependencies)
        assertFalse(result.complete)
        assertEquals(setOf(0, 1, 2), result.stuckArrowIds.toSet())
        assertTrue(result.orderedArrowIds.isEmpty())
    }

    @Test
    fun zoomVerificationUsesOriginalBaselineAcrossRetries() {
        val baselineWidth = 1434
        val baselineHeight = 1904

        // Tiny detector jitter must not be mistaken for a successful zoom.
        assertFalse(ZoomScaleVerifier.isVerified(baselineWidth, baselineHeight, 1400, 1860))
        // A genuine reduction on both axes is accepted.
        assertTrue(ZoomScaleVerifier.isVerified(baselineWidth, baselineHeight, 1280, 1680))
        // A clipped board may be pinned to the viewport on one axis.
        assertTrue(ZoomScaleVerifier.isVerified(baselineWidth, baselineHeight, 1434, 1600))
        // One-axis shrink is rejected if the other axis materially expands.
        assertFalse(ZoomScaleVerifier.isVerified(baselineWidth, baselineHeight, 1434, 2050))
        // Invalid measurements are never accepted.
        assertFalse(ZoomScaleVerifier.isVerified(0, baselineHeight, 900, 1200))
    }

    @Test
    fun zoomBaselineRebasesWhenFirstLockWasOnlyAnInnerFragment() {
        assertTrue(ZoomScaleVerifier.needsBaselineRebase(460, 774, 1142, 1668))
        assertFalse(ZoomScaleVerifier.needsBaselineRebase(1142, 1668, 1100, 1600))
        assertFalse(ZoomScaleVerifier.needsBaselineRebase(0, 774, 1142, 1668))
    }

    @Test
    fun repeatedZoomAttemptsDoNotWeakenOriginalScaleThreshold() {
        val originalWidth = 1500
        val originalHeight = 2000
        val firstAttempt = Pair(1450, 1930)
        val secondAttempt = Pair(1400, 1870)
        assertFalse(ZoomScaleVerifier.isVerified(originalWidth, originalHeight, firstAttempt.first, firstAttempt.second))
        assertFalse(ZoomScaleVerifier.isVerified(originalWidth, originalHeight, secondAttempt.first, secondAttempt.second))
        assertTrue(ZoomScaleVerifier.isVerified(originalWidth, originalHeight, 1300, 1700))
    }


    @Test
    fun autoplaySelectorNeverChoosesBlockedOrUnknownPaths() {
        val blockedHighConfidence = TrackAnalyzer.PathCheck(
            DetectedArrow(100f, 100f, Direction.LEFT, 0.99),
            false, 100f, 100f, 0f, 100f
        )
        val unknownHigherConfidence = TrackAnalyzer.PathCheck(
            DetectedArrow(200f, 100f, Direction.RIGHT, 0.98),
            null, 200f, 100f, 400f, 100f
        )
        val clearLowerConfidence = TrackAnalyzer.PathCheck(
            DetectedArrow(300f, 100f, Direction.UP, 0.77),
            true, 300f, 80f, 300f, 0f
        )

        val selected = AutoPlayCandidateSelector.select(
            listOf(blockedHighConfidence, unknownHigherConfidence, clearLowerConfidence)
        )

        assertEquals(clearLowerConfidence, selected)
        assertTrue(selected?.clear == true)
    }

    @Test
    fun autoplaySelectorReturnsNoCandidateWhenAllPathsAreBlockedOrUnknown() {
        val checks = listOf(
            TrackAnalyzer.PathCheck(
                DetectedArrow(100f, 100f, Direction.LEFT, 0.99),
                false, 100f, 100f, 0f, 100f
            ),
            TrackAnalyzer.PathCheck(
                DetectedArrow(200f, 100f, Direction.RIGHT, 0.99),
                null, 200f, 100f, 400f, 100f
            )
        )

        assertEquals(null, AutoPlayCandidateSelector.select(checks))
    }

    @Test
    fun autoplaySelectorRejectsClearButLowConfidencePath() {
        val lowConfidence = TrackAnalyzer.PathCheck(
            DetectedArrow(100f, 100f, Direction.DOWN, 0.57),
            true, 100f, 120f, 100f, 400f
        )
        assertEquals(null, AutoPlayCandidateSelector.select(listOf(lowConfidence)))
    }

    @Test
    fun nextStageRequiresTwoConsecutiveNonEmptyDetectionsAndResetsOnEmptyFrame() {
        val gate = NextStageGate(requiredFrames = 2)

        assertFalse(gate.observe(0))
        assertFalse(gate.observe(157))
        assertTrue(gate.observe(157))

        gate.reset()
        assertFalse(gate.observe(42))
        assertFalse(gate.observe(0))
        assertFalse(gate.observe(42))
        assertTrue(gate.observe(42))
    }

    @Test
    fun arrowCountSafetyRejectsMoreDetectedHeadsThanCanRemain() {
        assertTrue(ArrowCountSafety.isPlausible(157, 8, 149))
        assertFalse(ArrowCountSafety.isPlausible(157, 8, 158))
        assertFalse(ArrowCountSafety.isPlausible(157, 157, 1))
        assertTrue(ArrowCountSafety.isPlausible(0, 0, 157))
    }

}
