package com.example.vr

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class FloatingBallPositionsTest {

    private val allIds = listOf(
        FloatingBallPositions.CLOCK,
        FloatingBallPositions.PERF,
        FloatingBallPositions.MARKER,
        FloatingBallPositions.BEAUTY,
        FloatingBallPositions.WATCH_TIME,
        FloatingBallPositions.BATTERY,
        FloatingBallPositions.VOLUME,
        FloatingBallPositions.PLAY,
        FloatingBallPositions.SPEED,
        FloatingBallPositions.SEEK_FWD,
        FloatingBallPositions.SEEK_BWD,
    )

    @Test
    fun `all 11 balls pack tightly without overlap in landscape`() {
        verifyNoOverlap(maxX = 1920f - 108f, maxY = 1080f - 108f, ballPx = 108f, isLandscape = true)
    }

    @Test
    fun `all 11 balls pack tightly without overlap in portrait`() {
        verifyNoOverlap(maxX = 1080f - 108f, maxY = 1920f - 108f, ballPx = 108f, isLandscape = false)
    }

    @Test
    fun `colliding balls resolve cleanly to compact non-overlapping distance`() {
        allIds.forEach { FloatingBallPositions.unregister(it) }
        val ballPx = 108f
        val maxX = 1800f
        val maxY = 970f
        val (ax, ay) = FloatingBallPositions.resolveAndRegister("clock", 0f, 0.2f, maxX, maxY, ballPx)
        val (bx, by) = FloatingBallPositions.resolveAndRegister("perf", 0f, 0.2f, maxX, maxY, ballPx)
        val dist = hypot(((ax - bx) * maxX).toDouble(), ((ay - by) * maxY).toDouble()).toFloat()
        assertTrue("Expected dist >= 1.04*ballPx, got $dist", dist >= ballPx * 1.04f - 0.5f)
        assertTrue("Expected compact dist <= 1.6*ballPx, got $dist", dist <= ballPx * 1.6f)
        FloatingBallPositions.unregister("clock")
        FloatingBallPositions.unregister("perf")
    }

    private fun verifyNoOverlap(maxX: Float, maxY: Float, ballPx: Float, isLandscape: Boolean) {
        allIds.forEach { FloatingBallPositions.unregister(it) }
        val minSep = ballPx * 1.04f - 0.5f
        val placed = ArrayList<Pair<String, Pair<Float, Float>>>()
        for (id in allIds) {
            val (dx, dy) = FloatingBallPositions.defaultRatio(id, isLandscape, 0.5f, 0.5f)
            val (rx, ry) = FloatingBallPositions.resolveAndRegister(id, dx, dy, maxX, maxY, ballPx)
            placed.add(id to (rx * maxX to ry * maxY))
        }
        for (i in placed.indices) {
            for (j in i + 1 until placed.size) {
                val (idA, pA) = placed[i]
                val (idB, pB) = placed[j]
                val d = hypot((pA.first - pB.first).toDouble(), (pA.second - pB.second).toDouble()).toFloat()
                assertTrue(
                    "Balls $idA and $idB overlap in landscape=$isLandscape: dist=$d < minSep=$minSep",
                    d >= minSep,
                )
            }
        }
        allIds.forEach { FloatingBallPositions.unregister(it) }
    }
}
