package com.example.mazeauto

/**
 * Dependency solver for arrow-removal puzzles.
 *
 * An edge A -> B means arrow A cannot be removed while B blocks A's travel path.
 * A removable arrow has no remaining blockers. After removing it, its incoming
 * dependencies are released. This is a topological elimination, not a guessed
 * screen-coordinate ordering.
 */
data class ArrowNode(
    val id: Int,
    val centerX: Float,
    val centerY: Float,
    val direction: Direction
)

enum class Direction { UP, RIGHT, DOWN, LEFT }

data class ArrowDependency(val blockedArrowId: Int, val blockerArrowId: Int)

data class SolveResult(
    val orderedArrowIds: List<Int>,
    val stuckArrowIds: List<Int>,
    val complete: Boolean
)

object MazeSolver {
    fun solve(arrows: List<ArrowNode>, dependencies: List<ArrowDependency>): SolveResult {
        val ids = arrows.map { it.id }.toSet()
        val blockers = ids.associateWith { mutableSetOf<Int>() }.toMutableMap()
        dependencies.forEach {
            if (it.blockedArrowId in ids && it.blockerArrowId in ids &&
                it.blockedArrowId != it.blockerArrowId) {
                blockers.getValue(it.blockedArrowId).add(it.blockerArrowId)
            }
        }

        val remaining = ids.toMutableSet()
        val order = mutableListOf<Int>()
        while (true) {
            val ready = remaining.filter { blockers.getValue(it).none { b -> b in remaining } }
                .sorted()
            if (ready.isEmpty()) break
            // Remove one at a time and recompute. This matches the game loop:
            // tap -> wait for disappearance -> analyze again.
            val next = ready.first()
            remaining.remove(next)
            order.add(next)
        }
        return SolveResult(order, remaining.toList().sorted(), remaining.isEmpty())
    }
}
