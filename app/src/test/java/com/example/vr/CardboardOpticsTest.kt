package com.example.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardboardOpticsTest {

    @Test
    fun `distortionCoefficients match calibrated Cardboard v1 v2 and Box presets`() {
        val box = CardboardOptics.distortionCoefficients(0.22f)
        assertEquals(0.22f, box.k1, 1e-4f)
        assertEquals(0.12f, box.k2, 1e-4f)

        val v2 = CardboardOptics.distortionCoefficients(0.35f)
        assertEquals(0.34f, v2.k1, 1e-4f)
        assertEquals(0.55f, v2.k2, 1e-4f)

        val v1 = CardboardOptics.distortionCoefficients(0.45f)
        assertEquals(0.441f, v1.k1, 1e-4f)
        assertEquals(0.156f, v1.k2, 1e-4f)
    }

    @Test
    fun `eye mesh has expected vertex count and center alignment`() {
        val grid = CardboardOptics.GRID_SIZE
        val verts = CardboardOptics.buildEyeMeshVertices(
            isLeftEye = true,
            eyeWidth = 1200,
            eyeHeight = 1080,
            curvature = 0.35f,
            ipdOffsetRatio = 0.0f,
            gridSize = grid,
        )
        assertEquals((grid + 1) * (grid + 1) * CardboardOptics.FLOATS_PER_VERTEX, verts.size)
        for (v in verts) {
            assertTrue("vertex value must be finite", v.isFinite())
        }

        // 中心顶点 (row=20, col=20) 在 ipd=0 时应精确落在 (0, 0) -> (0.5, 0.5)，vignette=1
        val centerIdx = ((grid / 2) * (grid + 1) + (grid / 2)) * CardboardOptics.FLOATS_PER_VERTEX
        assertEquals(0f, verts[centerIdx], 1e-5f)
        assertEquals(0f, verts[centerIdx + 1], 1e-5f)
        assertEquals(0.5f, verts[centerIdx + 2], 1e-5f)
        assertEquals(0.5f, verts[centerIdx + 3], 1e-5f)
        assertEquals(1.0f, verts[centerIdx + 4], 1e-5f)
    }

    @Test
    fun `ipd offset shifts left and right optical centers symmetrically`() {
        val left = CardboardOptics.buildEyeMeshVertices(
            isLeftEye = true,
            eyeWidth = 1080,
            eyeHeight = 1080,
            curvature = 0.35f,
            ipdOffsetRatio = 0.06f,
        )
        val right = CardboardOptics.buildEyeMeshVertices(
            isLeftEye = false,
            eyeWidth = 1080,
            eyeHeight = 1080,
            curvature = 0.35f,
            ipdOffsetRatio = 0.06f,
        )
        val grid = CardboardOptics.GRID_SIZE
        val centerIdx = ((grid / 2) * (grid + 1) + (grid / 2)) * CardboardOptics.FLOATS_PER_VERTEX
        // 宽瞳距下左眼几何中心相对左镜片光心偏右 -> uEye > 0.5；右眼几何中心相对右镜片光心偏左 -> uEye < 0.5
        assertTrue(left[centerIdx + 2] > 0.5f)
        assertTrue(right[centerIdx + 2] < 0.5f)
        assertEquals(1.0f - left[centerIdx + 2], right[centerIdx + 2], 1e-4f)
    }

    @Test
    fun `grid indices cover all quads within vertex bounds`() {
        val grid = CardboardOptics.GRID_SIZE
        val indices = CardboardOptics.buildGridIndices(grid)
        val maxVert = (grid + 1) * (grid + 1)
        assertEquals(grid * grid * 6, indices.size)
        for (idx in indices) {
            val i = idx.toInt() and 0xFFFF
            assertTrue(i in 0 until maxVert)
        }
    }
}
