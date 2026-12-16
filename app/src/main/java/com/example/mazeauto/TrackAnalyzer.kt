package com.example.mazeauto

import kotlin.math.abs

/**
 * Estimates blockers for straight-line arrow movement.
 * A detected arrow is considered a blocker when its center lies ahead on
 * approximately the same row or column. This is a first-pass visual heuristic;
 * detection accuracy and alignment tolerance must be validated on real boards.
 */
object TrackAnalyzer {
    fun findDependencies(
        arrows: List<ArrowNode>,
        boardWidth: Int,
        boardHeight: Int
    ): List<ArrowDependency> {
        if (arrows.size < 2 || boardWidth <= 0 || boardHeight <= 0) return emptyList()

        val rowTolerance = (boardHeight.toFloat() / 120f).coerceIn(8f, 24f)
        val columnTolerance = (boardWidth.toFloat() / 120f).coerceIn(8f, 24f)
        val result = linkedSetOf<ArrowDependency>()

        for (arrow in arrows) {
            for (other in arrows) {
                if (arrow.id == other.id) continue
                val blocks = when (arrow.direction) {
                    Direction.RIGHT ->
                        abs(other.centerY - arrow.centerY) <= rowTolerance &&
                            other.centerX > arrow.centerX
                    Direction.LEFT ->
                        abs(other.centerY - arrow.centerY) <= rowTolerance &&
                            other.centerX < arrow.centerX
                    Direction.DOWN ->
                        abs(other.centerX - arrow.centerX) <= columnTolerance &&
                            other.centerY > arrow.centerY
                    Direction.UP ->
                        abs(other.centerX - arrow.centerX) <= columnTolerance &&
                            other.centerY < arrow.centerY
                }
                if (blocks) result.add(ArrowDependency(arrow.id, other.id))
            }
        }
        return result.toList()
    }
}
