package com.example.vr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MosaicRestorePipelineTest {

    @Test
    fun computeSquareRoi_rejectsInvalidRect() {
        assertNull(MosaicRestorePipeline.computeSquareRoi(floatArrayOf(0.5f, 0.5f, 0.5f, 0.8f)))
        assertNull(MosaicRestorePipeline.computeSquareRoi(floatArrayOf(0f, 0f)))
    }

    @Test
    fun computeSquareRoi_expandsAndStaysSquareInBounds() {
        val roi = MosaicRestorePipeline.computeSquareRoi(floatArrayOf(0.3f, 0.2f, 0.5f, 0.6f), padRatio = 0.2f)
        assertNotNull(roi)
        assertEquals(roi!!.width, roi.height, 1e-4f)
        assertTrue(roi.x0 >= 0f && roi.y0 >= 0f && roi.x1 <= 1f && roi.y1 <= 1f)
    }

    @Test
    fun computeSquareRoi_clampsAtRightEdgeWithoutShrinking() {
        val roi = MosaicRestorePipeline.computeSquareRoi(floatArrayOf(0.85f, 0.3f, 0.99f, 0.5f), padRatio = 0.25f)
        assertNotNull(roi)
        assertEquals(1f, roi!!.x1, 1e-4f)
        assertEquals(roi.width, roi.height, 1e-4f)
        assertTrue(roi.x0 >= 0f)
    }
}
